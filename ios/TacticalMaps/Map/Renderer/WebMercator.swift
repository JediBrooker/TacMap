import Foundation
import CoreLocation
import CoreGraphics
import MapKit

/// Camera centre + zoom that show all of a region (OD-IMPORT). Same maths as
/// Android's fitExtent: Mercator spans, the tighter axis wins, zoom 2...19.
/// The region carries its own padding (map coverage is the sheet box x1.2),
/// so no extra margin by default
enum MapExtentFit {
    static let minZoom = 2.0
    static let maxZoom = 19.0

    static func fit(_ region: MKCoordinateRegion, viewport: CGSize,
                    margin: Double = 0) -> (centre: CLLocationCoordinate2D, zoom: Double)? {
        let w = Double(viewport.width), h = Double(viewport.height)
        let c = region.center, s = region.span
        guard w > 0, h > 0, c.latitude.isFinite, c.longitude.isFinite,
              s.latitudeDelta.isFinite, s.longitudeDelta.isFinite else { return nil }
        let north = CLLocationCoordinate2D(latitude: c.latitude + s.latitudeDelta / 2, longitude: c.longitude)
        let south = CLLocationCoordinate2D(latitude: c.latitude - s.latitudeDelta / 2, longitude: c.longitude)
        let yn = Double(WebMercator.worldPoint(north, zoom: 0).y), ys = Double(WebMercator.worldPoint(south, zoom: 0).y)
        let spanX = min(abs(s.longitudeDelta), 360) / 360 * WebMercator.tileSize
        let spanY = abs(ys - yn)
        let fill = 1 - 2 * min(max(margin, 0), 0.45)
        // an axis with no extent doesnt constrain anything
        let sx = spanX > 0 ? w * fill / spanX : .infinity
        let sy = spanY > 0 ? h * fill / spanY : .infinity
        let raw = log2(min(sx, sy))
        let zoom = raw.isFinite ? min(max(raw, minZoom), maxZoom) : maxZoom
        // centre stays the region's own centre, a few mm off the Mercator
        // midpoint at sheet sizes and its what everything else frames on
        return (c, zoom)
    }
}

/// Web Mercator (EPSG:3857) projection math for the custom map renderer.
///
/// This is the slippy-map / XYZ-tile convention that MBTiles, Esri World
/// Imagery and OpenTopoMap all speak, so getting it exactly right is what lets
/// the same camera drive every tile source. Pure and side-effect free so it
/// unit-tests against known fixtures without any UI.
///
/// "World point" = pixel coordinate in a square map that is `tileSize * 2^zoom`
/// points on a side, origin top-left, x east, y south. Latitude is clamped to
/// the Mercator limit (~85.051deg) where the projection blows up.
enum WebMercator {

    static let tileSize: Double = 256
    /// WGS84 semi-major axis, the radius Web Mercator is defined against.
    static let earthRadius: Double = 6_378_137
    static let earthCircumference = 2 * Double.pi * earthRadius
    /// Past this latitude the Mercator y goes to infinity. This is the exact
    /// value where y hits the map edge (atan(sinh(pi)) in degrees); using a
    /// rounded-short version lets the clamp land a hair outside [0, size].
    static let latLimit = 85.051_128_779_806_589_5

    static func mapSize(zoom: Double) -> Double { tileSize * pow(2, zoom) }

    /// Coordinate -> world point at `zoom`.
    static func worldPoint(_ coord: CLLocationCoordinate2D, zoom: Double, allowWorldCopies: Bool = false) -> CGPoint {
        let size = mapSize(zoom: zoom)
        let lat = min(max(coord.latitude, -latLimit), latLimit)
        let x = (coord.longitude + 180) / 360 * size
        let sinLat = sin(lat * .pi / 180)
        let y = (0.5 - log((1 + sinLat) / (1 - sinLat)) / (4 * .pi)) * size
        // A valid coord always lands inside the square; clamp off any
        // floating-point spill at the very edge so callers never see y<0.
        // Projection can lay out a path across two adjacent tile columns at ±180°.
        return CGPoint(x: allowWorldCopies ? x : min(max(x, 0), size), y: min(max(y, 0), size))
    }

    /// World point at `zoom` -> coordinate.
    ///
    /// Screen-space panning can ask for a point beyond the finite Mercator
    /// square. Clamp that point before inversion so a camera centre, dragged
    /// graphic, or crosshair placement can never escape valid Web Mercator
    /// latitude or WGS84 longitude bounds.
    static func coordinate(fromWorld point: CGPoint, zoom: Double) -> CLLocationCoordinate2D {
        let size = mapSize(zoom: zoom)
        guard size.isFinite, size > 0 else {
            return CLLocationCoordinate2D(latitude: 0, longitude: 0)
        }
        let x = point.x.isNaN ? size / 2 : min(max(Double(point.x), 0), size)
        let y = point.y.isNaN ? size / 2 : min(max(Double(point.y), 0), size)
        let lon = min(max(x / size * 360 - 180, -180), 180)
        let n = Double.pi - 2 * Double.pi * y / size
        let lat = min(max(180 / Double.pi * atan(sinh(n)), -latLimit), latLimit)
        return CLLocationCoordinate2D(latitude: lat, longitude: lon)
    }

    /// Ground distance one screen point covers, in metres, at a latitude/zoom.
    /// 156543.03 m/pt at the equator, zoom 0. Feeds scale bar + symbol sizing.
    static func groundResolution(latitude: Double, zoom: Double) -> Double {
        let lat = min(max(latitude, -latLimit), latLimit)
        return cos(lat * .pi / 180) * earthCircumference / mapSize(zoom: zoom)
    }

    /// Inverse of `groundResolution`: the zoom that yields `metresPerPoint` at a
    /// latitude. Used to fly to a region (fit its span to the viewport height).
    static func zoom(latitude: Double, groundResolution mpp: Double) -> Double {
        let lat = min(max(latitude, -latLimit), latLimit)
        guard mpp > 0 else { return 0 }
        return log2(cos(lat * .pi / 180) * earthCircumference / (tileSize * mpp))
    }
}
