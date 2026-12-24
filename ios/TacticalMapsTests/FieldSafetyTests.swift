import CoreLocation
import MapKit
import XCTest
@testable import TacticalMaps

final class FieldSafetyTests: XCTestCase {
    func testQuickPinPrefersVisibleActiveLayerThenVisibleFallback() {
        let first = DrawingLayer(name: "First", defaultColorHex: "#112233")
        var active = DrawingLayer(name: "Active", defaultColorHex: "#FF8800")
        XCTAssertEqual(DropPinMissionMutation.visibleLayerID(active: active.id, layers: [first, active]), active.id)
        active.visible = false
        XCTAssertEqual(DropPinMissionMutation.visibleLayerID(active: active.id, layers: [first, active]), first.id)
        XCTAssertNil(DropPinMissionMutation.visibleLayerID(active: nil, layers: [active]))
    }

    func testUTMWithLetterSListsTheStandardReadingBeforeTheHemisphereOne() {
        // A USGS style readout for Arizona. S is the latitude band there (32 to 40 N), and
        // TacMap's own header would print the same letter for the southern hemisphere.
        let output = OfflineSearchEngine.search(
            "12S 444455mE 3605511mN", anchor: .init(latitude: 45, longitude: 10), records: [])
        XCTAssertTrue(output.recognizedCoordinateInput)
        XCTAssertEqual(output.results.map(\.id), ["coordinate:utm-band", "coordinate:utm-south"])
        guard output.results.count == 2 else { return }
        XCTAssertEqual(output.results[0].coordinate.latitude, 32.585676, accuracy: 0.00001)
        XCTAssertEqual(output.results[0].coordinate.longitude, -111.591844, accuracy: 0.00001)
        XCTAssertEqual(output.results[1].coordinate.latitude, -57.689188, accuracy: 0.00001)
        XCTAssertNotEqual(output.results[0].title, output.results[1].title,
                          "the two rows have to say which is which")
    }

    func testTypingLocalNameDoesNotRequestPlacesEvenWithOnlineWeatherEnabled() async throws {
        let offline = OfflineSearchEngine.search("Cedar Grove", anchor: .init(latitude: 45, longitude: 10), records: [])
        _ = try await OnlinePlaceLookup.perform(rawQuery: "Cedar Grove", offlineOutput: offline, onlineLookups: true) {
            XCTFail("Typing alone must never contact the place provider")
            return []
        }
        _ = try await OnlinePlaceLookup.perform(rawQuery: "Cedar Grove", offlineOutput: offline,
                                               onlineLookups: true, submittedQuery: "Cedar") {
            XCTFail("A prior submission must not authorise edited text")
            return []
        }
    }

