import SwiftUI
import CoreLocation
import UIKit
import UniformTypeIdentifiers

/// Coordinate header for the map crosshair. The primary
/// representation is user-selectable; supporting status remains below it.
///
/// Tap to copy the displayed coordinate. Long-press to drop a waypoint here
/// (caller provides closure, nil disables it).
struct MGRSHeaderView: View {
    @ObservedObject private var appLanguage = AppLanguage.shared
    let mgrs: String
    let wgs84: String
    /// User-facing UTM readout (e.g. "33N 450000mE 6700000mN").
    /// nil or an unavailable marker falls back to WGS84 when UTM is selected.
    var utm: String? = nil
    var coordinateDisplayFormat: CoordinateDisplayFormat = .mgrs
    /// True while connected to a Unit Sync room. Shows a blue indicator.
    var syncConnected: Bool = false
    /// Basemap status shown where the old Live Location/Map Centre label was.
    /// "Online basemap" (red) when pulling internet tiles, "Offline basemap"
    /// (green) when an imported pack/PDF is active, nil when neither.
    var basemapLabel: String? = nil
    var basemapColor: Color = .clear
    /// Grid-magnetic angle for compass work, raw degrees (+E / -W). Shown
    /// bottom-right in the Compass units setting; tapping it flips that same
    /// setting. nil hides it.
    var gridMagneticDegrees: Double? = nil
    var bearingUnit: BearingUnit = .mils
    var onToggleBearingUnit: (() -> Void)? = nil
    /// Straight-line distance from the latest user fix to the map crosshair.
    /// nil hides the readout while no location fix is available.
    var distanceFromUser: CLLocationDistance? = nil
    let elevation: CLLocationDistance?
    /// True when elevation is approximate (offline cache). Shown with
    /// leading "~". Defaults false (fresh/live reading).
    var elevationIsApproximate: Bool = false
    var elevationUnit: ElevationUnit = .metres
    /// Tap on the elevation. nil leaves it as plain text.
    var onToggleElevationUnit: (() -> Void)? = nil
    /// Crosshair coordinate currently displayed. Used for
    /// the long-press "drop pin" action.
    var coordinate: CLLocationCoordinate2D? = nil
    var onDropPin: ((CLLocationCoordinate2D, String) -> Void)? = nil
    /// Calibrating (s7.8): .notGeoreferenced swaps the coordinate for a warning
    /// (the placement is a guess), .preview tags an unsaved fit.
    var calibrationReadout: CalibrationHeaderReadout? = nil
    /// Tap on the format chip (bottom-left). nil hides the chip. The caller
    /// owns the setting, same as every other opsec value
    var onCycleFormat: (() -> Void)? = nil

    private static let rowOverlap: CGFloat = 12
    private static let statusOverlap: CGFloat = 7

    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var showCopiedToast: Bool = false

    private var notGeoreferenced: Bool { calibrationReadout == .notGeoreferenced }

