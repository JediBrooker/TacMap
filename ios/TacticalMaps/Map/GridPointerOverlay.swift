import SwiftUI
import UIKit

/// Arrows to the next 1 km grid lines when they're off screen. Lives above the
/// crosshair (its hairlines run edge to edge, right through where these go) and
/// below the buttons, which it keeps clear of.
struct GridPointerOverlay: UIViewRepresentable {
    let mapVM: MapViewModel
    /// frames of the on-screen controls, global
    let obstacles: [CGRect]
    let safeArea: EdgeInsets
    /// distances follow the app language
    @ObservedObject private var appLanguage = AppLanguage.shared

    func makeUIView(context: Context) -> GridPointerView {
        let view = GridPointerView()
        view.camera = { [weak mapVM] in mapVM?.liveCamera?() }
        mapVM.gridPointerView = view
        return view
    }

    func updateUIView(_ view: GridPointerView, context: Context) {
        view.obstacles = obstacles
        view.insets = .init(top: Double(safeArea.top), left: Double(safeArea.leading),
                            bottom: Double(safeArea.bottom), right: Double(safeArea.trailing))
        view.reproject(force: true)
    }
}

final class GridPointerView: UIView {
    var camera: (() -> MapCamera?)?
    var obstacles: [CGRect] = []
    var insets = MGRSGridRenderer.PointerInsets()
    private(set) var pointers: [MGRSGridRenderer.Pointer] = []

    // quieter than the grid's own numbers on purpose, this is a hint you look
    // for, not something that should catch your eye
    private static let numberFont = UIFont.systemFont(ofSize: 12, weight: .semibold)
    private static let distanceFont = UIFont.systemFont(ofSize: 10, weight: .medium)
    private static let arrowSize: CGFloat = 8
    private static let gap: CGFloat = 3
    private static let haloDp: CGFloat = 1.25
    private static let opacity: CGFloat = 0.65

    init() {
        super.init(frame: .zero)
        backgroundColor = .clear
        isOpaque = false
        isUserInteractionEnabled = false
        alpha = Self.opacity
        contentMode = .redraw
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { nil }

    /// Called on every camera change. Most of the time there's nothing to point
    /// at, then it doesn't cost a redraw.
    func reproject(force: Bool = false) {
        let next = camera?().map { MGRSGridRenderer.pointers(camera: $0) } ?? []
        guard force || next != pointers else { return }
        let hadAny = !pointers.isEmpty
        pointers = next
        if hadAny || !next.isEmpty { setNeedsDisplay() }
    }

    override func draw(_ rect: CGRect) {
        guard !pointers.isEmpty, let ctx = UIGraphicsGetCurrentContext() else { return }
        let blocked = obstacles.map { convert($0, from: nil) }
        for p in pointers { draw(p, blocked: blocked, in: ctx) }
    }

    private func draw(_ p: MGRSGridRenderer.Pointer, blocked: [CGRect], in ctx: CGContext) {
        let number = p.text as NSString
        let distance = DisplayFormat.distance(Double(p.distanceMetres)) as NSString
        let ns = number.size(withAttributes: [.font: Self.numberFont])
        let ds = distance.size(withAttributes: [.font: Self.distanceFont])
        let rowWidth = Self.arrowSize + Self.gap + ns.width
        let box = CGSize(width: max(rowWidth, ds.width), height: ns.height + ds.height)
        guard let c = MGRSGridRenderer.pointerCentre(dx: p.dx, dy: p.dy, box: box, viewport: bounds.size,
                                                     insets: insets, obstacles: blocked) else { return }

        // arrow on the outside: right of the number when it points right
        let arrowRight = p.dx > 0.5
        let rowX = c.x - rowWidth / 2, top = c.y - box.height / 2
        let arrowX = arrowRight ? rowX + ns.width + Self.gap : rowX
        let numberX = arrowRight ? rowX : rowX + Self.arrowSize + Self.gap
        drawArrow(at: CGPoint(x: arrowX + Self.arrowSize / 2, y: top + ns.height / 2), dx: p.dx, dy: p.dy, in: ctx)
        outlined(number, at: CGPoint(x: numberX, y: top), font: Self.numberFont, in: ctx)
        outlined(distance, at: CGPoint(x: c.x - ds.width / 2, y: top + ns.height), font: Self.distanceFont, in: ctx)
    }

    private func drawArrow(at c: CGPoint, dx: Double, dy: Double, in ctx: CGContext) {
        let r = Self.arrowSize / 2
        ctx.saveGState()
        ctx.translateBy(x: c.x, y: c.y)
        ctx.rotate(by: atan2(dx, -dy))
        // notched on purpose. a plain triangle is near enough equilateral, and
        // turned 60 degrees it looks like it points the other way
        let path = CGMutablePath()
        path.addLines(between: [CGPoint(x: 0, y: -r), CGPoint(x: r * 0.8, y: r),
                                CGPoint(x: 0, y: r * 0.45), CGPoint(x: -r * 0.8, y: r)])
        path.closeSubpath()
        ctx.setLineJoin(.round)
        ctx.setLineWidth(2 * Self.haloDp)
        ctx.setStrokeColor(UIColor.white.cgColor)
        ctx.addPath(path)
        ctx.strokePath()
        ctx.setFillColor(MGRSGridRenderer.labelTextColor.cgColor)
        ctx.addPath(path)
        ctx.fillPath()
        ctx.restoreGState()
    }

    private func outlined(_ text: NSString, at p: CGPoint, font: UIFont, in ctx: CGContext) {
        ctx.setLineJoin(.round)
        text.draw(at: p, withAttributes: MGRSGridRenderer.haloAttributes(font, dp: Self.haloDp))
        text.draw(at: p, withAttributes: [.font: font, .foregroundColor: MGRSGridRenderer.labelTextColor])
    }
}

/// Frames of the controls sitting on the map, for the pointers to keep clear of.
struct HUDObstacleKey: PreferenceKey {
    static var defaultValue: [CGRect] = []
    static func reduce(value: inout [CGRect], nextValue: () -> [CGRect]) { value += nextValue() }
}

extension View {
    func hudObstacle() -> some View {
        background(GeometryReader { geo in
            Color.clear.preference(key: HUDObstacleKey.self, value: [geo.frame(in: .global)])
        })
    }
}
