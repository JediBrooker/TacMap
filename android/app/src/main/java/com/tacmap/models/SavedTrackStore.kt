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
internal class SavedTrackStore(private val current: File) {
    @Serializable
    data class Receipt(val track: SavedTrack, val fingerprint: String)
    data class Library(val tracks: List<SavedTrack> = emptyList(), val unreadable: Boolean = false)

    private val directory = File(current.parentFile, "saved")
    private fun summary(file: File) = File(file.parentFile, file.name + ".summary")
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

    private fun verify(file: File, receipt: Receipt) {
        if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) || file.length() <= 0) {
            throw IOException("Invalid track log")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        check(Base64.getEncoder().encodeToString(digest.digest()) == receipt.fingerprint)
    }

    class CurrentLogChanged(cause: Exception) : IOException(cause)

    fun archive(receipt: Receipt, key: ByteArray) {
        try {
            check(currentReceipt(key) == receipt)
            verify(current, receipt)
        } catch (failure: Exception) {
            throw CurrentLogChanged(failure)
        }
        directory.mkdirs()
        requireDirectory()
        val destination = archiveFile(receipt.track.id)
        check(Files.notExists(destination.toPath(), NOFOLLOW_LINKS))
        writeReceipt(destination, receipt, key)
        Files.move(current.toPath(), destination.toPath(), ATOMIC_MOVE)
        // A crash between these operations is resolved by currentReceipt on reload.
        summary(current).delete()
    }

    fun library(key: ByteArray): Library {
        if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) return Library()
        requireDirectory()
        var unreadable = false
        val files = directory.listFiles() ?: throw IOException("Cannot open saved tracks")
        val tracks = files.filter { it.extension == "ndjson" }.mapNotNull { file ->
            try {
                val receipt = readReceipt(file, key)
                verify(file, receipt)
                receipt.track
            } catch (_: Exception) {
                unreadable = true
                null
            }
        }
        return Library(tracks.sortedByDescending { it.startEpochMs }, unreadable)
    }

    fun points(track: SavedTrack, isCurrent: Boolean, key: ByteArray): List<TrackPoint> {
        val file = fileFor(track, isCurrent)
        val receipt = readReceipt(file, key)
        check(receipt.track == track && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS))
        val decoded = TrackLog.decode(file, key, sealedOnly = true)
        check(!decoded.hadInvalidLines && decoded.fingerprint == receipt.fingerprint)
        check(decoded.points.size == track.pointCount)
        return decoded.points
    }

    fun remove(track: SavedTrack, isCurrent: Boolean, key: ByteArray) {
        val file = fileFor(track, isCurrent)
        val receipt = readReceipt(file, key)
        check(receipt.track == track)
        verify(file, receipt)
        removeFiles(file)
    }

    private fun fileFor(track: SavedTrack, isCurrent: Boolean): File {
        if (isCurrent) return current
        requireDirectory()
        return archiveFile(track.id)
    }

    /** Used for an explicit discard of the current log, including an incomplete recovery. */
    fun discardCurrent() = removeFiles(current)

    private fun removeFiles(file: File) {
        Files.deleteIfExists(summary(file).toPath())
        TrackLog.delete(file)
    }

    companion object {
        private const val LABEL = "tracks/recording.ndjson.summary"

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
