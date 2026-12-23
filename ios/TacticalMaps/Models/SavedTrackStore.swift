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

    struct Library {
        var tracks: [SavedTrack] = []
        var hasUnreadableTracks = false
    }

    let currentURL: URL
    private let manager = FileManager.default
    private var directory: URL {
        currentURL.deletingLastPathComponent().appendingPathComponent("saved", isDirectory: true)
    }
    private static let receiptLabel = "tracks/recording.ndjson.summary"

    private func archivedURL(_ id: UUID) -> URL {
        directory.appendingPathComponent(id.uuidString).appendingPathExtension("ndjson")
    }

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

    private func validate(_ url: URL, receipt: Receipt) throws {
        _ = try regularFileSize(url)
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        var digest = SHA256()
        while let bytes = try file.read(upToCount: 256 * 1024), !bytes.isEmpty {
            try Task.checkCancellation()
            digest.update(data: bytes)
        }
        guard Data(digest.finalize()) == receipt.digest else { throw SafeStore.SealError() }
    }

    func validateCurrent(_ expected: Receipt, key: Data) throws {
        guard try currentReceipt(key: key) == expected else { throw SafeStore.SealError() }
        try validate(currentURL, receipt: expected)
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

    func library(key: Data) throws -> Library {
        do {
            try verifyDirectory()
        } catch where TrackRecorder.isNoSuchFile(error) {
            return Library()
        }
        let files = try manager.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
        let names = Set(files.map(\.lastPathComponent))
        var result = Library()
        for file in files {
            try Task.checkCancellation()
            if file.pathExtension == "summary" {
                if !names.contains(file.deletingPathExtension().lastPathComponent) {
                    result.hasUnreadableTracks = true
                }
                continue
            }
            guard file.pathExtension == "ndjson" else { continue }
            do {
                let sealed = try receipt(for: file, key: key)
                guard file.lastPathComponent == archivedURL(sealed.track.id).lastPathComponent else {
                    throw SafeStore.SealError()
                }
                try validate(file, receipt: sealed)
                result.tracks.append(sealed.track)
            } catch {
                result.hasUnreadableTracks = true
            }
        }
        result.tracks.sort { $0.date > $1.date }
        return result
    }

    /// Keep archive scans and GPX serialisation off the UI executor. Never
    /// borrow the recording writer's key for reading or sharing a track.
    func loadLibrary() async throws -> Library {
        let key = try SafeStore.keyProvider()
        let result = try library(key: key)
        guard try SafeStore.keyProvider() == key else { throw DataKey.LockedError() }
        return result
    }

    func exportGPX(_ track: SavedTrack, current: [TrackPoint]?, name: String) async throws -> URL {
        let key = try SafeStore.keyProvider()
        let points: [TrackPoint]
        if let current {
            // Compare at the precision of the original Unix-time log. Codable
            // Date preserves more fractional seconds than a current Unix Double.
            guard current.count == track.pointCount,
                  current.first?.time.timeIntervalSince1970 == track.date.timeIntervalSince1970 else {
                throw SafeStore.SealError()
            }
            if track.status != .recording {
                guard let receipt = try currentReceipt(key: key), receipt.track == track else {
                    throw SafeStore.SealError()
                }
                try validate(currentURL, receipt: receipt)
            }
            points = current
        } else {
            points = try archivedPoints(for: track, key: key)
        }
        try Task.checkCancellation()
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

    func remove(_ track: SavedTrack, key: Data) throws {
        try verifyDirectory()
        let url = archivedURL(track.id)
        let sealed = try receipt(for: url, key: key)
        guard sealed.track == track else { throw SafeStore.SealError() }
        try validate(url, receipt: sealed)
        try manager.removeItem(at: url)
        try manager.removeItem(at: url.appendingPathExtension("summary"))
    }

    func removeArchive(_ track: SavedTrack) async throws {
        try remove(track, key: SafeStore.keyProvider())
    }
}
