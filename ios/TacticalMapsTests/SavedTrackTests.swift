import CoreLocation
import Combine
import XCTest
@testable import TacticalMaps

final class SavedTrackTests: XCTestCase {
    private let key = Data(repeating: 0x53, count: 32)
    private let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    private var log: URL { folder.appendingPathComponent("recording.ndjson") }

    override func setUp() {
        super.setUp()
        SafeStore.keyProvider = { [key] in key }
        SealedMigrationPolicy.resetForTests(key: key)
    }

    override func tearDown() {
        SafeStore.keyProvider = { try DataKey.key() }
        SealedMigrationPolicy.resetForTests(key: key)
        try? FileManager.default.removeItem(at: folder)
        super.tearDown()
    }

    private func fix(_ lon: Double, at time: Date = Date()) -> CLLocation {
        CLLocation(coordinate: .init(latitude: 0, longitude: lon), altitude: 42,
                   horizontalAccuracy: 5, verticalAccuracy: 3, timestamp: time)
    }

    @MainActor func testSecondStartPreservesFirstOutingAndIsolatesPendingCallbacks() async throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        let start = Date()
        recorder.ingest(fix(10, at: start))
        recorder.ingest(fix(10.001, at: start.addingTimeInterval(2)))
        recorder.stop()
        let original = try Data(contentsOf: log)
        XCTAssertEqual(recorder.points.count, 2)