    var body: some View {
        VStack(spacing: 0) {
            if notGeoreferenced {
                Text(Messages.calibrationNotGeoreferenced())
                    .font(.system(.title3, design: .monospaced).weight(.heavy))
                    .foregroundStyle(Color(red: 1, green: 0.65, blue: 0.18))
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
                    .accessibilityIdentifier("header.notGeoreferenced")
            } else {
                HStack(spacing: 6) {
                    coordinateText
                    if calibrationReadout == .preview(showTag: true) {
                        Text(Messages.calibrationPreviewTag())
                            .font(.caption2.weight(.heavy))
                            .foregroundStyle(.black)
                            .padding(.horizontal, 5).padding(.vertical, 2)
                            .background(Color(red: 1, green: 0.65, blue: 0.18), in: RoundedRectangle(cornerRadius: 4))
                            .accessibilityIdentifier("header.previewTag")
                    }
                }
            }
            if !notGeoreferenced {
                controls
                    // both rows keep their 44 pt touch height, they just share the empty
                    // strip between the big coordinate and the chips.
                    // big type fills that strip, so no overlap there
                    .padding(.top, typeSize.isAccessibilitySize ? 0 : -Self.rowOverlap)
                if typeSize.isAccessibilitySize {
                    VStack(spacing: 2) {
                        distanceText
                        elevationControl
                    }
                    .buttonStyle(.plain)
                    .lineLimit(1)
                    .minimumScaleFactor(0.65)
                    .dynamicTypeSize(...DynamicTypeSize.accessibility2)
                }
            }
            if basemapLabel != nil || syncConnected || showsDistanceInStatusRow {
                statusRow
                    // same trick under the chips. it only reads, so taps go through to them
                    .padding(.top, notGeoreferenced || typeSize.isAccessibilitySize ? 0 : -Self.statusOverlap)
                    .allowsHitTesting(false)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 5)
        .background(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .fill(.black.opacity(0.78))
        )
        .overlay(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .stroke(.white.opacity(0.08), lineWidth: 1)
        )
        .overlay(alignment: .top) {
            if showCopiedToast {
                Text(L10n.text("%1$@ copied", resolvedCoordinate.format.shortLabel))
                    .font(.caption2.weight(.semibold))
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                    .background(.green.opacity(0.85), in: Capsule())
                    .foregroundStyle(.black)
                    .offset(y: -22)
                    .transition(.opacity)
            }
        }
    }

    private var coordinateText: some View {
        Text(resolvedCoordinate.text)
            .font(.system(.title, design: .monospaced).weight(.bold))
            .foregroundStyle(Color(red: 0.55, green: 0.95, blue: 0.55))
            .lineLimit(1)
            .minimumScaleFactor(0.4)
            .frame(maxWidth: .infinity, minHeight: 44)
            .contentShape(Rectangle())
            .onTapGesture(perform: copyCoordinate)
            .onLongPressGesture(minimumDuration: 0.4, perform: dropPin)
            .accessibilityLabel(L10n.text("%1$@ coordinate %2$@", resolvedCoordinate.format.shortLabel, resolvedCoordinate.text))
            .accessibilityHint(onDropPin == nil
                ? Messages.coordinateCopyOnly()
                : Messages.coordinateCopyHint(resolvedCoordinate.format.shortLabel))
            .accessibilityIdentifier("header.coordinate")
            .accessibilityAddTraits(.isButton)
            .accessibilityAction(.default) { copyCoordinate() }
            .accessibilityActions {
                if onDropPin != nil && coordinate != nil {
                    Button(Messages.fieldDropPin(), action: dropPin)
                }
            }
    }

    private func copyCoordinate() {
        guard !notGeoreferenced else { return }
        UIPasteboard.general.setItems(
            [[UTType.plainText.identifier: resolvedCoordinate.text]],
            options: [.expirationDate: Date().addingTimeInterval(120), .localOnly: true]
        )
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        withAnimation { showCopiedToast = true }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.4) {
            withAnimation { showCopiedToast = false }
        }
    }

    private func dropPin() {
        guard !notGeoreferenced, let coordinate, let onDropPin else { return }
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        onDropPin(coordinate, resolvedCoordinate.text)
    }

    // No parent copy gesture. Each control has its own hit area and VoiceOver action.
    private var controls: some View {
        HStack(spacing: 6) {
            if let onCycleFormat {
                Button {
                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                    onCycleFormat()
                } label: {
                    chip(coordinateDisplayFormat.shortLabel)
                }
                .accessibilityLabel(Messages.coordChipHint(coordinateDisplayFormat.shortLabel))
                .accessibilityIdentifier("header.formatChip")
            }
            if typeSize.isAccessibilitySize {
                Spacer(minLength: 0)
            } else {
                elevationControl
            }
            if let gridMagneticDegrees {
                let angle = GridMagnetic.label(degrees: gridMagneticDegrees, mils: bearingUnit == .mils)
                if let onToggleBearingUnit {
                    Button(action: onToggleBearingUnit) { chip(angle) }
                        .accessibilityLabel(Messages.fieldBearing(angle))
                        .accessibilityIdentifier("header.bearing")
                } else {
                    Text(angle).font(.caption2).foregroundStyle(.white)
                }
            }
        }
        .buttonStyle(.plain)
        .lineLimit(1)
        .minimumScaleFactor(0.6)
    }

