package com.tacmap.app


import com.tacmap.localization.LocalizedMessage
import com.tacmap.localization.Messages
import com.tacmap.localization.displayMessage
import com.tacmap.localization.L10n

import android.content.ActivityNotFoundException
import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.UserManager
import android.provider.Settings
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.compose.material3.MaterialTheme
import com.tacmap.ui.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.tacmap.billing.BillingManager
import com.tacmap.billing.BillingRootContent
import com.tacmap.billing.BillingRootPresentationPolicy
import com.tacmap.billing.BillingStoreIssueAlert
import com.tacmap.billing.FeatureAccess
import com.tacmap.billing.PaywallScreen
import com.tacmap.billing.TrialManager
import com.tacmap.map.MapScreen
import com.tacmap.map.AuthBoundChangeController
import com.tacmap.models.AndroidTrackRecordingPreflight
import com.tacmap.models.LiveMapLocationPermissionPolicy
import com.tacmap.models.LiveMapLocationState
import com.tacmap.models.LocationAccess
import com.tacmap.models.LocationAccessPolicy
import com.tacmap.models.TrackRecordingPhase
import com.tacmap.models.TrackRecordingService
import com.tacmap.models.TrackRecordingSettingsTarget
import com.tacmap.util.DataKey
import com.tacmap.util.retryExpiredSensitiveClipboard

class MainActivity : ComponentActivity(), OwnShareSheetHost {

    private lateinit var trial: TrialManager
    private lateinit var billing: BillingManager
    private val appLock: AppLock
        get() = (application as TacticalApp).appLock

