package com.tacmap.map

import com.tacmap.localization.Messages
import com.tacmap.localization.L10n

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import com.tacmap.ui.AlertDialog
import com.tacmap.ui.ModalBottomSheet
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import com.tacmap.drawings.DrawingFeature
import com.tacmap.drawings.DrawingLayer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import com.tacmap.billing.FeatureGate
import com.tacmap.calibration.BasemapStyle
import com.tacmap.calibration.PdfMapSource
import com.tacmap.localization.DisplayFormat

private data class PendingLayerVisibilityMutation(
    val message: String,
    val retry: () -> DrawingMutationUiResult,
)

/** the Layers subtitle under a PDF, by where its placement came from (L2, same as iOS georefLabel) */
internal enum class PdfGeorefLabel { ADOBE_VP, LGI_DICT, MANUAL, PROVISIONAL }

/** no placement at all reads as provisional, iOS always has one and it's .provisional there */
internal fun pdfGeorefLabel(origin: com.tacmap.calibration.GeorefOrigin?): PdfGeorefLabel = when (origin) {
    com.tacmap.calibration.GeorefOrigin.ADOBE_VP -> PdfGeorefLabel.ADOBE_VP
    com.tacmap.calibration.GeorefOrigin.LGI_DICT -> PdfGeorefLabel.LGI_DICT
    com.tacmap.calibration.GeorefOrigin.FIDUCIARIES -> PdfGeorefLabel.MANUAL
    com.tacmap.calibration.GeorefOrigin.PROVISIONAL, null -> PdfGeorefLabel.PROVISIONAL
}

