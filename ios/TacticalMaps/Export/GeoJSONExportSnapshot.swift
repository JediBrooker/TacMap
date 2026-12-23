import Foundation

/// Value copies taken when the share sheet opens. A sync update must never
/// change what is shared after the user has checked the summary.
struct GeoJSONExportSnapshot: Sendable {
    let waypoints: [Waypoint]
    let drawings: [DrawingShape]
    let layers: [DrawingLayer]
    let symbolsVisible: Bool
    let drawingsVisible: Bool

    init(waypoints: [Waypoint], drawings: [DrawingShape], layers: [DrawingLayer],
         symbolsVisible: Bool = true, drawingsVisible: Bool = true) {
        self.waypoints = waypoints
        self.drawings = drawings
        self.layers = layers
        self.symbolsVisible = symbolsVisible
        self.drawingsVisible = drawingsVisible
    }

    struct Preview {
        let counts: [String: Int]
        let hiddenCount: Int
        let url: URL?
        let prefix: String
        let truncated: Bool
    }

    @concurrent
    func prepare(allLayers: Bool, includeNotes: Bool) async throws -> Preview {
        try Task.checkCancellation()
        let visible = Set(layers.filter(\.visible).map(\.id))
        var hidden = 0
        var counts: [String: Int] = [:]
        let pins = waypoints.compactMap { item -> Waypoint? in
            if !symbolsVisible || !visible.contains(item.layerID) {
                hidden += 1
                if !allLayers { return nil }
            }
            switch item.kind {
            case .generic, .marker: counts["marker", default: 0] += 1
            case .military: counts["unit", default: 0] += 1
            case .controlMeasure: counts["task", default: 0] += 1
            }
            var copy = item
            if !includeNotes { copy.notes = nil }
            return copy
        }
        let shapes = drawings.compactMap { item -> DrawingShape? in
            if !drawingsVisible || !visible.contains(item.layerID) {
                hidden += 1
                if !allLayers { return nil }
            }
            switch item.kind {
            case .point: counts["point", default: 0] += 1
            case .polygon: counts["area", default: 0] += 1
            case .polyline: counts["line", default: 0] += 1
            case .freedraw: counts["free-draw", default: 0] += 1
            }
            var copy = item
            if !includeNotes { copy.notes = nil }
            return copy
        }
        guard !counts.isEmpty else {
            return Preview(counts: [:], hiddenCount: hidden, url: nil, prefix: "", truncated: false)
        }
        try Task.checkCancellation()
        let bytes = try GeoJSONExporter.encode(waypoints: pins, drawings: shapes, layers: layers)
        // A multibyte character may straddle the byte limit.
        var prefix = bytes.prefix(4_000)
        while String(data: prefix, encoding: .utf8) == nil { prefix = prefix.dropLast() }
        let url = try MissionObjectExport.writeFile(bytes, format: .geoJSON, prefix: "TacMap")
        return Preview(counts: counts, hiddenCount: hidden, url: url,
                       prefix: String(decoding: prefix, as: UTF8.self), truncated: bytes.count > prefix.count)
    }
}
