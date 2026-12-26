import SwiftUI
import MapKit

/// Lists all saved waypoints. Tap a row to edit. “Add at Crosshair” drops
/// a new waypoint at map centre and opens the edit sheet so you can name
/// and symbolise it.
struct WaypointListSheet: View {
    @ObservedObject private var appLanguage = AppLanguage.shared
    @ObservedObject var waypointStore: WaypointStore
    @ObservedObject var drawingStore: DrawingStore
    @ObservedObject var mapVM: MapViewModel
    let readOnly: Bool
    @Environment(\.dismiss) private var dismiss

    @State private var editing: Waypoint? = nil
    @State private var creatingAt: CLLocationCoordinate2D? = nil
    @State private var pendingDelete: Waypoint? = nil
    @State private var errorMessage: LocalizedMessage?
    @AppStorage(SymbolListOrder.defaultsKey) private var storedOrder = SymbolListOrder.defaultValue.rawValue

    private var order: SymbolListOrder { SymbolListOrder.stored(storedOrder) }

    var body: some View {
        NavigationStack {
            List {
                Section(L10n.text("Symbology (%1$@)", waypointStore.waypoints.count)) {
                    if readOnly {
                        Text(Messages.graphicsUnlockToEdit()).foregroundStyle(.secondary)
                    } else if waypointStore.waypoints.isEmpty {
                        Text(L10n.text("No symbols yet. Pan the crosshair to a feature and tap “Add at Crosshair” below."))
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    } else {
                        Picker(Messages.symbolsSortBy(), selection: Binding(
                            get: { order },
                            set: { storedOrder = $0.rawValue }
                        )) {
                            ForEach(SymbolListOrder.allCases) { option in
                                Text(option.label).tag(option)
                            }
                        }
                        .pickerStyle(.menu)
                        .accessibilityIdentifier("symbols.sortOrder")
                    }
                }

                ForEach(sections) { section in
                    Section {
                        ForEach(section.waypoints) { wp in
                            Button {
                                if readOnly { flyTo(wp) } else { editing = wp }
                            } label: {
                                row(for: wp)
                            }
                            .buttonStyle(.plain)
                            .swipeActions(edge: .leading, allowsFullSwipe: true) {
                                Button {
                                    flyTo(wp)
                                } label: { Label(L10n.text("Fly to"), systemImage: "location.viewfinder") }
                                    .tint(.blue)
                            }
                            // allowsFullSwipe: false - don't let a full swipe
                            // nuke mission data outright, make them tap Delete
                            // then confirm.
                            .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                                if !readOnly {
                                    Button(role: .destructive) {
                                        pendingDelete = wp
                                    } label: { Label(L10n.text("Delete"), systemImage: "trash") }
                                }
                            }
                        }
                    } header: {
                        if let title = title(for: section.group) {
                            Text(title)
                        }
                    }
                }

                if !readOnly {
                    Section {
                        Button {
                            creatingAt = mapVM.cameraCentre
                        } label: {
                            Label(L10n.text("Add at Crosshair"), systemImage: "plus.circle.fill")
                        }
                    } footer: {
                        Text(L10n.text("Swipe right on a symbol to fly to it; swipe left to delete."))
                            .font(.caption2)
                    }
                }
            }
            .navigationTitle(L10n.text("Symbology"))
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) { Button(L10n.text("Done")) { dismiss() } }
            }
            .nightSheet(item: $editing) { wp in
                SelectedSymbolEditSheet(
                    waypointStore: waypointStore,
                    drawingStore: drawingStore,
                    waypoint: wp
                )
            }
            .nightSheet(item: $creatingAt) { coord in
                WaypointCreationSheet(
                    waypointStore: waypointStore,
                    defaultCoordinate: coord,
                    defaultScale: mapVM.defaultControlMeasureScale,
                    defaultLayerID: DropPinMissionMutation.visibleLayerID(active: drawingStore.activeLayerID, layers: drawingStore.layers)
                        ?? drawingStore.activeLayerID ?? DrawingLayer.legacyFallbackID
                )
            }
            .confirmationDialog(
                L10n.text("Delete “%1$@”?", pendingDelete?.name ?? ""),
                isPresented: Binding(get: { pendingDelete != nil },
                                     set: { if !$0 { pendingDelete = nil } }),
                titleVisibility: .visible,
                presenting: pendingDelete
            ) { wp in
                Button(L10n.text("Delete"), role: .destructive) {
                    do {
                        _ = try waypointStore.deleteDurably(wp)
                        pendingDelete = nil
                    } catch {
                        pendingDelete = nil
                        errorMessage = error.displayMessage
                    }
                }
                Button(L10n.text("Cancel"), role: .cancel) { pendingDelete = nil }
            }
            .alert(L10n.text("Could Not Delete Symbol"),
                   isPresented: Binding(get: { errorMessage != nil },
                                        set: { if !$0 { errorMessage = nil } }),
                   presenting: errorMessage) { _ in
                Button(Messages.acknowledge(), role: .cancel) { errorMessage = nil }
            } message: { Text($0.text) }
        }
    }

    private var sections: [SymbolListSection] {
        SymbolListSorter.sections(
            waypointStore.waypoints,
            order: order,
            layerOrder: drawingStore.layers.map(\.id),
            reference: mapVM.cameraCentre
        )
    }

    private func title(for group: SymbolListGroup) -> String? {
        switch group {
        case .all: return nil
        case .affiliation(let affiliation): return affiliation.title
        case .layer(let id): return drawingStore.layer(id: id)?.displayName
        case .otherLayer: return Messages.symbolsGroupOther()
        }
    }

    @ViewBuilder
    private func row(for wp: Waypoint) -> some View {
        HStack {
            WaypointKindIcon(kind: wp.kind, size: 32)
                .frame(width: 36)
            VStack(alignment: .leading, spacing: 2) {
                Text(wp.name).foregroundStyle(.primary)
                HStack(spacing: 6) {
                    Text(MGRSFormatter.string(from: wp.coordinate))
                        .font(.caption.monospaced())
                        .foregroundStyle(.secondary)
                    if let el = wp.elevation {
                        Text("• \(Int(el)) m")
                            .font(.caption.monospaced())
                            .foregroundStyle(.secondary)
                    }
                }
            }
            Spacer()
            if order == .distance {
                let distance = DisplayFormat.distance(
                    SymbolListSorter.distanceMetres(from: mapVM.cameraCentre, to: wp.coordinate)
                )
                Text(distance)
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(.secondary)
                    .accessibilityLabel(Messages.symbolsDistanceFromCentre(distance))
            }
            Image(systemName: "chevron.right")
                .font(.caption)
                .foregroundStyle(.tertiary)
        }
    }

    private func flyTo(_ wp: Waypoint) {
        mapVM.browse(to:
            MKCoordinateRegion(center: wp.coordinate,
                               latitudinalMeters: 1500,
                               longitudinalMeters: 1500)
        )
        dismiss()
    }
}

// Allow CLLocationCoordinate2D to drive a `.sheet(item:)` for "create at" flows.
extension CLLocationCoordinate2D: @retroactive Identifiable {
    public var id: String { "\(latitude),\(longitude)" }
}
