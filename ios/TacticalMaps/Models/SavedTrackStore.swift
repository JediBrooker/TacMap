import Foundation
import CoreLocation
import CryptoKit

/// Only the summary is kept in the library. The encrypted coordinates are
/// opened on demand for the selected GPX export.
struct SavedTrack: Identifiable, Codable, Equatable {
    enum Status: String, Codable { case recording, saved, recovered }

    let id: UUID
    let date: Date
    let duration: TimeInterval
    let distanceMetres: Double
    let pointCount: Int
    var status: Status

    init(appending point: TrackPoint, to previous: SavedTrack?, distance: Double) {
        id = previous?.id ?? UUID()
        date = previous?.date ?? point.time
        duration = max(0, point.time.timeIntervalSince(date))
        distanceMetres = (previous?.distanceMetres ?? 0) + distance
        pointCount = (previous?.pointCount ?? 0) + 1
        status = .recording
    }

    init?(recovering points: [TrackPoint]) {
        guard let first = points.first, let last = points.last else { return nil }
        self.id = UUID()
        self.date = first.time
        self.duration = max(0, last.time.timeIntervalSince(first.time))
        self.pointCount = points.count
        self.status = .recovered
        self.distanceMetres = zip(points, points.dropFirst()).reduce(0) {
            $0 + $1.0.distance(to: $1.1)
        }
    }
}

extension TrackPoint {
    func distance(to next: TrackPoint) -> Double {
        CLLocation(latitude: coordinate.latitude, longitude: coordinate.longitude)
            .distance(from: CLLocation(latitude: next.coordinate.latitude, longitude: next.coordinate.longitude))
    }
}

/// The current log stays at its legacy URL until another outing starts. A
/// sealed receipt binds the summary, completion status, and UUID to the exact
/// sealed bytes. Missing receipts on old or interrupted logs mean "recovered".
struct SavedTrackStore {
    struct Receipt: Codable, Equatable {
        let track: SavedTrack
        let digest: Data
    }

    /// An archive entry that wont open. Just enough for a row with a delete on it.
    struct Unreadable: Identifiable, Equatable {
        /// the log file it is (or was) about, <uuid>.ndjson
        let name: String
        let modified: Date?
        var id: String { name }
    }

    struct Library {
        var tracks: [SavedTrack] = []
        var unreadable: [Unreadable] = []
        /// The folder itself couldnt be listed, so this says nothing about whats in it.
        var failed = false
        var hasUnreadableTracks: Bool { failed || !unreadable.isEmpty }
    }

    let currentURL: URL
    private let manager = FileManager.default
    private var directory: URL {
        currentURL.deletingLastPathComponent().appendingPathComponent("saved", isDirectory: true)
    }
    private static let receiptLabel = "tracks/recording.ndjson.summary"
    // One lock for the saved folder. The library runs off the main thread, and an archive
    // or delete thats half way through looks just like the leftovers it reports.
    private static let folderLock = NSLock()

    private func archivedURL(_ id: UUID) -> URL {
        directory.appendingPathComponent(id.uuidString).appendingPathExtension("ndjson")
    }

    static func archiveName(_ track: SavedTrack) -> String { track.id.uuidString + ".ndjson" }

    private func verifyDirectory() throws {
        let attributes = try manager.attributesOfItem(atPath: directory.path)
        guard attributes[.type] as? FileAttributeType == .typeDirectory else { throw SafeStore.SealError() }
    }

    private func regularFileSize(_ url: URL) throws -> Int {
        let attributes = try manager.attributesOfItem(atPath: url.path)
        guard attributes[.type] as? FileAttributeType == .typeRegular,
              let size = attributes[.size] as? NSNumber, size.intValue > 0 else { throw SafeStore.SealError() }
        return size.intValue
    }

    private func receipt(for url: URL, key: Data) throws -> Receipt {
        let file = url.appendingPathExtension("summary")
        guard try regularFileSize(file) <= 4096,
              let bytes = SealedEnvelope.openFile(key: key, blob: try Data(contentsOf: file), label: Self.receiptLabel)
        else { throw SafeStore.SealError() }
        return try JSONDecoder().decode(Receipt.self, from: bytes)
    }

