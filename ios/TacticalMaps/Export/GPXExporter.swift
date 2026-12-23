import Foundation

/// Serialises a recorded track into GPX 1.1.
/// Garmin, Strava, Gaia, QGIS, Google Earth all read this.
enum GPXExporter {

    private static let isoFormatter: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        return f
    }()

    static func export(points: [TrackPoint], name: String = L10n.text("TacMap Track")) -> String {
        var xml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <gpx version="1.1" creator="TacMap" xmlns="http://www.topografix.com/GPX/1/1">
          <trk>
            <name>\(escape(name))</name>
            <trkseg>

        """
        for p in points {
            xml += "      <trkpt lat=\"\(p.coordinate.latitude)\" lon=\"\(p.coordinate.longitude)\">\n"
            if let ele = p.elevation {
                xml += "        <ele>\(ele)</ele>\n"
            }
            xml += "        <time>\(isoFormatter.string(from: p.time))</time>\n"
            xml += "      </trkpt>\n"
        }
        xml += """
            </trkseg>
          </trk>
        </gpx>

        """
        return xml
    }

    /// Write the GPX to a temp file for `ShareLink` / Files export.
    static func exportToFile(points: [TrackPoint],
                             name: String = L10n.text("TacMap Track"),
                             timestamp: Int,
                             protect: (URL) throws -> Void = ExportFileSecurity.protect) throws -> URL {
        try Task.checkCancellation()
        let gpx = export(points: points, name: name)
        try Task.checkCancellation()
        let url = try ExportFileSecurity.freshURL(fileName: "TacMap-track-\(timestamp).gpx")
        do {
            try Data(gpx.utf8).write(to: url, options: [.atomic, .completeFileProtection])
            try protect(url)
            try Task.checkCancellation()
            return url
        } catch {
            ExportFileSecurity.remove(url)
            throw error
        }
    }

    private static func escape(_ s: String) -> String {
        s.replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
    }
}
