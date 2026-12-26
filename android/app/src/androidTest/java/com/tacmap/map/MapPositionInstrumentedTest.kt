package com.tacmap.map

import android.Manifest
import android.app.Application
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ActivityScenario
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.tacmap.app.MainActivity
import com.tacmap.localization.L10n
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** Feed platform callbacks directly. No real GPS fix or location permission is required. */
@RunWith(AndroidJUnit4::class)
class MapPositionInstrumentedTest {
    private fun fix(lat: Double, lon: Double, ageSeconds: Long = 0) =
        Location(LocationManager.GPS_PROVIDER).apply {
            latitude = lat
            longitude = lon
            accuracy = 5f
            time = System.currentTimeMillis() - ageSeconds * 1000
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos() - ageSeconds * 1_000_000_000L
        }

    private fun withMap(check: (MapViewModel) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as Application
        instrumentation.runOnMainSync {
            val store = ViewModelStore()
            try {
                val factory = ViewModelProvider.AndroidViewModelFactory.getInstance(app)
                check(ViewModelProvider(store, factory)[MapViewModel::class.java])
            } finally {
                store.clear()
            }
        }
    }

    @Test fun lockedHeaderCannotDropAPinButUnlockedHeaderCan() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) {
            instrumentation.uiAutomation.executeShellCommand("pm grant ${context.packageName} $permission")
                .let { ParcelFileDescriptor.AutoCloseInputStream(it).use { input -> input.readBytes() } }
        }
        FirstRunTips.markSeen(context)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            fun control(label: String) = requireNotNull(device.wait(Until.findObject(By.desc(L10n.text(label))), 12_000))
            val header = By.descContains(L10n.text("%1\$s coordinate %2\$s", "MGRS", "").trim())
            val add = By.desc(L10n.text("Add symbol at crosshair"))
            val undo = By.desc(L10n.text("Undo"))
            assertTrue(device.wait(Until.hasObject(add), 12_000))
            control("Lock graphics in place").click()
            assertTrue(device.wait(Until.gone(add), 5_000))
            requireNotNull(device.wait(Until.findObject(header), 5_000)).longClick()
            control("Menu").click()
            requireNotNull(device.wait(Until.findObject(By.text(L10n.text("Symbology"))), 5_000)).click()
            assertTrue(device.wait(Until.hasObject(By.text(com.tacmap.localization.Messages.graphicsUnlockToEdit())), 5_000))
            assertFalse(device.hasObject(By.text(L10n.text("Military Unit"))))
            device.pressBack()
            control("Graphics locked — tap to unlock").click()
            assertTrue(device.wait(Until.hasObject(add), 5_000))
            assertFalse("A locked press added a pin", device.wait(Until.hasObject(undo), 1_500))
            requireNotNull(device.wait(Until.findObject(header), 5_000)).longClick()
            control("Undo").click()
        } finally {
            scenario.close()
        }
    }

    @Test fun offlineActionsAndIndependentHeaderButtonsAreReachable() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) {
            instrumentation.uiAutomation.executeShellCommand("pm grant ${context.packageName} $permission")
                .let { ParcelFileDescriptor.AutoCloseInputStream(it).use { input -> input.readBytes() } }
        }
        FirstRunTips.markSeen(context)
        ActivityScenario.launch(MainActivity::class.java).use {
            fun find(selector: androidx.test.uiautomator.BySelector) =
                requireNotNull(device.wait(Until.findObject(selector), 8_000)) { "Missing $selector" }
            val add = By.text(com.tacmap.localization.Messages.fieldAddMap())
            val target = (48 * context.resources.displayMetrics.density).toInt()
            val format = By.desc(com.tacmap.localization.Messages.coordChipHint("MGRS"))
            val bearing = By.descContains("G-M")
            val formatChip = find(format)
            assertTrue("Format hit area", formatChip.visibleBounds.height() >= target)
            assertTrue("Format chip is a button", formatChip.isClickable && formatChip.isEnabled)
            val compass = find(bearing)
            assertTrue("Bearing hit area", compass.visibleBounds.height() >= target)
            assertTrue("Bearing chip is a button", compass.isClickable && compass.isEnabled)
            val elevation = find(By.descContains("ELEV"))
            assertTrue("Elevation hit area", elevation.visibleBounds.height() >= target)
            assertTrue("Elevation chip is a button", elevation.isClickable && elevation.isEnabled)
            // The hint already says whats on the chip. If the chip's own text is a second
            // node, TalkBack stops on it again right after the button.
            assertEquals("Format chip is read once", 0, device.findObjects(By.text("MGRS")).size)
            assertEquals("Bearing chip is read once", 0, device.findObjects(By.textContains("G-M")).size)
            // Material puts the click action on the button around the text node.
            val label = find(add)
            val button = if (label.isClickable) label else requireNotNull(label.parent)
            assertTrue("Offline import should be actionable", button.isClickable && button.isEnabled)
            assertTrue("Offline import hit area", button.visibleBounds.height() >= target)
            find(By.desc(com.tacmap.localization.Messages.fieldClosePrompt())).click()
            assertTrue(device.wait(Until.gone(add), 3_000))
            find(By.desc(L10n.text("Menu"))).click()
            find(By.text(com.tacmap.localization.Messages.fieldReadiness())).click()
            find(By.text(com.tacmap.localization.Messages.fieldTracks())).click()
            // The sheet's own Done button, so this doesnt care whether the emulator already
            // has a saved track on it. (The offline prompt above still needs an install with
            // no offline map selected, thats the only state it exists in.)
            find(By.text(L10n.text("Done")))
        }
    }

    @Test fun gpsMovementCannotChangeTheCrosshairOrPinTarget() = withMap { vm ->
        vm.locationService.onLocationChanged(fix(45.0, 10.0))
        vm.locationService.onLocationChanged(fix(45.001, 10.001))
        assertEquals(45.0 to 10.0, vm.headerCoordinate)
        assertEquals(wgs84Text(45.0, 10.0), vm.headerWgs84)
        vm.centreOnUser()
        assertEquals(45.001 to 10.001, vm.headerCoordinate)
    }

    @Test fun firstFixCannotUndoAnIntentionalCameraMove() = withMap { vm ->
        vm.flyTo(10.0, 20.0)
        vm.locationService.onLocationChanged(fix(45.0, 10.0))
        assertEquals(10.0 to 20.0, vm.headerCoordinate)
    }

    @Test fun staleOrDisabledLocationCannotRecentreTheMap() = withMap { vm ->
        vm.locationService.onLocationChanged(fix(45.0, 10.0, ageSeconds = 90))
        assertNull(vm.pendingCameraTarget.value)
        vm.locationService.onLocationChanged(fix(45.0, 10.0))
        vm.locationService.onProviderDisabled(LocationManager.GPS_PROVIDER)
        vm.flyTo(11.0, 21.0)
        vm.centreOnUser()
        assertEquals(11.0 to 21.0, vm.headerCoordinate)
    }
}
