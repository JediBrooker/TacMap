import Foundation
import CoreGraphics
import CoreLocation

/// "Which grid line is next, and how far?" Zoomed in, the 1 km lines are often
/// all off screen, so each side with nothing to read gets a pointer to its next
/// one. Rules in testdata/README.md (pointers), Android runs the same ones in
/// MgrsGridPointers.kt.
extension MGRSGridRenderer {

    static let pointerInsetDp = 34.0
    static let pointerMinCentreDp = 44.0
    static let pointerObstaclePadDp = 6.0
    static let pointerStepDp = 2.0

    struct Pointer: Equatable {
        let axis: Axis
        /// easting / northing of the 1 km line it points at
        let value: Int
        let text: String
        /// whole metres from the crosshair
        let distanceMetres: Int
        /// unit vector on screen, crosshair to line
        let dx: Double
        let dy: Double
    }

    /// Next 1 km line on each side of the crosshair, minus the ones on screen
    /// (those have their own number on the edge).
    static func pointers(camera: MapCamera) -> [Pointer] {
        let w = Double(camera.viewportSize.width), h = Double(camera.viewportSize.height)
        let lat = camera.center.latitude, lon = camera.center.longitude
        guard w > 2 * labelInsetDp, h > 2 * labelInsetDp,
              lod(zoom: camera.zoom, latitude: lat).drawn.contains(.km1),
              let cell = cells(in: GeoBox(south: lat - 1e-9, west: lon - 1e-9, north: lat + 1e-9, east: lon + 1e-9))
                .first(where: { lat >= $0.latS && lat < $0.latN && lon >= $0.lonW && lon < $0.lonE })
        else { return [] }

        let proj = ScreenProjection(camera: camera)
        let here = KrugerUTM.forward(latitude: lat, longitude: lon, zone: cell.zone, south: cell.isSouth)
        let halfMetres = hypot(w, h) / 2 * WebMercator.groundResolution(latitude: lat, zoom: camera.zoom) * 1.2

        func point(_ axis: Axis, _ value: Int, _ along: Double) -> GridPoint {
            let ll = KrugerUTM.inverse(easting: axis == .easting ? Double(value) : along,
                                       northing: axis == .easting ? along : Double(value),
                                       zone: cell.zone, south: cell.isSouth)
            return GridPoint(lat: ll.latitude, lon: ll.longitude)
        }

        var out: [Pointer] = []
        for (axis, at, along) in [(Axis.easting, here.easting, here.northing),
                                  (Axis.northing, here.northing, here.easting)] {
            // cut to whole metres like the coordinate in the header, so the two agree
            let metres = Int(at.rounded(.down))
            let below = Int((at / 1_000).rounded(.down)) * 1_000
            for (value, distance) in [(below, metres - below), (below + 1_000, below + 1_000 - metres)] {
                guard let text = lineLabelText(value: value, lineLabelLevel: .km1) else { continue }
                // a line this short is as good as straight, 8 bits is plenty
                let line = (0 ... 8).map { point(axis, value, along + halfMetres * (Double($0) / 4 - 1)) }
                if labelledLength(line, cell: cell, proj: proj, w: w, h: h) >= minLabelledLengthDp { continue }
                let target = point(axis, value, along)
                guard target.lon >= cell.lonW, target.lon <= cell.lonE else { continue }
                let s = proj.screen(target)
                let dx = Double(s.x) - w / 2, dy = Double(s.y) - h / 2, d = hypot(dx, dy)
                guard d > 1e-6 else { continue }
                out.append(Pointer(axis: axis, value: value, text: text, distanceMetres: distance,
                                   dx: dx / d, dy: dy / d))
            }
        }
        return out
    }

    /// How much of the line shows where a number could go.
    private static func labelledLength(_ line: [GridPoint], cell: Cell, proj: ScreenProjection,
                                       w: Double, h: Double) -> Double {
        let x0 = proj.localX(mercX(cell.lonW)) + labelInsetDp, x1 = proj.localX(mercX(cell.lonE)) - labelInsetDp
        guard x0 < x1 else { return 0 }
        var total = 0.0
        for (a, b) in zip(line, line.dropFirst()) {
            let ax = proj.localX(a.x), ay = proj.localY(a.y), bx = proj.localX(b.x), by = proj.localY(b.y)
            guard let (s0, s1) = clipSegment(ax, ay, bx, by, x0, -.greatestFiniteMagnitude,
                                             x1, .greatestFiniteMagnitude) else { continue }
            let p = proj.screen(localX: ax + (bx - ax) * s0, localY: ay + (by - ay) * s0)
            let q = proj.screen(localX: ax + (bx - ax) * s1, localY: ay + (by - ay) * s1)
            guard let (u0, u1) = clipSegment(Double(p.x), Double(p.y), Double(q.x), Double(q.y),
                                             labelInsetDp, labelInsetDp, w - labelInsetDp, h - labelInsetDp)
            else { continue }
            total += hypot(Double(q.x - p.x), Double(q.y - p.y)) * (u1 - u0)
        }
        return total
    }

    struct PointerInsets: Equatable {
        var top = 0.0
        var left = 0.0
        var bottom = 0.0
        var right = 0.0
    }

    /// Centre of the pointer's box: out along the arrow to the screen edge, then
    /// back in until it's clear of the buttons. nil when that's on top of the
    /// crosshair.
    static func pointerCentre(dx: Double, dy: Double, box: CGSize, viewport: CGSize,
                              insets: PointerInsets, obstacles: [CGRect]) -> CGPoint? {
        let cx = Double(viewport.width) / 2, cy = Double(viewport.height) / 2
        let hw = Double(box.width) / 2, hh = Double(box.height) / 2
        var t = Double.infinity
        if dx > 1e-9 { t = min(t, (2 * cx - max(pointerInsetDp, insets.right) - hw - cx) / dx) }
        if dx < -1e-9 { t = min(t, (max(pointerInsetDp, insets.left) + hw - cx) / dx) }
        if dy > 1e-9 { t = min(t, (2 * cy - max(pointerInsetDp, insets.bottom) - hh - cy) / dy) }
        if dy < -1e-9 { t = min(t, (max(pointerInsetDp, insets.top) + hh - cy) / dy) }
        guard t.isFinite else { return nil }
        let pad = pointerObstaclePadDp
        while t >= pointerMinCentreDp {
            let x = cx + dx * t, y = cy + dy * t
            let blocked = obstacles.contains { o in
                x + hw + pad > Double(o.minX) && x - hw - pad < Double(o.maxX) &&
                    y + hh + pad > Double(o.minY) && y - hh - pad < Double(o.maxY)
            }
            if !blocked { return CGPoint(x: x, y: y) }
            t -= pointerStepDp
        }
        return nil
    }
}
