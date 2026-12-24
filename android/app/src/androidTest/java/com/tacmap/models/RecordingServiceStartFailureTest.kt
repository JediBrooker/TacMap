package com.tacmap.models

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tacmap.app.MainActivity
import com.tacmap.app.TacticalApp
import com.tacmap.map.FirstRunTips
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Runs the real foreground service. Android kills the whole app when a service that was
 * asked for with startForegroundService gets stopped before it has called startForeground,
 * and only a real system does that, so the JVM tests cant see it. A regression here doesnt
 * show up as a failed assert: the run dies with "Process crashed".
 *
 * Uses a throwaway recorder wired like the real one (own writer thread, real service stop),
 * never the user's track.
 */
@RunWith(AndroidJUnit4::class)
class RecordingServiceStartFailureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val app = context.applicationContext as TacticalApp
    private val slot = TacticalApp::class.java.getDeclaredField("trackRecorder").apply { isAccessible = true }
    private val worker = Executors.newSingleThreadExecutor()
    private val folder = File(context.cacheDir, "start-failure-${UUID.randomUUID()}")
    private val log = File(folder, "recording.ndjson")
    private var original: TrackRecorder? = null
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        assumeTrue(!app.trackRecorder.isRecording.value)
        original = app.trackRecorder
        instrumentation.grantRecordingPermissions()
        // The first-run tips dialog would sit over the map.
        FirstRunTips.markSeen(context)
        folder.mkdirs()
    }

    @After fun tearDown() {
        // JUnit also calls tearDown when the active-recording assumption skips the test.
        instrumentation.runOnMainSync {
            val recorder = slot.get(app) as TrackRecorder
            if (original != null && recorder !== original) recorder.stop()
        }
        instrumentation.waitForIdleSync()
        scenario?.close()
        original?.let { slot.set(app, it) }
        worker.shutdown()
        val drained = worker.awaitTermination(10, TimeUnit.SECONDS)
        // clean up first, a failed assert would leave the test log in the cache folder
        folder.deleteRecursively()
        assertTrue("recording writer did not drain", drained)
    }

    /** Same wiring as TacticalApp gives the real one, then the app is opened on top of it. */
    private fun recorderInRunningApp(): TrackRecorder {
        val mainThread = Handler(Looper.getMainLooper())
        val recorder = TrackRecorder(
            logFile = log,
            stopRecordingService = { TrackRecordingService.stop(context) },
            worker = worker,
            main = Executor { mainThread.post(it) },
            recordingKeyProvider = { ByteArray(32) { 42 } },
        )
        slot.set(app, recorder)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        return recorder
    }

    private fun tapStart(recorder: TrackRecorder, thenOnTheSameTurn: () -> Unit = {}) {
        checkNotNull(scenario).onActivity { activity ->
            assertTrue(recorder.requestStart(LocationAccess.Precise, true))
            recorder.prepareStartAsync { generation -> TrackRecordingService.start(activity, generation) }
            thenOnTheSameTurn()
        }
    }

    private fun awaitPhase(recorder: TrackRecorder, phase: TrackRecordingPhase) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (recorder.uiState.value.phase != phase && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(50)
        }
        assertEquals(phase, recorder.uiState.value.phase)
    }

    /**
     * Android acts on a too-early stop within a moment. So give it a few seconds: if we
     * are still here after that the app survived, and then the service has to be gone too.
     */
    private fun assertAppSurvivedAndServiceIsGone() {
        SystemClock.sleep(3_000)
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val deadline = SystemClock.uptimeMillis() + 10_000
        @Suppress("DEPRECATION")
        fun running() = manager.getRunningServices(Int.MAX_VALUE)
            .any { it.service.className == TrackRecordingService::class.java.name }
        while (running()) {
            assertTrue("the recording service is still running", SystemClock.uptimeMillis() < deadline)
            SystemClock.sleep(100)
        }
    }

    @Test fun startThatCannotPrepareLeavesTheAppRunning() {
        // a log that wont read: preparing fails the moment the writer gets to it, which is
        // well before the service has had its start command
        log.writeText("v1:torn\n")
        val recorder = recorderInRunningApp()

        tapStart(recorder)
        awaitPhase(recorder, TrackRecordingPhase.Interrupted)
        assertAppSurvivedAndServiceIsGone()
    }

    @Test fun stopRightAfterStartLeavesTheAppRunning() {
        val recorder = recorderInRunningApp()

        // same main-thread turn, so the start command cant have reached the service yet
        tapStart(recorder) { recorder.stop() }
        assertAppSurvivedAndServiceIsGone()
        assertEquals(TrackRecordingPhase.Idle, recorder.uiState.value.phase)
    }

    @Test fun normalStartRecordsAndStopTakesTheServiceDown() {
        val recorder = recorderInRunningApp()

        tapStart(recorder)
        awaitPhase(recorder, TrackRecordingPhase.Recording)
        instrumentation.runOnMainSync { recorder.stop() }
        assertAppSurvivedAndServiceIsGone()
        assertEquals(TrackRecordingPhase.Idle, recorder.uiState.value.phase)
    }

    @Test fun rejectedCloseStillStopsTheRealServiceAndReleasesTheKey() {
        val recorder = recorderInRunningApp()
        tapStart(recorder)
        awaitPhase(recorder, TrackRecordingPhase.Recording)

        instrumentation.runOnMainSync {
            // Refuse the close job while allowing any accepted fixes to finish.
            worker.shutdown()
            recorder.stop()
        }

        assertAppSurvivedAndServiceIsGone()
        assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS))
        assertFalse(recorder.savingTrack.value)
        assertFalse(recorder.hasRetainedRecordingKey())
    }
}