    func testVisibilityUsesOnlyTheCurrentObservation() throws {
        let data = Data(#"{"current":{"temperature_2m":20,"wind_speed_10m":3,"wind_gusts_10m":4,"weather_code":0,"visibility":400},"hourly":{"time":["2026-06-01T00:00"],"visibility":[12000]}}"#.utf8)
        let reading = try XCTUnwrap(WeatherService.decode(data))
        XCTAssertEqual(reading.visibilityM, 400)
        XCTAssertEqual(UAVAssessment.risk(for: reading), .danger)
    }

    func testWeatherRequiresACompleteCurrentSampleAcrossQuarterHours() throws {
        for offset in [0, 900, 1800, 2700] {
            let time = 1_800_000_000 + offset
            let raw = #"{"current":{"time":\#(time),"temperature_2m":20,"wind_speed_10m":3,"wind_gusts_10m":4,"weather_code":0,"visibility":12000}}"#
            let sample = try XCTUnwrap(WeatherService.decode(Data(raw.utf8)))
            let now = Date(timeIntervalSince1970: Double(time))
            XCTAssertEqual(UAVAssessment.risk(for: sample, now: now), .safe)
            XCTAssertEqual(UAVAssessment.risk(for: sample, now: now.addingTimeInterval(1801)), .insufficient)
            XCTAssertEqual(UAVAssessment.risk(for: sample, now: now.addingTimeInterval(-121)), .insufficient)
            let noVisibility = raw.replacingOccurrences(of: #","visibility":12000"#, with: "")
            let partial = try XCTUnwrap(WeatherService.decode(Data(noVisibility.utf8)))
            XCTAssertEqual(UAVAssessment.risk(for: partial, now: now), .insufficient)
        }
    }

    func testMissingMetricsAndThunderstormsNeverGetGreen() {
        let missing = WeatherReading(temperatureC: nil, windSpeedMs: nil, windGustsMs: nil, visibilityM: nil, weatherCode: nil)
        XCTAssertEqual(UAVAssessment.risk(for: missing), .insufficient)
        for code in [56, 67, 82, 95, 96, 97, 99] {
            let storm = WeatherReading(temperatureC: 18, windSpeedMs: 2, windGustsMs: 4, visibilityM: 10000, weatherCode: code)
            XCTAssertEqual(UAVAssessment.risk(for: storm), .danger)
        }
    }

    @MainActor func testMovingGPSDoesNotChangeTheCoordinateCopiedFromTheCrosshair() {
        let vm = MapViewModel()
        let first = CLLocation(latitude: 45, longitude: 10)
        vm.userLocationDidUpdate(first)
        vm.userLocationDidUpdate(CLLocation(latitude: 45.001, longitude: 10.001))
        XCTAssertEqual(vm.cameraCentre.latitude, 45)
        XCTAssertEqual(vm.headerWGS84, MapViewModel.wgs84Text(for: first.coordinate))
        XCTAssertEqual(vm.headerUTM, MGRSFormatter.utm(from: first.coordinate))
        XCTAssertEqual(vm.headerMGRS, MGRSFormatter.string(from: first.coordinate))
        let target = CLLocationCoordinate2D(latitude: -33.8568, longitude: 151.2153)
        vm.mapRegionDidChange(MKCoordinateRegion(center: target, latitudinalMeters: 2500, longitudinalMeters: 2500),
                             animated: false, byUser: false)
        XCTAssertEqual(vm.headerWGS84, MapViewModel.wgs84Text(for: target))
    }

    @MainActor func testFirstFixDoesNotUndoAPan() {
        let vm = MapViewModel()
        vm.mapRegionDidChange(MKCoordinateRegion(center: .init(latitude: 10, longitude: 20),
                                                latitudinalMeters: 1500, longitudinalMeters: 1500),
                             animated: false, byUser: true)
        vm.userLocationDidUpdate(CLLocation(latitude: 45, longitude: 10))
        XCTAssertEqual(vm.cameraCentre.latitude, 10)
        XCTAssertEqual(vm.cameraCentre.longitude, 20)
    }

    @MainActor func testSelectingAResultBeforeTheFirstFixPreservesTheTarget() {
        let vm = MapViewModel()
        vm.browse(to: MKCoordinateRegion(center: .init(latitude: 11, longitude: 22),
                                         latitudinalMeters: 2500, longitudinalMeters: 2500))
        vm.userLocationDidUpdate(CLLocation(latitude: 45, longitude: 10))
        XCTAssertEqual(vm.headerCoordinate.latitude, 11)
        XCTAssertEqual(vm.headerCoordinate.longitude, 22)
    }

    @MainActor func testAltitudeOnlyFollowsAValidFixAtTheCrosshair() {
        let vm = MapViewModel()
        let fix = CLLocation(coordinate: .init(latitude: 45, longitude: 10), altitude: 567,
                             horizontalAccuracy: 5, verticalAccuracy: 3, timestamp: Date())
        vm.userLocationDidUpdate(fix)
        XCTAssertEqual(vm.crosshairAltitude, 567)
        vm.userLocationDidUpdate(CLLocation(coordinate: fix.coordinate, altitude: 567,
                                            horizontalAccuracy: 5, verticalAccuracy: -1, timestamp: Date()))
        XCTAssertNil(vm.crosshairAltitude)
        vm.userLocationDidUpdate(fix)
        vm.cameraCentre = .init(latitude: 45.001, longitude: 10.001)
        XCTAssertNil(vm.crosshairAltitude)
        vm.userLocationDidUpdate(nil)
        XCTAssertNil(vm.mapLocation)
    }

    @MainActor func testOldFixCannotMoveTheCameraOrConsumeInitialCentring() {
        let vm = MapViewModel()
        let stale = CLLocation(coordinate: .init(latitude: 45, longitude: 10), altitude: 0,
                               horizontalAccuracy: 5, verticalAccuracy: 5, timestamp: Date(timeIntervalSinceNow: -90))
        vm.userLocationDidUpdate(stale)
        XCTAssertEqual(vm.cameraCentre.latitude, 0)
        vm.userLocationDidUpdate(CLLocation(latitude: 11, longitude: 21))
        XCTAssertEqual(vm.cameraCentre.latitude, 11)
        vm.centreOnUser(stale)
        XCTAssertEqual(vm.cameraCentre.latitude, 11)
    }
}
