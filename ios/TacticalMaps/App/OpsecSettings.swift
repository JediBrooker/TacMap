import Foundation
import Combine

/// Coordinate representation used for the map header's primary readout.
/// Raw values are stable because they are persisted in UserDefaults.
enum CoordinateDisplayFormat: String, CaseIterable, Identifiable {
    case mgrs
    case wgs84
    case utm

    struct Resolved: Equatable {
        let format: CoordinateDisplayFormat
        let text: String
    }

    static let defaultsKey = "map.coordinateDisplayFormat"

    var id: String { rawValue }

    /// long name for the Settings picker. a parks cartographer told us plain
    /// "WGS84" meant nothing to her volunteers, so these spell it out
    var label: String {
        switch self {
        case .mgrs: Messages.coordFormatMgrs()
        case .wgs84: Messages.coordFormatLatlon()
        case .utm: Messages.coordFormatUtm()
        }
    }

    /// short form for the header chip and the copied toast, where the long
    /// label just wraps
    var shortLabel: String {
        switch self {
        case .mgrs: Messages.coordChipMgrs()
        case .wgs84: Messages.coordChipLatlon()
        case .utm: Messages.coordChipUtm()
        }
    }

    /// tap order for the header chip: mgrs -> lat/lon -> utm -> mgrs
    var next: CoordinateDisplayFormat {
        switch self {
        case .mgrs: .wgs84
        case .wgs84: .utm
        case .utm: .mgrs
        }
    }

    static func stored(in defaults: UserDefaults = .standard) -> Self {
        guard let rawValue = defaults.string(forKey: defaultsKey),
              let stored = Self(rawValue: rawValue) else {
            // Preserve the header users already know when upgrading.
            return .mgrs
        }
        return stored
    }

    func persist(in defaults: UserDefaults = .standard) {
        defaults.set(rawValue, forKey: Self.defaultsKey)
    }

    /// Resolves the selected format to visible text. UTM is unavailable in the
    /// polar caps; falling back to WGS84 keeps the primary readout useful there.
    func resolve(mgrs: String, wgs84: String, utm: String?) -> Resolved {
        switch self {
        case .mgrs:
            return Resolved(format: .mgrs, text: mgrs)
        case .wgs84:
            return Resolved(format: .wgs84, text: wgs84)
        case .utm:
            guard let utm else {
                return Resolved(format: .wgs84, text: wgs84)
            }
            let trimmed = utm.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty, !trimmed.hasPrefix("N/A") else {
                return Resolved(format: .wgs84, text: wgs84)
            }
            return Resolved(format: .utm, text: trimmed)
        }
    }
}

/// How the map's upward direction is controlled. Raw values are stable because
/// they are persisted in UserDefaults.
enum MapOrientationMode: String, CaseIterable, Identifiable {
    case northUp
    case headingUp

    static let defaultsKey = "map.orientationMode"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .northUp: L10n.text("North Up")
        case .headingUp: L10n.text("Heading Up")
        }
    }

    static func stored(in defaults: UserDefaults = .standard) -> Self {
        guard let rawValue = defaults.string(forKey: defaultsKey),
              let stored = Self(rawValue: rawValue) else {
            // Preserve the existing gesture-controlled, north-up starting state.
            return .northUp
        }
        return stored
    }

    func persist(in defaults: UserDefaults = .standard) {
        defaults.set(rawValue, forKey: Self.defaultsKey)
    }
}

/// Units for every bearing readout: compass chip, measure tool bearing and the
/// G-M angle in the header. Raw values are persisted, keep them stable.
enum BearingUnit: String, CaseIterable, Identifiable {
    case mils
    case degrees