    func currentReceipt(key: Data) throws -> Receipt? {
        do {
            return try receipt(for: currentURL, key: key)
        } catch where TrackRecorder.isNoSuchFile(error) {
            return nil
        }
    }

    func saveReceipt(_ receipt: Receipt, key: Data) throws {
        let data = try SealedEnvelope.sealFile(key: key, plaintext: JSONEncoder().encode(receipt),
                                               label: Self.receiptLabel)
        let url = currentURL.appendingPathExtension("summary")
        try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        let file = try FileHandle(forWritingTo: url)
        defer { try? file.close() }
        try file.synchronize()
    }

    func clearCurrentReceipt() throws {
        do {
            let file = currentURL.appendingPathExtension("summary")
            guard try manager.attributesOfItem(atPath: file.path)[.type] as? FileAttributeType == .typeRegular
            else { throw SafeStore.SealError() }
            try manager.removeItem(at: file)
        } catch where TrackRecorder.isNoSuchFile(error) {}
    }

    func hasCurrentReceipt() throws -> Bool {
        do {
            _ = try manager.attributesOfItem(atPath: currentURL.appendingPathExtension("summary").path)
            return true
        } catch where TrackRecorder.isNoSuchFile(error) {
            return false
        }
    }

    private func digest(of url: URL) throws -> Data {
        _ = try regularFileSize(url)
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        var digest = SHA256()
        while let bytes = try file.read(upToCount: 256 * 1024), !bytes.isEmpty {
            try Task.checkCancellation()
            digest.update(data: bytes)
        }
        return Data(digest.finalize())
    }

    private func validate(_ url: URL, receipt: Receipt) throws {
        guard try digest(of: url) == receipt.digest else { throw SafeStore.SealError() }
    }

    func validateCurrent(_ expected: Receipt, key: Data) throws {
        guard try currentReceipt(key: key) == expected else { throw SafeStore.SealError() }
        try validate(currentURL, receipt: expected)
    }

    /// The current log is still byte for byte what this receipt certified. The caller holds
    /// the receipt already, so nothing is read back from the summary on disk (which may
    /// never have been written, see TrackRecorder.receiptOnDisk).
    func verifyCurrent(_ held: Receipt) throws {
        try validate(currentURL, receipt: held)
    }

    /// Same for a log that never got a receipt: still the bytes the user was shown?
    func verifyCurrent(digest shown: Data) throws {
        guard try digest(of: currentURL) == shown else { throw SafeStore.SealError() }
    }

    /// After a crash the prior rename may have succeeded before we could
    /// remove the original receipt. Only a verified archive explains that gap.
    func verifyCommittedArchive(key: Data) throws {
        guard let expected = try currentReceipt(key: key) else { return }
        try verifyDirectory()
        let archived = archivedURL(expected.track.id)
        guard try receipt(for: archived, key: key) == expected else { throw SafeStore.SealError() }
        try validate(archived, receipt: expected)
    }

    /// Prepare metadata first, then rename the sealed log on the same volume.
    /// The log's location is the commit point. A failed move leaves the live
    /// file in place. A crash after the move leaves a complete archive.
    func archive(_ expected: Receipt, key: Data) throws {
        try validateCurrent(expected, key: key)
        try Self.folderLock.withLock {
            try manager.createDirectory(at: directory, withIntermediateDirectories: true)
            try verifyDirectory()
            let destination = archivedURL(expected.track.id)
            let summary = destination.appendingPathExtension("summary")
            do {
                try manager.copyItem(at: currentURL.appendingPathExtension("summary"), to: summary)
            } catch CocoaError.fileWriteFileExists {
                // A prior attempt may have stopped between the copy and rename.
                guard try receipt(for: destination, key: key) == expected else { throw SafeStore.SealError() }
            }
            try manager.moveItem(at: currentURL, to: destination)
        }
    }

