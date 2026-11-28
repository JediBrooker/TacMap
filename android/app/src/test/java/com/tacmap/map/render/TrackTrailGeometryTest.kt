package com.tacmap.map.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/**
 * Track trail projection + thinning. Same cases as the iOS
 * TrackTrailGeometryTests.swift, if you change one change both.
 */
class TrackTrailGeometryTest {

    private val w = 400.0
    private val h = 800.0

    /** Fake projection: lon is x, lat is y, one degree per dp. */
    private val flat: (Double, Double) -> Vec2 = { lat, lon -> Vec2(lon, lat) }

    /** (x, y) -> (lat, lon) for the flat projection, keeps the cases readable */
    private fun c(x: Double, y: Double) = y to x

    private fun runs(coords: List<Pair<Double, Double>>) =
        TrackTrailGeometry.screenRuns(coords, w, h, project = flat)

    @Test fun emptyTrackDrawsNothing() {
        assertTrue(runs(emptyList()).isEmpty())
    }

    @Test fun onePointTrackDrawsNothing() {
        assertTrue("one fix is just the dot, no line yet", runs(listOf(c(10.0, 10.0))).isEmpty())
    }

    @Test fun twoPointsMakeOneSegment() {
        assertEquals(
            listOf(listOf(Vec2(10.0, 10.0), Vec2(50.0, 60.0))),
            runs(listOf(c(10.0, 10.0), c(50.0, 60.0))),
        )
    }

    @Test fun thinsDensePointsButKeepsBothEnds() {
        // 10k fixes along a 300dp line, way denser than the screen can show
        val coords = (0 until 10_000).map { c(50 + it * 0.03, 100.0) }
        val out = runs(coords)
        assertEquals(1, out.size)
        val run = out[0]
        assertTrue("spacing is 1.5dp so ~200 vertices max, got ${run.size}", run.size <= 202)
        assertTrue(run.size > 100)
        assertEquals(Vec2(50.0, 100.0), run.first())
        assertEquals("newest fix always kept", 50 + 9_999 * 0.03, run.last().x, 1e-9)
        run.zipWithNext().dropLast(1).forEach { (a, b) ->
            assertTrue(hypot(b.x - a.x, b.y - a.y) >= TrackTrailGeometry.MIN_SPACING_DP - 1e-9)
        }
    }

    @Test fun newestPointKeptEvenWhenTooCloseToTheLastKeptOne() {
        val out = runs(listOf(c(10.0, 10.0), c(40.0, 10.0), c(40.5, 10.0)))
        assertEquals(Vec2(40.5, 10.0), out.first().last())
        assertEquals(3, out.first().size)
    }

    @Test fun trackEntirelyOffScreenDrawsNothing() {
        val coords = (0 until 50).map { c(1_000 + it * 10.0, 2_000.0) }
        assertTrue(runs(coords).isEmpty())
    }

    @Test fun leavingAndReenteringTheViewportSplitsTheRun() {
        // on screen, way off to the right for a while, then back
        val coords = listOf(
            c(10.0, 10.0), c(100.0, 10.0), c(2_000.0, 10.0), c(2_100.0, 10.0),
            c(3_000.0, 10.0), c(2_200.0, 20.0), c(300.0, 20.0), c(200.0, 20.0),
        )
        val out = runs(coords)
        assertEquals(2, out.size)
        // first run reaches out to where it leaves, second starts where it comes back
        assertEquals(listOf(Vec2(10.0, 10.0), Vec2(100.0, 10.0), Vec2(2_000.0, 10.0)), out[0])
        assertEquals(listOf(Vec2(2_200.0, 20.0), Vec2(300.0, 20.0), Vec2(200.0, 20.0)), out[1])
    }

    @Test fun segmentCrossingTheViewportIsKeptEvenWithBothEndsOffScreen() {
        assertEquals(1, runs(listOf(c(-500.0, 400.0), c(900.0, 400.0))).size)
    }

    @Test fun unprojectablePointBreaksTheRun() {
        val coords = listOf(c(10.0, 10.0), c(20.0, 10.0), c(Double.NaN, 10.0), c(30.0, 30.0), c(40.0, 30.0))
        val out = runs(coords)
        assertEquals(2, out.size)
        assertTrue(out.all { run -> run.all { it.x.isFinite() && it.y.isFinite() } })
    }

