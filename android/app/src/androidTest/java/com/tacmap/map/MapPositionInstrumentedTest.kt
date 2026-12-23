package com.tacmap.map

import android.app.Application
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
