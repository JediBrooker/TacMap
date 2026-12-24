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
            xml += "      <trkpt lat=\"\(decimal(p.coordinate.latitude))\" lon=\"\(decimal(p.coordinate.longitude))\">\n"
            if let ele = p.elevation {
                xml += "        <ele>\(decimal(ele))</ele>\n"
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

    // GPX requires xsd:decimal. Keep the round-trip digits and move the point
    // only when Swift would otherwise use scientific notation.
    private static func decimal(_ value: Double) -> String {
        let text = String(value)
        guard let e = text.firstIndex(of: "e"),
              let exponent = Int(text[text.index(after: e)...]) else { return text }
        let sign = value < 0 ? "-" : ""
        let digits = text[..<e].filter(\.isNumber)
        let position = exponent + 1
        if position <= 0 {
            return sign + "0." + String(repeating: "0", count: -position) + digits
        }
        if position >= digits.count {
            return sign + digits + String(repeating: "0", count: position - digits.count)
        }
        return sign + digits.prefix(position) + "." + digits.dropFirst(position)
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
