import UIKit
import CryptoKit

/// KML and KMZ files for sharing. KMZ packs each symbol's rendered PNG next to
/// the KML so Google Earth, ATAK and GIS tools show the actual APP-6, task,
/// marker and custom symbols instead of generic pins.
enum KMZExporter {
    private struct IconKey: Hashable {
        let kind: WaypointKind
        let rotation: Double
        let colour: TaskColor
    }

    /// The same image the map shows for this symbol.
    @MainActor private static func iconPNG(for waypoint: Waypoint) -> Data? {
        let image: UIImage?
        switch waypoint.kind {
        case .military(let spec):
            image = MilitarySymbolRenderer.image(for: spec, size: 56)
        case .controlMeasure(let measure):
            image = TacticalControlMeasureRenderer.image(for: measure,
                                                         rotation: waypoint.rotation,
                                                         color: waypoint.taskColor)
        case .marker(let marker):
            image = MarkerSymbolRenderer.image(for: marker, size: 34)
        case .generic:
            image = BubbleView.genericImage()
        }
        return image?.pngData()
    }

    /// KMZ archive: `doc.kml` first, then one PNG per distinct symbol image.
    @concurrent
    static func kmz(waypoints: [Waypoint], drawings: [DrawingShape], layers: [DrawingLayer]) async throws -> Data {
        var iconPaths: [UUID: String] = [:]
        var rendered: [IconKey: String] = [:]
        var files: [(path: String, png: Data)] = []
        var seen = Set<String>()
        for waypoint in waypoints {
            try Task.checkCancellation()
            // Only UIKit drawing needs the main actor. Reuse each result for
            // identical symbols and keep KML, hashing, and ZIP work off main.
            let key = IconKey(kind: waypoint.kind, rotation: waypoint.rotation, colour: waypoint.taskColor)
            if let path = rendered[key] {
                iconPaths[waypoint.id] = path
                continue
            }
            guard let png = await iconPNG(for: waypoint) else { continue }
            let path = "files/icons/\(iconName(for: png)).png"
            rendered[key] = path
            iconPaths[waypoint.id] = path
            if seen.insert(path).inserted { files.append((path, png)) }
        }
        try Task.checkCancellation()
        let kml = KMLExporter.kml(waypoints: waypoints, drawings: drawings,
                                  layers: layers, iconPaths: iconPaths)
        try Task.checkCancellation()
        var zip = ZipArchiveWriter()
        zip.add(path: "doc.kml", contents: Data(kml.utf8))
        for file in files { zip.add(path: file.path, contents: file.png) }
        return zip.archive()
    }

    /// Stable short name from the image bytes, so identical symbols share one file.
    static func iconName(for png: Data) -> String {
        SHA256.hash(data: png).prefix(8).map { String(format: "%02x", $0) }.joined()
    }
}
