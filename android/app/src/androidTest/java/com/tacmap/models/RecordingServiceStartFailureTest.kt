package com.tacmap.models

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.compose.runtime.MutableState
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.tacmap.app.MainActivity
import com.tacmap.app.TacticalApp
import com.tacmap.localization.Messages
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
import java.util.concurrent.CountDownLatch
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
        TrackRecordingService.clearAlert(context)
        // A recorder built with the app's own wiring writes on its own thread, so wait for
        // it to let go before the folder goes. Whatever the test itself made of it
        val used = slot.get(app) as TrackRecorder
        if (original != null && used !== original) {
            val deadline = SystemClock.uptimeMillis() + 10_000
            while (used.hasRetainedRecordingKey() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
        }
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
            onInterrupted = { TrackRecordingService.onInterrupted(context, it) },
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

    /** Through the shell, Android wont let the test itself start an activity this soon after Home. */
    private fun reopenApp() {
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(
                "am start --activity-single-top -n ${context.packageName}/${MainActivity::class.java.name}"
            )
        ).use { it.readBytes() }
    }

    private fun awaitMapOnScreen() {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (!app.mapOnScreen() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
        assertTrue("the map never came up", app.mapOnScreen())
    }

    private fun awaitOffScreen() {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (app.mapOnScreen() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
        assertFalse("the app is still on screen", app.mapOnScreen())
    }

    private fun alertText() = alert()?.notification?.extras?.getString(Notification.EXTRA_TEXT)

    /** Puts the App Lock PIN pad up, or takes it down, without anybody having to type a PIN. */
    @Suppress("UNCHECKED_CAST")
    private fun appLockScreen(up: Boolean) {
        checkNotNull(scenario).onActivity { activity ->
            val locked = MainActivity::class.java.getDeclaredField("locked").apply { isAccessible = true }
            (locked.get(activity) as MutableState<Boolean>).value = up
        }
        instrumentation.waitForIdleSync()
    }

    private fun alert() =
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .firstOrNull { it.id == TrackRecordingService.ALERT_NOTIF_ID }

    private fun awaitAlert(showing: Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while ((alert() != null) != showing && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(50)
        }
        assertEquals("recording alert showing", showing, alert() != null)
    }

    private fun interruptStartWithHome(whileWriterBlocked: () -> Unit) {
        instrumentation.grantRecordingPermissions(notifications = true)
        // the writer is busy, so the log cant be ready by the time the app has gone
        val busy = CountDownLatch(1)
        // long enough for a slow emulator to get as far as Home, the finally lets it go
        worker.execute { busy.await(120, TimeUnit.SECONDS) }
        try {
            val recorder = recorderInRunningApp()
            tapStart(recorder)
            // Home is enough, the key locks whenever the app leaves the screen
            UiDevice.getInstance(instrumentation).pressHome()
            awaitPhase(recorder, TrackRecordingPhase.Interrupted)
            assertEquals(Messages.recordingStartCutShortMessage(), recorder.uiState.value.pendingMessage)
            whileWriterBlocked()
        } finally {
            busy.countDown()
        }
    }

    @Test fun startTheLockInterruptsLeavesANotificationUntilTheAppIsBack() {
        interruptStartWithHome {
            awaitAlert(showing = true)
            assertEquals(
                Messages.recordingStartInterruptedTitle(),
                alert()?.notification?.extras?.getString(Notification.EXTRA_TITLE),
            )
            // the lock's own wording, the general "could not start" one has the same title
            assertEquals(Messages.recordingStartInterruptedText(), alertText())
        }
        assertAppSurvivedAndServiceIsGone()
        assertEquals(
            "gone with the service, or the late start command got to say it again in other words",
            Messages.recordingStartInterruptedText(), alertText(),
        )

        // back on screen with the interrupted start still to show, the app says it itself
        reopenApp()
        awaitAlert(showing = false)
    }

    @Test fun aStartCutShortInOneWindowDoesNotAlertOverAnotherVisibleMap() {
        // Keep a second map registered while the real activity goes through onPause.
        val otherMap = { true }
        app.resumedMaps.onResume(otherMap)
        try {
            interruptStartWithHome {
                assertAppSurvivedAndServiceIsGone()
                assertTrue("the other window lost its map", app.mapOnScreen())
                assertTrue("the other map can show the interruption", alert() == null)
            }
        } finally {
            app.resumedMaps.onPause(otherMap)
            reopenApp()
        }
        awaitMapOnScreen()
    }

    @Test fun recordingThatStopsOffScreenLeavesANotificationUntilTheAppIsBack() {
        instrumentation.grantRecordingPermissions(notifications = true)
        val recorder = recorderInRunningApp()
        tapStart(recorder)
        awaitPhase(recorder, TrackRecordingPhase.Recording)
        UiDevice.getInstance(instrumentation).pressHome()
        awaitOffScreen()
        assertEquals("it keeps recording behind the lock", TrackRecordingPhase.Recording, recorder.uiState.value.phase)

        // what a fix that cant be written does: the recorder gives up by itself
        instrumentation.runOnMainSync { recorder.failRecording(Messages.recordingServiceStoppedMessage()) }
        awaitAlert(showing = true)
        assertEquals(
            Messages.recordingStoppedAlertTitle(),
            alert()?.notification?.extras?.getString(Notification.EXTRA_TITLE),
        )
        assertAppSurvivedAndServiceIsGone()
        assertTrue("the notification went with the service", alert() != null)

        reopenApp()
        awaitAlert(showing = false)
    }

    @Test fun recorderWiredTheWayTheAppWiresItLeavesANotificationToo() {
        instrumentation.grantRecordingPermissions(notifications = true)
        // The app's own constructor, pointed at a throwaway log. Every other test in here
        // wires its recorder up by hand, so a line dropped from the real wiring wouldnt show
        val recorder = TrackRecorder(context, log)
        slot.set(app, recorder)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        // this one uses the real mission key, so wait for the screen to have opened it
        awaitMapOnScreen()
        tapStart(recorder)
        awaitPhase(recorder, TrackRecordingPhase.Recording)
        UiDevice.getInstance(instrumentation).pressHome()
        awaitOffScreen()

        instrumentation.runOnMainSync { recorder.failRecording(Messages.recordingServiceStoppedMessage()) }
        awaitAlert(showing = true)
        assertEquals(Messages.recordingStoppedAlertText(), alertText())
        // the real service stop is wired too
        assertAppSurvivedAndServiceIsGone()
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (recorder.hasRetainedRecordingKey() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
        assertFalse("the recorder never let go of its key", recorder.hasRetainedRecordingKey())
        // dont leave the next test to start from the home screen
        reopenApp()
        awaitMapOnScreen()
    }

    @Test fun startingAgainFromTheScreenTakesAnOldNotificationDown() {
        instrumentation.grantRecordingPermissions(notifications = true)
        // left over from a start the app no longer knows about, a process death say
        TrackRecordingService.notifyStartInterrupted(context)
        awaitAlert(showing = true)
        val recorder = recorderInRunningApp()
        awaitMapOnScreen()
        assertTrue("nothing to show for it, so it should still be up", alert() != null)

        // Start the way the menu does, through the screen. Thats where the clearing lives,
        // tapStart() goes straight to the recorder and would skip it
        checkNotNull(scenario).onActivity { activity ->
            MainActivity::class.java.getDeclaredMethod("requestTrackRecordingStart")
                .apply { isAccessible = true }
                .invoke(activity)
        }
        // if this one fails the start never got going (location off on the device?), and
        // thats not the clearing's fault
        assertTrue(
            "the start was refused: ${recorder.uiState.value.phase}",
            recorder.uiState.value.phase in setOf(TrackRecordingPhase.Starting, TrackRecordingPhase.Recording),
        )
        awaitAlert(showing = false)
        awaitPhase(recorder, TrackRecordingPhase.Recording)
    }

    @Test fun recordingThatStopsOnScreenLeavesNoNotification() {
        instrumentation.grantRecordingPermissions(notifications = true)
        val recorder = recorderInRunningApp()
        tapStart(recorder)
        awaitPhase(recorder, TrackRecordingPhase.Recording)

        instrumentation.runOnMainSync { recorder.failRecording(Messages.recordingServiceStoppedMessage()) }
        // a notification would come one main-queue hop behind the failure, so let that run
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync { }
        assertAppSurvivedAndServiceIsGone()
        assertTrue("the app is on screen and says it itself", alert() == null)
    }

    @Test fun notificationStaysWhenTheAppComesBackWithNothingToShow() {
        instrumentation.grantRecordingPermissions(notifications = true)
        // what a process that died in the background leaves behind: the notification, and a
        // recorder that knows nothing about the start it was for
        TrackRecordingService.notifyStartInterrupted(context)
        awaitAlert(showing = true)

        // launch only returns once the activity is resumed, so its onResume has had its say
        val recorder = recorderInRunningApp()
        assertEquals(TrackRecordingPhase.Idle, recorder.uiState.value.phase)
        // a cancel takes a moment to show up in the active list, dont look too soon
        SystemClock.sleep(2_000)
        assertTrue("the only explanation left was cleared", alert() != null)
    }

    @Test fun recordingThatStopsBehindTheAppLockScreenStillLeavesANotification() {
        instrumentation.grantRecordingPermissions(notifications = true)
        val recorder = recorderInRunningApp()
        tapStart(recorder)
        awaitPhase(recorder, TrackRecordingPhase.Recording)
        // resumed, but its the PIN pad thats showing and that says nothing about recordings
        appLockScreen(up = true)

        instrumentation.runOnMainSync { recorder.failRecording(Messages.recordingServiceStoppedMessage()) }
        awaitAlert(showing = true)
        assertEquals(Messages.recordingStoppedAlertText(), alertText())
    }

    @Test fun notificationWaitsBehindTheAppLockScreenAndGoesOnceTheMapIsBack() {
        instrumentation.grantRecordingPermissions(notifications = true)
        val recorder = recorderInRunningApp()
        tapStart(recorder)
        awaitPhase(recorder, TrackRecordingPhase.Recording)
        UiDevice.getInstance(instrumentation).pressHome()
        awaitOffScreen()
        instrumentation.runOnMainSync { recorder.failRecording(Messages.recordingServiceStoppedMessage()) }
        awaitAlert(showing = true)

        // comes back to the PIN pad: resumed, with an interrupted recording, and nothing on
        // screen to say so
        appLockScreen(up = true)
        reopenApp()
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (checkNotNull(scenario).state != Lifecycle.State.RESUMED && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(50)
        }
        assertEquals(Lifecycle.State.RESUMED, checkNotNull(scenario).state)
        SystemClock.sleep(2_000)
        assertTrue("cleared behind the PIN pad, before the app had said anything", alert() != null)

        // PIN done, the map and its dialog are back
        appLockScreen(up = false)
        awaitAlert(showing = false)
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
