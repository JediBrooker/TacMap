import Foundation
import Combine

/// Controls which overlays/labels are rendered on the map.
/// Bound from `LayersSheet` toggles, consumed by `MapContainerView`.
///
/// All toggles persist to UserDefaults now so they survive app restart.
/// (Used to be memory-only and reset every launch, which was annoying.)
final class LayerVisibility: ObservableObject {
    @Published var waypointsVisible:     Bool = true  { didSet { d.set(waypointsVisible,     forKey: K.waypoints) } }
    @Published var drawingsVisible:      Bool = true  { didSet { d.set(drawingsVisible,      forKey: K.drawings) } }
    @Published var userLocationVisible:  Bool = true  { didSet { d.set(userLocationVisible,  forKey: K.userLocation) } }
    /// Imported PDF map drawn or not. Off shows the dark background (never
    /// an online map instead), keeps the tiles cached so on is instant.
    /// New key on purpose: the old layers.pdfOverlayVisible toggle did
    /// nothing, so a stale false there must not suddenly hide peoples maps.
    @Published var importedMapVisible:   Bool = true  { didSet { d.set(importedMapVisible,   forKey: K.importedMap) } }

    static let importedMapVisibleKey = K.importedMap

    /// Whether the name-label pill is rendered alongside each drawing.
    @Published var drawingLabelsVisible: Bool = false { didSet { d.set(drawingLabelsVisible, forKey: K.drawingLabels) } }
    /// Whether the name-label pill is rendered under each military / generic
    /// waypoint icon.
    @Published var unitLabelsVisible:    Bool = false { didSet { d.set(unitLabelsVisible,    forKey: K.unitLabels) } }
    /// FM 1-02.2 M/T/F unit amplifier text. Independent from waypoint name
    /// labels so a map can show either label family without the other.
    @Published var unitAmplifiersVisible: Bool = true { didSet { d.set(unitAmplifiersVisible, forKey: K.unitAmplifiers) } }
    /// Name-label inside each task graphic. Seperate toggle from units
    /// b/c tasks render labels inside the bubble (not below it) and
    /// users often want one on without the other.
    @Published var taskLabelsVisible:    Bool = false { didSet { d.set(taskLabelsVisible,    forKey: K.taskLabels) } }

    /// MGRS grid overlay. Off by default, its a perf + visual cost most
    /// users won't want. Render detail (100km / 10km / 1km / 100m) auto-selects
    /// from zoom level.
    @Published var mgrsGridVisible:      Bool = false { didSet { d.set(mgrsGridVisible,      forKey: K.mgrsGrid) } }
    /// The grid's 100 m lines when zoomed in. Only matters while the grid itself
    /// is on, the 1 km and coarser lines don't care.
    @Published var hundredMetreGridVisible: Bool = true { didSet { d.set(hundredMetreGridVisible, forKey: K.hundredMetreGrid) } }

    /// Terrain heat-map (DEM shading). Off by default, fetches DEM
    /// samples over the network when enabled.
    @Published var terrainHeatmapVisible: Bool = false { didSet { d.set(terrainHeatmapVisible, forKey: K.terrainHeatmap) } }

    private let d = UserDefaults.standard

    private enum K {
        static let waypoints     = "layers.waypointsVisible"
        static let drawings      = "layers.drawingsVisible"
        static let userLocation  = "layers.userLocationVisible"
        static let importedMap   = "layers.importedMapVisible"
        static let drawingLabels = "layers.drawingLabelsVisible"
        static let unitLabels    = "layers.unitLabelsVisible"
        static let unitAmplifiers = "layers.unitAmplifiersVisible"
        static let taskLabels    = "layers.taskLabelsVisible"
        static let mgrsGrid      = "layers.mgrsGridVisible"
        static let hundredMetreGrid = "layers.hundredMetreGridVisible"
        static let terrainHeatmap = "layers.terrainHeatmapVisible"
    }

    init() {
        // Restore saved toggles, falling back to the declared defaults when a
        // key has never been written (fresh install).
        func restore(_ key: String, default fallback: Bool) -> Bool {
            d.object(forKey: key) == nil ? fallback : d.bool(forKey: key)
        }
        waypointsVisible     = restore(K.waypoints,     default: true)
        drawingsVisible      = restore(K.drawings,      default: true)
        userLocationVisible  = restore(K.userLocation,  default: true)
        importedMapVisible   = restore(K.importedMap,   default: true)
        drawingLabelsVisible = restore(K.drawingLabels, default: false)
        unitLabelsVisible    = restore(K.unitLabels,    default: false)
        unitAmplifiersVisible = restore(K.unitAmplifiers, default: true)
        taskLabelsVisible    = restore(K.taskLabels,    default: false)
        mgrsGridVisible      = restore(K.mgrsGrid,      default: false)
        hundredMetreGridVisible = restore(K.hundredMetreGrid, default: true)
        terrainHeatmapVisible = restore(K.terrainHeatmap, default: false)
    }
}
