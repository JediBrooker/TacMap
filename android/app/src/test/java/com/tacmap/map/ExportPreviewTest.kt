package com.tacmap.map

import com.tacmap.drawings.DrawingLayer
import com.tacmap.export.GeoJsonExporter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.tacmap.drawings.DrawingFeature
import com.tacmap.drawings.DrawingGeometry
import com.tacmap.drawings.DrawingPoint
import com.tacmap.waypoints.MarkerSymbol
import com.tacmap.waypoints.MilitarySymbolSpec
import com.tacmap.waypoints.Waypoint
import com.tacmap.waypoints.WaypointKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportPreviewTest {

    private fun waypoint(kind: WaypointKind) = Waypoint(name = "wp", latitude = 0.0, longitude = 0.0, kind = kind)

    private fun drawing(geometry: DrawingGeometry, points: Int) = DrawingFeature(
        name = "d",
        geometry = geometry,
        points = List(points) { DrawingPoint(it * 0.001, 0.0) },
    )

    @Test fun snapshotKeepsCountsInSyncWithSharedFeaturesAndRemovesBothNoteFields() {
        val visible = DrawingLayer(name = "Shown")
        val hidden = DrawingLayer(name = "Hidden", isVisible = false)
        val layers = mutableListOf(visible, hidden)
        val marker = waypoint(WaypointKind.Marker(MarkerSymbol())).copy(layerId = hidden.id, notes = "private")
        val line = drawing(DrawingGeometry.LINE, 2).copy(layerId = visible.id, notes = "private")
        val filtered = GeoJsonExportSnapshot(listOf(marker.copy(layerId = visible.id)), listOf(line), layers,
            symbolsVisible = false, drawingsVisible = false)
        assertEquals(2, filtered.select(allLayers = false, includeNotes = false).hiddenCount)
        assertTrue(filtered.select(allLayers = false, includeNotes = false).counts.isEmpty())
        assertEquals(2, filtered.select(allLayers = true, includeNotes = false).counts.sumOf { it.count })
        val pins = mutableListOf(marker)
        val source = GeoJsonExportSnapshot(pins, listOf(line), layers)
        layers.clear()
        pins.clear()
        for (all in listOf(false, true)) for (notes in listOf(false, true)) {
            val selection = source.select(allLayers = all, includeNotes = notes)
            val text = GeoJsonExporter.export(selection.waypoints, selection.drawings, selection.layers)
            val features = Json.parseToJsonElement(text).jsonObject.getValue("features").jsonArray
            assertEquals(1, selection.hiddenCount)
            assertEquals(if (all) 2 else 1, features.size)
            assertEquals(features.size, selection.counts.sumOf { it.count })
            assertEquals(all, selection.counts.contains(ExportCount("marker", 1)))
            for (feature in features) {
                val props = feature.jsonObject.getValue("properties").jsonObject
                assertEquals(notes, "notes" in props)
                assertEquals(notes, "description" in props)
            }
        }
    }

    @Test fun summaryMatchesTheExportedKindForLongLines() {
        val drawing = drawing(DrawingGeometry.LINE, 21)
        val text = GeoJsonExporter.export(emptyList(), listOf(drawing))
        val feature = Json.parseToJsonElement(text).jsonObject.getValue("features").jsonArray.single()
        val kind = feature.jsonObject.getValue("properties").jsonObject.getValue("kind").jsonPrimitive.content
        assertEquals("line", kind)
        assertEquals(listOf(ExportCount(kind, 1)), geoJsonExportCounts(emptyList(), listOf(drawing)))
    }

    @Test fun countsFollowTheIosSummaryOrderAndSkipEmptyTypes() {
        val counts = geoJsonExportCounts(
            waypoints = listOf(
                waypoint(WaypointKind.ControlMeasure()),
                waypoint(WaypointKind.Generic),
                waypoint(WaypointKind.Military(MilitarySymbolSpec())),
                waypoint(WaypointKind.ControlMeasure()),
                waypoint(WaypointKind.Marker(MarkerSymbol())),
            ),
            drawings = listOf(
                drawing(DrawingGeometry.LINE, 2),
                drawing(DrawingGeometry.LINE, 20),
                drawing(DrawingGeometry.LINE, 21),
                drawing(DrawingGeometry.POLYGON, 4),
            ),
        )
        assertEquals(
            listOf(
                ExportCount("unit", 1),
                ExportCount("task", 2),
                ExportCount("marker", 2),
                ExportCount("line", 3),
                ExportCount("area", 1),
            ),
            counts,
        )
    }

    @Test fun nothingToCountGivesAnEmptySummary() {
        assertEquals(emptyList<ExportCount>(), geoJsonExportCounts(emptyList(), emptyList()))
        assertEquals(
            listOf(ExportCount("point", 1)),
            geoJsonExportCounts(emptyList(), listOf(drawing(DrawingGeometry.POINT, 1))),
        )
    }

    @Test fun shortContentIsShownWhole() {
        assertEquals(ExportPreview("abcd", truncated = false), exportPreview("abcd", maxBytes = 4))
        assertEquals(ExportPreview("", truncated = false), exportPreview(""))
    }

    @Test fun longContentIsCutAtTheIosByteLimit() {
        val preview = exportPreview("a".repeat(5_000))
        assertTrue(preview.truncated)
        assertEquals(EXPORT_PREVIEW_MAX_BYTES, preview.text.length)
        assertFalse(exportPreview("a".repeat(EXPORT_PREVIEW_MAX_BYTES)).truncated)
    }

    @Test fun cutNeverSplitsACharacter() {
        // é is two bytes in UTF-8, € three, and 😀 four (a surrogate pair).
        assertEquals(ExportPreview("a", truncated = true), exportPreview("aé", maxBytes = 2))
        assertEquals(ExportPreview("aé", truncated = true), exportPreview("aéb", maxBytes = 3))
        assertEquals(ExportPreview("€", truncated = true), exportPreview("€x", maxBytes = 3))
        assertEquals(ExportPreview("a", truncated = true), exportPreview("a😀b", maxBytes = 4))
        assertEquals(ExportPreview("a😀", truncated = true), exportPreview("a😀b", maxBytes = 5))
    }
}
