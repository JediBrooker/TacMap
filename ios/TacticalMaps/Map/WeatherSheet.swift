import SwiftUI
import CoreLocation

/// Weather + UAV safety sheet for a coordinate. User taps "Weather"
/// on map centre, we fetch conditions and show green/amber/red
/// drone risk assesment.
struct WeatherSheet: View {
    @ObservedObject private var appLanguage = AppLanguage.shared
    let coordinate: CLLocationCoordinate2D
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var opsec = OpsecSettings.shared

    @State private var reading: WeatherReading? = nil
    @State private var loading = true
    @State private var reloadToken = 0
    private let service = WeatherService()

    var body: some View {
        NavigationStack {
            ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                // location label
                Text(MGRSFormatter.string(from: coordinate))
                    .font(.caption.monospaced())
                    .foregroundStyle(.secondary)
                if loading {
                    HStack { ProgressView(); Text(L10n.text("Fetching conditions…")) }
                        .foregroundStyle(.secondary)
                } else if let r = reading {
                    TimelineView(.periodic(from: .now, by: 30)) { context in
                        let risk = UAVAssessment.risk(for: r, now: context.date)
                        VStack(spacing: 8) {
                            riskBanner(risk)
                            if let time = r.observedAt {
                                Text(Messages.weatherModelTime(DisplayFormat.dateTime(time)))
                                    .font(.caption).foregroundStyle(.secondary)
                            }
                            if risk == .insufficient {
                                Button(L10n.text("Retry")) { reloadToken += 1 }
                            }
                        }
                    }
                    Grid(alignment: .leading, horizontalSpacing: 16, verticalSpacing: 10) {
                        metric(L10n.text("Wind"), value: r.windSpeedMs, unit: "m/s", icon: "wind")
                        metric(L10n.text("Gusts"), value: r.windGustsMs, unit: "m/s", icon: "wind.circle")
                        metric(L10n.text("Visibility"), value: r.visibilityM.map { $0 / 1000 }, unit: "km", icon: "eye")
                        metric(L10n.text("Temp"), value: r.temperatureC, unit: "°C", icon: "thermometer.medium")
                    }
                    Text(L10n.text("Source: Open-Meteo. UAV thresholds are defaults for small drones — treat as advisory, not a clearance."))
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                } else {
                    VStack(alignment: .leading, spacing: 10) {
                        Label(L10n.text("Couldn't fetch conditions. If online lookups are off (Settings, Privacy & OPSEC), enable them; otherwise check your connection."),
                              systemImage: "wifi.slash")
                            .foregroundStyle(.secondary)
                        Button { reloadToken += 1 } label: {
                            Label(L10n.text("Retry"), systemImage: "arrow.clockwise")
                        }
                    }
                }
                Divider()
                SunMoonSection(coordinate: coordinate)
                Spacer()
            }
            .padding()
            .fixedSize(horizontal: false, vertical: true)
            }
            .navigationTitle(Messages.weatherScreenTitle())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button(L10n.text("Done")) { dismiss() } } }
            .task(id: WeatherTaskKey(reloadToken: reloadToken, onlineLookups: opsec.onlineLookups)) {
                loading = true
                reading = opsec.onlineLookups
                    ? await service.reading(for: coordinate)
                    : nil
                loading = false
            }
        }
    }

    private func riskBanner(_ risk: UAVRisk) -> some View {
        let color: Color
        let icon: String
        switch risk {
        case .insufficient: (color, icon) = (.gray, "questionmark.circle.fill")
        case .safe: (color, icon) = (.green, "checkmark.seal.fill")
        case .caution: (color, icon) = (.orange, "exclamationmark.triangle.fill")
        case .danger: (color, icon) = (.red, "exclamationmark.octagon.fill")
        }
        return HStack(spacing: 12) {
            Image(systemName: icon)
                .font(.title2)
            Text(risk.label).font(.headline)
            Spacer()
        }
        .foregroundStyle(.white)
        .padding()
        .frame(maxWidth: .infinity)
        .background(color, in: RoundedRectangle(cornerRadius: 12))
    }

    @ViewBuilder
    private func metric(_ name: String, value: Double?, unit: String, icon: String) -> some View {
        GridRow {
            Label(name, systemImage: icon)
                .foregroundStyle(.secondary)
            Text(value.map { DisplayFormat.number($0, decimals: 1) + " " + unit } ?? "—")
                .font(.system(.body, design: .rounded).weight(.semibold))
                .gridColumnAlignment(.trailing)
        }
    }
}

private struct WeatherTaskKey: Hashable {
    let reloadToken: Int
    let onlineLookups: Bool
}
