package com.tacmap.models

import com.tacmap.util.DataKey
import com.tacmap.util.SafeStore
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

class TrackRecorderLifecycleTest {
    private val key = ByteArray(32) { (it + 1).toByte() }
    private val sealed = mutableSetOf<String>()

    @Before fun installTestKey() {
        SafeStore.keyProvider = SafeStore.KeyProvider { key.copyOf() }
        SafeStore.migrationPolicy = object : SafeStore.MigrationPolicy {
            override fun isSealedOnly(label: String) = label in sealed
            override fun markSealedOnly(label: String) { sealed += label }
        }
    }

    @After fun restoreKey() {
        SafeStore.keyProvider = SafeStore.KeyProvider { DataKey.key() }
        SafeStore.migrationPolicy = object : SafeStore.MigrationPolicy {
            override fun isSealedOnly(label: String) = DataKey.isStoreSealedOnly(label)
            override fun markSealedOnly(label: String) = DataKey.markStoreSealedOnly(label)
        }
    }

    private fun beginRecording(recorder: TrackRecorder) {
        assertTrue(recorder.requestStart(LocationAccess.Precise, gpsEnabled = true))
        assertTrue(recorder.prepareStart())
        assertFalse("REC waits for foreground-service activation", recorder.isRecording.value)
        val generation = requireNotNull(recorder.preparedServiceGeneration())
        assertTrue(recorder.onServiceActivated(generation))
        assertTrue(recorder.isRecording.value)
    }

    @Test fun duplicateStartIsIgnoredWhileStartingAndRecording() {
        val file = File(Files.createTempDirectory("recorder-idempotent").toFile(), "recording.ndjson")
        val scheduledTimeouts = mutableListOf<() -> Unit>()
        val recorder = TrackRecorder(
            logFile = file,
            recordingKeyProvider = { key.copyOf() },
            scheduleActivationTimeout = { _, action -> scheduledTimeouts += action },
        )

        assertTrue(recorder.requestStart(LocationAccess.Precise, gpsEnabled = true))
        assertTrue(recorder.prepareStart())
        val generation = requireNotNull(recorder.preparedServiceGeneration())
        assertFalse("a second Activity start must be a no-op", recorder.requestStart(LocationAccess.Precise, true))
        assertFalse("durable preparation must not run twice", recorder.prepareStart())
        assertEquals(1, scheduledTimeouts.size)
        assertEquals(generation, recorder.preparedServiceGeneration())

        assertTrue(recorder.onServiceActivated(generation))
        assertFalse("an active recording must ignore another start", recorder.requestStart(LocationAccess.Precise, true))
        assertFalse(recorder.prepareStart())
        assertTrue(recorder.isRecording.value)
    }

    @Test fun unexpectedServiceDestroyInterruptsAndClearsKeyWithoutRecursiveStop() {
        val file = File(Files.createTempDirectory("recorder-destroyed").toFile(), "recording.ndjson")
        var stopRequests = 0
        val recorder = TrackRecorder(
            logFile = file,
            recordingKeyProvider = { key.copyOf() },
            stopRecordingService = { stopRequests += 1 },
        )
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertTrue(recorder.prepareStart())
        val generation = requireNotNull(recorder.preparedServiceGeneration())
        assertTrue(recorder.onServiceActivated(generation))

        recorder.onServiceDestroyed(generation)

        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        assertFalse(recorder.isRecording.value)
        assertFalse(recorder.hasRetainedRecordingKey())
        assertEquals("onDestroy must not call stopService recursively", 0, stopRequests)
    }

