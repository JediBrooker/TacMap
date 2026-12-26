package com.tacmap.models

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.app.ActivityCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Latest GPS fix as a StateFlow so Composables can observe it directly.
 *
 * Deliberately the PLATFORM [LocationManager] with GPS_PROVIDER, not Google's
 * FusedLocationProviderClient. Fused is network-assisted: it phones Google
 * servers for Wi-Fi/cell positioning. GPS_PROVIDER is pure on-device satellites,
 * so acquiring a fix leaks nothing. For a tool whose whole point is not phoning
 * home, that trade (raw GPS, no network assist) is the right one.
 *
 * GPS needs ACCESS_FINE_LOCATION. With only coarse granted we don't fall back to
 * NETWORK_PROVIDER, because that's the network-assisted path we're avoiding - a
 * coarse-only install simply gets no fix, and the app already handles that.
 */
class LocationService(context: Context) : LocationListener {

    private val appContext = context.applicationContext
    private val locationManager =
        appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private val _lastLocation = MutableStateFlow<Location?>(null)
    val lastLocation: StateFlow<Location?> = _lastLocation.asStateFlow()

    private var isRunning = false

    // API 26 still needs the full interface (the extra methods only got defaults
    // in API 30), so this can't be a lambda.
    override fun onLocationChanged(location: Location) { _lastLocation.value = location }
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) _lastLocation.value = null
    }
    @Deprecated("Deprecated in API 29, still required on API 26-28")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    fun locationAccess(): LocationAccess = LocationAccessPolicy.resolve(
        fineGranted = hasFineLocationPermission(),
        coarseGranted = hasCoarseLocationPermission(),
    )

    fun hasPermission(): Boolean = locationAccess() != LocationAccess.Denied

    fun hasPrecisePermission(): Boolean = locationAccess() == LocationAccess.Precise

    fun isGpsEnabled(): Boolean =
        runCatching { locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) }
            .getOrDefault(false)

    private fun hasFineLocationPermission(): Boolean =
        ActivityCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasCoarseLocationPermission(): Boolean =
        ActivityCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start() {
        // Permission or the system setting may have changed while paused.
        if (!hasFineLocationPermission() || !isGpsEnabled()) {
            _lastLocation.value = null
            return
        }
        if (isRunning) return

        // The map checks elapsed age before using this cached fix.
        _lastLocation.value = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
        locationManager.requestLocationUpdates(
            LocationManager.GPS_PROVIDER,
            1_000L, // ~1s, matches the old fused cadence
            0f,
            this,
            Looper.getMainLooper()
        )
        isRunning = true
    }

    fun stop() {
        if (!isRunning) return
        locationManager.removeUpdates(this)
        isRunning = false
    }
}
