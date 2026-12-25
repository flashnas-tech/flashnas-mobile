// SwiftUI / Core Graphics · bundle only selected clips and their drawings.
// Decode before presenting. Keep the result in the owning screen's state.
import Foundation
import CoreGraphics

final class FlashMotion {
    enum Invalid: Error { case data }
    let width: CGFloat, height: CGFloat, duration: TimeInterval, loops: Bool, poster: CGFloat
    private let roots: [Node]
    private typealias Keys = [String:[CGFloat]]
    private static let tokens = try! NSRegularExpression(pattern: #"[MLCZ]|-?\d+(?:\.\d+)?"#)
    private static let colors = CGColorSpace(name: CGColorSpace.sRGB)!

    private static func number(_ value: Any) throws -> CGFloat {
        guard let n = value as? NSNumber, n.doubleValue.isFinite else { throw Invalid.data }
        return CGFloat(n.doubleValue)
    }
    private static func array(_ value: Any) throws -> [Any] {
        guard let a = value as? [Any] else { throw Invalid.data }
        return a
    }
    private static func path(_ d: String) throws -> CGPath {
        let ns = d as NSString
        let items = tokens.matches(in: d, range: NSRange(location: 0, length: ns.length))
        var i = 0
        func take() throws -> String {
            guard i < items.count else { throw Invalid.data }
            defer { i += 1 }
            return ns.substring(with: items[i].range)
        }
        func point() throws -> CGPoint {
            guard let x = Double(try take()), let y = Double(try take()) else { throw Invalid.data }
            return CGPoint(x: x, y: y)
        }
        let out = CGMutablePath()
        while i < items.count {
            switch try take() {
            case "M": out.move(to: try point())
            case "L": out.addLine(to: try point())
            case "C":
                let a = try point(), b = try point(), c = try point()
                out.addCurve(to: c, control1: a, control2: b)
            case "Z": out.closeSubpath()
            default: throw Invalid.data
            }
        }
        return out
    }
    private static func color(_ v: Any, _ palette: FlightPalette?, gradient: Bool) throws -> CGColor {
        guard let raw = v as? String, raw.count == 6, UInt32(raw, radix: 16) != nil else { throw Invalid.data }
        let s = palette?.color(hex: raw, gradient: gradient) ?? raw
        guard let h = UInt32(s, radix: 16) else { throw Invalid.data }
        let rgb = [CGFloat((h >> 16) & 255)/255, CGFloat((h >> 8) & 255)/255, CGFloat(h & 255)/255, 1]
        guard let c = CGColor(colorSpace: colors, components: rgb) else { throw Invalid.data }
        return c
    }
    private enum Paint {
        case solid(CGColor)
        case ramp(CGGradient,CGPoint,CGPoint)
    }
    private enum Node {
        case mark(CGPath,Paint,CGFloat,CGFloat)
        case group([CGFloat],Keys,[Node])
    }
    private static func decode(_ a: [Any], _ who: String, _ tracks: [String:Keys], _ palette: FlightPalette?) throws -> Node {
        guard let name = a.first as? String else { throw Invalid.data }
        if name == "p" {
            guard a.count == 5, let d = a[1] as? String else { throw Invalid.data }
            let paint: Paint
            if let fill = a[2] as? [Any] {
                guard fill.count >= 6 else { throw Invalid.data }
                let stops = try fill.dropFirst(4).map { try color($0, palette, gradient: true) }
                guard let g = CGGradient(colorsSpace: colors, colors: stops as CFArray, locations: nil) else { throw Invalid.data }
                paint = .ramp(g,CGPoint(x: try number(fill[0]), y: try number(fill[1])),
                                CGPoint(x: try number(fill[2]), y: try number(fill[3])))
            } else { paint = .solid(try color(a[2], palette, gradient: false)) }
            return .mark(try path(d),paint,try number(a[3]),try number(a[4]))
        }
        guard a.count == 3 else { throw Invalid.data }
        let rest = try array(a[1]).map(number)
        guard rest.count == 6 else { throw Invalid.data }
        let kids = try array(a[2]).map { try decode(array($0),who,tracks,palette) }
        return .group(rest,tracks[who+"."+name] ?? [:],kids)
    }
    init(id: String, palette: FlightPalette? = nil, read: (String) throws -> Data) throws {
        let data = try read("clips/"+id+".json")
        guard let c = try JSONSerialization.jsonObject(with: data) as? [String:Any],
              let w = c["w"] as? NSNumber, let h = c["h"] as? NSNumber, let ms = c["ms"] as? NSNumber,
              let still = c["still"] as? NSNumber, let loop = c["loop"] as? Bool,
              let layers = c["layers"] as? [[Any]], let raw = c["tracks"] as? [String:[String:[NSNumber]]],
              w.doubleValue > 0, h.doubleValue > 0, ms.doubleValue > 0 else { throw Invalid.data }
        width = CGFloat(w.doubleValue); height = CGFloat(h.doubleValue)
        duration = ms.doubleValue / 1000; poster = CGFloat(still.doubleValue) / 1000; loops = loop
        let tracks = raw.mapValues { channels in channels.mapValues { $0.map { CGFloat($0.doubleValue) } } }
        for channels in tracks.values {
            for k in channels.values where k.count < 2 || !k.count.isMultiple(of: 2) { throw Invalid.data }
        }
        var drawings = [String:[Any]](), loaded = [Node]()
        for layer in layers {
            guard layer.count == 8, let name = layer[0] as? String, let key = layer[1] as? String else { throw Invalid.data }
            if drawings[name] == nil {
                drawings[name] = try Self.array(JSONSerialization.jsonObject(with: read("rigs/"+name+".json")))
            }
            guard let art = drawings[name] else { throw Invalid.data }
            loaded.append(.group(try layer.dropFirst(2).map(Self.number),tracks[key] ?? [:],[try Self.decode(art,key,tracks,palette)]))
        }
        roots = loaded
    }
    private func drawNode(_ n: Node, _ ctx: CGContext, _ t: CGFloat, _ alpha: CGFloat) {
        switch n {
        case let .group(b,k,children):
            func at(_ name: String, _ fallback: CGFloat = 0) -> CGFloat {
                guard let a = k[name] else { return fallback }
                if t <= a[0] { return a[1] }
                var i = 2
                while i < a.count {
                    if t <= a[i] {
                        let u = (t - a[i-2]) / (a[i] - a[i-2])
                        return a[i-1] + (a[i+1] - a[i-1]) * u * u * (3 - 2*u)
                    }
                    i += 2
                }
                return a[a.count-1]
            }
            let op = b[5]*at("o",1), s = at("s",1)
            let sx = b[3]*s*at("sx",1), sy = b[4]*s*at("sy",1)
            guard op > 0.0001, abs(sx) > 0.0001, abs(sy) > 0.0001 else { return }
            ctx.saveGState()
            ctx.translateBy(x: b[0]+at("x"), y: b[1]+at("y"))
            ctx.rotate(by: (b[2]+at("r")) * .pi/180)
            ctx.scaleBy(x: sx, y: sy)
            if op < 1 { ctx.setAlpha(op); ctx.beginTransparencyLayer(auxiliaryInfo: nil) }
            for child in children { drawNode(child,ctx,t,alpha) }
            if op < 1 { ctx.endTransparencyLayer() }
            ctx.restoreGState()
        case let .mark(path,paint,line,opacity):
            ctx.saveGState()
            ctx.addPath(path)
            ctx.setAlpha(opacity*alpha)
            if line > 0 { ctx.setLineWidth(line); ctx.setLineCap(.round); ctx.setLineJoin(.round) }
            switch paint {
            case let .solid(c):
                if line > 0 { ctx.setStrokeColor(c); ctx.strokePath() }
                else { ctx.setFillColor(c); ctx.fillPath(using: .evenOdd) }
            case let .ramp(g,a,b):
                if line > 0 { ctx.replacePathWithStrokedPath() }
                ctx.clip(using: .evenOdd)
                ctx.drawLinearGradient(g,start:a,end:b,options:[.drawsBeforeStartLocation,.drawsAfterEndLocation])
            }
            ctx.restoreGState()
        }
    }
    // Uses a top-left origin, e.g. SwiftUI Canvas, UIKit, or a flipped NSView.
    func draw(_ ctx: CGContext, in rect: CGRect, progress: CGFloat) {
        guard rect.width > 0, rect.height > 0 else { return }
        let scale = min(rect.width/width,rect.height/height)
        ctx.saveGState()
        ctx.translateBy(x: rect.midX-width*scale/2, y: rect.midY-height*scale/2)
        ctx.scaleBy(x: scale,y: scale)
        ctx.clip(to: CGRect(x:0,y:0,width:width,height:height))
        for root in roots { drawNode(root,ctx,min(1,max(0,progress))*1000,1) }
        ctx.restoreGState()
    }
}


/// The track and artwork always use the same time sample, including at a turn.
struct FlightFrame {
    let elapsed: TimeInterval
    let center: CGFloat
    let radius: CGFloat
    let end: CGFloat
    let inbound: Bool

