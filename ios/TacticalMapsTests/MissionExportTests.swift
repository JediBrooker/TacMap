import XCTest
@testable import TacticalMaps

@MainActor
final class MissionExportTests: XCTestCase {
    private let layer = DrawingLayer(name: "Operations", defaultColorHex: "#abc123")

    private func pins(_ count: Int) -> [Waypoint] {
        (0..<count).map { i in
            Waypoint(name: "Synthetic pin \(i)", latitude: 45, longitude: 10, layerID: layer.id)
        }
    }

    /// Check that a main-actor job can run *during* encoding. A single yield
    /// before starting a synchronous export would still block the map.
    private func checkResponsiveness(_ export: () async throws -> URL?) async throws {
        let before = SyncCostCounters.value(SyncCostCounters.geoJSONExport)
        let heartbeat = Task { @MainActor in
            while !Task.isCancelled {
                if SyncCostCounters.value(SyncCostCounters.geoJSONExport) > before { return true }
                try? await Task.sleep(nanoseconds: 1_000_000)
            }
            return false
        }
        defer { heartbeat.cancel() }
        let file = try await export()
        heartbeat.cancel()
        defer { ExportFileSecurity.remove(file) }
        let responded = await heartbeat.value
        XCTAssertNotNil(file)
        XCTAssertTrue(responded, "The main actor was blocked for the whole export")
    }

    func testCancelledShareActivityKeepsTheFileForAnotherGo() {
        // the share sheet was closed without picking anything
        XCTAssertTrue(ShareSheetView.removesFiles(after: nil, completed: false))
        XCTAssertTrue(ShareSheetView.removesFiles(after: .mail, completed: true))
        // Mail was opened and cancelled. The sheet is still up, and the next thing the
        // user picks has to find the file there.
        XCTAssertFalse(ShareSheetView.removesFiles(after: .mail, completed: false))
    }

    @MainActor func testSymbolImageCacheKeepsSizesApart() throws {
        let spec = MilitarySymbolSpec(affiliation: .hostile, echelon: .team)
        let large = try XCTUnwrap(MilitarySymbolRenderer.image(for: spec, size: 96))
        let small = try XCTUnwrap(MilitarySymbolRenderer.image(for: spec, size: 24))
        XCTAssertGreaterThan(large.size.width, small.size.width,
                             "a KMZ icon must not come out at whatever size the map drew first")
    }

    func testMissionEncodingLeavesTheMainActorResponsive() async throws {
        let points = pins(1_000)
        try await checkResponsiveness {
            try await MissionObjectExport.exportToFile(waypoints: points, drawings: [], layers: [layer])
        }
    }

    func testPreparingTheFilteredPreviewLeavesTheMainActorResponsive() async throws {
        let source = GeoJSONExportSnapshot(waypoints: pins(1_000), drawings: [], layers: [layer])
        try await checkResponsiveness {
            try await source.prepare(allLayers: false, includeNotes: false).url
        }
    }

    func testCancelledPreviewDoesNotReturnAShareableFile() async throws {
        let source = GeoJSONExportSnapshot(waypoints: pins(10), drawings: [], layers: [layer])
        let work = Task { @MainActor in
            try await source.prepare(allLayers: true, includeNotes: true)
        }
        work.cancel()
        do {
            let preview = try await work.value
            ExportFileSecurity.remove(preview.url)
            XCTFail("A cancelled preview should stop preparing the file")
        } catch is CancellationError {}
    }

    func testCancellingAMissionInProgressLeavesNoFile() async throws {
        let directory = try ExportFileSecurity.freshURL(fileName: "probe").deletingLastPathComponent()
        let original = try Set(FileManager.default.contentsOfDirectory(atPath: directory.path))
        // The cancel has to land while the export is still running. A small export can be
        // finished first on a fast machine, and that says nothing about cancelling, so go
        // bigger until one is caught in flight.
        var caughtInFlight = false
        for count in [1_000, 8_000, 64_000] where !caughtInFlight {
            let points = pins(count)
            let before = SyncCostCounters.value(SyncCostCounters.geoJSONExport)
            let work = Task { @MainActor in
                try await MissionObjectExport.exportToFile(waypoints: points, drawings: [], layers: [layer])
            }
            for _ in 0..<1_000 {
                if SyncCostCounters.value(SyncCostCounters.geoJSONExport) > before { break }
                try await Task.sleep(nanoseconds: 1_000_000)
            }
            work.cancel()
            do {
                // it finished before the cancel got there. clean up and try a bigger one
                ExportFileSecurity.remove(try await work.value)
            } catch is CancellationError {
                caughtInFlight = true
            }
        }
        XCTAssertTrue(caughtInFlight, "No export noticed the cancel while it was running")
        let remaining = try Set(FileManager.default.contentsOfDirectory(atPath: directory.path))
        XCTAssertTrue(remaining.isSubset(of: original))
    }

    private func waitUntilFinished(_ controller: MissionExportController) async throws {
        for _ in 0..<2_000 {
            if !controller.isPreparing { return }
            try await Task.sleep(nanoseconds: 1_000_000)
        }
        XCTFail("The share sheet never finished preparing")
    }