/**
 * Overlay + label toggles, plus imported-map management. Opened from
 * "Layers" menu row - mirrors iOS so toggles live here instead of
 * cluttering the hamburger menu.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LayersSheet(
    symbologyVisible: Boolean,
    drawingsVisible: Boolean,
    mgrsGridVisible: Boolean,
    hundredMetreGridVisible: Boolean,
    userLocationVisible: Boolean,
    unitLabelsVisible: Boolean,
    unitAmplifiersVisible: Boolean,
    taskLabelsVisible: Boolean,
    drawingLabelsVisible: Boolean,
    terrainHeatmapVisible: Boolean,
    onMgrsGridChange: (Boolean) -> Unit,
    onHundredMetreGridChange: (Boolean) -> Unit,
    onSymbologyVisibleChange: (Boolean) -> Unit,
    onDrawingsVisibleChange: (Boolean) -> Unit,
    onUserLocationChange: (Boolean) -> Unit,
    onTerrainHeatmapChange: (Boolean) -> Unit,
    onUnitLabelsChange: (Boolean) -> Unit,
    onUnitAmplifiersChange: (Boolean) -> Unit,
    onTaskLabelsChange: (Boolean) -> Unit,
    onDrawingLabelsChange: (Boolean) -> Unit,
    drawingLayers: List<DrawingLayer>,
    drawingFeatures: List<DrawingFeature>,
    onSetLayerVisible: (String, Boolean) -> DrawingMutationUiResult,
    activeBaseMap: BasemapStyle?,
    onSelectBaseMap: (BasemapStyle) -> Unit,
    /** 3.1 free viewer: Esri rows show a lock and go to [onLockedBaseMap] instead of selecting */
    isFullVersion: Boolean = true,
    onLockedBaseMap: (BasemapStyle) -> Unit = {},
    importedMaps: ImportedMapsUi,
    onImportedMapTap: (ImportedMapRowUi) -> Unit,
    onImportedMapAction: (ImportedMapRowUi, com.tacmap.calibration.EntryMenuAction) -> Unit,
    /**
     * the PDF on screen (WP2 block, M15): Show Imported Map, the failed row with Try Again
     * and its offline tiles. null for anything else. Delete, Calibrate and the rest live on
     * its row in Imported maps
     */
    pdfMap: com.tacmap.calibration.PdfMapSource? = null,
    /** OD-F10: a hand calibrated PDF's state label, replaces the georef origin line */
    pdfMapCalibratedLabel: String? = null,
    /** Show Imported Map (WP2 contract H), forced on and locked while calibrating */
    importedMapVisible: Boolean = true,
    importedMapToggleEnabled: Boolean = true,
    onImportedMapVisibleChange: (Boolean) -> Unit = {},
    bakeState: com.tacmap.calibration.PdfBakeManager.State = com.tacmap.calibration.PdfBakeManager.State.Idle,
    onGenerateTiles: () -> Unit = {},
    onCancelBake: () -> Unit = {},
    onRemoveBake: () -> Unit = {},
    renderFailed: Boolean = false,
    /** the reason line under the failed label, same copy as the alert (OD2-R2-5) */
    renderFailureReason: String? = null,
    onRetryRender: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pendingVisibility by remember { mutableStateOf<PendingLayerVisibilityMutation?>(null) }
    val importedMapActive = importedMaps.rows.any { it.active }
    fun attemptVisibility(retry: () -> DrawingMutationUiResult) {
        pendingVisibility = when (val result = retry()) {
            DrawingMutationUiResult.Saved -> null
            is DrawingMutationUiResult.Failed -> PendingLayerVisibilityMutation(
                message = result.message,
                retry = retry,
            )
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Text(L10n.text("Layers and Labels"), fontSize = 20.sp, fontWeight = FontWeight.Bold)

            SectionHeader(L10n.text("Overlays"))
            ToggleRow(L10n.text("Symbology"), symbologyVisible, onSymbologyVisibleChange)
            ToggleRow(L10n.text("Drawings"), drawingsVisible, onDrawingsVisibleChange)
            ToggleRow(L10n.text("MGRS Grid"), mgrsGridVisible, onMgrsGridChange)
            ToggleRow(
                Messages.layersHundredMetreGrid(), hundredMetreGridVisible, onHundredMetreGridChange,
                enabled = mgrsGridVisible,
            )
            ToggleRow(L10n.text("My Location"), userLocationVisible, onUserLocationChange)
            ToggleRow(L10n.text("Terrain Heat-map"), terrainHeatmapVisible, onTerrainHeatmapChange)

            SectionHeader(L10n.text("Labels"))
            ToggleRow(L10n.text("Unit Labels"), unitLabelsVisible, onUnitLabelsChange)
            ToggleRow(L10n.text("Unit Amplifiers"), unitAmplifiersVisible, onUnitAmplifiersChange)
            ToggleRow(L10n.text("Task Labels"), taskLabelsVisible, onTaskLabelsChange)
            ToggleRow(L10n.text("Drawing Labels"), drawingLabelsVisible, onDrawingLabelsChange)

            SectionHeader(L10n.text("Drawing Layers"))
            drawingLayers.forEach { layer ->
                DrawingLayerRow(
                    layer = layer,
                    count = drawingFeatures.count { it.layerId == layer.id },
                    onVisibleChange = { visible ->
                        attemptVisibility { onSetLayerVisible(layer.id, visible) }
                    }
                )
            }

            SectionHeader(L10n.text("Basemap"))
            // Keyed styles (all but OSM Topo) need the ArcGIS key baked in at
            // build time. No key -> hide them, rather than offer a basemap that
            // would just render blank. In the free viewer they stay listed but
            // locked, so people can see what the unlock buys.
            BasemapStyle.entries
                .filter { !it.requiresEsriKey || com.tacmap.calibration.EsriKey.isAvailable }
                .forEach { style ->
                    val locked = FeatureGate.basemapLocked(style, isFullVersion)
                    BasemapRow(
                        label = style.displayName,
                        selected = activeBaseMap == style && !importedMapActive,
                        locked = locked,
                        onClick = { if (locked) onLockedBaseMap(style) else onSelectBaseMap(style) }
                    )
                }
            if (!isFullVersion) {
                Text(
                    Messages.viewerBasemapNote(),
                    fontSize = 11.sp,
                    color = Color(0xFF8A938A),
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            if (pdfMap != null) {
                SectionHeader(L10n.text("Imported Map"))
                Text(pdfMap.displayName, fontSize = 15.sp)
                Text(
                    pdfMapCalibratedLabel ?: when (pdfGeorefLabel(pdfMap.placement?.origin)) {
                        PdfGeorefLabel.ADOBE_VP -> Messages.pdfGeorefAdobeLabel()
                        // the same catalogue entries iOS georefLabel uses (B6)
                        PdfGeorefLabel.LGI_DICT -> L10n.text("Georeferenced (GeoPDF LGIDict)")
                        PdfGeorefLabel.MANUAL -> L10n.text("Manually placed bounds")
                        PdfGeorefLabel.PROVISIONAL -> L10n.text("No georeferencing — using map-centre fallback")
                    },
                    fontSize = 11.sp,
                    color = Color(0xFF8A938A)
                )
                ToggleRow(Messages.importedMapShowToggle(), importedMapVisible, onImportedMapVisibleChange, importedMapToggleEnabled)
                if (renderFailed) {
                    Text(
                        Messages.pdfRenderFailedLabel(),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFFF5A5A),
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    renderFailureReason?.let { reason ->
                        Text(reason, fontSize = 11.sp, color = Color(0xFF8A938A))
                    }
                    OutlinedButton(
                        onClick = onRetryRender,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                    ) { Text(Messages.pdfRenderTryAgain()) }
                }
                PdfBakeSection(pdfMap, bakeState, renderFailed, onGenerateTiles, onCancelBake, onRemoveBake)
            }
            ImportedMapsSection(
                ui = importedMaps,
                onRowTap = onImportedMapTap,
                onAction = onImportedMapAction,
            )

            Spacer(Modifier.height(24.dp))
        }
    }
    pendingVisibility?.let { pending ->
        AlertDialog(
            onDismissRequest = { pendingVisibility = null },
            title = { Text(L10n.text("Layer visibility not saved")) },
            text = { Text(pending.message) },
            confirmButton = {
                TextButton(onClick = { attemptVisibility(pending.retry) }) { Text(L10n.text("Retry")) }
            },
            dismissButton = {
                TextButton(onClick = { pendingVisibility = null }) { Text(L10n.text("Not now")) }
            },
        )
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        title,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
    )
}

@Composable
private fun BasemapRow(label: String, selected: Boolean, onClick: () -> Unit, locked: Boolean = false) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .then(
                if (locked) Modifier.semantics { contentDescription = Messages.viewerLockedRowHint(label) }
                else Modifier
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, fontSize = 15.sp)
        if (locked) {
            // the whole row is the tap target, the radio would only lie about being selectable
            Icon(
                Icons.Default.Lock,
                contentDescription = null,
                tint = Color(0xFF8A938A),
                modifier = Modifier.padding(end = 12.dp).size(18.dp)
            )
        } else {
            RadioButton(selected = selected, onClick = onClick)
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, fontSize = 15.sp)
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

/**
 * Generate Offline Tiles… for the imported PDF: the button + caption, progress with
 * Cancel while it runs, or what's baked + Remove once it's done (contract J).
 */
@Composable
private fun PdfBakeSection(
    pdfMap: PdfMapSource,
    bakeState: com.tacmap.calibration.PdfBakeManager.State,
    /** the PDF source is sticky failed (G1): Try Again is the way out, not a bake (OD-F9) */
    renderFailed: Boolean,
    onGenerate: () -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
) {
    val bake = pdfMap.render.bake
    val calibrated = pdfMap.calibration != null
    when {
        // only under the PDF that's actually baking (C6)
        bakeState is com.tacmap.calibration.PdfBakeManager.State.Running && bakeState.token == pdfMap.render.renderGuardToken -> {
            Text(
                Messages.pdfBakeRunning(pdfBakeTiles(bakeState.done), pdfBakeTiles(bakeState.total)),
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
            androidx.compose.material3.LinearProgressIndicator(
                progress = { if (bakeState.total > 0) bakeState.done.toFloat() / bakeState.total else 0f },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )
            OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(L10n.text("Cancel"))
            }
        }
        bake != null -> {
            Text(
                Messages.pdfBakeInfo(
                    DisplayFormat.number(bake.minZoom.toDouble(), 0),
                    DisplayFormat.number(bake.maxZoom.toDouble(), 0),
                    pdfBakeSize(bake.bytes),
                ),
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
            OutlinedButton(onClick = onRemove, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(Messages.pdfBakeRemove())
            }
        }
        else -> {
            OutlinedButton(
                onClick = onGenerate,
                enabled = calibrated && !renderFailed &&
                    bakeState !is com.tacmap.calibration.PdfBakeManager.State.Estimating &&
                    bakeState !is com.tacmap.calibration.PdfBakeManager.State.Running,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            ) { Text(Messages.pdfBakeGenerateButton()) }
            Text(
                if (calibrated) Messages.pdfBakeCaption() else Messages.pdfBakeDisabledCaption(),
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

/// Drawing layer row: colour swatch + name + count, visibility toggle.
/// Mirrors iOS Layers sheet. Toggle off to hide without deleting.
@Composable
private fun DrawingLayerRow(layer: DrawingLayer, count: Int, onVisibleChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(18.dp).clip(CircleShape).background(Color(layer.color)))
            Spacer(Modifier.width(12.dp))
            Column {
                Text(layer.displayName, fontSize = 15.sp)
                Text(
                    Messages.drawingCount(count),
                    fontSize = 11.sp,
                    color = Color(0xFF8A938A)
                )
            }
        }
        Switch(
            checked = layer.isVisible,
            onCheckedChange = onVisibleChange,
            modifier = Modifier.semantics {
                contentDescription = L10n.text("%1\$s layer visibility", layer.displayName)
            },
        )
    }
}