    @Test fun activationTimeoutIsGenerationBoundAndExpectedDestroyIsIgnored() {
        val file = File(Files.createTempDirectory("recorder-timeout").toFile(), "recording.ndjson")
        val scheduledTimeouts = mutableListOf<() -> Unit>()
        var stopRequests = 0
        val recorder = TrackRecorder(
            logFile = file,
            recordingKeyProvider = { key.copyOf() },
            stopRecordingService = { stopRequests += 1 },
            scheduleActivationTimeout = { _, action -> scheduledTimeouts += action },
        )
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertTrue(recorder.prepareStart())
        val firstGeneration = requireNotNull(recorder.preparedServiceGeneration())
        assertTrue(recorder.onServiceActivated(firstGeneration))
        scheduledTimeouts.single().invoke()
        assertTrue("activated sessions ignore their stale watchdog", recorder.isRecording.value)
        assertEquals(0, stopRequests)

        recorder.stop()
        // the recorder stops the service for a user stop now (it knows when thats safe)
        assertEquals(1, stopRequests)
        recorder.onServiceDestroyed(firstGeneration)
        assertEquals(TrackRecordingPhase.Idle, recorder.uiState.value.phase)
        assertEquals("the expected onDestroy must not ask again", 1, stopRequests)

        assertTrue(recorder.discard())
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertTrue(recorder.prepareStart())
        assertEquals(2, scheduledTimeouts.size)
        scheduledTimeouts.last().invoke()

        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        assertFalse(recorder.hasRetainedRecordingKey())
        assertEquals("one for the stop above, one for the timed out start", 2, stopRequests)
    }

    @Test fun startingAnotherOutingKeepsTheStoppedTrackInAnIndependentEncryptedLog() {
        val file = File(Files.createTempDirectory("recorder-lifecycle").toFile(), "recording.ndjson")
        val recorder = TrackRecorder(file)
        beginRecording(recorder)
        val first = TrackPoint(-33.86, 151.21, 10.0, 1_700_000_000_000L)
        recorder.recordPoint(first)
        val encrypted = file.readBytes()
        recorder.stop()

        beginRecording(recorder)
        assertTrue(recorder.points.value.isEmpty())
        val next = TrackPoint(-34.0, 151.22, null, 1_700_010_000_000L)
        recorder.recordPoint(next)
        assertEquals(listOf(next), TrackLog.read(file).points)
        val archived = file.parentFile!!.walk().single { it.isFile && it.readBytes().contentEquals(encrypted) }
        assertEquals(listOf(first), TrackLog.read(archived).points)
        assertFalse(archived.readText().contains("-33.86"))
    }

    @Test fun corruptOrWrongKeyDataCannotLookLikeAnEmptyFileAtStart() {
        val file = File(Files.createTempDirectory("recorder-corrupt").toFile(), "recording.ndjson")
        TrackLog.prepareEmpty(file)
        file.writeText("v1:truncated")
        val recorder = TrackRecorder(file)
        recorder.acknowledgePersistError()
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertFalse(recorder.prepareStart())
        assertEquals("v1:truncated", file.readText())
        assertFalse(recorder.hasRetainedRecordingKey())
    }

    @Test fun partialLegacyDataIsNeverRewrittenWithJustTheSurvivingPoints() {
        val file = File(Files.createTempDirectory("recorder-legacy").toFile(), "recording.ndjson")
        val source = """{"latitude":1.0,"longitude":2.0,"elevationMetres":null,"timeEpochMs":3}
            |{"latitude":""".trimMargin()
        file.writeText(source)
        val recorder = TrackRecorder(file)
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertFalse(recorder.prepareStart())
        assertEquals(source, file.readText())
        assertFalse(recorder.hasRetainedRecordingKey())
    }

    @Test fun activeTrackCannotBeDiscardedWithoutStop() {
        val file = File(Files.createTempDirectory("recorder-active").toFile(), "recording.ndjson")
        val recorder = TrackRecorder(file)
        beginRecording(recorder)
        recorder.recordPoint(TrackPoint(-33.86, 151.21, null, 1_700_000_000_000L))

        assertFalse(recorder.discard())
        assertEquals(
            com.tacmap.localization.Messages.trackStopBeforeDiscardMessage(),
            recorder.persistError.value,
        )
        recorder.acknowledgePersistError()
        assertEquals(null, recorder.persistError.value)
        assertTrue(recorder.isRecording.value)
        assertTrue(file.exists())
        assertTrue(recorder.points.value.isNotEmpty())
    }

