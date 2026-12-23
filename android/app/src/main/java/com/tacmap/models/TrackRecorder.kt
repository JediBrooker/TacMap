package com.tacmap.models

import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.Looper
import com.tacmap.localization.LocalizedMessage
import com.tacmap.localization.Messages
import com.tacmap.models.SavedTrack.Status
import com.tacmap.models.SavedTrackStore.Receipt
import com.tacmap.models.SavedTrackStore.Companion.withKey
import com.tacmap.util.DataKey
import com.tacmap.util.SafeStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** One recorded fix on a GPX track. */
@Serializable
data class TrackPoint(
    val latitude: Double,
    val longitude: Double,
    val elevationMetres: Double?,
    val timeEpochMs: Long,
) {
    internal fun isValidFix() = latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
        elevationMetres?.isFinite() != false && timeEpochMs >= 0

    internal fun distanceTo(next: TrackPoint): Double {
        val lat1 = Math.toRadians(latitude)
        val lat2 = Math.toRadians(next.latitude)
        val dLat = (lat2 - lat1) / 2
        val dLon = Math.toRadians(next.longitude - longitude) / 2
        val h = sin(dLat) * sin(dLat) + cos(lat1) * cos(lat2) * sin(dLon) * sin(dLon)
        return 2 * 6_371_000.0 * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }
}

/**
 * The writer never edits a published slot. Each observer keeps a fixed bound
 * into the array it received, even when later appends grow the backing array.
 * StateFlow publishes the completed slot and its bound together.
 */
internal class TrackPointBuffer {
    private val stream = Any()
    private var slots = arrayOfNulls<TrackPoint>(128)
    private var size = 0
    private var hash = 1

    fun append(point: TrackPoint): TrackPointSnapshot {
        if (size == slots.size) slots = slots.copyOf(slots.size * 2)
        slots[size++] = point
        hash = 31 * hash + point.hashCode()
        return TrackPointSnapshot(stream, slots, size, hash)
    }
}

internal class TrackPointSnapshot(
    val stream: Any,
    private val slots: Array<TrackPoint?>,
    override val size: Int,
    private val hash: Int,
) : AbstractList<TrackPoint>(), RandomAccess {
    override fun get(index: Int): TrackPoint {
        if (index !in 0 until size) throw IndexOutOfBoundsException()
        return checkNotNull(slots[index])
    }

    // In particular, StateFlow conflation must not scan the shared prefix.
    override fun equals(other: Any?): Boolean = when {
        this === other -> true
        other !is List<*> || size != other.size -> false
        other is TrackPointSnapshot && stream === other.stream -> true
        else -> super.equals(other)
    }

    override fun hashCode() = hash
}

/**
 * One app-scoped owner. The main thread handles permission and service events.
 * The serial worker owns the files, including recovery, migration and archival.
 * It drains accepted fixes before closing a session or preparing another one.
 */
