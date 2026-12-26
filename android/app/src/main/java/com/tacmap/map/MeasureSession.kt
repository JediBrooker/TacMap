package com.tacmap.map

import com.tacmap.localization.DisplayFormat

import android.location.Location
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Local state holder for the measure tool. Lives in [MapScreen]'s
 * composition; tap events while [isActive] is true call [addPoint], and
 * the running [points] list is rendered as a dashed polyline.
 *
 * Distances use [Location.distanceBetween] (haversine on WGS84); area
 * uses the spherical-excess approximation, accurate enough for tactical
 * polygons on a tabletop scale.
 */
class MeasureSession {
    var isActive by mutableStateOf(false)
        private set
    val points = mutableStateListOf<Pair<Double, Double>>()  // lat, lng

    fun start() {
        isActive = true
        points.clear()
    }

    fun cancel() {
        isActive = false
        points.clear()
    }

    fun addPoint(lat: Double, lng: Double) {
        points.add(lat to lng)
    }

    fun undo() {
        if (points.isNotEmpty()) points.removeAt(points.lastIndex)
    }

    val totalDistanceMeters: Double
        get() {
            if (points.size < 2) return 0.0
            val out = FloatArray(1)
            var total = 0.0
            for (i in 0 until points.size - 1) {
                Location.distanceBetween(
                    points[i].first, points[i].second,
                    points[i + 1].first, points[i + 1].second,
                    out
                )
                total += out[0]
            }
            return total
        }

    val lastBearingDegrees: Double?
        get() {
            if (points.size < 2) return null
            val a = points[points.size - 2]
            val b = points.last()
            val phi1 = a.first  * PI / 180
            val phi2 = b.first  * PI / 180
            val dLambda = (b.second - a.second) * PI / 180
            val y = sin(dLambda) * cos(phi2)
            val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
            val theta = atan2(y, x) * 180 / PI
            return (theta + 360) % 360
        }

    val lastBearingMils: Int?
        get() = lastBearingDegrees?.let { (it * 6400 / 360).roundToInt() % 6400 }

    val enclosedAreaSquareMeters: Double?
        get() {
            if (points.size < 3) return null
            val R = 6_378_137.0
            var area = 0.0
            for (i in points.indices) {
                val p1 = points[i]
                val p2 = points[(i + 1) % points.size]
                val lat1 = p1.first  * PI / 180
                val lat2 = p2.first  * PI / 180
                val delta = longitudeDelta(p2.second - p1.second) * PI / 180
                area += delta * (2 + sin(lat1) + sin(lat2))
            }
            return abs(area * R * R / 2)
        }
}

private fun longitudeDelta(degrees: Double): Double {
    val delta = degrees % 360
    return when {
        delta > 180 -> delta - 360
        delta < -180 -> delta + 360
        else -> delta
    }
}

// Keep consecutive vertices on neighbouring world copies. Only the renderer
// sees longitudes outside WGS84, never the measurement or profile data.
internal fun measureRenderPoints(points: List<Pair<Double, Double>>, cameraLongitude: Double): List<Pair<Double, Double>> {
    var previous = cameraLongitude
    return points.map { (lat, lon) ->
        previous += longitudeDelta(lon - previous)
        lat to previous
    }
}

/** Format helpers used by the measure HUD. */
object MeasureFormat {
    fun distance(m: Double): String = DisplayFormat.distance(m)
    fun area(sqm: Double): String = DisplayFormat.area(sqm)
}