    init(elapsed: TimeInterval, width: CGFloat, live: Bool, compact: Bool) {
        self.elapsed = max(0, elapsed)
        let cycle = (self.elapsed / 2.2).truncatingRemainder(dividingBy: 2)
        inbound = live && !compact && cycle >= 1
        let fraction = live ? CGFloat((1 - cos(.pi * cycle)) / 2) : 0.6
        radius = min(compact ? 10 : 18, width / 2)
        center = radius + max(0,width - 2*radius)*fraction
        end = max(0,min(width,center + (inbound ? 1 : -1)*width*0.24))
    }

    func draw(_ clip: FlashMotion, in graphics: CGContext, y: CGFloat) {
        graphics.saveGState()
        if inbound {
            graphics.translateBy(x:2*center,y:0)
            graphics.scaleBy(x:-1,y:1)
        }
        let progress = CGFloat((elapsed/clip.duration).truncatingRemainder(dividingBy:1))
        let side = radius * 2.8
        clip.draw(graphics, in:CGRect(x:center-side*0.545,y:y-side/2,width:side,height:side),progress:progress)
        graphics.restoreGState()
    }
}

import Foundation
import SwiftUI
import UIKit

import class MobileShared.BrandMotion
import class MobileShared.FlightPalette
import enum MobileShared.WaitScene

/// All translations keep the same two English phrases. Only About exposes a spoken label.
struct BrandSignature: View {
    var progress: Double? = nil
    var waiting = false
    private let motion = BrandMotion.shared

