import Foundation

/// Recorded routes remain a separate GPX workflow.
enum MissionObjectExport {
    static var actionTitle: String { L10n.text("Export All Mission Objects") }
    static var shareTitle: String { actionTitle }
    static let fileNamePrefix = "TacMap-MissionObjects"

    enum Format: String {
        case geoJSON = "geojson"
        case kml
        case kmz

        var shareTitle: String {
            switch self {
            case .geoJSON: MissionObjectExport.shareTitle
            case .kml: Messages.exportKmlTitle()
            case .kmz: Messages.exportKmzTitle()
            }
        }
    }

    static func geoJSON(waypoints: [Waypoint],
                        drawings: [DrawingShape],
                        layers: [DrawingLayer]) throws -> String {
        try GeoJSONExporter.export(waypoints: waypoints, drawings: drawings, layers: layers,
                                   includeLayerCatalogue: true)
    }

    /// Accept value snapshots only. The caller's task owns cancellation through
    /// encoding, file protection, and the handoff back to the share sheet.
    @concurrent
    static func exportToFile(waypoints: [Waypoint],
                             drawings: [DrawingShape],
                             layers: [DrawingLayer],
                             format: Format = .geoJSON) async throws -> URL {
        try Task.checkCancellation()
        let bytes: Data
        switch format {
        case .geoJSON:
            bytes = try GeoJSONExporter.encode(waypoints: waypoints, drawings: drawings, layers: layers,
                                               includeLayerCatalogue: true)
        case .kml:
            bytes = Data(KMLExporter.kml(waypoints: waypoints, drawings: drawings, layers: layers).utf8)
        case .kmz:
            bytes = try await KMZExporter.kmz(waypoints: waypoints, drawings: drawings, layers: layers)
        }
        return try writeFile(bytes, format: format, prefix: fileNamePrefix)
    }

    static func writeFile(_ bytes: Data, format: Format, prefix: String) throws -> URL {
        try Task.checkCancellation()
        let stamp = Date.now.formatted(.iso8601).replacingOccurrences(of: ":", with: "-")
        let url = try ExportFileSecurity.freshURL(fileName: "\(prefix)-\(stamp).\(format.rawValue)")
        do {
            try bytes.write(to: url, options: [.atomic, .completeFileProtection])
            try ExportFileSecurity.protect(url)
            try Task.checkCancellation()
            return url
        } catch {
            ExportFileSecurity.remove(url)
            throw error
        }
    }
}