    // True when PIN gate needs to show. Armed on launch + every pause
    // so coming back to the app re-prompts.
    private val locked = mutableStateOf(false)
    private val missionKeyReady = mutableStateOf(false)
    // our own flag, lifecycle.currentState still says STARTED inside onResume
    private var resumed = false
    // Keep the same callback for this window from resume to pause. Both gates can change in between.
    private val mapShowing = { resumed && !locked.value && missionKeyReady.value }
    private val missionKeyError = mutableStateOf<LocalizedMessage?>(null)
    private lateinit var credentialLauncher: ActivityResultLauncher<Intent>
    private lateinit var authBoundChangeLauncher: ActivityResultLauncher<Intent>
    private lateinit var symbolPackImportLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var pdfImportLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var geoJsonImportLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var mbtilesImportLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var kmlImportLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var mapImportLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var liveMapLocationPermissionLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var trackRecordingPermissionLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var pendingImportCoordinator: PendingDocumentImportCoordinator
    private val pendingDocumentImport = mutableStateOf<PendingDocumentImport?>(null)
    private val showNotificationPermissionExplanation = mutableStateOf(false)
    private val liveMapLocationAccess = mutableStateOf(LocationAccess.Denied)
    private val liveMapLocationState = mutableStateOf(LiveMapLocationState.NotRequested)
    private val trackRecordingStartGate = TrackRecordingStartLifecycleGate()
    private val trackRecordingResumeObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_RESUME) continuePendingTrackRecordingStart()
    }
    private val authBoundChangeController by lazy {
        AuthBoundChangeController(object : AuthBoundChangeController.KeyProtection {
            override val isAuthBound: Boolean get() = DataKey.isAuthBound
            override fun setAuthBound(enabled: Boolean) = DataKey.setAuthBound(enabled)
        })
    }

    // bump on resume so trial-expiry check re-fires when user comes back
    // (e.g. days later) without a cold restart
    private val resumeTick = mutableLongStateOf(System.currentTimeMillis())
    private var restoreAfterRedeem = false
    /** DEBUG: launched with verification hooks (docs/DEBUG_HOOKS.md) */
    private var debugHooksActive = false
    private val shareSheetLock = ShareSheetLockDeferral()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (MapScreenLaunchGuard.shouldYield(
                restoring = savedInstanceState != null,
                isTaskRoot = isTaskRoot,
                action = intent?.action,
                categories = intent?.categories,
                taskRootIsMapScreen = ::taskRootIsMapScreen,
            )
        ) {
            // launcher / notification tap stacked us on the running map. finish before any of
            // the per launch stuff (VM, import sweep, key unlock, grant cleanup) touches its state.
            // finish() in onCreate goes straight to onDestroy, no start/resume/pause
            finish()
            return
        }
        lifecycle.addObserver(trackRecordingResumeObserver)
        pendingImportCoordinator = PendingDocumentImportCoordinator(
            restorePendingDocumentImport(savedInstanceState)
        )
        pendingDocumentImport.value = pendingImportCoordinator.current()
        releaseOrphanedImportGrants(pendingImportCoordinator.current())
        credentialLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            // a confirmed credential is the explicit unlock, plain key() stays shut after the pause
            runCatching { DataKey.unlock() }
                .onSuccess {
                    (application as TacticalApp).trackRecorder.reloadAfterUnlock()
                    missionKeyError.value = null
                    missionKeyReady.value = true
                    continuePendingTrackRecordingStart()
                }
                .onFailure { missionKeyError.value = it.displayMessage }
        }
        // Activity-owned because the platform credential screen intentionally
        // pauses the app and tears down MapScreen with the mission key.
        authBoundChangeLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val completion = authBoundChangeController.completeCredential(result.resultCode == Activity.RESULT_OK)
            completion.pendingError?.let { missionKeyError.value = it }
            if (result.resultCode == Activity.RESULT_OK && completion.error == null) {
                // setAuthBound already unlocked if it ran. a recreated Activity has no pending
                // change tho, and the credential screen's pause still relocked the key
                runCatching { DataKey.unlock() }
                    .onSuccess {
                        (application as TacticalApp).trackRecorder.reloadAfterUnlock()
                        missionKeyError.value = null
                        missionKeyReady.value = true
                    }
                    .onFailure { missionKeyError.value = it.displayMessage }
            }
        }
        // These launchers belong to the Activity because the document picker
        // pauses the app and MapScreen is removed while the mission key locks.
        symbolPackImportLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            receiveDocumentImportResult(DocumentImportKind.SYMBOL_PACK, uri)
        }
        pdfImportLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            receiveDocumentImportResult(DocumentImportKind.PDF, uri)
        }
        geoJsonImportLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            receiveDocumentImportResult(DocumentImportKind.GEO_JSON, uri)
        }
        mbtilesImportLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            receiveDocumentImportResult(DocumentImportKind.MBTILES, uri)
        }
        kmlImportLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            receiveDocumentImportResult(DocumentImportKind.KML, uri)
        }
        mapImportLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            receiveDocumentImportResult(DocumentImportKind.MAP, uri)
        }
        liveMapLocationPermissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) {
            refreshLiveMapLocationAccess()
        }
        trackRecordingPermissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) {
            trackRecordingStartGate.onPermissionResult()
            refreshLiveMapLocationAccess()
            continuePendingTrackRecordingStart()
        }
        refreshLiveMapLocationAccess()
        trial = TrialManager(this)
        // Observe permanent ownership for the Activity lifetime. This contacts
        // Google Play on launch and throttled foreground transitions, but does
        // not load product/price data until a paywall is visible.
        billing = BillingManager(this)
        billing.start()
        // seed the gate before anything composes so the view model's first basemap
        // pick is already right, the LaunchedEffect below keeps it current after that
        FeatureAccess.set(billing.isPurchased.value || trial.isTrialActive())
        locked.value = appLock.isEnabled
        if (locked.value) {
            DataKey.lock()
            missionKeyReady.value = false
        } else {
            prepareMissionKey()
        }

        // OPSEC: keep the map (w/ live position) out of recents thumbnail,
        // screenshots, screen recordings. Follows user's setting reactively.
        val opsec = (application as TacticalApp).opsec
        // debug builds only: on-device verification hooks (docs/DEBUG_HOOKS.md). BuildConfig.DEBUG
        // is a compile time false in release so R8 drops all of this
        if (com.tacmap.BuildConfig.DEBUG && savedInstanceState == null) applyDebugLaunchHooks(intent)
        lifecycleScope.launch {
            opsec.blockScreenCapture.collect { requested ->
                val block = requested && !(com.tacmap.BuildConfig.DEBUG && DebugLaunchHooks.allowScreenshots)
                if (block) {
                    window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    setRecentsScreenshotEnabled(!block)
                }
            }
        }
        // Keep Screen On: the window flag only applies while this Activity is
        // visible, so the system's normal dimming resumes in every other app.
        lifecycleScope.launch {
            opsec.keepScreenOn.collect { keepOn ->
                if (keepOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }

        enableEdgeToEdge()
        setContent {
            val nightEnabled by opsec.nightMode.collectAsState()
            val nightBrightness by opsec.nightModeBrightness.collectAsState()
            androidx.compose.runtime.CompositionLocalProvider(
                com.tacmap.ui.LocalNightMode provides com.tacmap.ui.NightModeState(nightEnabled, nightBrightness)
            ) {
            com.tacmap.ui.NightWindowFilter()
            com.tacmap.ui.NightSystemBars(nightEnabled)
            MaterialTheme(colorScheme = darkColorScheme()) {
                if (locked.value) {
                    AppLockScreen(appLock) {
                        locked.value = false
                        prepareMissionKey()
                    }
                    return@MaterialTheme
                }
                if (!missionKeyReady.value) {
                    MissionKeyUnlockScreen(missionKeyError.value?.text, ::requestMissionKeyUnlock)
                    return@MaterialTheme
                }
                // past both gates the map's up, with the recording dialog in it. Runs again
                // every time a PIN or an unlock lets the map back in
                LaunchedEffect(Unit) { takeDownRecordingAlertIfMapShowing() }
                val purchased by billing.isPurchased.collectAsState()
                val billingState by billing.uiState.collectAsState()
                val storeIssue by billing.storeIssue.collectAsState()
                val now by resumeTick

                // 3.1: no hard lock. trial over + no purchase = free viewer, the paid
                // tools open the paywall on demand instead of the whole map being replaced
                val isFullVersion = purchased || trial.isTrialActive(now)
                LaunchedEffect(isFullVersion) { FeatureAccess.set(isFullVersion) }
                val billingPresentation = BillingRootPresentationPolicy.resolve(
                    isFullVersion = isFullVersion,
                    storeIssue = storeIssue,
                )

                Box(Modifier.fillMaxSize()) {
                    when (billingPresentation.content) {
                        BillingRootContent.Unlocked -> {
                            var showPaywall by remember { mutableStateOf(false) }
                            // the paid feature whose tap opened the paywall, null from the Unlock row
                            var lockedFeature by remember { mutableStateOf<String?>(null) }
                            MapScreen(
                                appLock = appLock,
                                isPurchased = purchased,
                                isFullVersion = billingPresentation.isFullVersion,
                                trialDaysRemaining = trial.daysRemaining(now),
                                pendingDocumentImport = pendingDocumentImport.value,
                                onRequestDocumentImport = ::requestDocumentImport,
                                onClaimDocumentImport = { token ->
                                    pendingImportCoordinator.claim(token) != null
                                },
                                onCompleteDocumentImport = ::completeDocumentImport,
                                onAbandonDocumentImport = pendingImportCoordinator::abandon,
                                onRequestAuthBoundChange = ::requestAuthBoundChange,
                                liveMapLocationState = liveMapLocationState.value,
                                onRequestLiveMapLocation = ::requestLiveMapLocation,
                                onOpenLiveMapLocationSettings = {
                                    openTrackRecordingSettings(TrackRecordingSettingsTarget.AppPermissions)
                                },
                                onRequestTrackRecording = ::requestTrackRecordingStart,
                                onOpenTrackRecordingSettings = ::openTrackRecordingSettings,
                                onUnlock = { feature ->
                                    lockedFeature = feature
                                    showPaywall = true
                                },
                            )
                            // on-demand paywall: the menu Unlock row, or a locked tool in the viewer
                            if (showPaywall && !purchased) {
                                PaywallScreen(
                                    billingState = billingState,
                                    trialDaysRemaining = trial.daysRemaining(now),
                                    onLoadProduct = { billing.loadProduct() },
                                    onUnlock = { billing.launchPurchase(this@MainActivity) },
                                    onRestore = { billing.restore() },
                                    onRetry = { billing.retry() },
                                    onRedeem = { openPlayRedeem() },
                                    onClose = {
                                        showPaywall = false
                                        lockedFeature = null
                                    },
                                    lockedFeature = lockedFeature,
                                )
                            }
                        }
                    }
                    billingPresentation.storeIssue?.let { issue ->
                        BillingStoreIssueAlert(
                            issue = issue,
                            onRetry = { billing.retryStoreIssue() },
                            onDismiss = { billing.dismissStoreIssue() },
                        )
                    }
                    if (showNotificationPermissionExplanation.value) {
                        AlertDialog(
                            onDismissRequest = { showNotificationPermissionExplanation.value = false },
                            title = { Text(L10n.text("Recording notification is off")) },
                            text = {
                                Text(
                                    Messages.recordingNotificationHidden()
                                )
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = { showNotificationPermissionExplanation.value = false }
                                ) { Text(L10n.text("Continue recording")) }
                            },
                        )
                    }
                }
            }
            }
        }
    }

    /** root of this task is a MainActivity already, whatever intent that one came in with */
    private fun taskRootIsMapScreen(): Boolean = runCatching {
        val mine = ComponentName(this, MainActivity::class.java)
        getSystemService(ActivityManager::class.java).appTasks
            .map { it.taskInfo }
            .firstOrNull { info ->
                @Suppress("DEPRECATION")
                val id = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.taskId else info.id
                id == taskId
            }
            ?.baseActivity == mine
    }.getOrDefault(false)

    override fun onStart() {
        super.onStart()
        // PDF tiles only render for a visible map, a bake keeps going (WP2 contract E)
        com.tacmap.map.render.pdf.PdfRenderExecutor.foreground = true
    }

    /**
     * DEBUG ONLY. Import a PDF as if it was picked, preset the camera and grid, and lift
     * FLAG_SECURE for this process so the verification scripts can screenshot.
     */
    private fun applyDebugLaunchHooks(launch: Intent?) {
        if (!com.tacmap.BuildConfig.DEBUG) return
        val request = DebugLaunchHooks.parse { name -> launch?.getStringExtra(name) } ?: return
        DebugLaunchHooks.apply(request)
        debugHooksActive = true
        // nothing on top of the map in a hook run: no tour, no initial location prompt, no review card
        com.tacmap.map.FirstRunTips.markSeen(this)
        (application as TacticalApp).reviewPrompt.suppress()
        if (request.grid) {
            getSharedPreferences(com.tacmap.map.LAYER_PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(com.tacmap.map.MGRS_GRID_VISIBLE_KEY, true).commit()
        }
        request.importPdfPath?.let { path ->
            receiveDocumentImportResult(DocumentImportKind.PDF, Uri.fromFile(java.io.File(path)))
        }
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        (application as TacticalApp).resumedMaps.onPause(mapShowing)
        if (shareSheetLock.onPause()) lockForBackground()
    }

    override fun onStop() {
        super.onStop()
        // PDF tiles only render for a visible map, a bake keeps going (WP2 contract E)
        com.tacmap.map.render.pdf.PdfRenderExecutor.foreground = false
        (application as TacticalApp).pdfRenderGuard.disarmBackground()
        (application as TacticalApp).mbtilesOpenGuard.disarmBackground()
        if (shareSheetLock.onStop()) {
            lockForBackground()
            // compose pauses recomposition at ON_STOP, so flipping missionKeyReady cant tear
            // MapScreen + its stores down from here like it does from onPause. Nuke the
            // composition by hand, ComposeView rebuilds it on the next measure once visible
            (findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as? ComposeView)
                ?.disposeComposition()
        }
    }

    override fun willShowOwnShareSheet() = shareSheetLock.shareSheetRequested()

    override fun ownShareSheetLaunchFailed() = shareSheetLock.shareSheetLaunchFailed()

    private fun lockForBackground() {
        // The service was requested from the visible tap. Give the writer a short
        // chance to finish before locking the key, even if its callback is queued.
        // The recorder gets a second go at that after the Unit Sync wait in the
        // middle, a log can easily get ready while we sit in it.
        val startCutShort = (application as TacticalApp).trackRecorder.settleAroundLock(PENDING_TRACK_START_GRACE_MS) {
            // Reduce an eligible v3 client to egress-only presence before the
            // mission key and its screen-owned stores are torn down. It also waits
            // (bounded) for the sealed writes it queued, so they use the key that's
            // still cached instead of failing against the lock below.
            (application as TacticalApp).unitSyncRuntime.onActivityPausing()
        }
        // Never retain the mission DEK behind an App Lock/background boundary.
        // Device-bound mode unwraps again locally on resume; auth-bound mode requires
        // a fresh platform authentication window. Both go through DataKey.unlock(),
        // anything that asks for the key before that is refused.
        DataKey.lock()
        // Tear down MapScreen and its observers for both key modes, a retained
        // background sync/store callback would only fail against the lock now.
        missionKeyReady.value = false
        // re-arm app lock so coming back requires PIN again
        if (appLock.isEnabled) locked.value = true
        // Last, with the key already gone, so nothing a notification does can hold the lock
        // up. The service notification is about to vanish and this is all a locked phone shows.
        if (startCutShort) TrackRecordingService.notifyStartInterrupted(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pendingImportCoordinator.savedSnapshot()?.let { pending ->
            outState.putString(PENDING_IMPORT_TOKEN, pending.token)
            outState.putString(PENDING_IMPORT_KIND, pending.kind.savedValue)
            outState.putString(PENDING_IMPORT_URI, pending.uri)
            outState.putBoolean(PENDING_IMPORT_GRANT, pending.persistableGrantTaken)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        (application as TacticalApp).resumedMaps.onResume(mapShowing)
        shareSheetLock.onResume()
        // one more day the app got opened, for the review prompt's "3 distinct days" rule
        (application as TacticalApp).reviewPrompt.noteLaunch()
        // Stop background egress now; Unit Sync reconnects only after the
        // mission key is available and MapScreen attaches fresh stores.
        (application as TacticalApp).unitSyncRuntime.onActivityForegrounded()
        // The trial remains local. Permanent ownership is refreshed against
        // Play on a monotonic 15-minute throttle; failures retain known-good access.
        resumeTick.longValue = System.currentTimeMillis()
        billing.onAppForeground()
        refreshLiveMapLocationAccess()
        window.decorView.post { requestInitialLiveMapLocationIfReady() }
        (application as TacticalApp).trackRecorder.onLocationAccessChanged(currentLocationAccess())
        if (!appLock.isEnabled && !DataKey.isAuthBound && !missionKeyReady.value) {
            // Device-bound mode needs no network or user prompt; rebuild the
            // mission stores only after the Activity is foreground again.
            prepareMissionKey()
        }
        if (restoreAfterRedeem) {
            restoreAfterRedeem = false
            billing.restore()
        }
        // last, the device-bound key was only reopened a few lines up
        takeDownRecordingAlertIfMapShowing()
    }

    /**
     * A recording that ended on its own while nobody was looking left a notification behind.
     * Once the map's back it says so itself, as long as the app still has that to show.
     * Behind the PIN pad it cant, and after a process death it has nothing left to show, so
     * in both of those the notification stays: its the only explanation there is.
     */
    private fun takeDownRecordingAlertIfMapShowing() {
        if (!mapShowing()) return
        if ((application as TacticalApp).trackRecorder.uiState.value.phase == TrackRecordingPhase.Interrupted) {
            TrackRecordingService.clearAlert(this)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) retryExpiredSensitiveClipboard(this)
    }

    /**
     * Opens the Play Store promo code redemption screen
     * (Play Console > in-app product > Promotions). Redeemed code grants
     * the real `unlock_full` entitlement that [BillingManager.restore]
     * picks up on return - no app-side validation needed.
     * Falls back to browser if Play Store app isnt installed.
     */
    private fun openPlayRedeem() {
        restoreAfterRedeem = true
        val redeem = Uri.parse("https://play.google.com/redeem")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, redeem).setPackage("com.android.vending"))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Intent.ACTION_VIEW, redeem))
        }
    }

    private fun requestMissionKeyUnlock() {
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        @Suppress("DEPRECATION")
        val intent = keyguard.createConfirmDeviceCredentialIntent(
            L10n.text("Unlock mission data"),
            L10n.text("Confirm your device credential to decrypt maps and mission data.")
        )
        if (intent == null) {
            missionKeyError.value = Messages.missionKeyNoDeviceCredentialIsAvailableForThisProtectedKeyMessage()
        } else {
            credentialLauncher.launch(intent)
        }
    }

    private fun requestDocumentImport(kind: DocumentImportKind) {
        when (kind) {
            DocumentImportKind.SYMBOL_PACK -> symbolPackImportLauncher.launch(kind.mimeTypes)
            DocumentImportKind.PDF -> pdfImportLauncher.launch(kind.mimeTypes)
            DocumentImportKind.GEO_JSON -> geoJsonImportLauncher.launch(kind.mimeTypes)
            DocumentImportKind.MBTILES -> mbtilesImportLauncher.launch(kind.mimeTypes)
            DocumentImportKind.KML -> kmlImportLauncher.launch(kind.mimeTypes)
            DocumentImportKind.MAP -> mapImportLauncher.launch(kind.mimeTypes)
        }
    }

    private fun receiveDocumentImportResult(kind: DocumentImportKind, uri: Uri?) {
        uri ?: return
        pendingImportCoordinator.current()?.let(::releaseDocumentImportGrant)
        val grantTaken = runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        }.getOrDefault(false)
        // memory + savedInstanceState only (D5-18): the key's locked right now anyway,
        // and a plaintext pref would leave the picked file's name on disk
        val pending = pendingImportCoordinator.publish(kind, uri.toString(), grantTaken)
        pendingDocumentImport.value = pending
    }

    private fun completeDocumentImport(token: String) {
        val completed = pendingImportCoordinator.complete(token) ?: return
        pendingDocumentImport.value = null
        releaseDocumentImportGrant(completed)
    }

    /** a pick the app never finished keeps its persisted grant forever otherwise */
    private fun releaseOrphanedImportGrants(pending: PendingDocumentImport?) {
        val held = runCatching { contentResolver.persistedUriPermissions.map { it.uri.toString() } }.getOrDefault(emptyList())
        PendingDocumentImportRestore.orphanedGrants(held, pending).forEach { uri ->
            runCatching {
                contentResolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    private fun releaseDocumentImportGrant(pending: PendingDocumentImport) {
        val uri = runCatching { Uri.parse(pending.uri) }.getOrNull() ?: return
        if (pending.persistableGrantTaken) {
            runCatching {
                contentResolver.releasePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
        runCatching {
            revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun restorePendingDocumentImport(savedInstanceState: Bundle?): PendingDocumentImport? {
        val fromBundle = PendingDocumentImportRestore.fromValues(
            savedInstanceState?.getString(PENDING_IMPORT_TOKEN),
            savedInstanceState?.getString(PENDING_IMPORT_KIND),
            savedInstanceState?.getString(PENDING_IMPORT_URI),
            savedInstanceState?.getBoolean(PENDING_IMPORT_GRANT, false) ?: false,
        )
        // older builds kept the pick in plaintext prefs: adopt it once, wipe the file
        val prefs = getSharedPreferences(PendingDocumentImportRestore.LEGACY_PREFS, Context.MODE_PRIVATE)
        val legacy = object : LegacyPendingImportPrefs {
            override fun getString(key: String): String? = prefs.getString(key, null)
            override fun getBoolean(key: String): Boolean = prefs.getBoolean(key, false)
            override fun clearAll(): Boolean = prefs.edit().clear().commit()
        }
        return PendingDocumentImportRestore.restore(fromBundle, legacy.takeIf { prefs.all.isNotEmpty() })
    }

    private fun requestAuthBoundChange(target: Boolean) {
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        when (val request = authBoundChangeController.request(target, keyguard.isDeviceSecure)) {
            AuthBoundChangeController.Request.NoChange -> Unit
            is AuthBoundChangeController.Request.Error -> missionKeyError.value = request.pendingMessage
            AuthBoundChangeController.Request.PromptCredential -> {
                @Suppress("DEPRECATION")
                val intent = keyguard.createConfirmDeviceCredentialIntent(
                    L10n.text("Confirm mission-data protection change"),
                    L10n.text("Authenticate to change how the mission-data key is protected.")
                )
                if (intent == null) {
                    authBoundChangeController.cancelPending()
                    missionKeyError.value = Messages.displayNoDeviceLockscreenIsSetSoThisCanTMessage()
                } else {
                    authBoundChangeLauncher.launch(intent)
                }
            }
        }
    }

    private fun prepareMissionKey() {
        // foreground unlock (device-mode resume, App Lock PIN, launch), reopens the relocked key
        missionKeyReady.value = runCatching { DataKey.unlock(); true }.getOrElse {
            missionKeyError.value = it.displayMessage
            false
        }
        if (missionKeyReady.value) {
            (application as TacticalApp).trackRecorder.reloadAfterUnlock()
            continuePendingTrackRecordingStart()
            window.decorView.post { requestInitialLiveMapLocationIfReady() }
        }
    }

    private fun requestTrackRecordingStart() {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return

        val requests = mutableListOf<String>()
        if (currentLocationAccess() != LocationAccess.Precise) {
            requests += Manifest.permission.ACCESS_FINE_LOCATION
            requests += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requests += Manifest.permission.POST_NOTIFICATIONS
        }

        when (trackRecordingStartGate.request(permissionRequired = requests.isNotEmpty())) {
            TrackRecordingStartLifecycleGate.RequestDecision.IgnoreDuplicate -> return
            TrackRecordingStartLifecycleGate.RequestDecision.LaunchPermissions -> {
                if (Manifest.permission.ACCESS_FINE_LOCATION in requests) {
                    getSharedPreferences(LIVE_MAP_LOCATION_PREFS, Context.MODE_PRIVATE)
                        .edit { putBoolean(LIVE_MAP_LOCATION_REQUESTED, true) }
                    refreshLiveMapLocationAccess()
                }
                (application as TacticalApp).trackRecorder.awaitPermissionRequest(
                    if (currentLocationAccess() == LocationAccess.Precise) {
                        Messages.recordingAwaitingNotificationMessage()
                    } else {
                        Messages.recordingAwaitingPermissionMessage()
                    }
                )
                trackRecordingPermissionLauncher.launch(requests.toTypedArray())
            }
            TrackRecordingStartLifecycleGate.RequestDecision.ContinueNow -> {
                continuePendingTrackRecordingStart()
            }
        }
    }

    private fun requestLiveMapLocation() {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        refreshLiveMapLocationAccess()
        if (liveMapLocationAccess.value == LocationAccess.Precise) return
        if (liveMapLocationState.value != LiveMapLocationState.NotRequested) {
            openTrackRecordingSettings(TrackRecordingSettingsTarget.AppPermissions)
            return
        }
        getSharedPreferences(LIVE_MAP_LOCATION_PREFS, Context.MODE_PRIVATE)
            .edit { putBoolean(LIVE_MAP_LOCATION_REQUESTED, true) }
        refreshLiveMapLocationAccess()
        liveMapLocationPermissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            )
        )
    }

    private fun requestInitialLiveMapLocationIfReady() {
        if (locked.value || !missionKeyReady.value) return
        // debug hook runs want an unobstructed map for screenshots (docs/DEBUG_HOOKS.md)
        if (com.tacmap.BuildConfig.DEBUG && debugHooksActive) return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (!LiveMapLocationPermissionPolicy.shouldRequestOnInitialMapPresentation(
                liveMapLocationState.value
            )
        ) return
        requestLiveMapLocation()
    }

    private fun continuePendingTrackRecordingStart() {
        if (!trackRecordingStartGate.takeContinuation(
                isResumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
                prerequisitesReady = !locked.value && missionKeyReady.value,
            )
        ) return

        val recorder = (application as TacticalApp).trackRecorder
        val access = currentLocationAccess()
        val gpsEnabled = runCatching {
            (getSystemService(Context.LOCATION_SERVICE) as LocationManager)
                .isProviderEnabled(LocationManager.GPS_PROVIDER)
        }.getOrDefault(false)

        if (!recorder.requestStart(access, gpsEnabled)) return
        // starting again makes an old "did not start" or "stopped" notification stale
        TrackRecordingService.clearAlert(this)
        val preflight = AndroidTrackRecordingPreflight.inspect(
            context = this,
            activityVisible = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
            locationAccess = access,
            gpsEnabled = gpsEnabled,
        )
        if (!preflight.canStart) {
            recorder.failRecording(
                preflight.pendingMessage ?: Messages.recordingPrerequisitesUnavailableMessage(),
                preflight.settingsTarget,
            )
            return
        }
        recorder.prepareStartAsync { generation ->
            TrackRecordingService.start(this, generation)
        }
        if (recorder.uiState.value.phase == TrackRecordingPhase.Starting &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            showNotificationPermissionExplanationOnce()
        }
    }

    private fun currentLocationAccess(): LocationAccess = LocationAccessPolicy.resolve(
        fineGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED,
        coarseGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED,
    )

    private fun refreshLiveMapLocationAccess() {
        val access = currentLocationAccess()
        liveMapLocationAccess.value = access
        val requested = getSharedPreferences(LIVE_MAP_LOCATION_PREFS, Context.MODE_PRIVATE)
            .getBoolean(LIVE_MAP_LOCATION_REQUESTED, false)
        liveMapLocationState.value = LiveMapLocationPermissionPolicy.resolveUiState(
            access = access,
            permissionRequested = requested,
            policyRestricted = isLiveMapLocationPolicyRestricted(),
        )
    }

    private fun isLiveMapLocationPolicyRestricted(): Boolean {
        val userManager = getSystemService(Context.USER_SERVICE) as? UserManager ?: return false
        return userManager.hasUserRestriction(UserManager.DISALLOW_SHARE_LOCATION)
    }

    private fun showNotificationPermissionExplanationOnce() {
        val prefs = getSharedPreferences("track_recording_ui", Context.MODE_PRIVATE)
        if (prefs.getBoolean("notification_denial_explained_v1", false)) return
        prefs.edit { putBoolean("notification_denial_explained_v1", true) }
        showNotificationPermissionExplanation.value = true
    }

    private fun openTrackRecordingSettings(target: TrackRecordingSettingsTarget) {
        val intent = when (target) {
            TrackRecordingSettingsTarget.AppPermissions -> Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            )
            TrackRecordingSettingsTarget.LocationServices ->
                Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        }
        runCatching { startActivity(intent) }
    }

    override fun onDestroy() {
        lifecycle.removeObserver(trackRecordingResumeObserver)
        if (::billing.isInitialized) {
            billing.end()
        }
        super.onDestroy()
    }

    private companion object {
        const val LIVE_MAP_LOCATION_PREFS = "live_map_location_ui_v1"
        const val LIVE_MAP_LOCATION_REQUESTED = "permission_requested"
        // how long onPause waits for a Start thats still preparing its log. The service was
        // already asked for at the tap, this only gives the writer a moment before the key
        // locks. Well under the ~500 ms the system gives onPause.
        const val PENDING_TRACK_START_GRACE_MS = 300L
        // savedInstanceState keys, same names the old prefs file used
        const val PENDING_IMPORT_TOKEN = PendingDocumentImportRestore.KEY_TOKEN
        const val PENDING_IMPORT_KIND = PendingDocumentImportRestore.KEY_KIND
        const val PENDING_IMPORT_URI = PendingDocumentImportRestore.KEY_URI
        const val PENDING_IMPORT_GRANT = PendingDocumentImportRestore.KEY_GRANT
    }
}
