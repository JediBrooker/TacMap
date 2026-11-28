import UIKit
import CoreLocation

/// Turns the recorder's points into what actually gets stroked: screen-space
/// runs, thinned so we never push more vertices than the screen can show.
/// Pure so the tests can hit it without a view. Android has the same thing in
/// TrackTrailGeometry.kt, keep the two in step.
///
/// The per-frame path is worldPoints once per fix (the only trig), then
/// project per camera frame, which is just scale + rotate + offset into a
/// reused buffer, then thin.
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
        thin(coords.map(project), viewport: viewport, minSpacing: minSpacing, margin: margin)
    }

    /// Zoom 0 Web Mercator world point per coordinate. Once per track change,
    /// not per frame. A junk coordinate becomes NaN so thin() breaks the run there.
    static func worldPoints(_ coords: [CLLocationCoordinate2D]) -> [CGPoint] {
        coords.map { c in
            guard c.latitude.isFinite, c.longitude.isFinite else {
                return CGPoint(x: CGFloat.nan, y: CGFloat.nan)
            }
            return WebMercator.worldPoint(c, zoom: 0)
        }
    }

    /// Zoom 0 world points -> screen points for `camera`, into `out` (resized
    /// to match). Same maths as MapCamera.screenPoint with the centre, scale and
    /// sin/cos done once instead of per point.
    static func project(world: [CGPoint], camera: MapCamera, into out: inout [CGPoint]) {
        if out.count != world.count {
            out = [CGPoint](repeating: .zero, count: world.count)
        }
        let scale = pow(2, camera.zoom)
        let c = WebMercator.worldPoint(camera.center, zoom: 0)
        let cx = Double(c.x), cy = Double(c.y)
        let halfW = Double(camera.viewportSize.width) / 2
        let halfH = Double(camera.viewportSize.height) / 2
        // MapCamera rotates by -heading
        let r = -camera.headingDegrees * .pi / 180
        let cosR = camera.headingDegrees == 0 ? 1 : cos(r)
        let sinR = camera.headingDegrees == 0 ? 0 : sin(r)
        out.withUnsafeMutableBufferPointer { dst in
            world.withUnsafeBufferPointer { src in
                for i in 0..<src.count {
                    let dx = (Double(src[i].x) - cx) * scale
                    let dy = (Double(src[i].y) - cy) * scale
                    dst[i] = CGPoint(x: halfW + dx * cosR - dy * sinR,
                                     y: halfH + dx * sinR + dy * cosR)
                }
            }
        }
    }

    /// Thin already-projected screen points into runs, see screenRuns.
    static func thin(_ screen: [CGPoint],
                     viewport: CGRect,
                     minSpacing: CGFloat = minSpacing,
                     margin: CGFloat = viewportMargin) -> [[CGPoint]] {
        guard screen.count >= 2 else { return [] }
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

        let lastIndex = screen.count - 1
        for (i, p) in screen.enumerated() {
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

    /// Live camera from the host. The fast path projects off this directly
    /// instead of calling a closure per point.
    var camera: (() -> MapCamera?)?

    static let coreColor = UIColor(red: 1.0, green: 0.32, blue: 0.82, alpha: 1)   // #FF52D1
    static let haloColor = UIColor.white.withAlphaComponent(0.9)
    static let casingColor = UIColor.black.withAlphaComponent(0.5)
    static let coreWidth: CGFloat = 4
    static let haloWidth: CGFloat = 7
    static let casingWidth: CGFloat = 9.5

    private var world: [CGPoint] = []
    private var screen: [CGPoint] = []
    private var isShown = false
    /// Set when we skipped a redraw while the app wasn't active, so coming
    /// back redraws once instead of the trail showing a stale frame.
    private var needsReproject = false
    private var activeObserver: NSObjectProtocol?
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
        activeObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main
        ) { [weak self] _ in
            guard let self, self.needsReproject else { return }
            self.reproject()
        }
    }

    deinit {
        if let activeObserver { NotificationCenter.default.removeObserver(activeObserver) }
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { nil }

    func update(points: [TrackPoint], visible: Bool) {
        world = TrackTrailGeometry.worldPoints(points.map(\.coordinate))
        isShown = visible
        reproject()
    }

    func reproject() {
        guard isShown, world.count >= 2, let camera = camera?() else {
            needsReproject = false
            casing.path = nil
            halo.path = nil
            core.path = nil
            return
        }
        // background recording keeps feeding fixes and the lock cover sits on
        // top anyway, no point building paths nobody can see
        guard UIApplication.shared.applicationState == .active else {
            needsReproject = true
            return
        }
        needsReproject = false
        TrackTrailGeometry.project(world: world, camera: camera, into: &screen)
        let runs = TrackTrailGeometry.thin(screen, viewport: bounds)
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
