package com.tacmap.sync

import com.tacmap.util.SafeStore
import com.tacmap.util.SealedEnvelope
import java.io.File
import java.math.BigInteger
import java.security.SecureRandom

/** One signing key for every signed frame in the current membership. */
internal class SyncSigningIdentity(
    val seed: ByteArray,
    // Only populated while generating a room key. Never inferred on restore.
    val initialRoomEpoch: BigInteger? = null,
) {
    init { require(seed.size == 32) }

    val publicKey = SyncSigning.publicKey(seed)
    val publicKeyRaw = SyncIdentity.urlB64Decode(publicKey)

    fun clear() {
        seed.fill(0)
        publicKeyRaw.fill(0)
    }

    companion object {
        /** A partial restore must never manufacture a replacement device identity. */
        fun hasLocalHistory(root: File): Boolean = listOf("sync_replay", "tacmap_chat").any {
            val directory = File(root, it)
            directory.exists() && directory.list()?.isEmpty() != true
        }

        /**
         * Called under replay persistenceOrder, before opening a socket. Keep
         * the record separate so an older client rewriting replay preserves it.
         * The v1 label binds both room and original device. The payload is a
         * single legacy tag (0), or a room tag (1) and an independent seed.
         */
        fun loadV3(
            device: SyncSigningIdentity, keys: SyncCrypto.V3RoomKeys, replay: SyncReplayState,
            knownName: Boolean,
        ): SyncSigningIdentity {
            val file = checkNotNull(replay.stateFile())
            val record = SyncLocalStore.signingFile(file)
            val label = "sync/signing/v1/${keys.roomId}/${device.publicKey}"
            val hasReplay = file.exists()
            if (!hasReplay) {
                // A missing replay file must not restart the session counter.
                check(!hasHistory(file, "sync/room/${keys.roomId}"))
            }
            val exists = record.exists()
            val identity = if (exists) {
                check(record.length() <= 256)
                val key = SafeStore.keyProvider.key()
                val value = try {
                    checkNotNull(SealedEnvelope.openFile(key, record.readBytes(), label))
                } finally {
                    key.fill(0)
                }
                try {
                    when {
                        value.size == 1 && value[0] == 0.toByte() -> device
                        value.size == 33 && value[0] == 1.toByte() -> SyncSigningIdentity(value.copyOfRange(1, 33))
                        else -> throw IllegalStateException()
                    }
                } finally {
                    value.fill(0)
                }
            } else {
                check(!hasHistory(record, label))
                val root = checkNotNull(file.parentFile?.parentFile)
                if (hasReplay || knownName || hasChat(root, keys.roomId)) device
                else SyncSigningIdentity(
                    SyncSigning.generateSeed(),
                    initialRoomEpoch = BigInteger.valueOf(SecureRandom().nextInt(0x00ff_ffff) + 1L),
                )
            }
            try {
                val actor = SyncIdentity.actorId(keys.roomIdRaw, identity.publicKeyRaw)
                check(replay.load(actor, identity.publicKey, file))
                if (!exists) {
                    // A restored replay can outlive both the signing record and
                    // the device-only ledger. Require a matching former pin.
                    check(!replay.hasSessionHistory || replay.getPinnedPubkey(actor) == identity.publicKey)
                    val value = if (identity === device) byteArrayOf(0) else byteArrayOf(1) + identity.seed
                    try {
                        SafeStore.writeAtomically(record, label, value)
                    } finally {
                        value.fill(0)
                    }
                } else if (!SafeStore.isSealedOnlyAuthenticated(label)) {
                    SafeStore.markSealedOnlyAuthenticated(label)
                }
                return identity
            } catch (e: Throwable) {
                identity.clear()
                throw e
            }
        }

        private fun hasHistory(file: File, label: String): Boolean =
            file.exists() || SafeStore.wasWritten(file) || SafeStore.isSealedOnlyAuthenticated(label) ||
                checkNotNull(file.parentFile?.list()).any {
                    it.startsWith(file.name + ".corrupt-") || it.startsWith(file.name + ".legacy-conflict-") ||
                        it == file.name + ".tmp"
                }

        private fun hasChat(root: File, room: String): Boolean {
            val key = SafeStore.keyProvider.key()
            val file = try {
                SyncLocalStore.resolveFile(File(root, "tacmap_chat"), room, SyncIdentity.LocalStoreDomain.CHAT, key)
            } finally {
                key.fill(0)
            }
            return hasHistory(file, "sync/chat/$room")
        }
    }
}
