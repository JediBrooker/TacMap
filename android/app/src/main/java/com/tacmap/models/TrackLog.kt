package com.tacmap.models

import com.tacmap.localization.L10n

import com.tacmap.util.SafeStore
import com.tacmap.util.SealedEnvelope
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Base64

/**
 * Append-only log of track points. Pure file I/O with no Android deps so its
 * unit-testable on JVM. TrackRecorder delegates here so recordings survive
 * process death - every fix is fsync'd as it arrives, and read() recovers the
 * track on next launch.
 *
 * Each line is sealed on its own rather than sealing the whole file, for two
 * reasons. Appending to a whole-file envelope would mean decrypt-all,
 * re-encrypt-all, rewrite-all on every single GPS fix, which is O(n^2) over a
 * patrol. And per-line sealing keeps the property we actually care about: a
 * torn or garbled line fails its tag check and gets skipped, and every other
 * line still opens. One bad byte costs you one fix, not the track.
 *
 * The line format does not authenticate the order of an interrupted log.
 * On completion SavedTrackStore seals a summary with the digest of the
 * full ciphertext. Recovery reports any invalid record, so the caller can show
 * and export what survived but wont certify or archive a partial log.
 */
object TrackLog {
    private val json = Json { ignoreUnknownKeys = true }

    /** Bound in as AEAD associated data, keeps these lines from opening elsewhere. */
    const val LABEL = "tracks/recording.ndjson"

    /** What [read] found on disk, so the caller knows whether to re-seal. */
    data class Recovered(
        val points: List<TrackPoint>,
        val hadLegacyLines: Boolean,
        val hadInvalidLines: Boolean,
        val fingerprint: String?,
    )

    /** Append one point and force it to stable storage before returning. */
    fun append(file: File, point: TrackPoint, recordingKey: ByteArray, digest: MessageDigest? = null) {
        require(recordingKey.size == 32) { "Track recording key must be 256 bits" }
        if (!isRegular(marker(file)) || !isRegular(file)) {
            throw java.io.IOException("Track log was not durably prepared")
        }
        val line = SealedEnvelope.sealLine(
            recordingKey,
            json.encodeToString(TrackPoint.serializer(), point).toByteArray(Charsets.UTF_8),
            LABEL
        )
        val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
        appendDurably(file, bytes)
        digest?.update(bytes)
    }

    /**
     * Write + fsync one record, or leave the file how it was. A disk that fills
     * up mid line would otherwise leave half a record at the tail, and one
     * unreadable record is enough for recovery to refuse to certify the outing.
     * The write param is only there so tests can fail a write half way.
     */
    internal fun appendDurably(
        file: File,
        bytes: ByteArray,
        write: (FileOutputStream, ByteArray) -> Unit = { out, data -> out.write(data) },
    ) {
        FileOutputStream(file, /* append = */ true).use { fos ->
            val before = fos.channel.size()
            try {
                write(fos, bytes)
                fos.flush()
                fos.fd.sync()
            } catch (failure: Exception) {
                // best effort. if the chop fails too, recovery still copes with a torn tail
                runCatching {
                    fos.channel.truncate(before)
                    fos.fd.sync()
                }
                throw failure
            }
        }
    }

    /**
     * Read every well-formed point, skipping any line that won't open (a partial
     * line from an interrupted write, or one that got mangled). Recovery must
     * report I/O and policy failures to the recorder. Plaintext lines written by a pre-encryption build still read,
     * and get reported so the caller can [reseal].
     */
    fun read(file: File): Recovered {
        if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return Recovered(emptyList(), false, false, null)
        if (!isRegular(file)) throw java.io.IOException("Invalid track log")
        val key = SafeStore.keyProvider.key()
        return try {
            decode(file, key, SafeStore.isSealedOnlyAuthenticated(LABEL))
        } finally {
            key.fill(0)
        }
    }

