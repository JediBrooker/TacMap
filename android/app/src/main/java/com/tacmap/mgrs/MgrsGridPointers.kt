package com.tacmap.mgrs

import com.tacmap.map.render.MapCamera
import com.tacmap.mgrs.MgrsGridRenderer.Axis
import com.tacmap.mgrs.MgrsGridRenderer.LABEL_INSET_DP
import mil.nga.mgrs.grid.GridType
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * "Which grid line is next, and how far?" Zoomed in, the 1 km lines are often all
 * off screen, so each side with nothing to read gets a pointer to its next one.
 * Rules in testdata/README.md (pointers), iOS runs the same ones in
 * MGRSGridPointers.swift.
 */
object MgrsGridPointers {
    const val INSET_DP = 34.0
    const val MIN_CENTRE_DP = 44.0
    const val OBSTACLE_PAD_DP = 6.0
    const val STEP_DP = 2.0

    class Pointer(
        val axis: Axis,
        /** easting / northing of the 1 km line it points at */
        val value: Int,
        val text: String,
        /** whole metres from the crosshair */
        val distanceMetres: Int,
        /** unit vector on screen, crosshair to line */
        val dx: Double,
        val dy: Double,
    )

    class Insets(val top: Double, val left: Double, val bottom: Double, val right: Double)

    /** left, top, right, bottom in dp */
    class Obstacle(val x0: Double, val y0: Double, val x1: Double, val y1: Double)

    private val KM_LABELS = listOf(GridType.KILOMETER)

    /**
     * Next 1 km line on each side of the crosshair, minus the ones on screen
     * (those have their own number on the edge).
     */
    fun next(camera: MapCamera): List<Pointer> {
        val w = camera.viewportWidth
        val h = camera.viewportHeight
        val lat = camera.centerLat
        val lon = camera.centerLon
        if (w <= 2 * LABEL_INSET_DP || h <= 2 * LABEL_INSET_DP) return emptyList()
        if (GridType.KILOMETER !in MgrsGridRenderer.lod(camera.zoom, lat).drawn) return emptyList()
        val cell = MgrsGridRenderer.cellsIn(lat - 1e-9, lon - 1e-9, lat + 1e-9, lon + 1e-9)
            .firstOrNull { lat >= it.latS && lat < it.latN && lon >= it.lonW && lon < it.lonE }
            ?: return emptyList()

        val frame = GridScreenFrame(camera)
        val here = DoubleArray(2)
        UtmProjection.forward(cell.zone, cell.south, lat, lon, here)
        val halfMetres = hypot(w, h) / 2 * MgrsGridRenderer.metresPerDp(lat, camera.zoom) * 1.2
        val planes = frame.insetPlanes(LABEL_INSET_DP) +
            listOf(
                frame.worldXAtLeast(MgrsGridRenderer.mercX(cell.lonW) * frame.size + LABEL_INSET_DP),
                frame.worldXAtMost(MgrsGridRenderer.mercX(cell.lonE) * frame.size - LABEL_INSET_DP),
            )

        // out = lat, lon
        val ll = DoubleArray(2)
        fun project(axis: Axis, value: Int, along: Double): DoubleArray {
            if (axis == Axis.EASTING) UtmProjection.inverse(cell.zone, cell.south, value.toDouble(), along, ll)
            else UtmProjection.inverse(cell.zone, cell.south, along, value.toDouble(), ll)
            val mx = MgrsGridRenderer.mercX(ll[1])
            val my = MgrsGridRenderer.mercY(ll[0])
            return doubleArrayOf(frame.sx(mx, my), frame.sy(mx, my))
        }

        val out = ArrayList<Pointer>(4)
        for (axis in Axis.entries) {
            val at = if (axis == Axis.EASTING) here[0] else here[1]
            val along = if (axis == Axis.EASTING) here[1] else here[0]
            // cut to whole metres like the coordinate in the header, so the two agree
            val metres = floor(at).toInt()
            val below = floor(at / 1_000).toInt() * 1_000
            for (value in intArrayOf(below, below + 1_000)) {
                val text = MgrsGridRenderer.lineLabelText(value, KM_LABELS) ?: continue
                // a line this short is as good as straight, 8 bits is plenty
                var shown = 0.0
                var a = project(axis, value, along - halfMetres)
                for (i in 1..8) {
                    val b = project(axis, value, along + halfMetres * (i / 4.0 - 1))
                    MgrsGridLabels.clipSegment(a[0], a[1], b[0], b[1], planes)?.let {
                        shown += (it[1] - it[0]) * hypot(b[0] - a[0], b[1] - a[1])
                    }
                    a = b
                }
                if (shown >= MgrsGridLabels.MIN_LABELLED_LENGTH_DP) continue
                val s = project(axis, value, along)
                if (ll[1] < cell.lonW || ll[1] > cell.lonE) continue
                val dx = s[0] - w / 2
                val dy = s[1] - h / 2
                val d = hypot(dx, dy)
                if (d <= 1e-6) continue
                out += Pointer(axis, value, text, if (value == below) metres - below else value - metres, dx / d, dy / d)
            }
        }
        return out
    }

    /**
     * Centre of the pointer's box: out along the arrow to the screen edge, then
     * back in until it's clear of the buttons. null when that's on top of the
     * crosshair. All dp.
     */
    fun centre(
        dx: Double,
        dy: Double,
        boxW: Double,
        boxH: Double,
        viewportW: Double,
        viewportH: Double,
        insets: Insets,
        obstacles: List<Obstacle>,
    ): DoubleArray? {
        val cx = viewportW / 2
        val cy = viewportH / 2
        val hw = boxW / 2
        val hh = boxH / 2
        var t = Double.MAX_VALUE
        if (dx > 1e-9) t = min(t, (viewportW - max(INSET_DP, insets.right) - hw - cx) / dx)
        if (dx < -1e-9) t = min(t, (max(INSET_DP, insets.left) + hw - cx) / dx)
        if (dy > 1e-9) t = min(t, (viewportH - max(INSET_DP, insets.bottom) - hh - cy) / dy)
        if (dy < -1e-9) t = min(t, (max(INSET_DP, insets.top) + hh - cy) / dy)
        if (t == Double.MAX_VALUE) return null
        while (t >= MIN_CENTRE_DP) {
            val x = cx + dx * t
            val y = cy + dy * t
            val blocked = obstacles.any {
                x + hw + OBSTACLE_PAD_DP > it.x0 && x - hw - OBSTACLE_PAD_DP < it.x1 &&
                    y + hh + OBSTACLE_PAD_DP > it.y0 && y - hh - OBSTACLE_PAD_DP < it.y1
            }
            if (!blocked) return doubleArrayOf(x, y)
            t -= STEP_DP
        }
        return null
    }
}