    var body: some View {
        let opening = progress != nil
        let ink = opening ? Color(red: 1, green: 249/255, blue: 236/255) : ProductPalette.muted
        let gold = Color(red: 1, green: 222/255, blue: 89/255)
        let first = Text(verbatim: motion.openingLead)
            .opacity(progress.map { motion.leadOpacity(progress: $0) } ?? 1)
        let second = (Text(verbatim: motion.openingAccent).foregroundColor(opening ? gold : ink)
            + Text(verbatim: motion.openingEnd))
            .opacity(progress.map { motion.finishOpacity(progress: $0) } ?? 1)
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 0) { first; Text(verbatim: " "); second }.fixedSize()
            VStack(spacing: 2) { first; second }.fixedSize(horizontal: false, vertical: true)
        }
        .font((waiting ? Font.footnote : opening ? Font.body : Font.subheadline).weight(.medium))
        .foregroundStyle(ink)
        .multilineTextAlignment(.center)
        .environment(\.layoutDirection, .leftToRight)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: motion.signature))
        .accessibilityHidden(opening || waiting)
    }
}

/// One clock for the vector and both phrases. Only visible time advances the playhead.
struct FlashMotionView: View {
    let clip: FlashMotion
    var signedOpening = false
    var onFinish: (() -> Void)? = nil
    @Environment(\.accessibilityReduceMotion) private var reduce
    @Environment(\.scenePhase) private var phase
    @State private var start: TimeInterval?
    @State private var elapsed: TimeInterval = 0
    @State private var ended = false

