package com.tacmap.map

import androidx.compose.ui.geometry.Offset
import com.tacmap.calibration.MapSource
import com.tacmap.calibration.MbtilesPlaceholderSource
import com.tacmap.calibration.MbtilesUnavailableSource
import com.tacmap.calibration.OfflineTileMapSourceAndroid
import com.tacmap.calibration.PdfMapSource
import com.tacmap.calibration.Wgs84Bounds
import com.tacmap.localization.Messages
import com.tacmap.map.render.pdf.PdfRenderStatus
import kotlin.math.ceil

/** The actual crop or declared tile bounds, independent of the camera's framing margin. */
internal enum class OfflineCoverage {
    None, Hidden, Uncalibrated, Loading, Failed, Unknown, Inside, Outside;

    val label: String
        get() = when (this) {
            None -> Messages.fieldMapNone()
            Hidden -> Messages.importedMapHiddenNotice()
            Uncalibrated -> Messages.pdfMapUncalibratedLabel()
            Loading -> Messages.fieldMapLoading()
            Failed -> Messages.pdfRenderFailedLabel()
            Unknown -> Messages.fieldMapUnknown()
            Inside -> Messages.fieldMapInside()
            Outside -> Messages.fieldMapOutside()
        }

    companion object {
        fun resolve(source: MapSource, lat: Double, lon: Double, pdfVisible: Boolean, render: PdfRenderStatus): OfflineCoverage =
            when (source) {
                is PdfMapSource -> when {
                    !pdfVisible -> Hidden
                    !source.isGeoreferenced -> Uncalibrated
                    render is PdfRenderStatus.Failed -> Failed
                    render != PdfRenderStatus.Ready -> Loading
                    !valid(lat, lon) -> Unknown
                    else -> {
                        val transform = source.placement
                        val point = transform?.toPage(lat, lon)?.let { Offset(it.x.toFloat(), it.y.toFloat()) }
                        page(point, transform?.crop.orEmpty().map { Offset(it.x.toFloat(), it.y.toFloat()) })
                    }
                }
                is MbtilesPlaceholderSource -> Loading
                is MbtilesUnavailableSource -> Failed
                is OfflineTileMapSourceAndroid -> tiles(lat, lon, source.coverage)
                else -> None
            }

        private fun valid(lat: Double, lon: Double) = lat in -90.0..90.0 && lon in -180.0..180.0

        fun tiles(lat: Double, lon: Double, bounds: Wgs84Bounds?): OfflineCoverage {
            if (bounds == null || !valid(lat, lon)) return Unknown
            val sw = bounds.southwest
            val ne = bounds.northeast
            if (!valid(sw.latitude, sw.longitude) || !valid(ne.latitude, ne.longitude) ||
                sw.latitude >= ne.latitude || sw.longitude == ne.longitude) return Unknown
            return if (bounds.contains(lat, lon)) Inside else Outside
        }

        fun page(point: Offset?, crop: List<Offset>): OfflineCoverage {
            if (point == null || !point.x.isFinite() || !point.y.isFinite() ||
                crop.size < 3 || crop.any { !it.x.isFinite() || !it.y.isFinite() }) return Unknown
            return if (pointInPolygon(point, crop)) Inside else Outside
        }
    }
}

internal sealed interface FieldFix {
    data object Missing : FieldFix
    data class Current(val seconds: Long, val metres: Int) : FieldFix
    data class Stale(val seconds: Long, val metres: Int) : FieldFix

    val label: String
        get() = when (this) {
            Missing -> Messages.fieldNoFix()
            is Current -> Messages.fieldFixDetail(seconds.toString(), metres.toString())
            is Stale -> Messages.fieldFixStale(seconds.toString(), metres.toString())
        }

    companion object {
        fun read(age: Double, accuracy: Double): FieldFix {
            if (!age.isFinite() || age < 0 || accuracy !in 0.0..Int.MAX_VALUE.toDouble()) return Missing
            val metres = ceil(accuracy).toInt()
            return if (age < 30.0) Current(age.toLong(), metres) else Stale(age.toLong(), metres)
        }
    }
}
