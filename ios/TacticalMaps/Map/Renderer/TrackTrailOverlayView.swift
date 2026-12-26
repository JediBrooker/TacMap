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

    static func worldPoint(_ c: CLLocationCoordinate2D) -> CGPoint {
        guard c.latitude.isFinite, c.longitude.isFinite else {
            return CGPoint(x: CGFloat.nan, y: CGFloat.nan)
        }
        return WebMercator.worldPoint(c, zoom: 0)
    }

    static func worldPoints(_ coords: [CLLocationCoordinate2D]) -> [CGPoint] {
        coords.map(worldPoint)
    }

    /// Zoom 0 world points -> screen points for `camera`, into `out` (resized
    /// to match). Same maths as MapCamera.screenPoint with the centre, scale and
    /// sin/cos done once instead of per point.
    static func project(world: [CGPoint], camera: MapCamera, into out: inout [CGPoint], from start: Int = 0) {
        if out.count < world.count {
            out.append(contentsOf: repeatElement(.zero, count: world.count - out.count))
        } else if out.count > world.count {
            out.removeLast(out.count - world.count)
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
                for i in start..<src.count {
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
        var runs: [[CGPoint]] = []
        var run: [CGPoint] = []
        func draw(_ a: CGPoint, _ b: CGPoint, _ newRun: Bool) {
            if newRun {
                if !run.isEmpty { runs.append(run) }
                run = [a]
            }
            run.append(b)
        }
        var thinner = Thinner(bounds: viewport.insetBy(dx: -margin, dy: -margin),
                              minSquared: minSpacing * minSpacing)
        for point in screen { thinner.accept(point, draw: draw) }
        thinner.finish(draw: draw)
        if !run.isEmpty { runs.append(run) }
        return runs
    }

    /// Keep just enough state to continue a run when another fix arrives.
    /// The final short segment is provisional until the next point arrives.
    struct Thinner {
        let bounds: CGRect
        var minSquared = minSpacing * minSpacing
        var anchor: CGPoint?
        var previous: CGPoint?
        var startsRun = true
        typealias Draw = (CGPoint, CGPoint, Bool) -> Void

        mutating func accept(_ point: CGPoint, draw: Draw) {
            let valid = point.x.isFinite && point.y.isFinite
            guard valid, let previous, let anchor,
                  segmentMayCross(previous, point, bounds) else {
                finish(draw: draw)
                self.previous = valid ? point : nil
                self.anchor = self.previous
                startsRun = true
                return
            }
            let dx = point.x - anchor.x, dy = point.y - anchor.y
            if dx * dx + dy * dy >= minSquared {
                draw(anchor, point, startsRun)
                self.anchor = point
                startsRun = false
            }
            self.previous = point
        }

        func finish(draw: Draw) {
            if let anchor, let previous, anchor != previous {
                draw(anchor, previous, startsRun)
            }
        }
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

/// A reset changes the whole outing. A camera or viewport change invalidates
/// screen coordinates and clipping, but never the expensive Mercator points.
struct TrackTrailProjection {
    private var world: [CGPoint] = []
    private var screen: [CGPoint] = []
    private var camera: MapCamera?
    private var viewport = CGRect.null
    private var thinner = TrackTrailGeometry.Thinner(bounds: .null)
    private var committed = CGMutablePath()
    private(set) var path: CGPath = CGMutablePath()

    var hasTrail: Bool { world.count >= 2 }

    mutating func replace(with points: [TrackPoint]) {
        self = TrackTrailProjection()
        append(points)
    }

    mutating func append(_ points: [TrackPoint]) {
        for point in points {
            world.append(TrackTrailGeometry.worldPoint(point.coordinate))
        }
    }

    /// Returns the number of screen coordinates that needed updating.
    @discardableResult
    mutating func update(camera: MapCamera, viewport: CGRect) -> Int {
        let reset = self.camera != camera || self.viewport != viewport
        let start = reset ? 0 : screen.count
        guard reset || start < world.count else { return 0 }
        if reset {
            self.camera = camera
            self.viewport = viewport
            let margin = TrackTrailGeometry.viewportMargin
            thinner = TrackTrailGeometry.Thinner(bounds: viewport.insetBy(dx: -margin, dy: -margin))
            committed = CGMutablePath()
        }
        TrackTrailGeometry.project(world: world, camera: camera, into: &screen, from: start)
        let line = committed
        for point in screen[start...] {
            thinner.accept(point) { a, b, newRun in
                if newRun { line.move(to: a) }
                line.addLine(to: b)
            }
        }
        // A thinned final fix still reaches the blue dot. Drawing this short
        // tail on a copy avoids accumulating all provisional vertices.
        var display: CGPath?
        thinner.finish { a, b, newRun in
            guard let copy = line.mutableCopy() else { return }
            if newRun { copy.move(to: a) }
            copy.addLine(to: b)
            display = copy
        }
        // Never mutate a path retained by an earlier Core Animation frame.
        path = display ?? line.copy() ?? line
        return world.count - start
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

    private var projection = TrackTrailProjection()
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
        projection.replace(with: points)
        setVisible(visible)
    }

    func append(_ points: [TrackPoint]) {
        projection.append(points)
        reproject()
    }

    func setVisible(_ visible: Bool) {
        isShown = visible
        reproject()
    }

    func reproject() {
        guard isShown, projection.hasTrail, let camera = camera?() else {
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
        projection.update(camera: camera, viewport: bounds)
        let path = projection.path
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