    var body: some View {
        let live = !reduce && phase == .active
        TimelineView(.animation(minimumInterval: 1.0/30, paused: !live || ended)) { _ in
            let now = ProcessInfo.processInfo.systemUptime
            let u = max(0, (elapsed + (now - (start ?? now))) / clip.duration)
            let progress = reduce ? clip.poster : ended ? 1 : CGFloat(clip.loops ? u.truncatingRemainder(dividingBy: 1) : min(1,u))
            VStack(spacing: signedOpening ? 6 : 0) {
                Canvas { context, size in
                    context.withCGContext { clip.draw($0,in:CGRect(origin:.zero,size:size),progress:progress) }
                }.aspectRatio(clip.width/clip.height, contentMode:.fit)
                if signedOpening {
                    BrandSignature(progress: Double(progress)).layoutPriority(1)
                }
            }
            .onChange(of: progress >= 1) { finished in
                guard finished, !clip.loops, !ended else { return }
                ended = true
                onFinish?()
            }
        }
        .accessibilityHidden(true)
        .onAppear { if live { start = ProcessInfo.processInfo.systemUptime } }
        .onChange(of: live) { active in
            let now = ProcessInfo.processInfo.systemUptime
            if active { start = now }
            else if let then = start { elapsed += now - then; start = nil }
        }
    }
}

private struct PlaneInk: Equatable, Sendable {
    let dark: Bool
    let monochrome: Bool
    var palette: FlightPalette { FlightPalette(dark: dark, monochrome: monochrome) }
}

private struct FlightAppearance: DynamicProperty {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityDifferentiateWithoutColor) private var differentiate
    @State private var grayscale = UIAccessibility.isGrayscaleEnabled
    func updateGrayscale() { grayscale = UIAccessibility.isGrayscaleEnabled }
    var ink: PlaneInk {
        PlaneInk(dark: scheme == .dark, monochrome: contrast == .increased || differentiate || grayscale)
    }
}

private struct FlightTask: Equatable {
    let live: Bool
    let ink: PlaneInk
}

private func readMotion(_ id: String, ink: PlaneInk? = nil) async -> FlashMotion? {
    guard let folder = Bundle.main.resourceURL?.appendingPathComponent("motion") else {return nil}
    let paper = id == BrandMotion.shared.original ? ink : nil
    return await Task.detached(priority:.userInitiated) {
        try? FlashMotion(id: id, palette: paper?.palette) { try Data(contentsOf:folder.appendingPathComponent($0)) }
    }.value
}

/// Owned by the submission screen. Rebuilding a stage label must not restart the flight.
struct FeedbackFlight {
    let id = UUID()
    let started = ProcessInfo.processInfo.systemUptime
    fileprivate var clip: FlashMotion?
    fileprivate var tint: PlaneInk?

    func ready(at now: TimeInterval, delayMillis: Int) -> Bool {
        clip != nil && now >= started + Double(delayMillis)/1000
    }
}

