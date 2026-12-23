import Foundation
import CoreLocation
import CryptoKit
import Combine
import Darwin

/// One recorded fix on a GPX track.
struct TrackPoint {
    let coordinate: CLLocationCoordinate2D
    let elevation: Double?
    let time: Date
}

/// Truthful UI state for the user-started recording workflow. Permission
/// prompts and durable log preparation are intentionally distinct from an
/// active recording, so neither can accidentally display `REC`.
final class RecordingCoordinator: ObservableObject {
    enum State: Equatable {
        case idle
        case awaitingPermission
        case starting
        case recording
        case interrupted(LocalizedMessage)
    }

    struct Guidance: Identifiable, Equatable {
        let id = UUID()
        let pendingMessage: LocalizedMessage
        var message: String { pendingMessage.text }
        let offersSettings: Bool

        static func == (lhs: Guidance, rhs: Guidance) -> Bool {
            lhs.pendingMessage == rhs.pendingMessage && lhs.offersSettings == rhs.offersSettings
        }
    }

    @Published private(set) var state: State = .idle
    @Published var guidance: Guidance?

    private let requestAuthorization: () -> Void
    private let initializeDurableRecording: (@escaping (Bool) -> Void) -> Void
    private let stopRecording: () -> Void
    private let setBackgroundUpdates: (Bool) -> Void
    private let recordingError: () -> LocalizedMessage?

    init(
        requestAuthorization: @escaping () -> Void,
        initializeDurableRecording: @escaping () -> Bool,
        stopRecording: @escaping () -> Void,
        setBackgroundUpdates: @escaping (Bool) -> Void,
        recordingError: @escaping () -> LocalizedMessage?
    ) {
        self.requestAuthorization = requestAuthorization
        self.initializeDurableRecording = { done in done(initializeDurableRecording()) }
        self.stopRecording = stopRecording
        self.setBackgroundUpdates = setBackgroundUpdates
        self.recordingError = recordingError
    }

    init(
        requestAuthorization: @escaping () -> Void,
        recorder: TrackRecorder,
        setBackgroundUpdates: @escaping (Bool) -> Void
    ) {
        self.requestAuthorization = requestAuthorization
        self.initializeDurableRecording = recorder.startRecording
        self.stopRecording = recorder.stopRecording
        self.setBackgroundUpdates = setBackgroundUpdates
        self.recordingError = { recorder.pendingPersistError }
    }

    func toggle(authorization: CLAuthorizationStatus) {
        switch state {
        case .recording, .awaitingPermission:
            stop()
        case .starting:
            break
        case .idle, .interrupted:
            start(authorization: authorization)
        }
    }

    func start(authorization: CLAuthorizationStatus) {
        guard state != .recording, state != .starting else { return }
        guidance = nil
        switch authorization {
        case .notDetermined:
            guard state != .awaitingPermission else { return }
            state = .awaitingPermission
            requestAuthorization()
        case .authorizedAlways, .authorizedWhenInUse:
            beginDurableStart()
        case .denied, .restricted:
            state = .idle
            guidance = Self.permissionGuidance(interrupted: false)
        @unknown default:
            state = .idle
            guidance = Self.permissionGuidance(interrupted: false)
        }
    }

    func authorizationChanged(_ authorization: CLAuthorizationStatus) {
        switch authorization {
        case .authorizedAlways, .authorizedWhenInUse:
            if state == .awaitingPermission { beginDurableStart() }
        case .denied, .restricted:
            if state == .recording || state == .starting {
                interruptForPermissionLoss()
            } else if state == .awaitingPermission {
                state = .idle
                guidance = Self.permissionGuidance(interrupted: false)
            }
        case .notDetermined:
            if state == .recording || state == .starting {
                interruptForPermissionLoss()
            }
        @unknown default:
            if state == .recording || state == .starting {
                interruptForPermissionLoss()
            }
        }
    }

    func recorderDidStopUnexpectedly(error: LocalizedMessage?) {
        guard state == .recording else { return }
        setBackgroundUpdates(false)
        let message = error ?? Messages.recordingInterruptedPreservedMessage()
        state = .interrupted(message)
    }

    func stop() {
        let wasActive = state == .recording || state == .starting
        if wasActive { stopRecording() }
        setBackgroundUpdates(false)
        state = .idle
        guidance = nil
    }

    private func beginDurableStart() {
        guard state != .recording, state != .starting else { return }
        state = .starting
        initializeDurableRecording { [weak self] ready in
            self?.completeDurableStart(ready)
        }
    }

