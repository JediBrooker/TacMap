package com.tacmap.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.tacmap.localization.DisplayFormat
import com.tacmap.localization.L10n
import com.tacmap.localization.Messages
import com.tacmap.models.SavedTrack
import com.tacmap.models.SavedTrack.Status
import com.tacmap.models.SavedTrackStore
import com.tacmap.models.TrackPoint
import com.tacmap.models.TrackRecorder
import com.tacmap.ui.AlertDialog
import com.tacmap.ui.ModalBottomSheet
import java.util.Date

/** Selecting an earlier outing never replaces the trail on the map. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SavedTracksSheet(
    recorder: TrackRecorder,
    isFullVersion: Boolean,
    onLockedExport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val saved by recorder.savedTracks.collectAsState()
    val current by recorder.currentTrack.collectAsState()
    val recording by recorder.isRecording.collectAsState()
    val saving by recorder.savingTrack.collectAsState()
    val canExport by recorder.canExportTrack.collectAsState()
    val blocked by recorder.currentTrackBlocked.collectAsState()
    val archiveWarning by recorder.archiveWarning.collectAsState()
    val unreadableTracks by recorder.unreadableTracks.collectAsState()
    val loaded by recorder.libraryLoaded.collectAsState()
    var pendingRemoval by remember { mutableStateOf<SavedTrack?>(null) }
    var pendingUnreadable by remember { mutableStateOf<SavedTrackStore.Unreadable?>(null) }
    var pendingCurrentDiscard by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<List<TrackPoint>?>(null) }

    fun export(track: SavedTrack) {
        if (!isFullVersion) {
            onDismiss()
            onLockedExport()
            return
        }
        busy = track.id
        recorder.loadForExport(track) {
            busy = null
            preview = it
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                Messages.fieldTracks(),
                modifier = Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            TextButton(onClick = onDismiss) { Text(L10n.text("Done")) }
        }
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp)) {
            if (saving) {
                item { Text(Messages.fieldSaving(), Modifier.padding(vertical = 12.dp)) }
            } else {
                if (blocked) {
                    // the current log didnt verify. if part of it can be salvaged its the row below
                    item {
                        Text(
                            if (canExport) Messages.trackPartialRecovered() else Messages.trackUnreadable(),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        Row {
                            TextButton(onClick = recorder::retrySavedTracks) { Text(L10n.text("Retry")) }
                            // nothing exportable = no row to hang the delete on, so it lives here
                            if (!canExport) {
                                TextButton(onClick = { pendingCurrentDiscard = true }) {
                                    Text(L10n.text("Discard"), color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
                if (archiveWarning) {
                    item {
                        Text(
                            Messages.fieldArchiveWarning(),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        TextButton(onClick = recorder::retrySavedTracks) { Text(L10n.text("Retry")) }
                    }
                }
                if (!blocked && !archiveWarning && saved.isEmpty() && current == null) {
                    item {
                        // until the folder has been read once we dont know its empty
                        if (!loaded && !recording) {
                            CircularProgressIndicator(Modifier.padding(vertical = 20.dp).size(24.dp))
                        } else {
                            Text(
                                if (recording) Messages.fieldNoFix() else Messages.fieldNoTracks(),
                                Modifier.padding(vertical = 20.dp),
                            )
                        }
                    }
                }
            }
            val active = current?.takeIf { recording && it.status == Status.Recording && canExport }
            if (active != null) {
                item(key = active.id) {
                    TrackRow(active, isFullVersion, busy, onExport = { export(active) })
                }
            }
            items(saved, key = { it.id }) { track ->
                if (track.id != current?.id || canExport) {
                    TrackRow(
                        track = track,
                        isFullVersion = isFullVersion,
                        busy = busy,
                        onExport = { export(track) },
                        onDiscard = { pendingRemoval = track },
                    )
                }
            }
            if (!saving) {
                items(unreadableTracks, key = { "unreadable:" + it.name }) { entry ->
                    UnreadableRow(entry, busy, onDiscard = { pendingUnreadable = entry })
                }
            }
        }
    }

    pendingRemoval?.let { track ->
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text(L10n.text("Discard saved track?")) },
            text = {
                // a log that only partly read loses more than the points it lists
                val detail = if (blocked && track.id == current?.id) Messages.trackDiscardWarning()
                    else Messages.recordingDiscardSaved(DisplayFormat.number(track.pointCount.toDouble(), 0))
                Text(DisplayFormat.dateTime(Date(track.startEpochMs)) + "\n" + detail)
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRemoval = null
                    busy = track.id
                    recorder.removeSavedTrack(track) { busy = null }
                }) { Text(L10n.text("Discard"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoval = null }) { Text(L10n.text("Cancel")) }
            },
        )
    }
    if (pendingCurrentDiscard) {
        AlertDialog(
            onDismissRequest = { pendingCurrentDiscard = false },
            title = { Text(L10n.text("Discard saved track?")) },
            text = { Text(Messages.trackDiscardWarning()) },
            confirmButton = {
                TextButton(onClick = {
                    pendingCurrentDiscard = false
                    recorder.discard()
                }) { Text(L10n.text("Discard"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingCurrentDiscard = false }) { Text(L10n.text("Cancel")) }
            },
        )
    }
    pendingUnreadable?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingUnreadable = null },
            title = { Text(L10n.text("Discard saved track?")) },
            text = {
                Text(DisplayFormat.dateTime(Date(entry.modifiedEpochMs)) + "\n" + Messages.trackDiscardWarning())
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingUnreadable = null
                    busy = entry.name
                    recorder.removeUnreadableTrack(entry) { busy = null }
                }) { Text(L10n.text("Discard"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingUnreadable = null }) { Text(L10n.text("Cancel")) }
            },
        )
    }
    if (isFullVersion) preview?.let { points ->
        GpxExportPreviewDialog(points = points, onDismiss = { preview = null })
    }
}

/** An archived log that wont open. No summary to show, so the files own date has to do. */
@Composable
private fun UnreadableRow(entry: SavedTrackStore.Unreadable, busy: String?, onDiscard: () -> Unit) {
    val title = Messages.trackUnreadableRow()
    val date = DisplayFormat.dateTime(Date(entry.modifiedEpochMs))
    val discardLabel = L10n.text("Discard")
    HorizontalDivider()
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Column(
            Modifier.semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.ErrorOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(date, style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = onDiscard,
                enabled = busy == null,
                modifier = Modifier.semantics { contentDescription = "$discardLabel, $title, $date" },
            ) {
                Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                Text(discardLabel, Modifier.padding(start = 8.dp), color = MaterialTheme.colorScheme.error)
            }
            if (entry.name == busy) CircularProgressIndicator(Modifier.size(20.dp))
        }
    }
}