    /// Lists from the sealed summaries alone. Hashing every log in here made opening Saved
    /// Tracks (and the readiness sheet) cost as much as the users whole history, so the
    /// digest gets checked when a track is actually exported or removed instead.
    /// suspect = file names that already failed that check.
    ///
    /// Anything that wont open is kept and reported as its own entry, including a summary
    /// whose log has gone missing. The one thing that does get tidied is a delete the user
    /// already confirmed that died half way.
    func library(key: Data, suspect: Set<String> = []) throws -> Library {
        try Self.folderLock.withLock {
            do {
                try verifyDirectory()
            } catch where TrackRecorder.isNoSuchFile(error) {
                return Library()
            }
            finishRemovals()
            let files = try manager.contentsOfDirectory(at: directory,
                                                        includingPropertiesForKeys: [.contentModificationDateKey])
            let names = Set(files.map(\.lastPathComponent))
            // an archive that got as far as copying its summary: the log is still the
            // current one and the next start finishes the move. not worth a warning
            let inFlight = try? Data(contentsOf: currentURL.appendingPathExtension("summary"))
            var result = Library()
            for file in files {
                try Task.checkCancellation()
                let modified = (try? file.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate
                if file.pathExtension == "summary" {
                    let log = file.deletingPathExtension().lastPathComponent
                    if !names.contains(log), inFlight == nil || (try? Data(contentsOf: file)) != inFlight {
                        result.unreadable.append(Unreadable(name: log, modified: modified))
                    }
                    continue
                }
                guard file.pathExtension == "ndjson" else { continue }
                do {
                    guard !suspect.contains(file.lastPathComponent) else { throw SafeStore.SealError() }
                    _ = try regularFileSize(file)
                    let sealed = try receipt(for: file, key: key)
                    guard file.lastPathComponent == archivedURL(sealed.track.id).lastPathComponent else {
                        throw SafeStore.SealError()
                    }
                    result.tracks.append(sealed.track)
                } catch {
                    result.unreadable.append(Unreadable(name: file.lastPathComponent, modified: modified))
                }
            }
            result.tracks.sort { $0.date > $1.date }
            result.unreadable.sort { ($0.modified ?? .distantPast) > ($1.modified ?? .distantPast) }
            return result
        }
    }

    // Caller holds the lock. A .removing marker is a delete the user already confirmed
    // (see remove), so whatever is left of that outing goes.
    private func finishRemovals() {
        guard let files = try? manager.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil) else { return }
        for marker in files where marker.pathExtension == "removing" {
            let log = marker.deletingPathExtension()
            if (try? regularFileSize(log)) != nil { try? manager.removeItem(at: log) }
            try? manager.removeItem(at: marker)
        }
    }

    /// Keep archive scans and GPX serialisation off the UI executor. Never
    /// borrow the recording writer's key for reading or sharing a track.
    func loadLibrary(suspect: Set<String> = []) async throws -> Library {
        let key = try SafeStore.keyProvider()
        let result = try library(key: key, suspect: suspect)
        guard try SafeStore.keyProvider() == key else { throw DataKey.LockedError() }
        return result
    }

    /// current = the fixes of the log thats still at the recording path, nil for an
    /// archived outing. held = the receipt the recorder already has for it, so a summary
    /// that never got written doesnt block the export. salvaged = that log only partly
    /// read: there is no receipt to hold it to, and each fix passed its own tag check.
    func exportGPX(_ track: SavedTrack, current: [TrackPoint]?, held: Receipt? = nil,
                   salvaged: Bool = false, name: String) async throws -> URL {
        let key = try SafeStore.keyProvider()
        let points: [TrackPoint]
        if let current {
            // Compare at the precision of the original Unix-time log. Codable
            // Date preserves more fractional seconds than a current Unix Double.
            guard current.count == track.pointCount,
                  current.first?.time.timeIntervalSince1970 == track.date.timeIntervalSince1970 else {
                throw SafeStore.SealError()
            }
            if track.status != .recording, !salvaged {
                guard let receipt = try held ?? currentReceipt(key: key), receipt.track == track else {
                    throw SafeStore.SealError()
                }
                try validate(currentURL, receipt: receipt)
            }
            points = current
        } else {
            points = try archivedPoints(for: track, key: key)
        }
        try Task.checkCancellation()
        // decoding a long outing takes a moment. if the mission locked meanwhile, stop here,
        // before any of it exists as plaintext on disk
        guard try SafeStore.keyProvider() == key else { throw DataKey.LockedError() }
        let file = try GPXExporter.exportToFile(points: points, name: name, timestamp: Int(Date().timeIntervalSince1970))
        do {
            try Task.checkCancellation()
            guard try SafeStore.keyProvider() == key else { throw DataKey.LockedError() }
            return file
        } catch {
            ExportFileSecurity.remove(file)
            throw error
        }
    }

