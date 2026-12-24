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
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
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
 * fsync a directory so a rename inside it survives a power cut. java cant open a dir on
 * android (libcore throws EISDIR), so straight to Os. Some filesystems refuse fsync on a
 * dir with EINVAL, nothing to be done there, everything else goes up.
 */
private fun fsyncDirectory(dir: File) {
    val fd = android.system.Os.open(dir.path, android.system.OsConstants.O_RDONLY, 0)
    try {
        android.system.Os.fsync(fd)
    } catch (e: android.system.ErrnoException) {
        if (e.errno != android.system.OsConstants.EINVAL) throw e
    } finally {
        runCatching { android.system.Os.close(fd) }
    }
}

/**
 * One app-scoped owner. The main thread handles permission and service events.
 * The serial worker owns the current log: appends, recovery, migration and the
 * archive move. It drains accepted fixes before closing a session or preparing
 * another one. Work that only touches the saved folder (listing it, exporting
 * or removing an older outing) runs on the archive worker, so a long export
 * can never sit in front of a fix thats waiting to be written.
 */
class TrackRecorder internal constructor(
    private val logFile: File,
    private val stopRecordingService: () -> Unit = {},
    private val scheduleActivationTimeout: (Long, () -> Unit) -> Unit = { _, _ -> },
    private val worker: Executor = Executor { it.run() },
    private val main: Executor = Executor { it.run() },
    private val archiveWorker: Executor = Executor { it.run() },
    syncDirectory: (File) -> Unit = {},
    private val holdAwake: () -> (() -> Unit) = { {} },
    private val onInterrupted: (TrackRecordingInterruption) -> Unit = {},
    private val recordingKeyProvider: () -> ByteArray = { SafeStore.keyProvider.key() },
) {
    constructor(context: Context) : this(context, File(context.applicationContext.filesDir, "tracks/recording.ndjson"))

    /**
     * Everything the app wires a recorder up with. The log file is the only thing that can
     * differ, so a device test can run this exact wiring next to a throwaway log.
     */
    internal constructor(context: Context, logFile: File) : this(
        logFile = logFile,
        recordingKeyProvider = DataKey::key,
        worker = Executors.newSingleThreadExecutor { Thread(it, "Track recorder") },
        archiveWorker = Executors.newSingleThreadExecutor { Thread(it, "Track archive") },
        main = Executor { Handler(Looper.getMainLooper()).post(it) },
        syncDirectory = ::fsyncDirectory,
        holdAwake = FixWakeLock.forDevice(context.applicationContext)::hold,
        onInterrupted = { TrackRecordingService.onInterrupted(context.applicationContext, it) },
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
        // Both only touched under the recorder monitor. They exist for one case: the writer
        // wont take the close job, so the last fix thats still queued has to do the closing.
        var pendingFixes = 0
        var closeAfterFixes: Status? = null
    }

    /** A start the worker is still preparing, or that is waiting for its main-thread callback. */
    private class PendingStart(val generation: Long) {
        var onReady: (() -> Unit)? = null
        val prepared = CountDownLatch(1)
        @Volatile var ok = false
    }

    /** A current log the user has been shown but that couldnt be certified. */
    private class Unverified(val fingerprint: String?)

    // Services and Activity callbacks share this short-lived authority. No disk
    // operation runs under the recorder monitor on Android.
    private var session: Session? = null
    // Sessions that have ended but whose close job hasnt run yet. That job still needs the
    // key copy to write the summary, so the copy is alive until it gets there.
    private var closingKeys = 0
    private var nextSessionGeneration = 0L
    private var currentSessionGeneration: Long? = null
    private var pendingStart: PendingStart? = null
    // The newest start command sent to the service that it hasnt answered yet. Android kills
    // the whole app if the service gets stopped before it has called startForeground, so
    // while one is on its way nothing here stops the service. It stops itself when the
    // command lands and nobody wants that start any more.
    private var serviceStartInFlight: Long? = null
    private var watchdogGeneration: Long? = null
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

    /**
     * The current log didnt verify (a record wouldnt open, or the file isnt what its summary
     * says). It has to be discarded before another recording can start, and nothing partial
     * ever gets certified or archived. If it was damage, [canExportTrack] says the part that
     * read can be exported first.
     */
    private val _currentTrackBlocked = MutableStateFlow(false)
    val currentTrackBlocked = _currentTrackBlocked.asStateFlow()

    /** Archived logs that wont open. Listed so they can be deleted instead of nagging forever. */
    private val _unreadableTracks = MutableStateFlow<List<SavedTrackStore.Unreadable>>(emptyList())
    internal val unreadableTracks = _unreadableTracks.asStateFlow()
    private val _archiveWarning = MutableStateFlow(false)
    /** The saved folder couldnt be listed, or something in it wont open. */
    val archiveWarning = _archiveWarning.asStateFlow()
    private val _libraryLoaded = MutableStateFlow(false)
    /**
     * False until the saved folder has been looked at once. Before that an empty list means
     * "dont know yet", not "no saved tracks". A folder that couldnt be listed still counts as
     * looked at, thats what [archiveWarning] is for.
     */
    val libraryLoaded = _libraryLoaded.asStateFlow()

    private val store = SavedTrackStore(logFile, syncDirectory)

    // Serial worker only. A dismissed warning never authorises a new log.
    private var recoveryReady = false
    // Not looked at yet, or the key was locked when we tried. The next unlock retries it.
    private var recoveryPending = true
    // Normally the writer's. The one time someone else sets it is a close the writer refused
    // after the last append: then the recorder keeps the digest it expects, under its monitor.
    private var currentReceipt: Receipt? = null
    // false = the receipt only exists in memory (its summary wouldnt write, think full disk)
    private var receiptOnDisk = false
    private var unverified: Unverified? = null
    // the message recovery itself put up, so a later good pass only clears its own
    private var recoveryMessage: LocalizedMessage? = null

    // Written by the archive worker, read by the recorder worker.
    @Volatile private var libraryPending = true
    @Volatile private var libraryFailed = false
    // archive files that failed their digest at export or removal since launch
    private val mismatched: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val warningLock = Any()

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
            if (recoveryPending) recover() else if (libraryPending) requestLibrary()
        }
    }

    private fun recover() {
        recoveryPending = false
        recoveryReady = false
        currentReceipt = null
        receiptOnDisk = false
        unverified = null
        _canExportTrack.value = false
        var shown: String? = null
        var reencrypt: Exception? = null
        // Damage = something wouldnt open (a record, the summary). What did open is still
        // authentic, so it can be exported. A log that opens fine but isnt the bytes its
        // summary certified has been altered, and that never gets offered as a track.
        var damaged = false
        var decoded = emptyList<TrackPoint>()
        try {
            var restored = TrackLog.read(logFile)
            shown = restored.fingerprint
            // Keep the trail private until we know what the summary says.
            decoded = restored.points
            damaged = restored.hadInvalidLines && !restored.hadLegacyLines
            val prior = try {
                withKey { store.currentReceipt(it) }
            } catch (locked: DataKey.LockedException) {
                throw locked
            } catch (failure: Exception) {
                damaged = !restored.hadLegacyLines
                throw failure
            }
            check(!restored.hadInvalidLines)
            if (restored.hadLegacyLines) {
                check(prior == null)
                try {
                    TrackLog.reseal(logFile, restored.points)
                } catch (locked: DataKey.LockedException) {
                    throw locked
                } catch (failure: Exception) {
                    reencrypt = failure
                    throw failure
                }
                restored = TrackLog.read(logFile)
                shown = restored.fingerprint
                check(!restored.hadLegacyLines && !restored.hadInvalidLines && restored.points == decoded)
            }
            if (restored.points.isEmpty()) {
                check(prior == null)
                clearCurrent()
            } else if (prior != null) {
                // The digest is the thing a receipt certifies, so hold the log to that and not
                // to a summary recomputed from scratch (float sums, future format tweaks).
                check(prior.fingerprint == restored.fingerprint && prior.track.pointCount == restored.points.size)
                _points.value = restored.points
                publishStopped(prior, onDisk = true)
            } else {
                val track = SavedTrack.from(UUID.randomUUID().toString(), restored.points, Status.Recovered)
                val receipt = Receipt(track, checkNotNull(restored.fingerprint))
                // Every fix read fine. A summary that wont write (disk full) isnt a reason to
                // call the track broken, so keep the receipt in memory and try again later.
                val written = try {
                    withKey { store.saveReceipt(receipt, it) }
                    true
                } catch (locked: DataKey.LockedException) {
                    throw locked
                } catch (_: Exception) {
                    false
                }
                _points.value = restored.points
                publishStopped(receipt, onDisk = written)
                if (!written) reportSummaryPending()
            }
            recoveryReady = true
            unblockCurrent()
            clearRecoveryMessage()
        } catch (_: DataKey.LockedException) {
            // Not an error, we just cant look yet. Saying "could not read" here is how a cold
            // start behind App Lock ended up greeting people with a bogus alert.
            recoveryPending = true
        } catch (_: Exception) {
            val fingerprint = shown ?: try { store.currentFingerprint() } catch (_: Exception) { null }
            markUnverified(fingerprint, reencrypt, decoded, salvage = damaged)
        } finally {
            requestLibrary()
        }
    }

    /**
     * Worker. The log cant be certified, so nothing gets built on it: no summary, no archive,
     * no new recording until its discarded. With salvage the part that read can be exported
     * first. Without it (the log opens but isnt what its summary certified, or nothing
     * opens at all) it isnt drawn either, same as iOS. Either way the discard is on offer.
     */
    private fun markUnverified(
        fingerprint: String?, reencrypt: Exception?, decoded: List<TrackPoint>, salvage: Boolean,
    ) {
        unverified = Unverified(fingerprint)
        // A legacy log that only failed to re-encrypt is intact, keep showing that one.
        val points = if (salvage || reencrypt != null) decoded else emptyList()
        _points.value = points
        _recovered.value = points.isNotEmpty()
        _currentTrack.value = if (points.isEmpty()) null
            else SavedTrack.from(UUID.randomUUID().toString(), points, Status.Recovered)
        val exportable = salvage && points.isNotEmpty()
        _canExportTrack.value = exportable
        _currentTrackBlocked.value = true
        publishWarning()
        setRecoveryMessage(
            when {
                reencrypt != null -> Messages.trackReencryptFailedMessage(reencrypt.message.orEmpty())
                exportable -> Messages.trackPartialRecoveredMessage()
                else -> Messages.trackUnreadableMessage()
            }
        )
    }

    private fun unblockCurrent() {
        if (!_currentTrackBlocked.value) return
        _currentTrackBlocked.value = false
        publishWarning()
    }

    // A message someone else put up (a failed fix, a failed discard) is more use than ours.
    private fun setRecoveryMessage(message: LocalizedMessage) {
        val showing = _persistError.value
        if (showing == null || showing === recoveryMessage) _persistError.value = message
        recoveryMessage = message
    }

    private fun clearRecoveryMessage() {
        val mine = recoveryMessage ?: return
        recoveryMessage = null
        if (_persistError.value === mine) _persistError.value = null
    }

    private fun reportSummaryPending() {
        if (_persistError.value == null) _persistError.value = Messages.trackSummaryPendingMessage()
    }

    private fun publishWarning() = synchronized(warningLock) {
        val archive = libraryFailed || _unreadableTracks.value.isNotEmpty()
        _archiveWarning.value = archive
        _hasUnreadableTracks.value = archive || _currentTrackBlocked.value
    }

    private fun requestLibrary() = archiveWorker.execute { loadLibrary() }

    /** Archive worker. */
    private fun loadLibrary() {
        val library = try {
            withKey { store.library(it, mismatched) }
        } catch (_: DataKey.LockedException) {
            // keep whatever is listed and look again after the unlock
            libraryPending = true
            return
        } catch (_: Exception) {
            SavedTrackStore.Library(failed = true)
        }
        libraryPending = false
        libraryFailed = library.failed
        _unreadableTracks.value = library.unreadable
        // read the current track inside the update: a stop landing mid way retries the lambda
        _savedTracks.update {
            val latest = _currentTrack.value?.takeUnless { it.status == Status.Recording }
            (listOfNotNull(latest) + library.tracks).distinctBy { it.id }.sortedByDescending { it.startEpochMs }
        }
        publishWarning()
        _libraryLoaded.value = true
    }

    @Synchronized
    internal fun retrySavedTracks() {
        if (missionLocked) return
        worker.execute {
            if (recoveryReady) requestLibrary() else recover()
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
        fun deliver(result: List<TrackPoint>?) = main.execute {
            onLoaded(result.takeIf { synchronized(this) { epoch == lockEpoch } })
        }
        worker.execute {
            if (track.id == _currentTrack.value?.id) {
                deliver(currentPointsForExport(track))
                return@execute
            }
            // An older outing. Decoding a long one takes a while, keep it off the fix writer.
            archiveWorker.execute {
                val result = try {
                    withKey { store.points(track, isCurrent = false, it) }
                } catch (_: DataKey.LockedException) {
                    null
                } catch (_: Exception) {
                    flagIfDamaged(track)
                    null
                }
                deliver(result)
            }
        }
    }

    /** Worker. */
    private fun currentPointsForExport(track: SavedTrack): List<TrackPoint>? {
        if (!_canExportTrack.value || _currentTrack.value != track) return null
        val receipt = currentReceipt
        if (receipt == null) {
            // No receipt = the log only partly read. What did read is already in memory, and
            // each of those records passed its own tag check on the way in.
            return _points.value.takeIf { unverified != null && it.size == track.pointCount }
        }
        return try {
            withKey { store.points(track, isCurrent = true, it, held = receipt) }
        } catch (_: DataKey.LockedException) {
            null
        } catch (_: Exception) {
            // not the bytes we certified any more, go and see what is really there
            recover()
            null
        }
    }

    /**
     * Archive worker, after an export or delete of an older outing failed. If the file itself
     * is the problem it moves to the unreadable rows, where it can still be deleted. A one
     * off I/O hiccup leaves it where it was.
     */
    private fun flagIfDamaged(track: SavedTrack) {
        val intact = try {
            withKey { store.isIntact(track, it) }
        } catch (_: Exception) {
            return
        }
        if (intact) return
        mismatched += "${track.id}.ndjson"
        loadLibrary()
    }

    /** A stale confirmation can never target the next outing. */
    @Synchronized
    internal fun removeSavedTrack(track: SavedTrack, onFinished: () -> Unit) {
        if (missionLocked || track.status == Status.Recording) {
            onFinished()
            return
        }
        worker.execute {
            if (track.id == _currentTrack.value?.id) {
                discardCurrentLog(expected = track)
                main.execute(onFinished)
                return@execute
            }
            // An older outing needs the key to open its summary. Its fetched in the task and
            // never carried across a lock: if the app locks first this fails, says so, and
            // the user asks again after unlocking.
            archiveWorker.execute {
                try {
                    withKey { store.remove(track, isCurrent = false, it) }
                    _savedTracks.update { saved -> saved.filterNot { it.id == track.id } }
                } catch (failure: Exception) {
                    if (failure !is DataKey.LockedException) flagIfDamaged(track)
                    _persistError.value = Messages.trackDiscardFailedMessage(failure.message ?: Messages.recordingVerifyFailed())
                }
                main.execute(onFinished)
            }
        }
    }

    /** The user was shown this archive entry as unreadable and confirmed deleting it. */
    @Synchronized
    internal fun removeUnreadableTrack(entry: SavedTrackStore.Unreadable, onFinished: () -> Unit) {
        if (missionLocked) {
            onFinished()
            return
        }
        archiveWorker.execute {
            try {
                withKey { store.removeUnreadable(entry.name, it) }
                // either its gone, or it reads fine after all and belongs back in the list
                mismatched -= entry.name
            } catch (failure: Exception) {
                _persistError.value = Messages.trackDiscardFailedMessage(failure.message ?: Messages.recordingVerifyFailed())
            }
            loadLibrary()
            main.execute(onFinished)
        }
    }

    private fun clearCurrent() {
        currentReceipt = null
        receiptOnDisk = false
        unverified = null
        _currentTrack.value = null
        _points.value = emptyList()
        _recovered.value = false
        _canExportTrack.value = false
        unblockCurrent()
    }

    private fun publishStopped(receipt: Receipt, onDisk: Boolean) {
        currentReceipt = receipt
        receiptOnDisk = onDisk
        _currentTrack.value = receipt.track
        _recovered.value = receipt.track.status == Status.Recovered
        _canExportTrack.value = true
        _savedTracks.update { saved ->
            (listOf(receipt.track) + saved.filterNot { it.id == receipt.track.id })
                .sortedByDescending { it.startEpochMs }
        }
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

    /** Ask Android while the Start tap is still in the foreground. Disk work can take much longer. */
    @Synchronized
    fun prepareStartAsync(requestService: (Long) -> Unit) {
        val generation = currentSessionGeneration ?: return
        if (!isPending(generation) || pendingStart != null) return
        val pending = PendingStart(generation)
        pendingStart = pending
        val earlier = serviceStartInFlight
        serviceStartInFlight = generation
        try {
            requestService(generation)
        } catch (_: RuntimeException) {
            // nothing was sent, but an older command may still be on its way
            serviceStartInFlight = earlier
            failStart(generation, Messages.recordingVisibleRequiredMessage())
            return
        }
        // Cover a stuck writer as well as a service that never arrives.
        armActivationTimeout(generation)
        worker.execute {
            pending.ok = prepareStart(generation)
            pending.prepared.countDown()
            if (pending.ok) main.execute { dispatch(pending) }
        }
    }

    @Synchronized
    internal fun requestedServiceGeneration(): Long? = currentSessionGeneration

    /** Main, from the service once it has called startForeground for a start command. */
    @Synchronized
    internal fun onServiceStartDelivered(generation: Long?) {
        // commands arrive in the order they were sent, so an older one landing says nothing
        // about a newer one
        val waiting = serviceStartInFlight ?: return
        if (generation != null && generation >= waiting) serviceStartInFlight = null
    }

    /** Monitor held. See [serviceStartInFlight] for why this cant just stop it. */
    private fun stopServiceWhenSafe() {
        if (serviceStartInFlight == null) stopRecordingService()
    }

    /** Main. The service and the prepared log can arrive in either order. */
    internal fun whenPrepared(generation: Long, onReady: () -> Unit) {
        synchronized(this) {
            if (currentSessionGeneration != generation) return
            pendingStart?.let {
                it.onReady = onReady
                return
            }
            if (preparedServiceGeneration() != generation) return
        }
        onReady()
    }

    /** Main. The posted callback and the pause handover can both arrive for the same start. */
    private fun dispatch(pending: PendingStart) {
        val onReady = synchronized(this) {
            if (pendingStart !== pending) return
            pendingStart = null
            if (preparedServiceGeneration() != pending.generation) return
            pending.onReady
        }
        onReady?.invoke()
    }

    /** Give the worker a bounded chance to finish before the mission key locks. */
    fun settlePendingStart(timeoutMillis: Long) {
        val pending = synchronized(this) { pendingStart } ?: return
        val prepared = try {
            pending.prepared.await(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (prepared && pending.ok) dispatch(pending)
    }

    /**
     * The recorder's side of the screen locking the key, in the order it has to happen. A
     * start gets its grace, then the screen does whatever else has to finish before the lock
     * (Unit Sync's own wait, which can run to a couple of seconds), then the lock. True when
     * the lock cut a start short.
     */
    fun settleAroundLock(graceMillis: Long, beforeLock: () -> Unit): Boolean {
        settlePendingStart(graceMillis)
        beforeLock()
        // A log that got ready during that is a start thats fine, only its hand-over is sat
        // in the main queue behind the caller. Take it now, the lock itself never hands over
        // and would kill it.
        settlePendingStart(0)
        return onMissionKeyLock()
    }

    internal fun prepareStart(): Boolean {
        val generation = synchronized(this) { currentSessionGeneration } ?: return false
        return prepareStart(generation)
    }

    @Synchronized
    private fun isPending(generation: Long) = currentSessionGeneration == generation &&
        session == null && _uiState.value.phase == TrackRecordingPhase.Starting

    private fun armActivationTimeout(generation: Long) {
        synchronized(this) {
            if (watchdogGeneration == generation) return
            watchdogGeneration = generation
        }
        scheduleActivationTimeout(ACTIVATION_TIMEOUT_MILLIS) { onServiceActivationTimedOut(generation) }
    }

    private fun prepareStart(generation: Long): Boolean {
        if (!isPending(generation)) return false
        if (!recoveryReady) {
            failStart(generation, blockedStartMessage())
            return false
        }
        _persistError.value = null
        try {
            withKey { key ->
                val receipt = currentReceipt
                if (receipt != null) {
                    // a summary that couldnt be written when the track was saved gets its retry here
                    if (!receiptOnDisk) {
                        store.saveReceipt(receipt, key)
                        receiptOnDisk = true
                    }
                    store.archive(receipt, key)
                    clearCurrent()
                    // a listing that was already under way read the folder before the move
                    requestLibrary()
                }
                check(store.currentReceipt(key) == null)
            }
            // before the new log exists at the old path, see SavedTrackStore.syncArchive
            store.syncArchive()
            if (!isPending(generation)) return false
            try {
                TrackLog.prepareEmpty(logFile)
            } catch (failure: Exception) {
                // Something is at the log path that we thought was empty (a first fix that
                // failed and couldnt be rolled back leaves exactly that). Go and look, so it
                // turns into a state with a discard instead of a start that fails for ever.
                recover()
                failStart(
                    generation,
                    if (recoveryReady) {
                        Messages.recordingStartFailedMessage(failure.message ?: Messages.recordingVerifyFailed())
                    } else blockedStartMessage(),
                )
                return false
            }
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
            armActivationTimeout(generation)
            return true
        } catch (_: SavedTrackStore.CurrentLogChanged) {
            // The log isnt the one its receipt certified any more. Read it again so whats
            // really there gets shown (and can be exported) instead of a dead end.
            recover()
            failStart(generation, blockedStartMessage())
            return false
        } catch (failure: Exception) {
            failStart(generation, Messages.recordingStartFailedMessage(failure.message ?: Messages.recordingVerifyFailed()))
            return false
        }
    }

    /** Worker. Why a start cant go ahead right now. */
    private fun blockedStartMessage(): LocalizedMessage = when {
        unverified == null -> _persistError.value ?: Messages.recordingVerifyFailedMessage()
        _canExportTrack.value -> Messages.recordingExistingTrackMessage()
        else -> Messages.trackUnreadableMessage()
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
        session?.generation?.takeIf { pendingStart == null && _uiState.value.phase == TrackRecordingPhase.Starting }

    @Synchronized
    internal fun isServiceSessionAuthorized(generation: Long): Boolean =
        session?.generation == generation && _uiState.value.isAuthorizedSession

    @Synchronized
    internal fun onServiceActivationTimedOut(generation: Long) {
        // Covers a start that never got as far as its service too (worker stuck, callback lost).
        if (currentSessionGeneration == generation && _uiState.value.phase == TrackRecordingPhase.Starting) {
            failRecording(Messages.recordingActivationTimeoutMessage())
        }
    }

    internal fun onServiceDestroyed(generation: Long) {
        onServiceFailure(generation, Messages.recordingServiceStoppedMessage())
    }

    @Synchronized
    internal fun onServiceFailure(
        generation: Long, message: LocalizedMessage, settingsTarget: TrackRecordingSettingsTarget? = null,
    ) {
        // A service can fail before the writer has finished preparing.
        if (currentSessionGeneration == generation) interruptRecording(message, settingsTarget, requestServiceStop = false)
    }

    @Synchronized
    fun stop() {
        _isRecording.value = false
        _uiState.value = TrackRecordingReducer.reduce(_uiState.value, TrackRecordingEvent.Stopped)
        endSession(Status.Saved, requestServiceStop = true)
    }

    /** Revoke service authority immediately. All previously admitted fixes precede this close. */
    private fun endSession(status: Status, requestServiceStop: Boolean) {
        currentSessionGeneration = null
        pendingStart = null
        val closing = session
        session = null
        try {
            if (closing != null) queueClose(closing, status)
        } finally {
            // The authority is gone by now, so the service's onDestroy has nothing to
            // interrupt. In a finally because failing to queue the save must not leave GPS on.
            if (requestServiceStop) stopServiceWhenSafe()
        }
    }

    /**
     * Hands a job to the writer. A test's direct executor runs it right here, so an exception
     * can also be the job's own. Only when the writer wouldnt take it does the caller clean up.
     */
    private inline fun submitWrite(onRejected: () -> Unit, crossinline write: () -> Unit) {
        var started = false
        try {
            worker.execute {
                started = true
                write()
            }
        } catch (failure: RuntimeException) {
            if (started) throw failure
            onRejected()
            if (failure !is RejectedExecutionException) throw failure
        }
    }

    private fun receiptFor(closing: Session, status: Status): Receipt? {
        val points = _points.value
        if (points.isEmpty()) return null
        val outcome = if (closing.failed) Status.Recovered else status
        val track = SavedTrack.from(closing.id, points, outcome, closing.distance)
        return Receipt(track, Base64.getEncoder().encodeToString(closing.digest.digest()))
    }

    @Synchronized
    private fun releaseClosingKey(closing: Session) {
        closing.key.fill(0)
        closingKeys--
        _savingTrack.value = closingKeys > 0
    }

    /** Monitor held. Checking the log and writing its summary is the writer's job, not ours. */
    private fun queueClose(closing: Session, status: Status) {
        closingKeys++
        _savingTrack.value = true
        _canExportTrack.value = false
        submitWrite(onRejected = {
            if (closing.pendingFixes > 0) {
                // theres still a fix queued that the writer did take, let that one close up
                closing.closeAfterFixes = status
            } else {
                // Every fix thats been shown is on disk already. Keep the digest we expect
                // in memory: export, removal and the next save all hold the log to it.
                try {
                    receiptFor(closing, status)?.let {
                        publishStopped(it, onDisk = false)
                        reportSummaryPending()
                    }
                } finally {
                    releaseClosingKey(closing)
                }
            }
        }) { closeOnWriter(closing, status) }
    }

    private fun closeOnWriter(closing: Session, status: Status) {
        try {
            val receipt = receiptFor(closing, status)
            if (receipt != null) {
                store.verifyCurrent(receipt)
                // Every fix is on disk at this point. If the little summary wont write (full
                // disk is the usual one) the track is still fine: keep the receipt in memory,
                // say so, and have another go when the next recording starts.
                val written = try {
                    store.writeCurrentReceipt(receipt, closing.key)
                    true
                } catch (_: Exception) {
                    false
                }
                publishStopped(receipt, onDisk = written)
                if (!written) reportSummaryPending()
            } else if (closing.failed) {
                // the very first fix failed. if its rollback failed too there are bytes
                // in the log that nobody knows about yet
                recover()
            }
        } catch (_: Exception) {
            // Whats on disk isnt what this session wrote (a failed write that couldnt be
            // rolled back, or the file went away). Read it again so the user gets whatever
            // is really there instead of a trail they cant do anything with.
            recover()
        } finally {
            releaseClosingKey(closing)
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
        worker.execute { discardCurrentLog() }
        return true
    }

    /**
     * Worker. Needs no key on purpose: the phone can lock between the confirm tap and this
     * running, and a discard that failed on the lock used to come back as a saved track
     * with the error already cleared.
     */
    private fun discardCurrentLog(expected: SavedTrack? = null) {
        val removed = _currentTrack.value
        try {
            check(expected == null || expected == removed)
            val receipt = currentReceipt
            val pending = unverified
            when {
                receipt != null -> store.removeCurrent(receipt)
                pending != null -> store.removeCurrentUnverified(pending.fingerprint)
                else -> {
                    // Nothing was ever presented for consent, so only an empty prepared log may go.
                    check(recoveryReady && logFile.length() == 0L)
                    store.discardCurrent()
                }
            }
            clearCurrent()
            recoveryReady = true
            recoveryMessage = null
            _persistError.value = null
            if (removed != null) _savedTracks.update { saved -> saved.filterNot { it.id == removed.id } }
        } catch (failure: Exception) {
            // The log isnt what was on screen when they said yes. Show what is there now and
            // let them decide again. The failure stays up until its acknowledged.
            recover()
            _persistError.value = Messages.trackDiscardFailedMessage(failure.message ?: Messages.recordingVerifyFailed())
        }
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
        // The system only keeps the phone awake while the location callback is running, and
        // the write happens after that on the worker. With the screen off the CPU could nod
        // off in between, so hold it until this fix has been dealt with.
        val letGo = holdAwake()
        writing.pendingFixes++
        submitWrite(onRejected = {
            writing.pendingFixes--
            letGo()
            // Earlier fixes still have to drain before the key goes.
            failRecording(Messages.recordingServiceStoppedMessage())
        }) {
            try {
                append(writing, point)
            } finally {
                val close = synchronized(this) {
                    writing.pendingFixes--
                    if (writing.pendingFixes == 0) writing.closeAfterFixes else null
                }
                try {
                    if (close != null) closeOnWriter(writing, close)
                } finally {
                    letGo()
                }
            }
        }
    }

    /** Worker. */
    private fun append(writing: Session, point: TrackPoint) {
        if (writing.failed) return
        val distance = _points.value.lastOrNull()?.distanceTo(point)
        if (distance != null && distance < MIN_SPACING_METRES) return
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

    @Synchronized
    fun failRecording(message: LocalizedMessage, settingsTarget: TrackRecordingSettingsTarget? = null) {
        interruptRecording(message, settingsTarget, requestServiceStop = true)
    }

    @Synchronized
    fun onLocationAccessChanged(locationAccess: LocationAccess) {
        val next = TrackRecordingReducer.reduce(_uiState.value, TrackRecordingEvent.PermissionChanged(locationAccess))
        if (next != _uiState.value) interruptRecording(checkNotNull(next.pendingMessage), next.settingsTarget, true)
    }

    /** True when this lock cut a start short, which nobody looking at a locked phone can see. */
    @Synchronized
    fun onMissionKeyLock(): Boolean {
        missionLocked = true
        lockEpoch++
        val startCutShort = _uiState.value.isAuthorizedSession && (session == null || pendingStart != null)
        // not announced: the caller posts this one itself, after it has locked the key
        if (startCutShort) {
            // says it never started and why. The old "stopped because its session key was
            // unavailable" text read as if something had been recording
            interruptRecording(
                Messages.recordingStartCutShortMessage(), null, requestServiceStop = true, announce = false,
            )
        }
        return startCutShort
    }

    @Synchronized
    internal fun hasRetainedRecordingKey(): Boolean = session != null || closingKeys > 0

    private fun interruptRecording(
        message: LocalizedMessage, settingsTarget: TrackRecordingSettingsTarget?, requestServiceStop: Boolean,
        announce: Boolean = true,
    ) {
        // what it had got as far as, before the state below forgets. Nothing for a session
        // thats already interrupted or was never under way
        val kind = when (_uiState.value.phase) {
            TrackRecordingPhase.Starting -> TrackRecordingInterruption.StartFailed
            TrackRecordingPhase.Recording -> TrackRecordingInterruption.RecordingStopped
            else -> null
        }
        _isRecording.value = false
        _persistError.value = message
        _uiState.value = TrackRecordingReducer.reduce(
            _uiState.value, TrackRecordingEvent.Interrupted(message, settingsTarget),
        )
        endSession(Status.Recovered, requestServiceStop)
        // The monitor's held here, so whoever listens only gets to queue something.
        if (announce && kind != null) onInterrupted(kind)
    }

    private companion object {
        const val ACTIVATION_TIMEOUT_MILLIS = 10_000L
        const val MIN_SPACING_METRES = 2.0
    }
}