    static let defaultsKey = "display.bearingUnit"
    /// the G-M readout had its own tap-to-flip before this setting existed
    static let legacyGridMagneticMilsKey = "gridMagneticMils"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .mils: Messages.compassUnitsMils()
        case .degrees: Messages.compassUnitsDegrees()
        }
    }

    var toggled: BearingUnit { self == .mils ? .degrees : .mils }

    static func stored(in defaults: UserDefaults = .standard) -> Self {
        if let rawValue = defaults.string(forKey: defaultsKey),
           let stored = Self(rawValue: rawValue) {
            return stored
        }
        // someone who already flipped the old G-M readout to degrees has told
        // us what they want, so carry that over instead of snapping back to mils
        if defaults.object(forKey: legacyGridMagneticMilsKey) as? Bool == false {
            return .degrees
        }
        return .mils
    }

    func persist(in defaults: UserDefaults = .standard) {
        defaults.set(rawValue, forKey: Self.defaultsKey)
    }

    /// Zero padded bearing for the compass chip and measure HUD.
    /// mils "0800", degrees "045°". Both wrap a full circle back to zero.
    func bearingString(for degrees: Double) -> String {
        switch self {
        case .mils: MapHeading.milsString(for: degrees)
        case .degrees: MapHeading.degreesString(for: degrees)
        }
    }
}

/// Units for the header's ELEV readout, a tap on it flips them. Everything
/// stored, exported or typed in stays metres.
enum ElevationUnit: String {
    case metres
    case feet

    static let defaultsKey = "display.elevationUnit"

    var toggled: ElevationUnit { self == .metres ? .feet : .metres }

    var symbol: String { self == .metres ? "m" : "ft" }

    static func stored(in defaults: UserDefaults = .standard) -> Self {
        defaults.string(forKey: defaultsKey).flatMap(Self.init(rawValue:)) ?? .metres
    }

    func label(metres: Double) -> String {
        DisplayFormat.number(self == .feet ? metres / 0.3048 : metres, decimals: 0) + " " + symbol
    }
}

/// User-selectable cadence for screen-off Unit Sync location sharing.
/// Raw minute values are stable because they are persisted in UserDefaults.
enum BackgroundUnitSyncInterval: Int, CaseIterable, Identifiable {
    case oneMinute = 1
    case fiveMinutes = 5
    case fifteenMinutes = 15
    case thirtyMinutes = 30
    case sixtyMinutes = 60

    static let defaultsKey = "opsec.backgroundUnitSyncIntervalMinutes"
    static let defaultValue: Self = .fifteenMinutes

    var id: Int { rawValue }
    var seconds: TimeInterval { TimeInterval(rawValue * 60) }

    var label: String {
        rawValue == 1 ? L10n.text("Every minute") : L10n.text("Every %1$@ minutes", rawValue)
    }

    static func stored(in defaults: UserDefaults = .standard) -> Self {
        guard let stored = Self(rawValue: defaults.integer(forKey: defaultsKey)) else {
            return defaultValue
        }
        return stored
    }

    func persist(in defaults: UserDefaults = .standard) {
        defaults.set(rawValue, forKey: Self.defaultsKey)
    }
}

/// App-wide OPSEC / privacy settings. Persisted in UserDefaults and observable
/// by SwiftUI. Fresh installs favour a dark-by-default network posture:
/// privacyScreen ON - opaque cover redacts map (with live position)
/// in app-switcher snapshot whenever app isn't active.
/// onlineLookups OFF - providers receive no query or coordinate until opt-in.
/// onlineBasemaps OFF - providers receive no viewed tile until opt-in.
/// backgroundUnitSyncLocation OFF - screen-off position egress requires opt-in.
/// keepScreenOn OFF - the device dims and auto-locks normally until opt-in.
/// Every network feature remains independently switchable. Existing UserDefaults
/// values take precedence, so an update preserves each user's explicit choices.
final class OpsecSettings: ObservableObject {
    static let shared = OpsecSettings()
    static let defaultOnlineLookups = false
    static let defaultOnlineBasemaps = false
    /// Existing users must explicitly opt in before an update begins sharing
    /// their position after the app leaves the foreground.
    static let defaultBackgroundUnitSyncLocation = false
    /// Auto-lock stays under the system's control unless the user opts in.
    static let defaultKeepScreenOn = false
    /// Night mode brightness: the red level every pixel's luminance is scaled to.
    static let defaultNightModeBrightness = 0.7
    static let nightModeBrightnessRange: ClosedRange<Double> = 0.25...1.0