    func archivedPoints(for track: SavedTrack, key: Data) throws -> [TrackPoint] {
        try verifyDirectory()
        let url = archivedURL(track.id)
        let sealed = try receipt(for: url, key: key)
        guard sealed.track == track else { throw SafeStore.SealError() }
        _ = try regularFileSize(url)
        var points: [TrackPoint] = []
        let decoder = JSONDecoder()
        let digest = try TrackRecorder.readLines(try FileHandle(forReadingFrom: url)) { line in
            guard let json = SealedEnvelope.openLine(key: key, line: line, label: TrackRecorder.label),
                  let point = TrackRecorder.decodePoint(json, using: decoder) else { throw SafeStore.SealError() }
            points.append(point)
        }
        guard digest == sealed.digest, points.count == track.pointCount else { throw SafeStore.SealError() }
        return points
    }

    /// Does this archived outing still open and match the digest in its summary?
    func isIntact(_ track: SavedTrack, key: Data) -> Bool {
        do {
            try verifyDirectory()
            let url = archivedURL(track.id)
            let sealed = try receipt(for: url, key: key)
            guard sealed.track == track else { return false }
            try validate(url, receipt: sealed)
            return true
        } catch is CancellationError {
            // the check got cancelled half way (sheet closed). thats "dont know", and
            // dont know must not put a good outing in the unreadable rows
            return true
        } catch {
            return false
        }
    }

    func isIntactArchive(_ track: SavedTrack) async -> Bool {
        guard let key = try? SafeStore.keyProvider() else { return true }
        return isIntact(track, key: key)
    }

    func remove(_ track: SavedTrack, key: Data) throws {
        try Self.folderLock.withLock {
            try verifyDirectory()
            let url = archivedURL(track.id)
            let sealed = try receipt(for: url, key: key)
            guard sealed.track == track else { throw SafeStore.SealError() }
            try validate(url, receipt: sealed)
            // Renaming the summary is the point of no return. If we die after it, the next
            // listing finishes the delete instead of showing half an outing (finishRemovals).
            let marker = url.appendingPathExtension("removing")
            try? manager.removeItem(at: marker)
            try manager.moveItem(at: url.appendingPathExtension("summary"), to: marker)
            try manager.removeItem(at: url)
            try manager.removeItem(at: marker)
        }
    }

    func removeArchive(_ track: SavedTrack) async throws {
        try remove(track, key: SafeStore.keyProvider())
    }

    /// Bin an archive entry the user was told is unreadable. There is no receipt to hold it
    /// to, so the file name is the identity. Leaves it alone and returns false if it reads
    /// fine after all, a flaky listing must not talk anyone into deleting a good track.
    @discardableResult
    func removeUnreadable(_ name: String, key: Data) throws -> Bool {
        try Self.folderLock.withLock {
            try verifyDirectory()
            guard name.hasSuffix(".ndjson"), !name.hasPrefix("."),
                  (name as NSString).lastPathComponent == name else { throw SafeStore.SealError() }
            let url = directory.appendingPathComponent(name)
            if let sealed = try? receipt(for: url, key: key), (try? validate(url, receipt: sealed)) != nil,
               name == archivedURL(sealed.track.id).lastPathComponent {
                return false
            }
            do {
                // never a folder. attributesOfItem doesnt follow a link, and removeItem
                // takes the link itself, not whatever it points at
                let type = try manager.attributesOfItem(atPath: url.path)[.type] as? FileAttributeType
                guard type != .typeDirectory else { throw SafeStore.SealError() }
                try manager.removeItem(at: url)
            } catch where TrackRecorder.isNoSuchFile(error) {}
            for leftover in ["summary", "removing"] {
                do {
                    try manager.removeItem(at: url.appendingPathExtension(leftover))
                } catch where TrackRecorder.isNoSuchFile(error) {}
            }
            return true
        }
    }

    func removeUnreadableArchive(_ name: String) async throws -> Bool {
        try removeUnreadable(name, key: SafeStore.keyProvider())
    }
}