    @Test fun thinnedTailIsNotLostWhenTheTrackLeavesTheScreen() {
        // the point right before it leaves gets thinned as too close, but the
        // run still has to reach it or there'd be a gap at the edge
        // (viewport is 400 wide + 16 margin, so 416.8 is just past the edge)
        val coords = listOf(c(300.0, 10.0), c(415.5, 10.0), c(416.8, 10.0), c(5_000.0, 10.0))
        assertEquals(
            listOf(listOf(Vec2(300.0, 10.0), Vec2(415.5, 10.0), Vec2(416.8, 10.0))),
            runs(coords),
        )
    }

    @Test fun fastProjectionMatchesTheCameraToSubPixel() {
        // the per-frame path skips MapCamera.screenPoint, so pin it to it
        val coords = (0 until 500).map { 37.78 + it * 0.00003 to -122.45 + (it % 37) * 0.0002 }
        val world = TrackTrailGeometry.worldPoints(coords)
        val out = DoubleArray(world.size)
        for (heading in listOf(0.0, 90.0, 37.5, 271.0)) {
            for (zoom in listOf(3.0, 15.4, 20.0)) {
                val camera = MapCamera(37.787, -122.44, zoom, heading, w, h)
                TrackTrailGeometry.project(world, camera, out)
                coords.forEachIndexed { i, (lat, lon) ->
                    val want = camera.screenPoint(lat, lon)
                    assertEquals("x h=$heading z=$zoom #$i", want.x, out[2 * i], 0.01)
                    assertEquals("y h=$heading z=$zoom #$i", want.y, out[2 * i + 1], 0.01)
                }
            }
        }
    }

    @Test fun headingNinetyTurnsEastToUp() {
        // map rotated 90 clockwise: a point due east of centre ends up above it
        val camera = MapCamera(37.787, -122.44, 15.0, 90.0, w, h)
        val world = TrackTrailGeometry.worldPoints(listOf(37.787 to -122.44, 37.787 to -122.43))
        val out = DoubleArray(world.size)
        TrackTrailGeometry.project(world, camera, out)
        assertEquals(w / 2, out[0], 1e-6)
        assertEquals(h / 2, out[1], 1e-6)
        assertEquals(w / 2, out[2], 0.01)
        assertTrue(out[3] < h / 2)
    }

    @Test fun fiftyThousandPointsProjectAndThinQuickly() {
        // a regression back to per-point allocation or per-frame trig shows up here.
        // bound is generous on purpose, a real frame does this in well under it
        val coords = (0 until 50_000).map { 37.70 + it * 0.000004 to -122.50 + (it % 500) * 0.00004 }
        val world = TrackTrailGeometry.worldPoints(coords)
        val out = DoubleArray(world.size)
        val camera = MapCamera(37.80, -122.49, 13.0, 30.0, w, h)
        repeat(5) { // warm the JIT
            TrackTrailGeometry.project(world, camera, out)
            TrackTrailGeometry.thin(out, coords.size, w, h)
        }
        var best = Long.MAX_VALUE
        repeat(5) {
            val t0 = System.nanoTime()
            TrackTrailGeometry.project(world, camera, out)
            val runs = TrackTrailGeometry.thin(out, coords.size, w, h)
            best = minOf(best, System.nanoTime() - t0)
            assertTrue(runs.isNotEmpty())
        }
        assertTrue("50k project+thin took ${best / 1_000_000.0} ms", best < 50_000_000L)
    }

    @Test fun realCameraProjectionFollowsTheRoute() {
        val camera = MapCamera(37.787, -122.44, 15.0, 0.0, w, h)
        val route = listOf(37.787 to -122.446, 37.790 to -122.440, 37.785 to -122.435)
        val out = TrackTrailGeometry.screenRuns(route, w, h) { lat, lon -> camera.screenPoint(lat, lon) }
        assertEquals(1, out.size)
        val r = out[0]
        assertEquals(3, r.size)
        // heading east, so x keeps growing; second leg goes north (up) then back down
        assertTrue(r[0].x < r[1].x)
        assertTrue(r[1].x < r[2].x)
        assertTrue(r[1].y < r[0].y)
        assertTrue(r[2].y > r[1].y)
    }
}
