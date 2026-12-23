import XCTest
@testable import TacticalMaps

@MainActor
final class SyncRoomSigningTests: XCTestCase {
    private var h: SyncManagerHarness!
    private let other = "3:ZYXWVUTSRQPONMLK"

    override func setUp() async throws { h = try SyncManagerHarness() }
    override func tearDown() async throws { h?.tearDown() }

    private func hello(_ code: String) throws -> (pub: String, epoch: String) {
        let count = h.socketCount
        h.manager.join(code)
        h.pump()
        _ = try XCTUnwrap(h.factory.sockets.dropFirst(count).first, "Room did not open a socket")
        h.connect()
        return (try XCTUnwrap(h.lastHello?["pub"] as? String),
                try XCTUnwrap(h.lastHello?["vs"] as? String))
    }

    private func devicePublicKey() throws -> String {
        let bytes = try XCTUnwrap(h.defaults.data(forKey: "sync.deviceSeed"))
        let seed = try XCTUnwrap(SealedEnvelope.openFile(
            key: SyncManagerHarness.testKey, blob: bytes, label: "sync/deviceSeed"))
        return try XCTUnwrap(SyncSigning.publicKey(seed))
    }

    private func replayFile(for room: String) throws -> URL {
        h.directory.appendingPathComponent("sync_replay").appendingPathComponent(
            try SyncLocalStore.fileName(dataKey: SyncManagerHarness.testKey, roomId: room, domain: .replay))
    }

    private func signingFile() throws -> URL {
        try replayFile(for: h.keys.roomId).appendingPathExtension("signing-v1")
    }

    private func expectBlocked(file: StaticString = #filePath, line: UInt = #line) {
        let count = h.socketCount
        h.join()
        XCTAssertEqual(h.socketCount, count, file: file, line: line)
        XCTAssertNil(h.manager.room, file: file, line: line)
        XCTAssertNotNil(h.manager.lastError, file: file, line: line)
    }

    private func installLegacySeed() throws -> String {
        let seed = SyncSigning.generateSeed()
        let box = try SealedEnvelope.sealFile(key: SyncManagerHarness.testKey, plaintext: seed, label: "sync/deviceSeed")
        h.defaults.set(box, forKey: "sync.deviceSeed")
        return try XCTUnwrap(SyncSigning.publicKey(seed))
    }

    private func actor(_ pub: String) throws -> String {
        SyncIdentity.actorId(roomIdRaw: h.keys.roomIdRaw, pubkeyRaw: try XCTUnwrap(SyncIdentity.decodeCanonical32(pub)))
    }

    func testUpgradePreservesDeviceActorEpochPendingPutAndTombstone() throws {
        let pub = try installLegacySeed()
        let owner = try actor(pub)
        let old = SyncReplayState(roomId: h.keys.roomId, containerURL: h.directory)
        let epoch = try old.reserveHelloEpoch(actorId: owner, pubkey: pub, floor: 100_000_000)
        let put = h.wireId(UUID()), del = h.wireId(UUID()), hash = String(repeating: "a", count: 64)
        let stamps = try old.reserveLocalMutations([
            .init(wireObjectId: put, kind: .put(contentHash: hash), recoveryStamp: nil),
            .init(wireObjectId: del, kind: .delete, recoveryStamp: nil)
        ], actorId: owner, pubkey: pub)
        XCTAssertNotNil(stamps[0])
        XCTAssertNotNil(stamps[1])
        let upgraded = try hello(h.joinCode)
        XCTAssertEqual(upgraded.pub, pub)
        XCTAssertGreaterThan(String(upgraded.epoch.prefix(16)), epoch)
        h.manager.leave()
        let reloaded = SyncReplayState(roomId: h.keys.roomId, containerURL: h.directory)
        XCTAssertTrue(reloaded.load(localActorId: owner, publicKey: pub))
        XCTAssertEqual(reloaded.recoverableLocalPut(wireObjectId: put, actorId: owner, pubkey: pub, contentHash: hash), stamps[0])
        XCTAssertEqual(reloaded.recoverableLocalDeletes(actorId: owner, pubkey: pub).first?.1, stamps[1])
        XCTAssertNotEqual(try hello(other).pub, pub)
        XCTAssertEqual(try hello(h.joinCode).pub, pub)
    }