@Composable
private fun TrackRow(
    track: SavedTrack,
    isFullVersion: Boolean,
    busy: String?,
    onExport: () -> Unit,
    onDiscard: (() -> Unit)? = null,
) {
    val date = DisplayFormat.dateTime(Date(track.startEpochMs))
    val seconds = track.durationMillis / 1000
    val duration = String.format(DisplayFormat.currentLocale, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    val (status, icon) = when (track.status) {
        Status.Recording -> Messages.fieldActive() to Icons.Default.FiberManualRecord
        Status.Saved -> Messages.fieldSaved() to Icons.Default.CheckCircle
        Status.Recovered -> Messages.fieldRecovered() to Icons.Default.History
    }
    HorizontalDivider()
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Column(
            Modifier.semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(date, style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(status, style = MaterialTheme.typography.labelLarge)
                Text(Messages.trackRecordedCount(track.pointCount), style = MaterialTheme.typography.bodySmall)
            }
            TrackMetric(Messages.fieldDuration(), duration)
            TrackMetric(Messages.fieldDistance(), DisplayFormat.distance(track.distanceMetres))
        }
        val exportLabel = L10n.text("Export GPX")
        val exportDescription = if (isFullVersion) exportLabel else Messages.viewerLockedRowHint(exportLabel)
        val discardLabel = L10n.text("Discard")
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = onExport,
                enabled = busy == null,
                modifier = Modifier.weight(1f).semantics { contentDescription = "$exportDescription, $date" },
            ) {
                Icon(if (isFullVersion) Icons.Default.Share else Icons.Default.Lock, contentDescription = null)
                Text(exportLabel, Modifier.padding(start = 8.dp))
            }
            if (track.id == busy) CircularProgressIndicator(Modifier.size(20.dp))
            if (onDiscard != null) {
                TextButton(
                    onClick = onDiscard,
                    enabled = busy == null,
                    modifier = Modifier.weight(1f).semantics { contentDescription = "$discardLabel, $date" },
                ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    Text(discardLabel, Modifier.padding(start = 8.dp), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun TrackMetric(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value)
    }
}
