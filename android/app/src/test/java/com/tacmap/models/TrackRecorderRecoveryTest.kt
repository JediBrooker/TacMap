package com.tacmap.models

import com.tacmap.localization.Messages
import com.tacmap.util.DataKey
import com.tacmap.util.SafeStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor

/**
 * What happens to a track when something goes wrong around it: a record that wont open, a
 * summary that wont write, a lock landing at a bad moment. The rule all of these hold to is
 * that readable fixes stay reachable and nothing ever leaves the user with no way out.
 */
class TrackRecorderRecoveryTest {
    @get:Rule val root = TemporaryFolder()
    private val file get() = File(root.root, "recording.ndjson")
    private val summary get() = File(root.root, "recording.ndjson.summary")
    private val key = ByteArray(32) { (it + 3).toByte() }
    private val oldKey = SafeStore.keyProvider
    private val oldPolicy = SafeStore.migrationPolicy
    private val first = TrackPoint(0.0, 0.0, null, 1_700_000_000_000L)
    private val second = TrackPoint(0.0, 0.001, 4.5, 1_700_000_065_000L)
    private val later = TrackPoint(-33.86, 151.21, null, 1_700_010_000_000L)

    @Before fun setUp() {
        unlock()
        SafeStore.migrationPolicy = object : SafeStore.MigrationPolicy {
            private val sealed = mutableSetOf<String>()
            override fun isSealedOnly(label: String) = label in sealed
            override fun markSealedOnly(label: String) { sealed += label }
        }
    }

    @After fun tearDown() {
        SafeStore.keyProvider = oldKey
        SafeStore.migrationPolicy = oldPolicy
    }

    private fun unlock() {
        SafeStore.keyProvider = SafeStore.KeyProvider { key.copyOf() }
    }

    private fun lock() {
        SafeStore.keyProvider = SafeStore.KeyProvider { throw DataKey.LockedException() }
    }

    private class Queue : Executor {
        private val pending = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { pending.addLast(command) }
        fun drain() { while (pending.isNotEmpty()) pending.removeFirst().run() }
    }

    private fun start(recorder: TrackRecorder): Long {
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertTrue(recorder.prepareStart())
        val generation = requireNotNull(recorder.preparedServiceGeneration())
        assertTrue(recorder.onServiceActivated(generation))
        return generation
    }

    @Test fun savedTracksCountAsLoadingUntilTheFirstListingIsBack() {
        interruptedLog(first, second)
        val listing = Queue()
        val recorder = TrackRecorder(
            logFile = file, archiveWorker = listing, recordingKeyProvider = { key.copyOf() },
        )
        // recovery has run, the folder hasnt been listed. "no saved tracks" would be a guess
        assertFalse(recorder.libraryLoaded.value)

        listing.drain()
        assertTrue(recorder.libraryLoaded.value)
        assertEquals(1, recorder.savedTracks.value.size)
    }

    @Test fun lockedKeyLeavesSavedTracksLoadingUntilTheUnlock() {
        interruptedLog(first, second)
        lock()
        val recorder = TrackRecorder(file) { key.copyOf() }
        assertFalse("nothing could be read yet", recorder.libraryLoaded.value)

        unlock()
        recorder.reloadAfterUnlock()
        assertTrue(recorder.libraryLoaded.value)
    }

    @Test fun folderThatCannotBeListedStillStopsLoading() {
        // the saved folder is a file here, so listing it fails. thats an answer (the warning
        // row), not a reason to show "loading" for ever
        File(root.root, "saved").writeText("not a folder")
        val recorder = TrackRecorder(file) { key.copyOf() }
        assertTrue(recorder.libraryLoaded.value)
    }

    /** A current log holding [points], written the way a recording that got killed leaves it. */
    private fun interruptedLog(vararg points: TrackPoint) {
        TrackLog.prepareEmpty(file)
        points.forEach { TrackLog.append(file, it, key) }
    }

    /** Two finished outings on disk: [first, second] archived, [later] still the current log. */
    private fun twoOutings() {
        val recorder = TrackRecorder(file)
        start(recorder)
        recorder.recordPoint(first)
        recorder.recordPoint(second)
        recorder.stop()
        start(recorder)
        recorder.recordPoint(later)
        recorder.stop()
    }

