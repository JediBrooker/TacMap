package com.tacmap.map

import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import com.tacmap.map.render.MapCamera
import com.tacmap.mgrs.MgrsGridPointers
import com.tacmap.mgrs.MgrsGridRenderer
import kotlin.math.atan2
import kotlin.math.max

/** Where the controls sitting on the map are, in root px, for the grid pointers to dodge. */
@Stable
class HudObstacles {
    internal val bounds = mutableStateMapOf<Any, Rect>()
}

/** Marks this node as something the grid pointers must keep clear of. */
fun Modifier.hudObstacle(obstacles: HudObstacles): Modifier = composed {
    val key = remember { Any() }
    DisposableEffect(obstacles) { onDispose { obstacles.bounds.remove(key) } }
    onGloballyPositioned { coordinates ->
        val rect = coordinates.boundsInRoot()
        if (obstacles.bounds[key] != rect) obstacles.bounds[key] = rect
    }
}

/**
 * Arrows to the next 1 km grid lines when they're off screen. Goes above the
 * crosshair (its hairlines run edge to edge, right through where these go) and
 * below the buttons.
 */
@Composable
internal fun GridPointerOverlay(camera: MapCamera, density: Float, obstacles: HudObstacles?) {
    val pointers = remember(camera) { MgrsGridPointers.next(camera) }
    val safe = WindowInsets.safeDrawing
    val localDensity = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val paints = remember { PointerPaints() }
    var origin by remember { mutableStateOf(Offset.Zero) }

    Canvas(Modifier.fillMaxSize().alpha(POINTER_ALPHA).onGloballyPositioned { origin = it.positionInRoot() }) {
        if (pointers.isEmpty()) return@Canvas
        val d = density.toDouble()
        val insets = MgrsGridPointers.Insets(
            top = safe.getTop(localDensity) / d,
            left = safe.getLeft(localDensity, direction) / d,
            bottom = safe.getBottom(localDensity) / d,
            right = safe.getRight(localDensity, direction) / d,
        )
        val blocked = obstacles?.bounds?.values.orEmpty().filter { !it.isEmpty }.map {
            MgrsGridPointers.Obstacle(
                (it.left - origin.x) / d, (it.top - origin.y) / d,
                (it.right - origin.x) / d, (it.bottom - origin.y) / d,
            )
        }
        val nc = drawContext.canvas.nativeCanvas
        for (p in pointers) paints.draw(nc, p, camera, density, insets, blocked)
    }
}

// quieter than the grid's own numbers on purpose, this is a hint you look for,
// not something that should catch your eye
private const val POINTER_ALPHA = 0.65f
private const val POINTER_HALO_DP = 1.25f

/** Same colours as the grid numbers. */
private class PointerPaints {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        color = MgrsGridRenderer.LABEL_TEXT_COLOR
    }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        color = android.graphics.Color.WHITE
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val arrow = Path()

    fun draw(
        nc: android.graphics.Canvas,
        p: MgrsGridPointers.Pointer,
        camera: MapCamera,
        density: Float,
        insets: MgrsGridPointers.Insets,
        blocked: List<MgrsGridPointers.Obstacle>,
    ) {
        halo.strokeWidth = 2 * POINTER_HALO_DP * density
        val distance = MeasureFormat.distance(p.distanceMetres.toDouble())
        val numberSize = 12f * density
        val distanceSize = 10f * density
        val arrowSize = 8f * density
        val gap = 3f * density
        ink.textSize = numberSize
        val nw = ink.measureText(p.text)
        val nm = ink.fontMetrics
        val nh = nm.descent - nm.ascent
        ink.textSize = distanceSize
        val dw = ink.measureText(distance)
        val dm = ink.fontMetrics
        val rowW = arrowSize + gap + nw
        val boxW = max(rowW, dw)
        val boxH = nh + dm.descent - dm.ascent
        val c = MgrsGridPointers.centre(
            p.dx, p.dy, (boxW / density).toDouble(), (boxH / density).toDouble(),
            camera.viewportWidth, camera.viewportHeight, insets, blocked,
        ) ?: return
        val cx = (c[0] * density).toFloat()
        val top = (c[1] * density).toFloat() - boxH / 2

        // arrow on the outside: right of the number when it points right
        val arrowRight = p.dx > 0.5
        val rowX = cx - rowW / 2
        val r = arrowSize / 2
        nc.save()
        nc.translate((if (arrowRight) rowX + nw + gap else rowX) + r, top + nh / 2)
        nc.rotate(Math.toDegrees(atan2(p.dx, -p.dy)).toFloat())
        // notched on purpose. a plain triangle is near enough equilateral, and
        // turned 60 degrees it looks like it points the other way
        arrow.rewind()
        arrow.moveTo(0f, -r)
        arrow.lineTo(r * 0.8f, r)
        arrow.lineTo(0f, r * 0.45f)
        arrow.lineTo(-r * 0.8f, r)
        arrow.close()
        nc.drawPath(arrow, halo)
        nc.drawPath(arrow, ink)
        nc.restore()

        text(nc, p.text, if (arrowRight) rowX else rowX + arrowSize + gap, top - nm.ascent, numberSize)
        text(nc, distance, cx - dw / 2, top + nh - dm.ascent, distanceSize)
    }

    private fun text(nc: android.graphics.Canvas, s: String, x: Float, baseline: Float, size: Float) {
        halo.textSize = size
        ink.textSize = size
        nc.drawText(s, x, baseline, halo)
        nc.drawText(s, x, baseline, ink)
    }
}
