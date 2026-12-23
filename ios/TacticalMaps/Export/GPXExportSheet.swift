import SwiftUI

/// The selected outing has already been checked and written off the main
/// thread. Keep the count tied to this file while a live track grows.
struct GPXExportSheet: View {
    @ObservedObject private var appLanguage = AppLanguage.shared
    let url: URL
    let pointCount: Int
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Label(L10n.quantity("track_recorded", pointCount),
                          systemImage: "point.topleft.down.curvedto.point.bottomright.up")
                        .font(.headline)
                    ShareLink(
                        item: url,
                        preview: SharePreview(L10n.text("TacMap GPX track"), image: Image(systemName: "map"))
                    ) {
                        Label(L10n.text("Share GPX file"), systemImage: "square.and.arrow.up")
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .padding(.vertical, 4)
                            .background(Color.accentColor, in: RoundedRectangle(cornerRadius: 12))
                            .foregroundStyle(.white)
                    }
                    Text(L10n.text("Format: GPX 1.1 - opens in Garmin, Strava, Gaia GPS, QGIS, Google Earth, and most GPS tools."))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                .padding()
            }
            .navigationTitle(L10n.text("Export GPX"))
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) { Button(L10n.text("Done")) { dismiss() } }
            }
        }
    }
}
