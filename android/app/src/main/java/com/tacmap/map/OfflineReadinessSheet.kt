package com.tacmap.map

import android.location.Location
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.tacmap.localization.L10n
import com.tacmap.localization.Messages
import com.tacmap.models.TrackRecorder
import com.tacmap.sync.SyncManager
import com.tacmap.ui.ModalBottomSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun OfflineMapPrompt(
    modifier: Modifier,
    /** goes on the card itself, modifier is for the slot it's centred in */
    cardModifier: Modifier = Modifier,
    onAdd: () -> Unit,
    onSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            cardModifier.widthIn(max = 280.dp)
                .background(Color.Black.copy(alpha = 0.85f), shape)
                .border(1.dp, Color.White.copy(alpha = 0.15f), shape)
                .padding(start = 4.dp, top = 4.dp, bottom = 4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onAdd,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    contentPadding = PaddingValues(4.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8CF28C), contentColor = Color.Black)
                ) {
                    Text(Messages.fieldAddMap(), textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = Messages.fieldClosePrompt(), tint = Color.White)
                }
            }
            if (LocalConfiguration.current.screenHeightDp >= 500) {
                TextButton(
                    onClick = onSettings,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp)
                ) {
                    Text(Messages.fieldMapSettings(), textAlign = TextAlign.Center, color = Color.White)
                }
            }
        }
    }
}

internal enum class FieldDestination { AddMap, Layers, Location, Tracks, Settings, Sync }

/** Only existing local state is inspected. No permission requests or network probes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OfflineReadinessSheet(
    coverage: OfflineCoverage,
    mapName: String,
    fix: Location?,
    recorder: TrackRecorder,
    onlineMaps: Boolean,
    onlineLookups: Boolean,
    sync: SyncManager,
    backgroundLocation: Boolean,
    onOpen: (FieldDestination) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val space by produceState<Long?>(null) {
        value = withContext(Dispatchers.IO) {
            runCatching { android.os.StatFs(context.filesDir.path).availableBytes }.getOrNull()
        }
    }
    val active by recorder.isRecording.collectAsState()
    val saving by recorder.savingTrack.collectAsState()
    val recovered by recorder.recovered.collectAsState()
    val damaged by recorder.hasUnreadableTracks.collectAsState()
    val tracksLoaded by recorder.libraryLoaded.collectAsState()
    val error by recorder.persistError.collectAsState()
    val status by sync.status.collectAsState()
    val room by sync.room.collectAsState()
    val tracks = when {
        saving -> Messages.fieldSaving()
        active -> Messages.fieldActive()
        recovered || damaged || error != null -> Messages.fieldCheckTrack()
        // the saved folder hasnt been looked at yet, so "nothing needs attention" would be a guess
        !tracksLoaded -> Messages.fieldUnknown()
        else -> Messages.fieldNoPending()
    }
    val connection = when {
        status == SyncManager.Status.CONNECTED -> Messages.fieldSyncActive()
        room == null -> Messages.fieldSyncIdle()
        else -> Messages.fieldSyncWaiting()
    }
    val goSettings = { onOpen(FieldDestination.Settings) }
    val goSync = { onOpen(FieldDestination.Sync) }
    fun flag(enabled: Boolean) = if (enabled) Messages.fieldOn() else Messages.fieldOff()

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(Messages.fieldReadiness(), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Close, contentDescription = L10n.text("Close"))
            }
        }
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            FieldRow(Messages.fieldMap(), coverage.label) {
                onOpen(if (coverage == OfflineCoverage.None) FieldDestination.AddMap else FieldDestination.Layers)
            }
            if (coverage != OfflineCoverage.None) {
                Text(mapName, Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall)
            }
            Text(Messages.fieldMapNote(), Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider()
            FixRow(fix) { onOpen(FieldDestination.Location) }
            // same size rule as the import screens, so it follows the app language
            FieldRow(Messages.fieldSpace(), space?.let { ImportUiRules.byteText(it) }
                ?: Messages.fieldUnknown()) { onOpen(FieldDestination.Layers) }
            FieldRow(Messages.fieldTracks(), tracks) { onOpen(FieldDestination.Tracks) }
            HorizontalDivider()
            Text(Messages.fieldNetwork(), Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            FieldRow(Messages.fieldBasemaps(), flag(onlineMaps), goSettings)
            FieldRow(Messages.fieldLookups(), flag(onlineLookups), goSettings)
            FieldRow(L10n.text("Unit Sync"), connection, goSync)
            FieldRow(Messages.fieldSyncSharing(), flag(sync.presenceConfig.shareLocation), goSync)
            FieldRow(Messages.fieldBackground(), flag(backgroundLocation), goSettings)
        }
    }
}

@Composable
private fun FixRow(fix: Location?, open: () -> Unit) {
    val state by produceState<FieldFix>(FieldFix.Missing, fix) {
        if (fix == null || !fix.hasAccuracy() || fix.elapsedRealtimeNanos <= 0L ||
            fix.latitude !in -90.0..90.0 || fix.longitude !in -180.0..180.0) {
            value = FieldFix.Missing
            return@produceState
        }
        while (true) {
            val age = (SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos) / 1e9
            value = FieldFix.read(age, fix.accuracy.toDouble())
            delay(1000)
        }
    }
    FieldRow(Messages.fieldFix(), state.label, open.takeIf { state.offersLocationAction })
}

/** A row with nothing to open is just read out as one line, no arrow and no tap. */
@Composable
private fun FieldRow(title: String, detail: String, open: (() -> Unit)?) {
    val row = if (open != null) Modifier.clickable(role = Role.Button, onClick = open)
        else Modifier.semantics(mergeDescendants = true) {}
    Row(
        Modifier.fillMaxWidth().then(row)
            .heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
    }
}
