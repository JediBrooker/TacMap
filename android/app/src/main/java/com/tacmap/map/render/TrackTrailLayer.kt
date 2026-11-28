package com.tacmap.map.render

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import com.tacmap.models.TrackPoint
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Turns the recorder's points into what actually gets stroked: screen-space
 * runs (in dp, same units as [MapCamera]), thinned so we never push more
 * vertices than the screen can show. Pure so the tests can hit it without
 * Compose. iOS has the same thing in TrackTrailOverlayView.swift, keep the two
 * in step.
 *
 * Arrays here are interleaved x,y pairs. The hot path runs every camera frame
 * on the main thread, so the per-point work is plain doubles: the Mercator trig
 * happens once per fix in [worldPoints], then each frame is just a scale,
 * rotate and offset into a reused buffer.
 */
object TrackTrailGeometry {
    /** Kept points are at least this far apart on screen. Under the line width
     *  so the thinning is invisible, but a 20k point patrol zoomed out drops to
     *  a few hundred vertices. */
    const val MIN_SPACING_DP = 1.5
    /** How far past the viewport edge a segment still counts as on screen,
     *  just enough to cover the stroke so nothing pops at the edge. */
    const val VIEWPORT_MARGIN_DP = 16.0

    /** Zoom 0 Web Mercator world point for each (lat, lon). Done once per track
     *  change, not per frame, its the only bit with trig in it. */
    fun worldPoints(coords: List<Pair<Double, Double>>): DoubleArray {
        val out = DoubleArray(coords.size * 2)
        coords.forEachIndexed { i, (lat, lon) ->
            if (!lat.isFinite() || !lon.isFinite()) {
                out[2 * i] = Double.NaN
                out[2 * i + 1] = Double.NaN
            } else {
                val w = WebMercator.worldPoint(lat, lon, 0.0)
                out[2 * i] = w.x
                out[2 * i + 1] = w.y
            }
        }
        return out
    }

    /**
     * Zoom 0 world points -> screen dp for [camera], written into [out] (same
     * size as [world]). Same maths as [MapCamera.screenPoint], just with the
     * centre, scale and sin/cos worked out once instead of per point.
     */
    fun project(world: DoubleArray, camera: MapCamera, out: DoubleArray) {
        val scale = 2.0.pow(camera.zoom)
        val c = WebMercator.worldPoint(camera.centerLat, camera.centerLon, 0.0)
        val cx = c.x
        val cy = c.y
        val halfW = camera.viewportWidth / 2
        val halfH = camera.viewportHeight / 2
        // MapCamera rotates by -heading
        val r = -camera.headingDegrees * PI / 180
        val cosR = if (camera.headingDegrees == 0.0) 1.0 else cos(r)
        val sinR = if (camera.headingDegrees == 0.0) 0.0 else sin(r)
        var i = 0
        while (i < world.size) {
            val dx = (world[i] - cx) * scale
            val dy = (world[i + 1] - cy) * scale
            out[i] = halfW + dx * cosR - dy * sinR
            out[i + 1] = halfH + dx * sinR + dy * cosR
            i += 2
        }
    }

    /**
     * Thin screen points (interleaved, [count] points) into polyline runs. A run
     * breaks wherever a whole segment is off screen or a point isn't finite, so
     * zoomed in on a long track we only build the bit you can see. Runs under
     * two points get dropped. The newest point is always kept so the trail
     * reaches the dot. Each run comes back as its own interleaved array.
     */
    fun thin(
        screen: DoubleArray,
        count: Int,
        viewportWidth: Double,
        viewportHeight: Double,
        minSpacing: Double = MIN_SPACING_DP,
        margin: Double = VIEWPORT_MARGIN_DP,
    ): List<DoubleArray> {
        if (count < 2) return emptyList()
        val minX = -margin
        val minY = -margin
        val maxX = viewportWidth + margin
        val maxY = viewportHeight + margin
        val minSq = minSpacing * minSpacing
        val runs = ArrayList<DoubleArray>()
        // one scratch run, copied out on flush. worst case it holds every point
        val cur = DoubleArray(count * 2)
        var curLen = 0
        var havePrev = false
        var prevX = 0.0
        var prevY = 0.0
        var prevKept = false

        fun flush() {
            // close the run on the last real point even if thinning skipped it
            if (havePrev && !prevKept) {
                cur[curLen++] = prevX
                cur[curLen++] = prevY
            }
            if (curLen >= 4) runs.add(cur.copyOf(curLen))
            curLen = 0
        }

        val last = count - 1
        for (i in 0 until count) {
            val x = screen[2 * i]
            val y = screen[2 * i + 1]
            if (!x.isFinite() || !y.isFinite()) {
                flush()
                havePrev = false
                continue
            }
            if (!havePrev) {
                cur[0] = x; cur[1] = y; curLen = 2
                prevX = x; prevY = y; havePrev = true; prevKept = true
                continue
            }
            // cheap bbox reject. can say yes for a segment that just misses a
            // corner (canvas clips it), never says no for one thats visible
            val off = maxOf(prevX, x) < minX || minOf(prevX, x) > maxX ||
                maxOf(prevY, y) < minY || minOf(prevY, y) > maxY
            if (off) {
                flush()
                cur[0] = x; cur[1] = y; curLen = 2
                prevX = x; prevY = y; prevKept = true
                continue
            }
            val dx = x - cur[curLen - 2]
            val dy = y - cur[curLen - 1]
            prevKept = dx * dx + dy * dy >= minSq || i == last
            if (prevKept) {
                cur[curLen++] = x
                cur[curLen++] = y
            }
            prevX = x; prevY = y
        }
        flush()
        return runs
    }