class TrackRecorder internal constructor(
    private val logFile: File,
    private val stopRecordingService: () -> Unit = {},
    private val scheduleActivationTimeout: (Long, () -> Unit) -> Unit = { _, _ -> },
    private val worker: Executor = Executor { it.run() },
    private val main: Executor = Executor { it.run() },
    private val recordingKeyProvider: () -> ByteArray = { SafeStore.keyProvider.key() },
) {
    constructor(context: Context) : this(
        logFile = File(context.applicationContext.filesDir, "tracks/recording.ndjson"),
        recordingKeyProvider = DataKey::key,
        worker = Executors.newSingleThreadExecutor { Thread(it, "Track recorder") },
        main = Executor { Handler(Looper.getMainLooper()).post(it) },
        stopRecordingService = { TrackRecordingService.stop(context.applicationContext) },
        scheduleActivationTimeout = { delayMillis, action ->
            Handler(Looper.getMainLooper()).postDelayed(action, delayMillis)
        },
    )

    private class Session(val generation: Long, val key: ByteArray) {
        val id = UUID.randomUUID().toString()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = TrackPointBuffer()
        var distance = 0.0
        var failed = false
    }

    // Services and Activity callbacks share this short-lived authority. No disk
    // operation runs under the recorder monitor on Android.
    private var session: Session? = null
    private var nextSessionGeneration = 0L
    private var currentSessionGeneration: Long? = null
    private var awaitingDispatch: Long? = null
    private var lockEpoch = 0L
    private var missionLocked = false

    private val _uiState = MutableStateFlow(TrackRecordingUiState())
    val uiState: StateFlow<TrackRecordingUiState> = _uiState.asStateFlow()
    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()
    private val _points = MutableStateFlow<List<TrackPoint>>(emptyList())
    val points: StateFlow<List<TrackPoint>> = _points.asStateFlow()
    private val _recovered = MutableStateFlow(false)
    val recovered: StateFlow<Boolean> = _recovered.asStateFlow()
    private val _persistError = MutableStateFlow<LocalizedMessage?>(null)
    val persistError: StateFlow<LocalizedMessage?> = _persistError.asStateFlow()
    private val _savingTrack = MutableStateFlow(false)
    val savingTrack = _savingTrack.asStateFlow()
    private val _canExportTrack = MutableStateFlow(false)
    val canExportTrack = _canExportTrack.asStateFlow()
    private val _currentTrack = MutableStateFlow<SavedTrack?>(null)
    val currentTrack = _currentTrack.asStateFlow()
    private val _savedTracks = MutableStateFlow<List<SavedTrack>>(emptyList())
    val savedTracks = _savedTracks.asStateFlow()
    private val _hasUnreadableTracks = MutableStateFlow(false)
    val hasUnreadableTracks = _hasUnreadableTracks.asStateFlow()

    // Serial worker only. A dismissed warning never authorises a new log.
    private val store = SavedTrackStore(logFile)
    private var recoveryReady = false
    private var currentReceipt: Receipt? = null

    init { reloadAfterUnlock() }

    fun acknowledgePersistError() { _persistError.value = null }

    @Synchronized
    fun dismissRecordingMessage() {
        _persistError.value = null
        if (_uiState.value.phase == TrackRecordingPhase.AwaitingPermission ||
            _uiState.value.phase == TrackRecordingPhase.Interrupted
        ) {
            _uiState.value = TrackRecordingReducer.reduce(_uiState.value, TrackRecordingEvent.Stopped)
        }
    }

    /** Retry a locked read, without replaying the entire track on each Activity resume. */
    @Synchronized
    fun reloadAfterUnlock() {
        missionLocked = false
        if (_uiState.value.isAuthorizedSession) return
        worker.execute {
            if (!recoveryReady) recover()
        }
    }

    private fun recover() {
        _canExportTrack.value = false
        try {
            var restored = TrackLog.read(logFile)
            val prior = withKey { store.currentReceipt(it) }
            if (restored.points.isNotEmpty()) {
                _points.value = restored.points
                _recovered.value = true
                _currentTrack.value = SavedTrack.from(
                    prior?.track?.id ?: UUID.randomUUID().toString(), restored.points, Status.Recovered,
                )
            }
            check(!restored.hadInvalidLines)
            if (restored.hadLegacyLines) {
                check(prior == null)
                try {
                    TrackLog.reseal(logFile, restored.points)
                } catch (failure: Exception) {
                    _persistError.value = Messages.trackReencryptFailedMessage(failure.message.orEmpty())
                    return
                }
                restored = TrackLog.read(logFile)
                check(!restored.hadLegacyLines && !restored.hadInvalidLines && restored.points == _points.value)
            }
            if (restored.points.isEmpty()) {
                check(prior == null)
                clearCurrent()
            } else {
                val track = checkNotNull(_currentTrack.value).copy(status = prior?.track?.status ?: Status.Recovered)
                val receipt = Receipt(track, checkNotNull(restored.fingerprint))
                if (prior == null) withKey { store.saveReceipt(receipt, it) } else check(receipt == prior)
                publishStopped(receipt)
            }
            recoveryReady = true
            _persistError.value = null
        } catch (failure: Exception) {
            _persistError.value = Messages.trackReadFailedMessage(failure.message ?: Messages.recordingVerifyFailed())
        } finally {
            loadLibrary()
        }
    }

    private fun loadLibrary() {
        val library = try {
            withKey { store.library(it) }
        } catch (_: Exception) {
            SavedTrackStore.Library(unreadable = true)
        }
        val latest = _currentTrack.value?.takeUnless { it.status == Status.Recording }
        _savedTracks.value = (listOfNotNull(latest) + library.tracks).distinctBy { it.id }
            .sortedByDescending { it.startEpochMs }
        _hasUnreadableTracks.value = library.unreadable || !recoveryReady
    }

    @Synchronized
    internal fun retrySavedTracks() {
        if (missionLocked) return
        worker.execute {
            if (recoveryReady) loadLibrary() else recover()
        }
    }

    /** Freeze the selected recording prefix. A delayed callback cannot reopen a locked mission. */
    @Synchronized
    internal fun loadForExport(track: SavedTrack, onLoaded: (List<TrackPoint>?) -> Unit) {
        if (missionLocked) {
            onLoaded(null)
            return
        }
        if (track.status == Status.Recording) {
            val snapshot = _points.value
            val available = _canExportTrack.value && session?.id == track.id &&
                track.pointCount in 1..snapshot.size
            onLoaded(if (available) snapshot.subList(0, track.pointCount) else null)
            return
        }
        val epoch = lockEpoch
        worker.execute {
            val current = track.id == _currentTrack.value?.id
            val result = try {
                check(!current || _canExportTrack.value)
                withKey { store.points(track, current, it) }
            } catch (_: Exception) {
                _hasUnreadableTracks.value = true
                null
            }
            main.execute {
                onLoaded(result.takeIf { synchronized(this) { epoch == lockEpoch } })
            }
        }
    }

    /** A stale confirmation can never target the next outing. */
    @Synchronized
    internal fun removeSavedTrack(track: SavedTrack, onFinished: () -> Unit) {
        if (missionLocked || track.status == Status.Recording) {
            onFinished()
            return
        }
        worker.execute {
            try {
                val current = track.id == _currentTrack.value?.id
                check(!current || _canExportTrack.value)
                withKey { store.remove(track, current, it) }
                if (current) clearCurrent()
                _savedTracks.value = _savedTracks.value.filterNot { it.id == track.id }
            } catch (failure: Exception) {
                _hasUnreadableTracks.value = true
                _persistError.value = Messages.trackDiscardFailedMessage(failure.message ?: Messages.recordingVerifyFailed())
            }
            main.execute(onFinished)
        }
    }

    private fun clearCurrent() {
        currentReceipt = null
        _currentTrack.value = null
        _points.value = emptyList()
        _recovered.value = false
        _canExportTrack.value = false
    }

    private fun publishStopped(receipt: Receipt) {
        currentReceipt = receipt
        _currentTrack.value = receipt.track
        _recovered.value = receipt.track.status == Status.Recovered
        _canExportTrack.value = true
        _savedTracks.value = (listOf(receipt.track) + _savedTracks.value.filterNot { it.id == receipt.track.id })
            .sortedByDescending { it.startEpochMs }
    }

    @Synchronized
    fun awaitPermissionRequest(message: LocalizedMessage) {
        if (_uiState.value.isAuthorizedSession) return
        _uiState.value = TrackRecordingReducer.reduce(
            _uiState.value, TrackRecordingEvent.AwaitingPermission(message),
        )
    }

    @Synchronized
    fun requestStart(locationAccess: LocationAccess, gpsEnabled: Boolean): Boolean {
        if (missionLocked || _uiState.value.isAuthorizedSession) return false
        _uiState.value = TrackRecordingReducer.reduce(
            _uiState.value, TrackRecordingEvent.StartRequested(locationAccess, gpsEnabled),
        )
        if (_uiState.value.phase != TrackRecordingPhase.Starting) return false
        currentSessionGeneration = ++nextSessionGeneration
        return true
    }

    /** Called from the Activity. The callback runs on main only for the same pending start. */
    @Synchronized
    fun prepareStartAsync(onReady: () -> Unit) {
        val generation = currentSessionGeneration ?: return
        if (!isPending(generation) || awaitingDispatch != null) return
        awaitingDispatch = generation
        worker.execute {
            if (prepareStart(generation)) main.execute {
                val ready = synchronized(this) {
                    if (awaitingDispatch != generation) false else {
                        awaitingDispatch = null
                        preparedServiceGeneration() == generation
                    }
                }
                if (ready) onReady()
            }
        }
    }

    internal fun prepareStart(): Boolean {
        val generation = synchronized(this) { currentSessionGeneration } ?: return false
        return prepareStart(generation)
    }

    @Synchronized
    private fun isPending(generation: Long) = currentSessionGeneration == generation &&
        session == null && _uiState.value.phase == TrackRecordingPhase.Starting

    private fun prepareStart(generation: Long): Boolean {
        if (!isPending(generation)) return false
        if (!recoveryReady) {
            failStart(generation, _persistError.value ?: Messages.recordingVerifyFailedMessage())
            return false
        }
        _persistError.value = null
        try {
            withKey { key ->
                val receipt = currentReceipt
                if (receipt != null) {
                    store.archive(receipt, key)
                    clearCurrent()
                }
                check(store.currentReceipt(key) == null)
            }
            if (!isPending(generation)) return false
            TrackLog.prepareEmpty(logFile)
            if (!isPending(generation)) return false
            val supplied = recordingKeyProvider()
            try {
                require(supplied.size == 32) { "Mission data key must be 256 bits" }
                synchronized(this) {
                    if (!isPending(generation)) return false
                    session = Session(generation, supplied.copyOf())
                }
            } finally {
                supplied.fill(0)
            }
            scheduleActivationTimeout(ACTIVATION_TIMEOUT_MILLIS) { onServiceActivationTimedOut(generation) }
            return true
        } catch (_: SavedTrackStore.CurrentLogChanged) {
            recoveryReady = false
            _canExportTrack.value = false
            _hasUnreadableTracks.value = true
            failStart(generation, Messages.recordingVerifyFailedMessage())
            return false
        } catch (failure: Exception) {
            failStart(generation, Messages.recordingStartFailedMessage(failure.message ?: Messages.recordingVerifyFailed()))
            return false
        }
    }

    @Synchronized
    private fun failStart(generation: Long, message: LocalizedMessage) {
        if (currentSessionGeneration == generation) failRecording(message)
    }

    /** Only a foreground service with a registered GPS listener can publish REC. */
    @Synchronized
    fun onServiceActivated(generation: Long): Boolean {
        if (preparedServiceGeneration() != generation) return false
        _uiState.value = TrackRecordingReducer.reduce(_uiState.value, TrackRecordingEvent.ServiceActivated)
        _isRecording.value = _uiState.value.showsRec
        return _isRecording.value
    }

    @Synchronized
    internal fun preparedServiceGeneration(): Long? =
        session?.generation?.takeIf { awaitingDispatch == null && _uiState.value.phase == TrackRecordingPhase.Starting }

    @Synchronized
    internal fun isServiceSessionAuthorized(generation: Long): Boolean =
        session?.generation == generation && _uiState.value.isAuthorizedSession

    @Synchronized
    internal fun onServiceActivationTimedOut(generation: Long) {
        if (preparedServiceGeneration() == generation) failRecording(Messages.recordingActivationTimeoutMessage())
    }

    internal fun onServiceDestroyed(generation: Long) {
        onServiceFailure(generation, Messages.recordingServiceStoppedMessage())
    }

    @Synchronized
    internal fun onServiceFailure(
        generation: Long, message: LocalizedMessage, settingsTarget: TrackRecordingSettingsTarget? = null,
    ) {
        if (isServiceSessionAuthorized(generation)) interruptRecording(message, settingsTarget, requestServiceStop = false)
    }

    @Synchronized
    fun stop() {
        _isRecording.value = false
        _uiState.value = TrackRecordingReducer.reduce(_uiState.value, TrackRecordingEvent.Stopped)
        endSession(Status.Saved)
    }

    /** Revoke service authority immediately. All previously admitted fixes precede this close. */
    private fun endSession(status: Status) {
        currentSessionGeneration = null
        awaitingDispatch = null
        val closing = session ?: return
        session = null
        _savingTrack.value = true
        _canExportTrack.value = false
        worker.execute {
            try {
                val points = _points.value
                if (points.isNotEmpty()) {
                    val outcome = if (closing.failed) Status.Recovered else status
                    val track = SavedTrack.from(closing.id, points, outcome, closing.distance)
                    val receipt = Receipt(track, Base64.getEncoder().encodeToString(closing.digest.digest()))
                    store.saveReceipt(receipt, closing.key)
                    publishStopped(receipt)
                }
            } catch (failure: Exception) {
                recoveryReady = false
                _hasUnreadableTracks.value = true
                _persistError.value = Messages.trackReadFailedMessage(failure.message ?: Messages.recordingVerifyFailed())
            } finally {
                closing.key.fill(0)
                _savingTrack.value = false
            }
        }
    }

    /** Queue a confirmed discard behind any fixes and stop still in flight. */
    @Synchronized
    fun discard(): Boolean {
        if (missionLocked) return false
        if (_uiState.value.isAuthorizedSession) {
            _persistError.value = Messages.trackStopBeforeDiscardMessage()
            return false
        }
        worker.execute {
            try {
                withKey { key ->
                    val receipt = currentReceipt
                    if (receipt != null) {
                        store.remove(receipt.track, isCurrent = true, key)
                    } else {
                        // A confirmed partial recovery may have no receipt. A locked
                        // or wholly unreadable file was never presented for consent.
                        check(_points.value.isNotEmpty() || (recoveryReady && logFile.length() == 0L))
                        store.discardCurrent()
                    }
                }
                clearCurrent()
                recoveryReady = true
                _persistError.value = null
                loadLibrary()
            } catch (failure: Exception) {
                _canExportTrack.value = false
                recoveryReady = false
                _hasUnreadableTracks.value = true
                _persistError.value = Messages.trackDiscardFailedMessage(failure.message ?: Messages.recordingVerifyFailed())
            }
        }
        return true
    }

    internal fun onLocation(generation: Long, loc: Location) {
        recordPoint(
            TrackPoint(
                loc.latitude, loc.longitude, if (loc.hasAltitude()) loc.altitude else null,
                if (loc.time > 0) loc.time else System.currentTimeMillis(),
            ),
            generation,
        )
    }

    @Synchronized
    internal fun recordPoint(point: TrackPoint, generation: Long? = currentSessionGeneration) {
        val writing = session ?: return
        if (!_isRecording.value || generation != writing.generation || !point.isValidFix()) return
        worker.execute {
            if (writing.failed) return@execute
            val distance = _points.value.lastOrNull()?.distanceTo(point)
            if (distance != null && distance < MIN_SPACING_METRES) return@execute
            try {
                TrackLog.append(logFile, point, writing.key, writing.digest)
                writing.distance += distance ?: 0.0
                val snapshot = writing.buffer.append(point)
                _points.value = snapshot
                _currentTrack.value = SavedTrack.from(writing.id, snapshot, Status.Recording, writing.distance)
                synchronized(this) {
                    if (session === writing) _canExportTrack.value = true
                }
            } catch (failure: Exception) {
                writing.failed = true
                val message = Messages.recordingFixFailedMessage(failure.message.orEmpty())
                synchronized(this) {
                    if (session === writing) failRecording(message) else _persistError.value = message
                }
            }
        }
    }

    @Synchronized
    fun failRecording(message: LocalizedMessage, settingsTarget: TrackRecordingSettingsTarget? = null) {
        interruptRecording(message, settingsTarget, requestServiceStop = true)
    }

    @Synchronized
    fun onLocationAccessChanged(locationAccess: LocationAccess) {
        val next = TrackRecordingReducer.reduce(_uiState.value, TrackRecordingEvent.PermissionChanged(locationAccess))
        if (next != _uiState.value) interruptRecording(checkNotNull(next.pendingMessage), next.settingsTarget, true)
    }

    @Synchronized
    fun onMissionKeyLock() {
        missionLocked = true
        lockEpoch++
        if (_uiState.value.isAuthorizedSession && (session == null || awaitingDispatch != null)) {
            failRecording(Messages.recordingSessionKeyUnavailableMessage())
        }
    }

    @Synchronized
    internal fun hasRetainedRecordingKey(): Boolean = session != null

    private fun interruptRecording(
        message: LocalizedMessage, settingsTarget: TrackRecordingSettingsTarget?, requestServiceStop: Boolean,
    ) {
        _isRecording.value = false
        _persistError.value = message
        _uiState.value = TrackRecordingReducer.reduce(
            _uiState.value, TrackRecordingEvent.Interrupted(message, settingsTarget),
        )
        endSession(Status.Recovered)
        if (requestServiceStop) stopRecordingService()
    }

    private companion object {
        const val ACTIVATION_TIMEOUT_MILLIS = 10_000L
        const val MIN_SPACING_METRES = 2.0
    }
}