    @Published private(set) var privacyScreen: Bool
    @Published private(set) var onlineLookups: Bool
    @Published private(set) var onlineBasemaps: Bool
    @Published private(set) var backgroundUnitSyncLocation: Bool
    @Published private(set) var backgroundUnitSyncInterval: BackgroundUnitSyncInterval
    @Published private(set) var relayURL: String
    @Published private(set) var coordinateDisplayFormat: CoordinateDisplayFormat
    @Published private(set) var mapOrientationMode: MapOrientationMode
    @Published private(set) var bearingUnit: BearingUnit
    @Published private(set) var elevationUnit: ElevationUnit
    @Published private(set) var keepScreenOn: Bool
    @Published private(set) var nightMode: Bool
    @Published private(set) var nightModeBrightness: Double
    @Published private var pendingPersistenceIssue: LocalizedMessage?
    var persistenceMessage: LocalizedMessage? { pendingPersistenceIssue }
    var persistenceIssue: String? { pendingPersistenceIssue?.text }
    @Published private var pendingRelayValidationIssue: LocalizedMessage?
    var relayValidationIssue: String? { pendingRelayValidationIssue?.text }

    // Host only, no "/room/" - SyncManager appends the full "/room/<id>" path
    // itself. (Matches SyncManager.relayBase; a trailing "/room/" here would
    // double up the path and the relay would 404 the socket.)
    static let defaultRelay = "wss://tacmap-sync.christianbrooker.workers.dev"

    private let defaults: UserDefaults
    private let synchronize: (UserDefaults) -> Bool

    init(
        defaults: UserDefaults = .standard,
        environment: [String: String] = ProcessInfo.processInfo.environment,
        synchronize: @escaping (UserDefaults) -> Bool = { $0.synchronize() }
    ) {
        self.defaults = defaults
        self.synchronize = synchronize
        pendingPersistenceIssue = nil
        pendingRelayValidationIssue = nil
        privacyScreen = defaults.object(forKey: Keys.privacy) as? Bool ?? true
        onlineLookups = defaults.object(forKey: Keys.online) as? Bool ?? Self.defaultOnlineLookups
        onlineBasemaps = defaults.object(forKey: Keys.basemaps) as? Bool ?? Self.defaultOnlineBasemaps
        backgroundUnitSyncLocation = defaults.object(forKey: Keys.backgroundUnitSyncLocation) as? Bool
            ?? Self.defaultBackgroundUnitSyncLocation
        backgroundUnitSyncInterval = BackgroundUnitSyncInterval.stored(in: defaults)
        let storedRelay = defaults.string(forKey: Keys.relay)
        let relayResolution = RelayEndpointPolicy.resolvePersisted(
            storedRelay,
            defaultEndpoint: Self.defaultRelay
        )
        relayURL = relayResolution.endpoint
        coordinateDisplayFormat = CoordinateDisplayFormat.stored(in: defaults)
        mapOrientationMode = MapOrientationMode.stored(in: defaults)
        bearingUnit = BearingUnit.stored(in: defaults)
        elevationUnit = ElevationUnit.stored(in: defaults)
        keepScreenOn = defaults.object(forKey: Keys.keepScreenOn) as? Bool ?? Self.defaultKeepScreenOn
        nightMode = defaults.object(forKey: Keys.nightMode) as? Bool ?? false
        nightModeBrightness = Self.clampedNightBrightness(
            defaults.object(forKey: Keys.nightModeBrightness) as? Double ?? Self.defaultNightModeBrightness
        )
#if DEBUG
        // Screenshot overrides are transient Debug harness inputs. Release
        // reads only the saved/default OPSEC choices, even with launch env.
        if environment["TACMAP_UITEST_NIGHT_MODE"] == "1" {
            nightMode = true
        }
        // Marketing-screenshot mode: the store XCUITest sets this env var so the
        // shots explicitly request online tiles/lookups regardless of saved state.
        if environment["TACMAP_UITEST_ONLINE"] == "1" {
            onlineBasemaps = true
            onlineLookups = true
        } else if environment["TACMAP_UITEST_OFFLINE_BASEMAP"] == "1" {
            // GeoPDF slide: force the online basemap OFF (authoritatively, over any
            // value a prior run persisted) so the imported PDF sheet is what shows.
            onlineBasemaps = false
        }
#endif
        if relayResolution.needsRepair,
           !persist(relayResolution.endpoint, key: Keys.relay, verify: {
               self.defaults.string(forKey: Keys.relay) == relayResolution.endpoint
           }) {
            pendingPersistenceIssue = Messages.displayTheSavedUnitSyncRelayWasUnsafeOrObsoleteMessage()
        }
    }

