import UIKit
import CoreLocation

/// Turns the recorder's points into what actually gets stroked: screen-space
/// runs, thinned so we never push more vertices than the screen can show.
/// Pure so the tests can hit it without a view. Android has the same thing in
/// TrackTrailGeometry.kt, keep the two in step.
enum TrackTrailGeometry {
    /// Kept points have to be at least this far apart on screen. 1.5pt is under
    /// the line width so you can't see the thinning, but a 20k point patrol
    /// zoomed out collapses to a few hundred vertices.
    static let minSpacing: CGFloat = 1.5
    /// How far past the viewport edge a segment still counts as on screen.
    /// Just has to cover the stroke so a line doesn't pop at the edge.
    static let viewportMargin: CGFloat = 16

    /// Project and thin `coords` into polyline runs. A run breaks wherever a
    /// whole segment sits off screen (or a point won't project), so zoomed in on
    /// a long track we only build the bit you can see. Runs with fewer than two
    /// points get dropped, nothing to stroke there. The newest point is always
    /// kept so the trail runs right up to the you-are-here dot.
    static func screenRuns(_ coords: [CLLocationCoordinate2D],
                           viewport: CGRect,
                           minSpacing: CGFloat = minSpacing,
                           margin: CGFloat = viewportMargin,
                           project: (CLLocationCoordinate2D) -> CGPoint) -> [[CGPoint]] {
        guard coords.count >= 2 else { return [] }
        let bounds = viewport.insetBy(dx: -margin, dy: -margin)
        let minSq = minSpacing * minSpacing
        var runs: [[CGPoint]] = []
        var current: [CGPoint] = []
        var prev: CGPoint?
        var prevKept = false

        func flush() {
            // close the run on the last real point even if thinning skipped it
            if let p = prev, !prevKept { current.append(p) }
            if current.count >= 2 { runs.append(current) }
            current = []
        }

        let lastIndex = coords.count - 1
        for (i, coord) in coords.enumerated() {
            let p = project(coord)
            guard p.x.isFinite, p.y.isFinite else {
                flush()
                prev = nil
                continue
            }
            guard let from = prev else {
                current = [p]
                prev = p
                prevKept = true
                continue
            }
            if !segmentMayCross(from, p, bounds) {
                flush()
                current = [p]
                prev = p
                prevKept = true
                continue
            }
            let tail = current.last ?? from
            let dx = p.x - tail.x, dy = p.y - tail.y
            if dx * dx + dy * dy >= minSq || i == lastIndex {
                current.append(p)
                prevKept = true
            } else {
                prevKept = false
            }
            prev = p
        }
        flush()
        return runs
    }

    /// Cheap bbox reject. Can say yes for a segment that just misses a corner,
    /// that's fine, CG clips it. Never says no for one that's really visible.
    static func segmentMayCross(_ a: CGPoint, _ b: CGPoint, _ rect: CGRect) -> Bool {
        !(max(a.x, b.x) < rect.minX || min(a.x, b.x) > rect.maxX
          || max(a.y, b.y) < rect.minY || min(a.y, b.y) > rect.maxY)
    }

    static func path(for runs: [[CGPoint]]) -> CGPath {
        let path = CGMutablePath()
        for run in runs {
            guard let first = run.first else { continue }
            path.move(to: first)
            for p in run.dropFirst() { path.addLine(to: p) }
        }
        return path
    }
}

/// The recorded GPS track as a breadcrumb line. Shows the live recording and
/// then the finished track until it's discarded or a new one starts, which is
/// just whatever TrackRecorder.points holds. Read-only on those points, nothing
/// here touches disk.
///
/// Pink-magenta core on a white halo with a thin dark casing, the usual GPS-track
/// look. Halo carries it on dark satellite imagery, casing + core on pale topo.
/// Night mode squashes everything to red luminance, so the three need different
/// brightnesses: dark edge, bright halo, mid-bright core. The first try had a
/// deep magenta core that went the same red as satellite imagery at night, hence
/// the lighter pink and the casing.
final class TrackTrailOverlayView: UIView {

    var project: ((CLLocationCoordinate2D) -> CGPoint)?

    static let coreColor = UIColor(red: 1.0, green: 0.32, blue: 0.82, alpha: 1)   // #FF52D1
    static let haloColor = UIColor.white.withAlphaComponent(0.9)
    static let casingColor = UIColor.black.withAlphaComponent(0.5)
    static let coreWidth: CGFloat = 4
    static let haloWidth: CGFloat = 7
    static let casingWidth: CGFloat = 9.5

    private var coords: [CLLocationCoordinate2D] = []
    private var isShown = false
    private let casing = CAShapeLayer()
    private let halo = CAShapeLayer()
    private let core = CAShapeLayer()

    init() {
        super.init(frame: .zero)
        backgroundColor = .clear
        isOpaque = false
        isUserInteractionEnabled = false
        autoresizingMask = [.flexibleWidth, .flexibleHeight]
        for (shape, color, width) in [(casing, Self.casingColor, Self.casingWidth),
                                      (halo, Self.haloColor, Self.haloWidth),
                                      (core, Self.coreColor, Self.coreWidth)] {
            shape.fillColor = nil
            shape.strokeColor = color.cgColor
            shape.lineWidth = width
            shape.lineCap = .round
            shape.lineJoin = .round
            // no implicit animations, the path changes every camera frame
            shape.actions = ["path": NSNull(), "hidden": NSNull()]
            layer.addSublayer(shape)
        }
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { nil }

    func update(points: [TrackPoint], visible: Bool) {
        coords = points.map(\.coordinate)
        isShown = visible
        reproject()
    }

    func reproject() {
        guard isShown, coords.count >= 2, let project else {
            casing.path = nil
            halo.path = nil
            core.path = nil
            return
        }
        let runs = TrackTrailGeometry.screenRuns(coords, viewport: bounds, project: project)
        let path = TrackTrailGeometry.path(for: runs)
        casing.path = path
        halo.path = path
        core.path = path
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        casing.frame = bounds
        halo.frame = bounds
        core.frame = bounds
        reproject()
    }
}
