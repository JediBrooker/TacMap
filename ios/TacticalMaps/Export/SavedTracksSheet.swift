import SwiftUI

/// The current log remains on the map. Selecting an older outing for GPX
/// never replaces the current trail or changes the recording session.
struct SavedTracksSheet: View {
    @ObservedObject var recorder: TrackRecorder
    let isFullVersion: Bool
    let onLockedExport: () -> Void

    @ObservedObject private var appLanguage = AppLanguage.shared
    @Environment(\.dismiss) private var dismiss
    @State private var library: SavedTrackStore.Library?
    @State private var reload = UUID()
    @State private var removal: SavedTrack?
    @State private var preparing: SavedTrack?
    @State private var removing = false
    @State private var share: Share?
    @State private var error: LocalizedMessage?

    private struct Share: Identifiable {
        let url: URL
        let pointCount: Int
        var id: URL { url }
    }

    private var tracks: [SavedTrack] {
        var result = library?.tracks ?? []
        if let current = recorder.currentTrack, recorder.canExportTrack {
            result.insert(current, at: 0)
        }
        return result
    }

    private var needsRetry: Bool {
        library?.hasUnreadableTracks == true || (recorder.hasSavedTrack && !recorder.canExportTrack)
    }

    private var saving: Bool { recorder.hasPendingWrites && !recorder.isRecording }

    var body: some View {
        NavigationStack {
            List {
                if recorder.isRecovering {
                    ProgressView()
                } else if saving {
                    ProgressView(Messages.fieldSaving())
                } else if library == nil {
                    ProgressView()
                } else if needsRetry {
                    Section {
                        Label(Messages.fieldArchiveWarning(), systemImage: "exclamationmark.triangle")
                        Button(L10n.text("Retry")) {
                            recorder.retrySavedTrack()
                            reload = UUID()
                        }
                    }
                } else if tracks.isEmpty {
                    Label(recorder.isRecording ? Messages.fieldNoFix() : Messages.fieldNoTracks(),
                          systemImage: "point.topleft.down.curvedto.point.bottomright.up")
                        .foregroundStyle(.secondary)
                }
                if let error {
                    Text(error.text).foregroundStyle(.red)
                }
                ForEach(tracks) { track in
                    Section {
                        details(track)
                        if preparing?.id == track.id {
                            ProgressView(Messages.fieldExportBusy())
                        } else {
                            Button {
                                guard isFullVersion else { onLockedExport(); return }
                                preparing = track
                            } label: {
                                Label(L10n.text("Export GPX"), systemImage: isFullVersion ? "square.and.arrow.up" : "lock")
                            }
                            .accessibilityHint(DisplayFormat.dateTime(track.date))
                        }
                        if track.status != .recording {
                            Button(role: .destructive) { removal = track } label: {
                                Label(L10n.text("Discard Saved Track"), systemImage: "trash")
                            }
                            .accessibilityHint(DisplayFormat.dateTime(track.date))
                        }
                    }
                }
            }
            .disabled(preparing != nil || removing)
            .navigationTitle(Messages.fieldTracks())
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button(L10n.text("Done")) { dismiss() }
                }
            }
            .alert(Messages.trackRemovalTitle(), isPresented: Binding(
                get: { removal != nil }, set: { if !$0 { removal = nil } }
            ), presenting: removal) { track in
                Button(L10n.text("Discard Saved Track"), role: .destructive) { remove(track) }
                Button(L10n.text("Cancel"), role: .cancel) {}
            } message: { track in
                Text(DisplayFormat.dateTime(track.date) + "\n" + Messages.trackDiscardWarning())
            }
            .nightSheet(item: $share) { item in
                GPXExportSheet(url: item.url, pointCount: item.pointCount)
                    .padSheetSizing()
                    .onDisappear { ExportFileSecurity.remove(item.url) }
            }
            .task(id: reload) { if !recorder.isRecovering { await load() } }
            .onChange(of: recorder.isRecovering) { if !$0 { reload = UUID() } }
            .onChange(of: saving) { pending in
                if !pending { reload = UUID() }
            }
            .task(id: preparing?.id) {
                if let preparing { await export(preparing) }
            }
            .onReceive(NotificationCenter.default.publisher(for: AppLock.stateChanged)) { note in
                guard (note.object as? NSNumber)?.boolValue == true else { return }
                preparing = nil
                ExportFileSecurity.remove(share?.url)
                share = nil
                dismiss()
            }
        }
    }

    private func details(_ track: SavedTrack) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(DisplayFormat.dateTime(track.date)).font(.headline)
            Group {
                switch track.status {
                case .recording:
                    Label(Messages.fieldActive(), systemImage: "record.circle")
                case .saved:
                    Label(Messages.fieldSaved(), systemImage: "checkmark.circle")
                case .recovered:
                    Label(Messages.fieldRecovered(), systemImage: "arrow.counterclockwise.circle")
                }
            }
            .font(.subheadline)
            .foregroundStyle(.secondary)
            LabeledContent(Messages.fieldDuration()) {
                Text(Duration.seconds(track.duration), format: .time(pattern: .hourMinuteSecond))
                    .monospacedDigit()
            }
            LabeledContent(Messages.fieldDistance(), value: DisplayFormat.distance(track.distanceMetres))
            Text(Messages.trackRecordedCount(track.pointCount)).font(.subheadline).foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
    }

    private func load() async {
        error = nil
        do {
            let result = try await recorder.store.loadLibrary()
            if !Task.isCancelled { library = result }
        } catch {
            if !Task.isCancelled { library = .init(hasUnreadableTracks: true) }
        }
    }

    private func export(_ track: SavedTrack) async {
        error = nil
        do {
            let current = recorder.currentTrack?.id == track.id
            guard isFullVersion, !current || recorder.canExportTrack else { throw DataKey.LockedError() }
            let file = try await recorder.store.exportGPX(
                track, current: current ? Array(recorder.points.prefix(track.pointCount)) : nil,
                name: L10n.text("TacMap Track") + " " + DisplayFormat.dateTime(track.date))
            guard !Task.isCancelled else { ExportFileSecurity.remove(file); return }
            share = Share(url: file, pointCount: track.pointCount)
        } catch {
            guard !Task.isCancelled else { return }
            self.error = Messages.displayExportFailedMessage("").withArgument(0, error.displayMessage)
        }
        preparing = nil
    }

    private func remove(_ track: SavedTrack) {
        error = nil
        if recorder.currentTrack?.id == track.id {
            guard !recorder.isRecording, recorder.canExportTrack else { return }
            if !recorder.discard() { error = recorder.pendingPersistError }
            return
        }
        removing = true
        Task {
            defer { removing = false }
            do {
                try await recorder.store.removeArchive(track)
                library?.tracks.removeAll { $0.id == track.id }
            } catch {
                self.error = Messages.trackRemovalFailedMessage("").withArgument(0, error.displayMessage)
            }
        }
    }
}