/// Draw a single non-interactive track. A short moving wake never implies a percentage.
private struct FlightProgress: View {
    var compact = false
    var delayMillis = Int(BrandMotion.shared.delayMillis)
    var feedback: Binding<FeedbackFlight?>? = nil
    private var appearance = FlightAppearance()
    @State private var tint: PlaneInk?
    @Environment(\.accessibilityReduceMotion) private var reduce
    @Environment(\.scenePhase) private var phase
    @Environment(\.layoutDirection) private var direction
    @State private var start = ProcessInfo.processInfo.systemUptime
    @State private var arrival: TimeInterval?
    @State private var clip: FlashMotion?
    var body: some View {
        let live = phase == .active && !reduce
        let paper = appearance.ink
        let ink: Color = paper.monochrome ? (paper.dark ? .white : .black) :
            (paper.dark ? Color(red:0.45,green:0.73,blue:1) : Color(red:0.035,green:0.365,blue:0.8))
        TimelineView(.animation(minimumInterval:1.0/30,paused:!live)) { _ in
            let now = ProcessInfo.processInfo.systemUptime
            let attempt = feedback?.wrappedValue
            let elapsed = now - (attempt?.started ?? start)
            let artwork = attempt?.clip ?? clip
            let ready = attempt?.ready(at:now,delayMillis:delayMillis) ?? (arrival != nil)
            Canvas { context, size in
                let width = size.width
                let y = size.height/2
                if direction == .rightToLeft {
                    context.translateBy(x:width,y:0)
                    context.scaleBy(x:-1,y:1)
                }
                let frame = FlightFrame(elapsed:elapsed,width:width,live:live,compact:compact)
                let center = frame.center, radius = frame.radius, end = frame.end
                let flying = live && artwork != nil && ready
                func segment(_ a: CGFloat, _ b: CGFloat, _ color: Color) {
                    func stroke(_ left: CGFloat, _ right: CGFloat) {
                        if right > left {
                            context.fill(Path(roundedRect: CGRect(x: left, y: y-1.5, width: right-left, height: 3),
                                              cornerRadius: 1.5), with: .color(color))
                        }
                    }
                    if flying {
                        stroke(a, min(b, center-radius))
                        stroke(max(a, center+radius), b)
                    } else { stroke(a, b) }
                }
                segment(0, width, ink.opacity(0.26))
                segment(min(end,center), max(end,center), ink)
                if flying, let artwork {
                    if attempt == nil, let arrival { context.opacity *= min(1,max(0,(now-arrival)/0.15)) }
                    context.withCGContext { frame.draw(artwork,in:$0,y:y) }
                } else {
                    context.fill(Path(ellipseIn:CGRect(x:center-4,y:y-4,width:8,height:8)),with:.color(ink))
                }
            }
        }
        .frame(height: compact ? 20 : 36)
        .clipped()
        .onReceive(NotificationCenter.default.publisher(for: UIAccessibility.grayscaleStatusDidChangeNotification)) { _ in
            appearance.updateGrayscale()
        }
        .task(id: FlightTask(live: live, ink: paper)) {
            guard live else {return}
            if let feedback {
                // Decode during the initial delay. Keep the previous artwork visible when the palette changes.
                guard var flight = feedback.wrappedValue, flight.clip == nil || flight.tint != paper,
                      let item = await readMotion(BrandMotion.shared.original, ink:paper),
                      !Task.isCancelled, feedback.wrappedValue?.id == flight.id else { return }
                flight.clip = item
                flight.tint = paper
                feedback.wrappedValue = flight
                return
            }
            if clip == nil {
                start = ProcessInfo.processInfo.systemUptime
                do {try await Task.sleep(for:.milliseconds(delayMillis))} catch {return}
            }
            if clip == nil || tint != paper {
                let item = await readMotion(BrandMotion.shared.original, ink: paper)
                guard !Task.isCancelled, let item else {return}
                clip = item
                tint = paper
            }
            if arrival == nil { arrival = ProcessInfo.processInfo.systemUptime }
        }
    }
}

/// Owns only the visible illustration. The caller owns the operation and native status.
struct DelayedWaitMark: View {
    let scene: WaitScene
    var feedback: Binding<FeedbackFlight?>? = nil
    var onVisibility: ((Bool) -> Void)? = nil
    @Environment(\.scenePhase) private var phase
    @State private var clip: FlashMotion?
    private var appearance = FlightAppearance()
    @State private var selected: String?
    @State private var tint: PlaneInk?
    private var side: CGFloat { CGFloat(scene.side) }
    private var flying: Bool { scene == .refresh || scene == .upgrade || scene == .feedback }

