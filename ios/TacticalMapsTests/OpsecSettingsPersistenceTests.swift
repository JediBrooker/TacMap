import XCTest
@testable import TacticalMaps

final class OpsecSettingsPersistenceTests: XCTestCase {
    private var suiteName: String!
    private var defaults: UserDefaults!

    override func setUpWithError() throws {
        try super.setUpWithError()
        suiteName = "OpsecSettingsPersistenceTests.\(UUID().uuidString)"
        defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defaults.removePersistentDomain(forName: suiteName)
    }

    override func tearDownWithError() throws {
        defaults.removePersistentDomain(forName: suiteName)
        defaults = nil
        suiteName = nil
        try super.tearDownWithError()
    }

    func testFreshInstallOnlineFeaturesDefaultOff() {
        let settings = OpsecSettings(defaults: defaults, environment: [:])
        XCTAssertFalse(settings.onlineLookups)
        XCTAssertFalse(settings.onlineBasemaps)
        XCTAssertFalse(settings.backgroundUnitSyncLocation)
    }

    func testScreenshotOverridesAreTransientAndCompileTimeScoped() {
        defaults.set(false, forKey: "opsec.onlineLookups")
        defaults.set(false, forKey: "opsec.onlineBasemaps")
        defaults.set(false, forKey: "display.nightMode")
        let overridden = OpsecSettings(defaults: defaults, environment: [
            "TACMAP_UITEST_ONLINE": "1", "TACMAP_UITEST_NIGHT_MODE": "1"
        ])
#if DEBUG
        XCTAssertTrue(overridden.onlineLookups)
        XCTAssertTrue(overridden.onlineBasemaps)
        XCTAssertTrue(overridden.nightMode)
#else
        XCTAssertFalse(overridden.onlineLookups)
        XCTAssertFalse(overridden.onlineBasemaps)
        XCTAssertFalse(overridden.nightMode)
#endif
        let restarted = OpsecSettings(defaults: defaults, environment: [:])
        XCTAssertFalse(restarted.onlineLookups)
        XCTAssertFalse(restarted.onlineBasemaps)
        XCTAssertFalse(restarted.nightMode)
        XCTAssertEqual(defaults.object(forKey: "opsec.onlineLookups") as? Bool, false)
        XCTAssertEqual(defaults.object(forKey: "opsec.onlineBasemaps") as? Bool, false)
    }

    func testPersistedOnlineChoicesTakePrecedence() {
        defaults.set(true, forKey: "opsec.onlineLookups")
        defaults.set(true, forKey: "opsec.onlineBasemaps")
        defaults.set(true, forKey: "opsec.backgroundUnitSyncLocation")

        var settings = OpsecSettings(defaults: defaults, environment: [:])
        XCTAssertTrue(settings.onlineLookups)
        XCTAssertTrue(settings.onlineBasemaps)
        XCTAssertTrue(settings.backgroundUnitSyncLocation)

        defaults.set(false, forKey: "opsec.onlineLookups")
        defaults.set(false, forKey: "opsec.onlineBasemaps")
        defaults.set(false, forKey: "opsec.backgroundUnitSyncLocation")

        settings = OpsecSettings(defaults: defaults, environment: [:])
        XCTAssertFalse(settings.onlineLookups)
        XCTAssertFalse(settings.onlineBasemaps)
        XCTAssertFalse(settings.backgroundUnitSyncLocation)
    }