    @Test fun completeLastRecordWithoutNewlineCanBeArchivedAfterInterruption() {
        interruptedLog(first, second)
        val bytes = file.readBytes()
        assertEquals(10, bytes.last().toInt())
        file.writeBytes(bytes.copyOf(bytes.size - 1))

        val recorder = TrackRecorder(file)
        assertEquals(listOf(first, second), recorder.points.value)
        assertTrue(recorder.canExportTrack.value)
        assertFalse(recorder.currentTrackBlocked.value)
        val outing = requireNotNull(recorder.currentTrack.value)
        start(recorder)
        var exported: List<TrackPoint>? = null
        recorder.loadForExport(outing) { exported = it }
        assertEquals(listOf(first, second), exported)
    }

    @Test fun oneUnreadableRecordLeavesTheRestExportableButNeverArchived() {
        interruptedLog(first, second)
        file.appendText("v1:torn")
        val bytes = file.readBytes()

        val recorder = TrackRecorder(file)
        assertEquals(listOf(first, second), recorder.points.value)
        assertTrue(recorder.currentTrackBlocked.value)
        assertTrue(recorder.canExportTrack.value)
        assertEquals(Messages.trackPartialRecoveredMessage(), recorder.persistError.value)
        val track = requireNotNull(recorder.currentTrack.value)
        assertEquals(SavedTrack.Status.Recovered, track.status)
        assertEquals(listOf(track), recorder.savedTracks.value)
        var exported: List<TrackPoint>? = null
        recorder.loadForExport(track) { exported = it }
        assertEquals(listOf(first, second), exported)

        // readable is not the same as certified: no summary, no archive, no new log on top
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertFalse(recorder.prepareStart())
        assertEquals(Messages.recordingExistingTrackMessage(), recorder.persistError.value)
        assertTrue(bytes.contentEquals(file.readBytes()))
        assertFalse(summary.exists())
        assertFalse(File(root.root, "saved").exists())

        // the way out is the confirmed delete of exactly that track
        recorder.dismissRecordingMessage()
        recorder.removeSavedTrack(track) {}
        assertFalse(file.exists())
        assertFalse(recorder.currentTrackBlocked.value)
        assertFalse(recorder.hasUnreadableTracks.value)
        assertTrue(recorder.points.value.isEmpty())
        assertTrue(recorder.savedTracks.value.isEmpty())
        start(recorder)
    }

    @Test fun logWithNothingReadableCanStillBeDiscarded() {
        TrackLog.prepareEmpty(file)
        file.writeText("v1:truncated")

        val recorder = TrackRecorder(file)
        assertTrue(recorder.points.value.isEmpty())
        assertTrue(recorder.currentTrackBlocked.value)
        assertFalse(recorder.canExportTrack.value)
        assertEquals(Messages.trackUnreadableMessage(), recorder.persistError.value)
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertFalse(recorder.prepareStart())
        assertEquals("v1:truncated", file.readText())

        recorder.dismissRecordingMessage()
        assertTrue(recorder.discard())
        assertFalse(file.exists())
        assertFalse(recorder.currentTrackBlocked.value)
        assertEquals(null, recorder.persistError.value)
        start(recorder)
    }

    @Test fun damagedSummaryNeitherHidesTheTrailNorBlocksItsRemoval() {
        val original = TrackRecorder(file)
        start(original)
        original.recordPoint(first)
        original.recordPoint(second)
        original.stop()
        summary.writeText("not a sealed summary")

        val recorder = TrackRecorder(file)
        assertEquals(listOf(first, second), recorder.points.value)
        assertTrue(recorder.currentTrackBlocked.value)
        assertTrue(recorder.canExportTrack.value)
        assertTrue(recorder.discard())
        assertFalse(file.exists())
        assertFalse(summary.exists())
        assertFalse(recorder.currentTrackBlocked.value)
    }

    @Test fun aReadableLogWithOnlyItsFinalNewlineRemovedStillHasToMatchItsSummary() {
        val recorder = TrackRecorder(file)
        start(recorder)
        recorder.recordPoint(first)
        recorder.stop()
        val bytes = file.readBytes()
        file.writeBytes(bytes.copyOf(bytes.size - 1))

        val recovered = TrackRecorder(file)
        assertTrue(recovered.currentTrackBlocked.value)
        assertFalse(recovered.canExportTrack.value)
        assertTrue(recovered.points.value.isEmpty())
    }

    @Test fun pointsFromAMismatchedLogAreNeverPublishedDuringRecovery() = runBlocking {
        val original = TrackRecorder(file)
        start(original)
        original.recordPoint(first)
        original.recordPoint(second)
        original.stop()
        file.writeText(file.readLines().first() + "\n")

        val worker = Queue()
        val recovered = TrackRecorder(file, worker = worker)
        val counts = mutableListOf<Int>()
        // Observe each publication. A final-state assertion misses a transient trail.
        val observer = launch(Dispatchers.Unconfined) { recovered.points.collect { counts += it.size } }
        try {
            worker.drain()
            assertTrue(recovered.currentTrackBlocked.value)
            assertEquals(listOf(0), counts)
        } finally {
            observer.cancel()
        }
    }