    var body: some View {
        Group {
            if ProductPalette.isFlashNAS {
                if flying { FlightProgress(feedback:feedback) }
                else {
                    ZStack {
                        if let clip, phase == .active {FlashMotionView(clip:clip)}
                        else if scene != .original {ProgressView()}
                    }.frame(width:side,height:side)
                }
            } else if scene != .original && scene != .refresh {ProgressView()}
        }
        .accessibilityHidden(true)
        .allowsHitTesting(false)
        .onChange(of: clip != nil && phase == .active) { onVisibility?($0) }
        .onDisappear { onVisibility?(false) }
        .onReceive(NotificationCenter.default.publisher(for: UIAccessibility.grayscaleStatusDidChangeNotification)) { _ in
            appearance.updateGrayscale()
        }
        .task(id: FlightTask(live: phase == .active, ink: appearance.ink)) {
            let motion = BrandMotion.shared
            let paper = appearance.ink
            guard ProductPalette.isFlashNAS, phase == .active, !flying,
                  clip == nil || (selected == motion.original && tint != paper) else {return}
            if clip == nil {
                do {try await Task.sleep(for:.milliseconds(Int(motion.delayMillis)))} catch {return}
            }
            let key = "flashnas.recoveryMotion"
            let index = Int32(clamping:UserDefaults.standard.integer(forKey:key))
            let id = selected ?? motion.clip(scene:scene,index:index)
            guard let item = await readMotion(id, ink: paper), !Task.isCancelled else {return}
            clip = item
            if scene == .recovery && selected == nil {UserDefaults.standard.set(Int(motion.next(index:index)),forKey:key)}
            selected = id
            tint = paper
        }
    }
}

/// The native control still owns the trigger threshold and VoiceOver action.
@MainActor final class PagePull: ObservableObject {
    @Published var fraction: CGFloat = 0
    @Published private(set) var handingOff = false
    private var pending = false
    func didRefresh() {
        handingOff = true
        pending = true
    }
    func endDrag(armed: Bool, control: UIRefreshControl?) {
        fraction = 0
        guard armed && !pending else {return}
        // UIKit can dispatch .refreshable after the pan recognizer's final event.
        handingOff=true
        Task { [weak self, weak control] in
            repeat {
                try? await Task.sleep(for:.milliseconds(32))
                guard let self, self.handingOff, !self.pending else {return}
            } while control?.isRefreshing == true
            self?.handingOff=false
        }
    }
    func finish() {
        pending=false
        handingOff=false
        fraction=0
    }
}

struct PageReadLine: View {
    let reading: Bool
    @ObservedObject var pull: PagePull
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var started: TimeInterval?
    @State private var stopped: TimeInterval?
    @State private var fromPull = false
    private var now: TimeInterval { ProcessInfo.processInfo.systemUptime }

    var body: some View {
        GeometryReader { proxy in
            if let started {
                TimelineView(.animation(minimumInterval: 1.0/60, paused: reduce && stopped == nil)) { _ in
                    let time = now
                    let alpha = stopped.map { max(0, 1 - (time - $0) / PageReadMotion.fade) } ?? 1
                    if let length = PageReadMotion.fraction(readTime:(stopped ?? time)-started,
                                                           fromPull:fromPull, reduced:reduce) {
                        line(width:proxy.size.width, fraction:length).opacity(alpha)
                    }
                }
            } else if pull.handingOff || pull.fraction > 0 {
                line(width:proxy.size.width, fraction:PageReadMotion.held * (pull.handingOff ? 1 : pull.fraction))
            }
        }
        .environment(\.layoutDirection, .leftToRight)
        .frame(height:2).allowsHitTesting(false).accessibilityHidden(true)
        .task(id:reading) {
            if reading {
                if started != nil && stopped == nil {return}
                stopped=nil
                fromPull=pull.handingOff
                let begin=now
                // Keep the held segment mounted while waiting for the actual read.
                started=fromPull ? begin : nil
                if !fromPull {
                    do {try await Task.sleep(for:.milliseconds(Int(PageReadMotion.delay * 1000)))} catch {return}
                    guard !Task.isCancelled else {return}
                    started=begin
                }
            } else {
                let end=now
                if pull.handingOff && started == nil {fromPull=true; started=end}
                pull.finish()
                guard started != nil else {return}
                if reduce {started=nil;stopped=nil;return}
                stopped=end
                do {try await Task.sleep(for:.milliseconds(Int(PageReadMotion.fade * 1000)))} catch {return}
                guard !Task.isCancelled else {return}
                started=nil; stopped=nil
            }
        }
        .onDisappear { started=nil; stopped=nil; pull.finish() }
    }
    private func line(width:CGFloat, fraction:CGFloat) -> some View {
        let box=PageReadMotion.segment(width:width,fraction:fraction)
        return Rectangle().fill(Color(red:9/255,green:93/255,blue:204/255))
            .frame(width:box.width,height:box.height)
    }
}

