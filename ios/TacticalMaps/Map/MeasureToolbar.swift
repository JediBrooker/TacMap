import SwiftUI

/// Bottom HUD for the measure tool. Shows running distance,
/// last-segment bearing (mils or degrees), area (3+ pts), undo + done.
struct MeasureToolbar: View {
    @ObservedObject private var appLanguage = AppLanguage.shared
    @ObservedObject var session: MeasureSession
    var bearingUnit: BearingUnit = .mils
    /// Opens the elevation profile for the measured line.
    var onProfile: (() -> Void)? = nil

    private var bearingText: String? {
        switch bearingUnit {
        case .mils:
            guard let mils = session.lastBearingMils else { return nil }
            return L10n.text("%1$@ mils", String(format: "%04d", mils))
        case .degrees:
            guard let degrees = session.lastBearingDegrees else { return nil }
            return MapHeading.degreesString(for: degrees)
        }
    }

    var body: some View {
        if session.isActive {
            HStack(spacing: 8) {
                Image(systemName: "ruler")
                    .font(.caption.weight(.bold))
                    .foregroundStyle(.black)
                    .frame(width: 30, height: 30)
                    .background(Color(red: 1, green: 0.65, blue: 0.18), in: Circle())

                VStack(alignment: .leading, spacing: 1) {
                    Text(MeasureFormat.distance(session.totalDistanceMeters))
                        .font(.subheadline.weight(.bold).monospacedDigit())
                        .foregroundStyle(.white)
                    HStack(spacing: 6) {
                        if let bearing = bearingText {
                            Text(bearing)
                                .font(.caption2.monospacedDigit())
                                .foregroundStyle(.white.opacity(0.8))
                        }
                        if let area = session.enclosedAreaSquareMeters {
                            Text("· \(MeasureFormat.area(area))")
                                .font(.caption2.monospacedDigit())
                                .foregroundStyle(.white.opacity(0.7))
                        }
                    }
                }

                Spacer(minLength: 0)

                if let onProfile {
                    Button(action: onProfile) {
                        Image(systemName: "chart.xyaxis.line")
                            .font(.subheadline.weight(.semibold))
                            .frame(width: 30, height: 30)
                            .background(.white.opacity(0.10), in: Circle())
                            .foregroundStyle(.white)
                    }
                    .buttonStyle(.plain)
                    .disabled(session.points.count < 2)
                    .opacity(session.points.count < 2 ? 0.4 : 1)
                    .accessibilityLabel(Messages.profileTitle())
                    .accessibilityIdentifier("measure.profile")
                }

                // Undo (last vertex)
                Button {
                    session.undo()
                } label: {
                    Image(systemName: "arrow.uturn.backward")
                        .font(.subheadline.weight(.semibold))
                        .frame(width: 30, height: 30)
                        .background(.white.opacity(0.10), in: Circle())
                        .foregroundStyle(.white)
                }
                .buttonStyle(.plain)
                .disabled(session.points.isEmpty)
                .opacity(session.points.isEmpty ? 0.4 : 1)

                Button(L10n.text("Done")) { session.cancel() }
                    .font(.subheadline.weight(.bold))
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)
                    .foregroundStyle(.black)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 7)
                    .background(Capsule().fill(Color(red: 1, green: 0.65, blue: 0.18)))
                    .buttonStyle(.plain)
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 7)
            .background(.black.opacity(0.85), in: RoundedRectangle(cornerRadius: 18))
            .overlay(RoundedRectangle(cornerRadius: 18).stroke(.white.opacity(0.12)))
        }
    }
}