    @Test fun alteredLogIsNeverOfferedForExportButCanStillBeDiscarded() {
        val original = TrackRecorder(file)
        start(original)
        original.recordPoint(first)
        original.recordPoint(second)
        original.stop()
        // every remaining record opens, it just isnt the outing its summary certified
        file.writeText(file.readLines().first() + "\n")
        val shortened = file.readBytes()

        val recorder = TrackRecorder(file)
        assertTrue(recorder.currentTrackBlocked.value)
        assertFalse(recorder.canExportTrack.value)
        assertTrue("an altered log is not drawn as a track either", recorder.points.value.isEmpty())
        assertEquals(null, recorder.currentTrack.value)
        assertEquals(Messages.trackUnreadableMessage(), recorder.persistError.value)
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertFalse(recorder.prepareStart())
        assertTrue(shortened.contentEquals(file.readBytes()))

        recorder.dismissRecordingMessage()
        assertTrue(recorder.discard())
        assertFalse(file.exists())
        assertFalse(summary.exists())
        start(recorder)
    }

    @Test fun summaryLeftBesideAnEmptyLogIsNotADeadEnd() {
        // What a power cut straight after a new start can leave: the old summary, a new empty log.
        val original = TrackRecorder(file)
        start(original)
        original.recordPoint(first)
        original.stop()
        file.writeBytes(ByteArray(0))

        val recorder = TrackRecorder(file)
        assertTrue(recorder.currentTrackBlocked.value)
        assertTrue(recorder.points.value.isEmpty())
        assertTrue(recorder.discard())
        assertFalse(summary.exists())
        assertFalse(recorder.currentTrackBlocked.value)
        start(recorder)
    }

    @Test fun acknowledgedWarningIsNotRaisedAgainOnEveryResume() {
        interruptedLog(first)
        file.appendText("v1:torn")
        val recorder = TrackRecorder(file)
        assertNotNull(recorder.persistError.value)
        recorder.acknowledgePersistError()

        recorder.onMissionKeyLock()
        recorder.reloadAfterUnlock()
        assertEquals(null, recorder.persistError.value)
        assertTrue(recorder.currentTrackBlocked.value)
        assertEquals(listOf(first), recorder.points.value)
    }

    @Test fun discardOnlyRemovesTheLogThatWasShown() {
        interruptedLog(first)
        file.appendText("v1:torn\n")
        val recorder = TrackRecorder(file)
        assertEquals(listOf(first), recorder.points.value)
        // something else lands in the file after the user has seen (and is about to confirm) it
        TrackLog.append(file, later, key)
        val changed = file.readBytes()

        recorder.discard()
        assertTrue(changed.contentEquals(file.readBytes()))
        assertNotNull(recorder.persistError.value)
        // the screen now matches the disk, so a fresh confirmation is honoured
        assertEquals(listOf(first, later), recorder.points.value)
        recorder.discard()
        assertFalse(file.exists())
    }

    @Test fun archiveMoveIsSyncedBeforeTheNewLogExists() {
        val synced = mutableListOf<Pair<String, Boolean>>()
        val recorder = TrackRecorder(file, syncDirectory = { dir -> synced += dir.name to file.exists() })
        start(recorder)
        recorder.recordPoint(first)
        recorder.stop()
        assertTrue("nothing to make durable until an outing is archived", synced.isEmpty())

        start(recorder)
        // both ends of the rename, and the old path was still empty when they were synced
        assertEquals(listOf("saved" to false, root.root.name to false), synced)
        assertTrue(file.exists())
    }

    @Test fun archiveThatCannotBeMadeDurableFailsTheStartWithoutLosingTheOuting() {
        var refuse = true
        var synced = 0
        val recorder = TrackRecorder(file, syncDirectory = {
            if (refuse) throw IOException("sync refused")
            synced++
        })
        start(recorder)
        recorder.recordPoint(first)
        recorder.stop()
        val old = recorder.savedTracks.value.single()

        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertFalse(recorder.prepareStart())
        assertFalse("no new log on top of a rename that might not stick", file.exists())
        assertEquals(listOf(old), recorder.savedTracks.value)
        var exported: List<TrackPoint>? = null
        recorder.loadForExport(old) { exported = it }
        assertEquals(listOf(first), exported)

        // The move already happened, so nothing is left to archive on the retry. The sync
        // is still owed and has to happen before the new log goes in at the old path.
        recorder.dismissRecordingMessage()
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertFalse(recorder.prepareStart())
        assertFalse(file.exists())

        refuse = false
        recorder.dismissRecordingMessage()
        start(recorder)
        assertEquals("both ends of the rename", 2, synced)
    }

