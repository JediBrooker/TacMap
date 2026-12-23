package com.tacmap.models

import com.tacmap.util.SafeStore
import com.tacmap.util.SealedEnvelope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/** Only summaries stay in memory. Coordinates are opened for the selected outing. */
@Serializable
data class SavedTrack(
    val id: String,
    val startEpochMs: Long,
    val durationMillis: Long,
    val distanceMetres: Double,
    val pointCount: Int,
    val status: Status,
) {
    enum class Status { Recording, Saved, Recovered }

    companion object {
        internal fun from(
            id: String,
            points: List<TrackPoint>,
            status: Status,
            distance: Double = points.zipWithNextDistance(),
        ) = SavedTrack(
            id = id,
            startEpochMs = points.first().timeEpochMs,
            durationMillis = (points.last().timeEpochMs - points.first().timeEpochMs).coerceAtLeast(0),
            distanceMetres = distance,
            pointCount = points.size,
            status = status,
        )

        private fun List<TrackPoint>.zipWithNextDistance(): Double {
            var metres = 0.0
            for (i in 1 until size) metres += this[i - 1].distanceTo(this[i])
            return metres
        }
    }
}

/**
 * A sealed receipt binds the summary to the exact ciphertext of a completed
 * log. Archive by moving that log unchanged within app storage. Its move is
 * the commit point. A failed move leaves the current track recoverable.
 */
