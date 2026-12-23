import SwiftUI
import UniformTypeIdentifiers

/// Export sheet - packs waypoints + drawings into one GeoJSON
/// FeatureCollection, shows a preview, and offers ShareLink to
/// write it out to Files / Mail / AirDrop / etc.
struct ExportSheet: View {
    @ObservedObject private var appLanguage = AppLanguage.shared
    @Environment(\.dismiss) private var dismiss
    @State private var snapshot: GeoJSONExportSnapshot
    @State private var options = Options()
    @State private var prepared: GeoJSONExportSnapshot.Preview?
    @State private var error: LocalizedMessage?

    private struct Options: Equatable {
        var allLayers = false
        var includeNotes = false
    }

    init(waypointStore: WaypointStore, drawingStore: DrawingStore, visibility: LayerVisibility) {
        _snapshot = State(initialValue: GeoJSONExportSnapshot(
            waypoints: waypointStore.waypoints, drawings: drawingStore.shapes, layers: drawingStore.layers,
            symbolsVisible: visibility.waypointsVisible, drawingsVisible: visibility.drawingsVisible))
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    VStack(spacing: 10) {
                        Picker(Messages.layersScreenTitle(), selection: $options.allLayers) {
                            Text(Messages.exportVisibleLayers()).tag(false)
                            Text(Messages.exportAllLayers()).tag(true)
                        }
                        .pickerStyle(.segmented)
                        Toggle(Messages.exportIncludeNotes(), isOn: $options.includeNotes)
                    }
                    .padding(.horizontal)

                    if let prepared {
                        summary(prepared)
                    } else if error == nil {
                        ProgressView().frame(maxWidth: .infinity)
                    }
                    if let url = prepared?.url {
                        ShareLink(
                            item: url,
                            preview: SharePreview(L10n.text("TacMap export"), image: Image(systemName: "map"))
                        ) {
                            Label(L10n.text("Share GeoJSON file"), systemImage: "square.and.arrow.up")
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 10)
                                .background(Color.accentColor, in: RoundedRectangle(cornerRadius: 12))
                                .foregroundStyle(.white)
                        }
                        .padding(.horizontal)
                    }

                    if let error {
                        Text(error.text).foregroundStyle(.red).padding(.horizontal)
                    }

                    if let prepared, prepared.url != nil {
                        Text(L10n.text("Preview"))
                            .font(.headline)
                            .padding(.horizontal)
                        Text(verbatim: prepared.prefix + (prepared.truncated ? L10n.text("\n… (truncated, full file in Share)") : ""))
                            .font(.system(.caption2, design: .monospaced))
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(10)
                            .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 8))
                            .padding(.horizontal)
                    }
                }
                .padding(.top)
            }
            .navigationTitle(L10n.text("Export"))
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) { Button(L10n.text("Done")) { dismiss() } }
            }
            .onChange(of: options) { _ in clearPreview() }
            .task(id: options) { [options] in await generate(options) }
            .onDisappear { clearPreview() }
        }
    }

    private func summary(_ preview: GeoJSONExportSnapshot.Preview) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            if preview.hiddenCount > 0 {
                Label(Messages.exportHiddenCount(String(preview.hiddenCount)), systemImage: "eye.slash")
                    .foregroundStyle(options.allLayers ? Color.orange : Color.secondary)
            }
            let items = summaryItems(preview.counts)
            if items.isEmpty {
                Label(L10n.text("Nothing to export"), systemImage: "tray")
                    .foregroundStyle(.secondary)
            } else {
                ForEach(items.indices, id: \.self) { i in
                    Label(items[i].text, systemImage: items[i].icon)
                }
            }
            Text(L10n.text("Format: GeoJSON FeatureCollection (RFC 7946) with simplestyle-spec styling. Opens in geojson.io, GitHub, Mapbox, Felt, QGIS, ArcGIS, Google Earth (via the GeoJSON-to-KML converter)."))
                .font(.caption)
                .foregroundStyle(.secondary)
                .padding(.top, 2)
        }
        .padding(.horizontal)
    }

    private func summaryItems(_ counts: [String: Int]) -> [(text: String, icon: String)] {
        [("unit", "shield.lefthalf.filled"), ("task", "scope"), ("marker", "mappin"),
         ("line", "line.diagonal"), ("free-draw", "scribble.variable"), ("area", "hexagon"),
         ("point", "smallcircle.filled.circle")].compactMap { noun, icon in
            guard let count = counts[noun] else { return nil }
            return (L10n.quantity(noun, count), icon)
        }
    }

    private func clearPreview() {
        ExportFileSecurity.remove(prepared?.url)
        prepared = nil
        error = nil
    }

    @MainActor private func generate(_ selection: Options) async {
        let source = snapshot
        do {
            let result = try await Task.detached(priority: .userInitiated) {
                try source.prepare(allLayers: selection.allLayers, includeNotes: selection.includeNotes)
            }.value
            guard !Task.isCancelled, selection == options else {
                ExportFileSecurity.remove(result.url)
                return
            }
            prepared = result
        } catch {
            guard !Task.isCancelled, selection == options else { return }
            self.error = Messages.displayExportFailedMessage("").withArgument(0, error.displayMessage)
        }
    }
}
