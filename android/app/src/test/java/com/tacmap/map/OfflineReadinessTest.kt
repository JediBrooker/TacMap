package com.tacmap.map

import com.tacmap.calibration.Wgs84Bounds
import com.tacmap.calibration.Wgs84Coordinate
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineReadinessTest {
    @Test fun checksRawBoundsAcrossDateLineAndFailsClosedOnInvalidLimits() {
        val box = Wgs84Bounds(Wgs84Coordinate(-1.0, 179.0), Wgs84Coordinate(1.0, -179.0))
        fun check(lng: Double) = OfflineCoverage.tiles(0.0, lng, box)
        assertEquals(OfflineCoverage.Inside, check(179.5))
        assertEquals(OfflineCoverage.Inside, check(-179.5))
        assertEquals(OfflineCoverage.Outside, check(0.0))
        assertEquals(OfflineCoverage.Outside, check(178.99))
        assertEquals(OfflineCoverage.Unknown, check(Double.NaN))
        assertEquals(OfflineCoverage.Unknown, OfflineCoverage.tiles(0.0, 0.0, null))
        assertEquals(OfflineCoverage.Unknown, OfflineCoverage.tiles(0.0, 0.0, Wgs84Bounds(box.northeast, box.southwest)))
    }

    @Test fun rotatedPdfHasHolesInsideItsBoundingBox() {
        val crop = listOf(Offset(0f, 1f), Offset(1f, 0f), Offset(2f, 1f), Offset(1f, 2f))
        assertEquals(OfflineCoverage.Inside, OfflineCoverage.page(Offset(1f, 1f), crop))
        assertEquals(OfflineCoverage.Outside, OfflineCoverage.page(Offset(0.2f, 0.2f), crop))
        assertEquals(OfflineCoverage.Unknown, OfflineCoverage.page(null, crop))
        assertEquals(OfflineCoverage.Unknown, OfflineCoverage.page(Offset(1f, 1f), emptyList()))
    }

    @Test fun distinguishesStaleMissingAndCurrentGpsFixes() {
        assertEquals(FieldFix.Current(29, 5), FieldFix.read(29.9, 4.9))
        assertEquals(FieldFix.Stale(30, 7), FieldFix.read(30.0, 7.0))
        assertEquals(FieldFix.Missing, FieldFix.read(Double.NaN, 4.0))
        assertEquals(FieldFix.Missing, FieldFix.read(-1.0, 4.0))
        assertEquals(FieldFix.Missing, FieldFix.read(2.0, -1.0))
    }
}
