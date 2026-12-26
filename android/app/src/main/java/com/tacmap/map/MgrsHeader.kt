package com.tacmap.map

import com.tacmap.localization.DisplayFormat

import com.tacmap.localization.L10n
import com.tacmap.localization.Messages

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.tacmap.settings.BearingUnit
import com.tacmap.settings.CoordinateDisplayType
import com.tacmap.settings.ElevationUnit
import com.tacmap.util.copySensitivePlainText

/**
 * Primary coordinate readout card. Caller decides where it sits in the layout.
 * Tap copies the displayed coordinate. Long-press drops a waypoint there.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MgrsHeader(
    primaryCoordinate: String,
    coordinateType: CoordinateDisplayType,
    modifier: Modifier = Modifier,
    elevation: Double? = null,
    elevationApprox: Boolean = false,
    elevationUnit: ElevationUnit = ElevationUnit.METRES,
    /** tap on the elevation. null leaves it as plain text */
    onToggleElevationUnit: (() -> Unit)? = null,
    syncConnected: Boolean = false,
    /// Basemap status shown where the old Live Location/Map Centre label was.
    /// "Online basemap" (red) when pulling internet tiles, "Offline basemap"
    /// (green) when an imported pack/PDF is active, null when neither.
    basemapLabel: String? = null,
    basemapColor: Color = Color.Unspecified,
    /// Grid-magnetic angle for compass work, raw degrees (+E / -W). Shown
    /// bottom-right in the Compass units setting; tapping it flips that same
    /// setting. null hides it.
    gridMagneticDegrees: Double? = null,
    bearingUnit: BearingUnit = BearingUnit.MILS,
    onToggleBearingUnit: (() -> Unit)? = null,
    /// Straight-line distance from the latest user fix to the crosshair.
    distanceFromUserMetres: Double? = null,
    /** Applied to the card itself, inside its side margins. */
    highlightModifier: Modifier = Modifier,
    /** while calibrating (contract s7.8): provisional hides the coordinate, otherwise maybe a PREVIEW tag */
    calibrationReadout: CalibrationReadout? = null,
    /** the format chip bottom-left of the card, tapping it flips MGRS / lat lon / UTM. null hides the chip */
    onCycleCoordinateType: (() -> Unit)? = null,
    onDropPin: (() -> Unit)? = null
) {
    val notGeoreferenced = calibrationReadout == CalibrationReadout.NotGeoreferenced
    val shownCoordinate = if (notGeoreferenced) Messages.calibrationNotGeoreferenced() else primaryCoordinate
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val gmMils = bearingUnit == BearingUnit.MILS
    val coordinateActions = if (notGeoreferenced) Modifier else
        Modifier.combinedClickable(
                onClickLabel = L10n.text("Copy %1\$s coordinate", coordinateType.shortLabel),
                role = Role.Button,
                onClick = {
                    val copied = copySensitivePlainText(
                        context,
                        L10n.text("%1\$s coordinate", coordinateType.shortLabel),
                        primaryCoordinate,
                    )
                    Toast.makeText(
                        context,
                        if (copied) {
                            L10n.text("%1\$s copied", coordinateType.shortLabel)
                        } else {
                            L10n.text("Unable to copy %1\$s", coordinateType.shortLabel.lowercase())
                        },
                        Toast.LENGTH_SHORT
                    ).show()
                    if (copied) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                },
                onLongClickLabel = if (onDropPin == null) null else L10n.text("Drop pin at displayed coordinate"),
                onLongClick = onDropPin?.let { drop ->
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        drop()
                    }
                }
            )

    Column(
        modifier = modifier
            .padding(horizontal = 16.dp)
            .then(highlightModifier)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xCC000000))
            // Only the coordinate line and the chips do anything now, but the rest of the
            // card still has to swallow touches. clip + background alone dont hit test, so
            // a tap on ELEV went straight to the map underneath (and placed a vertex there)
            .pointerInput(Unit) {}
            // Tight padding so it doesn't dominate the map. Matches
            // the iOS card's 5pt vertical / 14pt horizontal.
            .padding(horizontal = 14.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // The old source title was redundant; the selected primary coordinate
        // now leads the card directly.
        FittedHudText(
            text = shownCoordinate,
            color = if (notGeoreferenced) CalibrationHeaderColor else Color(0xFF8CF28C),
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = when (coordinateType) {
                CoordinateDisplayType.MGRS -> 24.sp
                CoordinateDisplayType.WGS84 -> 16.sp
                CoordinateDisplayType.UTM -> 18.sp
            },
            lineHeight = 26.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .then(coordinateActions)
                .heightIn(min = 48.dp)
                .semantics {
                    // OD-F15: a provisional placement's coordinate is made up, TalkBack only
                    // hears NOT GEOREFERENCED, same as what's on screen
                    contentDescription = if (notGeoreferenced) {
                        Messages.calibrationNotGeoreferenced()
                    } else {
                        L10n.text("%1\$s coordinate %2\$s", coordinateType.shortLabel, primaryCoordinate)
                    }
                }
        )
        if (!notGeoreferenced) Row(
            // big type fills the empty strip, so there's less of it to share
            // on top, else the status line under it eats 8 dp of the pills for TalkBack
            modifier = Modifier.zIndex(1f)
                .overlapAbove(if (LocalDensity.current.fontScale > 1.3f) 6.dp else 14.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (onCycleCoordinateType != null) {
                HeaderControl(coordinateType.shortLabel, Messages.coordChipHint(coordinateType.shortLabel),
                    "header.formatChip", onCycleCoordinateType)
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                val label = elevationText(elevation, elevationApprox, elevationUnit)
                if (onToggleElevationUnit != null) {
                    HeaderControl(
                        label, label, "header.elevation", onToggleElevationUnit,
                        clickLabel = if (elevationUnit == ElevationUnit.METRES) Messages.elevationShowFeet()
                        else Messages.elevationShowMetres(),
                    )
                } else FittedHudText(
                    label, Color.White.copy(alpha = 0.88f), 11.sp, 14.sp, fontWeight = FontWeight.SemiBold
                )
            }
            if (gridMagneticDegrees != null) {
                val angle = formatGridMagnetic(gridMagneticDegrees, gmMils)
                if (onToggleBearingUnit != null) {
                    HeaderControl(
                        angle, Messages.fieldBearing(angle), "header.bearing", onToggleBearingUnit,
                        clickLabel = L10n.text(
                            if (gmMils) "Show grid-magnetic angle in degrees" else "Show grid-magnetic angle in mils"
                        ),
                    )
                } else FittedHudText(angle, Color.White, 11.sp, 14.sp)
            }
        }
        // the distance sits down here so it doesn't push the elevation out of line with the other pills
        val distance = distanceFromUserMetres?.takeIf { !notGeoreferenced }
        if (basemapLabel != null || syncConnected || distance != null) {
            // same trick under the pills, nothing down here takes taps
            val overlap = if (notGeoreferenced || LocalDensity.current.fontScale > 1.3f) 0.dp else 8.dp
            Row(Modifier.overlapAbove(overlap).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    if (basemapLabel != null) {
                        val preview = (calibrationReadout as? CalibrationReadout.Preview)?.showTag == true
                        FittedHudText(
                            if (preview) basemapLabel + " · " + Messages.calibrationPreviewTag() else basemapLabel,
                            basemapColor, 12.sp, 15.sp, fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                if (distance != null) {
                    FittedHudText(
                        L10n.text("FROM ME %1\$s", MeasureFormat.distance(distance)),
                        Color.White.copy(alpha = 0.88f), 11.sp, 14.sp,
                        modifier = Modifier.widthIn(max = 150.dp), fontWeight = FontWeight.SemiBold
                    )
                    if (syncConnected) Spacer(Modifier.size(10.dp))
                }
                if (syncConnected) {
                    Icon(Icons.Default.Sync, contentDescription = null, tint = SyncBlue, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.size(4.dp))
                    FittedHudText(L10n.text("Unit Sync"), SyncBlue, 11.sp, 14.sp,
                        modifier = Modifier.widthIn(max = 132.dp), fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/** The hit area includes the padding around the chip. Only the coordinate copies or pins. */
@Composable
private fun HeaderControl(
    label: String, hint: String, tag: String, action: () -> Unit, clickLabel: String? = null,
) {
    Box(
        Modifier.testTag(tag)
            .clickable(role = Role.Button, onClickLabel = clickLabel, onClick = action)
            // the hint already says whats on the chip, so drop the chip text for TalkBack
            // or it gets read out a second time
            .clearAndSetSemantics { contentDescription = hint }
            .sizeIn(minHeight = 48.dp, minWidth = 48.dp, maxWidth = 120.dp),
        contentAlignment = Alignment.Center
    ) {
        HeaderPill(label)
    }
}

/** The light grey pill that says "you can tap this". */
@Composable
private fun HeaderPill(label: String) {
    FittedHudText(
        label, Color.White, 12.sp, 16.sp,
        fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace,
        modifier = Modifier
            .background(Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp)
    )
}

/** Slides this row up over the one above without shrinking either touch area, they
 *  just share the empty strip between them. */
private fun Modifier.overlapAbove(by: Dp): Modifier = layout { measurable, constraints ->
    val row = measurable.measure(constraints)
    val up = by.roundToPx()
    layout(row.width, row.height - up) { row.place(0, -up) }
}

/// iOS-matching elevation readout: "ELEV 0 m", "ELEV 525 ft", "ELEV ~1025 m" (~ = approximate
/// / offline cache), or "ELEV — m" when there's no reading. The unit stays on that
/// one so a tap visibly does something.
private fun elevationText(elevation: Double?, approx: Boolean, unit: ElevationUnit): String {
    if (elevation == null) return L10n.text("ELEV %1\$s", "— " + unit.symbol)
    val mark = if (approx) "~" else ""
    return L10n.text("ELEV %1\$s", mark + unit.label(elevation))
}

private val SyncBlue = Color(0xFF4FA8FF)

/** Keep complete operational values visible when the system font size grows.
 * Text is measured with the actual font scale, rather than truncating coordinates.
 */
@Composable
internal fun FittedHudText(
    text: String,
    color: Color,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    modifier: Modifier = Modifier,
    fontFamily: FontFamily? = null,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign = TextAlign.Unspecified,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = LocalTextStyle.current.copy(
        fontSize = fontSize,
        fontFamily = fontFamily,
        fontWeight = fontWeight,
        lineHeight = lineHeight,
        textAlign = textAlign,
    )
    BoxWithConstraints(
        modifier = modifier.semantics(mergeDescendants = true) {},
        contentAlignment = when (textAlign) {
            TextAlign.End -> Alignment.CenterEnd
            TextAlign.Center -> Alignment.Center
            else -> Alignment.CenterStart
        },
    ) {
        val availableWidth = constraints.maxWidth
        val fittedSize = remember(text, style, availableWidth, measurer, density) {
            fun fits(size: Float) = measurer.measure(
                text = text,
                style = style.copy(fontSize = size.sp),
                softWrap = false,
                maxLines = 1,
            ).size.width <= availableWidth
            if (fits(fontSize.value)) fontSize else {
                var lower = 1f
                var upper = fontSize.value
                repeat(12) {
                    val candidate = (lower + upper) / 2f
                    if (fits(candidate)) lower = candidate else upper = candidate
                }
                lower.sp
            }
        }
        Text(
            text = text,
            color = color,
            style = style.copy(
                fontSize = fittedSize,
                lineHeight = (lineHeight.value * fittedSize.value / fontSize.value).sp,
            ),
            softWrap = false,
            maxLines = 1,
        )
    }
}

/** what the header reads while calibrating */
sealed class CalibrationReadout {
    data object NotGeoreferenced : CalibrationReadout()
    data class Preview(val showTag: Boolean) : CalibrationReadout()
}