    private func completeDurableStart(_ ready: Bool) {
        guard state == .starting else { return }
        guard ready else {
            setBackgroundUpdates(false)
            state = .interrupted(
                recordingError() ?? Messages.recordingStartInactiveMessage()
            )
            return
        }
        // TrackRecorder has created and fsync'd the log and captured its scoped
        // key at this point. Only now enable the conditional background mode
        // and publish the state from which the UI renders `REC`.
        setBackgroundUpdates(true)
        state = .recording
    }

    private func interruptForPermissionLoss() {
        stopRecording()
        setBackgroundUpdates(false)
        let message = Messages.recordingAccessChangedMessage()
        state = .interrupted(message)
        guidance = Guidance(pendingMessage: message, offersSettings: true)
    }

    private static func permissionGuidance(interrupted: Bool) -> Guidance {
        Guidance(
            pendingMessage: interrupted
                ? Messages.recordingAccessUnavailablePreservedMessage()
                : Messages.recordingAccessNeededMessage(),
            offersSettings: true
        )
    }
}

/// Accumulates GPS fixes into a track while recording. Fed by ContentView from
/// `LocationService.recordingFixes`. Foreground + background (background only
/// while recording, via `LocationService.setBackgroundUpdates`).
///
/// Each fix gets appended + fsync'd to
/// `Application Support/tracks/recording.ndjson` in order on a private queue.
/// Only durable fixes reach observers. On relaunch the log recovers up to
/// the last complete fix, even after an interrupted write.
final class TrackRecorder: ObservableObject {
    @Published private(set) var isRecording = false
    // Publishing the array would retain the prior value during mutation and
    // force a full-history copy for each fix. The map consumes only the delta.
    private(set) var points: [TrackPoint] = []
    enum TrailChange { case reset, append([TrackPoint]) }
    let trailChanges = PassthroughSubject<TrailChange, Never>()
    @Published private(set) var currentTrack: SavedTrack?
    @Published private(set) var hasPendingWrites = false
    private var receipt: SavedTrackStore.Receipt?
    private var lastSubmitted: TrackPoint?
    private var pendingCount = 0
    private var blocked = false
    @Published private(set) var isRecovering = false
    private enum Transition { case waitingForAppearance, recovering, idle, preparing, cancelled, finishing }
    private var transition: Transition = .idle
    private var queuedStart: ((Bool) -> Void)?

    var canExportTrack: Bool { transition == .idle && !requiresUnlock && !blocked && currentTrack != nil }
    var canStartRecording: Bool {
        transition == .idle && !isRecording && !requiresUnlock && !blocked && (!hasSavedTrack || receipt != nil)
    }
    var store: SavedTrackStore { SavedTrackStore(currentURL: fileURL) }

    func hasUnreadableArchives() async -> Bool {
        (try? await store.loadLibrary().hasUnreadableTracks) ?? true
    }

    /// True when `points` were recovered from a previous, un-discarded session.
    @Published private(set) var recovered = false

    /// Non-nil when a fix couldn't be written to disk. The UI has to say so: a
    /// recording that looks live but isn't hitting the disk is the worst
    /// possible failure for a field tool.
    @Published private var persistMessage: LocalizedMessage?
    var pendingPersistError: LocalizedMessage? { persistMessage }
    var persistError: String? {
        get { persistMessage?.text }
        set { persistMessage = newValue.map(LocalizedMessage.literal) }
    }
    @Published private(set) var requiresUnlock = false

    /// Bound in as AEAD associated data. Matches Android's TrackLog.LABEL.
    static let label = "tracks/recording.ndjson"

    /// Min spacing between stored fixes. Drops GPS jitter so a stationary
    /// device doesn't bloat the track.
    private let minSpacingMetres: Double = 2
    // A non-empty log can exist even if no point could be decoded.
    @Published private(set) var hasSavedTrack = false
    private var sessionStart = Date.distantFuture
    private static let maxLineBytes = 64 * 1024
    /// Scoped copy used only by a recording explicitly started by the user.
    /// The app may clear DataKey's global cache on background/App Lock without
    /// interrupting the already-authorised background recording.
    private var writer: Writer?

#if DEBUG
    /// Boolean-only test seam for scoped-key lifetime. Key material never
    /// crosses this boundary.
    var hasScopedRecordingKeyForTesting: Bool { writer != nil }
#endif