    func testFailedSecuritySettingWriteRollsBackBeforePublicationAndLaterFlush() throws {
        defaults.set(true, forKey: "opsec.onlineLookups")
        defaults.set(true, forKey: "opsec.onlineBasemaps")
        defaults.set(true, forKey: "opsec.backgroundUnitSyncLocation")
        XCTAssertTrue(defaults.synchronize())

        let settings = OpsecSettings(
            defaults: defaults,
            environment: [:],
            synchronize: { _ in false }
        )
        XCTAssertTrue(settings.onlineLookups)
        XCTAssertTrue(settings.onlineBasemaps)
        XCTAssertTrue(settings.backgroundUnitSyncLocation)

        XCTAssertFalse(settings.setOnlineLookups(false))
        XCTAssertFalse(settings.setOnlineBasemaps(false))
        XCTAssertFalse(settings.setBackgroundUnitSyncLocation(false))
        XCTAssertTrue(settings.onlineLookups)
        XCTAssertTrue(settings.onlineBasemaps)
        XCTAssertTrue(settings.backgroundUnitSyncLocation)
        XCTAssertNotNil(settings.persistenceIssue)

        // A later unrelated successful defaults flush must not resurrect any
        // failed candidate value that briefly entered the process cache.
        defaults.set("flush", forKey: "unrelated.preference")
        XCTAssertTrue(defaults.synchronize())
        let restarted = OpsecSettings(defaults: defaults, environment: [:])
        XCTAssertTrue(restarted.onlineLookups)
        XCTAssertTrue(restarted.onlineBasemaps)
        XCTAssertTrue(restarted.backgroundUnitSyncLocation)
    }

    func testSuccessfulSecuritySettingWritePublishesAfterReadback() {
        let settings = OpsecSettings(defaults: defaults, environment: [:])

        XCTAssertTrue(settings.setOnlineLookups(true))
        XCTAssertTrue(settings.setOnlineBasemaps(true))
        XCTAssertTrue(settings.setBackgroundUnitSyncLocation(true))
        XCTAssertTrue(settings.onlineLookups)
        XCTAssertTrue(settings.onlineBasemaps)
        XCTAssertTrue(settings.backgroundUnitSyncLocation)
        XCTAssertNil(settings.persistenceIssue)

        let restarted = OpsecSettings(defaults: defaults, environment: [:])
        XCTAssertTrue(restarted.onlineLookups)
        XCTAssertTrue(restarted.onlineBasemaps)
        XCTAssertTrue(restarted.backgroundUnitSyncLocation)
    }

    func testElevationUnitDefaultsToMetresAndPersistsExplicitChoice() {
        let settings = OpsecSettings(defaults: defaults, environment: [:])
        XCTAssertEqual(settings.elevationUnit, .metres)

        XCTAssertTrue(settings.setElevationUnit(settings.elevationUnit.toggled))
        XCTAssertEqual(settings.elevationUnit, .feet)
        XCTAssertEqual(OpsecSettings(defaults: defaults, environment: [:]).elevationUnit, .feet)

        XCTAssertTrue(settings.setElevationUnit(settings.elevationUnit.toggled))
        XCTAssertEqual(OpsecSettings(defaults: defaults, environment: [:]).elevationUnit, .metres)

        defaults.set("fathoms", forKey: ElevationUnit.defaultsKey)
        XCTAssertEqual(OpsecSettings(defaults: defaults, environment: [:]).elevationUnit, .metres)
    }

    func testElevationUnitLabels() {
        XCTAssertEqual(ElevationUnit.metres.label(metres: 160), "160 m")
        XCTAssertEqual(ElevationUnit.feet.label(metres: 160), "525 ft")
        XCTAssertEqual(ElevationUnit.feet.label(metres: 0), "0 ft")
        XCTAssertEqual(ElevationUnit.feet.label(metres: -30.48), "-100 ft")
    }

    func testBearingUnitDefaultsToMilsAndPersistsExplicitChoice() {
        let settings = OpsecSettings(defaults: defaults, environment: [:])
        XCTAssertEqual(settings.bearingUnit, .mils)

        XCTAssertTrue(settings.setBearingUnit(.degrees))
        XCTAssertEqual(settings.bearingUnit, .degrees)
        XCTAssertEqual(OpsecSettings(defaults: defaults, environment: [:]).bearingUnit, .degrees)

        XCTAssertTrue(settings.setBearingUnit(.mils))
        XCTAssertEqual(OpsecSettings(defaults: defaults, environment: [:]).bearingUnit, .mils)
    }