    @Test fun firstFixThatFailsAndCannotBeRolledBackIsNotADeadEnd() {
        val recorder = TrackRecorder(file)
        start(recorder)
        // What a failed first write leaves when the truncate fails too: bytes in the log and
        // nothing published. Removing the marker is just a way to make the append itself fail.
        file.writeText("v1:torn")
        assertTrue(File(root.root, ".recording.ndjson.sealed-only-v1").delete())
        recorder.recordPoint(first)

        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        assertTrue(recorder.points.value.isEmpty())
        assertTrue("there has to be something to discard", recorder.currentTrackBlocked.value)
        recorder.dismissRecordingMessage()
        assertTrue(recorder.discard())
        assertFalse(file.exists())
        assertFalse(recorder.currentTrackBlocked.value)
        start(recorder)
    }

    @Test fun unexpectedBytesAtTheLogPathTurnIntoSomethingThatCanBeDiscarded() {
        val recorder = TrackRecorder(file)
        assertFalse(recorder.currentTrackBlocked.value)
        // appears behind the recorders back, after it decided there was no log
        root.root.mkdirs()
        file.writeText("v1:torn")

        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertFalse(recorder.prepareStart())
        assertEquals("v1:torn", file.readText())
        assertTrue(recorder.currentTrackBlocked.value)
        assertEquals(Messages.trackUnreadableMessage(), recorder.persistError.value)

        recorder.dismissRecordingMessage()
        assertTrue(recorder.discard())
        assertFalse(file.exists())
        start(recorder)
    }

    @Test fun summaryThatWontWriteDoesNotMakeAGoodTrackLookBroken() {
        val recorder = TrackRecorder(file)
        start(recorder)
        recorder.recordPoint(first)
        recorder.recordPoint(second)
        // stands in for a full disk: the summary cant be created at its path
        assertTrue(summary.mkdir())
        recorder.stop()

        val track = recorder.savedTracks.value.single()
        assertEquals(SavedTrack.Status.Saved, track.status)
        assertTrue(recorder.canExportTrack.value)
        assertFalse(recorder.currentTrackBlocked.value)
        assertFalse(recorder.hasUnreadableTracks.value)
        assertEquals(Messages.trackSummaryPendingMessage(), recorder.persistError.value)
        var exported: List<TrackPoint>? = null
        recorder.loadForExport(track) { exported = it }
        assertEquals(listOf(first, second), exported)

        // it cant be archived without its summary, and the start says so instead of blaming the track
        recorder.acknowledgePersistError()
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertFalse(recorder.prepareStart())
        assertTrue(recorder.canExportTrack.value)
        assertFalse(recorder.currentTrackBlocked.value)
        assertEquals(listOf(first, second), recorder.points.value)

        assertTrue(summary.delete())
        recorder.dismissRecordingMessage()
        start(recorder)
        assertEquals(listOf(first, second), SavedTrackStore(file).points(track, false, key))
    }

    @Test fun confirmedDiscardNeedsNoKeySoALockCannotUndoIt() {
        val worker = Queue()
        val recorder = TrackRecorder(file, worker = worker)
        worker.drain()
        start(recorder)
        recorder.recordPoint(first)
        worker.drain()

        recorder.stop()
        assertTrue(recorder.discard())
        // power button straight after the confirm: both tasks are still queued when the key goes
        recorder.onMissionKeyLock()
        lock()
        worker.drain()
        assertFalse(file.exists())
        assertFalse(summary.exists())
        assertTrue(recorder.points.value.isEmpty())
        assertEquals(null, recorder.persistError.value)

        unlock()
        recorder.reloadAfterUnlock()
        worker.drain()
        assertTrue(recorder.savedTracks.value.isEmpty())
        assertTrue(TrackRecorder(file).savedTracks.value.isEmpty())
    }

    @Test fun failedDiscardStaysOnScreenEvenAfterRecoverySucceeds() {
        val recorder = TrackRecorder(file)
        start(recorder)
        recorder.recordPoint(first)
        recorder.stop()
        val source = file.readBytes()
        file.appendText("v1:another-record")

        recorder.discard()
        val failure = requireNotNull(recorder.persistError.value)
        assertTrue(file.exists())

        file.writeBytes(source)
        recorder.onMissionKeyLock()
        recorder.reloadAfterUnlock()
        recorder.retrySavedTracks()
        assertFalse(recorder.currentTrackBlocked.value)
        assertSame("a good recovery pass must not wipe someone elses error", failure, recorder.persistError.value)
    }

