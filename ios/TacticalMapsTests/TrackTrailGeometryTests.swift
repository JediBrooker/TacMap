import XCTest
import CoreLocation
import CoreGraphics
@testable import TacticalMaps

/// Track trail projection + thinning. Android runs the same cases in
/// TrackTrailGeometryTest.kt, if you change one change both.
final class TrackTrailGeometryTests: XCTestCase {

    private let viewport = CGRect(x: 0, y: 0, width: 400, height: 800)

    /// Fake projection: longitude is x, latitude is y, one degree per point.
    /// Keeps the numbers readable, the real camera has its own tests.
    private func flat(_ c: CLLocationCoordinate2D) -> CGPoint {
        CGPoint(x: c.longitude, y: c.latitude)
    }

    private func coord(_ x: Double, _ y: Double) -> CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: y, longitude: x)
    }

    func testEmptyTrackDrawsNothing() {
        XCTAssertTrue(TrackTrailGeometry.screenRuns([], viewport: viewport, project: flat).isEmpty)
    }

    func testOnePointTrackDrawsNothing() {
        let runs = TrackTrailGeometry.screenRuns([coord(10, 10)], viewport: viewport, project: flat)
        XCTAssertTrue(runs.isEmpty, "one fix is just the dot, no line yet")
    }

    func testTwoPointsMakeOneSegment() {
        let runs = TrackTrailGeometry.screenRuns([coord(10, 10), coord(50, 60)],
                                                 viewport: viewport, project: flat)
        XCTAssertEqual(runs, [[CGPoint(x: 10, y: 10), CGPoint(x: 50, y: 60)]])
    }

    func testThinsDensePointsButKeepsBothEnds() {
        // 10k fixes along a 300pt line, way denser than the screen can show
        let coords = (0..<10_000).map { coord(50 + Double($0) * 0.03, 100) }
        let runs = TrackTrailGeometry.screenRuns(coords, viewport: viewport, project: flat)
        XCTAssertEqual(runs.count, 1)
        let run = runs[0]
        XCTAssertLessThanOrEqual(run.count, 202, "spacing is 1.5pt so ~200 vertices max")
        XCTAssertGreaterThan(run.count, 100)
        XCTAssertEqual(run.first, CGPoint(x: 50, y: 100))
        XCTAssertEqual(run.last!.x, 50 + 9_999 * 0.03, accuracy: 1e-9, "newest fix always kept")
        for (a, b) in zip(run, run.dropFirst()).dropLast() {
            XCTAssertGreaterThanOrEqual(hypot(b.x - a.x, b.y - a.y), TrackTrailGeometry.minSpacing - 1e-9)
        }
    }

    func testNewestPointKeptEvenWhenTooCloseToTheLastKeptOne() {
        let runs = TrackTrailGeometry.screenRuns([coord(10, 10), coord(40, 10), coord(40.5, 10)],
                                                 viewport: viewport, project: flat)
        XCTAssertEqual(runs.first?.last, CGPoint(x: 40.5, y: 10))
        XCTAssertEqual(runs.first?.count, 3)
    }

    func testTrackEntirelyOffScreenDrawsNothing() {
        let coords = (0..<50).map { coord(1_000 + Double($0) * 10, 2_000) }
        XCTAssertTrue(TrackTrailGeometry.screenRuns(coords, viewport: viewport, project: flat).isEmpty)
    }

    func testLeavingAndReenteringTheViewportSplitsTheRun() {
        // on screen, way off to the right for a while, then back
        let coords = [coord(10, 10), coord(100, 10), coord(2_000, 10), coord(2_100, 10),
                      coord(3_000, 10), coord(2_200, 20), coord(300, 20), coord(200, 20)]
        let runs = TrackTrailGeometry.screenRuns(coords, viewport: viewport, project: flat)
        XCTAssertEqual(runs.count, 2)
        // first run reaches out to where it leaves, second starts where it comes back
        XCTAssertEqual(runs[0], [CGPoint(x: 10, y: 10), CGPoint(x: 100, y: 10), CGPoint(x: 2_000, y: 10)])
        XCTAssertEqual(runs[1], [CGPoint(x: 2_200, y: 20), CGPoint(x: 300, y: 20), CGPoint(x: 200, y: 20)])
    }

    func testSegmentCrossingTheViewportIsKeptEvenWithBothEndsOffScreen() {
        let runs = TrackTrailGeometry.screenRuns([coord(-500, 400), coord(900, 400)],
                                                 viewport: viewport, project: flat)
        XCTAssertEqual(runs.count, 1)
    }

    func testUnprojectablePointBreaksTheRun() {
        let coords = [coord(10, 10), coord(20, 10), coord(.nan, 10), coord(30, 30), coord(40, 30)]
        let runs = TrackTrailGeometry.screenRuns(coords, viewport: viewport, project: flat)
        XCTAssertEqual(runs.count, 2)
        XCTAssertTrue(runs.allSatisfy { run in run.allSatisfy { $0.x.isFinite && $0.y.isFinite } })
    }

    func testThinnedTailIsNotLostWhenTheTrackLeavesTheScreen() {
        // the point right before it leaves gets thinned as too close, but the
        // run still has to reach it or there'd be a gap at the edge
        // (viewport is 400 wide + 16 margin, so 416.8 is just past the edge)
        let coords = [coord(300, 10), coord(415.5, 10), coord(416.8, 10), coord(5_000, 10)]
        let runs = TrackTrailGeometry.screenRuns(coords, viewport: viewport, project: flat)
        XCTAssertEqual(runs, [[CGPoint(x: 300, y: 10), CGPoint(x: 415.5, y: 10), CGPoint(x: 416.8, y: 10)]])
    }

    func testFastProjectionMatchesTheCameraToSubPixel() {
        // the per-frame path skips MapCamera.screenPoint, so pin it to it
        let coords = (0..<500).map {
            CLLocationCoordinate2D(latitude: 37.78 + Double($0) * 0.00003,
                                   longitude: -122.45 + Double($0 % 37) * 0.0002)
        }
        let world = TrackTrailGeometry.worldPoints(coords)
        var out: [CGPoint] = []
        for heading in [0.0, 90.0, 37.5, 271.0] {
            for zoom in [3.0, 15.4, 20.0] {
                let camera = MapCamera(center: CLLocationCoordinate2D(latitude: 37.787, longitude: -122.44),
                                       zoom: zoom, headingDegrees: heading, viewportSize: viewport.size)
                TrackTrailGeometry.project(world: world, camera: camera, into: &out)
                for (i, c) in coords.enumerated() {
                    let want = camera.screenPoint(for: c)
                    XCTAssertEqual(out[i].x, want.x, accuracy: 0.01, "x h=\(heading) z=\(zoom) #\(i)")
                    XCTAssertEqual(out[i].y, want.y, accuracy: 0.01, "y h=\(heading) z=\(zoom) #\(i)")
                }
            }
        }
    }

    func testHeadingNinetyTurnsEastToUp() {
        // map rotated 90 clockwise: a point due east of centre ends up above it
        let centre = CLLocationCoordinate2D(latitude: 37.787, longitude: -122.44)
        let camera = MapCamera(center: centre, zoom: 15, headingDegrees: 90, viewportSize: viewport.size)
        var out: [CGPoint] = []
        TrackTrailGeometry.project(world: TrackTrailGeometry.worldPoints(
            [centre, CLLocationCoordinate2D(latitude: 37.787, longitude: -122.43)]), camera: camera, into: &out)
        XCTAssertEqual(out[0].x, viewport.midX, accuracy: 1e-6)
        XCTAssertEqual(out[0].y, viewport.midY, accuracy: 1e-6)
        XCTAssertEqual(out[1].x, viewport.midX, accuracy: 0.01)
        XCTAssertLessThan(out[1].y, viewport.midY)
    }

    func testFiftyThousandPointsProjectAndThinQuickly() {
        // a regression back to per-point closures/trig per frame shows up here.
        // Debug builds are unoptimised so the bound is loose on purpose
        let coords = (0..<50_000).map {
            CLLocationCoordinate2D(latitude: 37.70 + Double($0) * 0.000004,
                                   longitude: -122.50 + Double($0 % 500) * 0.00004)
        }
        let world = TrackTrailGeometry.worldPoints(coords)
        let camera = MapCamera(center: CLLocationCoordinate2D(latitude: 37.80, longitude: -122.49),
                               zoom: 13, headingDegrees: 30, viewportSize: viewport.size)
        var out: [CGPoint] = []
        var best = Double.infinity
        for _ in 0..<5 {
            let t0 = CFAbsoluteTimeGetCurrent()
            TrackTrailGeometry.project(world: world, camera: camera, into: &out)
            let runs = TrackTrailGeometry.thin(out, viewport: viewport)
            best = min(best, CFAbsoluteTimeGetCurrent() - t0)
            XCTAssertFalse(runs.isEmpty)
        }
        print("[trail] 50k project+thin best \(best * 1000) ms")
        XCTAssertLessThan(best, 0.1, "50k project+thin took \(best * 1000) ms")
    }

    func testRealCameraProjectionFollowsTheRoute() {
        let camera = MapCamera(center: CLLocationCoordinate2D(latitude: 37.787, longitude: -122.44),
                               zoom: 15, headingDegrees: 0,
                               viewportSize: viewport.size)
        let route = [CLLocationCoordinate2D(latitude: 37.787, longitude: -122.446),
                     CLLocationCoordinate2D(latitude: 37.790, longitude: -122.440),
                     CLLocationCoordinate2D(latitude: 37.785, longitude: -122.435)]
        let runs = TrackTrailGeometry.screenRuns(route, viewport: viewport) { camera.screenPoint(for: $0) }
        XCTAssertEqual(runs.count, 1)
        XCTAssertEqual(runs[0].count, 3)
        // heading east, so x keeps growing; second leg goes north (up) then back down
        XCTAssertLessThan(runs[0][0].x, runs[0][1].x)
        XCTAssertLessThan(runs[0][1].x, runs[0][2].x)
        XCTAssertLessThan(runs[0][1].y, runs[0][0].y)
        XCTAssertGreaterThan(runs[0][2].y, runs[0][1].y)
    }

    func testTwentyThousandLiveFixesOnlyProjectTheAppendedSuffix() {
        let centre = coord(151.2, -33.86)
        var camera = MapCamera(center: centre, zoom: 13, headingDegrees: 30, viewportSize: viewport.size)
        let start = Date()
        let fixes = (0..<20_000).map { i in
            TrackPoint(coordinate: coord(151.18 + Double(i) * 0.000002, -33.86),
                       elevation: nil, time: start.addingTimeInterval(Double(i)))
        }
        var trail = TrackTrailProjection()
        var projected = 0
        let began = CFAbsoluteTimeGetCurrent()
        for fix in fixes {
            trail.append([fix])
            projected += trail.update(camera: camera, viewport: viewport)
            _ = trail.path
        }
        let elapsed = CFAbsoluteTimeGetCurrent() - began
        print("[trail] 20k incremental fixes, including thinning and path updates: \(elapsed * 1000) ms")
        XCTAssertEqual(projected, 20_000, "Never reproject unchanged history on a fixed camera")
        XCTAssertEqual(trail.update(camera: camera, viewport: viewport), 0)
        let end = camera.screenPoint(for: fixes.last!.coordinate)
        XCTAssertEqual(trail.path.currentPoint.x, end.x, accuracy: 0.01)
        XCTAssertEqual(trail.path.currentPoint.y, end.y, accuracy: 0.01)

        camera.headingDegrees = 90
        XCTAssertEqual(trail.update(camera: camera, viewport: viewport), 20_000)
        let rotated = camera.screenPoint(for: fixes.last!.coordinate)
        XCTAssertEqual(trail.path.currentPoint.x, rotated.x, accuracy: 0.01)
        XCTAssertEqual(trail.path.currentPoint.y, rotated.y, accuracy: 0.01)
        trail.replace(with: Array(fixes.prefix(1)))
        XCTAssertEqual(trail.update(camera: camera, viewport: viewport), 1)
        XCTAssertTrue(trail.path.isEmpty, "Never draw a segment between outings")
    }

    func testIncrementalTrailMatchesOneShotAcrossViewportGapsAndThinnedTails() {
        let camera = MapCamera(center: coord(151, -33), zoom: 14, headingDegrees: 51, viewportSize: viewport.size)
        let route = [10.0, 20, 20.1, 20.3, 300, 416.5, 416.8, 5000, 5500, 160, 159.9, 110, 109.99]
        var trail = TrackTrailProjection()
        var coords: [CLLocationCoordinate2D] = []
        for x in route {
            let coordinate = camera.coordinate(for: CGPoint(x: x, y: 100))
            coords.append(coordinate)
            trail.append([TrackPoint(coordinate: coordinate, elevation: nil, time: Date())])
            _ = trail.update(camera: camera, viewport: viewport)
            var screen: [CGPoint] = []
            TrackTrailGeometry.project(world: TrackTrailGeometry.worldPoints(coords), camera: camera, into: &screen)
            let expected = TrackTrailGeometry.path(for: TrackTrailGeometry.thin(screen, viewport: viewport))
            XCTAssertEqual(trail.path, expected)
        }
    }

    func testNewFixDoesNotMutateThePathAlreadyHandedToTheMap() {
        let camera = MapCamera(center: coord(0, 0), zoom: 15, headingDegrees: 0, viewportSize: viewport.size)
        var trail = TrackTrailProjection()
        trail.append([0.0, 0.001].map { TrackPoint(coordinate: coord($0, 0), elevation: nil, time: Date()) })
        trail.update(camera: camera, viewport: viewport)
        let displayed = trail.path
        let oldEnd = displayed.currentPoint
        trail.append([TrackPoint(coordinate: coord(0.002, 0), elevation: nil, time: Date())])
        trail.update(camera: camera, viewport: viewport)
        XCTAssertEqual(displayed.currentPoint, oldEnd)
        XCTAssertNotEqual(displayed.currentPoint, trail.path.currentPoint)
    }
}