internal class SavedTrackStore(
    private val current: File,
    private val syncDirectory: (File) -> Unit = {},
) {
    @Serializable
    data class Receipt(val track: SavedTrack, val fingerprint: String)

    /** An archived log that wont open. Just enough to show a row and let the user bin it. */
    data class Unreadable(val name: String, val modifiedEpochMs: Long, val bytes: Long)

    data class Library(
        val tracks: List<SavedTrack> = emptyList(),
        val unreadable: List<Unreadable> = emptyList(),
        /** The folder itself couldnt be listed, so this says nothing about whats in it. */
        val failed: Boolean = false,
    )

    private val directory = File(current.parentFile, "saved")
    private fun summary(file: File) = File(file.parentFile, file.name + ".summary")
    // a summary renamed to this means "the user confirmed deleting this outing, finish it"
    private fun removal(file: File) = File(file.parentFile, file.name + ".removing")
    private fun archiveFile(id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(directory, "$id.ndjson")
    }

    private fun requireDirectory() {
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) throw IOException("Invalid track directory")
    }

    private fun readReceipt(file: File, key: ByteArray): Receipt {
        val metadata = summary(file)
        if (!Files.isRegularFile(metadata.toPath(), NOFOLLOW_LINKS) || metadata.length() !in 1..4096L) {
            throw IOException("Invalid track summary")
        }
        val bytes = SealedEnvelope.openFile(key, metadata.readBytes(), LABEL) ?: throw IOException("Invalid track summary")
        val receipt = Json.decodeFromString(Receipt.serializer(), bytes.toString(Charsets.UTF_8))
        val track = receipt.track
        require(track.status != SavedTrack.Status.Recording && track.pointCount > 0)
        require(track.distanceMetres.isFinite() && track.distanceMetres >= 0 && track.durationMillis >= 0)
        require(file == current || archiveFile(track.id) == file)
        return receipt
    }

    /** An orphaned current receipt is valid only after a completed archive rename. */
    fun currentReceipt(key: ByteArray): Receipt? {
        if (Files.notExists(summary(current).toPath(), NOFOLLOW_LINKS)) return null
        val receipt = readReceipt(current, key)
        if (!Files.notExists(current.toPath(), NOFOLLOW_LINKS)) return receipt
        requireDirectory()
        val archived = archiveFile(receipt.track.id)
        check(readReceipt(archived, key) == receipt)
        verify(archived, receipt)
        Files.delete(summary(current).toPath())
        return null
    }

    fun saveReceipt(receipt: Receipt, key: ByteArray) {
        verify(current, receipt)
        writeReceipt(current, receipt, key)
    }

    /** Just the summary write, for a caller that has already checked the log bytes itself. */
    fun writeCurrentReceipt(receipt: Receipt, key: ByteArray) = writeReceipt(current, receipt, key)

    private fun writeReceipt(file: File, receipt: Receipt, key: ByteArray) {
        val target = summary(file)
        if (!Files.notExists(target.toPath(), NOFOLLOW_LINKS)) {
            check(readReceipt(file, key) == receipt)
            return
        }
        val bytes = Json.encodeToString(Receipt.serializer(), receipt).toByteArray()
        val temporary = File.createTempFile("summary-", ".tmp", file.parentFile)
        try {
            FileOutputStream(temporary).use { out ->
                out.write(SealedEnvelope.sealFile(key, bytes, LABEL))
                out.fd.sync()
            }
            Files.move(temporary.toPath(), target.toPath(), ATOMIC_MOVE)
        } finally {
            temporary.delete()
        }
    }

    private fun digest(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return Base64.getEncoder().encodeToString(digest.digest())
    }

    private fun verify(file: File, receipt: Receipt) {
        if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) || file.length() <= 0) {
            throw IOException("Invalid track log")
        }
        check(digest(file) == receipt.fingerprint)
    }

    /** The current log is still byte for byte what this receipt certified. No key involved. */
    fun verifyCurrent(receipt: Receipt) = verify(current, receipt)

    /** Digest of whatever sits at the log path, null when nothing does. No key involved. */
    fun currentFingerprint(): String? {
        if (Files.notExists(current.toPath(), NOFOLLOW_LINKS)) return null
        if (!Files.isRegularFile(current.toPath(), NOFOLLOW_LINKS)) throw IOException("Invalid track log")
        return digest(current)
    }

    class CurrentLogChanged(cause: Exception) : IOException(cause)

    fun archive(receipt: Receipt, key: ByteArray) {
        try {
            check(currentReceipt(key) == receipt)
            verify(current, receipt)
        } catch (failure: Exception) {
            throw CurrentLogChanged(failure)
        }
        // the listing reports a summary that has no log, so it must never see this half way
        synchronized(archiveLock) {
            directory.mkdirs()
            requireDirectory()
            val destination = archiveFile(receipt.track.id)
            check(Files.notExists(destination.toPath(), NOFOLLOW_LINKS))
            writeReceipt(destination, receipt, key)
            Files.move(current.toPath(), destination.toPath(), ATOMIC_MOVE)
        }
        // A crash between these operations is resolved by currentReceipt on reload.
        summary(current).delete()
    }

    /**
     * Make the archive move stick before anything new gets created at the old path. Without
     * it f2fs can come back from a power cut with the new (fsync'd) log and no trace of the
     * rename, ie the previous outing is just gone. Called before every new log, not only
     * right after a move: a sync that failed last time, or a process that died between the
     * move and the sync, still owes it.
     */
    fun syncArchive() {
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) return
        syncDirectory(directory)
        current.parentFile?.let(syncDirectory)
    }

    /**
     * Lists from the sealed summaries alone. Hashing every log here made opening the list
     * cost as much as the users whole history, so the digest gets checked when a track is
     * actually exported or removed instead. suspect = names that already failed that check.
     *
     * Anything that wont open is kept and reported as its own row (it can be deleted from
     * there), including a summary whose log has gone missing. The two things that do get
     * tidied are ours to tidy: a delete the user confirmed that died half way, and temp files.
     */
    fun library(key: ByteArray, suspect: Set<String> = emptySet()): Library {
        synchronized(archiveLock) {
            if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) return Library()
            requireDirectory()
            finishRemovals(directory.listFiles() ?: throw IOException("Cannot open saved tracks"))
            val files = directory.listFiles() ?: throw IOException("Cannot open saved tracks")
            val logs = files.filter { it.extension == "ndjson" }
            val tracks = mutableListOf<SavedTrack>()
            val unreadable = mutableListOf<Unreadable>()
            for (file in logs) {
                val track = try {
                    check(file.name !in suspect)
                    check(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() > 0)
                    readReceipt(file, key).track
                } catch (_: Exception) {
                    null
                }
                if (track != null) tracks += track
                else unreadable += Unreadable(file.name, file.lastModified(), file.length())
            }
            // A summary with no log. Normally thats a lost log and worth reporting, the one
            // innocent case is an archive that got as far as its summary and no further: the
            // log is then still the current one and the next start finishes the move.
            val inFlight = try {
                if (Files.notExists(summary(current).toPath(), NOFOLLOW_LINKS)) null else readReceipt(current, key)
            } catch (_: Exception) {
                null
            }
            val names = logs.map { it.name }.toSet()
            for (file in files) {
                val log = file.name.removeSuffix(".summary")
                if (!file.name.endsWith(".ndjson.summary") || log in names) continue
                val receipt = try {
                    readReceipt(File(directory, log), key)
                } catch (_: Exception) {
                    null
                }
                if (receipt == null || receipt != inFlight) unreadable += Unreadable(log, file.lastModified(), 0)
            }
            return Library(
                tracks.sortedByDescending { it.startEpochMs },
                unreadable.sortedByDescending { it.modifiedEpochMs },
            )
        }
    }

    // Caller holds the lock. A .removing marker is a delete the user already confirmed, so
    // whatever is left of that outing goes. Temp files are just a summary write that died.
    private fun finishRemovals(files: Array<File>) {
        for (file in files) {
            if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) continue
            if (file.name.endsWith(".ndjson.removing")) {
                TrackLog.delete(File(directory, file.name.removeSuffix(".removing")))
                file.delete()
            } else if (file.name.startsWith("summary-") && file.name.endsWith(".tmp")) {
                file.delete()
            }
        }
    }

    /** held = a receipt the caller already has in memory, for a current log whose summary never got written. */
    fun points(track: SavedTrack, isCurrent: Boolean, key: ByteArray, held: Receipt? = null): List<TrackPoint> {
        val file = fileFor(track, isCurrent)
        val receipt = held ?: readReceipt(file, key)
        check(receipt.track == track && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS))
        val decoded = TrackLog.decode(file, key, sealedOnly = true)
        check(!decoded.hadInvalidLines && decoded.fingerprint == receipt.fingerprint)
        check(decoded.points.size == track.pointCount)
        return decoded.points
    }

    /** Does this archived outing still open and match the digest in its summary? */
    fun isIntact(track: SavedTrack, key: ByteArray): Boolean = try {
        val file = fileFor(track, isCurrent = false)
        val receipt = readReceipt(file, key)
        check(receipt.track == track)
        verify(file, receipt)
        true
    } catch (_: Exception) {
        false
    }

    fun remove(track: SavedTrack, isCurrent: Boolean, key: ByteArray) {
        synchronized(archiveLock) {
            val file = fileFor(track, isCurrent)
            val receipt = readReceipt(file, key)
            check(receipt.track == track)
            verify(file, receipt)
            if (isCurrent) removeCurrentFiles() else removeArchived(file)
        }
    }

    /**
     * Bin the current log on the strength of the receipt the caller already holds, which is
     * what the user was shown. No key, so a lock landing between the confirm tap and the
     * delete cant quietly undo it.
     */
    fun removeCurrent(held: Receipt) {
        verify(current, held)
        removeCurrentFiles()
    }

    /** Same for a log that never got a receipt. It only goes if its still the bytes the user saw. */
    fun removeCurrentUnverified(shown: String?) {
        check(currentFingerprint() == shown)
        removeCurrentFiles()
    }

    /**
     * Bin an archive entry the user was told is unreadable. There is no receipt to hold it
     * to, so the file name is the identity. Leaves it alone and returns false if it reads
     * fine after all, a flaky listing must not talk anyone into deleting a good track.
     */
    fun removeUnreadable(name: String, key: ByteArray): Boolean {
        synchronized(archiveLock) {
            requireDirectory()
            require(name.endsWith(".ndjson") && File(name).name == name) { "Invalid track name" }
            val file = File(directory, name)
            val healthy = try {
                verify(file, readReceipt(file, key))
                true
            } catch (_: Exception) {
                false
            }
            if (healthy) return false
            // never recurse and never follow a link
            if (Files.isDirectory(file.toPath(), NOFOLLOW_LINKS)) throw IOException("Invalid track log")
            Files.deleteIfExists(file.toPath())
            Files.deleteIfExists(summary(file).toPath())
            Files.deleteIfExists(removal(file).toPath())
            return true
        }
    }

    private fun fileFor(track: SavedTrack, isCurrent: Boolean): File {
        if (isCurrent) return current
        requireDirectory()
        return archiveFile(track.id)
    }

    /** Used for an explicit discard of the current log, including an incomplete recovery. */
    fun discardCurrent() = removeCurrentFiles()

    // Summary first here. If we die half way the log is still there and comes back as a
    // recovered track, which beats a summary describing a log that no longer exists.
    private fun removeCurrentFiles() {
        Files.deleteIfExists(summary(current).toPath())
        TrackLog.delete(current)
    }

    // In the archive a half finished delete must not come back as a track, or as a row
    // nagging about a file that wont open. Renaming the summary is the point of no return:
    // from there the next listing finishes the job (finishRemovals).
    private fun removeArchived(file: File) {
        val marker = removal(file)
        Files.move(summary(file).toPath(), marker.toPath(), ATOMIC_MOVE)
        TrackLog.delete(file)
        Files.deleteIfExists(marker.toPath())
    }

    companion object {
        private const val LABEL = "tracks/recording.ndjson.summary"

        // One lock for the whole saved folder. The recorder lists and archives from
        // different threads, and a half finished archive looks exactly like a leftover.
        private val archiveLock = Any()

        inline fun <T> withKey(action: (ByteArray) -> T): T {
            val key = SafeStore.keyProvider.key()
            return try {
                action(key)
            } finally {
                key.fill(0)
            }
        }
    }
}