/// Installed inside this list's content, never on another scroll view or a global appearance proxy.
struct PagePullProbe: UIViewRepresentable {
    let pull: PagePull
    func makeUIView(context:Context) -> Probe { Probe() }
    func updateUIView(_ probe: Probe, context:Context) { probe.pull=pull; probe.connect() }
    static func dismantleUIView(_ probe: Probe, coordinator:Void) { probe.disconnect() }
    final class Probe: UIView {
        weak var pull: PagePull?
        weak var scroll: UIScrollView?
        weak var control: UIRefreshControl?
        private var previousTint: UIColor?
        override func didMoveToWindow() {
            super.didMoveToWindow()
            if window == nil {disconnect()} else {connect()}
        }
        override func layoutSubviews() {super.layoutSubviews();connect()}
        func connect() {
            guard window != nil else {return}
            var parent=superview
            while let view=parent {
                if let list=view as? UIScrollView {
                    if scroll !== list {
                        disconnect()
                        scroll=list
                        list.panGestureRecognizer.addTarget(self,action:#selector(pan(_:)))
                    }
                    hideSpinner(list.refreshControl)
                    return
                }
                parent=view.superview
            }
        }
        private func hideSpinner(_ current:UIRefreshControl?) {
            guard control !== current else {return}
            control?.tintColor=previousTint
            control=current; previousTint=current?.tintColor
            current?.tintColor = .clear
        }
        func disconnect() {
            hideSpinner(nil)
            scroll?.panGestureRecognizer.removeTarget(self,action:#selector(pan(_:)))
            scroll=nil
        }
        @objc private func pan(_ gesture:UIPanGestureRecognizer) {
            guard let scroll, let pull else {return}
            hideSpinner(scroll.refreshControl)
            let dragging = gesture.state == .changed || gesture.state == .began
            let distance = -scroll.contentOffset.y-scroll.adjustedContentInset.top
            guard dragging else {
                pull.endDrag(armed:gesture.state == .ended && (control?.isRefreshing == true || pull.fraction >= 1), control:control)
                return
            }
            let fraction = min(1,max(0,distance/max(1,control?.bounds.height ?? 60)))
            if pull.fraction != fraction {pull.fraction=fraction}
        }
    }
}

/// Reserve label space before the partner arrives. Never crowd out account or failure text.
struct RecoveryWait<Status: View>: View {
    let opening: Bool
    @ViewBuilder var status: () -> Status
    @State private var visible = false
    @State private var skipSignature = false

    var body: some View {
        VStack(spacing: 12) {
            if opening {
                Color.clear.frame(height: ProductPalette.isFlashNAS ? CGFloat(WaitScene.recovery.side) : 20)
            } else {
                DelayedWaitMark(scene: .recovery) { visible = $0 }
            }
            ViewThatFits(in: .vertical) {
                VStack(spacing: 12) {
                    status()
                    if ProductPalette.isFlashNAS && !skipSignature {
                        BrandSignature(waiting: true).opacity(visible ? 1 : 0)
                    }
                }.fixedSize(horizontal: false, vertical: true)
                VStack(spacing: 12, content: status)
            }
        }
        .padding(.horizontal, 16)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .onAppear { if opening { skipSignature = true } }
        .onChange(of: opening) { if $0 { skipSignature = true } }
    }
}

struct FirstOpenMark: View {
    let replay: Bool
    let done: () -> Void
    @Environment(\.accessibilityReduceMotion) private var reduce
    @Environment(\.scenePhase) private var phase
    @State private var clip: FlashMotion?
    @State private var run=0
    @State private var playback=0
    @State private var ended=false
    @State private var closing=false
    @State private var visible=false
    @State private var artwork=true

