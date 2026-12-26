import SwiftUI
import UIKit
import LinkPresentation

/// SwiftUI wrapper for `UIActivityViewController`. Just bridges the system share
/// sheet so an export can hand off a file URL with a truthful preview title.
struct ShareSheetView: UIViewControllerRepresentable {
    let activityItems: [Any]
    var applicationActivities: [UIActivity]? = nil
    var title: String? = nil
    /// Fires when the user actually handed the file to something (saved, mailed,
    /// airdropped). Cancelling the sheet doesn't count.
    var onCompleted: (() -> Void)? = nil

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let presentedItems = activityItems.map { item -> Any in
            guard let title, let url = item as? URL, url.isFileURL else { return item }
            return TitledFileActivityItem(url: url, title: title)
        }
        let controller = UIActivityViewController(activityItems: presentedItems,
                                                  applicationActivities: applicationActivities)
        let urls = activityItems.compactMap { $0 as? URL }.filter(\.isFileURL)
        let onCompleted = onCompleted
        controller.completionWithItemsHandler = { activity, completed, _, _ in
            if Self.removesFiles(after: activity, completed: completed) {
                urls.forEach { ExportFileSecurity.remove($0) }
            }
            if completed { onCompleted?() }
        }
        return controller
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}

    /// iOS calls the handler once per activity, not once per sheet. Backing out of Mail or
    /// Messages comes through here with the sheet still on screen, and the file used to be
    /// gone by the time the user picked something else. Whoever presented the sheet removes
    /// the file when it finally closes.
    static func removesFiles(after activity: UIActivity.ActivityType?, completed: Bool) -> Bool {
        completed || activity == nil
    }
}

private final class TitledFileActivityItem: NSObject, UIActivityItemSource {
    let url: URL
    let title: String

    init(url: URL, title: String) {
        self.url = url
        self.title = title
    }

    func activityViewControllerPlaceholderItem(
        _ activityViewController: UIActivityViewController
    ) -> Any {
        url
    }

    func activityViewController(
        _ activityViewController: UIActivityViewController,
        itemForActivityType activityType: UIActivity.ActivityType?
    ) -> Any? {
        url
    }

    func activityViewController(
        _ activityViewController: UIActivityViewController,
        subjectForActivityType activityType: UIActivity.ActivityType?
    ) -> String {
        title
    }

    func activityViewControllerLinkMetadata(
        _ activityViewController: UIActivityViewController
    ) -> LPLinkMetadata? {
        let metadata = LPLinkMetadata()
        metadata.title = title
        metadata.originalURL = url
        metadata.url = url
        return metadata
    }
}
