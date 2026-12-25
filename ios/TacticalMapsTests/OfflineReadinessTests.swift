import XCTest
import CoreLocation
@testable import TacticalMaps

final class OfflineReadinessTests: XCTestCase {
    // The date-line cases below are this function on its own. Pack metadata with west > east
    // is thrown out when the pack is opened (MBTilesStore wants minLon < maxLon), so no real
    // pack gets here with bounds like that today. Kept so the rule is right if that changes.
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

    func testSheetCoverageIsDecidedByGeometryBeforeTheRaster() {
        let crop = [CGPoint(x: 0, y: 0), CGPoint(x: 2, y: 0), CGPoint(x: 2, y: 2), CGPoint(x: 0, y: 2)]
        let inside = CGPoint(x: 1, y: 1), outside = CGPoint(x: 5, y: 5)
        XCTAssertEqual(OfflineCoverage.sheet(spot: inside, crop: crop, render: .ready), .inside)
        XCTAssertEqual(OfflineCoverage.sheet(spot: inside, crop: crop, render: .preparing), .loading)
        XCTAssertEqual(OfflineCoverage.sheet(spot: inside, crop: crop, render: .none), .loading)
        // Off the sheet needs no raster. With the camera away from the sheet there may
        // never be one, and "Opening map…" would sit there for good.
        XCTAssertEqual(OfflineCoverage.sheet(spot: outside, crop: crop, render: .none), .outside)
        XCTAssertEqual(OfflineCoverage.sheet(spot: outside, crop: crop, render: .ready), .outside)
        // nil = the sheet's projection cant place the crosshair at all, which is what
        // happens a quarter of the globe away from a UTM sheet
        XCTAssertEqual(OfflineCoverage.sheet(spot: nil, crop: crop, render: .ready), .outside)
        XCTAssertEqual(OfflineCoverage.sheet(spot: nil, crop: crop, render: .none), .outside)
        XCTAssertEqual(OfflineCoverage.sheet(spot: nil, crop: [], render: .ready), .unknown)
        XCTAssertEqual(OfflineCoverage.sheet(spot: inside, crop: [], render: .ready), .unknown)
    }

    func testResolveOnARealSheet() throws {
        let url = try XCTUnwrap(PDFTileRenderFixtureTests.testdataURL("geopdf/tacmap_grid_sf_iso.pdf"))
        let georef = try XCTUnwrap(GeoPDFReader.read(url: url)?.georef)
        let sheet = PDFMapSource(url: url, georef: georef)
        let onSheet = CLLocationCoordinate2D(latitude: 37.766, longitude: -122.44)
        let elsewhere = CLLocationCoordinate2D(latitude: 40, longitude: -100)
        func at(_ c: CLLocationCoordinate2D, visible: Bool = true,
                _ render: PDFRenderStatus = .ready) -> OfflineCoverage {
            OfflineCoverage.resolve(source: sheet, at: c, pdfVisible: visible, render: render)
        }
        XCTAssertEqual(at(onSheet), .inside)
        XCTAssertEqual(at(onSheet, .preparing), .loading)
        XCTAssertEqual(at(onSheet, visible: false), .hidden)
        XCTAssertEqual(at(elsewhere), .outside)
        XCTAssertEqual(at(elsewhere, .none), .outside)
        XCTAssertEqual(at(.init(latitude: 37.766, longitude: 60)), .outside)
        XCTAssertEqual(at(.init(latitude: .nan, longitude: 0)), .unknown)
    }

    func testOldFixAgeMovesUpToMinutesAndHours() {
        XCTAssertEqual(FieldFix.staleAge(seconds: 119), .init(value: 119, unit: .seconds))
        XCTAssertEqual(FieldFix.staleAge(seconds: 120), .init(value: 2, unit: .minutes))
        XCTAssertEqual(FieldFix.staleAge(seconds: 7_199), .init(value: 119, unit: .minutes))
        XCTAssertEqual(FieldFix.staleAge(seconds: 7_200), .init(value: 2, unit: .hours))
        XCTAssertEqual(FieldFix.staleAge(seconds: 180_000), .init(value: 50, unit: .hours))
    }

    func testOnlyAMissingFixOffersTheLocationAction() {
        // with a fix on screen that action recentres the map, which moves the crosshair
        // the coverage row is being judged at
        XCTAssertTrue(FieldFix.missing.offersLocationAction)
        XCTAssertFalse(FieldFix.current(seconds: 3, metres: 5).offersLocationAction)
        XCTAssertFalse(FieldFix.stale(seconds: 900, metres: 5).offersLocationAction)
    }

    func testFixAgeNeverPresentsAnExpiredOrInvalidFixAsCurrent() {
        XCTAssertEqual(FieldFix(age: 29.9, accuracy: 4.9), .current(seconds: 29, metres: 5))
        XCTAssertEqual(FieldFix(age: 30, accuracy: 7), .stale(seconds: 30, metres: 7))
        XCTAssertEqual(FieldFix(age: .nan, accuracy: 4), .missing)
        XCTAssertEqual(FieldFix(age: -12, accuracy: 4), .missing)
        XCTAssertEqual(FieldFix(age: 5, accuracy: -1), .missing)
    }
}