    @Test fun normalStopAndInterruptedRecordingRemainDistinguishableAfterRelaunch() {
        val file = File(Files.createTempDirectory("recorder-relaunch").toFile(), "recording.ndjson")
        val original = TrackRecorder(file)
        beginRecording(original)
        val first = TrackPoint(-33.86, 151.21, 10.0, 1_700_000_000_000L)
        original.recordPoint(first)
        original.stop()
        val reopened = TrackRecorder(file)
        assertFalse(reopened.recovered.value)
        assertEquals(listOf(first), reopened.points.value)
        beginRecording(reopened)
        val next = first.copy(latitude = -34.0, timeEpochMs = first.timeEpochMs + 10_000)
        reopened.recordPoint(next)
        val interrupted = TrackRecorder(file)
        assertTrue(interrupted.recovered.value)
        assertEquals(listOf(next), interrupted.points.value)
        beginRecording(interrupted)
        assertTrue(interrupted.points.value.isEmpty())
    }

    @Test fun tamperAfterStopCannotBeArchivedAsAValidTrackOrOverwritten() {
        val file = File(Files.createTempDirectory("recorder-tampered").toFile(), "recording.ndjson")
        val recorder = TrackRecorder(file)
        beginRecording(recorder)
        recorder.recordPoint(TrackPoint(-33.86, 151.21, 10.0, 1_700_000_000_000L))
        recorder.recordPoint(TrackPoint(-33.85, 151.21, 10.0, 1_700_000_050_000L))
        recorder.stop()
        file.writeText(file.readLines().first() + "\n")
        val shortened = file.readText()
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertFalse(recorder.prepareStart())
        val reopened = TrackRecorder(file)
        assertTrue(reopened.requestStart(LocationAccess.Precise, true))
        assertFalse(reopened.prepareStart())
        assertEquals(shortened, file.readText())
    }

    @Test fun missionKeyLockKeepsAuthorizedSessionAndAppendNeverReacquiresGlobalKey() {
        val file = File(Files.createTempDirectory("recorder-background").toFile(), "recording.ndjson")
        val recorder = TrackRecorder(file) { key.copyOf() }
        beginRecording(recorder)

        SafeStore.keyProvider = SafeStore.KeyProvider {
            throw AssertionError("global key must stay locked during background append")
        }
        recorder.onMissionKeyLock()
        recorder.recordPoint(TrackPoint(-33.86, 151.21, null, 1_700_000_000_000L))

        assertTrue(recorder.isRecording.value)
        assertEquals(1, recorder.points.value.size)
        assertTrue(recorder.hasRetainedRecordingKey())
    }

    @Test fun retainedKeyClearsOnStopFailureDiscardAndPermissionLoss() {
        fun prepared(name: String) = TrackRecorder(
            File(Files.createTempDirectory(name).toFile(), "recording.ndjson")
        ) { key.copyOf() }

        val stopped = prepared("recorder-stop")
        beginRecording(stopped)
        stopped.stop()
        assertFalse(stopped.hasRetainedRecordingKey())

        val failed = prepared("recorder-fail")
        beginRecording(failed)
        val failure = com.tacmap.localization.Messages.recordingStartFailedMessage("100% {1}")
        failed.failRecording(failure, TrackRecordingSettingsTarget.AppPermissions)
        org.junit.Assert.assertSame(failure, failed.persistError.value)
        org.junit.Assert.assertSame(failure, failed.uiState.value.pendingMessage)
        assertEquals(TrackRecordingSettingsTarget.AppPermissions, failed.uiState.value.settingsTarget)
        assertFalse(failed.hasRetainedRecordingKey())

        val discarded = prepared("recorder-discard")
        beginRecording(discarded)
        discarded.stop()
        assertTrue(discarded.discard())
        assertFalse(discarded.hasRetainedRecordingKey())

        val revoked = prepared("recorder-revoked")
        beginRecording(revoked)
        revoked.onLocationAccessChanged(LocationAccess.ApproximateOnly)
        assertFalse(revoked.hasRetainedRecordingKey())
        assertFalse(revoked.isRecording.value)
    }

    // the recorder keeps its own copy of the key so it can write behind the lock. theres no
    // api for the bytes (on purpose), so reach in for the array itself
    private fun sessionKeyCopy(recorder: TrackRecorder): ByteArray {
        val session = TrackRecorder::class.java.getDeclaredField("session").apply { isAccessible = true }
            .get(recorder)
        return session.javaClass.getDeclaredField("key").apply { isAccessible = true }.get(session) as ByteArray
    }

    private val aFix = TrackPoint(-33.86, 151.21, null, 1_700_000_000_000L)

