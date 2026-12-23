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
        for damaged in [complete + Data("v1:truncated".utf8), Data()] {
            try damaged.write(to: log)
            let reopened = TrackRecorder(fileURL: log)
            reopened.persistError = nil
            XCTAssertFalse(reopened.canStartRecording)
            XCTAssertFalse(reopened.canExportTrack)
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
        let library = try recorder.store.library(key: key)
        XCTAssertTrue(library.hasUnreadableTracks)
        XCTAssertEqual(library.tracks, [second])
        XCTAssertThrowsError(try recorder.store.archivedPoints(for: first, key: key))
        XCTAssertThrowsError(try recorder.store.remove(first, key: key))
        XCTAssertEqual(try Data(contentsOf: saved), damaged)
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
}