    /** Historical files are always encrypted, even on an install with no migration history. */
    internal fun decode(file: File, key: ByteArray, sealedOnly: Boolean): Recovered {
        var legacy = false
        var invalid = false
        val digest = MessageDigest.getInstance("SHA-256")
        val points = mutableListOf<TrackPoint>()
        val decoder = TrackPoint.serializer()
        fun consume(line: String) {
            if (line.isBlank()) {
                invalid = true
                return
            }
            val text = when {
                SealedEnvelope.isSealedLine(line) ->
                    SealedEnvelope.openLine(key, line, LABEL)?.toString(Charsets.UTF_8)
                        ?: run { invalid = true; return }
                sealedOnly -> throw java.io.IOException("plaintext track data rejected after sealed-only migration")
                else -> {
                    legacy = true
                    line
                }
            }
            val point = runCatching { json.decodeFromString(decoder, text) }.getOrNull()
            if (point != null && point.isValidFix()) points.add(point) else invalid = true
        }

        // Bound even a corrupt log without a newline. Only decoded points and
        // one unfinished record need to survive across reads.
        DigestInputStream(file.inputStream(), digest).bufferedReader().use { reader ->
            val buffer = CharArray(8192)
            val pending = StringBuilder()
            var carriageReturn = false
            while (true) {
                val size = reader.read(buffer)
                if (size < 0) break
                for (i in 0 until size) {
                    val c = buffer[i]
                    if (c == '\n' || c == '\r') {
                        if (!(carriageReturn && c == '\n')) consume(pending.toString())
                        pending.setLength(0)
                    } else {
                        if (pending.length >= 64 * 1024) throw java.io.IOException("Track record exceeds size limit")
                        pending.append(c)
                    }
                    carriageReturn = c == '\r'
                }
            }
            // An interrupted write can lose just the separator. The final record
            // still has to open and decode, and any summary covers the exact bytes.
            if (pending.isNotEmpty()) consume(pending.toString())
        }
        return Recovered(points, legacy, invalid, Base64.getEncoder().encodeToString(digest.digest()))
    }

    /**
     * Rewrite the log with every point sealed. Used once to migrate a plaintext
     * log from an older build. Goes via temp + rename so a crash halfway can't
     * leave us with half a track.
     */
    fun reseal(file: File, points: List<TrackPoint>) {
        file.parentFile?.mkdirs()
        val tmp = File.createTempFile("track-", ".tmp", file.parentFile)
        try {
            SavedTrackStore.withKey { key ->
                FileOutputStream(tmp).use { fos ->
                    points.forEach { point ->
                        val line = SealedEnvelope.sealLine(
                            key,
                            json.encodeToString(TrackPoint.serializer(), point).toByteArray(Charsets.UTF_8),
                            LABEL
                        )
                        fos.write((line + "\n").toByteArray(Charsets.UTF_8))
                    }
                    fos.flush()
                    fos.fd.sync()
                }
            }
            SafeStore.markSealedOnlyAuthenticated(LABEL)
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            markSealedOnly(file)
        } finally {
            tmp.delete()
        }
    }

    /** Never replace a track. An earlier recording must have been archived or discarded first. */
    fun prepareEmpty(file: File) {
        SafeStore.markSealedOnlyAuthenticated(LABEL)
        file.parentFile?.mkdirs()
        if (!file.createNewFile() && (!isRegular(file) || file.length() != 0L)) {
            throw java.io.IOException("Existing track data requires verification")
        }
        FileOutputStream(file, true).use { it.fd.sync() }
        markSealedOnly(file)
    }

    fun delete(file: File) {
        if (!Files.notExists(file.toPath(), NOFOLLOW_LINKS) && (!isRegular(file) || !file.delete())) {
            throw java.io.IOException(L10n.text("Could not remove encrypted track log"))
        }
        // Intentionally retain the marker. Once this install has migrated to
        // encrypted track logs, a later plaintext file at the same path is
        // never accepted as a legacy downgrade.
    }

    private fun marker(file: File) = File(file.parentFile, ".${file.name}.sealed-only-v1")
    private fun isRegular(file: File) = Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)

    private fun markSealedOnly(file: File) {
        val marker = marker(file)
        if (isRegular(marker)) return
        marker.parentFile?.mkdirs()
        val tmp = File.createTempFile("marker-", ".tmp", marker.parentFile)
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(byteArrayOf(1))
                fos.fd.sync()
            }
            if (!tmp.renameTo(marker) && !isRegular(marker)) {
                throw java.io.IOException(L10n.text("Could not persist track migration marker"))
            }
        } finally {
            tmp.delete()
        }
    }
}
