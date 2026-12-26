package com.tacmap.models

import com.tacmap.export.GpxExporter
import com.tacmap.util.DataKey
import com.tacmap.util.SafeStore
import com.tacmap.util.SealedEnvelope
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SavedTrackStoreTest {
    @get:Rule val root = TemporaryFolder()
    private val file get() = File(root.root, "recording.ndjson")
    private val key = ByteArray(32) { (it + 11).toByte() }
    private val oldKey = SafeStore.keyProvider
    private val oldPolicy = SafeStore.migrationPolicy
    private val first = TrackPoint(0.0, 0.0, null, 1_700_000_000_000L)
    private val second = TrackPoint(0.0, 0.001, 4.5, 1_700_000_065_000L)
    private val later = TrackPoint(-33.86, 151.21, null, 1_700_010_000_000L)

    @Before fun setUp() {
        SafeStore.keyProvider = SafeStore.KeyProvider { key.copyOf() }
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

    private fun start(recorder: TrackRecorder): Long {
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertTrue(recorder.prepareStart())
        val generation = requireNotNull(recorder.preparedServiceGeneration())
        assertTrue(recorder.onServiceActivated(generation))
        return generation
    }

    private fun twoOutings(): TrackRecorder {
        val recorder = TrackRecorder(file)
        start(recorder)
        recorder.recordPoint(first)
        recorder.recordPoint(second)
        recorder.stop()
        start(recorder)
        recorder.recordPoint(later)
        recorder.stop()
        return TrackRecorder(file)
    }

    @Test fun summariesUseFirstAndLastFixAndKeepHistoryEncrypted() {
        val recorder = twoOutings()
        val tracks = recorder.savedTracks.value
        assertEquals(2, tracks.size)
        assertEquals(1_700_010_000_000L, tracks[0].startEpochMs)
        assertEquals(0L, tracks[0].durationMillis)
        assertEquals(0.0, tracks[0].distanceMetres, 0.0)
        assertEquals(SavedTrack.Status.Saved, tracks[0].status)
        assertEquals(1_700_000_000_000L, tracks[1].startEpochMs)
        assertEquals(65_000L, tracks[1].durationMillis)
        assertEquals(111.19, tracks[1].distanceMetres, 0.02)
        assertEquals(2, tracks[1].pointCount)
        val metadata = root.root.walk().filter { it.extension == "summary" }.toList()
        assertEquals(2, metadata.size)
        assertTrue(metadata.all { SealedEnvelope.isSealedFile(it.readBytes()) })
        assertTrue(root.root.walk().filter(File::isFile).none { it.readText().contains("1700000000000") })
    }

    @Test fun archivedGpxOnlyIncludesTheChosenTrackAndRemovalKeepsTheOther() {
        val recorder = twoOutings()
        val latest = recorder.savedTracks.value.first()
        val old = recorder.savedTracks.value.last()
        val store = SavedTrackStore(file)
        val exported = GpxExporter.export(store.points(old, false, key))
        assertTrue(exported.contains("lon=\"0.001\""))
        assertTrue(exported.contains("<ele>4.5</ele>"))
        assertFalse(exported.contains("151.21"))
        assertTrue(runCatching { store.remove(old.copy(pointCount = 5), false, key) }.isFailure)
        store.remove(old, false, key)
        val fresh = TrackRecorder(file)
        assertEquals(listOf(latest), fresh.savedTracks.value)
        assertEquals(listOf(later), fresh.points.value)
    }

    @Test fun alteredArchiveCannotBeExportedOrDeletedAndOtherTracksAreAvailable() {
        val recorder = twoOutings()
        val old = recorder.savedTracks.value.last()
        val archive = root.root.walk().single { it.extension == "ndjson" && it != file }
        archive.appendText("v1:torn")
        val store = SavedTrackStore(file)
        assertTrue(runCatching { store.points(old, false, key) }.isFailure)
        assertTrue(runCatching { store.remove(old, false, key) }.isFailure)
        // Listing reads summaries only now, so the damage shows up when the track gets used.
        val reopened = TrackRecorder(file)
        assertFalse(reopened.hasUnreadableTracks.value)
        assertEquals(recorder.savedTracks.value, reopened.savedTracks.value)
        var exported: List<TrackPoint>? = emptyList()
        reopened.loadForExport(old) { exported = it }
        assertEquals(null, exported)
        assertTrue(reopened.hasUnreadableTracks.value)
        assertTrue(reopened.archiveWarning.value)
        assertEquals(listOf(recorder.savedTracks.value.first()), reopened.savedTracks.value)
        assertEquals(listOf(archive.name), reopened.unreadableTracks.value.map { it.name })
        assertTrue(archive.exists())
    }

    @Test fun unreadableArchiveGetsItsOwnConfirmedDeleteAndTheWarningClears() {
        val recorder = twoOutings()
        val old = recorder.savedTracks.value.last()
        val archive = root.root.walk().single { it.extension == "ndjson" && it != file }
        archive.appendText("v1:torn")
        val reopened = TrackRecorder(file)
        // the ordinary delete still refuses a file thats not what its summary says...
        reopened.removeSavedTrack(old) {}
        assertTrue(archive.exists())
        assertNotNull(reopened.persistError.value)
        // ...but it now lands in the unreadable rows, which can be binned
        val entry = reopened.unreadableTracks.value.single()
        var finished = false
        reopened.removeUnreadableTrack(entry) { finished = true }
        assertTrue(finished)
        assertFalse(archive.exists())
        assertFalse(File(archive.path + ".summary").exists())
        assertFalse(reopened.hasUnreadableTracks.value)
        assertTrue(reopened.unreadableTracks.value.isEmpty())
        assertEquals(listOf(later), reopened.points.value)
    }

    @Test fun unreadableDeleteLeavesAHealthyTrackAlone() {
        val recorder = twoOutings()
        val old = recorder.savedTracks.value.last()
        val archive = root.root.walk().single { it.extension == "ndjson" && it != file }
        val store = SavedTrackStore(file)
        assertFalse("a track that reads fine isnt what anyone agreed to delete", store.removeUnreadable(archive.name, key))
        assertTrue(archive.exists())
        assertEquals(listOf(first, second), store.points(old, false, key))
        assertTrue(runCatching { store.removeUnreadable("../recording.ndjson", key) }.isFailure)
        assertTrue(file.exists())
    }

    @Test fun deleteThatDiedHalfWayIsFinishedByTheNextListing() {
        val recorder = twoOutings()
        val latest = recorder.savedTracks.value.first()
        val archive = root.root.walk().single { it.extension == "ndjson" && it != file }
        // the point of no return in a delete is the summary being renamed. die right after it
        val marker = File(archive.path + ".removing")
        assertTrue(File(archive.path + ".summary").renameTo(marker))
        val temporary = File(archive.parentFile, "summary-123.tmp").apply { writeText("x") }

        val reopened = TrackRecorder(file)
        assertFalse("the user already confirmed this delete", archive.exists())
        assertFalse(marker.exists())
        assertFalse(temporary.exists())
        assertFalse(reopened.hasUnreadableTracks.value)
        assertEquals(listOf(latest), reopened.savedTracks.value)
    }

    @Test fun summaryWhoseLogWentMissingIsKeptReportedAndRemovable() {
        twoOutings()
        val archive = root.root.walk().single { it.extension == "ndjson" && it != file }
        val orphan = File(archive.path + ".summary")
        assertTrue(archive.delete())

        val reopened = TrackRecorder(file)
        assertTrue(reopened.hasUnreadableTracks.value)
        assertTrue("nothing disappears without the user saying so", orphan.exists())
        assertEquals(1, reopened.savedTracks.value.size)
        val entry = reopened.unreadableTracks.value.single()
        assertEquals(archive.name, entry.name)
        reopened.removeUnreadableTrack(entry) {}
        assertFalse(orphan.exists())
        assertFalse(reopened.hasUnreadableTracks.value)
    }

    @Test fun archiveThatOnlyGotAsFarAsItsSummaryIsNotReportedAndStillCompletes() {
        val recorder = TrackRecorder(file)
        start(recorder)
        recorder.recordPoint(first)
        recorder.stop()
        val track = recorder.savedTracks.value.single()
        // died between writing the archive summary and moving the log: same receipt, sealed again
        val receipt = requireNotNull(SavedTrackStore(file).currentReceipt(key))
        val saved = File(root.root, "saved").apply { mkdirs() }
        File(saved, "${track.id}.ndjson.summary").writeBytes(
            SealedEnvelope.sealFile(
                key,
                Json.encodeToString(SavedTrackStore.Receipt.serializer(), receipt).toByteArray(),
                "tracks/recording.ndjson.summary",
            )
        )

        val reopened = TrackRecorder(file)
        assertFalse(reopened.hasUnreadableTracks.value)
        assertEquals(listOf(track), reopened.savedTracks.value)
        start(reopened)
        assertEquals(listOf(first), SavedTrackStore(file).points(track, false, key))
        assertFalse(reopened.hasUnreadableTracks.value)
    }

    @Test fun archivedLogWithNoSummaryIsListedAsUnreadableAndCanBeRemoved() {
        twoOutings()
        val saved = File(root.root, "saved")
        val stray = File(saved, "0d9f7a52-64a5-4a0c-8a3e-0c9b7c1d2e3f.ndjson").apply { writeText("v1:whatever\n") }
        val reopened = TrackRecorder(file)
        assertTrue(reopened.hasUnreadableTracks.value)
        assertEquals(2, reopened.savedTracks.value.size)
        val entry = reopened.unreadableTracks.value.single()
        assertEquals(stray.name, entry.name)
        reopened.removeUnreadableTrack(entry) {}
        assertFalse(stray.exists())
        assertFalse(reopened.hasUnreadableTracks.value)
        assertEquals(2, reopened.savedTracks.value.size)
    }

    @Test fun failedArchiveKeepsCurrentLogAndDoesNotRetainARecordingKey() {
        val recorder = TrackRecorder(file)
        start(recorder)
        recorder.recordPoint(first)
        recorder.stop()
        val bytes = file.readBytes()
        val blocker = File(root.root, "saved").apply { writeText("already in use") }
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertFalse(recorder.prepareStart())
        assertFalse(recorder.hasRetainedRecordingKey())
        assertTrue(file.readBytes().contentEquals(bytes))
        assertEquals("already in use", blocker.readText())
        assertTrue(blocker.delete())
        start(recorder)
        assertEquals(1, recorder.savedTracks.value.size)
    }

    @Test fun lockedRecoveryPreservesTheOnlyCopyAndRetriesOnUnlock() {
        val original = twoOutings()
        val bytes = file.readBytes()
        SafeStore.keyProvider = SafeStore.KeyProvider { throw DataKey.LockedException() }
        val locked = TrackRecorder(file)
        assertFalse(locked.canExportTrack.value)
        assertTrue(locked.requestStart(LocationAccess.Precise, true))
        assertFalse(locked.prepareStart())
        assertTrue(file.readBytes().contentEquals(bytes))
        SafeStore.keyProvider = SafeStore.KeyProvider { key.copyOf() }
        locked.reloadAfterUnlock()
        assertEquals(original.savedTracks.value, locked.savedTracks.value)
        assertEquals(listOf(later), locked.points.value)
        assertTrue(locked.canExportTrack.value)
    }

    @Test fun legacyPointsMigrateOnceAndRemainRecoveredAfterTheNextOuting() {
        file.writeText("""{"latitude":0.0,"longitude":0.0,"elevationMetres":null,"timeEpochMs":1700000000000}""")
        val recorder = TrackRecorder(file)
        assertTrue(SealedEnvelope.isSealedLine(file.readLines().single()))
        assertTrue(recorder.recovered.value)
        start(recorder)
        recorder.recordPoint(later)
        recorder.stop()
        val tracks = TrackRecorder(file).savedTracks.value
        assertEquals(listOf(SavedTrack.Status.Saved, SavedTrack.Status.Recovered), tracks.map { it.status })
        assertEquals(listOf(first), SavedTrackStore(file).points(tracks.last(), false, key))
    }

    private class Queue : Executor {
        private val pending = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { pending.addLast(command) }
        fun next() = pending.removeFirst().run()
        fun drain() { while (pending.isNotEmpty()) next() }
    }

    @Test fun asyncStartHonoursCancellationAndRejectsStaleActivations() {
        val worker = Queue()
        val main = Queue()
        val recorder = TrackRecorder(file, worker = worker, main = main)
        var activations = 0
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { id -> recorder.whenPrepared(id) { activations++ } }
        recorder.onMissionKeyLock()
        worker.drain()
        main.drain()
        assertEquals(0, activations)
        assertFalse(recorder.hasRetainedRecordingKey())
        assertFalse("a locked activity cannot request a session", recorder.requestStart(LocationAccess.Precise, true))
        recorder.reloadAfterUnlock()
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { id -> recorder.whenPrepared(id) { activations++ } }
        worker.drain()
        recorder.onLocationAccessChanged(LocationAccess.Denied)
        main.drain()
        assertEquals(0, activations)
        // the queued close job is what wipes the copy, so its still there until that runs
        assertTrue(recorder.hasRetainedRecordingKey())
        worker.drain()
        assertFalse(recorder.hasRetainedRecordingKey())
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { id -> recorder.whenPrepared(id) { activations++ } }
        worker.drain()
        main.drain()
        assertEquals(1, activations)
    }

    @Test fun lockingAfterPreparationBeforeMainCallbackCannotAuthoriseBackgroundActivation() {
        val worker = Queue()
        val main = Queue()
        val recorder = TrackRecorder(file, worker = worker, main = main)
        var launched = false
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        recorder.prepareStartAsync { id -> recorder.whenPrepared(id) { launched = true } }
        worker.drain()
        assertTrue(recorder.hasRetainedRecordingKey())
        recorder.onMissionKeyLock()
        main.drain()
        worker.drain()
        assertFalse(launched)
        assertFalse(recorder.hasRetainedRecordingKey())
        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
    }

    @Test fun liveExportIsAFixedPrefixAndNoStaleConfirmationCanDeleteANewTrack() {
        val recorder = TrackRecorder(file)
        start(recorder)
        recorder.recordPoint(first)
        val selected = requireNotNull(recorder.currentTrack.value)
        recorder.recordPoint(second)
        var exported: List<TrackPoint>? = null
        recorder.loadForExport(selected) { exported = it }
        assertEquals(listOf(first), exported)
        recorder.removeSavedTrack(selected) {}
        assertTrue(recorder.isRecording.value)
        recorder.stop()
        val old = recorder.savedTracks.value.single()
        start(recorder)
        recorder.recordPoint(later)
        recorder.removeSavedTrack(old) {}
        assertEquals(listOf(later), recorder.points.value)
        assertEquals(listOf(later), TrackLog.read(file).points)
        assertTrue(recorder.savedTracks.value.isEmpty())
        assertEquals(listOf(first), exported)
    }

    @Test fun archivedExportCannotDeliverCoordinatesAcrossAMissionLock() {
        twoOutings()
        val main = Queue()
        val recorder = TrackRecorder(file, main = main)
        val old = recorder.savedTracks.value.last()
        var exported: List<TrackPoint>? = null
        recorder.loadForExport(old) { exported = it }
        main.drain()
        assertEquals(listOf(first, second), exported)
        recorder.loadForExport(old) { exported = it }
        recorder.onMissionKeyLock()
        main.drain()
        assertEquals(null, exported)
    }

    @Test fun lockedRecordingCanFinishWithoutReopeningTheMissionOrExportingInMemoryPoints() {
        val recorder = TrackRecorder(file)
        start(recorder)
        recorder.recordPoint(first)
        recorder.onMissionKeyLock()
        SafeStore.keyProvider = SafeStore.KeyProvider { throw AssertionError("mission key requested") }
        recorder.recordPoint(second)
        val live = requireNotNull(recorder.currentTrack.value)
        var delivered = false
        recorder.loadForExport(live) { delivered = it != null }
        assertFalse(delivered)
        recorder.stop()
        assertFalse(recorder.hasRetainedRecordingKey())
        assertEquals(2, recorder.savedTracks.value.single().pointCount)
        SafeStore.keyProvider = SafeStore.KeyProvider { key.copyOf() }
        recorder.reloadAfterUnlock()
        assertEquals(listOf(first, second), TrackRecorder(file).points.value)
    }

    @Test fun currentConfirmationCannotRemoveAChangedLog() {
        val recorder = twoOutings()
        file.appendText("v1:another-record")
        val source = file.readBytes()
        recorder.discard()
        assertTrue(file.exists())
        assertTrue(source.contentEquals(file.readBytes()))
        assertNotNull(recorder.persistError.value)
        assertEquals(listOf(later), recorder.points.value)
    }

    @Test fun discardWithNoPresentedTrackCannotDeleteNewData() {
        val recorder = TrackRecorder(file)
        TrackLog.prepareEmpty(file)
        TrackLog.append(file, later, key)
        val source = file.readBytes()
        recorder.discard()
        assertTrue(file.exists())
        assertTrue(source.contentEquals(file.readBytes()))
        assertNotNull(recorder.persistError.value)
    }

    @Test fun largeSealedRecoveryArchivesAndExportsAllTwentyThousandFixes() {
        file.bufferedWriter().use { output ->
            repeat(20_000) { index ->
                val point = first.copy(longitude = index * 0.00003, timeEpochMs = first.timeEpochMs + index * 1000)
                val bytes = Json.encodeToString(TrackPoint.serializer(), point).toByteArray()
                output.appendLine(SealedEnvelope.sealLine(key, bytes, TrackLog.LABEL))
            }
        }
        val recorder = TrackRecorder(file)
        val track = recorder.savedTracks.value.single()
        assertEquals(20_000, track.pointCount)
        assertEquals(19_999_000L, track.durationMillis)
        assertEquals(66_713.6, track.distanceMetres, 0.5)
        assertEquals(SavedTrack.Status.Recovered, track.status)
        start(recorder)
        recorder.recordPoint(later)
        var gpx = ""
        recorder.loadForExport(track) { gpx = GpxExporter.export(checkNotNull(it)) }
        assertEquals(20_000, gpx.lineSequence().count { it.contains("<trkpt ") })
        assertFalse(gpx.contains("151.21"))
        assertEquals(listOf(later), recorder.points.value)
    }

    @Test fun priorLogIsIndependentEvenWhenANewStartIsQueuedWhileWritesAreBlocked() {
        val worker = Executors.newSingleThreadExecutor()
        val release = CountDownLatch(1)
        try {
            val recorder = TrackRecorder(file, worker = worker)
            val begun = CountDownLatch(1)
            assertTrue(recorder.requestStart(LocationAccess.Precise, true))
            recorder.prepareStartAsync { id ->
                recorder.whenPrepared(id) {
                    recorder.onServiceActivated(id)
                    begun.countDown()
                }
            }
            assertTrue(begun.await(5, TimeUnit.SECONDS))
            worker.execute { release.await(5, TimeUnit.SECONDS) }
            recorder.recordPoint(first)
            recorder.recordPoint(second)
            recorder.stop()
            assertTrue(recorder.points.value.isEmpty())
            assertTrue(recorder.requestStart(LocationAccess.Precise, true))
            val restarted = CountDownLatch(1)
            recorder.prepareStartAsync { id -> recorder.whenPrepared(id) { restarted.countDown() } }
            assertTrue(recorder.points.value.isEmpty())
            release.countDown()
            assertTrue(restarted.await(5, TimeUnit.SECONDS))
            assertEquals(0L, file.length())
            val old = recorder.savedTracks.value.single()
            assertEquals(listOf(first, second), SavedTrackStore(file).points(old, false, key))
            assertTrue(recorder.points.value.isEmpty())
        } finally {
            release.countDown()
            worker.shutdownNow()
        }
    }

    @Test fun symbolicLinkAtTheLogPathCannotBeFollowedByMigrationOrAppend() {
        val elsewhere = root.newFile("different-store")
        Files.createSymbolicLink(file.toPath(), elsewhere.toPath())
        val recorder = TrackRecorder(file)
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertFalse(recorder.prepareStart())
        assertTrue(Files.isSymbolicLink(file.toPath()))
        assertEquals(0L, elsewhere.length())
    }

    @Test fun logChangedAfterStopIsMarkedUnavailableUntilAnExplicitRetry() {
        val recorder = twoOutings()
        val source = file.readBytes()
        file.appendText("v1:broken")
        val changed = file.readBytes()
        assertTrue(recorder.requestStart(LocationAccess.Precise, true))
        assertFalse(recorder.prepareStart())
        // Nothing gets archived or overwritten, but the part that still reads isnt held hostage.
        assertTrue(changed.contentEquals(file.readBytes()))
        assertTrue(recorder.currentTrackBlocked.value)
        assertTrue(recorder.canExportTrack.value)
        assertTrue(recorder.hasUnreadableTracks.value)
        assertEquals(listOf(later), recorder.points.value)
        assertEquals(
            com.tacmap.localization.Messages.recordingExistingTrackMessage(),
            recorder.persistError.value,
        )
        file.writeBytes(source)
        recorder.retrySavedTracks()
        assertTrue(recorder.canExportTrack.value)
        assertFalse(recorder.currentTrackBlocked.value)
        assertFalse(recorder.hasUnreadableTracks.value)
    }

    @Test fun eachFixIsDurableBeforePublicationAndStopDrainsAcceptedFixesInOrder() {
        val worker = Queue()
        val recorder = TrackRecorder(file, worker = worker)
        worker.drain()
        val generation = start(recorder)
        recorder.recordPoint(first)
        recorder.recordPoint(first.copy(longitude = 0.000001))
        recorder.recordPoint(second)
        assertTrue(recorder.points.value.isEmpty())
        assertEquals(0L, file.length())
        worker.next()
        val original = recorder.points.value
        assertEquals(listOf(first), original)
        assertEquals(original, TrackLog.read(file).points)
        recorder.stop()
        assertFalse(recorder.isServiceSessionAuthorized(generation))
        assertTrue(recorder.savingTrack.value)
        assertFalse(recorder.canExportTrack.value)
        recorder.recordPoint(later, generation)
        worker.drain()
        assertEquals(listOf(first), original)
        assertEquals(listOf(first, second), recorder.points.value)
        assertEquals(recorder.points.value, TrackLog.read(file).points)
        assertTrue(recorder.canExportTrack.value)
        assertFalse(recorder.savingTrack.value)
        start(recorder)
        recorder.recordPoint(first, generation)
        worker.drain()
        assertTrue(recorder.points.value.isEmpty())
    }

    @Test fun failedWriteInterruptsAndNeverPresentsUnverifiedFixesAsExportable() {
        val worker = Queue()
        var stops = 0
        val recorder = TrackRecorder(file, worker = worker, stopRecordingService = { stops++ })
        worker.drain()
        start(recorder)
        recorder.recordPoint(first)
        worker.drain()
        assertTrue(file.delete())
        recorder.recordPoint(second)
        recorder.recordPoint(later)
        worker.drain()
        assertEquals(1, stops)
        assertEquals(TrackRecordingPhase.Interrupted, recorder.uiState.value.phase)
        assertFalse(recorder.hasRetainedRecordingKey())
        // The log went away under the session, so the close re-reads the disk. A trail that
        // exists nowhere and cant be exported is not left on the map.
        assertTrue(recorder.points.value.isEmpty())
        assertNotNull(recorder.persistError.value)
        assertFalse(recorder.canExportTrack.value)
        assertFalse(file.exists())
    }

    @Test fun staleReceiptAfterArchiveRenameIsResolvedWithoutDuplicatingTheOuting() {
        val recorder = TrackRecorder(file)
        start(recorder)
        recorder.recordPoint(first)
        recorder.stop()
        val metadata = root.root.walk().single { it.extension == "summary" }
        val before = metadata.readBytes()
        start(recorder)
        file.delete()
        metadata.writeBytes(before)
        val reopened = TrackRecorder(file)
        assertEquals(1, reopened.savedTracks.value.size)
        assertTrue(reopened.points.value.isEmpty())
        start(reopened)
    }
}