    @ViewBuilder private var actions: some View {
        if !reduce {
            Button {ended=false;run+=1} label: {
                Label("product.replay",systemImage:"arrow.counterclockwise")
                    .padding(.horizontal,18).frame(minHeight:44)
                    .background(.white.opacity(0.13),in:Capsule())
                    .contentShape(Rectangle())
            }
        }
        Button {closing=true} label: {
            Text("product.close").padding(.horizontal,10)
                .frame(minWidth:48,minHeight:44).contentShape(Rectangle())
        }
    }

    var body: some View {
        ZStack {
            Color(red:0.035,green:0.094,blue:0.17).ignoresSafeArea()
                .contentShape(Rectangle()).onTapGesture { if !replay { closing=true } }
                .accessibilityElement(children:.ignore)
                .accessibilityLabel(Text("product.skip_item"))
                .accessibilityAddTraits(.isButton).accessibilityAction(.default) { if !replay { closing=true } }
                .accessibilityHidden(replay)
            if let clip {
                FlashMotionView(clip: clip, signedOpening: true, onFinish: { ended = true })
                    .id(playback).frame(maxWidth:540).padding(.horizontal,16)
                    .opacity(artwork ? 1 : 0).allowsHitTesting(false)
            }
        }
        .safeAreaInset(edge:.bottom) {
            if replay {
                ViewThatFits(in:.horizontal) {
                    HStack(spacing:12) { actions }.fixedSize()
                    VStack(spacing:4) { actions }.fixedSize(horizontal:false,vertical:true)
                }.font(.subheadline.weight(.semibold)).foregroundStyle(.white)
                    .buttonStyle(.plain).multilineTextAlignment(.center)
                    .frame(maxWidth:.infinity, alignment:.center)
                    .padding(.horizontal,20).padding(.bottom,12)
                    .opacity(ended && !closing ? 1 : 0)
                    .disabled(!ended || closing).allowsHitTesting(ended && !closing)
                    .accessibilityHidden(!ended || closing)
            }
        }
        .opacity(visible ? 1 : 0)
        .accessibilityAction(.escape) {closing=true}
        .onChange(of:phase) { if $0 == .background {done()} }
        .onChange(of:reduce) { reduced in
            if reduced {
                if replay { ended = true } else { done() }
            }
        }
        .task(id: ended) {
            guard ended && !replay && !closing else { return }
            do { try await Task.sleep(for: .milliseconds(180)) } catch { return }
            closing = true
        }
        .task(id:closing) {
            guard closing else {return}
            if !reduce {
                withAnimation(.easeOut(duration:0.22)) {visible=false}
                do {try await Task.sleep(for:.milliseconds(220))} catch {return}
            }
            done()
        }
        .task(id:run) {
            if !replay {
                let key = "flashnas.brandIntroShown"
                guard !UserDefaults.standard.bool(forKey:key) else {done();return}
                UserDefaults.standard.set(true,forKey:key)
                guard !reduce else {done();return}
            }
            if clip == nil {
                let item = await readMotion(BrandMotion.shared.firstOpen)
                guard !Task.isCancelled, !closing else {return}
                guard let item else {done();return}
                clip=item
            }
            if run > 0 && !reduce {
                withAnimation(.easeOut(duration:0.12)) {artwork=false}
                do {try await Task.sleep(for:.milliseconds(120))} catch {return}
            }
            guard !closing else {return}
            playback=run
            withAnimation(reduce ? nil : .easeIn(duration:0.18)) {visible=true;artwork=true}
            if reduce { ended = true }
        }
    }
}
