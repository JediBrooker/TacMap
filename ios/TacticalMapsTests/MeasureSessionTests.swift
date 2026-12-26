import XCTest
import CoreLocation
@testable import TacticalMaps

final class MeasureSessionTests: XCTestCase {
    private func rectangle(_ west: Double, _ east: Double, reverse: Bool = false) -> MeasureSession {
        let session = MeasureSession()
        session.start()
        // The top edge and the implicit closing edge both cross the seam.
        let vertices = [(0.0, west), (0.01, west), (0.01, east), (0.0, east)]
        for (lat, lon) in reverse ? Array(vertices.reversed()) : vertices {
            session.addPoint(.init(latitude: lat, longitude: lon))
        }
        return session
    }

    func testRouteProjectsLocallyFromEitherSideOfTheSeam() {
        let session = rectangle(179.99, -179.99)
        for lon in [-179.99, 179.99] {
            let camera = MapCamera(center: .init(latitude: 0, longitude: lon), zoom: 12,
                                   headingDegrees: 35, viewportSize: CGSize(width: 400, height: 400))
            let rendered = session.renderPoints(near: lon).map { camera.screenPoint(for: $0) }
            XCTAssertEqual(rendered.count, 4)
            for (screen, point) in zip(rendered, session.points) {
                let tap = camera.coordinate(for: screen, wrapLongitude: true)
                XCTAssertEqual(tap.longitude, point.longitude, accuracy: 0.0000001)
                XCTAssertEqual(tap.latitude, point.latitude, accuracy: 0.0000001)
            }
            XCTAssertTrue(rendered.allSatisfy { hypot($0.x - 200, $0.y - 200) < 70 })
        }
        XCTAssertEqual(session.points.last?.longitude, -179.99)
    }

    func testShortEdgesAcrossDateLinePreserveAreaInBothDirections() throws {
        let ordinary = try XCTUnwrap(rectangle(-0.01, 0.01).enclosedAreaSquareMeters)
        XCTAssertEqual(ordinary, 2_478_406, accuracy: 5)
        for reverse in [false, true] {
            let seam = rectangle(179.99, -179.99, reverse: reverse)
            XCTAssertEqual(try XCTUnwrap(seam.enclosedAreaSquareMeters), ordinary, accuracy: 0.01)
        }
    }
}