    func testSavedRoomNameAloneKeepsOriginalIdentity() throws {
        let pub = try installLegacySeed()
        var config = h.manager.presenceConfig
        config.setRoomName("Existing", for: h.keys.roomId)
        XCTAssertTrue(h.manager.updatePresenceConfig(config))
        let legacy = try hello(h.joinCode)
        XCTAssertEqual(legacy.pub, pub)
        XCTAssertEqual(UInt64(legacy.epoch.prefix(16), radix: 16), UInt64(h.scheduler.wallMs / 60_000))
    }

    func testSelectionIsSealedBeforeSocketAndSurvivesAnInterruptedHandshake() throws {
        h.join()
        XCTAssertEqual(h.socketCount, 1)
        let record = try signingFile()
        XCTAssertFalse(record.lastPathComponent.contains(h.keys.roomId))
        let before = try Data(contentsOf: record)
        XCTAssertTrue(SealedEnvelope.isSealedFile(before))
        h.manager.leave()
        let resumed = try hello(h.joinCode)
        XCTAssertEqual(UInt64(resumed.epoch.prefix(16), radix: 16), UInt64(h.scheduler.wallMs / 60_000))
        XCTAssertEqual(try Data(contentsOf: record), before)
    }

    func testUnwritableIdentityPathStopsBeforeSocketAndRetryWorks() throws {
        _ = try installLegacySeed()
        let record = try signingFile()
        try FileManager.default.createDirectory(at: record, withIntermediateDirectories: true)
        expectBlocked()
        try FileManager.default.removeItem(at: record)
        XCTAssertNotEqual(try hello(h.joinCode).pub, try devicePublicKey())
    }

    func testCorruptSwappedOrMissingRecordNeverFallsBackToDevice() throws {
        let a = try hello(h.joinCode)
        _ = try hello(other)
        h.manager.leave()
        let record = try signingFile()
        let original = try Data(contentsOf: record)
        let otherRoom = SyncManagerHarness.roomKeys(String(other.dropFirst(2)))
        let swapped = try Data(contentsOf: replayFile(for: otherRoom.roomId).appendingPathExtension("signing-v1"))
        for invalid in [Data([1, 2, 3]), swapped] {
            try invalid.write(to: record)
            expectBlocked()
            XCTAssertEqual(try Data(contentsOf: record), invalid)
        }
        try FileManager.default.removeItem(at: record)
        expectBlocked()
        XCTAssertFalse(FileManager.default.fileExists(atPath: record.path))
        try original.write(to: record)
        XCTAssertEqual(try hello(h.joinCode).pub, a.pub)
    }

    func testLockedStoreAndMissingReplayCannotResetAnEpoch() throws {
        let first = try hello(h.joinCode)
        h.manager.leave()
        let url = try replayFile(for: h.keys.roomId)
        let bytes = try Data(contentsOf: url)
        let provider = SafeStore.keyProvider
        SafeStore.keyProvider = { throw DataKey.LockedError() }
        expectBlocked()
        SafeStore.keyProvider = provider
        try FileManager.default.removeItem(at: url)
        expectBlocked()
        try bytes.write(to: url)
        let next = try hello(h.joinCode)
        XCTAssertEqual(next.pub, first.pub)
        XCTAssertGreaterThan(next.epoch, first.epoch)
    }

    func testLegacyReplayWriterCannotEraseScopedIdentity() throws {
        let a = try hello(h.joinCode)
        h.manager.leave()
        let legacy = try devicePublicKey()
        let old = SyncReplayState(roomId: h.keys.roomId, containerURL: h.directory)
        let id = try actor(legacy)
        XCTAssertTrue(old.load(localActorId: id, publicKey: legacy))
        _ = try old.reserveHelloEpoch(actorId: id, pubkey: legacy)
        let next = try hello(h.joinCode)
        XCTAssertEqual(next.pub, a.pub)
        XCTAssertGreaterThan(next.epoch, a.epoch)
        XCTAssertEqual(try devicePublicKey(), legacy)
    }

