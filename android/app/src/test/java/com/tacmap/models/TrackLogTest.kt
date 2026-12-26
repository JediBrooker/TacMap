package com.tacmap.models

import com.tacmap.util.DataKey
import com.tacmap.util.SafeStore
import com.tacmap.util.SealedEnvelope
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TrackLogTest {

    private val testKey = ByteArray(32) { it.toByte() }
    private val sealedLabels = mutableSetOf<String>()

    @Before fun installTestKey() {
        SafeStore.keyProvider = SafeStore.KeyProvider { testKey.copyOf() }
        SafeStore.migrationPolicy = object : SafeStore.MigrationPolicy {
            override fun isSealedOnly(label: String) = label in sealedLabels
            override fun markSealedOnly(label: String) { sealedLabels += label }
        }
    }

    @After fun restoreKeyProvider() {
        SafeStore.keyProvider = SafeStore.KeyProvider { DataKey.key() }
        SafeStore.migrationPolicy = object : SafeStore.MigrationPolicy {
            override fun isSealedOnly(label: String) = DataKey.isStoreSealedOnly(label)
            override fun markSealedOnly(label: String) = DataKey.markStoreSealedOnly(label)
        }
    }

    private fun tempFile(): File = File(Files.createTempDirectory("tracklog").toFile(), "recording.ndjson")

    private fun preparedFile(): File = tempFile().also(TrackLog::prepareEmpty)

    private fun append(file: File, point: TrackPoint) = TrackLog.append(file, point, testKey)

    private fun pt(i: Int) = TrackPoint(
        latitude = 50.0 + i * 0.001,
        longitude = -1.0 - i * 0.001,
        elevationMetres = if (i % 2 == 0) 100.0 + i else null,
        timeEpochMs = 1_700_000_000_000L + i * 1000
    )

    @Test fun appendThenReadRecoversEveryPoint() {
        val f = preparedFile()
        val points = (0 until 25).map { pt(it) }
        points.forEach { append(f, it) }
        // Simulate a fresh process reading the log after a crash.
        val recovered = TrackLog.read(f)
        assertEquals(points, recovered.points)
        assertFalse(recovered.hadLegacyLines)
    }

    @Test fun writeThatFailsHalfWayIsRolledBack() {
        val f = preparedFile()
        append(f, pt(0))
        val before = f.readBytes()

        // what a disk filling up mid record looks like: some of the bytes land, then it throws
        val failure = runCatching {
            TrackLog.appendDurably(f, "v1:half-a-record\n".toByteArray()) { out, data ->
                out.write(data, 0, data.size / 2)
                throw java.io.IOException("No space left on device")
            }
        }
        assertTrue(failure.isFailure)
        assertTrue("the torn half must not stay at the tail", before.contentEquals(f.readBytes()))

        append(f, pt(1))
        val recovered = TrackLog.read(f)
        assertEquals(listOf(pt(0), pt(1)), recovered.points)
        assertFalse(recovered.hadInvalidLines)
    }

    @Test fun everyLineOnDiskIsSealed() {
        val f = preparedFile()
        (0 until 3).forEach { append(f, it.let(::pt)) }
        val lines = f.readLines().filter { it.isNotBlank() }
        assertEquals(3, lines.size)
        assertTrue("every line sealed", lines.all { SealedEnvelope.isSealedLine(it) })
        assertFalse("no coordinate in the clear", f.readText().contains("50.0"))
    }

    @Test fun readMissingFileIsEmpty() {
        assertTrue(TrackLog.read(File("/nonexistent/does/not/exist.ndjson")).points.isEmpty())
    }

    @Test fun preparingAnEmptyLogCanNeverReplacePriorPoints() {
        val f = preparedFile()
        (0 until 5).forEach { append(f, pt(it)) }
        assertTrue(runCatching { TrackLog.prepareEmpty(f) }.exceptionOrNull() is java.io.IOException)
        assertEquals((0 until 5).map { pt(it) }, TrackLog.read(f).points)
    }

    @Test fun largeLogAndTornFinalLineRecoverAcrossBufferBoundaries() {
        val f = preparedFile()
        append(f, pt(1))
        val sealed = f.readText()
        f.writeText(sealed.repeat(800) + "v1:partial")
        val result = TrackLog.read(f)
        assertTrue(result.hadInvalidLines)
        assertEquals(List(800) { pt(1) }, result.points)
    }

    @Test fun overlongRecordIsRejectedWithoutReplacingTheOriginal() {
        val f = preparedFile()
        f.writeText("v1:" + "a".repeat(100_000))
        val original = f.length()
        assertTrue(runCatching { TrackLog.read(f) }.exceptionOrNull() is java.io.IOException)
        assertEquals(original, f.length())
    }

    @Test fun tornFinalLineIsSkippedAndEarlierPointsSurvive() {
        val f = preparedFile()
        append(f, pt(1))
        append(f, pt(2))
        // Interrupted append: half a sealed line, no newline.
        f.appendText("v1:DAwMDAwMDAwMDAwMj5F3mCpw")
        val recovered = TrackLog.read(f)
        assertEquals("one bad line costs one fix, not the track", listOf(pt(1), pt(2)), recovered.points)
    }

    @Test fun corruptedMiddleLineDoesNotInvalidateTheTail() {
        // This is why we don't bind the line index into the AAD. Flip a byte in
        // line 2 and lines 3..5 must still open.
        val f = preparedFile()
        (1..5).forEach { append(f, pt(it)) }
        val lines = f.readLines().toMutableList()
        lines[1] = lines[1].dropLast(4) + "AAAA"
        f.writeText(lines.joinToString("\n") + "\n")

        val recovered = TrackLog.read(f)
        assertEquals(listOf(pt(1), pt(3), pt(4), pt(5)), recovered.points)
    }

    @Test fun legacyPlaintextLogIsReadAndFlaggedForReseal() {
        val f = tempFile()
        val json = Json { ignoreUnknownKeys = true }
        val legacy = (1..3).map { pt(it) }
        f.writeText(legacy.joinToString("\n") { json.encodeToString(TrackPoint.serializer(), it) } + "\n")

        val recovered = TrackLog.read(f)
        assertEquals(legacy, recovered.points)
        assertTrue("caller must know to re-seal", recovered.hadLegacyLines)

        TrackLog.reseal(f, recovered.points)
        val after = TrackLog.read(f)
        assertEquals(legacy, after.points)
        assertFalse(after.hadLegacyLines)
        assertTrue(f.readLines().filter { it.isNotBlank() }.all { SealedEnvelope.isSealedLine(it) })
    }

    @Test fun plaintextDowngradeIsRejectedAfterReseal() {
        val f = tempFile()
        val json = Json { ignoreUnknownKeys = true }
        f.writeText(json.encodeToString(TrackPoint.serializer(), pt(1)) + "\n")
        val recovered = TrackLog.read(f)
        TrackLog.reseal(f, recovered.points)
        f.writeText(json.encodeToString(TrackPoint.serializer(), pt(2)) + "\n")
        val failure = runCatching { TrackLog.read(f) }.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
    }

    @Test fun lineFromAnotherStoreDoesNotOpen() {
        val f = tempFile()
        // A sealed line whose AAD says it belongs to waypoints, dropped into the track log.
        val alien = SealedEnvelope.sealLine(testKey, """{"latitude":1.0}""".toByteArray(), "waypoints.json")
        f.writeText(alien + "\n")
        assertTrue(TrackLog.read(f).points.isEmpty())
    }

    @Test fun preparedAppendUsesExplicitKeyWithoutCallingGlobalProvider() {
        val f = preparedFile()
        SafeStore.keyProvider = SafeStore.KeyProvider {
            throw AssertionError("background append must not reacquire the global key")
        }

        append(f, pt(7))

        SafeStore.keyProvider = SafeStore.KeyProvider { testKey.copyOf() }
        assertEquals(listOf(pt(7)), TrackLog.read(f).points)
    }

    @Test fun appendRefusesAFileWithoutDurablePreparationMarker() {
        val failure = runCatching { append(tempFile(), pt(1)) }.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
    }

    @Test fun anUnusableMarkerPreventsActivationBeforeTheFirstFix() {
        val file = tempFile()
        check(File(file.parentFile, ".recording.ndjson.sealed-only-v1").mkdir())
        assertTrue(runCatching { TrackLog.prepareEmpty(file) }.isFailure)
    }
}
