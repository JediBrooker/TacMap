package com.tacmap.sync

import com.tacmap.util.SafeStore
import com.tacmap.util.SealedEnvelope
import java.io.File
import java.math.BigInteger
import java.util.Base64
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SyncRoomSigningTest {
    private lateinit var h: SyncHarness
    private val other = "3:ZYXWVUTSRQPONMLK"

    @Before fun setup() {
        SyncHarness.installStoreKey()
        h = SyncHarness()
    }

    @After fun teardown() {
        h.close()
        SyncHarness.restoreStoreKey()
    }

    private fun hello(code: String = SyncHarness.CODE): Pair<String, String> {
        val count = h.transport.sockets.size
        h.join(code)
        assertEquals(count + 1, h.transport.sockets.size)
        val hello = h.completeHandshake()
        return hello.getString("pub") to hello.getString("vs")
    }

    private fun devicePublicKey(): String {
        val bytes = Base64.getDecoder().decode(h.preferences.getString("device_seed", null)!!)
        return SyncSigning.publicKey(SealedEnvelope.openFile(
            SafeStore.keyProvider.key(), bytes, "sync/deviceSeed")!!)
    }

    private fun replayFile(room: String = h.keys().roomId): File {
        val name = SyncIdentity.localStoreFileName(
            SafeStore.keyProvider.key(), room, SyncIdentity.LocalStoreDomain.REPLAY)!!
        return File(h.env.filesDir, "sync_replay/$name")
    }

    private fun signingFile(replay: File = replayFile()) = File(replay.parentFile, replay.name + ".signing-v1")

    private fun expectBlocked() {
        val count = h.transport.sockets.size
        h.join()
        assertEquals(count, h.transport.sockets.size)
        assertNull(h.manager.room.value)
        assertNotNull(h.manager.lastError.value)
        assertTrue(h.uncaught.isEmpty())
    }

    private fun installLegacySeed(): String {
        val seed = SyncSigning.generateSeed()
        val box = SealedEnvelope.sealFile(SafeStore.keyProvider.key(), seed, "sync/deviceSeed")
        h.preferences.edit().putString("device_seed", Base64.getEncoder().encodeToString(box)).commit()
        return SyncSigning.publicKey(seed)
    }

    private fun actor(pub: String) = SyncIdentity.actorId(h.keys().roomIdRaw, SyncIdentity.urlB64Decode(pub))

    @Test fun upgradePreservesDeviceActorEpochPendingPutAndTombstone() {
        val pub = installLegacySeed()
        val owner = actor(pub)
        val old = SyncReplayState(h.keys().roomId, h.env.filesDir)
        val epoch = old.reserveHelloEpoch(owner, pub, BigInteger.valueOf(100_000_000))!!
        val put = SyncIdentity.urlB64(ByteArray(32) { 1 })
        val del = SyncIdentity.urlB64(ByteArray(32) { 2 })
        val hash = "a".repeat(64)
        val putStamp = old.reserveLocalPut(put, owner, pub, hash)!!
        val delStamp = old.reserveLocalDelete(del, owner, pub)!!
        val (upgraded, next) = hello()
        assertEquals(pub, upgraded)
        assertTrue(next.take(16) > epoch)
        h.manager.leave()
        val reloaded = SyncReplayState(h.keys().roomId, h.env.filesDir)
        assertTrue(reloaded.load(owner, pub))
        assertEquals(putStamp, reloaded.recoverableLocalPut(put, owner, pub, hash))
        assertEquals(delStamp, reloaded.recoverableLocalDeletes(owner, pub).single().second)
        assertNotEquals(pub, hello(other).first)
        assertEquals(pub, hello().first)
    }

    @Test fun savedRoomNameAloneKeepsOriginalIdentity() {
        val pub = installLegacySeed()
        assertTrue(h.manager.updatePresenceConfig(h.manager.presenceConfig.copy(
            roomNamesById = mapOf(h.keys().roomId to "Existing"))))
        val (actorKey, stamp) = hello()
        assertEquals(pub, actorKey)
        assertEquals(SyncHarness.WALL_MS / 60_000L, stamp.take(16).toLong(16))
    }

    @Test fun selectionIsSealedBeforeSocketAndSurvivesAnInterruptedHandshake() {
        h.join()
        assertEquals(1, h.transport.sockets.size)
        val record = signingFile()
        assertFalse(record.name.contains(h.keys().roomId))
        val before = record.readBytes()
        assertTrue(SealedEnvelope.isSealedFile(before))
        h.manager.leave()
        val resumed = hello().second.take(16).toLong(16)
        assertEquals(SyncHarness.WALL_MS / 60_000L, resumed)
        assertArrayEquals(before, record.readBytes())
    }

    @Test fun unwritableIdentityPathStopsBeforeSocketAndRetryWorks() {
        val pub = installLegacySeed()
        val record = signingFile()
        assertTrue(record.mkdirs())
        expectBlocked()
        assertTrue(record.delete())
        assertNotEquals(pub, hello().first)
    }

    @Test fun corruptSwappedOrMissingRecordNeverFallsBackToDevice() {
        val (a, _) = hello()
        hello(other)
        h.manager.leave()
        val record = signingFile()
        val original = record.readBytes()
        val swapped = signingFile(replayFile(h.keys(other).roomId)).readBytes()
        for (invalid in listOf(byteArrayOf(1, 2, 3), swapped)) {
            record.writeBytes(invalid)
            expectBlocked()
            assertArrayEquals(invalid, record.readBytes())
        }
        assertTrue(record.delete())
        expectBlocked()
        assertFalse(record.exists())
        record.writeBytes(original)
        assertEquals(a, hello().first)
    }

    @Test fun lockedStoreAndMissingReplayCannotResetAnEpoch() {
        val (a, epoch) = hello()
        h.manager.leave()
        val file = replayFile()
        val bytes = file.readBytes()
        val provider = SafeStore.keyProvider
        SafeStore.keyProvider = SafeStore.KeyProvider { throw com.tacmap.util.DataKey.LockedException() }
        try { expectBlocked() } finally { SafeStore.keyProvider = provider }
        assertTrue(file.delete())
        expectBlocked()
        file.writeBytes(bytes)
        val (again, next) = hello()
        assertEquals(a, again)
        assertTrue(next > epoch)
    }

    @Test fun legacyReplayWriterCannotEraseScopedIdentity() {
        val (a, epoch) = hello()
        h.manager.leave()
        val legacy = devicePublicKey()
        val old = SyncReplayState(h.keys().roomId, h.env.filesDir)
        val id = actor(legacy)
        assertTrue(old.load(id, legacy))
        assertNotNull(old.reserveHelloEpoch(id, legacy))
        val (again, next) = hello()
        assertEquals(a, again)
        assertTrue(next > epoch)
        assertEquals(legacy, devicePublicKey())
    }

    @Test fun restoreBothRoomsAndCleanInstallHaveDifferentOutcomes() {
        val (a, _) = hello()
        val (b, _) = hello(other)
        h.manager.leave()
        val original = h
        h = SyncHarness()
        h.preferences.edit().putString("device_seed", original.preferences.getString("device_seed", null)).commit()
        File(original.env.filesDir, "sync_replay").copyRecursively(File(h.env.filesDir, "sync_replay"))
        original.close()
        assertEquals(a, hello().first)
        assertEquals(b, hello(other).first)
        h.close()
        h = SyncHarness()
        assertNotEquals(a, hello().first)
    }

    @Test fun partialRestoreOfSignedReplayWithoutRecordOrLedgerIsBlocked() {
        hello()
        h.manager.leave()
        replayFile().parentFile!!.listFiles()!!.filter { it != replayFile() }.forEach { assertTrue(it.delete()) }
        SyncHarness.resetStoreLedger()
        expectBlocked()
    }

    @Test fun newRoomsHaveDistinctPublicKeysAndResumeTheirOwnEpochs() {
        val (a, epoch) = hello()
        val (b, _) = hello(other)
        assertNotEquals(a, b)
        assertNotEquals(a, devicePublicKey())
        assertNotEquals(b, devicePublicKey())
        h.manager.leave()
        val (again, next) = hello()
        assertEquals(a, again)
        assertEquals(epoch.take(16).toLong(16) + 1, next.take(16).toLong(16))
        assertEquals(b, hello(other).first)
    }

    @Test fun missingDeviceSeedAfterReplayCannotSilentlyCreateAnotherMember() {
        hello()
        h.manager.leave()
        h.preferences.edit().remove("device_seed").commit()
        h.join()
        assertNull(h.manager.room.value)
        assertEquals(1, h.transport.sockets.size)
        assertNotNull(h.manager.lastError.value)
        assertFalse(h.preferences.contains("device_seed"))
    }
}
