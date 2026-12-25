import Combine
import Foundation

/// Owns a single export from the menu tap until the share sheet closes.
@MainActor
final class MissionExportController: ObservableObject {
    struct Share {
        let url: URL
        let title: String
    }

    @Published private(set) var prepared: Share?
    @Published private var task: Task<Void, Never>?
    var isPreparing: Bool { task != nil }

    func start(_ format: MissionObjectExport.Format, waypoints: [Waypoint],
               drawings: [DrawingShape], layers: [DrawingLayer],
               onError: @escaping (Error) -> Void) {
        guard !isPreparing, prepared == nil else { return }
        let title = format.shareTitle
        task = Task { [weak self] in
            do {
                let url = try await MissionObjectExport.exportToFile(
                    waypoints: waypoints, drawings: drawings, layers: layers, format: format)
                // Dismissal can race the handoff after the last file write.
                guard let self, !Task.isCancelled else {
                    ExportFileSecurity.remove(url)
                    return
                }
                self.prepared = Share(url: url, title: title)
                self.task = nil
            } catch {
                // A replacement export may already own the sheet.
                guard let self, !Task.isCancelled else { return }
                self.task = nil
                onError(error)
            }
        }
    }

    func clear() {
        task?.cancel()
        task = nil
        ExportFileSecurity.remove(prepared?.url)
        prepared = nil
    }

    /// Stop an export thats still being prepared and leave one thats already prepared (and
    /// its share sheet) alone. true = there was one to stop.
    @discardableResult
    func cancelPreparation() -> Bool {
        guard let task else { return false }
        task.cancel()
        self.task = nil
        return true
    }

    isolated deinit {
        task?.cancel()
        ExportFileSecurity.remove(prepared?.url)
    }
}
