package com.tacmap.map

import com.tacmap.map.render.MapCamera
import kotlin.math.hypot
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class MeasureSessionTest {
    private fun rectangle(west: Double, east: Double, reverse: Boolean = false): MeasureSession {
        val session = MeasureSession()
        session.start()
        val vertices = listOf(0.0 to west, 0.01 to west, 0.01 to east, 0.0 to east)
        for ((lat, lon) in if (reverse) vertices.reversed() else vertices) session.addPoint(lat, lon)
        return session
    }

    @Test fun routeProjectsLocallyFromEitherSideOfTheSeam() {
        val session = rectangle(179.99, -179.99)
        for (lon in listOf(-179.99, 179.99)) {
            val camera = MapCamera(0.0, lon, 12.0, 35.0, 400.0, 400.0)
            val rendered = measureRenderPoints(session.points, lon).map { camera.screenPoint(it.first, it.second) }
            assertEquals(4, rendered.size)
            rendered.zip(session.points).forEach { (screen, point) ->
                val tap = camera.coordinate(screen.x, screen.y, wrapLongitude = true)
                assertEquals(point.second, tap.second, 0.0000001)
                assertEquals(point.first, tap.first, 0.0000001)
            }
            assertTrue(rendered.all { hypot(it.x - 200, it.y - 200) < 70 })
        }
        assertEquals(-179.99, session.points.last().second, 0.0)
    }

    @Test fun shortEdgesAcrossDateLinePreserveAreaIncludingTheClosingSegment() {
        val ordinary = rectangle(-0.01, 0.01).enclosedAreaSquareMeters!!
        assertEquals(2_478_406.0, ordinary, 5.0)
        for (reverse in listOf(false, true)) {
            val seam = rectangle(179.99, -179.99, reverse)
            assertEquals(ordinary, seam.enclosedAreaSquareMeters!!, 0.01)
        }
    }
}
