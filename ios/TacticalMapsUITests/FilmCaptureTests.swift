import XCTest

/// Takes for the website film (scripts/film_capture/README.md). record.py films
/// each test as one continuous clip with `simctl io recordVideo`. Debug hooks
/// only import the public USGS fixtures, place the camera and set a calibration
/// target; everything on screen is the app's real UI. Actions are slow on
/// purpose, with a hold after each result so it reads on screen.
///
/// Skipped unless FILM_OUTPUT is set (TEST_RUNNER_FILM_OUTPUT), so CI and normal
/// test runs never execute it. CI's -only-testing list leaves it out as well.
final class FilmCaptureTests: XCTestCase {
    private let app = XCUIApplication()
    private let env = ProcessInfo.processInfo.environment
    private var output: URL?
    private var recording: String?
    private var taps: [[String: Double]] = []
    private var marks: [[String: Any]] = []

    private let mapCamera = "37.788,-122.445,15"
    private let paperCamera = "37.786,-122.438,15"
    private let paperOverviewCamera = "37.786,-122.438,13"
    private let teamCamera = "37.774,-122.445,14"
    private let twinPeaksCamera = "37.752,-122.447,14"
    // v2 takes. the track camera frames shots.json's ios-v2-track route (Pacific Heights, ~400 m)
    private let trackCamera = "37.7895,-122.4357,16"
    private let terrainCamera = "37.754,-122.453,14" // Twin Peaks + Mount Sutro, both ridges on screen
    private let ringsCamera = "37.770,-122.447,14" // 13.5 left the rings thin and pale; at 14 the 1.5 km ring fills the width
    // v2 team takes. ALPHA's camera; BRAVO's (FilmCaptureTest.TEAM_V2_CAMERA) is centred on bravoSpot,
    // ~380 m SE, so each phone's symbol lands where the other one can see it, not on top of the other's.
    // Zoom 15 so the four members (shots.json, a few hundred metres apart) and their labels read
    private let teamV2Camera = "37.774,-122.445,15"
    private let teamV2Zoom = 15.0
    private let bravoSpot = (lat: 37.7715, lon: -122.442)
    private let bravoFix = (lat: 37.7695, lon: -122.4395) // shots.json android-v2-team location
    private let teammates = ["BRAVO", "CHARLIE", "DELTA"]
    private let e2eStatement = "Mission payload content is end-to-end encrypted. The relay still sees connection, routing, session, timing, size, and traffic metadata."

    override func setUpWithError() throws {
        guard let out = env["FILM_OUTPUT"], !out.isEmpty else {
            throw XCTSkip("Film capture only: record.py sets FILM_OUTPUT and FILM_RECORDING (scripts/film_capture/README.md)")
        }
        // backstop for record.py's own check: a film take must never run on anything but the film sim
        let simName = env["SIMULATOR_DEVICE_NAME"]
        guard simName == "TacMap Film" else {
            throw FilmError("Film takes run only on the simulator named \"TacMap Film\", not \(simName ?? "an unknown device")")
        }
        output = URL(fileURLWithPath: out)
        recording = try XCTUnwrap(env["FILM_RECORDING"], "FILM_RECORDING names the take, e.g. ios-night")
        continueAfterFailure = false
    }

    /// Writes $FILM_OUTPUT/$FILM_RECORDING.taps.json, the shape trim.py reads:
    /// {"taps": [{"wall", "x", "y"}], "marks": [{"name", "wall"}]}.
    override func tearDownWithError() throws {
        guard let output, let recording else { return }
        try FileManager.default.createDirectory(at: output, withIntermediateDirectories: true)
        let payload: [String: Any] = ["taps": taps, "marks": marks]
        let data = try JSONSerialization.data(withJSONObject: payload, options: [.prettyPrinted, .sortedKeys])
        try data.write(to: output.appendingPathComponent("\(recording).taps.json"), options: .atomic)
    }

    // MARK: - Takes

