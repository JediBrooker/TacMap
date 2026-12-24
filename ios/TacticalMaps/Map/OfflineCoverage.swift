import Foundation
import CoreLocation
import CoreGraphics

/// Tests the map's real footprint at the crosshair. Camera framing adds a
/// margin, and an MBTiles bounds declaration cannot guarantee tile density.
enum OfflineCoverage: Equatable {
    case none, hidden, uncalibrated, loading, failed, unknown, inside, outside

    static func resolve(source: MapSource, at target: CLLocationCoordinate2D,
                        pdfVisible: Bool, render: PDFRenderStatus) -> Self {
        if let pdf = source as? PDFMapSource {
            guard pdfVisible else { return .hidden }
            guard !pdf.isUncalibrated else { return .uncalibrated }
            if render.failure != nil { return .failed }
            guard CLLocationCoordinate2DIsValid(target) else { return .unknown }
            return sheet(spot: pdf.georef.toPage(target), crop: pdf.georef.crop.map(\.cgPoint), render: render)
        }
        if source is MBTilesOpeningSource { return .loading }
        if source is MBTilesUnavailableSource { return .failed }
        guard let pack = source as? OfflineTileMapSource else { return .none }
        guard let b = pack.store.metadata.bounds else { return .unknown }
        return tiles(at: target, south: b.minLat, west: b.minLon, north: b.maxLat, east: b.maxLon)
    }

    /// Where a valid crosshair sits on a calibrated sheet. `spot` is nil when the sheet's
    /// projection cant place the crosshair at all, which is what a UTM sheet does a quarter
    /// of the globe away. Thats not on the sheet, it isnt "unknown".
    static func sheet(spot: CGPoint?, crop: [CGPoint], render: PDFRenderStatus) -> Self {
        let place: Self
        if let spot {
            place = page(point: spot, crop: crop)
        } else {
            place = page(point: .zero, crop: crop) == .unknown ? .unknown : .outside
        }
        // Off the sheet doesnt need the raster. With the camera somewhere else there may
        // never be one, and the row used to sit on "Opening map…" for good.
        if place == .outside { return .outside }
        guard render == .ready else { return .loading }
        return place
    }

    static func page(point: CGPoint?, crop: [CGPoint]) -> Self {
        guard let point, point.x.isFinite, point.y.isFinite, crop.count >= 3,
              crop.allSatisfy({ $0.x.isFinite && $0.y.isFinite }) else { return .unknown }
        return MapGeometry.pointInPolygon(point, vertices: crop) ? .inside : .outside
    }

    static func tiles(at target: CLLocationCoordinate2D, south: Double, west: Double,
                      north: Double, east: Double) -> Self {
        guard CLLocationCoordinate2DIsValid(target), south >= -90, north <= 90, south < north,
              (-180...180).contains(west), (-180...180).contains(east), west != east else { return .unknown }
        let lon = target.longitude
        let inLongitude = west < east ? (west...east).contains(lon) : lon >= west || lon <= east
        return (south...north).contains(target.latitude) && inLongitude ? .inside : .outside
    }

    var label: String {
        switch self {
        case .none: return Messages.fieldMapNone()
        case .inside: return Messages.fieldMapInside()
        case .outside: return Messages.fieldMapOutside()
        case .loading: return Messages.fieldMapLoading()
        case .failed: return Messages.pdfRenderFailedLabel()
        case .hidden: return Messages.importedMapHiddenNotice()
        case .uncalibrated: return Messages.pdfMapUncalibratedLabel()
        case .unknown: return Messages.fieldMapUnknown()
        }
    }
}

enum FieldFix: Equatable {
    case missing, current(seconds: Int, metres: Int), stale(seconds: Int, metres: Int)

    init(age: TimeInterval, accuracy: Double) {
        guard (-5..<Double(Int.max)).contains(age), (0..<Double(Int.max)).contains(accuracy) else {
            self = .missing
            return
        }
        let seconds = Int(max(0, age))
        let metres = Int(accuracy.rounded(.up))
        self = age >= MapViewModel.mapFixLifetime
            ? .stale(seconds: seconds, metres: metres)
            : .current(seconds: seconds, metres: metres)
    }

    struct Age: Equatable {
        enum Unit { case seconds, minutes, hours }
        let value: Int
        let unit: Unit
    }

    /// "4000 s ago" is no use to anyone, so an old fix moves up to minutes and then hours.
    static func staleAge(seconds: Int) -> Age {
        if seconds < 120 { return Age(value: seconds, unit: .seconds) }
        if seconds < 7_200 { return Age(value: seconds / 60, unit: .minutes) }
        return Age(value: seconds / 3_600, unit: .hours)
    }

    /// Whether tapping the row should go and sort location out. Only when theres no fix to
    /// show: with one, that action recentres the map on the user, and the coverage row above
    /// is judged at the crosshair they just panned to their destination.
    var offersLocationAction: Bool { self == .missing }

    var label: String {
        switch self {
        case .missing: return Messages.fieldNoFix()
        case let .current(seconds, metres): return Messages.fieldFixDetail(String(seconds), String(metres))
        case let .stale(seconds, metres):
            let age = Self.staleAge(seconds: seconds)
            switch age.unit {
            case .seconds: return Messages.fieldFixStale(String(age.value), String(metres))
            case .minutes: return Messages.fieldFixStaleMinutes(String(age.value), String(metres))
            case .hours: return Messages.fieldFixStaleHours(String(age.value), String(metres))
            }
        }
    }
}