    func testOneShareUsesTheOriginalSnapshotAndDismissalRemovesIt() async throws {
        let controller = MissionExportController()
        var points = pins(1)
        controller.start(.geoJSON, waypoints: points, drawings: [], layers: [layer]) { XCTFail("\($0)") }
        XCTAssertTrue(controller.isPreparing)
        points[0].name = "Later sync change"
        controller.start(.kml, waypoints: points, drawings: [], layers: [layer]) { XCTFail("\($0)") }
        try await waitUntilFinished(controller)

        let share = try XCTUnwrap(controller.prepared)
        defer { ExportFileSecurity.remove(share.url) }
        XCTAssertEqual(share.title, MissionObjectExport.shareTitle)
        let imported = try GeoJSONImporter.parse(Data(contentsOf: share.url), existingLayers: [layer],
                                                 fallbackLayerID: layer.id)
        XCTAssertEqual(imported.waypoints.map(\.name), ["Synthetic pin 0"])
        controller.clear()
        XCTAssertNil(controller.prepared)
        XCTAssertFalse(FileManager.default.fileExists(atPath: share.url.path))
    }

    func testClearedWorkCannotReplaceANewerShare() async throws {
        let controller = MissionExportController()
        defer { controller.clear() }
        controller.start(.geoJSON, waypoints: pins(100), drawings: [], layers: [layer]) { XCTFail("\($0)") }
        controller.clear()
        XCTAssertFalse(controller.isPreparing)
        controller.start(.kml, waypoints: pins(1), drawings: [], layers: [layer]) { XCTFail("\($0)") }
        try await waitUntilFinished(controller)
        let share = try XCTUnwrap(controller.prepared)
        XCTAssertEqual(share.url.pathExtension, "kml")
        XCTAssertEqual(share.title, Messages.exportKmlTitle())
        XCTAssertTrue(try String(contentsOf: share.url, encoding: .utf8).contains("<name>Synthetic pin 0</name>"))
    }

    func testEncodingFailureEndsProgressWithoutOfferingAFile() async throws {
        let controller = MissionExportController()
        defer { controller.clear() }
        var points = pins(1)
        points[0].latitude = .nan
        var failure: Error?
        controller.start(.geoJSON, waypoints: points, drawings: [], layers: [layer]) { failure = $0 }
        try await waitUntilFinished(controller)
        XCTAssertNotNil(failure)
        XCTAssertNil(controller.prepared)
    }

    func testMissionFileRoundTripsGeometryNotesAndLayerMetadata() async throws {
        let time = Date(timeIntervalSince1970: 1_700_000_000)
        let hidden = DrawingLayer(name: "Unused", visible: false, defaultColorHex: "#ac01ef", createdAt: time)
        let pin = Waypoint(name: "OP", notes: "watch", latitude: -33.86, longitude: 151.21,
                           layerID: layer.id, createdAt: time)
        let path = DrawingShape(name: "Route", notes: "south", kind: .polyline, coordinates: [
            Coordinate2D(latitude: 45, longitude: -10), Coordinate2D(latitude: 44.75, longitude: -10)
        ], createdAt: time, layerID: layer.id)
        let url = try await MissionObjectExport.exportToFile(
            waypoints: [pin], drawings: [path], layers: [layer, hidden])
        defer { ExportFileSecurity.remove(url) }
        XCTAssertTrue(url.lastPathComponent.contains("-TacMap-MissionObjects-"))
        XCTAssertEqual(url.pathExtension, "geojson")
        #if !targetEnvironment(simulator)
        // File protection attributes are only available on a device.
        let attributes = try FileManager.default.attributesOfItem(atPath: url.path)
        XCTAssertEqual(attributes[.protectionKey] as? FileProtectionType, .complete)
        #endif
        let data = try Data(contentsOf: url)
        let root = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        let catalogue = try XCTUnwrap(root["tacticalmaps:layers"] as? [[String: Any]])
        XCTAssertEqual(catalogue.compactMap { $0["name"] as? String }, ["Operations", "Unused"])
        XCTAssertEqual(catalogue.last?["id"] as? String, hidden.id.uuidString.lowercased())
        XCTAssertEqual(catalogue.last?["created_at"] as? String, "2023-11-14T22:13:20Z")
        XCTAssertEqual(catalogue.last?["color"] as? String, "#AC01EF")
        XCTAssertEqual(catalogue.last?["visible"] as? Bool, false)
        let imported = try GeoJSONImporter.parse(data, existingLayers: [layer], fallbackLayerID: hidden.id)
        XCTAssertEqual(imported.waypoints, [pin])
        XCTAssertEqual(imported.drawings.first?.id, path.id)
        XCTAssertEqual(imported.drawings.first?.createdAt, time)
        XCTAssertEqual(imported.drawings.first?.coordinates, path.coordinates)
        XCTAssertEqual(imported.drawings.first?.notes, "south")
        XCTAssertEqual(imported.drawings.first?.layerID, layer.id)
    }

    /// Opt in with TEST_RUNNER_TACMAP_RUN_EXPORT_BENCHMARKS=1 xcodebuild test …
    func testMissionFileGeneration2500Waypoints() async throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["TACMAP_RUN_EXPORT_BENCHMARKS"] == "1")
        let points = pins(2_500)
        var milliseconds: [Double] = []
        var bytes = 0
        for _ in 0..<3 {
            let start = DispatchTime.now().uptimeNanoseconds
            let url = try await MissionObjectExport.exportToFile(waypoints: points, drawings: [], layers: [layer])
            milliseconds.append(Double(DispatchTime.now().uptimeNanoseconds - start) / 1_000_000)
            defer { ExportFileSecurity.remove(url) }
            let data = try Data(contentsOf: url)
            bytes = data.count
            let root = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
            XCTAssertEqual((root["features"] as? [Any])?.count, 2_500)
        }
        print("Export All 2500 points, bytes \(bytes), elapsed milliseconds \(milliseconds), median \(milliseconds.sorted()[1])")
    }
}