    private let fileURL: URL
    private let attributeReader: (String) throws -> [FileAttributeKey: Any]
    private let openRecording: (URL) throws -> FileHandle
    private let removeRecording: (URL) throws -> Void
    private let requiresSealedPolicy: (String, Data) throws -> Bool
    private let markSealedPolicy: (String, Data) throws -> Void

    private static func defaultFileURL() -> URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory,
                                            in: .userDomainMask).first!
        let dir = base.appendingPathComponent("tracks")
        return dir.appendingPathComponent("recording.ndjson")
    }

    /// On-disk line format. CLLocationCoordinate2D isn't Codable so we roll our own.
    private struct StoredPoint: Codable {
        let lat: Double
        let lon: Double
        let ele: Double?
        let t: Double // timeIntervalSince1970
    }

    init(
        fileURL: URL? = nil,
        deferRecovery: Bool = false,
        attributeReader: @escaping (String) throws -> [FileAttributeKey: Any] = {
            try FileManager.default.attributesOfItem(atPath: $0)
        },
        openRecording: @escaping (URL) throws -> FileHandle = { try FileHandle(forReadingFrom: $0) },
        removeRecording: @escaping (URL) throws -> Void = { try FileManager.default.removeItem(at: $0) },
        requiresSealedPolicy: @escaping (String, Data) throws -> Bool = {
            try SealedMigrationPolicy.requiresSealed($0, key: $1)
        },
        markSealedPolicy: @escaping (String, Data) throws -> Void = {
            try SealedMigrationPolicy.markSealed($0, key: $1)
        }
    ) {
        self.fileURL = fileURL ?? Self.defaultFileURL()
        self.attributeReader = attributeReader
        self.openRecording = openRecording
        self.removeRecording = removeRecording
        self.requiresSealedPolicy = requiresSealedPolicy
        self.markSealedPolicy = markSealedPolicy
        if deferRecovery {
            transition = .waitingForAppearance
            isRecovering = true
        } else {
            recover()
        }
    }

    /// Only the StateObject retained by the visible map should read or migrate
    /// the current log. SwiftUI can initialise other copies of the view.
    func recoverOnAppearance() {
        guard transition == .waitingForAppearance else { return }
        transition = .recovering
        DispatchQueue.global(qos: .userInitiated).async { [self] in
            let result = readRecovery()
            DispatchQueue.main.async { [self] in
                applyRecovery(result)
                transition = .idle
                isRecovering = false
                resumeQueuedStart()
            }
        }
    }

    /// The user-facing coordinator never blocks the UI while a previous outing
    /// drains, the archive is verified, or the new empty log is synchronised.
    fileprivate func startRecording(_ completion: @escaping (Bool) -> Void) {
        guard transition == .idle else {
            queuedStart = completion
            return
        }
        guard readyToStart() else { completion(false); return }
        transition = .preparing
        hasPendingWrites = true
        let previous = receipt
        DispatchQueue.global(qos: .userInitiated).async { [self] in
            let result = prepare(previous: previous)
            DispatchQueue.main.async { [self] in
                let cancelled = transition == .cancelled
                transition = .idle
                let started = activate(result, cancelled: cancelled)
                hasPendingWrites = false
                if !cancelled { completion(started) }
                resumeQueuedStart()
            }
        }
    }

    fileprivate func stopRecording() {
        queuedStart = nil
        if transition == .preparing {
            transition = .cancelled
            return
        }
        guard let writer else { return }
        // Detach before the drain. Old callbacks can no longer publish to
        // this recorder. The final callback drains any remaining durable fixes.
        self.writer = nil
        transition = .finishing
        hasPendingWrites = true
        isRecording = false
        writer.finish { [self, writer] receipt in
            completeStop(writer, receipt: receipt)
            resumeQueuedStart()
        }
    }

    private func resumeQueuedStart() {
        guard let queuedStart else { return }
        self.queuedStart = nil
        startRecording(queuedStart)
    }

    private func readyToStart() -> Bool {
        guard canStartRecording else {
            if persistMessage == nil { persistMessage = Messages.trackIntegrityFailedMessage() }
            return false
        }
        return true
    }

    /// Synchronous callers get the same durable barrier as the asynchronous
    /// coordinator. Neither path can take over a pending session.
    @discardableResult
    func start() -> Bool {
        guard transition == .idle else { return false }
        if isRecording {
            do {
                _ = try SafeStore.keyProvider()
                return true
            } catch {
                stop()
                persistMessage = Messages.trackStartFailedMessage("").withArgument(0, error.displayMessage)
                return false
            }
        }
        guard readyToStart() else { return false }
        return activate(prepare(previous: receipt), cancelled: false)
    }

    private struct Preparation {
        var archived = false
        var unexpectedFile = false
        var key: Data?
        var file: FileHandle?
        var error: Error?
    }

    /// Access only immutable URLs and file operations here. UI state, including
    /// whether the prior log moved before an error, is applied on the main queue.
    private func prepare(previous: SavedTrackStore.Receipt?) -> Preparation {
        var result = Preparation()
        do {
            let key = try SafeStore.keyProvider()
            try FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(),
                                                    withIntermediateDirectories: true)
            let existing: [FileAttributeKey: Any]?
            do {
                existing = try attributeReader(fileURL.path)
            } catch where Self.isNoSuchFile(error) {
                existing = nil
            }
            var reusable: FileHandle?
            if previous == nil, let existing {
                guard existing[.type] as? FileAttributeType == .typeRegular,
                      let size = existing[.size] as? NSNumber, size.intValue == 0,
                      try !store.hasCurrentReceipt() else {
                    result.unexpectedFile = true
                    throw SafeStore.SealError()
                }
                // Never unlink an apparently empty log. Metadata can be stale
                // or the path can have changed since the initial check.
                let file = try FileHandle(forWritingTo: fileURL)
                guard Self.isCurrentLog(file, at: fileURL, length: 0) else {
                    result.unexpectedFile = true
                    throw SafeStore.SealError()
                }
                reusable = file
            }
            try markSealedPolicy(policyID, key)
            if let previous {
                try store.archive(previous, key: key)
                result.archived = true
            } else if reusable == nil {
                try store.verifyCommittedArchive(key: key)
            }
            try store.clearCurrentReceipt()
            if reusable == nil {
                // An unexpected file appearing during preparation is never replaced.
                try Data().write(to: fileURL, options: [.withoutOverwriting, .completeFileProtectionUntilFirstUserAuthentication])
            }
            let handle = try reusable ?? FileHandle(forWritingTo: fileURL)
            guard Self.isCurrentLog(handle, at: fileURL, length: 0) else { throw SafeStore.SealError() }
            try handle.synchronize()
            result.file = handle
            result.key = key
        } catch {
            result.error = error
        }
        return result
    }

    private func activate(_ result: Preparation, cancelled: Bool) -> Bool {
        if result.archived { clearTrack() }
        if result.unexpectedFile {
            hasSavedTrack = true
            blocked = true
        }
        guard !cancelled else { return false }
        do {
            if let error = result.error { throw error }
            // A relock or key change while preparing must not grant authority
            // to a new background writer.
            guard let key = result.key, let file = result.file,
                  try SafeStore.keyProvider() == key else { throw DataKey.LockedError() }
            writer = Writer(fileURL: fileURL, file: file, key: key)
            sessionStart = Date()
            persistError = nil
            requiresUnlock = false
            isRecording = true
            return true
        } catch {
            if receipt != nil && error is SafeStore.SealError { blocked = true }
            persistMessage = Messages.trackStartFailedMessage("").withArgument(0, error.displayMessage)
            return false
        }
    }

    func stop() {
        guard let writer else { return }
        self.writer = nil
        completeStop(writer, receipt: writer.finish())
    }

    private func completeStop(_ writer: Writer, receipt: SavedTrackStore.Receipt?) {
        publish(writer)
        lastSubmitted = nil
        transition = .idle
        isRecording = false
        hasPendingWrites = false
        if let receipt {
            self.receipt = receipt
            currentTrack = receipt.track
        } else if !points.isEmpty {
            blocked = true
            currentTrack = nil
            persistMessage = Messages.trackWriteFailedMessage()
        }
    }

    private func clearTrack() {
        receipt = nil
        blocked = false
        hasSavedTrack = false
        points = []
        currentTrack = nil
        recovered = false
        lastSubmitted = nil
        trailChanges.send(.reset)
    }

    /// Clear the current (recorded or recovered) track and remove its file.
    @discardableResult
    func discard() -> Bool {
        guard transition == .idle, !requiresUnlock, !isRecording else { return false }
        do {
            let key = try SafeStore.keyProvider()
            if let receipt {
                try store.validateCurrent(receipt, key: key)
            }
            do {
                let attrs = try attributeReader(fileURL.path)
                guard attrs[.type] as? FileAttributeType == .typeRegular else {
                    throw CocoaError(.fileWriteNoPermission)
                }
                try removeRecording(fileURL)
            } catch {
                guard Self.isNoSuchFile(error) else { throw error }
            }
            // An unreadable path is not proof of deletion.
            do {
                _ = try attributeReader(fileURL.path)
                throw CocoaError(.fileWriteUnknown)
            } catch {
                guard Self.isNoSuchFile(error) else { throw error }
            }
            try store.clearCurrentReceipt()
        } catch {
            blocked = true
            persistMessage = Messages.trackRemovalFailedMessage("").withArgument(0, error.displayMessage)
            return false
        }
        try? FileManager.default.removeItem(at: legacyMarkerURL)
        clearTrack()
        persistMessage = nil
        return true
    }

    func ingest(_ location: CLLocation) {
        guard isRecording, let writer, CLLocationCoordinate2DIsValid(location.coordinate),
              location.horizontalAccuracy.isFinite, location.horizontalAccuracy >= 0,
              location.timestamp >= sessionStart, location.timestamp.timeIntervalSinceNow <= 5 else { return }
        let point = TrackPoint(
            coordinate: location.coordinate,
            elevation: location.verticalAccuracy > 0 && location.altitude.isFinite ? location.altitude : nil,
            time: location.timestamp
        )
        // Batched GPS callbacks can arrive before the first write finishes.
        let distance = lastSubmitted?.distance(to: point) ?? 0
        if let lastSubmitted {
            guard point.time > lastSubmitted.time, distance >= minSpacingMetres else { return }
        }
        lastSubmitted = point
        pendingCount += 1
        if !hasPendingWrites { hasPendingWrites = true }
        writer.enqueue(point, distance: distance) { [weak self, weak writer] in
            guard let self, let writer, self.writer === writer else { return }
            self.publish(writer)
        }
    }

    private func publish(_ writer: Writer) {
        let batch = writer.drain()
        if !batch.points.isEmpty {
            points.append(contentsOf: batch.points)
            currentTrack = batch.track
            pendingCount -= batch.points.count
            if !hasSavedTrack { hasSavedTrack = true }
            trailChanges.send(.append(batch.points))
        }
        if batch.failed {
            pendingCount = 0
            blocked = true
            hasSavedTrack = true
            currentTrack = nil
            self.writer = nil
            lastSubmitted = nil
            persistMessage = Messages.trackWriteFailedMessage()
            isRecording = false
        }
        if pendingCount == 0 && hasPendingWrites { hasPendingWrites = false }
    }

    /// Keep the same descriptor for the whole outing. Reject unlinked or
    /// replaced paths, symlinks, and unexpected changes in length.
    private static func isCurrentLog(_ file: FileHandle, at url: URL, length: UInt64) -> Bool {
        var opened = stat(), path = stat()
        return fstat(file.fileDescriptor, &opened) == 0 && lstat(url.path, &path) == 0
            && opened.st_mode & mode_t(S_IFMT) == mode_t(S_IFREG)
            && opened.st_dev == path.st_dev && opened.st_ino == path.st_ino
            && opened.st_size == length
    }

    /// The queue owns the scoped key, the digest, and all file operations.
    /// The short lock protects only the hand-off buffer. UI callbacks never
    /// wait for encryption or fsync, and bursts share a single notification.
    private final class Writer {
        struct Batch {
            var points: [TrackPoint] = []
            var track: SavedTrack?
            var failed = false
        }

        private let queue = DispatchQueue(label: "com.tacmap.recording", qos: .userInitiated)
        private let lock = NSLock()
        private var batch = Batch()
        private var key: Data?
        private var digest = SHA256()
        private var byteCount: UInt64 = 0
        private var summary: SavedTrack?
        private let fileURL: URL
        private let file: FileHandle

        init(fileURL: URL, file: FileHandle, key: Data) {
            self.fileURL = fileURL
            self.file = file
            self.key = key
        }

        func enqueue(_ point: TrackPoint, distance: Double, notify: @escaping () -> Void) {
            queue.async { [self] in
                guard let key else { return }
                do {
                    let line = try TrackRecorder.sealedLine(point, key: key)
                    guard TrackRecorder.isCurrentLog(file, at: fileURL, length: byteCount) else {
                        throw SafeStore.SealError()
                    }
                    try file.write(contentsOf: line)
                    try file.synchronize()
                    digest.update(data: line)
                    byteCount += UInt64(line.count)
                    summary = SavedTrack(appending: point, to: summary, distance: distance)
                } catch {
                    self.key = nil
                }
                let needsNotification = lock.withLock {
                    let wasEmpty = batch.points.isEmpty
                    if self.key == nil { batch.failed = true }
                    else {
                        batch.points.append(point)
                        batch.track = summary
                    }
                    return wasEmpty
                }
                if needsNotification { DispatchQueue.main.async { notify() } }
            }
        }

        func drain() -> Batch {
            lock.withLock {
                defer { batch = Batch() }
                return batch
            }
        }

        private func close() -> SavedTrackStore.Receipt? {
            defer {
                key = nil
                try? file.close()
            }
            guard let key, var track = summary else { return nil }
            guard TrackRecorder.isCurrentLog(file, at: fileURL, length: byteCount) else { return nil }
            track.status = .saved
            let receipt = SavedTrackStore.Receipt(track: track, digest: Data(digest.finalize()))
            do {
                try SavedTrackStore(currentURL: fileURL).saveReceipt(receipt, key: key)
                return receipt
            } catch {
                return nil
            }
        }

        func finish(_ done: @escaping (SavedTrackStore.Receipt?) -> Void) {
            queue.async { [self] in
                let receipt = close()
                DispatchQueue.main.async { done(receipt) }
            }
        }

        func finish() -> SavedTrackStore.Receipt? {
            queue.sync { close() }
        }
    }

    // MARK: - Persistence

    /// Each line is sealed on its own rather than sealing the whole file, for
    /// two reasons. Appending to a whole-file envelope would mean decrypt-all,
    /// re-encrypt-all, rewrite-all on every single GPS fix, which is O(n^2) over
    /// a patrol. And per-line sealing keeps the property we actually care about:
    /// a torn or garbled line fails its tag check and gets skipped, and every
    /// other line still opens. One bad byte costs you one fix, not the track.
    ///
    /// So we don't bind line ordering into the AAD. Someone with write access to
    /// the app sandbox could reorder or drop lines undetected. Took that trade
    /// knowingly: binding the index would make one torn line invalidate the whole
    /// tail, and an attacker inside our sandbox has already beaten at-rest crypto.
    private static func sealedLine(_ point: TrackPoint, key: Data) throws -> Data {
        let stored = StoredPoint(lat: point.coordinate.latitude, lon: point.coordinate.longitude,
                                 ele: point.elevation, t: point.time.timeIntervalSince1970)
        let sealed = try SealedEnvelope.sealLine(key: key, plaintext: JSONEncoder().encode(stored), label: label)
        return Data((sealed + "\n").utf8)
    }

    static func decodePoint(_ json: Data, using decoder: JSONDecoder) -> TrackPoint? {
        guard let sp = try? decoder.decode(StoredPoint.self, from: json),
              sp.lat.isFinite, sp.lon.isFinite, sp.t.isFinite,
              abs(sp.lat) <= 90, abs(sp.lon) <= 180, sp.ele?.isFinite != false else { return nil }
        let time = Date(timeIntervalSince1970: sp.t)
        guard time >= .distantPast, time <= .distantFuture else { return nil }
        return TrackPoint(coordinate: .init(latitude: sp.lat, longitude: sp.lon),
                          elevation: sp.ele, time: time)
    }

    private enum RecoveryError: Error { case oversizedLine, plaintextAfterMigration }

    // Bound the unfinished record, not the duration of the trip. A truncated
    // final sealed record is handled like any other unreadable sealed record.
    static func readLines(_ file: FileHandle, _ consume: (String) throws -> Void) throws -> Data {
        defer { try? file.close() }
        var digest = SHA256()
        var pending = Data()
        while let chunk = try file.read(upToCount: Self.maxLineBytes), !chunk.isEmpty {
            digest.update(data: chunk)
            var start = chunk.startIndex
            while start < chunk.endIndex {
                let end = chunk[start...].firstIndex(of: 0x0A) ?? chunk.endIndex
                guard pending.count + end - start <= Self.maxLineBytes else { throw RecoveryError.oversizedLine }
                pending.append(chunk[start..<end])
                if end == chunk.endIndex { break }
                if pending.last == 0x0D { pending.removeLast() }
                if !pending.isEmpty { try consume(String(decoding: pending, as: UTF8.self)) }
                pending.removeAll(keepingCapacity: true)
                start = end + 1
            }
        }
        if !pending.isEmpty { try consume(String(decoding: pending, as: UTF8.self)) }
        return Data(digest.finalize())
    }

    /// The reader owns all intermediate state. It cannot expose a partial
    /// migration, a stale permission, or a background mutation to SwiftUI.
    private struct Recovery {
        var hasSavedTrack = false
        var blocked = false
        var requiresUnlock = false
        var persistMessage: LocalizedMessage?
        var points: [TrackPoint] = []
        var receipt: SavedTrackStore.Receipt?
        var accessKey: Data?

        mutating func unavailable(_ error: Error) {
            requiresUnlock = true
            persistMessage = Messages.trackRecoveryUnavailableMessage("").withArgument(0, error.displayMessage)
        }
    }

    private func recover() {
        applyRecovery(readRecovery())
    }

    private func applyRecovery(_ result: Recovery) {
        clearTrack()
        hasSavedTrack = result.hasSavedTrack
        if let key = result.accessKey, (try? SafeStore.keyProvider()) != key {
            requiresUnlock = true
            persistMessage = Messages.trackLockedMessage("").withArgument(0, DataKey.LockedError().displayMessage)
            return
        }
        blocked = result.blocked
        requiresUnlock = result.requiresUnlock
        persistMessage = result.persistMessage
        receipt = result.receipt
        currentTrack = result.receipt?.track
        if !result.points.isEmpty { showRecovered(result.points) }
    }

    private func readRecovery() -> Recovery {
        var result = Recovery()
        readRecovery(into: &result)
        return result
    }

    private func readRecovery(into result: inout Recovery) {
        let attrs: [FileAttributeKey: Any]
        do {
            attrs = try attributeReader(fileURL.path)
        } catch {
            if Self.isNoSuchFile(error) {
                result.requiresUnlock = false
                do {
                    guard try store.hasCurrentReceipt() else { return }
                    try store.verifyCommittedArchive(key: SafeStore.keyProvider())
                } catch is DataKey.LockedError {
                    result.unavailable(DataKey.LockedError())
                } catch {
                    result.hasSavedTrack = true
                    result.blocked = true
                    result.persistMessage = Messages.trackIntegrityFailedMessage()
                }
                return
            }
            result.unavailable(error)
            return
        }
        guard let size = attrs[.size] as? NSNumber, size.int64Value >= 0,
              attrs[.type] == nil || attrs[.type] as? FileAttributeType == .typeRegular else {
            result.unavailable(CocoaError(.fileReadUnknown))
            return
        }
        result.hasSavedTrack = size.int64Value > 0
        result.blocked = result.hasSavedTrack
        guard result.hasSavedTrack else {
            result.requiresUnlock = false
            do {
                // A receipt paired with an empty log indicates truncation,
                // not a session that stopped before the first fix.
                if try store.hasCurrentReceipt() {
                    result.hasSavedTrack = true
                    result.blocked = true
                    result.persistMessage = Messages.trackIntegrityFailedMessage()
                }
            } catch {
                result.unavailable(error)
            }
            return
        }
        let key: Data
        do {
            key = try SafeStore.keyProvider()
        } catch {
            // Locked. The log is intact, we just can't read it yet. Say nothing
            // about "no track" because we genuinely don't know.
            result.persistMessage = Messages.trackLockedMessage("").withArgument(0, error.displayMessage)
            result.requiresUnlock = true
            return
        }
        result.accessKey = key

        let decoder = JSONDecoder()
        let legacyMarker = FileManager.default.fileExists(atPath: legacyMarkerURL.path)
        if legacyMarker {
            do {
                try markSealedPolicy(policyID, key)
            } catch {
                result.unavailable(error)
                return
            }
        }
        let sealedOnly: Bool
        do {
            sealedOnly = try requiresSealedPolicy(policyID, key)
        } catch {
            result.unavailable(error)
            return
        }
        var sawLegacyLine = false
        var invalidLegacyLine = false
        var restored: [TrackPoint] = []
        var digest: Data
        do {
            digest = try Self.readLines(openRecording(fileURL)) { line in
                let sealed = SealedEnvelope.isSealedLine(line)
                if !sealed {
                    guard !sealedOnly else { throw RecoveryError.plaintextAfterMigration }
                    sawLegacyLine = true
                }
                let json = sealed ? SealedEnvelope.openLine(key: key, line: line, label: Self.label) : Data(line.utf8)
                guard let json, let point = Self.decodePoint(json, using: decoder) else {
                    if sealed { result.persistMessage = Messages.trackLineRecoveryFailedMessage() }
                    else { invalidLegacyLine = true }
                    return
                }
                restored.append(point)
            }
        } catch RecoveryError.plaintextAfterMigration {
            result.persistMessage = Messages.trackIntegrityFailedMessage()
            return
        } catch RecoveryError.oversizedLine {
            result.persistMessage = Messages.trackTooLargeMessage()
            return
        } catch {
            if Self.isNoSuchFile(error) {
                result.hasSavedTrack = false
            } else {
                result.unavailable(error)
            }
            return
        }
        if sawLegacyLine {
            if invalidLegacyLine || result.persistMessage != nil {
                result.persistMessage = Messages.trackLegacyLineInvalidMessage()
                return
            } else {
                guard let migrated = reseal(restored, key: key, result: &result) else { return }
                digest = migrated
            }
        } else {
            do {
                // Existing ciphertext from a build predating the authenticated
                // policy is not observable until the durable downgrade fence
                // exists. A policy-store failure leaves the log untouched and
                // retryable instead of silently accepting later plaintext.
                try markSealedPolicy(policyID, key)
            } catch {
                result.unavailable(error)
                return
            }
            if legacyMarker { try? FileManager.default.removeItem(at: legacyMarkerURL) }
        }
        if restored.isEmpty && result.persistMessage == nil {
            result.persistMessage = Messages.trackLineRecoveryFailedMessage()
        }
        // A valid prefix is useful on the map, but never certify a partial
        // log as a complete outing or clear the block by dismissing an alert.
        guard !restored.isEmpty else { return }
        if result.persistMessage != nil {
            result.points = restored
            return
        }
        do {
            let verified: SavedTrackStore.Receipt
            if let previous = try store.currentReceipt(key: key) {
                guard previous.digest == digest, previous.track.pointCount == restored.count else {
                    throw SafeStore.SealError()
                }
                verified = previous
            } else {
                guard let recoveredTrack = SavedTrack(recovering: restored) else { return }
                verified = SavedTrackStore.Receipt(track: recoveredTrack, digest: digest)
                try store.saveReceipt(verified, key: key)
            }
            result.receipt = verified
            result.blocked = false
            result.points = restored
        } catch {
            result.persistMessage = Messages.trackIntegrityFailedMessage()
        }
    }

    private func showRecovered(_ restored: [TrackPoint]) {
        points = restored
        recovered = true
        trailChanges.send(.reset)
    }

    /// Rewrite a plaintext log from an older build with every line sealed. Goes
    /// via atomic write so a crash halfway can't leave us half a track.
    private func reseal(_ points: [TrackPoint], key: Data, result: inout Recovery) -> Data? {
        do {
            var out = Data()
            for point in points {
                out.append(try Self.sealedLine(point, key: key))
            }
            // Fence first. If the subsequent atomic replacement fails, the
            // intact plaintext is deliberately no longer accepted on relaunch.
            try markSealedPolicy(policyID, key)
            try out.write(to: fileURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            if FileManager.default.fileExists(atPath: legacyMarkerURL.path) {
                try? FileManager.default.removeItem(at: legacyMarkerURL)
            }
            return Data(SHA256.hash(data: out))
        } catch {
            result.requiresUnlock = true
            result.persistMessage = Messages.trackReencryptFailedMessage("").withArgument(0, error.displayMessage)
            return nil
        }
    }

    func retrySavedTrack() {
        guard transition == .idle, hasSavedTrack, blocked, !isRecording, !requiresUnlock else { return }
        persistMessage = nil
        recover()
    }

    func retryRecoveryAfterUnlock() {
        guard requiresUnlock, transition == .idle else { return }
        persistError = nil
        recover()
    }

    static func isNoSuchFile(_ error: Error) -> Bool {
        var pending = [error as NSError]
        var visited = Set<ObjectIdentifier>()

        while let nsError = pending.popLast() {
            guard visited.insert(ObjectIdentifier(nsError)).inserted else { continue }

            if nsError.domain == NSCocoaErrorDomain,
               (nsError.code == NSFileNoSuchFileError
                || nsError.code == CocoaError.Code.fileReadNoSuchFile.rawValue) {
                return true
            }
            if nsError.domain == NSPOSIXErrorDomain,
               nsError.code == POSIXError.Code.ENOENT.rawValue {
                return true
            }
            if let underlying = nsError.userInfo[NSUnderlyingErrorKey] as? NSError {
                pending.append(underlying)
            }
        }
        return false
    }

    private var legacyMarkerURL: URL { fileURL.appendingPathExtension("sealed-only") }
    private var policyID: String { "track:\(fileURL.standardizedFileURL.path):\(Self.label)" }
}
