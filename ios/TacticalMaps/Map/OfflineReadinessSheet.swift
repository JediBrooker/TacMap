import SwiftUI
import CoreLocation

/// Shown between the tool rails. Keep the middle of the map clear.
struct OfflineMapPrompt: View {
    let add: () -> Void
    let settings: () -> Void
    let close: () -> Void
    @Environment(\.verticalSizeClass) private var verticalSize

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                Button(action: add) {
                    Text(Messages.fieldAddMap())
                        .font(.subheadline.weight(.bold))
                        .lineLimit(2)
                        .minimumScaleFactor(0.7)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .padding(.horizontal, 4)
                        .foregroundStyle(.black)
                        .background(Color(red: 0.55, green: 0.95, blue: 0.55), in: RoundedRectangle(cornerRadius: 10))
                }
                .accessibilityIdentifier("map.addOffline")
                Button(action: close) {
                    Image(systemName: "xmark")
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel(Messages.fieldClosePrompt())
                .accessibilityIdentifier("map.dismissOffline")
            }
            if verticalSize != .compact {
                Button(action: settings) {
                    Text(Messages.fieldMapSettings())
                        .font(.footnote.weight(.medium))
                        .lineLimit(2)
                        .minimumScaleFactor(0.7)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityIdentifier("map.onlineSettings")
            }
        }
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .buttonStyle(.plain)
        .foregroundStyle(.white)
        .padding(.leading, 4)
        .padding(.vertical, 4)
        .frame(maxWidth: 270)
        .background(.black.opacity(0.84), in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(.white.opacity(0.15)))
    }
}

/// Reads only the map already in memory, the last reported fix, local
/// settings, and the app volume. Opening this sheet never requests location.
struct OfflineReadinessSheet: View {
    enum Destination { case addMap, layers, location, tracks, settings, sync }

    @ObservedObject var map: MapViewModel
    @ObservedObject var renderer: PDFMapRuntime
    @ObservedObject var location: LocationService
    @ObservedObject var recorder: TrackRecorder
    @ObservedObject var opsec: OpsecSettings
    @ObservedObject var sync: SyncManager
    let target: CLLocationCoordinate2D
    let pdfVisible: Bool
    let open: (Destination) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var storage: Int64?
    @State private var archiveWarning: Bool?

    private var coverage: OfflineCoverage {
        OfflineCoverage.resolve(source: map.mapSource, at: target,
                                pdfVisible: pdfVisible, render: renderer.status)
    }

    private var trackSummary: String {
        if recorder.isRecovering { return Messages.fieldUnknown() }
        if recorder.hasPendingWrites && !recorder.isRecording { return Messages.fieldSaving() }
        if recorder.isRecording { return Messages.fieldActive() }
        if recorder.currentTrack?.status == .recovered || recorder.currentTrackBlocked
            || (recorder.hasSavedTrack && !recorder.canExportTrack)
            || recorder.persistError != nil || archiveWarning == true {
            return Messages.fieldCheckTrack()
        }
        return archiveWarning == nil ? Messages.fieldUnknown() : Messages.fieldNoPending()
    }

    private var syncSummary: String {
        if sync.status == .connected { return Messages.fieldSyncActive() }
        return sync.room == nil ? Messages.fieldSyncIdle() : Messages.fieldSyncWaiting()
    }

    private func fix(at now: Date) -> FieldFix {
        guard let fix = location.lastLocation, CLLocationCoordinate2DIsValid(fix.coordinate),
              LiveLocationPermissionPolicy.shouldStartUpdates(for: location.authorisationStatus) else {
            return .missing
        }
        return FieldFix(age: now.timeIntervalSince(fix.timestamp), accuracy: fix.horizontalAccuracy)
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    row(Messages.fieldMap(), coverage.label, "map", "readiness.maps",
                        coverage == .none ? .addMap : .layers)
                    if coverage != .none {
                        Text(map.mapSource.displayName).font(.footnote).foregroundStyle(.secondary)
                    }
                } footer: {
                    Text(Messages.fieldMapNote())
                }
                Section {
                    TimelineView(.periodic(from: .now, by: 1)) { time in
                        let fix = fix(at: time.date)
                        row(Messages.fieldFix(), fix.label, "location", "readiness.gps",
                            fix.offersLocationAction ? .location : nil)
                    }
                    // same size rule as the import screens, so it follows the app language
                    row(Messages.fieldSpace(), storage.map { PDFBakeFormat.size($0) } ?? Messages.fieldUnknown(),
                        "internaldrive", "readiness.storage", .layers)
                    row(Messages.fieldTracks(), trackSummary, "point.topleft.down.curvedto.point.bottomright.up",
                        "readiness.tracks", .tracks)
                }
                Section(Messages.fieldNetwork()) {
                    flag(Messages.fieldBasemaps(), opsec.onlineBasemaps, "map", "readiness.basemaps")
                    flag(Messages.fieldLookups(), opsec.onlineLookups, "magnifyingglass", "readiness.lookups")
                    row(L10n.text("Unit Sync"), syncSummary, "antenna.radiowaves.left.and.right", "readiness.sync", .sync)
                    flag(Messages.fieldSyncSharing(), sync.presenceConfig.shareLocation, "location",
                         "readiness.sharing", .sync)
                    flag(Messages.fieldBackground(), opsec.backgroundUnitSyncLocation, "moon", "readiness.background")
                }
            }
            .navigationTitle(Messages.fieldReadiness())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button(L10n.text("Close")) { dismiss() }
                }
            }
            .task(id: recorder.isRecovering) {
                if !recorder.isRecovering { archiveWarning = await recorder.hasUnreadableArchives() }
            }
            .task {
                storage = await Task.detached(priority: .utility) {
                    // the figure the import checks go by: what iOS will actually hand over,
                    // purgeable space included
                    let url = URL(fileURLWithPath: NSHomeDirectory())
                    return try? url.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
                        .volumeAvailableCapacityForImportantUsage
                }.value
            }
        }
    }

    private func flag(_ title: String, _ enabled: Bool, _ icon: String, _ id: String,
                      _ destination: Destination = .settings) -> some View {
        row(title, enabled ? Messages.fieldOn() : Messages.fieldOff(), icon, id, destination)
    }

    /// A row with nowhere to go is plain text: no arrow, no tap, read out as one line.
    @ViewBuilder
    private func row(_ title: String, _ detail: String, _ icon: String,
                     _ id: String, _ destination: Destination?) -> some View {
        let content = HStack(spacing: 12) {
            Image(systemName: icon).font(.system(size: 20)).frame(width: 24).foregroundStyle(Color.accentColor)
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.body.weight(.medium))
                Text(detail).font(.subheadline).foregroundStyle(.secondary)
            }
            .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
            if destination != nil {
                Image(systemName: "chevron.right").font(.system(size: 14, weight: .semibold)).foregroundStyle(.secondary)
            }
        }
        .frame(minHeight: 44)
        .contentShape(Rectangle())
        if let destination {
            Button { open(destination) } label: { content }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(title))
                .accessibilityValue(Text(detail))
                .accessibilityIdentifier(id)
        } else {
            content
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(Text(title))
                .accessibilityValue(Text(detail))
                .accessibilityIdentifier(id)
        }
    }
}
