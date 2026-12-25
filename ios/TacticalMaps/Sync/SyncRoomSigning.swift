import Foundation

/// One signing key for every signed frame in the current membership.
struct SyncSigningIdentity {
    let seed: Data
    // Only the call that generated a new room key can choose a non-clock
    // starting point. Never persist it separately or infer it on restore.
    let initialRoomEpoch: UInt64?
    let publicKeyRaw: Data
    var publicKey: String { SyncIdentity.urlB64Encode(publicKeyRaw) }

    init(seed: Data, initialRoomEpoch: UInt64? = nil) throws {
        guard seed.count == 32, let raw = SyncSigning.publicKeyRaw(seed) else {
            throw SafeStore.SealError()
        }
        self.seed = seed
        self.initialRoomEpoch = initialRoomEpoch
        publicKeyRaw = raw
    }

    /// A partial restore must never manufacture a replacement device identity.
    static func hasLocalHistory(in root: URL) throws -> Bool {
        let fm = FileManager.default
        for name in ["sync_replay", "tacmap_chat"] {
            let directory = root.appendingPathComponent(name, isDirectory: true)
            if fm.fileExists(atPath: directory.path),
               try !fm.contentsOfDirectory(atPath: directory.path).isEmpty { return true }
        }
        return false
    }

    /// Runs on the serial replay queue, before any socket is opened. Keep this
    /// record separate so a previous app can rewrite replay without erasing it.
    /// The v1 envelope binds both room and original device. Its payload is a
    /// single legacy tag (0), or a room tag (1) followed by an independent seed.
    static func loadV3(
        device: SyncSigningIdentity, keys: SyncCrypto.V3RoomKeys, replay: SyncReplayState,
        knownName: Bool
    ) throws -> SyncSigningIdentity {
        guard let file = try replay.resolvedFileURL() else { throw SafeStore.SealError() }
        let record = try SyncLocalStore.signingFile(for: file)
        let label = "sync/signing/v1/\(keys.roomId)/\(device.publicKey)"
        let key = try SafeStore.keyProvider()
        let fm = FileManager.default
        let hasReplay = fm.fileExists(atPath: file.path)
        if !hasReplay {
            // A missing replay file must not restart the session counter.
            guard try !SafeStore.wasSealedBefore(file, label: "sync/room/\(keys.roomId)"),
                  try !hasCompanions(file) else { throw SafeStore.SealError() }
        }
        let exists = fm.fileExists(atPath: record.path)
        let identity: SyncSigningIdentity
        if exists {
            guard let size = try record.resourceValues(forKeys: [.fileSizeKey]).fileSize,
                  size <= 256 else { throw SafeStore.SealError() }
            let sealed = try Data(contentsOf: record)
            guard let value = SealedEnvelope.openFile(key: key, blob: sealed, label: label) else {
                throw SafeStore.SealError()
            }
            if value == Data([0]) {
                identity = device
            } else {
                guard value.count == 33, value.first == 1 else { throw SafeStore.SealError() }
                identity = try SyncSigningIdentity(seed: Data(value.dropFirst()))
            }
        } else {
            guard try !SealedMigrationPolicy.requiresSealed(label, key: key) else {
                throw SafeStore.SealError()
            }
            let root = file.deletingLastPathComponent().deletingLastPathComponent()
            if try hasReplay || knownName || hasChat(in: root, room: keys.roomId, key: key) {
                identity = device
            } else {
                identity = try SyncSigningIdentity(
                    seed: SyncSigning.generateSeed(), initialRoomEpoch: UInt64.random(in: 1...0x00ff_ffff))
            }
        }

        let actor = SyncIdentity.actorId(roomIdRaw: keys.roomIdRaw, pubkeyRaw: identity.publicKeyRaw)
        guard replay.load(localActorId: actor, publicKey: identity.publicKey, resolvedFile: file) else {
            throw SyncReplayState.ReplayError.invalidState
        }
        if !exists {
            // A backup may contain signed replay but neither the independent
            // record nor the device-only ledger. Require a matching former pin.
            guard !replay.hasSessionHistory || replay.getPinnedPubkey(actor) == identity.publicKey else {
                throw SafeStore.SealError()
            }
            let value = identity.publicKeyRaw == device.publicKeyRaw ? Data([0]) : Data([1]) + identity.seed
            let sealed = try SealedEnvelope.sealFile(key: key, plaintext: value, label: label)
            try sealed.write(to: record, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        }
        // If interrupted after the rename, retry authenticates the same record
        // and finishes this independent loss check before allowing a join.
        try SealedMigrationPolicy.markSealed(label, key: key)
        return identity
    }

    private static func hasCompanions(_ file: URL) throws -> Bool {
        let entries = try FileManager.default.contentsOfDirectory(atPath: file.deletingLastPathComponent().path)
        let name = file.lastPathComponent
        return entries.contains {
            $0 == name + ".sealed-only" || $0 == name + ".tmp" ||
            $0.hasPrefix(name + ".corrupt-") || $0.hasPrefix(name + ".legacy-conflict-")
        }
    }

    private static func hasChat(in root: URL, room: String, key: Data) throws -> Bool {
        let chat = try SyncLocalStore.resolveFile(
            directory: root.appendingPathComponent("tacmap_chat", isDirectory: true),
            roomId: room, domain: .chat, dataKey: key)
        return try FileManager.default.fileExists(atPath: chat.path) || hasCompanions(chat)
            || SafeStore.wasSealedBefore(chat, label: "sync/chat/\(room)")
    }
}