    @Test fun lockedKeyAtLaunchIsNotReportedAsAReadFailure() {
        twoOutings()
        lock()
        val recorder = TrackRecorder(file)
        assertEquals(null, recorder.persistError.value)
        assertFalse(recorder.hasUnreadableTracks.value)
        assertFalse(recorder.currentTrackBlocked.value)
        assertFalse(recorder.canExportTrack.value)

        unlock()
        recorder.reloadAfterUnlock()
        assertEquals(2, recorder.savedTracks.value.size)
        assertEquals(listOf(later), recorder.points.value)
        assertTrue(recorder.canExportTrack.value)
        assertEquals(null, recorder.persistError.value)
    }

    @Test fun listingThatHitTheLockIsReloadedOnUnlock() {
        twoOutings()
        val worker = Queue()
        val archive = Queue()
        val recorder = TrackRecorder(file, worker = worker, archiveWorker = archive)
        worker.drain()
        // the key locks after the current log was read but before the saved folder was listed
        lock()
        archive.drain()
        assertFalse(recorder.hasUnreadableTracks.value)
        assertEquals(listOf(later), recorder.points.value)
        assertEquals(1, recorder.savedTracks.value.size)

        unlock()
        recorder.reloadAfterUnlock()
        worker.drain()
        archive.drain()
        assertEquals(2, recorder.savedTracks.value.size)
        assertFalse(recorder.hasUnreadableTracks.value)
    }

    @Test fun foregroundRequestIsImmediateEvenIfTheServiceArrivesAfterHome() {
        val worker = Queue()
        val main = Queue()
        val recorder = TrackRecorder(file, worker = worker, main = main)
        worker.drain()
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        var requested: Long? = null
        recorder.prepareStartAsync { requested = it }
        val id = requireNotNull(requested) { "Ask for the service inside the visible Start action" }
        assertFalse(recorder.isRecording.value)
        assertFalse(recorder.hasRetainedRecordingKey())

        worker.drain()
        recorder.settlePendingStart(0)
        recorder.onMissionKeyLock()
        lock()
        assertFalse(recorder.isRecording.value)
        recorder.whenPrepared(id) { assertTrue(recorder.onServiceActivated(id)) }
        main.drain()
        assertTrue(recorder.isRecording.value)
        recorder.recordPoint(first, id)
        worker.drain()
        assertEquals(listOf(first), recorder.points.value)
        recorder.stop()
        worker.drain()
    }

    @Test fun rejectedForegroundRequestLeavesThePreviousOutingAlone() {
        twoOutings()
        val prior = file.readBytes()
        val priorSummary = summary.readBytes()
        val recorder = TrackRecorder(file)
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { throw SecurityException("platform detail") }
        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        assertEquals(Messages.recordingVisibleRequiredMessage(), recorder.persistError.value)
        assertFalse(recorder.hasRetainedRecordingKey())
        assertTrue(prior.contentEquals(file.readBytes()))
        assertTrue(priorSummary.contentEquals(summary.readBytes()))
    }

    @Test fun serviceDeathDuringPreparationCancelsItsWriterAndCannotAffectARetry() {
        val worker = Queue()
        val recorder = TrackRecorder(file, worker = worker)
        worker.drain()
        var firstId: Long? = null
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { firstId = it }
        val stale = requireNotNull(firstId)
        recorder.onServiceDestroyed(stale)
        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        worker.drain()
        assertFalse(recorder.hasRetainedRecordingKey())
        assertFalse(file.exists())

        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { id ->
            recorder.whenPrepared(id) { assertTrue(recorder.onServiceActivated(id)) }
        }
        recorder.whenPrepared(stale) { throw AssertionError("stale service took the next start") }
        recorder.onServiceDestroyed(stale)
        worker.drain()
        assertTrue(recorder.isRecording.value)
        recorder.stop()
        worker.drain()
    }

    @Test fun preparedStartCanBeHandedOverBeforeTheKeyLocks() {
        val worker = Queue()
        val main = Queue()
        val recorder = TrackRecorder(file, worker = worker, main = main)
        worker.drain()
        var launched = 0
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { id -> recorder.whenPrepared(id) { launched++ } }
        worker.drain()
        assertEquals("the callback is still sitting in the main queue", 0, launched)

        recorder.settlePendingStart(0)
        assertEquals(1, launched)
        recorder.onMissionKeyLock()
        assertEquals(TrackRecordingPhase.Starting, recorder.uiState.value.phase)
        assertTrue(recorder.hasRetainedRecordingKey())

        main.drain()
        assertEquals("the posted callback must not start GPS twice", 1, launched)
        assertTrue(recorder.onServiceActivated(requireNotNull(recorder.preparedServiceGeneration())))
    }