    /** Convenience for tests: project each (lat, lon) through [project] and thin. */
    fun screenRuns(
        coords: List<Pair<Double, Double>>,
        viewportWidth: Double,
        viewportHeight: Double,
        minSpacing: Double = MIN_SPACING_DP,
        margin: Double = VIEWPORT_MARGIN_DP,
        project: (lat: Double, lon: Double) -> Vec2,
    ): List<List<Vec2>> {
        val screen = DoubleArray(coords.size * 2)
        coords.forEachIndexed { i, (lat, lon) ->
            val p = project(lat, lon)
            screen[2 * i] = p.x
            screen[2 * i + 1] = p.y
        }
        return thin(screen, coords.size, viewportWidth, viewportHeight, minSpacing, margin)
            .map { run -> List(run.size / 2) { Vec2(run[2 * it], run[2 * it + 1]) } }
    }
}

/** Pink-magenta core on a white halo with a thin dark casing, the usual GPS-track
 *  look. Halo carries it on dark satellite imagery, casing + core on pale topo.
 *  Night mode's luma-to-red filter keeps three different brightnesses (dark
 *  edge, bright halo, mid core) so it still reads there. Same colours + widths
 *  as iOS. */
internal val TrackTrailCore = Color(0xFFFF52D1)
internal val TrackTrailHalo = Color(0xE6FFFFFF)
internal val TrackTrailCasing = Color(0x80000000)
internal const val TRACK_TRAIL_CORE_DP = 4f
internal const val TRACK_TRAIL_HALO_DP = 7f
internal const val TRACK_TRAIL_CASING_DP = 9.5f

/**
 * The recorded GPS track as a breadcrumb line: the live recording, then the
 * finished track until it's discarded or a new one starts, which is just what
 * TrackRecorder.points holds. Only reads those in-memory points, nothing here
 * goes near disk. Gated by the caller (Drawings toggle, hidden while calibrating).
 */
@Composable
fun TrackTrailLayer(
    points: List<TrackPoint>,
    camera: MapCamera,
    density: Float,
    modifier: Modifier = Modifier,
) {
    if (points.size < 2) return
    // trig once per new fix, then a reused buffer for the per-frame projection
    val world = remember(points) {
        TrackTrailGeometry.worldPoints(points.map { it.latitude to it.longitude })
    }
    val screen = remember(world) { DoubleArray(world.size) }
    val runs = remember(world, camera) {
        TrackTrailGeometry.project(world, camera, screen)
        TrackTrailGeometry.thin(screen, world.size / 2, camera.viewportWidth, camera.viewportHeight)
    }
    if (runs.isEmpty()) return
    Canvas(modifier.fillMaxSize()) {
        val path = Path()
        for (run in runs) {
            path.moveTo((run[0] * density).toFloat(), (run[1] * density).toFloat())
            var j = 2
            while (j < run.size) {
                path.lineTo((run[j] * density).toFloat(), (run[j + 1] * density).toFloat())
                j += 2
            }
        }
        drawPath(
            path, TrackTrailCasing,
            style = Stroke(width = TRACK_TRAIL_CASING_DP * density, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawPath(
            path, TrackTrailHalo,
            style = Stroke(width = TRACK_TRAIL_HALO_DP * density, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawPath(
            path, TrackTrailCore,
            style = Stroke(width = TRACK_TRAIL_CORE_DP * density, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}