    func testRestoreBothRoomsAndCleanInstallHaveDifferentOutcomes() throws {
        let a = try hello(h.joinCode), b = try hello(other)
        h.manager.leave()
        let seed = h.defaults.data(forKey: "sync.deviceSeed")
        let directory = h.directory.appendingPathComponent("sync_replay")
        let files = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
            .map { ($0.lastPathComponent, try Data(contentsOf: $0)) }
        h.tearDown()
        h = try SyncManagerHarness()
        h.defaults.set(seed, forKey: "sync.deviceSeed")
        let restored = h.directory.appendingPathComponent("sync_replay")
        try FileManager.default.createDirectory(at: restored, withIntermediateDirectories: true)
        for (name, bytes) in files { try bytes.write(to: restored.appendingPathComponent(name)) }
        XCTAssertEqual(try hello(h.joinCode).pub, a.pub)
        XCTAssertEqual(try hello(other).pub, b.pub)
        h.tearDown()
        h = try SyncManagerHarness()
        XCTAssertNotEqual(try hello(h.joinCode).pub, a.pub)
    }

    func testPartialRestoreOfSignedReplayWithoutRecordOrLedgerIsBlocked() throws {
        _ = try hello(h.joinCode)
        h.manager.leave()
        try FileManager.default.removeItem(at: signingFile())
        SealedMigrationPolicy.resetForTests(key: SyncManagerHarness.testKey)
        expectBlocked()
    }

    func testNewRoomsHaveDistinctPublicKeysAndResumeTheirOwnEpochs() throws {
        let a = try hello(h.joinCode)
        let b = try hello(other)
        XCTAssertNotEqual(a.pub, b.pub)
        XCTAssertNotEqual(a.pub, try devicePublicKey())
        XCTAssertNotEqual(b.pub, try devicePublicKey())
        h.manager.leave()
        let again = try hello(h.joinCode)
        XCTAssertEqual(again.pub, a.pub)
        let first = try XCTUnwrap(UInt64(a.epoch.prefix(16), radix: 16))
        XCTAssertEqual(UInt64(again.epoch.prefix(16), radix: 16), first + 1)
        XCTAssertEqual(try hello(other).pub, b.pub)
    }

    func testInterruptedPreferenceWriteRecoversExactDeviceAndRoomKeys() throws {
        let first = try hello(h.joinCode)
        let saved = try XCTUnwrap(h.defaults.data(forKey: "sync.deviceSeed"))
        h.manager.leave()
        h.defaults.removeObject(forKey: "sync.deviceSeed")
        let restored = try hello(h.joinCode)
        XCTAssertEqual(first.pub, restored.pub)
        XCTAssertGreaterThan(restored.epoch, first.epoch)
        XCTAssertEqual(h.defaults.data(forKey: "sync.deviceSeed"), saved)
    }

    func testConflictingOrDamagedDeviceRecordBlocksJoinEvenWithValidPreferences() throws {
        _ = try hello(h.joinCode)
        h.manager.leave()
        let backup = h.directory.appendingPathComponent("sync_replay/device-seed-v1")
        let otherSeed = try SealedEnvelope.sealFile(
            key: SyncManagerHarness.testKey, plaintext: SyncSigning.generateSeed(), label: "sync/deviceSeed")
        for invalid in [otherSeed, Data([1, 2, 3])] {
            try invalid.write(to: backup)
            expectBlocked()
            XCTAssertEqual(try Data(contentsOf: backup), invalid)
        }
    }

    func testMissingDeviceSeedAfterReplayCannotSilentlyCreateAnotherMember() throws {
        _ = try hello(h.joinCode)
        h.manager.leave()
        h.defaults.removeObject(forKey: "sync.deviceSeed")
        try FileManager.default.removeItem(at: h.directory.appendingPathComponent("sync_replay/device-seed-v1"))
        h.join()
        XCTAssertNil(h.manager.room)
        XCTAssertEqual(h.socketCount, 1)
        XCTAssertNotNil(h.manager.lastError)
        XCTAssertNil(h.defaults.object(forKey: "sync.deviceSeed"))
    }
}