    @Test fun startThatGetsReadyWhileTheScreenIsStillBusyIsKept() {
        val worker = Queue()
        val main = Queue()
        val recorder = TrackRecorder(file, worker = worker, main = main)
        worker.drain()
        var launched = 0
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { id -> recorder.whenPrepared(id) { launched++ } }

        // The grace runs out with the writer still busy, and the log gets ready while the
        // screen is waiting on Unit Sync. Its hand-over is sat in the main queue behind us
        val cutShort = recorder.settleAroundLock(0) { worker.drain() }
        assertFalse("a start that was ready got cut short", cutShort)
        assertEquals(1, launched)
        assertEquals(TrackRecordingPhase.Starting, recorder.uiState.value.phase)
        assertTrue(recorder.hasRetainedRecordingKey())

        main.drain()
        assertEquals("the posted callback must not start GPS twice", 1, launched)
        assertTrue(recorder.onServiceActivated(requireNotNull(recorder.preparedServiceGeneration())))
    }

    @Test fun startStillNotReadyWhenTheScreenLocksIsCutShort() {
        val worker = Queue()
        val recorder = TrackRecorder(file, worker = worker)
        worker.drain()
        var launched = 0
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { id -> recorder.whenPrepared(id) { launched++ } }

        assertTrue(recorder.settleAroundLock(0) { })
        worker.drain()
        assertEquals(0, launched)
        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        assertFalse(recorder.hasRetainedRecordingKey())
    }

    @Test fun lockSequenceRunsTheScreensWorkOnceWhenNothingIsStarting() {
        val recorder = TrackRecorder(file)
        var ran = 0

        // every ordinary trip to the background comes through here, and the screen's Unit
        // Sync pause rides in that lambda
        assertFalse(recorder.settleAroundLock(0) { ran++ })
        assertEquals(1, ran)
        assertEquals(TrackRecordingPhase.Idle, recorder.uiState.value.phase)
    }

    @Test fun lockSequenceRunsTheScreensWorkOnceDuringARecording() {
        val recorder = TrackRecorder(file)
        start(recorder)
        var ran = 0

        assertFalse(recorder.settleAroundLock(0) { ran++ })
        assertEquals(1, ran)
        assertEquals(TrackRecordingPhase.Recording, recorder.uiState.value.phase)
    }

    @Test fun startTheLockCutShortSaysItDidNotStart() {
        val worker = Queue()
        val recorder = TrackRecorder(file, worker = worker)
        worker.drain()
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { }

        assertTrue(recorder.settleAroundLock(0) { })
        // not "stopped because its session key was unavailable", nothing ever got going
        assertEquals(Messages.recordingStartCutShortMessage(), recorder.uiState.value.pendingMessage)
    }

    @Test fun startStillBeingPreparedIsNotHandedOver() {
        val worker = Queue()
        val recorder = TrackRecorder(file, worker = worker)
        worker.drain()
        var launched = 0
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { id -> recorder.whenPrepared(id) { launched++ } }

        recorder.settlePendingStart(0)
        recorder.onMissionKeyLock()
        worker.drain()
        assertEquals(0, launched)
        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        assertFalse(recorder.hasRetainedRecordingKey())
    }

    @Test fun lockReportsAStartItCutShortOnce() {
        val worker = Queue()
        val recorder = TrackRecorder(file, worker = worker)
        worker.drain()
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { }

        recorder.settlePendingStart(0)
        assertTrue(recorder.onMissionKeyLock())
        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)