    /// Shot 2: the GeoPDF offline, grid on; hold, small pan, hold.
    func testFilmOffline() throws {
        let pdf = try geoPDF()
        launch(pdf: pdf, camera: mapCamera)
        waitForMap()
        hold(3)
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.55))
            .press(forDuration: 0.1, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.42, dy: 0.5)),
                   withVelocity: .slow, thenHoldForDuration: 0.2)
        hold(4)
    }

    /// record.py puts a stationary Core Location fix near this hillside and grants
    /// location before launch. Both readouts must come from the running app.
    func testFilmSatellitePan() throws {
        launchSatellite(camera: twinPeaksCamera)
        let distance = app.staticTexts.matching(NSPredicate(
            format: "label MATCHES %@", "FROM ME .*?[0-9].*")).firstMatch
        let elevation = app.staticTexts.matching(NSPredicate(
            format: "label MATCHES %@", "ELEV -?[0-9]+ m")).firstMatch
        XCTAssertTrue(distance.waitForExistence(timeout: 30), "No current location fix")
        XCTAssertTrue(elevation.waitForExistence(timeout: 40), "No terrain elevation at the crosshair")
        let initialRange = distance.label
        let initialHeight = elevation.label
        mark("satellite-before-pan")
        hold(3)
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.72, dy: 0.58))
            .press(forDuration: 0.1,
                   thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.28, dy: 0.38)),
                   withVelocity: .slow, thenHoldForDuration: 0.2)
        // Allow the debounced lookup to finish after the camera comes to rest.
        let updated = NSPredicate { _, _ in
            distance.exists && elevation.exists
                && distance.label != initialRange && elevation.label != initialHeight
        }
        let result = XCTNSPredicateExpectation(predicate: updated, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [result], timeout: 40), .completed,
                       "The pan must show the changed range and a measured terrain height")
        mark("satellite-after-pan")
        hold(5)
    }

    /// Shot 3: calibrate the metadata-free copy with four printed grid
    /// intersections (FILM_PAPER_POINTS), NAD83, then finish.
    func testFilmPaper() throws {
        let points = try paperPoints()
        let pdf = try setting("FILM_PAPER_PDF", default: "fixtures/USGS_SF_North_paper.pdf")
        launch(pdf: pdf, point: points[0].page, camera: paperCamera)
        let nad = app.buttons["calibration.datum.NAD83"]
        if !nad.waitForExistence(timeout: 30) { tap("calibration.datum") }
        for _ in 0..<7 { if nad.exists && nad.isHittable { break }; scrollUp() }
        XCTAssertTrue(nad.exists && nad.isHittable, "No NAD83 datum: \(app.debugDescription)")
        hold(1.5)
        filmTap(nad)
        hold(1.5)
        for (index, point) in points.enumerated() {
            if index > 0 { launch(point: point.page, camera: paperCamera) }
            tap("calibration.add", timeout: 20)
            let field = app.textFields["calibration.entry.field"]
            XCTAssertTrue(field.waitForExistence(timeout: 10), app.debugDescription)
            filmTap(field)
            field.typeText(point.mgrs)
            if button("Hide keyboard").exists { tap("Hide keyboard", hold: 1) } else { field.typeText("\n"); hold(1) }
            tap("calibration.entry.save")
        }
        launch(camera: paperOverviewCamera)
        let finish = app.buttons["calibration.finish"]
        XCTAssertTrue(finish.waitForExistence(timeout: 20), app.debugDescription)
        waitUntil("isEnabled == true", finish, timeout: 10, "Finish stays disabled with four points")
        hold(2)
        filmTap(finish)
        hold(1)
        if button("Finish anyway").waitForExistence(timeout: 2) { tap("Finish anyway") }
        XCTAssertFalse(app.buttons["calibration.add"].waitForExistence(timeout: 3), "Still calibrating")
        hold(3)
    }

    /// Shot 4: build a symbol at the crosshair, then draw a phase line.
    func testFilmSymbols() throws {
        launchSatellite(camera: mapCamera)
        hold(2)
        addSymbolAtCrosshair()
        menu("Drawings")
        tap("Line Tool")
        for point in [CGVector(dx: 0.22, dy: 0.40), CGVector(dx: 0.5, dy: 0.35), CGVector(dx: 0.78, dy: 0.40)] {
            filmTap(at: point)
            hold(1)
        }
        tap("Finish", hold: 2)
        let controls = button("Close drawing controls")
        if controls.exists && controls.isHittable { filmTap(controls) }
        hold(3)
    }

    /// Shot 4b: same map, but a Search & Rescue marker this time (Point Last
    /// Seen) instead of a military symbol, then hold on it at the crosshair.
    func testFilmRescue() throws {
        launchSatellite(camera: mapCamera)
        hold(2)
        addRescueMarker("Point Last Seen (PLS)")
        hold(4)
    }

    /// Shot 5: night mode on, hold; back to day mode after the shot.
    func testFilmNight() throws {
        launchSatellite(camera: mapCamera)
        hold(2)
        let night = app.buttons["map.nightMode"]
        XCTAssertTrue(night.exists, app.debugDescription)
        filmTap(night)
        hold(4)
        night.tap() // day mode for the next take; after the shot, so not logged
        hold(1)
    }

    /// Shot 6, iPhone side: join the room as ALPHA, then add a symbol at the
    /// crosshair while the Android phone (BRAVO) watches it arrive. Same satellite view
    /// and camera as FilmCaptureTest.filmTeamAndroid: one map on both phones, and
    /// the symbol lands in the middle of the Android screen.
    func testFilmTeamIOS() throws {
        launchSatellite(camera: teamCamera)
        hold(2)
        try openRoom()
        close()
        mark("room-closed") // no join code on screen from here on
        hold(2)
        addSymbolAtCrosshair()
        hold(10)
    }

    /// Shot 7: the Unit Sync room after joining, scrolled to its members. The
    /// code row is above them, so the hold never shows it.
    func testFilmAccount() throws {
        launchSatellite(camera: teamCamera)
        try openRoom()
        let members = app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] %@", "Relay-reported sessions")).firstMatch
        for _ in 0..<10 {
            if members.exists && members.frame.minY < app.frame.minY + app.frame.height * 0.3 { break }
            sheetScroll()
        }
        XCTAssertTrue(members.exists, "No member list") // no dump: the sheet (and its code row) is open
        waitUntil("NOT (label CONTAINS '(0)')", members, timeout: 90, "Nobody else in the room: is the Android emulator in it?")
        mark("members") // framed on the members, code scrolled away
        hold(5)
        close()
    }

    /// ALPHA watches three other app installations join a new room in turn.
    /// Each cue releases one guest only after the previous state is visible.
    func testFilmRoomArrivals() throws {
        launchSatellite(camera: teamCamera)
        try openRoom()
        let header = app.staticTexts.matching(NSPredicate(
            format: "label CONTAINS[c] %@", "Relay-reported sessions")).firstMatch
        let roomFile = try setting("FILM_ROOM_FILE", default: "room.private")
        let codeRow = self.codeRow()
        for _ in 0..<10 {
            if header.isHittable && header.frame.midY < app.frame.height * 0.55 && !codeRow.isHittable { break }
            sheetScroll()
        }
        XCTAssertTrue(header.isHittable && !codeRow.isHittable, "The roster should fill the shot")
        let empty = app.staticTexts["No other sessions currently reported by the relay"]
        XCTAssertTrue(empty.waitForExistence(timeout: 45) && empty.isHittable,
                      "Wait for the connected, empty room before admitting a guest")
        let locationSection = app.staticTexts.matching(NSPredicate(
            format: "label CONTAINS[c] %@", "Shared map locations")).firstMatch
        XCTAssertTrue(header.label.contains("(0)"))
        func markRoster(_ name: String, callsigns: [String], bottom: CGFloat) {
            marks.append(["name": name, "wall": Date().timeIntervalSince1970,
                          "headerTop": (header.frame.minY - app.frame.minY) / app.frame.height,
                          "rowsBottom": (bottom - app.frame.minY) / app.frame.height,
                          "callsigns": callsigns])
        }
        markRoster("roster-empty", callsigns: [], bottom: empty.frame.maxY)

        var names: [String] = []
        for guest in ["BRAVO", "CHARLIE", "DELTA"] {
            hold(3)
            let cue = URL(fileURLWithPath: roomFile).deletingLastPathComponent()
                .appendingPathComponent("admit-" + guest)
            try Data().write(to: cue, options: .atomic)
            names.append(guest)
            let rows = names.map { name in
                app.buttons.matching(NSPredicate(format: "label BEGINSWITH[c] %@", "Message " + name)).firstMatch
            }
            let count = names.count
            let visible = NSPredicate { _, _ in
                header.isHittable && header.label.contains("(\(count))")
                    && rows.allSatisfy { row in
                        row.isHittable && row.frame.midY > header.frame.maxY
                            && (!locationSection.exists || row.frame.midY < locationSection.frame.minY)
                    } && !codeRow.isHittable
            }
            let ready = XCTNSPredicateExpectation(predicate: visible, object: nil)
            XCTAssertEqual(XCTWaiter.wait(for: [ready], timeout: 150), .completed,
                           "Expected all \(count) named teammates on ALPHA’s roster")
            let bottom = try XCTUnwrap(rows.map { $0.frame.maxY }.max())
            markRoster("roster-" + guest.lowercased(), callsigns: names, bottom: bottom)
            if guest == "DELTA" {
                hold(5)
                XCTAssertTrue(visible.evaluate(with: nil), "All three names must remain visible for the final hold")
                markRoster("roster-end", callsigns: names, bottom: bottom)
            }
        }
    }

    /// Shot 8: measure across Twin Peaks, open the profile, hold on the line of sight.
    func testFilmSight() throws {
        launchSatellite(camera: twinPeaksCamera)
        hold(2)
        // Long press, as ElevationProfileUITests does: no menu sheet on screen.
        let measure = app.buttons["Measure From Here"]
        for _ in 0..<3 {
            filmPress(at: CGVector(dx: 0.2, dy: 0.52))
            if measure.waitForExistence(timeout: 3) { break }
        }
        XCTAssertTrue(measure.exists, "No point menu: \(app.debugDescription)")
        settle(measure)
        filmTap(measure)
        hold(1.5)
        filmTap(at: CGVector(dx: 0.8, dy: 0.47))
        hold(2)
        let profile = app.buttons["measure.profile"]
        XCTAssertTrue(profile.waitForExistence(timeout: 5), app.debugDescription)
        waitUntil("isEnabled == true", profile, timeout: 5, "Profile stays disabled after two points")
        filmTap(profile)
        XCTAssertTrue(app.otherElements["profile.chart"].waitForExistence(timeout: 40), app.debugDescription)
        hold(5)
    }

    // MARK: - v2 map-feature takes
    //
    // All on the online satellite basemap. record.py sets a simulated fix near each camera
    // (shots.json "location") before the take, so the header shows FROM ME and a live ELEV.
    // Everything before a take's first mark is setup and gets trimmed, menus included.

    /// Ch 1: a small plan is already on the map (three APP-6 units and a PLS, each put in at
    /// the crosshair of its own camera), then one more unit goes in at the crosshair on camera.
    func testFilmV2Symbols() throws {
        launchSatellite(camera: mapCamera)
        let plan: [(camera: String, affiliation: String?)] = [
            ("37.7903,-122.4483,15", nil), ("37.7897,-122.4412,15", nil), ("37.7853,-122.4428,15", "Hostile")]
        for item in plan {
            launch(camera: item.camera, online: true)
            waitForMap()
            addSymbolAtCrosshair(affiliation: item.affiliation)
        }
        launch(camera: "37.7858,-122.4478,15", online: true)
        waitForMap()
        addRescueMarker("Point Last Seen (PLS)")
        launch(camera: mapCamera, online: true)
        waitForMap()
        waitForReadout()
        hold(1)
        mark("plan-ready")
        hold(3)
        addSymbolAtCrosshair()
        mark("symbol-added")
        hold(3)
    }

    /// Ch 4a: like testFilmSatellitePan (pan off a stationary fix, hold the whole header until
    /// ELEV and FROM ME both update), then the format chip: MGRS -> Lat/Long -> UTM.
    func testFilmV2Readout() throws {
        launchSatellite(camera: twinPeaksCamera)
        let (distance, elevation) = waitForReadout()
        let initialRange = distance.label
        let initialHeight = elevation.label
        mark("readout-start")
        hold(3)
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.72, dy: 0.58))
            .press(forDuration: 0.1,
                   thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.28, dy: 0.38)),
                   withVelocity: .slow, thenHoldForDuration: 0.2)
        let updated = NSPredicate { _, _ in
            distance.exists && elevation.exists
                && distance.label != initialRange && elevation.label != initialHeight
        }
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: updated, object: nil)], timeout: 40),
                       .completed, "The pan must show the changed range and a measured terrain height")
        mark("readout-mgrs")
        hold(2)
        let chip = app.buttons["header.formatChip"]
        XCTAssertTrue(chip.exists, "No format chip in the header: \(app.debugDescription)")
        for (format, name) in [("LAT/LON", "readout-latlon"), ("UTM", "readout-utm")] {
            filmTap(chip)
            let switched = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label CONTAINS %@", format), object: chip)
            XCTAssertEqual(XCTWaiter.wait(for: [switched], timeout: 5), .completed, "Chip never showed \(format)")
            mark(name)
            hold(2)
        }
        hold(0.5)
        chip.tap() // back to MGRS for the next take; after the shot, so not logged
        hold(3) // let the setting save before the app gets killed (1 s wasn't enough)
    }

    /// Ch 4b: start a track, record.py walks shots.json's route at 6 m/s, stop. The app draws
    /// the live trail (magenta, while the Drawings layer is on, which it is by default on a
    /// fresh install) and keeps it after Stop. The whole ~400 m walk fits the zoom 16 frame.
    func testFilmV2Track() throws {
        launchSatellite(camera: trackCamera)
        waitForReadout()
        hold(2)
        menu("Start Track Recording")
        let pill = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Recording track")).firstMatch
        XCTAssertTrue(pill.waitForExistence(timeout: 15), "Track recording never started: \(app.debugDescription)")
        mark("track-started")
        // the walk starts route.after s into the take; wait until it has run and stopped moving
        var count = 0
        var steadySince = Date()
        let deadline = Date().addingTimeInterval(200)
        while Date() < deadline {
            let now = firstNumber(in: pill.label)
            if now != count { count = now; steadySince = Date() }
            if count >= 40 && Date().timeIntervalSince(steadySince) > 5 { break }
            hold(1)
        }
        XCTAssertGreaterThanOrEqual(count, 40, "The walk never ran (shots.json route?): \(pill.label)")
        mark("track-drawn")
        hold(2)
        filmTap(pill) // stops it
        waitUntil("exists == false", pill, timeout: 10, "Track recording didn't stop")
        mark("track-stopped")
        hold(2)
    }

    /// Ch 4c: terrain heat map over Twin Peaks / Mount Sutro (live Open-Meteo).
    func testFilmV2Heatmap() throws {
        launchSatellite(camera: terrainCamera)
        waitForReadout()
        hold(2)
        showHeatmap()
        mark("heatmap-shown")
        hold(4)
    }

    /// Ch 4d: heat map on (setup), then measure across the ridge as testFilmSight, open the
    /// profile and hold on the line of sight.
    func testFilmV2Sight() throws {
        launchSatellite(camera: terrainCamera)
        waitForReadout()
        hold(2)
        showHeatmap()
        hold(2)
        mark("sight-start")
        let measure = app.buttons["Measure From Here"]
        for _ in 0..<3 {
            filmPress(at: CGVector(dx: 0.2, dy: 0.52))
            if measure.waitForExistence(timeout: 3) { break }
        }
        XCTAssertTrue(measure.exists, "No point menu: \(app.debugDescription)")
        settle(measure)
        filmTap(measure)
        hold(1.5)
        filmTap(at: CGVector(dx: 0.8, dy: 0.47))
        hold(2)
        let profile = app.buttons["measure.profile"]
        XCTAssertTrue(profile.waitForExistence(timeout: 5), app.debugDescription)
        waitUntil("isEnabled == true", profile, timeout: 5, "Profile stays disabled after two points")
        filmTap(profile)
        XCTAssertTrue(app.otherElements["profile.chart"].waitForExistence(timeout: 40),
                      "No elevation profile after 40 s (Open-Meteo?): \(app.debugDescription)")
        mark("profile-shown")
        hold(5)
    }

    /// Ch 4e: long press, Range Rings Here, the default rings (3 x 500 m).
    func testFilmV2Rings() throws {
        launchSatellite(camera: ringsCamera)
        waitForReadout()
        hold(2)
        mark("rings-start")
        let here = app.buttons["Range Rings Here"]
        for _ in 0..<3 {
            filmPress(at: CGVector(dx: 0.5, dy: 0.55))
            if here.waitForExistence(timeout: 3) { break }
        }
        XCTAssertTrue(here.exists, "No point menu: \(app.debugDescription)")
        settle(here)
        filmTap(here)
        let add = app.buttons["Add Rings"]
        XCTAssertTrue(add.waitForExistence(timeout: 10), "No rings sheet: \(app.debugDescription)")
        waitUntil("isEnabled == true", add, timeout: 5, "Add Rings stays disabled with the defaults")
        hold(1)
        filmTap(add)
        waitUntil("exists == false", add, timeout: 10, "The rings sheet stayed open")
        XCTAssertFalse(app.alerts.firstMatch.exists, "Rings not created: \(app.debugDescription)")
        closeDrawingControls()
        mark("rings-shown")
        hold(3)
    }

    /// Ch 5: a phase line (Line Tool, 3 taps), an area (4 taps) and a freehand route.
    func testFilmV2Drawings() throws {
        launchSatellite(camera: mapCamera)
        waitForReadout()
        hold(2)
        mark("drawings-start")
        startDrawing("Line Tool")
        for point in [CGVector(dx: 0.2, dy: 0.36), CGVector(dx: 0.5, dy: 0.31), CGVector(dx: 0.8, dy: 0.36)] {
            filmTap(at: point)
            hold(1)
        }
        finishDrawing()
        startDrawing("New Area")
        for point in [CGVector(dx: 0.3, dy: 0.47), CGVector(dx: 0.56, dy: 0.44),
                      CGVector(dx: 0.64, dy: 0.57), CGVector(dx: 0.34, dy: 0.6)] {
            filmTap(at: point)
            hold(1)
        }
        finishDrawing()
        startDrawing("Free Draw")
        // one stroke. it should commit when the finger lifts, but under XCUITest the stroke can get
        // cut short without a lift (2026-11-29 take: 21 points, Finish still up), so finish by hand then
        let from = CGVector(dx: 0.2, dy: 0.72), to = CGVector(dx: 0.72, dy: 0.67)
        logTap(x: from.dx, y: from.dy)
        app.coordinate(withNormalizedOffset: from)
            .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: to),
                   withVelocity: XCUIGestureVelocity(250), thenHoldForDuration: 0.2)
        hold(1.5)
        let finish = button("Finish")
        if finish.exists && finish.isHittable && finish.isEnabled { filmTap(finish); hold(2) }
        XCTAssertFalse(button("Finish").exists && button("Finish").isHittable, "The freehand route never committed")
        closeDrawingControls()
        mark("drawings-done")
        hold(3)
    }

    // MARK: - v2 import takes
    //
    // The only takes that show imported maps, offline basemap, no simulated fix. Both go through the
    // real Files picker: record.py drops just the two fixtures into On My iPhone after install, and
    // the test always browses there by hand so Recents (or wherever the picker was last) never shows.
    // Run them in separate sessions: the GeoPDF should land on an empty map, not on the paper copy
    // the paper take just calibrated (it's the same sheet, you couldn't tell them apart).

    /// Ch 6a: pick the plain copy in Files, NAD83, four printed grid crossings via calibration-point
    /// relaunches like testFilmPaper (relaunches get trimmed). The last one goes in a touch off the
    /// crossing, then gets moved onto it (select, Move, nudge the map, Set here) before Finish.
    func testFilmV2Paper() throws {
        let points = try paperPoints()
        let name = try fixtureName("FILM_PAPER_PDF", default: "fixtures/USGS_SF_North_paper.pdf")
        launch(camera: paperOverviewCamera)
        waitForMap()
        hold(2)
        importFromFiles(name)
        let nad = app.buttons["calibration.datum.NAD83"]
        let add = app.buttons["calibration.add"]
        XCTAssertTrue(nad.waitForExistence(timeout: 60) || add.exists,
                      "No calibration after picking \(name): \(app.debugDescription)")
        waitUntil("exists == false", app.descendants(matching: .any)["import.progress"], timeout: 60, "Import still running")
        mark("imported")
        hold(3)
        // Relaunching before the first point loses the calibration (nothing is saved as a draft
        // until a point goes in), so the first relaunch also passes the same file to the debug
        // import hook. That's a duplicate of what the picker just added: the app only reopens that
        // library entry for calibrating (nothing new is imported), and the hook puts the camera on
        // the crossing. The datum gets picked on this second go.
        let pdf = try setting("FILM_PAPER_PDF", default: "fixtures/USGS_SF_North_paper.pdf")
        for (index, point) in points.enumerated() {
            // the fine-tune point goes in beside its crossing, about 30 m off
            let page = index == finePoint ? nudged(point.page) : point.page
            if index == 0 {
                launch(pdf: pdf, point: page, camera: placeCamera)
                if !nad.waitForExistence(timeout: 30) { tap("calibration.datum") }
                for _ in 0..<7 { if nad.exists && nad.isHittable { break }; scrollUp() }
                XCTAssertTrue(nad.exists && nad.isHittable, "No NAD83 datum: \(app.debugDescription)")
                hold(3) // let the "already in your library" toast go first
                filmTap(nad)
                hold(1.5)
            } else {
                launch(point: page, camera: placeCamera)
            }
            tap("calibration.add", timeout: 20)
            let field = app.textFields["calibration.entry.field"]
            XCTAssertTrue(field.waitForExistence(timeout: 10), app.debugDescription)
            filmTap(field)
            if index == 0 {
                // record.py marks the keyboard's first-run tip as seen; say so in the log if it still shows
                let tip = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Speed up your typing")).firstMatch
                print("film: keyboard tip \(tip.waitForExistence(timeout: 2) ? "ON SCREEN" : "not shown")")
            }
            field.typeText(point.mgrs)
            if button("Hide keyboard").exists { tap("Hide keyboard", hold: 1) } else { field.typeText("\n"); hold(1) }
            tap("calibration.entry.save")
        }
        print("film: fit with point \(finePoint + 1) off: \(calibrationStatus())")

        // where the real crossing reads in the header, then off to where the point actually went
        launch(point: points[finePoint].page, camera: moveCamera)
        XCTAssertTrue(add.waitForExistence(timeout: 20), app.debugDescription)
        let target = try XCTUnwrap(headerGrid(), "No MGRS readout while calibrating: \(app.debugDescription)")
        hold(1)
        mark("move-start")
        tap("calibration.points")
        tap("calibration.points.row.\(finePoint + 1)", hold: 2) // selects it and flies to it
        tap("calibration.move")
        nudge(to: target)
        let setHere = app.buttons["calibration.setHere"]
        XCTAssertTrue(setHere.exists && setHere.isEnabled, "No Set here: \(app.debugDescription)")
        filmTap(setHere)
        mark("point-moved")
        hold(3)
        let fit = calibrationStatus()
        print("film: fit after the move: \(fit)")
        let rms = try XCTUnwrap(rmsMetres(fit), "No RMS in the fit status: \(fit)")
        XCTAssertLessThanOrEqual(rms, 8, "The fit should read a few metres after the move, got: \(fit)")

        launch(camera: paperOverviewCamera)
        let finish = app.buttons["calibration.finish"]
        XCTAssertTrue(finish.waitForExistence(timeout: 20), app.debugDescription)
        waitUntil("isEnabled == true", finish, timeout: 10, "Finish stays disabled with four points")
        hold(2)
        filmTap(finish)
        hold(1)
        if button("Finish anyway").waitForExistence(timeout: 2) {
            // four points 4 km apart cover a small part of the sheet, so it asks about the spread
            // (as in ios-paper). a poor-fit warning would be a bad take though
            let warning = app.alerts.firstMatch.staticTexts.allElementsBoundByIndex.map(\.label).joined(separator: " ")
            print("film: finish asked: \(warning)")
            XCTAssertFalse(warning.localizedCaseInsensitiveContains("poor"), "Finish warned about the fit: \(warning)")
            tap("Finish anyway")
        }
        XCTAssertFalse(add.waitForExistence(timeout: 3), "Still calibrating")
        mark("calibrated")
        hold(4)
    }

    /// Ch 6b: pick the GeoPDF in Files and it opens georeferenced straight away; pan so the
    /// readout moves, hold.
    func testFilmV2GeoPdf() throws {
        let name = try fixtureName("FILM_GEOPDF", default: "fixtures/USGS_SF_North.pdf")
        launch(camera: paperOverviewCamera)
        waitForMap()
        hold(2)
        importFromFiles(name)
        let offline = app.staticTexts["Offline basemap"]
        XCTAssertTrue(offline.waitForExistence(timeout: 60), "The GeoPDF didn't open as a map: \(app.debugDescription)")
        waitUntil("exists == false", app.descendants(matching: .any)["import.progress"], timeout: 60, "Import still running")
        XCTAssertFalse(app.buttons["calibration.add"].exists, "A GeoPDF shouldn't need calibrating")
        mark("geopdf-ready")
        hold(3)
        let before = headerGrid()
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.68, dy: 0.58))
            .press(forDuration: 0.1, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.36, dy: 0.42)),
                   withVelocity: .slow, thenHoldForDuration: 0.2)
        let moved = NSPredicate { _, _ in self.headerGrid().map { now in before.map { now != $0 } ?? true } ?? false }
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: moved, object: nil)], timeout: 10),
                       .completed, "The readout didn't follow the pan: \(app.debugDescription)")
        mark("geopdf-panned")
        hold(3)
    }

    /// Point 4 (10SEG 48000 84000, top left) is the one that gets fine-tuned.
    private let finePoint = 3
    private let placeCamera = "37.786,-122.438,16" // lat/lon unused: the calibration point wins
    private let moveCamera = "37.80,-122.438,17"   // close in, so the nudge reads (18 was soft). lat feeds nudge()

    /// About 30 m right of and below the crossing (3 and 2.2 PDF points at 1:24,000).
    private func nudged(_ page: String) -> String {
        let xy = page.split(separator: ",").compactMap { Double($0) }
        return "\(xy[0] + 3),\(xy[1] - 2.2)"
    }

    /// File name as the picker shows it (no extension) from the env path record.py passes.
    private func fixtureName(_ key: String, default relative: String) throws -> String {
        URL(fileURLWithPath: try setting(key, default: relative)).deletingPathExtension().lastPathComponent
    }

    /// Menu > Add a map, then the system Files picker, in On My iPhone, then `name`. The first time
    /// on a fresh sim it opens on an empty Recent tab, so it goes Browse (> On My iPhone if Browse
    /// isn't already showing it); later opens remember On My iPhone.
    private func importFromFiles(_ name: String) {
        menu("menu.addMap")
        let local = app.otherElements.matching(NSPredicate(
            format: "identifier BEGINSWITH %@", "DOC.browsingRoot Source: com.apple.FileProvider.LocalStorage")).firstMatch
        let tabs = app.tabBars["DOC.browsingModeTabBar"]
        XCTAssertTrue(tabs.waitForExistence(timeout: 20), "No Files picker: \(app.debugDescription)")
        // its folder view loads a moment after the tab bar. on a fresh sim it opens on an empty
        // Recent tab instead, so go to Browse as soon as another tab shows as selected
        let elsewhere = NSPredicate { _, _ in
            local.exists || tabs.buttons["Recent"].isSelected || tabs.buttons["Shared"].isSelected
        }
        _ = XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: elsewhere, object: nil)], timeout: 8)
        if !local.exists {
            filmTap(tabs.buttons["Browse"])
            hold(1.5)
            if !local.exists {
                let row = app.cells.matching(NSPredicate(format: "label BEGINSWITH %@", "On My iPhone")).firstMatch
                let back = app.navigationBars.buttons["BackButton"]
                if !row.exists && back.exists && back.isHittable { filmTap(back); hold(1.5) } // up to the Browse list
                XCTAssertTrue(row.waitForExistence(timeout: 5), "No On My iPhone under Browse: \(app.debugDescription)")
                filmTap(row)
            }
        }
        XCTAssertTrue(local.waitForExistence(timeout: 10), "Picker isn't in On My iPhone: \(app.debugDescription)")
        // the cell's id is "<name>, pdf": exact, so USGS_SF_North never picks USGS_SF_North_paper
        let file = app.cells["\(name), pdf"]
        XCTAssertTrue(file.waitForExistence(timeout: 15), "No \(name) in On My iPhone: \(app.debugDescription)")
        waitUntil("isHittable == true", file, timeout: 5, "\(name) is there but not tappable")
        mark("picker-open")
        hold(2)
        // on the icon: a tap on the name label didn't pick it (2026-11-29 rehearsal)
        for _ in 0..<2 {
            let f = file.frame, a = app.frame
            logTap(x: (f.midX - a.minX) / a.width, y: (f.minY + f.height * 0.25 - a.minY) / a.height)
            file.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.25)).tap()
            if tabs.waitForNonExistence(timeout: 4) { break }
        }
        XCTAssertFalse(tabs.exists, "The picker stayed open after picking \(name): \(app.debugDescription)")
        hold(1)
    }

    private func calibrationStatus() -> String {
        let status = app.staticTexts["calibration.status"]
        return status.waitForExistence(timeout: 5) ? status.label : ""
    }

    /// "4 points · RMS 2 m · Good" -> 2. nil if there's no RMS in it (or it's in km).
    private func rmsMetres(_ text: String) -> Double? {
        guard let r = text.range(of: #"RMS ([0-9.,]+) m\b"#, options: .regularExpression) else { return nil }
        return Double(text[r].dropFirst(4).dropLast(2).replacingOccurrences(of: ",", with: "."))
    }

    /// The header's MGRS easting and northing in metres, within the 100 km square. nil without one.
    private func headerGrid() -> (e: Double, n: Double)? {
        let readout = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "MGRS coordinate")).firstMatch
        guard readout.exists else { return nil }
        // "MGRS coordinate 10S EG 48000 84000": the last two digit runs, whatever the precision
        let runs = readout.label.split(whereSeparator: { !$0.isNumber }).map(String.init)
        guard runs.count >= 3, let e = Double(runs[runs.count - 2]), let n = Double(runs[runs.count - 1]),
              runs[runs.count - 2].count == runs[runs.count - 1].count else { return nil }
        let scale = pow(10, Double(5 - runs[runs.count - 1].count))
        return (e * scale, n * scale)
    }

    /// One slow drag of the map (the crosshair stays put) so the header reads `target`, then one
    /// small straight touch-up only if that landed more than 1.5 m off. No out-and-back moves.
    private func nudge(to target: (e: Double, n: Double)) {
        let parts = moveCamera.split(separator: ",").compactMap { Double($0) }
        let mpp = 156_543.033_92 * cos(parts[0] * .pi / 180) / pow(2, parts[2]) // metres per screen point
        // the pan recogniser eats about this much before the map starts to follow. measured on the
        // first ios-v2-paper take: a 67 pt drag at zoom 18 moved the map 55 pt
        let slop = 12.0
        let a = app.frame
        let centre = CGPoint(x: a.midX - a.minX, y: a.height * 0.42)
        for attempt in 0..<2 {
            guard let now = headerGrid() else { XCTFail("No MGRS readout while moving: \(app.debugDescription)"); return }
            let dE = target.e - now.e, dN = target.n - now.n
            print("film: nudge \(attempt): \(dE) m E, \(dN) m N to go")
            if hypot(dE, dN) <= 1.5 { return }
            // the map follows the finger: drag left to bring the crosshair east, down to go north
            let dx = -dE / mpp, dy = dN / mpp
            let k = (hypot(dx, dy) + slop) / hypot(dx, dy)
            let origin = app.coordinate(withNormalizedOffset: .zero)
            origin.withOffset(CGVector(dx: centre.x - dx * k / 2, dy: centre.y - dy * k / 2))
                .press(forDuration: 0.3,
                       thenDragTo: origin.withOffset(CGVector(dx: centre.x + dx * k / 2, dy: centre.y + dy * k / 2)),
                       withVelocity: .slow, thenHoldForDuration: 0.4)
            hold(1)
        }
        let now = headerGrid()
        let off = now.map { hypot(target.e - $0.e, target.n - $0.n) } ?? .infinity
        print("film: nudge done, \(off) m off")
        XCTAssertLessThanOrEqual(off, 3, "Couldn't get the crosshair onto the crossing")
    }

    // MARK: - v2 team takes
    //
    // Online satellite, simulated fix from shots.json. The join code is on screen while it's typed and
    // at the top of the joined Unit Sync sheet: every frame between "code-shown" and "code-hidden" is
    // off limits, and the takes only mark code-hidden once the code row is really gone.

    /// Ch 2: Unit Sync, name the room, type the code (cut), Join / create, then scroll past the code
    /// row and close to the map with the Unit Sync indicator up.
    func testFilmV2Room() throws {
        let code = try roomCode()
        launchSatellite(camera: teamV2Camera)
        waitForReadout()
        hold(2)
        menu("Unit Sync")
        let name = app.textFields.matching(NSPredicate(format: "placeholderValue BEGINSWITH[c] %@", "Room name")).firstMatch
        let field = app.textFields.matching(NSPredicate(format: "placeholderValue ==[c] %@", "Unit join code")).firstMatch
        XCTAssertTrue(name.waitForExistence(timeout: 10) && field.exists,
                      "No join form (is the fresh app already in a room?)") // no dump, the sheet's open
        mark("sheet-open") // the empty join form, no code anywhere yet
        hold(2)
        filmTap(name)
        name.typeText("FIELD TEAM")
        hold(1.5)
        mark("code-shown") // from here the code is on screen until code-hidden
        pasteCode(into: field, matching: code)
        if app.keyboards.count > 0 { app.swipeDown(); hold(1) }
        tap("Join / create room")
        if button("Enable & Join").waitForExistence(timeout: 3) { tap("Enable & Join") }
        let connected = app.staticTexts["Connected"]
        // no debugDescription in messages while the sheet's open: it would put the code in the log
        XCTAssertTrue(connected.waitForExistence(timeout: 45), "Never connected: is the relay up?")
        setCallsign("ALPHA")
        mark("joined")
        scrollPastCode()
        mark("code-hidden")
        hold(2)
        tap("Done")
        let indicator = app.staticTexts["Unit Sync"]
        XCTAssertTrue(indicator.waitForExistence(timeout: 10), "No Unit Sync indicator on the map")
        XCTAssertFalse(codeRow().exists && codeRow().isHittable, "The code is still on screen")
        mark("room-live")
        hold(3)
    }

    /// Ch 3a-3c, iPhone side, recorded with android-v2-team (BRAVO). CHARLIE and DELTA are already in the
    /// room on the extra emulators. Join as ALPHA (setup, cut), wait for the team on the map, add a unit
    /// at the crosshair, wait for BRAVO's symbol, then Unit Sync: the member list and the E2E statement.
    func testFilmV2TeamIOS() throws {
        launchSatellite(camera: teamV2Camera)
        waitForReadout()
        mark("code-shown") // the join below puts the code on screen until code-hidden
        try openRoom()
        close()
        XCTAssertTrue(app.staticTexts["Unit Sync"].waitForExistence(timeout: 10),
                      "Not connected after joining (no Unit Sync indicator)")
        XCTAssertFalse(codeRow().exists && codeRow().isHittable, "The code is still on screen")
        mark("code-hidden")

        // BRAVO started first, but its first launch on a busy film AVD can take a minute and a half
        // (2026-11-29), so give it time. Same for CHARLIE and DELTA
        XCTAssertTrue(waitForMarkers(["BRAVO"], timeout: 240), "No BRAVO on the map: \(app.debugDescription)")
        mark("peer-visible")
        XCTAssertTrue(waitForMarkers(teammates, timeout: 180),
                      "Not all of \(teammates) on the map (CHARLIE/DELTA emulators?): \(app.debugDescription)")
        marks.append(["name": "team-visible", "wall": Date().timeIntervalSince1970, "count": teammates.count + 1,
                      "where": "map"])
        hold(3)

        let bravo = marker("BRAVO")
        let spot = screenPoint(of: bravoSpot, from: bravo.frame, at: bravoFix)
        quickAddSymbol()
        mark("symbol-sent")
        // the reference frame comes after our own add, so nothing it leaves on screen counts. BRAVO waits
        // for our symbol and takes a good 10 s to add its own, so this is still before it
        let before = try XCTUnwrap(patch(at: spot), "Couldn't read the screen at BRAVO's spot")
        var arrived = false
        let deadline = Date().addingTimeInterval(180)
        while Date() < deadline {
            if let now = patch(at: spot), patchDifference(before, now) > 22 { arrived = true; break }
            hold(0.5)
        }
        XCTAssertTrue(arrived, "BRAVO's symbol never showed up at \(spot) (android-v2-team still running?)")
        mark("symbol-arrived")
        hold(4)

        mark("code-shown") // before the menu: the sheet opens at the top, code row and all
        menu("Unit Sync")
        scrollPastCode()
        let count = waitForMemberRows(teammates, timeout: 30)
        XCTAssertEqual(count, teammates.count, "Unit Sync doesn't list the whole team (\(count) of \(teammates.count))")
        marks.append(["name": "team-visible", "wall": Date().timeIntervalSince1970, "count": count + 1,
                      "where": "members"])
        hold(3)
        // by prefix: XCUITest refuses an identifier query this long ("Invalid query"), so the whole
        // sentence gets checked against the label below instead
        let statement = app.staticTexts.matching(NSPredicate(
            format: "label BEGINSWITH %@", "Mission payload content is end-to-end encrypted.")).firstMatch
        for _ in 0..<10 {
            if statement.exists && statement.isHittable
                && statement.frame.maxY < app.frame.maxY - 40 && statement.frame.minY > app.frame.height * 0.2 { break }
            sheetScroll()
        }
        XCTAssertTrue(statement.exists && statement.isHittable, "No E2E statement on screen")
        XCTAssertEqual(statement.label, e2eStatement, "The E2E statement reads differently")
        XCTAssertFalse(codeRow().exists && codeRow().isHittable, "The code is back on screen")
        mark("e2e-visible")
        hold(4)
    }

    private func roomCode() throws -> String {
        let file = try setting("FILM_ROOM_FILE", default: "room.private")
        let code = try String(contentsOfFile: file, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines)
        XCTAssertFalse(code.isEmpty, "\(file) is empty")
        return code
    }

    /// The joined sheet's code row, by the start of its label ("Unit room code <code>"). Never by the
    /// code itself: XCUITest prints every query into the xcodebuild log, predicate and all.
    private func codeRow() -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Unit room code")).firstMatch
    }

    /// Puts the join code in `field` from the film sim's pasteboard (record.py puts it there with simctl
    /// pbcopy): typeText would print it in the log. Edit menu Paste, then a long press, then cmd-V. The
    /// check compares values without ever printing either.
    private func pasteCode(into field: XCUIElement, matching code: String) {
        filmTap(field)
        hold(1)
        let paste = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "Paste")).firstMatch
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Allow Paste"]
        for attempt in 0..<3 where (field.value as? String) != code {
            switch attempt {
            case 0: field.tap() // a second tap on the focused field brings the edit menu up
            case 1: field.press(forDuration: 1.0)
            default: field.typeKey("v", modifierFlags: .command)
            }
            if attempt < 2 && paste.waitForExistence(timeout: 3) && paste.isHittable { paste.tap() }
            if allow.waitForExistence(timeout: 1) { allow.tap() }
            hold(1)
        }
        XCTAssertTrue((field.value as? String) == code, "The join code didn't paste (is it on the sim's pasteboard?)")
        field.typeText("\n")
    }

    /// Slow scrolls until the code row has gone off the top of the sheet, under the nav bar and past it
    /// (iOS 26 blurs what's under the bar rather than hiding it, so under isn't enough).
    private func scrollPastCode() {
        let row = codeRow()
        let bar = app.navigationBars["Unit Sync"]
        func gone() -> Bool {
            guard row.exists else { return true }
            let top = bar.exists ? bar.frame.minY : app.frame.minY
            return !row.isHittable && row.frame.maxY < top
        }
        for _ in 0..<12 where !gone() { sheetScroll() }
        XCTAssertTrue(gone(), "Couldn't scroll the code off screen")
    }

    /// The callsign field under Your Identity, as openRoom does it.
    private func setCallsign(_ name: String) {
        let callsign = app.textFields.matching(NSPredicate(format: "placeholderValue ==[c] %@", "Callsign")).firstMatch
        XCTAssertTrue(callsign.waitForExistence(timeout: 20), "Did not join (no Callsign field)")
        callsign.tap()
        let old = (callsign.value as? String) ?? ""
        let clear = String(repeating: XCUIKeyboardKey.delete.rawValue, count: old == callsign.placeholderValue ? 0 : old.count)
        callsign.typeText(clear + name + "\n")
        hold(1)
    }

    /// A teammate's marker on the map: PresenceOverlayView labels it with the callsign (plus
    /// ". Last known ..." once it goes stale, which still counts as on the map).
    private func marker(_ callsign: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(
            format: "label == %@ OR label BEGINSWITH %@", callsign, callsign + ". ")).firstMatch
    }

    private func waitForMarkers(_ callsigns: [String], timeout: Double) -> Bool {
        let map = app.frame
        let onMap = NSPredicate { _, _ in
            callsigns.allSatisfy { name in
                let m = self.marker(name)
                return m.exists && map.contains(CGPoint(x: m.frame.midX, y: m.frame.midY))
            }
        }
        return XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: onMap, object: nil)], timeout: timeout) == .completed
    }

    /// Where `spot` is on screen, from a marker we can see at `fix` and the map scale (Web Mercator,
    /// 256 pt tiles, as nudge() works it out). Good to a point or two over a few hundred metres.
    private func screenPoint(of spot: (lat: Double, lon: Double), from frame: CGRect,
                             at fix: (lat: Double, lon: Double)) -> CGPoint {
        let mpp = 156_543.033_92 * cos(fix.lat * .pi / 180) / pow(2, teamV2Zoom)
        let dE = (spot.lon - fix.lon) * 111_320 * cos(fix.lat * .pi / 180)
        let dN = (spot.lat - fix.lat) * 110_574
        return CGPoint(x: frame.midX + dE / mpp, y: frame.midY - dN / mpp)
    }

    /// RGB bytes of a 32 pt square of the screen around `point` (app coordinates).
    private func patch(at point: CGPoint) -> [UInt8]? {
        guard let image = app.screenshot().image.cgImage else { return nil }
        let scale = CGFloat(image.width) / app.frame.width
        let side = 32 * scale
        let rect = CGRect(x: (point.x - app.frame.minX) * scale - side / 2,
                          y: (point.y - app.frame.minY) * scale - side / 2, width: side, height: side)
        guard let crop = image.cropping(to: rect.integral) else { return nil }
        let w = crop.width, h = crop.height
        var pixels = [UInt8](repeating: 0, count: w * h * 4)
        let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
            guard let ctx = CGContext(data: buffer.baseAddress, width: w, height: h, bitsPerComponent: 8,
                                      bytesPerRow: w * 4, space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return false }
            ctx.draw(crop, in: CGRect(x: 0, y: 0, width: w, height: h))
            return true
        }
        return drawn ? pixels : nil
    }

    /// Mean absolute difference per channel, 0-255. Satellite imagery under a still camera stays put,
    /// so anything over ~20 means something got drawn there.
    private func patchDifference(_ a: [UInt8], _ b: [UInt8]) -> Double {
        guard a.count == b.count, !a.isEmpty else { return 0 }
        var total = 0, count = 0
        for i in stride(from: 0, to: a.count, by: 4) {
            for c in 0..<3 { total += abs(Int(a[i + c]) - Int(b[i + c])); count += 1 }
        }
        return Double(total) / Double(count)
    }

    /// The pin-plus button on the map: straight into the symbol builder, no menu (so no trial row).
    private func quickAddSymbol() {
        let add = button("Add symbol at crosshair")
        XCTAssertTrue(add.waitForExistence(timeout: 10), "No quick add button: \(app.debugDescription)")
        filmTap(add)
        hold(2)
        tap("Save")
        let editor = button("Close symbol editor")
        if editor.waitForExistence(timeout: 2) && editor.isHittable { filmTap(editor) }
        hold(1)
    }

    /// Waits for "Relay-reported sessions (n)" with a row per callsign under it, above the locations
    /// section, and the code still off screen. Returns how many of them showed.
    private func waitForMemberRows(_ callsigns: [String], timeout: Double) -> Int {
        let header = app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] %@", "Relay-reported sessions")).firstMatch
        let locations = app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] %@", "Shared map locations")).firstMatch
        func row(_ name: String) -> XCUIElement {
            app.descendants(matching: .any).matching(NSPredicate(
                format: "label BEGINSWITH %@ OR label BEGINSWITH %@", "Message " + name, name + " · ")).firstMatch
        }
        func listed() -> [String] {
            guard header.exists && header.isHittable else { return [] }
            return callsigns.filter { name in
                let r = row(name)
                return r.exists && r.isHittable && r.frame.midY > header.frame.maxY
                    && (!locations.exists || r.frame.midY < locations.frame.minY)
            }
        }
        let all = NSPredicate { _, _ in
            header.exists && header.label.contains("(\(callsigns.count))") && listed().count == callsigns.count
                && !(self.codeRow().exists && self.codeRow().isHittable)
        }
        _ = XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: all, object: nil)], timeout: timeout)
        return listed().count
    }

    // MARK: - Shared steps

    /// Both header readouts are live: a fix (FROM ME) and a fetched terrain height (ELEV).
    @discardableResult
    private func waitForReadout() -> (distance: XCUIElement, elevation: XCUIElement) {
        let distance = app.staticTexts.matching(NSPredicate(
            format: "label MATCHES %@", "FROM ME .*?[0-9].*")).firstMatch
        let elevation = app.staticTexts.matching(NSPredicate(
            format: "label MATCHES %@", "ELEV -?[0-9]+ m")).firstMatch
        XCTAssertTrue(distance.waitForExistence(timeout: 30), "No current location fix (did record.py set one?)")
        XCTAssertTrue(elevation.waitForExistence(timeout: 40), "No terrain elevation at the crosshair")
        return (distance, elevation)
    }

    /// Layers > Terrain Heat-map on, then waits up to 40 s for the overlay to actually paint.
    /// There's no accessibility element for it, so it compares screenshots: the ~45% blue-to-red
    /// wash makes the map a lot more colourful than bare satellite imagery.
    private func showHeatmap() {
        var before = settledChroma()
        menu("Layers and Labels")
        if (heatmapToggle().value as? String) == "1" {
            // an earlier take left it on, so the reference frame would already have it. off first
            setSwitch(heatmapToggle(), on: false)
            tap("Done")
            hold(3)
            before = settledChroma()
            menu("Layers and Labels")
        }
        mark("heatmap-toggle")
        setSwitch(heatmapToggle(), on: true)
        tap("Done")
        var now = before
        let deadline = Date().addingTimeInterval(40)
        while Date() < deadline {
            now = mapChroma()
            if now >= before + 30 { break }
            hold(0.5)
        }
        print("film: heat map chroma \(before) -> \(now)")
        XCTAssertGreaterThanOrEqual(now, before + 30,
                                    "No heat map after 40 s (map chroma \(before) -> \(now)): did the Open-Meteo fetch fail?")
    }

    private func heatmapToggle() -> XCUIElement {
        let toggle = app.switches["Terrain Heat-map"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 10), "No heat map switch: \(app.debugDescription)")
        return toggle
    }

    /// SwiftUI Toggle rows don't always flip from a tap on the label half, so fall back to a
    /// short press on the switch itself.
    private func setSwitch(_ toggle: XCUIElement, on: Bool) {
        let want = on ? "1" : "0"
        if (toggle.value as? String) == want { return }
        filmTap(toggle)
        hold(1)
        if (toggle.value as? String) != want {
            let f = toggle.frame, a = app.frame
            logTap(x: (f.maxX - 30 - a.minX) / a.width, y: (f.midY - a.minY) / a.height)
            toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).press(forDuration: 0.15)
            hold(1)
        }
        XCTAssertEqual(toggle.value as? String, want, "\(toggle.label) didn't switch")
    }

    /// mapChroma once it stops changing (tiles done loading), max 10 s.
    private func settledChroma() -> Double {
        var last = mapChroma()
        for _ in 0..<10 {
            hold(1)
            let next = mapChroma()
            if abs(next - last) < 2 { return next }
            last = next
        }
        return last
    }

    /// Mean max-minus-min channel of the map between the header and the bottom bar.
    private func mapChroma() -> Double {
        guard let image = app.screenshot().image.cgImage else { return 0 }
        let rect = CGRect(x: image.width / 10, y: image.height * 3 / 10,
                          width: image.width * 8 / 10, height: image.height * 4 / 10)
        guard let crop = image.cropping(to: rect) else { return 0 }
        let w = crop.width, h = crop.height
        var pixels = [UInt8](repeating: 0, count: w * h * 4)
        let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
            guard let ctx = CGContext(data: buffer.baseAddress, width: w, height: h, bitsPerComponent: 8,
                                      bytesPerRow: w * 4, space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return false }
            ctx.draw(crop, in: CGRect(x: 0, y: 0, width: w, height: h))
            return true
        }
        guard drawn else { return 0 }
        var total = 0, count = 0
        for i in stride(from: 0, to: pixels.count, by: 4 * 9) { // every 9th pixel is plenty
            let r = Int(pixels[i]), g = Int(pixels[i + 1]), b = Int(pixels[i + 2])
            total += max(r, g, b) - min(r, g, b)
            count += 1
        }
        return count > 0 ? Double(total) / Double(count) : 0
    }

    private func firstNumber(in text: String) -> Int {
        text.split(whereSeparator: { !$0.isNumber }).first.flatMap { Int($0) } ?? 0
    }

    private func startDrawing(_ row: String) {
        menu("Drawings")
        tap(row)
    }

    private func finishDrawing() {
        tap("Finish", hold: 2)
        closeDrawingControls()
    }

    private func closeDrawingControls() {
        let controls = button("Close drawing controls")
        if controls.waitForExistence(timeout: 2) && controls.isHittable { filmTap(controls); hold(1.5) }
    }

    private func addSymbolAtCrosshair(affiliation: String? = nil) {
        menu("Symbology")
        tap("Add at Crosshair", hold: 2) // the symbol builder
        if let affiliation {
            // menu-style picker, same as ScreenshotTests' hostile unit
            tapMatching(NSPredicate(format: "label CONTAINS[c] %@", "Affiliation"), "Affiliation picker")
            tapMatching(NSPredicate(format: "label == %@", affiliation), affiliation)
        }
        tap("Save")
        tap("Done")
        let editor = button("Close symbol editor")
        if editor.waitForExistence(timeout: 2) && editor.isHittable { filmTap(editor) }
        hold(2)
    }

    /// Add at Crosshair, but switched to Markers > Search & Rescue > `symbol`.
    /// Queries copied from ScreenshotTests.addSARMarker (kept here so this file
    /// stays standalone). The set resets to Airsoft / Milsim every time the
    /// builder opens, so it always gets picked by hand.
    private func addRescueMarker(_ symbol: String) {
        menu("Symbology")
        tap("Add at Crosshair", hold: 2)
        tap("Markers symbol kind")
        tapMatching(NSPredicate(format: "label CONTAINS[c] %@", "Airsoft"), "Set row (Airsoft / Milsim)")
        tapMatching(NSPredicate(format: "label CONTAINS[c] %@", "Search & Rescue"), "Search & Rescue set")
        tapMatching(NSPredicate(format: "label BEGINSWITH[c] %@", "Symbol"), "Symbol row")
        // exact label: a saved marker on the map reads the same name plus its coordinate
        tapMatching(NSPredicate(format: "label == %@", symbol), symbol)
        // PLS is already the SAR default, and re-picking the selected row doesn't pop the list. Go back by hand
        let back = app.navigationBars["Symbol"].buttons["BackButton"]
        if back.exists && back.isHittable { filmTap(back); hold(1.5) }
        tap("Save")
        tap("Done")
        let editor = button("Close symbol editor")
        if editor.waitForExistence(timeout: 2) && editor.isHittable { filmTap(editor) }
        hold(2)
    }

    /// Opens Unit Sync in the room from room.private as ALPHA and leaves the
    /// sheet open. A device already in that room stays in it, so the code is
    /// typed (and on screen) as rarely as possible.
    private func openRoom() throws {
        let file = try setting("FILM_ROOM_FILE", default: "room.private")
        let code = try String(contentsOfFile: file, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines)
        XCTAssertFalse(code.isEmpty, "\(file) is empty")
        menu("Unit Sync")
        let leave = button("Leave room")
        if leave.waitForExistence(timeout: 3) {
            let row = codeRow() // already in a room: stay if it's this one (label compared here, never queried)
            if row.exists && row.label.hasSuffix(code) { return }
            leave.tap()
            hold(1)
        }
        let name = app.textFields.matching(NSPredicate(format: "placeholderValue BEGINSWITH[c] %@", "Room name")).firstMatch
        if name.waitForExistence(timeout: 5) { name.tap(); name.typeText("FIELD TEAM") }
        let field = app.textFields.matching(NSPredicate(format: "placeholderValue ==[c] %@", "Unit join code")).firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5), "No join code field") // no dump: sheet's open
        pasteCode(into: field, matching: code)
        // The keyboard can sit on top of the join row (as in ScreenshotTests).
        if app.keyboards.count > 0 { app.swipeDown(); hold(1) }
        tap("Join / create room")
        if button("Enable & Join").waitForExistence(timeout: 3) { tap("Enable & Join") }
        hold(8)
        setCallsign("ALPHA")
    }

    // MARK: - Launch

    /// A previous take can leave a PDF selected even with online tiles enabled.
    /// Switch through Layers before the usable part of the take, then reapply its camera.
    private func launchSatellite(camera: String) {
        launch(camera: camera, online: true)
        waitForMap()
        menu("Layers and Labels")
        let satellite = app.buttons["Satellite (Esri)"]
        for _ in 0..<12 {
            if satellite.exists && satellite.isHittable { break }
            scrollUp()
        }
        XCTAssertTrue(satellite.exists && satellite.isHittable, "Satellite imagery unavailable in this build")
        satellite.tap()
        tap("Done")
        launch(camera: camera, online: true)
        waitForMap()
        XCTAssertTrue(app.staticTexts["Online basemap"].waitForExistence(timeout: 30))
    }

    private func launch(pdf: String? = nil, point: String? = nil, camera: String, online: Bool = false) {
        app.terminate()
        app.launchArguments = ["-opsec.relayURL", "ws://127.0.0.1:8794"]
        app.launchEnvironment = ["TACMAP_DEBUG_GRID": "1", "TACMAP_DEBUG_CAMERA": camera]
        app.launchEnvironment[online ? "TACMAP_UITEST_ONLINE" : "TACMAP_UITEST_OFFLINE_BASEMAP"] = "1"
        if let pdf { app.launchEnvironment["TACMAP_DEBUG_IMPORT_PDF"] = pdf }
        if let point { app.launchEnvironment["TACMAP_DEBUG_CALIBRATION_POINT"] = point }
        app.launch()
        hold(4)
    }

    /// The map is up, any debug import has finished, and night mode is off
    /// (it is a saved choice, so a take that stopped half way could leave it on).
    private func waitForMap(timeout: Double = 60) {
        XCTAssertTrue(app.buttons["map.menu"].waitForExistence(timeout: timeout), "No map: \(app.debugDescription)")
        waitUntil("exists == false", app.descendants(matching: .any)["import.progress"], timeout: timeout, "Import still running")
        let night = app.buttons["map.nightMode"]
        if night.exists && night.label == "Turn off night mode" { night.tap(); hold(1) }
    }

    /// Env value, or a default relative to FILM_OUTPUT's parent
    /// (ios/build/film-captures), the layout in the README.
    private func setting(_ key: String, default relative: String) throws -> String {
        if let value = env[key], !value.isEmpty { return value }
        let base = try XCTUnwrap(output).deletingLastPathComponent()
        return base.appendingPathComponent(relative).path
    }

    private func geoPDF() throws -> String { try setting("FILM_GEOPDF", default: "fixtures/USGS_SF_North.pdf") }

    /// FILM_PAPER_POINTS: "x,y,MGRS;x,y,MGRS;x,y,MGRS;x,y,MGRS" (raw page coordinates).
    private func paperPoints() throws -> [(page: String, mgrs: String)] {
        guard let raw = env["FILM_PAPER_POINTS"] else { throw FilmError("FILM_PAPER_POINTS is not set (record.py passes it)") }
        let entries = raw.split(separator: ";").map { entry in
            entry.split(separator: ",", maxSplits: 2).map { $0.trimmingCharacters(in: .whitespaces) }
        }
        guard entries.count == 4, entries.allSatisfy({ $0.count == 3 && !$0[2].isEmpty }) else {
            throw FilmError("FILM_PAPER_POINTS needs four \"x,y,MGRS\" entries separated by ';', got: \(raw)")
        }
        return entries.map { (page: "\($0[0]),\($0[1])", mgrs: $0[2]) }
    }

    // MARK: - Pacing and the tap log

    private func hold(_ seconds: Double) { Thread.sleep(forTimeInterval: seconds) }

    private func logTap(x: CGFloat, y: CGFloat) {
        taps.append(["wall": Date().timeIntervalSince1970, "x": Double(x), "y": Double(y)])
    }

    /// Logs the element's centre, normalised to app.frame, then taps it.
    private func filmTap(_ element: XCUIElement) {
        let f = element.frame, a = app.frame
        logTap(x: (f.midX - a.minX) / a.width, y: (f.midY - a.minY) / a.height)
        element.tap()
    }

    /// Logs a point given as a fraction of app.frame, then taps it.
    private func filmTap(at point: CGVector) {
        logTap(x: point.dx, y: point.dy)
        app.coordinate(withNormalizedOffset: point).tap()
    }

    /// A long press is logged like a tap where the finger went down.
    private func filmPress(at point: CGVector, duration: TimeInterval = 1.6) {
        logTap(x: point.dx, y: point.dy)
        app.coordinate(withNormalizedOffset: point).press(forDuration: duration)
    }

    /// A named wall-clock moment in the tap log, to help choose segments
    /// (for example, from here on no join code is on screen). trim.py ignores it.
    private func mark(_ name: String) {
        marks.append(["name": name, "wall": Date().timeIntervalSince1970])
    }

    // MARK: - UI helpers (as in scripts/store_capture/FeatureCaptureTests.swift)

    private func button(_ text: String) -> XCUIElement {
        let matches = app.buttons.matching(NSPredicate(format: "identifier == %@ OR label CONTAINS[c] %@", text, text))
        for i in 0..<matches.count {
            let b = matches.element(boundBy: i)
            if b.isHittable { return b }
        }
        return matches.firstMatch
    }

    private func tap(_ text: String, timeout: Double = 12, hold seconds: Double = 1.5) {
        let b = button(text)
        XCTAssertTrue(b.waitForExistence(timeout: timeout), "Missing \(text): \(app.debugDescription)")
        for _ in 0..<6 { if b.isHittable { break }; scrollUp() }
        XCTAssertTrue(b.isHittable, "Hidden \(text)")
        filmTap(b)
        hold(seconds)
    }

    /// First hittable button matching `predicate`, tapped through filmTap. Fails
    /// loudly if it's missing, so a renamed control can't quietly save the
    /// default military symbol instead.
    private func tapMatching(_ predicate: NSPredicate, _ what: String, timeout: Double = 10, hold seconds: Double = 1.5) {
        let matches = app.buttons.matching(predicate)
        XCTAssertTrue(matches.firstMatch.waitForExistence(timeout: timeout), "Missing \(what): \(app.debugDescription)")
        var target = matches.firstMatch
        for i in 0..<matches.count where matches.element(boundBy: i).isHittable {
            target = matches.element(boundBy: i)
            break
        }
        for _ in 0..<6 { if target.isHittable { break }; scrollUp() }
        XCTAssertTrue(target.isHittable, "Hidden \(what): \(app.debugDescription)")
        filmTap(target)
        hold(seconds)
    }

    /// The menu sheet is the one place the trial shows. A viewer banner there
    /// means the tools are locked: stop, don't patch the gate.
    private func menu(_ row: String) {
        tap("map.menu", hold: 1)
        XCTAssertFalse(app.descendants(matching: .any)["menu.viewerBanner"].exists,
                       "Tools are locked: the free trial is over on this simulator. Stop and ask the owner; do not patch the gate.")
        tap(row)
    }

    private func close() {
        for s in ["Done", "Close", "Cancel"] {
            let b = button(s)
            if b.exists && b.isHittable { filmTap(b); hold(1.5); return }
        }
        if app.otherElements["PopoverDismissRegion"].exists {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.04, dy: 0.55)).tap()
        } else {
            app.swipeDown()
        }
        hold(1.5)
    }

    private func scrollUp() {
        if app.collectionViews.firstMatch.exists { app.collectionViews.firstMatch.swipeUp() }
        else if app.scrollViews.firstMatch.exists { app.scrollViews.firstMatch.swipeUp() }
        else { app.swipeUp() }
        hold(1)
    }

    /// A slow, short scroll of the open sheet, so the move reads on screen.
    private func sheetScroll() {
        let list = app.collectionViews.firstMatch.exists ? app.collectionViews.firstMatch : app.tables.firstMatch
        let target: XCUIElement = list.exists ? list : app
        target.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.75))
            .press(forDuration: 0.05, thenDragTo: target.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.4)),
                   withVelocity: .slow, thenHoldForDuration: 0.3)
        hold(0.5)
    }

    /// The point menu slides up as it appears; tap once its frame stops moving.
    private func settle(_ element: XCUIElement) {
        var frame = element.frame
        for _ in 0..<20 {
            usleep(100_000)
            let next = element.frame
            if next == frame { break }
            frame = next
        }
    }

    private func waitUntil(_ format: String, _ element: XCUIElement, timeout: Double, _ message: String) {
        let expectation = XCTNSPredicateExpectation(predicate: NSPredicate(format: format), object: element)
        XCTAssertEqual(XCTWaiter().wait(for: [expectation], timeout: timeout), .completed, "\(message): \(app.debugDescription)")
    }
}

private struct FilmError: LocalizedError {
    let errorDescription: String?
    init(_ message: String) { errorDescription = message }
}