    @discardableResult
    func setPrivacyScreen(_ value: Bool) -> Bool {
        guard persist(value, key: Keys.privacy, verify: {
            self.defaults.object(forKey: Keys.privacy) as? Bool == value
        }) else { return false }
        privacyScreen = value
        return true
    }

    @discardableResult
    func setOnlineLookups(_ value: Bool) -> Bool {
        guard persist(value, key: Keys.online, verify: {
            self.defaults.object(forKey: Keys.online) as? Bool == value
        }) else { return false }
        onlineLookups = value
        return true
    }

    @discardableResult
    func setOnlineBasemaps(_ value: Bool) -> Bool {
        guard persist(value, key: Keys.basemaps, verify: {
            self.defaults.object(forKey: Keys.basemaps) as? Bool == value
        }) else { return false }
        onlineBasemaps = value
        return true
    }

    @discardableResult
    func setBackgroundUnitSyncLocation(_ value: Bool) -> Bool {
        guard persist(value, key: Keys.backgroundUnitSyncLocation, verify: {
            self.defaults.object(forKey: Keys.backgroundUnitSyncLocation) as? Bool == value
        }) else { return false }
        backgroundUnitSyncLocation = value
        return true
    }

    @discardableResult
    func setBackgroundUnitSyncInterval(_ value: BackgroundUnitSyncInterval) -> Bool {
        guard persist(value.rawValue, key: BackgroundUnitSyncInterval.defaultsKey, verify: {
            self.defaults.integer(forKey: BackgroundUnitSyncInterval.defaultsKey) == value.rawValue
        }) else { return false }
        backgroundUnitSyncInterval = value
        return true
    }

    @discardableResult
    func setRelayURL(_ value: String) -> Bool {
        let normalized: String
        do {
            normalized = try RelayEndpointPolicy.normalize(value)
        } catch let error as RelayEndpointPolicy.ValidationError {
            pendingRelayValidationIssue = error.pendingMessage
            return false
        } catch {
            pendingRelayValidationIssue = Messages.displayTheRelayAddressIsNotValidMessage()
            return false
        }
        guard persist(normalized, key: Keys.relay, verify: {
            self.defaults.string(forKey: Keys.relay) == normalized
        }) else { return false }
        relayURL = normalized
        pendingRelayValidationIssue = nil
        return true
    }

    @discardableResult
    func resetRelayURL() -> Bool {
        setRelayURL(Self.defaultRelay)
    }

    func clearRelayValidationIssue() {
        pendingRelayValidationIssue = nil
    }

    @discardableResult
    func setCoordinateDisplayFormat(_ value: CoordinateDisplayFormat) -> Bool {
        guard persist(value.rawValue, key: CoordinateDisplayFormat.defaultsKey, verify: {
            self.defaults.string(forKey: CoordinateDisplayFormat.defaultsKey) == value.rawValue
        }) else { return false }
        coordinateDisplayFormat = value
        return true
    }

