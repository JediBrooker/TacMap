package com.tacmap.models

import android.content.res.Configuration
import com.tacmap.localization.AppLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

import com.tacmap.localization.LocalizedMessage

import com.tacmap.localization.Messages

import com.tacmap.localization.L10n

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.tacmap.app.TacticalApp

/**
 * Foreground service that keeps GPS location delivery alive while a GPX track
 * is recording and the app is backgrounded or the screen is locked.
 *
 * Uses the platform [LocationManager] GPS_PROVIDER (on-device satellites), not
 * Google's fused provider, so background recording leaks nothing to Google. See
 * [LocationService] for the why. Runs its own listener so fixes keep flowing
 * into the app-scoped [TrackRecorder] even when the Activity is destroyed.
 */
class TrackRecordingService : Service() {

    private var locationListener: LocationListener? = null
    private var activeGeneration: Long? = null

    private val languageScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        languageScope.launch {
            AppLanguage.selections.drop(1).collect { refreshNotification() }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshNotification()
    }

    /** Update the existing notification only; never start a session or touch GPS. */
    private fun refreshNotification() {
        val generation = activeGeneration ?: return
        if ((application as TacticalApp).trackRecorder.requestedServiceGeneration() != generation) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { manager.notify(NOTIF_ID, buildNotification()) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val recorder = (application as TacticalApp).trackRecorder
        val delivered = intent?.getLongExtra(EXTRA_GENERATION, -1L)
        // Before anything else, whatever this command turns out to be. Every one of them was
        // sent with startForegroundService, and Android kills the app if the service then
        // stops (or just sits there) without having gone foreground. A start that failed
        // or was stopped while its command was on the way ends up in Reject below.
        val foreground = enterForeground()
        recorder.onServiceStartDelivered(delivered)
        val serviceGeneration = activeGeneration
        val decision = TrackRecordingServiceStartPolicy.decide(
            activeGeneration = serviceGeneration,
            requestedGeneration = recorder.requestedServiceGeneration(),
            deliveredGeneration = delivered,
        )
        val generation = when (decision) {
            TrackRecordingServiceStartDecision.IgnoreDuplicate -> return START_NOT_STICKY
            is TrackRecordingServiceStartDecision.Activate -> decision.generation
            TrackRecordingServiceStartDecision.Reject -> {
                // no-op if a newer command is already queued behind this one
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
        activeGeneration = generation
        if (serviceGeneration != null && serviceGeneration != generation) {
            removeLocationListener()
            refreshNotification()
        }
        if (!foreground) {
            recorder.onServiceFailure(generation, Messages.recordingVisibleRequiredMessage())
            stopSelf(startId)
            return START_NOT_STICKY
        }
        recorder.whenPrepared(generation) { startGps(recorder, generation, startId) }
        return START_NOT_STICKY
    }

    private fun enterForeground(): Boolean = try {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            @Suppress("DEPRECATION")
            startForeground(NOTIF_ID, notification)
        }
        true
    } catch (_: RuntimeException) {
        false
    }

    @SuppressLint("MissingPermission")
    private fun startGps(recorder: TrackRecorder, generation: Long, startId: Int) {
        if (activeGeneration != generation || recorder.preparedServiceGeneration() != generation) return
        try {
            if (!hasLocationPermission()) {
                recorder.onServiceFailure(
                    generation,
                    permissionLossMessage(currentLocationAccess()),
                    TrackRecordingSettingsTarget.AppPermissions,
                )
                stopSelf(startId)
                return
            }

            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (!recorder.isServiceSessionAuthorized(generation)) return
                    if (!hasLocationPermission()) {
                        recorder.onServiceFailure(
                            generation,
                            permissionLossMessage(currentLocationAccess()),
                            TrackRecordingSettingsTarget.AppPermissions,
                        )
                        stopSelf()
                        return
                    }
                    recorder.onLocation(generation, location)
                }
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {
                    if (!recorder.isServiceSessionAuthorized(generation)) return
                    if (provider == LocationManager.GPS_PROVIDER) {
                        recorder.onServiceFailure(
                            generation,
                            Messages.recordingGpsDisabledMessage(),
                            TrackRecordingSettingsTarget.LocationServices,
                        )
                        stopSelf()
                    }
                }
                @Deprecated("Deprecated in API 29, still required on API 26-28")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            }
            if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                recorder.onServiceFailure(
                    generation,
                    Messages.recordingGpsOffMessage(),
                    TrackRecordingSettingsTarget.LocationServices,
                )
                stopSelf(startId)
                return
            }
            lm.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, 1_000L, 0f, listener, Looper.getMainLooper()
            )
            locationListener = listener
            if (recorder.onServiceActivated(generation)) {
                refreshNotification()
            } else {
                removeLocationListener()
                stopSelf(startId)
            }
        } catch (_: RuntimeException) {
            recorder.onServiceFailure(generation, Messages.recordingPrerequisitesUnavailableMessage())
            stopSelf(startId)
        }
    }

    override fun onDestroy() {
        languageScope.cancel()
        removeLocationListener()
        val generation = activeGeneration
        activeGeneration = null
        if (generation != null) {
            (application as TacticalApp).trackRecorder.onServiceDestroyed(generation)
        }
        super.onDestroy()
    }

    private fun removeLocationListener() {
        locationListener?.let {
            runCatching {
                (getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(it)
            }
        }
        locationListener = null
    }

    private fun hasLocationPermission(): Boolean =
        ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun currentLocationAccess(): LocationAccess = LocationAccessPolicy.resolve(
        fineGranted = ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED,
        coarseGranted = ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED,
    )

    private fun permissionLossMessage(access: LocationAccess): LocalizedMessage = when (access) {
        LocationAccess.ApproximateOnly ->
            Messages.recordingPrecisionLostMessage()
        LocationAccess.Denied -> Messages.recordingPermissionLostMessage()
        LocationAccess.Precise -> Messages.recordingAccessUnavailableMessage()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            L10n.text("Track recording"),
            NotificationManager.IMPORTANCE_LOW
        ).apply { description = L10n.text("Shown while TacMap is recording a patrol track.") }
        nm.createNotificationChannel(channel)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(if (locationListener == null) L10n.text("Track recording") else L10n.text("Recording patrol track"))
            .setContentText(if (locationListener == null) Messages.recordingStatusStarting() else L10n.text("TacMap is logging your GPS track."))
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "track_recording"
        private const val NOTIF_ID = 4201
        private const val EXTRA_GENERATION = "recording_generation"

        fun start(context: Context, generation: Long) {
            ContextCompat.startForegroundService(
                context, Intent(context, TrackRecordingService::class.java).putExtra(EXTRA_GENERATION, generation)
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, TrackRecordingService::class.java))
        }
    }
}
