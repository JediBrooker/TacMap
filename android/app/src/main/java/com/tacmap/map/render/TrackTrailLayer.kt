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

/**
 * Turns the recorder's points into what actually gets stroked: screen-space
 * runs (in dp, same units as [MapCamera]), thinned so we never push more
 * vertices than the screen can show. Pure so the tests can hit it without
 * Compose. iOS has the same thing in TrackTrailOverlayView.swift, keep the two
 * in step.
 */
object TrackTrailGeometry {
    /** Kept points are at least this far apart on screen. Under the line width
     *  so the thinning is invisible, but a 20k point patrol zoomed out drops to
     *  a few hundred vertices. */
    const val MIN_SPACING_DP = 1.5
    /** How far past the viewport edge a segment still counts as on screen,
     *  just enough to cover the stroke so nothing pops at the edge. */
    const val VIEWPORT_MARGIN_DP = 16.0

    /**
     * Project and thin [coords] (lat, lon) into polyline runs. A run breaks
     * wherever a whole segment is off screen or a point won't project, so zoomed
     * in on a long track we only build the bit you can see. Runs under two points
     * get dropped. The newest point is always kept so the trail reaches the dot.
     */
    fun screenRuns(
        coords: List<Pair<Double, Double>>,
        viewportWidth: Double,
        viewportHeight: Double,
        minSpacing: Double = MIN_SPACING_DP,
        margin: Double = VIEWPORT_MARGIN_DP,
        project: (lat: Double, lon: Double) -> Vec2,
    ): List<List<Vec2>> {
        if (coords.size < 2) return emptyList()
        val minX = -margin
        val minY = -margin
        val maxX = viewportWidth + margin
        val maxY = viewportHeight + margin
        val minSq = minSpacing * minSpacing
        val runs = ArrayList<List<Vec2>>()
        var current = ArrayList<Vec2>()
        var prev: Vec2? = null
        var prevKept = false

        fun flush() {
            // close the run on the last real point even if thinning skipped it
            val p = prev
            if (p != null && !prevKept) current.add(p)
            if (current.size >= 2) runs.add(current)
            current = ArrayList()
        }

        val lastIndex = coords.lastIndex
        coords.forEachIndexed { i, (lat, lon) ->
            val p = project(lat, lon)
            if (!p.x.isFinite() || !p.y.isFinite()) {
                flush()
                prev = null
                return@forEachIndexed
            }
            val from = prev
            if (from == null) {
                current = arrayListOf(p)
                prev = p
                prevKept = true
                return@forEachIndexed
            }
            if (!segmentMayCross(from, p, minX, minY, maxX, maxY)) {
                flush()
                current = arrayListOf(p)
                prev = p
                prevKept = true
                return@forEachIndexed
            }
            val tail = current.lastOrNull() ?: from
            val dx = p.x - tail.x
            val dy = p.y - tail.y
            prevKept = dx * dx + dy * dy >= minSq || i == lastIndex
            if (prevKept) current.add(p)
            prev = p
        }
        flush()
        return runs
    }

    /** Cheap bbox reject. Can say yes for a segment that just misses a corner
     *  (the canvas clips it), never says no for one that's really visible. */
    internal fun segmentMayCross(
        a: Vec2, b: Vec2,
        minX: Double, minY: Double, maxX: Double, maxY: Double,
    ): Boolean = !(maxOf(a.x, b.x) < minX || minOf(a.x, b.x) > maxX ||
        maxOf(a.y, b.y) < minY || minOf(a.y, b.y) > maxY)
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
    val coords = remember(points) { points.map { it.latitude to it.longitude } }
    val runs = remember(coords, camera) {
        TrackTrailGeometry.screenRuns(coords, camera.viewportWidth, camera.viewportHeight) { lat, lon ->
            camera.screenPoint(lat, lon)
        }
    }
    if (runs.isEmpty()) return
    Canvas(modifier.fillMaxSize()) {
        val path = Path()
        for (run in runs) {
            path.moveTo((run[0].x * density).toFloat(), (run[0].y * density).toFloat())
            for (j in 1 until run.size) {
                path.lineTo((run[j].x * density).toFloat(), (run[j].y * density).toFloat())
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