    @ViewBuilder
    private var elevationControl: some View {
        if let onToggleElevationUnit {
            Button {
                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                onToggleElevationUnit()
            } label: {
                chip(elevationText)
            }
            .frame(maxWidth: .infinity)
            .accessibilityHint(elevationUnit == .metres ? Messages.elevationShowFeet() : Messages.elevationShowMetres())
            .accessibilityIdentifier("header.elevation")
        } else {
            Text(elevationText)
                .font(.caption2.weight(.semibold).monospacedDigit())
                .foregroundStyle(Color.white.opacity(0.88))
                .frame(maxWidth: .infinity)
        }
    }

    /// Down in the status row so it doesn't push the elevation out of line with
    /// the other chips. Big type gets its own line for it, that row has no room.
    private var showsDistanceInStatusRow: Bool {
        distanceFromUser != nil && !notGeoreferenced && !typeSize.isAccessibilitySize
    }

    @ViewBuilder
    private var distanceText: some View {
        if let distanceFromUser {
            Text(L10n.text("FROM ME %1$@", MeasureFormat.distance(distanceFromUser)))
                .font(.caption2.weight(.semibold).monospacedDigit())
                .foregroundStyle(Color.white.opacity(0.88))
        }
    }

    private func pillText(_ title: String) -> some View {
        Text(title)
            .font(.system(.caption, design: .monospaced).weight(.semibold))
            .dynamicTypeSize(...DynamicTypeSize.accessibility1)
            .foregroundStyle(.white)
            .padding(.horizontal, 8).padding(.vertical, 5)
            .background(.white.opacity(0.13), in: Capsule())
    }

    private func chip(_ title: String) -> some View {
        pillText(title)
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
    }

    private var statusRow: some View {
        HStack(spacing: 6) {
            if let basemapLabel {
                Text(basemapLabel).foregroundStyle(basemapColor)
            }
            Spacer(minLength: 0)
            if showsDistanceInStatusRow {
                distanceText
                if syncConnected { Spacer(minLength: 0) }
            }
            if syncConnected {
                Label(L10n.text("Unit Sync"), systemImage: "antenna.radiowaves.left.and.right")
                    .foregroundStyle(Color(red: 0.41, green: 0.73, blue: 1))
            }
        }
        .font(.caption.weight(.semibold))
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .lineLimit(1)
        .minimumScaleFactor(0.65)
    }

    private var resolvedCoordinate: CoordinateDisplayFormat.Resolved {
        coordinateDisplayFormat.resolve(mgrs: mgrs, wgs84: wgs84, utm: utm)
    }

    private var elevationText: String {
        // no reading still shows the unit, so a tap visibly does something
        guard let e = elevation else { return L10n.text("ELEV %1$@", "— " + elevationUnit.symbol) }
        let mark = elevationIsApproximate ? "~" : ""
        return L10n.text("ELEV %1$@", mark + elevationUnit.label(metres: e))
    }
}

/// What the header shows while calibrating (s7.8)
enum CalibrationHeaderReadout: Equatable {
    case notGeoreferenced
    case preview(showTag: Bool)
}

#Preview {
    MGRSHeaderView(
        mgrs: "10SEG 51117 80976",
        wgs84: "37.77470° N, 122.41956° W",
        utm: "10N 551117mE 4180976mN",
        gridMagneticDegrees: 13.4,
        distanceFromUser: 1_275,
        elevation: 1856
    )
    .padding()
    .background(Color.gray)
}

/// Bottom edge of the header, and of the REC pill when its showing, in global coordinates.
/// The notices hang below this. They used to sit at a fixed offset from the top, which was
/// fine until the header rows grew to proper touch height and the pill ended up on top of them.
struct HUDHeaderBottomKey: PreferenceKey {
    static var defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = max(value, nextValue())
    }
}

extension View {
    func reportsHeaderBottom() -> some View {
        background(GeometryReader { geo in
            Color.clear.preference(key: HUDHeaderBottomKey.self, value: geo.frame(in: .global).maxY)
        })
        .hudObstacle()
    }
}