        // locking again, or the writer getting round to the dead start, reports nothing more
        assertFalse(recorder.onMissionKeyLock())
        worker.drain()
        assertFalse(recorder.onMissionKeyLock())
    }

    @Test fun lockReportsNothingForAStartAlreadyHandedOver() {
        val worker = Queue()
        val recorder = TrackRecorder(file, worker = worker)
        worker.drain()
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { id -> recorder.whenPrepared(id) { } }
        worker.drain()

        recorder.settlePendingStart(0)
        assertFalse(recorder.onMissionKeyLock())
        assertEquals(TrackRecordingPhase.Starting, recorder.uiState.value.phase)
    }

    @Test fun lockReportsNothingWhenNothingIsStarting() {
        val recorder = TrackRecorder(file)

        assertFalse(recorder.onMissionKeyLock())
        assertEquals(TrackRecordingPhase.Idle, recorder.uiState.value.phase)
    }

    @Test fun lockReportsNothingForARunningRecording() {
        val recorder = TrackRecorder(file)
        start(recorder)

        assertFalse(recorder.onMissionKeyLock())
        assertEquals(TrackRecordingPhase.Recording, recorder.uiState.value.phase)
    }

    @Test fun recordingTheServiceLosesIsAnnouncedAsStopped() {
        val seen = mutableListOf<TrackRecordingInterruption>()
        val recorder = TrackRecorder(file, onInterrupted = { seen += it })
        val generation = start(recorder)

        // what the service does when GPS gets switched off
        recorder.onServiceFailure(
            generation, Messages.recordingGpsDisabledMessage(), TrackRecordingSettingsTarget.LocationServices,
        )
        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        assertEquals(listOf(TrackRecordingInterruption.RecordingStopped), seen)

        // the service going afterwards is the same interruption, not another one
        recorder.onServiceDestroyed(generation)
        assertEquals(1, seen.size)
    }

    @Test fun recordingThatFailsOnItsOwnIsAnnouncedAsStopped() {
        val seen = mutableListOf<TrackRecordingInterruption>()
        val recorder = TrackRecorder(file, onInterrupted = { seen += it })
        start(recorder)

        recorder.failRecording(Messages.recordingServiceStoppedMessage())
        assertEquals(listOf(TrackRecordingInterruption.RecordingStopped), seen)
    }

    @Test fun startThatTimesOutIsAnnouncedAsNotStarted() {
        val worker = Queue()
        val timeouts = mutableListOf<() -> Unit>()
        val seen = mutableListOf<TrackRecordingInterruption>()
        val recorder = TrackRecorder(
            file, worker = worker, scheduleActivationTimeout = { _, action -> timeouts += action },
            onInterrupted = { seen += it },
        )
        worker.drain()
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { }

        timeouts.single().invoke()
        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        assertEquals(listOf(TrackRecordingInterruption.StartFailed), seen)
    }

    @Test fun stopTheUserAskedForIsNotAnnounced() {
        val seen = mutableListOf<TrackRecordingInterruption>()
        val recorder = TrackRecorder(file, onInterrupted = { seen += it })
        val generation = start(recorder)

        recorder.stop()
        recorder.onServiceDestroyed(generation)
        assertEquals(TrackRecordingPhase.Idle, recorder.uiState.value.phase)
        assertEquals(emptyList<TrackRecordingInterruption>(), seen)
    }

    @Test fun startTheLockCutsShortIsLeftToTheLockToReport() {
        val worker = Queue()
        val timeouts = mutableListOf<() -> Unit>()
        val seen = mutableListOf<TrackRecordingInterruption>()
        val recorder = TrackRecorder(
            file, worker = worker, scheduleActivationTimeout = { _, action -> timeouts += action },
            onInterrupted = { seen += it },
        )
        worker.drain()
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { }
        val generation = requireNotNull(recorder.requestedServiceGeneration())

        recorder.settlePendingStart(0)
        // the screen posts that one itself, once the key is gone. Two would be one too many
        assertTrue(recorder.onMissionKeyLock())
        assertEquals(emptyList<TrackRecordingInterruption>(), seen)

        // and nothing that turns up late for the dead start gets to say it again in other words
        worker.drain()
        timeouts.forEach { it() }
        recorder.onServiceFailure(generation, Messages.recordingGpsDisabledMessage())
        recorder.onServiceDestroyed(generation)
        assertEquals(emptyList<TrackRecordingInterruption>(), seen)
    }

    @Test fun recordingThatFailsTwiceIsAnnouncedOnce() {
        val seen = mutableListOf<TrackRecordingInterruption>()
        val recorder = TrackRecorder(file, onInterrupted = { seen += it })
        start(recorder)

        recorder.failRecording(Messages.recordingServiceStoppedMessage())
        recorder.failRecording(Messages.recordingGpsDisabledMessage())
        assertEquals(listOf(TrackRecordingInterruption.RecordingStopped), seen)
    }

    @Test fun startStuckBehindABusyWorkerStillTimesOut() {
        val worker = Queue()
        val timeouts = mutableListOf<() -> Unit>()
        val recorder = TrackRecorder(
            file, worker = worker, scheduleActivationTimeout = { _, action -> timeouts += action },
        )
        worker.drain()
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { id ->
            recorder.whenPrepared(id) { throw AssertionError("a timed out start must not activate GPS") }
        }
        assertEquals("armed when the request is queued, not when the worker gets to it", 1, timeouts.size)

        timeouts.single().invoke()
        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        worker.drain()
        assertFalse(recorder.hasRetainedRecordingKey())
        assertEquals(1, timeouts.size)
    }

    // Android kills the whole app if a service it was asked to start in the foreground gets
    // stopped before it has called startForeground. The next few tests are about never
    // doing that, a JVM test cant see the crash itself (RecordingServiceStartFailureTest does).
    @Test fun startThatFailsToPrepareLeavesAnUndeliveredServiceAlone() {
        interruptedLog(first, second)
        file.appendText("v1:torn")
        val worker = Queue()
        var stops = 0
        val recorder = TrackRecorder(file, worker = worker, stopRecordingService = { stops++ })
        worker.drain()
        assertTrue(recorder.currentTrackBlocked.value)
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        var requested: Long? = null
        recorder.prepareStartAsync { requested = it }
        val id = requireNotNull(requested) { "the service was never asked for" }

        worker.drain()
        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        assertEquals("stopService ahead of the start command is the crash", 0, stops)
        // the command lands, the service goes foreground and says so
        recorder.onServiceStartDelivered(id)
        assertEquals(
            "nobody wants this start any more, so the service stops itself",
            TrackRecordingServiceStartDecision.Reject,
            TrackRecordingServiceStartPolicy.decide(null, recorder.requestedServiceGeneration(), id),
        )
    }

    @Test fun failureAfterTheServiceIsUpStopsItOnce() {
        val worker = Queue()
        var stops = 0
        val recorder = TrackRecorder(file, worker = worker, stopRecordingService = { stops++ })
        worker.drain()
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        var requested: Long? = null
        recorder.prepareStartAsync { requested = it }
        recorder.onServiceStartDelivered(requireNotNull(requested))

        recorder.onMissionKeyLock()
        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        assertEquals(1, stops)
    }

    @Test fun stopBeforeTheStartCommandLandsLeavesTheServiceToStopItself() {
        val worker = Queue()
        var stops = 0
        val recorder = TrackRecorder(file, worker = worker, stopRecordingService = { stops++ })
        worker.drain()
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        var requested: Long? = null
        recorder.prepareStartAsync { requested = it }
        val id = requireNotNull(requested)

        recorder.stop()
        worker.drain()
        assertEquals(0, stops)
        recorder.onServiceStartDelivered(id)
        assertEquals(
            TrackRecordingServiceStartDecision.Reject,
            TrackRecordingServiceStartPolicy.decide(null, recorder.requestedServiceGeneration(), id),
        )
        // from here on a stop is safe again
        recorder.stop()
        assertEquals(1, stops)
    }

    @Test fun olderStartCommandLandingDoesNotFreeANewerOneStillOnItsWay() {
        interruptedLog(first, second)
        file.appendText("v1:torn")
        val worker = Queue()
        var stops = 0
        val recorder = TrackRecorder(file, worker = worker, stopRecordingService = { stops++ })
        worker.drain()
        val sent = mutableListOf<Long>()
        // Start tapped twice, both fail to prepare, and neither command has got to the service
        repeat(2) {
            assertTrue(recorder.requestStart(LocationAccess.Precise, true))
            recorder.prepareStartAsync { sent += it }
            worker.drain()
            assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
            recorder.dismissRecordingMessage()
        }
        assertEquals(2, sent.size)
        assertEquals(0, stops)

        recorder.onServiceStartDelivered(sent[0])
        recorder.stop()
        assertEquals("the second command is still on its way", 0, stops)
        recorder.onServiceStartDelivered(sent[1])
        recorder.stop()
        assertEquals(1, stops)
    }

    @Test fun userStopTakesTheServiceDownItself() {
        var stops = 0
        val recorder = TrackRecorder(file, stopRecordingService = { stops++ })
        start(recorder)
        recorder.recordPoint(first)

        recorder.stop()
        assertEquals("one place decides when stopping the service is safe", 1, stops)
    }

    @Test fun olderOutingsAreDecodedOffTheFixWriter() {
        twoOutings()
        val worker = Queue()
        val archive = Queue()
        val recorder = TrackRecorder(file, worker = worker, archiveWorker = archive)
        worker.drain()
        archive.drain()
        val old = recorder.savedTracks.value.last()

        var exported: List<TrackPoint>? = null
        recorder.loadForExport(old) { exported = it }
        worker.drain()
        assertEquals("the recorder worker only routes it", null, exported)
        archive.drain()
        assertEquals(listOf(first, second), exported)
    }
}
