import XCTest
import CoreLocation
@testable import TacticalMaps

final class OfflineReadinessTests: XCTestCase {
    func testOnlyRealBoundsCountIncludingDateLinePacks() {
        func test(_ longitude: Double) -> OfflineCoverage {
            OfflineCoverage.tiles(at: .init(latitude: 0, longitude: longitude),
                                  south: -1, west: 179, north: 1, east: -179)
        }
        XCTAssertEqual(test(179.5), .inside)
        XCTAssertEqual(test(-179.5), .inside)
        XCTAssertEqual(test(0), .outside)
        XCTAssertEqual(test(178.99), .outside)
        XCTAssertEqual(test(.nan), .unknown)
        XCTAssertEqual(OfflineCoverage.tiles(at: .init(latitude: 0, longitude: 0),
                                              south: 1, west: -1, north: -1, east: 1), .unknown)
    }

    func testRotatedSheetAndProvisionalPlacement() {
        let crop = [CGPoint(x: 0, y: 1), CGPoint(x: 1, y: 0), CGPoint(x: 2, y: 1), CGPoint(x: 1, y: 2)]
        XCTAssertEqual(OfflineCoverage.page(point: CGPoint(x: 1, y: 1), crop: crop), .inside)
        XCTAssertEqual(OfflineCoverage.page(point: CGPoint(x: 0.2, y: 0.2), crop: crop), .outside)
        XCTAssertEqual(OfflineCoverage.page(point: nil, crop: crop), .unknown)
        XCTAssertEqual(OfflineCoverage.page(point: CGPoint(x: 1, y: 1), crop: []), .unknown)
    }

    func testFixAgeNeverPresentsAnExpiredOrInvalidFixAsCurrent() {
        XCTAssertEqual(FieldFix(age: 29.9, accuracy: 4.9), .current(seconds: 29, metres: 5))
        XCTAssertEqual(FieldFix(age: 30, accuracy: 7), .stale(seconds: 30, metres: 7))
        XCTAssertEqual(FieldFix(age: .nan, accuracy: 4), .missing)
        XCTAssertEqual(FieldFix(age: -12, accuracy: 4), .missing)
        XCTAssertEqual(FieldFix(age: 5, accuracy: -1), .missing)
    }
}