    @discardableResult
    func setMapOrientationMode(_ value: MapOrientationMode) -> Bool {
        guard persist(value.rawValue, key: MapOrientationMode.defaultsKey, verify: {
            self.defaults.string(forKey: MapOrientationMode.defaultsKey) == value.rawValue
        }) else { return false }
        mapOrientationMode = value
        return true
    }

    @discardableResult
    func setBearingUnit(_ value: BearingUnit) -> Bool {
        guard persist(value.rawValue, key: BearingUnit.defaultsKey, verify: {
            self.defaults.string(forKey: BearingUnit.defaultsKey) == value.rawValue
        }) else { return false }
        bearingUnit = value
        return true
    }

    @discardableResult
    func setElevationUnit(_ value: ElevationUnit) -> Bool {
        guard persist(value.rawValue, key: ElevationUnit.defaultsKey, verify: {
            self.defaults.string(forKey: ElevationUnit.defaultsKey) == value.rawValue
        }) else { return false }
        elevationUnit = value
        return true
    }

    @discardableResult
    func setKeepScreenOn(_ value: Bool) -> Bool {
        guard persist(value, key: Keys.keepScreenOn, verify: {
            self.defaults.object(forKey: Keys.keepScreenOn) as? Bool == value
        }) else { return false }
        keepScreenOn = value
        return true
    }

    @discardableResult
    func setNightMode(_ value: Bool) -> Bool {
        guard persist(value, key: Keys.nightMode, verify: {
            self.defaults.object(forKey: Keys.nightMode) as? Bool == value
        }) else { return false }
        nightMode = value
        return true
    }

    @discardableResult
    func setNightModeBrightness(_ value: Double) -> Bool {
        let clamped = Self.clampedNightBrightness(value)
        guard persist(clamped, key: Keys.nightModeBrightness, verify: {
            self.defaults.object(forKey: Keys.nightModeBrightness) as? Double == clamped
        }) else { return false }
        nightModeBrightness = clamped
        return true
    }

    static func clampedNightBrightness(_ value: Double) -> Double {
        guard value.isFinite else { return defaultNightModeBrightness }
        return min(max(value, nightModeBrightnessRange.lowerBound), nightModeBrightnessRange.upperBound)
    }

    /// UserDefaults mutates its process cache before durability is known. Keep
    /// the prior exact object, require a synchronized readback, and roll back
    /// before publishing any setting to the rest of the app.
    private func persist(
        _ value: Any,
        key: String,
        verify: () -> Bool
    ) -> Bool {
        let previous = defaults.object(forKey: key)
        defaults.set(value, forKey: key)
        guard synchronize(defaults), verify() else {
            if let previous {
                defaults.set(previous, forKey: key)
            } else {
                defaults.removeObject(forKey: key)
            }
            _ = synchronize(defaults)
            pendingPersistenceIssue = Messages.displayCouldNotSaveThisPrivacySettingThePreviousSettingMessage()
            return false
        }
        pendingPersistenceIssue = nil
        return true
    }

    // The "require auth to decrypt" toggle deliberately isn't here. It has to
    // stay in lockstep with the access control on the Keychain item, so it lives
    // in DataKey and UserDefaults would only be a second, drifting copy.

    private enum Keys {
        static let privacy = "opsec.privacyScreen"
        static let online = "opsec.onlineLookups"
        static let basemaps = "opsec.onlineBasemaps"
        static let backgroundUnitSyncLocation = "opsec.backgroundUnitSyncLocation"
        static let relay = "opsec.relayURL"
        static let keepScreenOn = "display.keepScreenOn"
        static let nightMode = "display.nightMode"
        static let nightModeBrightness = "display.nightModeBrightness"
    }
}