    func testBearingUnitCarriesOverOldGridMagneticDegreesChoice() {
        // the G-M tap toggle used to be its own @AppStorage flag
        defaults.set(false, forKey: BearingUnit.legacyGridMagneticMilsKey)
        XCTAssertEqual(OpsecSettings(defaults: defaults, environment: [:]).bearingUnit, .degrees)

        defaults.set(true, forKey: BearingUnit.legacyGridMagneticMilsKey)
        XCTAssertEqual(OpsecSettings(defaults: defaults, environment: [:]).bearingUnit, .mils)

        // once the new setting is saved it wins over the old flag
        defaults.set(false, forKey: BearingUnit.legacyGridMagneticMilsKey)
        defaults.set("mils", forKey: BearingUnit.defaultsKey)
        XCTAssertEqual(OpsecSettings(defaults: defaults, environment: [:]).bearingUnit, .mils)
    }

    func testKeepScreenOnDefaultsOffAndPersistsExplicitChoice() {
        let settings = OpsecSettings(defaults: defaults, environment: [:])
        XCTAssertFalse(settings.keepScreenOn)

        XCTAssertTrue(settings.setKeepScreenOn(true))
        XCTAssertTrue(settings.keepScreenOn)
        XCTAssertTrue(OpsecSettings(defaults: defaults, environment: [:]).keepScreenOn)

        XCTAssertTrue(settings.setKeepScreenOn(false))
        XCTAssertFalse(OpsecSettings(defaults: defaults, environment: [:]).keepScreenOn)
    }

    func testFailedKeepScreenOnWriteDoesNotPublish() {
        let settings = OpsecSettings(
            defaults: defaults,
            environment: [:],
            synchronize: { _ in false }
        )

        XCTAssertFalse(settings.setKeepScreenOn(true))
        XCTAssertFalse(settings.keepScreenOn)
        XCTAssertNil(defaults.object(forKey: "display.keepScreenOn"))
        XCTAssertNotNil(settings.persistenceIssue)
    }

    func testPersistedUnsafeRelayFallsBackAndIsDurablyRepairedAtStartup() {
        defaults.set("wss://attacker.example/collect", forKey: "opsec.relayURL")
        XCTAssertTrue(defaults.synchronize())

        let settings = OpsecSettings(defaults: defaults, environment: [:])

        XCTAssertEqual(settings.relayURL, OpsecSettings.defaultRelay)
        XCTAssertEqual(defaults.string(forKey: "opsec.relayURL"), OpsecSettings.defaultRelay)
        XCTAssertNil(settings.persistenceIssue)
    }

    func testLegacyRelaySuffixCanonicalizesAndInvalidEditNeverPublishes() {
        defaults.set("wss://relay.example/v3/room/", forKey: "opsec.relayURL")
        XCTAssertTrue(defaults.synchronize())
        let settings = OpsecSettings(defaults: defaults, environment: [:])

        XCTAssertEqual(settings.relayURL, "wss://relay.example")
        XCTAssertEqual(defaults.string(forKey: "opsec.relayURL"), "wss://relay.example")
        XCTAssertFalse(settings.setRelayURL("wss://relay.example/collect"))
        XCTAssertEqual(settings.relayURL, "wss://relay.example")
        XCTAssertEqual(defaults.string(forKey: "opsec.relayURL"), "wss://relay.example")
        XCTAssertNotNil(settings.relayValidationIssue)
    }

    func testFailedRelayWriteRollsBackBeforePublication() {
        defaults.set(OpsecSettings.defaultRelay, forKey: "opsec.relayURL")
        XCTAssertTrue(defaults.synchronize())
        let settings = OpsecSettings(
            defaults: defaults,
            environment: [:],
            synchronize: { _ in false }
        )

        XCTAssertFalse(settings.setRelayURL("wss://relay.example"))
        XCTAssertEqual(settings.relayURL, OpsecSettings.defaultRelay)
        XCTAssertEqual(defaults.string(forKey: "opsec.relayURL"), OpsecSettings.defaultRelay)
        XCTAssertNotNil(settings.persistenceIssue)
    }
}
