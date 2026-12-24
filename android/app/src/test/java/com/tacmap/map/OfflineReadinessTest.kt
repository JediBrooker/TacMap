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

    @Test fun oldFixAgeIsGivenInMinutesAndHoursNotThousandsOfSeconds() {
        fun age(seconds: Long) = FieldFix.Stale(seconds, 5).age
        assertEquals(FieldFix.Age(119, FieldFix.AgeUnit.Seconds), age(119))
        assertEquals(FieldFix.Age(2, FieldFix.AgeUnit.Minutes), age(120))
        assertEquals(FieldFix.Age(119, FieldFix.AgeUnit.Minutes), age(7_199))
        assertEquals(FieldFix.Age(2, FieldFix.AgeUnit.Hours), age(7_200))
        assertEquals(FieldFix.Age(50, FieldFix.AgeUnit.Hours), age(180_000))
    }

    @Test fun onlyAMissingFixOffersTheLocationAction() {
        // with a fix on screen that action recentres the map, which moves the crosshair the
        // coverage row is being judged at
        assertEquals(true, FieldFix.Missing.offersLocationAction)
        assertEquals(false, FieldFix.Current(3, 5).offersLocationAction)
        assertEquals(false, FieldFix.Stale(900, 5).offersLocationAction)
    }

    @Test fun coverageOfSourcesThatHaveNoBoundsYet() {
        fun resolve(source: com.tacmap.calibration.MapSource) = OfflineCoverage.resolve(
            source, 0.0, 0.0, pdfVisible = true, render = com.tacmap.map.render.pdf.PdfRenderStatus.Ready,
        )
        assertEquals(
            OfflineCoverage.None,
            resolve(com.tacmap.calibration.OnlineRasterMapSourceAndroid(com.tacmap.calibration.BasemapStyle.entries.first())),
        )
        assertEquals(OfflineCoverage.Loading, resolve(com.tacmap.calibration.MbtilesPlaceholderSource("id", "Pack")))
        assertEquals(OfflineCoverage.Failed, resolve(com.tacmap.calibration.MbtilesUnavailableSource("id", "Pack")))
    }

    @Test fun distinguishesStaleMissingAndCurrentGpsFixes() {
        assertEquals(FieldFix.Current(29, 5), FieldFix.read(29.9, 4.9))
        assertEquals(FieldFix.Stale(30, 7), FieldFix.read(30.0, 7.0))
        assertEquals(FieldFix.Missing, FieldFix.read(Double.NaN, 4.0))
        assertEquals(FieldFix.Missing, FieldFix.read(-1.0, 4.0))
        assertEquals(FieldFix.Missing, FieldFix.read(2.0, -1.0))
    }
}