    @Test fun sessionKeyCopyIsZeroedOnEveryWayOut() {
        fun recording(name: String): Pair<TrackRecorder, ByteArray> {
            val recorder = TrackRecorder(
                File(Files.createTempDirectory(name).toFile(), "recording.ndjson")
            ) { key.copyOf() }
            beginRecording(recorder)
            recorder.recordPoint(aFix)
            val copy = sessionKeyCopy(recorder)
            assertTrue("the copy is live while recording", copy.contentEquals(key))
            return recorder to copy
        }
        fun assertWiped(way: String, copy: ByteArray) = assertTrue(way, copy.all { it == 0.toByte() })

        recording("wipe-stop").let { (recorder, copy) ->
            recorder.stop()
            assertWiped("stop", copy)
        }
        recording("wipe-fail").let { (recorder, copy) ->
            recorder.failRecording(com.tacmap.localization.Messages.recordingStartFailedMessage("x"))
            assertWiped("failure", copy)
        }
        recording("wipe-revoked").let { (recorder, copy) ->
            recorder.onLocationAccessChanged(LocationAccess.ApproximateOnly)
            assertWiped("permission loss", copy)
        }
        recording("wipe-service").let { (recorder, copy) ->
            recorder.onServiceDestroyed(requireNotNull(recorder.requestedServiceGeneration()))
            assertWiped("service death", copy)
        }
    }

    @Test fun keyCopyCountsAsRetainedUntilTheQueuedCloseHasWipedIt() {
        val queued = ArrayDeque<Runnable>()
        var hold = false
        val recorder = TrackRecorder(
            logFile = File(Files.createTempDirectory("recorder-close-queue").toFile(), "recording.ndjson"),
            worker = Executor { if (hold) queued += it else it.run() },
            recordingKeyProvider = { key.copyOf() },
        )
        beginRecording(recorder)
        recorder.recordPoint(aFix)
        val copy = sessionKeyCopy(recorder)

        hold = true
        recorder.stop()
        assertTrue("the close job hasnt run, so the copy is still there", copy.contentEquals(key))
        assertTrue("and has to be reported", recorder.hasRetainedRecordingKey())

        hold = false
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertTrue(copy.all { it == 0.toByte() })
        assertFalse(recorder.hasRetainedRecordingKey())
    }

    /** Reject new work without dropping anything the writer already accepted. */
    private inner class Recording {
        val file = File(Files.createTempDirectory("recorder-rejected").toFile(), "recording.ndjson")
        val queued = ArrayDeque<Runnable>()
        var reject = false
        var stops = 0
        var awake = 0
        val recorder = TrackRecorder(
            logFile = file,
            worker = Executor { if (reject) throw RejectedExecutionException() else queued.addLast(it) },
            stopRecordingService = { stops++ },
            holdAwake = { awake++; { awake-- } },
        )

        init {
            queued.removeFirst().run() // initial recovery
            beginRecording(recorder)
        }

        val copy = sessionKeyCopy(recorder)

        fun assertReleased() {
            assertEquals(0, awake)
            assertFalse(recorder.isRecording.value)
            assertFalse(recorder.savingTrack.value)
            assertFalse(recorder.hasRetainedRecordingKey())
            assertTrue(copy.all { it == 0.toByte() })
        }
    }

    @Test fun rejectedCloseWithoutPendingWritesWipesTheKeyAndStopsTheService() = with(Recording()) {
        recorder.recordPoint(aFix)
        queued.removeFirst().run()
        reject = true
        recorder.stop()

        assertEquals(1, stops)
        assertReleased()
        assertFalse("no summary I/O on the caller", File(file.path + ".summary").exists())
        reject = false
        val saved = recorder.savedTracks.value.single()
        var exported: List<TrackPoint>? = null
        recorder.loadForExport(saved) { exported = it }
        queued.removeFirst().run()
        assertEquals(listOf(aFix), exported)
        assertEquals(listOf(aFix), TrackRecorder(file).points.value)
    }

    @Test fun rejectedCloseOnServiceDeathDoesNotStopTheServiceRecursively() = with(Recording()) {
        reject = true
        recorder.onServiceDestroyed(requireNotNull(recorder.requestedServiceGeneration()))
        assertEquals(0, stops)
        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        assertReleased()
        assertTrue(recorder.savedTracks.value.isEmpty())
    }

