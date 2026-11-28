package com.tacmap.film

import android.content.Intent
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.ParcelFileDescriptor
import android.view.Display
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.tacmap.app.DebugLaunchHooks
import com.tacmap.app.MainActivity
import com.tacmap.app.TacticalApp
import com.tacmap.localization.L10n
import com.tacmap.localization.Messages
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern
import kotlin.math.abs

/**
 * Android takes for the website film (scripts/film_capture/README.md). record.py
 * films each test as one continuous clip with `screenrecord`, on the separate
 * com.tacmap.film debug build. Debug hooks only import the public USGS GeoPDF,
 * place the camera, turn the grid on and lift FLAG_SECURE so the recorder sees
 * the app; everything on screen is the app's real UI and the device's real
 * status bar. Actions are slow on purpose, with a hold after each result.
 *
 * Skipped unless the filmOutput argument is set, so connectedDebugAndroidTest
 * runs (CI included) never execute it.
 */
@RunWith(AndroidJUnit4::class)
class FilmCaptureTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val context = instr.targetContext
    private val device = UiDevice.getInstance(instr)
    private val opsec get() = (context.applicationContext as TacticalApp).opsec
    private var scenario: ActivityScenario<MainActivity>? = null
    private lateinit var recording: String
    private lateinit var output: File
    private var started = 0L
    private val taps = JSONArray()
    private val marks = JSONArray()

    /** Full display in pixels, as screenrecord films it (status and navigation bars included). */
    private val screen: Point by lazy {
        val displays = requireNotNull(context.getSystemService(DisplayManager::class.java))
        val display = requireNotNull(displays.getDisplay(Display.DEFAULT_DISPLAY))
        Point().also { size ->
            @Suppress("DEPRECATION")
            display.getRealSize(size)
        }
    }

    @Before
    fun setUp() {
        val out = InstrumentationRegistry.getArguments().getString("filmOutput")
        assumeTrue("Film capture only: record.py passes filmOutput (scripts/film_capture/README.md)", out != null)
        // the takes change settings and import a map: never in the owner's com.tacmap
        check(context.packageName == "com.tacmap.film") {
            "Film takes run only in com.tacmap.film: build with -PtacmapFilmCapture=true (record.py does)"
        }
        recording = requireNotNull(args.getString("filmRecording")) {
            "filmRecording names the take, e.g. android-signal"
        }
        output = dataPath(checkNotNull(out))
        started = System.currentTimeMillis()
    }

    /**
     * Writes <filmOutput>/<filmRecording>.taps.json on the device clock:
     * {"taps": [{"wall", "x", "y"}], "marks": [{"name", "wall"}]}. record.py
     * moves it to the host clock beside the clip.
     */
    @After
    fun tearDown() {
        if (!::output.isInitialized) return // skipped: nothing was filmed
        try {
            output.mkdirs()
            val log = File(output, "$recording.taps.json")
            val partial = File(output, "$recording.taps.json.partial")
            partial.writeText(JSONObject().put("taps", taps).put("marks", marks).toString(2))
            check(partial.renameTo(log)) { "Could not write $log" }
        } finally {
            scenario?.close()
        }
    }

    // ---- takes ------------------------------------------------------------------

    /**
     * Shot 1: the GeoPDF offline with the grid on, held while record.py puts the
     * emulator into airplane mode (airplaneAt in shots.json). The map stays.
     * record.py checks the switch landed between map-ready and hold-end.
     */
    @Test
    fun filmSignal() {
        launch(pdf = geoPdf(), camera = MAP_CAMERA, online = false)
        waitForPdf()
        hold(3_000) // tiles sharpen; on a retake, the re-import's duplicate notice goes
        mark("map-ready")
        hold(SIGNAL_HOLD_MS)
        mark("hold-end")
    }

    /**
     * Shot 6, Android side: join the room in teamCode as BRAVO, close the sheet,
     * then wait for the iPhone's symbol (ios-team places it at its crosshair,
     * the same point as this camera) and hold so its arrival reads. With
     * filmCompanion it only stays in the room, so ios-account lists a member.
     */
    @Test
    fun filmTeamAndroid() {
        val code = requireNotNull(args.getString("teamCode")) {
            "teamCode is not set (record.py passes it from room.private)"
        }
        grantForUnitSync()
        check(opsec.setRelayUrl(RELAY)) { "The relay URL $RELAY was refused" }
        launch(camera = TEAM_CAMERA, online = true)
        menu(L10n.text("Layers and Labels"))
        tap(menuRow(L10n.text("Satellite (Esri)")))
        device.pressBack()
        waitFor(By.text(L10n.text("Online basemap")), 30_000)
        hold(2_000)
        joinRoom(code)
        mark("room-closed") // no join code on screen from here on
        if (args.getString("filmCompanion") == "true") {
            // Named arrivals are released by the host once the whole roster is filmed.
            hold(if (args.containsKey("filmCallsign")) 600_000L else COMPANION_HOLD_MS)
            return
        }
        val left = TAKE_LIMIT_MS - (System.currentTimeMillis() - started) - ARRIVAL_HOLD_MS
        check(left > 10_000) { "No time left before screenrecord's limit to wait for the iPhone's symbol" }
        waitForIncomingSymbol(minOf(SYMBOL_WAIT_MS, left))
        mark("symbol-arrived")
        hold(ARRIVAL_HOLD_MS)
    }

    // ---- shared steps -----------------------------------------------------------

    /**
     * Unit Sync as BRAVO in the room [code]. A device already in that room stays
     * in it, so the code is on screen as rarely as possible.
     */
    private fun joinRoom(code: String) {
        menu(L10n.text("Unit Sync"))
        waitFor(By.text(L10n.text("Done"))) // pinned under the dialog's scrolling content
        hold(1_000)
        // selectors with the code stay out of failure messages: hasObject only
        if (!device.hasObject(By.textContains(code))) {
            device.findObject(By.text(L10n.text("Leave room")))?.let { tap(it); hold(1_500) }
            check(device.findObjects(By.clazz(EDIT_TEXT)).size >= 2) { "No join form in Unit Sync" }
            device.findObjects(By.clazz(EDIT_TEXT))[0].text = "FIELD TEAM" // room name, stays on this device
            hold(800)
            device.findObjects(By.clazz(EDIT_TEXT))[1].text = code
            hold(1_000)
            tap(waitFor(By.text(L10n.text("Join / create"))))
            hold(1_000)
            // a v3 room asks before sharing location; the permissions are already granted
            device.wait(Until.findObject(By.text(L10n.text("Enable & Join"))), 5_000)?.let { tap(it) }
            check(device.wait(Until.hasObject(By.text(L10n.text("Leave room"))), 30_000)) { "Did not join the room" }
        }
        check(device.wait(Until.hasObject(By.text(L10n.text("Connected"))), 45_000)) {
            "Not connected to the relay: is `wrangler dev --port 8794` running, " +
                "and adb reverse set (record.py does it)?"
        }
        hold(1_500)
        setCallsign(args.getString("filmCallsign") ?: "BRAVO")
        tap(waitFor(By.text(L10n.text("Done"))))
        hold(2_000)
    }

    /** The Callsign field sits under "Your Identity", further down the dialog. */
    private fun setCallsign(name: String) {
        repeat(6) {
            val heading = device.findObject(By.text(L10n.text("Your Identity")))
            val field = heading?.let { h ->
                device.findObjects(By.clazz(EDIT_TEXT)).firstOrNull { it.visibleBounds.top >= h.visibleBounds.bottom }
            }
            if (field != null) {
                field.text = name
                hold(1_000)
                return
            }
            device.findObject(By.clazz(SCROLL_VIEW))?.scroll(Direction.DOWN, 0.3f, 600)
            hold(800)
        }
        error("No Callsign field in Unit Sync")
    }

    /**
     * Waits until one more small, described node (a map symbol: its description is
     * the symbol's name) sits near the middle of the screen than before. The
     * count settles first, so symbols already in the room don't count.
     */
    private fun waitForIncomingSymbol(timeoutMs: Long) {
        val before = settledSymbolCount()
        val end = System.currentTimeMillis() + timeoutMs
        while (symbolsNearCentre() <= before) {
            check(System.currentTimeMillis() < end) {
                "No symbol arrived near the middle of the map within ${timeoutMs / 1000} s. Is ios-team running in " +
                    "the same room, and did the map stay on $TEAM_CAMERA?"
            }
            Thread.sleep(250)
        }
    }

    private fun settledSymbolCount(): Int {
        var count = symbolsNearCentre()
        var since = System.currentTimeMillis()
        val end = since + 12_000
        while (System.currentTimeMillis() - since < 3_000 && System.currentTimeMillis() < end) {
            Thread.sleep(500)
            val now = symbolsNearCentre()
            if (now != count) {
                count = now
                since = System.currentTimeMillis()
            }
        }
        return count
    }

    private fun symbolsNearCentre(): Int {
        val reach = screen.x * 0.15
        val small = screen.x * 0.4 // leaves out the map itself ("PDF map rendered: ...") and panels
        return device.findObjects(By.desc(Pattern.compile("(?s).+"))).count { node ->
            runCatching {
                val b = node.visibleBounds
                b.width() < small && b.height() < small &&
                    abs(b.exactCenterX() - screen.x / 2f) < reach && abs(b.exactCenterY() - screen.y / 2f) < reach
            }.getOrDefault(false) // a node can go stale mid-count
        }
    }

    // ---- launch -----------------------------------------------------------------

    private fun launch(pdf: File? = null, camera: String, online: Boolean) {
        // night mode hides the status bar, whose network icons the film shows
        check(opsec.setNightMode(false)) { "Could not turn night mode off" }
        check(opsec.setOnlineBasemaps(online) && opsec.setOnlineLookups(online)) { "Could not set the online settings" }
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(DebugLaunchHooks.EXTRA_CAMERA, camera)
            .putExtra(DebugLaunchHooks.EXTRA_GRID, "1")
            .putExtra(DebugLaunchHooks.EXTRA_ALLOW_SCREENSHOTS, "1") // screenrecord films FLAG_SECURE as black
        if (pdf != null) intent.putExtra(DebugLaunchHooks.EXTRA_IMPORT_PDF, pdf.absolutePath)
        scenario = ActivityScenario.launch<MainActivity>(intent)
        hold(4_000)
    }

    private fun waitForPdf() {
        waitFor(By.desc(L10n.text("Menu")), 60_000)
        check(device.wait(Until.hasObject(By.descStartsWith("PDF map rendered")), 120_000)) {
            "The GeoPDF never rendered"
        }
    }

    /** filmGeoPdf: record.py copies the GeoPDF into the app's own files (the app can't read /data/local/tmp). */
    private fun geoPdf(): File {
        val pdf = dataPath(args.getString("filmGeoPdf") ?: "files/film-fixtures/USGS_SF_North.pdf")
        check(pdf.isFile) { "No GeoPDF at $pdf: record.py copies it there (README.md, Fixtures)" }
        return pdf
    }

    /** Relative paths are in the app's data directory, where `run-as` starts. */
    private fun dataPath(path: String): File = if (path.startsWith("/")) File(path) else File(context.dataDir, path)

    /** Enable & Join turns location sharing on; granted here, so no system prompt covers the take. */
    private fun grantForUnitSync() {
        for (permission in listOf(
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.POST_NOTIFICATIONS", // API 33+; older devices just print an error
        )) {
            // as NightModeTest: UiAutomation.grantRuntimePermission needs API 28
            ParcelFileDescriptor.AutoCloseInputStream(
                instr.uiAutomation.executeShellCommand("pm grant ${context.packageName} $permission"),
            ).use { it.readBytes() }
        }
    }

    // ---- pacing and the tap log ---------------------------------------------------

    private fun hold(ms: Long) = Thread.sleep(ms)

    private fun now() = System.currentTimeMillis() / 1000.0

    /** Logs the node's centre, normalised to the full display, then taps it there. */
    private fun tap(node: UiObject2) {
        val c = node.visibleCenter
        val x = c.x.toDouble() / screen.x
        val y = c.y.toDouble() / screen.y
        taps.put(JSONObject().put("wall", now()).put("x", x).put("y", y))
        node.click()
    }

    /** A named moment in the tap log, to help choose segments. trim.py ignores it. */
    private fun mark(name: String) {
        marks.put(JSONObject().put("name", name).put("wall", now()))
    }

    // ---- UI helpers -------------------------------------------------------------

    private fun waitFor(selector: BySelector, timeoutMs: Long = 15_000): UiObject2 =
        requireNotNull(device.wait(Until.findObject(selector), timeoutMs)) { "Missing $selector" }

    /** The menu is the one place the trial shows. The viewer banner means tools are locked. */
    private fun menu(row: String) {
        tap(waitFor(By.desc(L10n.text("Menu"))))
        hold(1_000)
        check(!device.hasObject(By.textContains(Messages.viewerMenuBannerTitle()))) {
            "Tools are locked: the film app's free trial is over. Re-run record.py with --fresh-install " +
                "(it reinstalls com.tacmap.film only); do not patch the gate."
        }
        tap(menuRow(row))
        hold(1_500)
    }

    /** The lowest match: while connected, the map header also says "Unit Sync". */
    private fun menuRow(text: String): UiObject2 {
        repeat(4) {
            device.wait(Until.hasObject(By.text(text)), 2_000)
            device.findObjects(By.text(text)).maxByOrNull { it.visibleBounds.top }?.let { return it }
            device.findObject(By.clazz(SCROLL_VIEW))?.scroll(Direction.DOWN, 0.5f, 600)
            hold(800)
        }
        error("No menu row $text")
    }

    private companion object {
        const val EDIT_TEXT = "android.widget.EditText"
        const val SCROLL_VIEW = "android.widget.ScrollView"
        const val RELAY = "ws://127.0.0.1:8794" // record.py runs `adb reverse tcp:8794 tcp:8794`
        const val MAP_CAMERA = "37.788,-122.445,15,0" // mapCamera in FilmCaptureTests.swift
        const val TEAM_CAMERA = "37.774,-122.445,14,0" // teamCamera in FilmCaptureTests.swift
        const val SIGNAL_HOLD_MS = 12_000L
        const val SYMBOL_WAIT_MS = 90_000L
        const val ARRIVAL_HOLD_MS = 4_000L
        const val COMPANION_HOLD_MS = 150_000L // not recorded so the 180s cap doesnt apply. has to outlast ios-account (joins ~30s in, then waits up to 90s for members)
        // record.py stops screenrecord at 180 s from about this test's start; keep a margin
        const val TAKE_LIMIT_MS = 170_000L
    }
}
