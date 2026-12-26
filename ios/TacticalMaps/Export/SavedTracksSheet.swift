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
    @State private var unreadableRemoval: SavedTrackStore.Unreadable?
    @State private var confirmCurrentRemoval = false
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
                } else {
                    if recorder.currentTrackBlocked {
                        currentWarning
                    }
                    if library?.hasUnreadableTracks == true {
                        Section {
                            Label(Messages.fieldArchiveWarning(), systemImage: "exclamationmark.triangle")
                            Button(L10n.text("Retry")) { reload = UUID() }
                        }
                    }
                    if tracks.isEmpty, !recorder.currentTrackBlocked, library?.hasUnreadableTracks != true {
                        Label(recorder.isRecording ? Messages.fieldNoFix() : Messages.fieldNoTracks(),
                              systemImage: "point.topleft.down.curvedto.point.bottomright.up")
                            .foregroundStyle(.secondary)
                    }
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
                if !saving, !recorder.isRecovering {
                    ForEach(library?.unreadable ?? []) { entry in
                        unreadableRow(entry)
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
            .alert(Messages.trackRemovalTitle(), isPresented: Binding(
                get: { unreadableRemoval != nil }, set: { if !$0 { unreadableRemoval = nil } }
            ), presenting: unreadableRemoval) { entry in
                Button(L10n.text("Discard Saved Track"), role: .destructive) { remove(entry) }
                Button(L10n.text("Cancel"), role: .cancel) {}
            } message: { entry in
                Text([entry.modified.map { DisplayFormat.dateTime($0) }, Messages.trackDiscardWarning()]
                    .compactMap { $0 }.joined(separator: "\n"))
            }
            .alert(Messages.trackRemovalTitle(), isPresented: $confirmCurrentRemoval) {
                Button(L10n.text("Discard Saved Track"), role: .destructive) {
                    if !recorder.discard() { error = recorder.pendingPersistError }
                }
                Button(L10n.text("Cancel"), role: .cancel) {}
            } message: {
                Text(Messages.trackDiscardWarning())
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
            // The lock cover sits above everything the app has on screen and nothing under it
            // gets dismissed (docs/THREAT_MODEL.md), so this sheet and a share thats already
            // prepared are still there after unlock. The one thing that stops is an export
            // still being prepared when mission data locks: nothing new gets decrypted or
            // written out as plaintext behind that lock.
            .onReceive(NotificationCenter.default.publisher(for: DataKey.lockChanged)) { _ in
                guard DataKey.isAuthBound, !DataKey.isUnlocked, preparing != nil else { return }
                preparing = nil
                error = Messages.displayExportFailedMessage("").withArgument(0, DataKey.LockedError().displayMessage)
            }
        }
    }

    /// The log at the recording path didnt verify. If part of it could be salvaged thats the
    /// first row below (export + discard), otherwise the only way out is right here.
    private var currentWarning: some View {
        Section {
            Label(recorder.canExportTrack ? Messages.trackPartialRecovered() : Messages.trackUnreadable(),
                  systemImage: "exclamationmark.triangle")
            Button(L10n.text("Retry")) {
                recorder.retrySavedTrack()
                reload = UUID()
            }
            if !recorder.canExportTrack, !recorder.isRecording {
                Button(role: .destructive) { confirmCurrentRemoval = true } label: {
                    Label(L10n.text("Discard Saved Track"), systemImage: "trash")
                }
            }
        }
    }

    /// An archive entry that wont open. No summary to show, so the files own date has to do.
    private func unreadableRow(_ entry: SavedTrackStore.Unreadable) -> some View {
        Section {
            VStack(alignment: .leading, spacing: 8) {
                Text(Messages.trackUnreadableRow()).font(.headline)
                if let modified = entry.modified {
                    Label(DisplayFormat.dateTime(modified), systemImage: "exclamationmark.circle")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
            }
            .accessibilityElement(children: .combine)
            Button(role: .destructive) { unreadableRemoval = entry } label: {
                Label(L10n.text("Discard Saved Track"), systemImage: "trash")
            }
            .accessibilityHint(Messages.trackUnreadableRow())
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
            let result = try await recorder.store.loadLibrary(suspect: recorder.damagedArchives)
            if !Task.isCancelled { library = result }
        } catch {
            if !Task.isCancelled { library = .init(failed: true) }
        }
    }

    private func export(_ track: SavedTrack) async {
        error = nil
        do {
            // nil = one of the archived outings
            let source = recorder.currentExport(for: track)
            guard isFullVersion, source != nil || recorder.currentTrack?.id != track.id else {
                throw DataKey.LockedError()
            }
            // Fixed name, like Android and like before. The outings date and local time used
            // to go in here, which is one more thing to scrub before sharing the file.
            let file = try await recorder.store.exportGPX(
                track, current: source?.points, held: source?.held, salvaged: source?.salvaged ?? false,
                name: L10n.text("TacMap Track"))
            guard !Task.isCancelled else { ExportFileSecurity.remove(file); return }
            share = Share(url: file, pointCount: track.pointCount)
        } catch {
            guard !Task.isCancelled else { return }
            self.error = Messages.displayExportFailedMessage("").withArgument(0, error.displayMessage)
            // If its the archived file thats bad, it moves to the unreadable rows where it
            // can at least be deleted. A one off read hiccup leaves it where it was.
            if recorder.currentTrack?.id != track.id, !(await recorder.store.isIntactArchive(track)),
               !Task.isCancelled {
                recorder.noteDamagedArchive(SavedTrackStore.archiveName(track))
                reload = UUID()
            }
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
                if !(await recorder.store.isIntactArchive(track)) {
                    recorder.noteDamagedArchive(SavedTrackStore.archiveName(track))
                    reload = UUID()
                }
            }
        }
    }

    private func remove(_ entry: SavedTrackStore.Unreadable) {
        error = nil
        removing = true
        Task {
            defer { removing = false }
            do {
                // false = it reads fine after all, so it stays and goes back in the list
                _ = try await recorder.store.removeUnreadableArchive(entry.name)
                recorder.forgetDamagedArchive(entry.name)
            } catch {
                self.error = Messages.trackRemovalFailedMessage("").withArgument(0, error.displayMessage)
            }
            reload = UUID()
        }
    }
}