    @Test fun rejectedCloseLetsEveryAcceptedFixFinishBeforeWipingTheKey() = with(Recording()) {
        val next = aFix.copy(latitude = -33.85, timeEpochMs = aFix.timeEpochMs + 1_000)
        recorder.recordPoint(aFix)
        recorder.recordPoint(next)
        reject = true
        recorder.onLocationAccessChanged(LocationAccess.Denied)

        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        assertEquals(1, stops)
        assertFalse(recorder.isRecording.value)
        assertTrue(recorder.savingTrack.value)
        assertTrue(recorder.hasRetainedRecordingKey())
        queued.removeFirst().run()
        assertTrue("the second fix still needs the key", copy.contentEquals(key))
        assertEquals(1, awake)
        queued.removeFirst().run()
        assertReleased()
        assertEquals(SavedTrack.Status.Recovered, recorder.savedTracks.value.single().status)
        assertEquals(listOf(aFix, next), TrackRecorder(file).points.value)
    }

    @Test fun rejectedFixCannotLeaveAnExtraHoldOrStrandTheRejectedClose() = with(Recording()) {
        recorder.recordPoint(aFix)
        reject = true
        recorder.recordPoint(aFix.copy(latitude = -33.85))

        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        assertEquals(1, stops)
        assertEquals("only the accepted fix holds the CPU", 1, awake)
        queued.removeFirst().run()
        assertReleased()
        assertEquals(listOf(aFix), TrackRecorder(file).points.value)
    }

    @Test fun acceptedFixKeepsTheCpuAwakeUntilItsAppendHasRun() {
        val queued = ArrayDeque<Runnable>()
        var hold = false
        var taken = 0
        var released = 0
        val recorder = TrackRecorder(
            logFile = File(Files.createTempDirectory("recorder-awake").toFile(), "recording.ndjson"),
            worker = Executor { if (hold) queued += it else it.run() },
            holdAwake = { taken++; { released++ } },
            recordingKeyProvider = { key.copyOf() },
        )
        beginRecording(recorder)

        hold = true
        recorder.recordPoint(aFix)
        assertEquals(1, taken)
        assertEquals("the append is still queued", 0, released)

        queued.removeFirst().run()
        assertEquals(1, recorder.points.value.size)
        assertEquals(1, released)
    }

    @Test fun fixThatIsNotWrittenStillLetsGoOfTheCpu() {
        var taken = 0
        var released = 0
        val recorder = TrackRecorder(
            logFile = File(Files.createTempDirectory("recorder-awake-skip").toFile(), "recording.ndjson"),
            holdAwake = { taken++; { released++ } },
            recordingKeyProvider = { key.copyOf() },
        )
        recorder.recordPoint(aFix)
        assertEquals("nothing is recording, so nothing is queued", 0, taken)

        beginRecording(recorder)
        recorder.recordPoint(TrackPoint(91.0, 151.21, null, 1_700_000_000_000L))
        assertEquals("an impossible fix is dropped before the queue", 0, taken)

        recorder.recordPoint(aFix)
        // closer than the minimum spacing, the worker throws this one away
        recorder.recordPoint(aFix.copy(timeEpochMs = aFix.timeEpochMs + 1_000))
        assertEquals(1, recorder.points.value.size)
        assertEquals(2, taken)
        assertEquals(2, released)
    }

    @Test fun keyIsNotCapturedWhenDurableStartPreparationIsRejected() {
        val file = File(Files.createTempDirectory("recorder-no-key").toFile(), "recording.ndjson")
        TrackLog.prepareEmpty(file)
        TrackLog.append(
            file,
            TrackPoint(-33.86, 151.21, null, 1_700_000_000_000L),
            key,
        )
        file.appendText("v1:torn")
        var keyRequests = 0
        val recorder = TrackRecorder(file) {
            keyRequests += 1
            key.copyOf()
        }

        assertTrue(recorder.requestStart(LocationAccess.Precise, gpsEnabled = true))
        assertFalse(recorder.prepareStart())
        assertEquals(0, keyRequests)
        assertFalse(recorder.hasRetainedRecordingKey())
    }
}