        guard recorder.start() else { return XCTFail("A stopped outing must not block a fresh recording") }
        XCTAssertTrue(recorder.points.isEmpty)
        recorder.ingest(fix(20))
        recorder.stop()
        await Task.yield()
        XCTAssertEqual(recorder.points.map(\.coordinate.longitude), [20])
        XCTAssertEqual(TrackRecorder(fileURL: log).points.map(\.coordinate.longitude), [20])
        let entries = try XCTUnwrap(FileManager.default.enumerator(at: folder, includingPropertiesForKeys: nil))
        let preserved = entries.compactMap { $0 as? URL }.filter { (try? Data(contentsOf: $0)) == original }
        XCTAssertEqual(preserved.count, 1, "The complete sealed log must survive without being rewritten")
    }

    @MainActor func testLiveFixDoesNotPublishWithinTheMainThreadLocationCallback() throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        recorder.ingest(fix(10))
        XCTAssertTrue(recorder.points.isEmpty, "Enqueue the write, return to the map, then publish on durable completion")
        recorder.stop()
        XCTAssertEqual(recorder.points.count, 1)
        XCTAssertEqual(TrackRecorder(fileURL: log).points.count, 1)
    }

    @MainActor func testArchiveRestoresStatusAndExportsOnlyTheSelectedOuting() async throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        let start = Date()
        recorder.ingest(fix(10, at: start))
        recorder.ingest(fix(10.001, at: start.addingTimeInterval(2)))
        recorder.stop()
        let first = try XCTUnwrap(recorder.currentTrack)
        XCTAssertEqual(first.status, .saved)
        XCTAssertEqual(first.pointCount, 2)
        XCTAssertEqual(first.date, start)
        XCTAssertEqual(first.duration, 2, accuracy: 0.001)
        XCTAssertEqual(first.distanceMetres, 111.32, accuracy: 0.5)
        let reopened = TrackRecorder(fileURL: log)
        XCTAssertEqual(reopened.currentTrack, first)
        XCTAssertTrue(reopened.start())
        reopened.ingest(fix(20))
        reopened.stop()
        let relaunch = TrackRecorder(fileURL: log)
        let archived = try relaunch.store.library(key: key)
        XCTAssertEqual(archived.tracks, [first])
        XCTAssertFalse(archived.hasUnreadableTracks)
        let export = try await relaunch.store.exportGPX(first, current: nil, name: "Prior outing")
        defer { ExportFileSecurity.remove(export) }
        let gpx = try String(contentsOf: export, encoding: .utf8)
        XCTAssertTrue(gpx.contains("lon=\"10.001\""))
        XCTAssertFalse(gpx.contains("lon=\"20.0\""))
        XCTAssertEqual(relaunch.points.map(\.coordinate.longitude), [20])
        XCTAssertThrowsError(try relaunch.store.remove(first, key: Data(repeating: 0, count: 32)))
        try relaunch.store.remove(first, key: key)
        XCTAssertTrue(try relaunch.store.library(key: key).tracks.isEmpty)
        XCTAssertEqual(TrackRecorder(fileURL: log).points.map(\.coordinate.longitude), [20])
    }

    @MainActor func testLegacyRecoverySurvivesArchivingAndNeverLeavesPlaintextMetadata() throws {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let plaintext = Data("{\"lat\":-33.86,\"lon\":151.21,\"t\":1700000000}\n".utf8)
        try plaintext.write(to: log)
        let recorder = TrackRecorder(fileURL: log)
        let track = try XCTUnwrap(recorder.currentTrack)
        XCTAssertEqual(track.status, .recovered)
        XCTAssertEqual(track.duration, 0)
        XCTAssertEqual(track.distanceMetres, 0)
        XCTAssertTrue(recorder.start())
        recorder.stop()
        let archive = try recorder.store.library(key: key)
        XCTAssertEqual(archive.tracks, [track])
        let entries = try XCTUnwrap(FileManager.default.enumerator(at: folder, includingPropertiesForKeys: nil))
        for case let url as URL in entries where url.pathExtension == "summary" || url.pathExtension == "ndjson" {
            let bytes = try Data(contentsOf: url)
            if bytes.isEmpty { continue }
            XCTAssertTrue(SealedEnvelope.isSealedFile(bytes) || bytes.starts(with: Data("v1:".utf8)))
            XCTAssertNil(bytes.range(of: Data("151.21".utf8)))
        }
        XCTAssertEqual(try recorder.store.archivedPoints(for: track, key: key).first?.coordinate.latitude, -33.86)
    }

    @MainActor func testDamagedCurrentTrackCannotBeArchivedEvenAfterDismissingTheAlert() throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        recorder.ingest(fix(10))
        recorder.stop()
        let complete = try Data(contentsOf: log)
        // A torn tail still has one fix that opens, and that is worth exporting. An emptied
        // log has nothing. Neither one is ever archived or recorded over.
        for (damaged, salvageable) in [(complete + Data("v1:truncated".utf8), true), (Data(), false)] {
            try damaged.write(to: log)
            let reopened = TrackRecorder(fileURL: log)
            reopened.persistError = nil
            XCTAssertFalse(reopened.canStartRecording)
            XCTAssertTrue(reopened.currentTrackBlocked)
            XCTAssertEqual(reopened.canExportTrack, salvageable)
            XCTAssertEqual(reopened.trackIncomplete, salvageable)
            XCTAssertFalse(reopened.start())
            XCTAssertEqual(try Data(contentsOf: log), damaged)
        }
    }

    @MainActor func testAfterStopChangesToLogOrArchiveFolderDoNotLosePriorBytes() throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        recorder.ingest(fix(13))
        recorder.stop()
        let original = try Data(contentsOf: log)
        let changed = original + Data("v1:truncated".utf8)
        try changed.write(to: log)
        XCTAssertFalse(recorder.start())
        XCTAssertEqual(try Data(contentsOf: log), changed)
        try original.write(to: log)
        try Data("not a folder".utf8).write(to: folder.appendingPathComponent("saved"))
        let restored = TrackRecorder(fileURL: log)
        XCTAssertFalse(restored.start())
        XCTAssertEqual(try Data(contentsOf: log), original)
        XCTAssertEqual(restored.points.count, 1)
    }

    @MainActor func testCorruptArchiveIsPreservedAndDoesNotHideOtherTracks() throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        recorder.ingest(fix(10))
        recorder.stop()
        let first = try XCTUnwrap(recorder.currentTrack)
        XCTAssertTrue(recorder.start())
        recorder.ingest(fix(20))
        recorder.stop()
        let second = try XCTUnwrap(recorder.currentTrack)
        XCTAssertTrue(recorder.start())
        recorder.stop()
        let saved = folder.appendingPathComponent("saved").appendingPathComponent(first.id.uuidString + ".ndjson")
        let damaged = try Data(contentsOf: saved).dropLast(4)
        try damaged.write(to: saved)
        // The list reads summaries only now, so the damage shows up when the track is used.
        let listed = try recorder.store.library(key: key)
        XCTAssertFalse(listed.hasUnreadableTracks)
        XCTAssertEqual(Set(listed.tracks.map(\.id)), [first.id, second.id])
        XCTAssertThrowsError(try recorder.store.archivedPoints(for: first, key: key))
        XCTAssertThrowsError(try recorder.store.remove(first, key: key))
        XCTAssertEqual(try Data(contentsOf: saved), damaged)
        XCTAssertFalse(recorder.store.isIntact(first, key: key))
        XCTAssertTrue(recorder.store.isIntact(second, key: key))

        // Once its known to be bad it gets its own row, and that row can be deleted.
        let name = SavedTrackStore.archiveName(first)
        let flagged = try recorder.store.library(key: key, suspect: [name])
        XCTAssertTrue(flagged.hasUnreadableTracks)
        XCTAssertEqual(flagged.tracks, [second])
        XCTAssertEqual(flagged.unreadable.map(\.name), [name])
        XCTAssertFalse(try recorder.store.removeUnreadable(SavedTrackStore.archiveName(second), key: key),
                       "A track that reads fine is not what anyone agreed to delete")
        XCTAssertThrowsError(try recorder.store.removeUnreadable("../recording.ndjson", key: key))
        XCTAssertTrue(try recorder.store.removeUnreadable(name, key: key))
        XCTAssertFalse(FileManager.default.fileExists(atPath: saved.path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: saved.appendingPathExtension("summary").path))
        let after = try recorder.store.library(key: key)
        XCTAssertFalse(after.hasUnreadableTracks)
        XCTAssertEqual(after.tracks, [second])
    }

    @MainActor func testGlobalKeyLockDoesNotInvalidateTheLiveWriterOrAllowANewStart() throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        SafeStore.keyProvider = { throw DataKey.LockedError() }
        recorder.ingest(fix(11))
        recorder.stop()
        XCTAssertEqual(recorder.points.count, 1)
        XCTAssertFalse(recorder.hasPendingWrites)
        XCTAssertFalse(recorder.hasScopedRecordingKeyForTesting)
        let original = try Data(contentsOf: log)
        XCTAssertFalse(recorder.start())
        XCTAssertFalse(recorder.discard())
        XCTAssertEqual(try Data(contentsOf: log), original)
        let reopened = TrackRecorder(fileURL: log)
        XCTAssertTrue(reopened.requiresUnlock)
        SafeStore.keyProvider = { [key] in key }
        reopened.retryRecoveryAfterUnlock()
        XCTAssertEqual(reopened.currentTrack?.status, .saved)
        XCTAssertTrue(reopened.start())
        reopened.stop()
    }

    @MainActor func testLockedStoreDoesNotExportAnInMemorySnapshot() async throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        recorder.ingest(fix(10))
        recorder.stop()
        let track = try XCTUnwrap(recorder.currentTrack)
        SafeStore.keyProvider = { throw DataKey.LockedError() }
        do {
            let file = try await recorder.store.exportGPX(track, current: recorder.points, name: "Locked")
            ExportFileSecurity.remove(file)
            XCTFail("A locked mission must not be exported")
        } catch is DataKey.LockedError {}
    }

    @MainActor func testAsyncCoordinatorDrainsBeforeRestartAndPublishesOnlyAfterDurablePreparation() async throws {
        let recorder = TrackRecorder(fileURL: log)
        var background: [Bool] = []
        let coordinator = RecordingCoordinator(
            requestAuthorization: {}, recorder: recorder,
            setBackgroundUpdates: {
                if $0 {
                    XCTAssertTrue(recorder.isRecording)
                    XCTAssertTrue(FileManager.default.fileExists(atPath: self.log.path))
                }
                background.append($0)
            }
        )
        let started = expectation(description: "First log prepared")
        let first = coordinator.$state.filter { $0 == .recording }.prefix(1).sink { _ in started.fulfill() }
        defer { first.cancel() }
        coordinator.start(authorization: .authorizedWhenInUse)
        XCTAssertEqual(coordinator.state, .starting)
        XCTAssertTrue(background.isEmpty)
        await fulfillment(of: [started], timeout: 5)

        let start = Date()
        for i in 0..<50 {
            recorder.ingest(fix(10 + Double(i) / 1_000, at: start.addingTimeInterval(Double(i) / 20)))
        }
        coordinator.stop()
        XCTAssertFalse(recorder.isRecording)
        XCTAssertTrue(recorder.hasPendingWrites)
        XCTAssertFalse(recorder.discard())
        let restarted = expectation(description: "New log prepared only after previous session drains")
        let second = coordinator.$state.filter { $0 == .recording }.prefix(1).sink { _ in restarted.fulfill() }
        defer { second.cancel() }
        coordinator.start(authorization: .authorizedWhenInUse)
        XCTAssertEqual(coordinator.state, .starting)
        XCTAssertEqual(background, [true, false])
        await fulfillment(of: [restarted], timeout: 5)
        XCTAssertEqual(background, [true, false, true])
        XCTAssertTrue(recorder.points.isEmpty)
        XCTAssertFalse(recorder.hasPendingWrites)
        let library = try await recorder.store.loadLibrary()
        XCTAssertEqual(library.tracks.count, 1)
        let previous = try XCTUnwrap(library.tracks.first)
        XCTAssertEqual(previous.pointCount, 50)
        XCTAssertEqual(previous.status, .saved)
        XCTAssertEqual(try recorder.store.archivedPoints(for: previous, key: key).count, 50)
        recorder.stop()
    }

    @MainActor func testAsyncRevocationWhilePreparingCannotActivateOrEnableBackground() async {
        let recorder = TrackRecorder(fileURL: log)
        var background: [Bool] = []
        let coordinator = RecordingCoordinator(
            requestAuthorization: {}, recorder: recorder,
            setBackgroundUpdates: { background.append($0) }
        )
        coordinator.start(authorization: .authorizedWhenInUse)
        XCTAssertEqual(coordinator.state, .starting)
        let settled = expectation(description: "Cancelled start drains")
        let token = recorder.$hasPendingWrites.dropFirst().filter { !$0 }.prefix(1).sink { _ in settled.fulfill() }
        defer { token.cancel() }
        coordinator.authorizationChanged(.denied)
        await fulfillment(of: [settled], timeout: 5)
        XCTAssertFalse(recorder.isRecording)
        XCTAssertFalse(recorder.hasScopedRecordingKeyForTesting)
        XCTAssertEqual(background, [false])
        guard case .interrupted = coordinator.state else { return XCTFail("Stale completion changed the coordinator") }
    }

    @MainActor func testReadinessReportsUnreadableArchivesWithoutPublishingTheirContents() async throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        recorder.ingest(fix(10))
        recorder.stop()
        XCTAssertTrue(recorder.start())
        recorder.stop()
        let ok = await recorder.hasUnreadableArchives()
        XCTAssertFalse(ok)
        SafeStore.keyProvider = { throw DataKey.LockedError() }
        let locked = await recorder.hasUnreadableArchives()
        XCTAssertTrue(locked)
        SafeStore.keyProvider = { [key] in key }
        let directory = folder.appendingPathComponent("saved")
        let files = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
        let summary = try XCTUnwrap(files.first { $0.pathExtension == "summary" })
        try Data("corrupt".utf8).write(to: summary)
        let corrupt = await recorder.hasUnreadableArchives()
        XCTAssertTrue(corrupt)
        XCTAssertTrue(recorder.points.isEmpty)
    }

    @MainActor func testReopenedCurrentExportSurvivesTimestampRounding() async throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        // The legacy log stores Unix seconds, while Codable Date stores
        // reference-date seconds. The two have different precision.
        let seconds = Date().timeIntervalSinceReferenceDate.rounded(.up).nextUp
        recorder.ingest(fix(10, at: Date(timeIntervalSinceReferenceDate: seconds)))
        recorder.stop()
        let opened = TrackRecorder(fileURL: log)
        let track = try XCTUnwrap(opened.currentTrack)
        let file = try await opened.store.exportGPX(track, current: opened.points, name: "Latest")
        defer { ExportFileSecurity.remove(file) }
        XCTAssertTrue(try String(contentsOf: file, encoding: .utf8).contains("lon=\"10.0\""))
    }

    @MainActor func testDiscardCannotDeleteAReplacementFile() throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        recorder.ingest(fix(11))
        recorder.stop()
        let replacement = Data("Another outing".utf8)
        try replacement.write(to: log, options: .atomic)
        XCTAssertFalse(recorder.discard())
        XCTAssertEqual(try Data(contentsOf: log), replacement)
    }

    @MainActor func testArchiveMissingItsLogIsReportedAndPreservesItsSealedReceipt() async throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        recorder.ingest(fix(11))
        recorder.stop()
        let track = try XCTUnwrap(recorder.currentTrack)
        XCTAssertTrue(recorder.start())
        recorder.stop()
        let saved = folder.appendingPathComponent("saved").appendingPathComponent(track.id.uuidString + ".ndjson")
        try FileManager.default.removeItem(at: saved)
        let library = try await recorder.store.loadLibrary()
        XCTAssertTrue(library.hasUnreadableTracks)
        XCTAssertTrue(library.tracks.isEmpty)
        XCTAssertTrue(FileManager.default.fileExists(atPath: saved.appendingPathExtension("summary").path))
    }

    @MainActor func testReorderedSealedPointsFailTheStoppedTrackReceiptBeforePublication() throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        let start = Date()
        recorder.ingest(fix(10, at: start))
        recorder.ingest(fix(11, at: start.addingTimeInterval(1)))
        recorder.stop()
        let lines = try String(contentsOf: log, encoding: .utf8).split(separator: "\n")
        let reordered = Data((lines.reversed().joined(separator: "\n") + "\n").utf8)
        try reordered.write(to: log)
        let reopened = TrackRecorder(fileURL: log)
        XCTAssertFalse(reopened.canStartRecording)
        XCTAssertFalse(reopened.canExportTrack)
        XCTAssertTrue(reopened.points.isEmpty)
        XCTAssertEqual(try Data(contentsOf: log), reordered)
    }

    @MainActor func testMissingCurrentLogKeepsTheReceiptUnlessTheArchiveCommitted() throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        recorder.ingest(fix(10))
        recorder.stop()
        let summary = log.appendingPathExtension("summary")
        let original = try Data(contentsOf: summary)
        let bytes = try Data(contentsOf: log)
        try FileManager.default.removeItem(at: log)
        let missing = TrackRecorder(fileURL: log)
        XCTAssertFalse(missing.canStartRecording)
        XCTAssertFalse(missing.start())
        guard FileManager.default.fileExists(atPath: summary.path) else { return XCTFail("Receipt was removed") }
        XCTAssertEqual(try Data(contentsOf: summary), original)

        // Simulate process exit between the archive rename and clearing the
        // current receipt. A verified copy must not prevent the next start.
        try bytes.write(to: log)
        let receipt = try XCTUnwrap(recorder.store.currentReceipt(key: key))
        try recorder.store.archive(receipt, key: key)
        let moved = TrackRecorder(fileURL: log)
        XCTAssertTrue(moved.start())
        moved.stop()
        XCTAssertEqual(try moved.store.library(key: key).tracks, [receipt.track])
    }

    @MainActor func testDeletingAnArchiveRecoveredAfterTheMoveDoesNotBlockTheNextRecording() throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        recorder.ingest(fix(10))
        recorder.stop()
        let receipt = try XCTUnwrap(recorder.store.currentReceipt(key: key))
        // Termination between the rename and removal of the current summary.
        try recorder.store.archive(receipt, key: key)

        let recovered = TrackRecorder(fileURL: log)
        XCTAssertTrue(recovered.canStartRecording)
        XCTAssertEqual(try recovered.store.library(key: key).tracks, [receipt.track])
        try recovered.store.remove(receipt.track, key: key)
        XCTAssertTrue(recovered.start())
        recovered.ingest(fix(20))
        recovered.stop()
        XCTAssertEqual(TrackRecorder(fileURL: log).points.map(\.coordinate.longitude), [20])
    }

    @MainActor func testNonRepresentableDatesCannotReachDurationFormatting() throws {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let bytes = Data("{\"lat\":10,\"lon\":11,\"t\":1e100}\n".utf8)
        try bytes.write(to: log)
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.points.isEmpty)
        XCTAssertFalse(recorder.canStartRecording)
        XCTAssertFalse(recorder.canExportTrack)
        XCTAssertEqual(try Data(contentsOf: log), bytes)
    }

    @MainActor func testPublishedLiveDeltaCanBeReadFromTheSealedLogBeforeStop() async throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        let published = expectation(description: "Durable delta published")
        let subscription = recorder.trailChanges.sink { change in
            guard case .append(let fixes) = change else { return }
            XCTAssertTrue(Thread.isMainThread)
            XCTAssertEqual(fixes.map(\.coordinate.longitude), [10])
            let line = try? String(contentsOf: self.log, encoding: .utf8)
            guard let line, line.hasSuffix("\n") else { return XCTFail("Published before a complete log line") }
            let bytes = SealedEnvelope.openLine(key: self.key, line: String(line.dropLast()),
                                                label: "tracks/recording.ndjson")
            XCTAssertNotNil(bytes)
            published.fulfill()
        }
        defer { subscription.cancel() }
        recorder.ingest(fix(10))
        await fulfillment(of: [published], timeout: 5)
        XCTAssertFalse(recorder.hasPendingWrites)
        XCTAssertEqual(recorder.currentTrack?.status, .recording)
        recorder.stop()
    }

    @MainActor func testStaleEmptyMetadataDoesNotAuthoriseTruncatingAnExistingFile() throws {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let bytes = Data("a file appeared after stat".utf8)
        try bytes.write(to: log)
        let recorder = TrackRecorder(fileURL: log, attributeReader: { _ in
            [.type: FileAttributeType.typeRegular, .size: NSNumber(value: 0)]
        })
        XCTAssertFalse(recorder.start())
        XCTAssertEqual(try Data(contentsOf: log), bytes)
    }

    @MainActor func testLiveWriterRejectsAReplacedLogBeforeAppendingToAnotherFile() throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        let other = folder.appendingPathComponent("other")
        try FileManager.default.moveItem(at: log, to: other)
        try Data().write(to: log)
        recorder.ingest(fix(15))
        recorder.stop()
        XCTAssertTrue(recorder.points.isEmpty)
        XCTAssertTrue(try Data(contentsOf: log).isEmpty)
        XCTAssertNotNil(recorder.persistError)
    }

    @MainActor func testTwentyThousandDurableFixesSurviveRestartAndSelectedExport() async throws {
        let recorder = TrackRecorder(fileURL: log)
        let started = expectation(description: "Recording started")
        let coordinator = RecordingCoordinator(requestAuthorization: {}, recorder: recorder, setBackgroundUpdates: {
            if $0 { started.fulfill() }
        })
        coordinator.start(authorization: .authorizedWhenInUse)
        await fulfillment(of: [started], timeout: 10)
        let count = 20_000
        let start = Date()
        // Accelerate the clock within the recorder's accepted timestamp window.
        for index in 0..<count {
            recorder.ingest(fix(10 + Double(index) / 10_000, at: start.addingTimeInterval(Double(index) / 10_000)))
        }
        let saved = expectation(description: "Final writes drained")
        let subscription = recorder.$currentTrack.compactMap { $0 }.filter { $0.status == .saved }
            .sink { _ in saved.fulfill() }
        defer { subscription.cancel() }
        coordinator.stop()
        XCTAssertFalse(recorder.isRecording)
        await fulfillment(of: [saved], timeout: 90)
        XCTAssertEqual(recorder.points.count, count)
        let reopened = TrackRecorder(fileURL: log)
        let track = try XCTUnwrap(reopened.currentTrack)
        XCTAssertEqual(track.pointCount, count)
        XCTAssertTrue(reopened.start())
        reopened.stop()
        let url = try await reopened.store.exportGPX(track, current: nil, name: "Long outing")
        defer { ExportFileSecurity.remove(url) }
        let gpx = try String(contentsOf: url, encoding: .utf8)
        XCTAssertEqual(gpx.components(separatedBy: "<trkpt ").count - 1, count)
    }

    func testGPXPreparationFailureRemovesThePlaintextFile() throws {
        var attempted: URL?
        let point = TrackPoint(coordinate: .init(latitude: 40, longitude: -110), elevation: nil, time: Date())
        XCTAssertThrowsError(try GPXExporter.exportToFile(points: [point], name: "Test", timestamp: 1) { url in
            attempted = url
            XCTAssertTrue(FileManager.default.fileExists(atPath: url.path))
            throw CocoaError(.fileWriteNoPermission)
        })
        let file = try XCTUnwrap(attempted)
        defer { ExportFileSecurity.remove(file) }
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
    }

    @MainActor func testLaunchRecoveryReadsAwayFromMainAndHonoursCancelledStart() async throws {
        let first = TrackRecorder(fileURL: log)
        XCTAssertTrue(first.start())
        first.ingest(fix(10))
        first.stop()
        let initial = try Data(contentsOf: log)
        let opened = expectation(description: "Background read")
        let gate = DispatchSemaphore(value: 0)
        let next = TrackRecorder(fileURL: log, deferRecovery: true, openRecording: { url in
            XCTAssertFalse(Thread.isMainThread)
            opened.fulfill()
            XCTAssertEqual(gate.wait(timeout: .now() + 5), .success)
            return try FileHandle(forReadingFrom: url)
        })
        XCTAssertFalse(next.canStartRecording)
        XCTAssertFalse(next.canExportTrack)
        let done = expectation(description: "Recovery installed")
        let subscription = next.$isRecovering.dropFirst().filter { !$0 }.sink { _ in
            XCTAssertTrue(Thread.isMainThread)
            done.fulfill()
        }
        defer { subscription.cancel() }
        next.recoverOnAppearance()
        next.recoverOnAppearance()
        await fulfillment(of: [opened], timeout: 5)
        let coordinator = RecordingCoordinator(requestAuthorization: {}, recorder: next, setBackgroundUpdates: {
            XCTAssertFalse($0)
        })
        coordinator.start(authorization: .authorizedWhenInUse)
        XCTAssertEqual(coordinator.state, .starting)
        coordinator.stop()
        XCTAssertFalse(next.discard())
        gate.signal()
        await fulfillment(of: [done], timeout: 5)
        XCTAssertEqual(coordinator.state, .idle)
        XCTAssertEqual(next.currentTrack, first.currentTrack)
        XCTAssertTrue(next.canExportTrack)
        XCTAssertEqual(try Data(contentsOf: log), initial)
        XCTAssertTrue(try next.store.library(key: key).tracks.isEmpty)
    }

    @MainActor func testRelaunchWhileKeyClosesDoesNotPublishPrivateFixes() async throws {
        let first = TrackRecorder(fileURL: log)
        XCTAssertTrue(first.start())
        first.ingest(fix(20))
        first.stop()
        var firstRead = true
        let next = TrackRecorder(fileURL: log, deferRecovery: true, openRecording: { url in
            if firstRead {
                firstRead = false
                SafeStore.keyProvider = { throw DataKey.LockedError() }
            }
            return try FileHandle(forReadingFrom: url)
        })
        let done = expectation(description: "Recovered under lock")
        let subscription = next.$isRecovering.dropFirst().filter { !$0 }.sink { _ in done.fulfill() }
        defer { subscription.cancel() }
        next.recoverOnAppearance()
        await fulfillment(of: [done], timeout: 5)
        XCTAssertTrue(next.requiresUnlock)
        XCTAssertTrue(next.points.isEmpty)
        XCTAssertNil(next.currentTrack)
        XCTAssertFalse(next.canExportTrack)
        SafeStore.keyProvider = { [key] in key }
        next.retryRecoveryAfterUnlock()
        XCTAssertEqual(next.currentTrack, first.currentTrack)
    }

    // MARK: - damage, summaries that wont write, leftovers

    /// One finished outing whose summary is then removed, ie what a recording that got
    /// killed leaves behind: fixes on disk, no receipt.
    /// Retry reads the log in the background now, so wait for it to land.
    @MainActor private func whenRecovered(_ recorder: TrackRecorder) async {
        guard recorder.isRecovering else { return }
        let done = expectation(description: "recovery finished")
        let token = recorder.$isRecovering.filter { !$0 }.prefix(1).sink { _ in done.fulfill() }
        await fulfillment(of: [done], timeout: 5)
        token.cancel()
    }

    @MainActor func testLiveFixesDoNotFlipTheSavingFlag() async throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        var flips = 0
        let flag = recorder.$hasPendingWrites.dropFirst().sink { _ in flips += 1 }
        defer { flag.cancel() }
        let written = expectation(description: "three fixes on disk")
        var seen = 0
        let trail = recorder.trailChanges.sink { change in
            guard case .append(let points) = change else { return }
            seen += points.count
            if seen == 3 { written.fulfill() }
        }
        defer { trail.cancel() }
        let start = Date()
        for index in 0..<3 {
            recorder.ingest(fix(10 + Double(index) / 1_000, at: start.addingTimeInterval(Double(index))))
        }
        await fulfillment(of: [written], timeout: 5)
        // Only "Saving track…" reads this flag, and only once recording has stopped. Flipping
        // it for every fix redrew the whole map screen twice a second for nothing.
        XCTAssertEqual(flips, 0)
        recorder.stop()
        XCTAssertEqual(recorder.points.count, 3)
    }

    @MainActor func testRetryReadsTheLogOffTheMainThread() async throws {
        try interruptedLog(fixes: 2)
        try (Data(contentsOf: log) + Data("v1:torn\n".utf8)).write(to: log)
        let lock = NSLock()
        var onMain: [Bool] = []
        let recorder = TrackRecorder(fileURL: log, openRecording: { url in
            lock.withLock { onMain.append(Thread.isMainThread) }
            return try FileHandle(forReadingFrom: url)
        })
        XCTAssertTrue(recorder.currentTrackBlocked)
        XCTAssertEqual(lock.withLock { onMain }, [true], "the first read happens in init here")

        recorder.retrySavedTrack()
        await whenRecovered(recorder)
        XCTAssertEqual(lock.withLock { onMain }, [true, false])
        XCTAssertEqual(recorder.points.count, 2)
        XCTAssertTrue(recorder.trackIncomplete)
    }

    @MainActor func testRetryStillWorksWhenTheLogVanishedMidRead() async throws {
        try interruptedLog(fixes: 2)
        var opens = 0
        let recorder = TrackRecorder(fileURL: log, openRecording: { url in
            opens += 1
            // gone between looking at the file and opening it
            if opens == 1 { throw CocoaError(.fileReadNoSuchFile) }
            return try FileHandle(forReadingFrom: url)
        })
        XCTAssertTrue(recorder.currentTrackBlocked)
        XCTAssertFalse(recorder.hasSavedTrack)

        recorder.retrySavedTrack()
        await whenRecovered(recorder)
        XCTAssertFalse(recorder.currentTrackBlocked)
        XCTAssertEqual(recorder.points.count, 2)
    }

    // MARK: the real entry points (coordinator + recorder) when things dont go to plan

    @MainActor private func makeCoordinator(
        for recorder: TrackRecorder, background: @escaping (Bool) -> Void
    ) -> RecordingCoordinator {
        RecordingCoordinator(requestAuthorization: {}, recorder: recorder, setBackgroundUpdates: background)
    }

    @MainActor private func whenRecording(_ coordinator: RecordingCoordinator) async {
        let started = expectation(description: "recording")
        let token = coordinator.$state.filter { $0 == .recording }.prefix(1).sink { _ in started.fulfill() }
        await fulfillment(of: [started], timeout: 5)
        token.cancel()
    }

    /// Call before the stop, wait after it.
    @MainActor private func drain(of recorder: TrackRecorder) -> (XCTestExpectation, AnyCancellable) {
        let drained = expectation(description: "stop drained")
        let token = recorder.$hasPendingWrites.dropFirst().filter { !$0 }.prefix(1).sink { _ in drained.fulfill() }
        return (drained, token)
    }

    @MainActor func testStartThatCannotGoAheadSurfacesTheRecordersReason() async throws {
        try interruptedLog(fixes: 2)
        try (Data(contentsOf: log) + Data("v1:torn\n".utf8)).write(to: log)
        let recorder = TrackRecorder(fileURL: log)
        var background: [Bool] = []
        let coordinator = makeCoordinator(for: recorder) { background.append($0) }

        coordinator.start(authorization: .authorizedWhenInUse)
        // a start that cant go ahead answers straight away, theres nothing to wait for
        guard case .interrupted(let message) = coordinator.state else {
            return XCTFail("A blocked track must fail the start, got \(coordinator.state)")
        }
        XCTAssertNotNil(recorder.pendingPersistError)
        XCTAssertEqual(message, recorder.pendingPersistError)
        XCTAssertFalse(recorder.isRecording)
        XCTAssertFalse(recorder.hasScopedRecordingKeyForTesting)
        XCTAssertEqual(background, [false])
        XCTAssertEqual(recorder.points.count, 2, "the readable part is still there to export")
    }

    @MainActor func testKeyLockedWhilePreparingCannotActivateTheWriter() async throws {
        let recorder = TrackRecorder(fileURL: log)
        var background: [Bool] = []
        let coordinator = makeCoordinator(for: recorder) { background.append($0) }
        let settled = expectation(description: "start settled")
        let token = coordinator.$state.dropFirst().filter { $0 != .starting }.prefix(1).sink { _ in settled.fulfill() }
        defer { token.cancel() }

        coordinator.start(authorization: .authorizedWhenInUse)
        XCTAssertEqual(coordinator.state, .starting)
        // The worker preparing the log can still read the key. The main thread, which is
        // where the new writer would be given its authority, finds the mission locked.
        SafeStore.keyProvider = { [key] in
            if Thread.isMainThread { throw DataKey.LockedError() }
            return key
        }
        await fulfillment(of: [settled], timeout: 5)
        guard case .interrupted = coordinator.state else {
            return XCTFail("A relock during preparation must fail the start, got \(coordinator.state)")
        }
        XCTAssertFalse(recorder.isRecording)
        XCTAssertFalse(recorder.hasScopedRecordingKeyForTesting)
        XCTAssertEqual(background, [false])
    }

    @MainActor func testPermissionLossKeepsEveryFixThatWasAlreadyAccepted() async throws {
        let recorder = TrackRecorder(fileURL: log)
        var background: [Bool] = []
        let coordinator = makeCoordinator(for: recorder) { background.append($0) }
        coordinator.start(authorization: .authorizedWhenInUse)
        await whenRecording(coordinator)

        let start = Date()
        for index in 0..<40 {
            recorder.ingest(fix(10 + Double(index) / 1_000, at: start.addingTimeInterval(Double(index) / 50)))
        }
        let (drained, token) = drain(of: recorder)
        defer { token.cancel() }
        // revoked with most of those fixes still queued for the disk
        coordinator.authorizationChanged(.denied)
        guard case .interrupted = coordinator.state else { return XCTFail("\(coordinator.state)") }
        XCTAssertFalse(recorder.isRecording)
        XCTAssertFalse(recorder.hasScopedRecordingKeyForTesting)
        await fulfillment(of: [drained], timeout: 10)

        XCTAssertEqual(recorder.points.count, 40)
        XCTAssertEqual(recorder.currentTrack?.status, .saved)
        XCTAssertEqual(background, [true, false])
        XCTAssertEqual(TrackRecorder(fileURL: log).points.count, 40)
    }

    @MainActor func testRestartQueuedBehindACancelledStartStillRecords() async throws {
        let recorder = TrackRecorder(fileURL: log)
        var background: [Bool] = []
        let coordinator = makeCoordinator(for: recorder) { background.append($0) }

        coordinator.start(authorization: .authorizedWhenInUse)
        // still preparing, so this cancels it rather than stopping a recording
        coordinator.stop()
        XCTAssertEqual(coordinator.state, .idle)
        coordinator.start(authorization: .authorizedWhenInUse)
        XCTAssertEqual(coordinator.state, .starting)
        await whenRecording(coordinator)
        XCTAssertTrue(recorder.isRecording)
        XCTAssertEqual(background, [false, true])

        recorder.ingest(fix(10))
        let (drained, token) = drain(of: recorder)
        defer { token.cancel() }
        coordinator.stop()
        await fulfillment(of: [drained], timeout: 5)
        XCTAssertEqual(recorder.points.count, 1)
        XCTAssertEqual(recorder.currentTrack?.status, .saved)
        XCTAssertFalse(recorder.hasScopedRecordingKeyForTesting)
    }

    @MainActor private func interruptedLog(fixes: Int = 2) throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        let start = Date()
        for index in 0..<fixes {
            recorder.ingest(fix(10 + Double(index) / 1_000, at: start.addingTimeInterval(Double(index) * 2)))
        }
        recorder.stop()
        try FileManager.default.removeItem(at: log.appendingPathExtension("summary"))
    }

    @MainActor func testCompleteLastRecordWithoutNewlineCanBeArchivedAfterInterruption() throws {
        try interruptedLog()
        let data = try Data(contentsOf: log)
        XCTAssertEqual(data.last, 10)
        try Data(data.dropLast()).write(to: log)

        let recovered = TrackRecorder(fileURL: log)
        XCTAssertEqual(recovered.points.count, 2)
        XCTAssertTrue(recovered.canExportTrack)
        let outing = try XCTUnwrap(recovered.currentTrack)
        XCTAssertTrue(recovered.start())
        recovered.stop()
        XCTAssertEqual(try recovered.store.library(key: key).tracks, [outing])
    }

    @MainActor func testOneUnreadableRecordLeavesTheRestExportableButNeverArchived() async throws {
        try interruptedLog()
        let damaged = try Data(contentsOf: log) + Data("v1:torn".utf8)
        try damaged.write(to: log)

        let recorder = TrackRecorder(fileURL: log)
        XCTAssertEqual(recorder.points.count, 2)
        XCTAssertTrue(recorder.currentTrackBlocked)
        XCTAssertTrue(recorder.trackIncomplete)
        XCTAssertTrue(recorder.canExportTrack)
        XCTAssertFalse(recorder.canStartRecording)
        XCTAssertEqual(recorder.persistError, Messages.trackPartialRecovered())
        let track = try XCTUnwrap(recorder.currentTrack)
        XCTAssertEqual(track.status, .recovered)
        XCTAssertEqual(track.pointCount, 2)

        let source = try XCTUnwrap(recorder.currentExport(for: track))
        XCTAssertNil(source.held, "A log that only partly read never gets a receipt")
        let file = try await recorder.store.exportGPX(track, current: source.points, held: source.held,
                                                      salvaged: source.salvaged, name: "Recovered")
        defer { ExportFileSecurity.remove(file) }
        let gpx = try String(contentsOf: file, encoding: .utf8)
        XCTAssertEqual(gpx.components(separatedBy: "<trkpt ").count - 1, 2)

        // readable is not certified: nothing written beside it, nothing archived, no new log
        recorder.persistError = nil
        XCTAssertFalse(recorder.start())
        XCTAssertEqual(try Data(contentsOf: log), damaged)
        XCTAssertFalse(FileManager.default.fileExists(atPath: log.appendingPathExtension("summary").path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.appendingPathComponent("saved").path))

        XCTAssertTrue(recorder.discard())
        XCTAssertFalse(FileManager.default.fileExists(atPath: log.path))
        XCTAssertFalse(recorder.currentTrackBlocked)
        XCTAssertTrue(recorder.start())
        recorder.stop()
    }

    @MainActor func testFailedWriteReadsTheLogBackSoTheSavedPartCanBeExported() async throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        let start = Date()
        let durable = expectation(description: "First fix durable")
        let appended = recorder.trailChanges.sink { if case .append = $0 { durable.fulfill() } }
        recorder.ingest(fix(10, at: start))
        await fulfillment(of: [durable], timeout: 5)
        appended.cancel()

        // Same bytes at the same path, but not the file the writer has open, so the next
        // append is refused. Stands in for any write that fails part way through an outing.
        let copy = folder.appendingPathComponent("copy")
        try FileManager.default.copyItem(at: log, to: copy)
        try FileManager.default.removeItem(at: log)
        try FileManager.default.moveItem(at: copy, to: log)

        let readBack = expectation(description: "Log read back after the failed write")
        let recovering = recorder.$isRecovering.dropFirst().filter { !$0 }.sink { _ in readBack.fulfill() }
        defer { recovering.cancel() }
        recorder.ingest(fix(10.001, at: start.addingTimeInterval(2)))
        await fulfillment(of: [readBack], timeout: 5)

        // no Retry needed and nothing to discard: the fix that made it is a recovered track
        XCTAssertFalse(recorder.isRecording)
        XCTAssertEqual(recorder.persistError, Messages.trackWriteFailed())
        XCTAssertEqual(recorder.points.count, 1)
        XCTAssertEqual(recorder.currentTrack?.status, .recovered)
        XCTAssertTrue(recorder.canExportTrack)
        XCTAssertFalse(recorder.currentTrackBlocked)
        XCTAssertTrue(recorder.canStartRecording)
    }

    @MainActor func testWriteThatFailsHalfWayIsRolledBackAndTheRestIsRecovered() async throws {
        final class Flag { var failing = false }
        let flag = Flag()
        let recorder = TrackRecorder(fileURL: log, writeLine: { file, line in
            guard flag.failing else { return try file.write(contentsOf: line) }
            // what a disk filling up mid record looks like: some of the bytes land, then it throws
            try file.write(contentsOf: line.prefix(line.count / 2))
            throw CocoaError(.fileWriteOutOfSpace)
        })
        XCTAssertTrue(recorder.start())
        let start = Date()
        let durable = expectation(description: "First fix durable")
        let appended = recorder.trailChanges.sink { if case .append = $0 { durable.fulfill() } }
        recorder.ingest(fix(10, at: start))
        await fulfillment(of: [durable], timeout: 5)
        appended.cancel()
        let before = try Data(contentsOf: log)

        flag.failing = true
        let readBack = expectation(description: "Log read back after the failed write")
        let recovering = recorder.$isRecovering.dropFirst().filter { !$0 }.sink { _ in readBack.fulfill() }
        defer { recovering.cancel() }
        recorder.ingest(fix(10.001, at: start.addingTimeInterval(2)))
        await fulfillment(of: [readBack], timeout: 5)

        XCTAssertEqual(try Data(contentsOf: log), before, "The torn half must not stay at the tail")
        XCTAssertFalse(recorder.isRecording)
        XCTAssertEqual(recorder.persistError, Messages.trackWriteFailed())
        XCTAssertEqual(recorder.points.count, 1)
        XCTAssertEqual(recorder.currentTrack?.status, .recovered)
        XCTAssertTrue(recorder.canExportTrack)
        XCTAssertFalse(recorder.currentTrackBlocked)
        XCTAssertFalse(recorder.trackIncomplete, "A rolled back write leaves a clean log, not a damaged one")
    }

    @MainActor func testDiscardOnlyRemovesTheLogThatWasShown() async throws {
        try interruptedLog(fixes: 1)
        let shown = try Data(contentsOf: log) + Data("v1:torn\n".utf8)
        try shown.write(to: log)
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.trackIncomplete)

        // the file changes after the user has seen it and is about to confirm
        let changed = shown + Data("v1:something-else\n".utf8)
        try changed.write(to: log)
        XCTAssertFalse(recorder.discard())
        XCTAssertEqual(try Data(contentsOf: log), changed)
        XCTAssertNotNil(recorder.persistError)

        // Retry puts whats really there on screen, and then the confirmation counts
        recorder.retrySavedTrack()
        await whenRecovered(recorder)
        XCTAssertTrue(recorder.discard())
        XCTAssertFalse(FileManager.default.fileExists(atPath: log.path))
    }

    @MainActor func testSummaryThatWontWriteDoesNotMakeAGoodTrackLookBroken() async throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        let start = Date()
        recorder.ingest(fix(10, at: start))
        recorder.ingest(fix(10.001, at: start.addingTimeInterval(2)))
        // stands in for a full disk: nothing can be written at the summary path
        let summary = log.appendingPathExtension("summary")
        try FileManager.default.createDirectory(at: summary, withIntermediateDirectories: false)
        recorder.stop()

        let track = try XCTUnwrap(recorder.currentTrack)
        XCTAssertEqual(track.status, .saved)
        XCTAssertEqual(recorder.points.count, 2)
        XCTAssertTrue(recorder.canExportTrack)
        XCTAssertFalse(recorder.currentTrackBlocked)
        XCTAssertEqual(recorder.persistError, Messages.trackSummaryPending())
        let source = try XCTUnwrap(recorder.currentExport(for: track))
        let file = try await recorder.store.exportGPX(track, current: source.points, held: source.held,
                                                      salvaged: source.salvaged, name: "Saved")
        ExportFileSecurity.remove(file)

        // It cant be archived without its summary, and the start says so instead of blaming
        // (and blocking) the track.
        recorder.persistError = nil
        XCTAssertFalse(recorder.start())
        XCTAssertNotNil(recorder.persistError)
        XCTAssertTrue(recorder.canExportTrack)
        XCTAssertFalse(recorder.currentTrackBlocked)
        XCTAssertEqual(recorder.points.count, 2)

        try FileManager.default.removeItem(at: summary)
        XCTAssertTrue(recorder.start())
        recorder.stop()
        XCTAssertEqual(try recorder.store.library(key: key).tracks, [track])
        XCTAssertEqual(try recorder.store.archivedPoints(for: track, key: key).count, 2)
    }

    @MainActor func testRecoveryWithAnUnwritableSummaryIsNotReportedAsAnIntegrityFailure() throws {
        try interruptedLog()
        let original = try Data(contentsOf: log)
        // Read only folder: the log still reads, but its summary cant be created. Stands in
        // for a relaunch on a full disk.
        let manager = FileManager.default
        try manager.setAttributes([.posixPermissions: 0o555], ofItemAtPath: folder.path)
        defer { try? manager.setAttributes([.posixPermissions: 0o755], ofItemAtPath: folder.path) }

        let recorder = TrackRecorder(fileURL: log)
        XCTAssertEqual(recorder.points.count, 2, "The trail must not disappear because a summary wouldnt write")
        XCTAssertEqual(recorder.currentTrack?.status, .recovered)
        XCTAssertTrue(recorder.canExportTrack)
        XCTAssertFalse(recorder.currentTrackBlocked)
        XCTAssertEqual(recorder.persistError, Messages.trackSummaryPending())
        XCTAssertEqual(try Data(contentsOf: log), original)
        XCTAssertFalse(manager.fileExists(atPath: log.appendingPathExtension("summary").path))

        try manager.setAttributes([.posixPermissions: 0o755], ofItemAtPath: folder.path)
        XCTAssertTrue(recorder.start())
        recorder.stop()
        XCTAssertEqual(try recorder.store.library(key: key).tracks.map(\.pointCount), [2])
    }

    @MainActor func testDeleteThatDiedHalfWayIsFinishedByTheNextListing() throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        recorder.ingest(fix(10))
        recorder.stop()
        let first = try XCTUnwrap(recorder.currentTrack)
        XCTAssertTrue(recorder.start())
        recorder.stop()
        let saved = folder.appendingPathComponent("saved").appendingPathComponent(first.id.uuidString + ".ndjson")
        // the point of no return in a delete is the summary being renamed. die right after it
        let marker = saved.appendingPathExtension("removing")
        try FileManager.default.moveItem(at: saved.appendingPathExtension("summary"), to: marker)

        let library = try recorder.store.library(key: key)
        XCTAssertFalse(FileManager.default.fileExists(atPath: saved.path), "The user already confirmed this delete")
        XCTAssertFalse(FileManager.default.fileExists(atPath: marker.path))
        XCTAssertFalse(library.hasUnreadableTracks)
        XCTAssertTrue(library.tracks.isEmpty)
    }

    @MainActor func testArchiveThatOnlyGotAsFarAsItsSummaryIsNotReportedAndStillCompletes() throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        recorder.ingest(fix(10))
        recorder.stop()
        let track = try XCTUnwrap(recorder.currentTrack)
        // died between copying the summary into the archive and moving the log after it
        let saved = folder.appendingPathComponent("saved")
        try FileManager.default.createDirectory(at: saved, withIntermediateDirectories: true)
        try FileManager.default.copyItem(
            at: log.appendingPathExtension("summary"),
            to: saved.appendingPathComponent(track.id.uuidString + ".ndjson").appendingPathExtension("summary"))

        let reopened = TrackRecorder(fileURL: log)
        XCTAssertFalse(try reopened.store.library(key: key).hasUnreadableTracks)
        XCTAssertEqual(reopened.currentTrack, track)
        XCTAssertTrue(reopened.start())
        reopened.stop()
        let library = try reopened.store.library(key: key)
        XCTAssertEqual(library.tracks, [track])
        XCTAssertFalse(library.hasUnreadableTracks)
    }

    @MainActor func testOrphanedArchiveSummaryCanBeRemovedOnceTheUserConfirms() throws {
        let recorder = TrackRecorder(fileURL: log)
        XCTAssertTrue(recorder.start())
        recorder.ingest(fix(11))
        recorder.stop()
        let track = try XCTUnwrap(recorder.currentTrack)
        XCTAssertTrue(recorder.start())
        recorder.stop()
        let saved = folder.appendingPathComponent("saved").appendingPathComponent(track.id.uuidString + ".ndjson")
        try FileManager.default.removeItem(at: saved)

        let entry = try XCTUnwrap(try recorder.store.library(key: key).unreadable.first)
        XCTAssertEqual(entry.name, SavedTrackStore.archiveName(track))
        XCTAssertTrue(try recorder.store.removeUnreadable(entry.name, key: key))
        XCTAssertFalse(FileManager.default.fileExists(atPath: saved.appendingPathExtension("summary").path))
        XCTAssertFalse(try recorder.store.library(key: key).hasUnreadableTracks)
    }
}
