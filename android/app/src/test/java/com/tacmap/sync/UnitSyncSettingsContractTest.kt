package com.tacmap.sync

import com.tacmap.settings.BackgroundUnitSyncInterval
import com.tacmap.settings.OpsecSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UnitSyncSettingsContractTest {
    @Test
    fun neitherPlatformExposesManualRelayControls() {
        for (path in listOf(
            "android/app/src/main/java/com/tacmap/map/OpsecSettingsDialog.kt",
            "ios/TacticalMaps/App/OpsecSettingsView.swift",
        )) {
            val screen = sourceText(path)
            for (removedControl in listOf("relayDraft", "Save relay", "Unit Sync relay", "wss://", "Custom relays")) {
                assertFalse("$path exposes $removedControl", screen.contains(removedControl))
            }
        }
    }

    @Test
    fun backgroundLocationDefaultsOffAndCadenceChoicesRoundTripByMinutes() {
        assertFalse(OpsecSettings.DEFAULT_BACKGROUND_UNIT_SYNC_LOCATION)
        assertEquals(BackgroundUnitSyncInterval.FIFTEEN_MINUTES, BackgroundUnitSyncInterval.DEFAULT)
        assertEquals(
            listOf(1, 5, 15, 30, 60),
            BackgroundUnitSyncInterval.entries.map { it.minutes },
        )
        assertEquals(
            listOf(
                "Every minute",
                "Every 5 minutes",
                "Every 15 minutes",
                "Every 30 minutes",
                "Every 60 minutes",
            ),
            BackgroundUnitSyncInterval.entries.map { it.displayName },
        )

        BackgroundUnitSyncInterval.entries.forEach { interval ->
            assertEquals(interval, BackgroundUnitSyncInterval.fromPersisted(interval.minutes))
        }
        assertEquals(
            BackgroundUnitSyncInterval.DEFAULT,
            BackgroundUnitSyncInterval.fromPersisted(-1),
        )
    }

    @Test
    fun v3RequiresConsentUntilBothLocationSettingsAreEnabledButV2NeverDoes() {
        assertTrue(UnitSyncJoinGate.requiresConsent("3:room", false, false))
        assertTrue(UnitSyncJoinGate.requiresConsent(" 3:room ", true, false))
        assertTrue(UnitSyncJoinGate.requiresConsent("3:room", false, true))
        assertFalse(UnitSyncJoinGate.requiresConsent("3:room", true, true))

        assertFalse(UnitSyncJoinGate.requiresConsent("2:legacy", false, false))
        assertFalse(UnitSyncJoinGate.requiresConsent("invalid", false, false))
    }

    @Test
    fun aLegacyCodeShowsTheRedWarningThenWhatMixedVersionsCost() {
        // gap-v2-room-2x-interop-3: under the LEGACY ROOM line, in the join form while a 2: code
        // is typed and in the joined room section
        val catalog = org.json.JSONObject(sourceText("localization/catalog.json"))
        val mixedVersions = catalog.getJSONObject("sync_legacy_room_mixed_versions").getString("en")
        val expected = listOf("LEGACY ROOM: weaker replay, identity, and metadata protections.", mixedVersions)
        assertEquals(expected, LegacyRoomCopy.lines("2:ABCDEFGHJKMNPQRS"))
        assertEquals(expected, LegacyRoomCopy.lines("  2:typed with spaces "))
        assertTrue(mixedVersions.contains("3:"))
        for (code in listOf(null, "", "   ", "3:ABCDEFGHJKMNPQRS", "2", "3:2:", "x2:abc")) {
            assertEquals("$code", emptyList<String>(), LegacyRoomCopy.lines(code))
        }

        val syncDialog = sourceText("android/app/src/main/java/com/tacmap/sync/SyncDialog.kt")
        assertTrue(syncDialog.contains("LegacyRoomLines(joinedRoom)"))
        assertTrue(syncDialog.contains("LegacyRoomLines(code)"))
        // one copy of the red line left, the helper's
        assertEquals(1, Regex("LEGACY ROOM: weaker").findAll(syncDialog).count())
        assertTrue(syncDialog.contains("Text(lines[1], fontSize = 12.sp, color = Color.Gray)"))
    }

    @Test
    fun consentCopyNamesBothPersistentControlsAndSelectedCadence() {
        val message = unitSyncJoinConsentMessage(BackgroundUnitSyncInterval.THIRTY_MINUTES)

        assertTrue(message.contains("Share my location"))
        assertTrue(message.contains("Background Unit Sync location"))
        assertTrue(message.contains("When Location access is allowed"))
        assertTrue(message.contains("approximately every 30 minutes while the screen is off"))
    }

    @Test
    fun productionUiExposesAndPersistsTheSettingsBeforeJoining() {
        val settings = sourceText(
            "android/app/src/main/java/com/tacmap/settings/OpsecSettings.kt"
        )
        val opsecDialog = sourceText(
            "android/app/src/main/java/com/tacmap/map/OpsecSettingsDialog.kt"
        )
        val syncDialog = sourceText(
            "android/app/src/main/java/com/tacmap/sync/SyncDialog.kt"
        )
        val syncManager = sourceText(
            "android/app/src/main/java/com/tacmap/sync/SyncManager.kt"
        )
        val durableCommit = sourceText(
            "android/app/src/main/java/com/tacmap/util/DurablePreferenceCommit.kt"
        )

        assertTrue(settings.contains("putBoolean(key, value)"))
        assertTrue(settings.contains("putInt(KEY_BACKGROUND_UNIT_SYNC_INTERVAL_MINUTES, value.minutes)"))
        assertTrue(settings.contains("DurablePreferenceCommit.preferences"))
        assertTrue(durableCommit.contains("commit = { preferences.edit().let(mutate).commit() }"))
        assertTrue(durableCommit.contains("rollback = { snapshot -> snapshot.restore(preferences) }"))
        assertTrue(durableCommit.contains("editor.apply()"))
        assertTrue(opsecDialog.contains("\"Background Unit Sync location\""))
        assertTrue(opsecDialog.contains("\"Screen-off update interval\""))
        assertTrue(opsecDialog.contains("enabled = backgroundUnitSyncLocation"))
        assertTrue(opsecDialog.contains("near-real-time (about every 5 seconds)"))
        assertTrue(opsecDialog.contains("only screen-off background updates"))

        val consentBlock = syncDialog.indexOf("pendingJoinCode?.let")
        val persistBackground = syncDialog.indexOf(
            "opsec.setBackgroundUnitSyncLocation(true)",
            startIndex = consentBlock,
        )
        val enableShare = syncDialog.indexOf("shareLocation = true", startIndex = persistBackground)
        val persistShare = syncDialog.indexOf("if (!commitConfig())", startIndex = enableShare)
        val join = syncDialog.indexOf("manager.join(pendingCode)", startIndex = persistShare)
        assertTrue(consentBlock >= 0)
        assertTrue(enableShare >= 0)
        assertTrue(enableShare > persistBackground)
        assertTrue(persistShare > enableShare)
        assertTrue(join > persistShare)
        assertTrue(syncDialog.contains("Text(L10n.text(\"Enable & Join\"))"))
        assertTrue(syncDialog.contains("Text(L10n.text(\"Cancel\"))"))
        assertTrue(syncManager.contains("@Volatile\n    var presenceConfig"))
        assertTrue(syncManager.contains("synchronized(presenceConfigLock)"))
        assertTrue(syncManager.contains("sendPresenceFrameIfConfigCurrent(cfg, frame)"))
    }

    @Test
    fun screenOffRuntimeAndLocationForegroundServiceAreWiredFailClosed() {
        val activity = sourceText(
            "android/app/src/main/java/com/tacmap/app/MainActivity.kt"
        )
        val mapScreen = sourceText(
            "android/app/src/main/java/com/tacmap/map/MapScreen.kt"
        )
        val manifest = sourceText("android/app/src/main/AndroidManifest.xml")
        val service = sourceText(
            "android/app/src/main/java/com/tacmap/sync/BackgroundUnitSyncLocationService.kt"
        )
        val manager = sourceText(
            "android/app/src/main/java/com/tacmap/sync/SyncManager.kt"
        )

        val pause = activity.indexOf("unitSyncRuntime.onActivityPausing()")
        val keyLock = activity.indexOf("DataKey.lock()", startIndex = pause)
        assertTrue(pause >= 0)
        assertTrue(keyLock > pause)
        assertTrue(mapScreen.contains("unitSyncRuntime.acquireForeground("))
        assertTrue(mapScreen.contains("DisposableEffect(unitSyncLease)"))
        assertTrue(mapScreen.contains("unitSyncRuntime.releaseScreen(unitSyncLease)"))

        assertTrue(manifest.contains("com.tacmap.sync.BackgroundUnitSyncLocationService"))
        assertTrue(manifest.contains("android:foregroundServiceType=\"location\""))
        assertFalse(manifest.contains("android.permission.ACCESS_BACKGROUND_LOCATION"))
        assertTrue(service.contains("return START_NOT_STICKY"))
        assertTrue(service.contains("LocationManager.GPS_PROVIDER"))
        assertTrue(service.contains("Stop sharing"))

        assertTrue(manager.contains("if (backgroundPresenceOnly || awaitingForegroundStores)"))
        assertTrue(manager.contains("val alreadyRestricted = backgroundPresenceOnly && awaitingForegroundStores"))
        assertTrue(manager.contains("PresenceRetentionV3.SIGNATURE_KIND"))
        assertTrue(manager.contains("PresenceRetentionV3.SIGNATURE_FIELD"))
    }

    @Test
    fun pauseDrainsSealedWritesBeforeTheKeyLockAndOnlyAnExplicitUnlockReopensIt() {
        val activity = sourceText(
            "android/app/src/main/java/com/tacmap/app/MainActivity.kt"
        )
        val runtime = sourceText(
            "android/app/src/main/java/com/tacmap/sync/UnitSyncRuntime.kt"
        )

        // lockForBackground: Unit Sync pauses (and drains) before the DEK locks
        val lockForBackground = activity.indexOf("private fun lockForBackground()")
        val pausing = activity.indexOf("unitSyncRuntime.onActivityPausing()", startIndex = lockForBackground)
        val keyLock = activity.indexOf("DataKey.lock()", startIndex = pausing)
        assertTrue(lockForBackground >= 0)
        assertTrue(pausing > lockForBackground)
        assertTrue(keyLock > pausing)
        // The pause rides inside the recorder's lock sequence, thats what lets a recording
        // start that got ready during the drain still be taken over. Nothing in the Activity
        // gets to settle or lock the recorder around it
        val recorderSequence = activity.indexOf("trackRecorder.settleAroundLock(", startIndex = lockForBackground)
        assertTrue(recorderSequence > lockForBackground)
        assertTrue(pausing > recorderSequence)
        assertFalse(activity.contains(".onMissionKeyLock("))
        assertFalse(activity.contains(".settlePendingStart("))

        // onActivityPausing waits for the worker on every path, after the manager has paused
        val onPausing = runtime.indexOf("fun onActivityPausing()")
        val pause = runtime.indexOf("pauseForKeyLock(current)", startIndex = onPausing)
        val drain = runtime.indexOf(
            "current.awaitPersistenceWorkerIdle(SyncManager.KEY_LOCK_DRAIN_MS)",
            startIndex = pause,
        )
        val pauseBody = runtime.indexOf("private fun pauseForKeyLock(", startIndex = onPausing)
        assertTrue(onPausing >= 0)
        assertTrue(pause > onPausing)
        assertTrue(drain > pause)
        assertTrue("drain sits in onActivityPausing itself", drain < pauseBody)

        // after the relock a plain key() is refused, so every foreground unlock is explicit
        assertFalse(activity.contains("DataKey.key()"))
        assertTrue(activity.contains("runCatching { DataKey.unlock(); true }"))
        assertTrue(activity.contains("runCatching { DataKey.unlock() }"))
    }

    private fun sourceText(relativePath: String): String {
        var directory = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(8) {
            val source = File(directory, relativePath)
            if (source.exists()) return source.readText()
            directory = directory.parentFile ?: return@repeat
        }
        error("Could not locate $relativePath")
    }
}
