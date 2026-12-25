import SwiftUI
import MobileClientSDK
import class MobileShared.AlbumTimeline
import class MobileShared.PhotoGridZoom

/// Tracks only ranks in the ordinary grid while the timeline is being prepared.
@MainActor final class VisiblePhotoIDs {
    var ids = Set<String>()
    func anchor(in nodes:[RemoteNode]) -> Int? { nodes.firstIndex { ids.contains($0.id) } }
}

@MainActor protocol WallGeometry: AnyObject {
    var isScrolling: Bool {get}
    func firstVisibleRank() -> Int?
}

private extension RemoteNode {
    func imageKey(tiny: Bool) -> WallImageKey {
        WallImageKey(id:id, path:readPath, revision:revision, modified:modified, size:size, tiny:tiny)
    }
}

/// Only map visible windows to Swift. Reuse across screens lives in the account's KMP cache.
@MainActor final class WallPages {
    private(set) var timeline:AlbumTimeline
    private(set) var scope:WallScope
    let layoutID = UUID()
    let service:RemoteClientService
    var disposed=false
    weak var geometry: (any WallGeometry)?
    weak var magnification: GridMagnification?
    var firstVisibleRank: Int? {
        guard !disposed else {return nil}
        return geometry?.firstVisibleRank() ?? visibleRanks.min()
    }
    private(set) var visibleRanks = Set<Int>()
    // Old and new row layouts can overlap for a frame during a density change.
    private var subscribers: [Int:Int] = [:]
    func visible(_ index:Int) {
        subscribers[index,default:0] += 1
        visibleRanks.insert(index)
    }
    func hidden(_ index:Int) -> Int? {
        guard let count=subscribers[index] else {return nil}
        if count > 1 {subscribers[index]=count-1;return nil}
        subscribers[index]=nil
        guard visibleRanks.remove(index) != nil else { return nil }
        displayed.release(index)
        let size = Int(timeline.windowSize)
        let page = index / size
        guard !visibleRanks.contains(where: { $0 / size == page }) else { return nil }
        pages[page] = nil
        tileReads.removeValue(forKey:page)?.task.cancel()
        pending.removeValue(forKey:page)?.task.cancel()
        return page
    }
    func loadedWindow(_ page:Int) -> [RemoteNode]? {
        guard !disposed,service.account?.generation == scope.session else {return nil}
        if let rows=pages[page] {return rows}
        guard let rows=preview(page) else {return nil}
        if previewWindow?.page == page {previewWindow=nil}
        pages[page]=rows
        return rows
    }
    // One disk batch shared by the visible rows of this window, including straddling rows.
    // Only an active subscriber can initiate it. Pixels stay in the budgeted KMP pool.
    private var tileReads = [Int:(id:UUID,task:Task<Void, Never>)]()
    func restore(_ page:Int) async {
        guard !disposed, pages[page] != nil, service.account?.generation == scope.session else {return}
        if let read=tileReads[page] {await read.task.value;return}
        let id=UUID()
        let read=Task { [service,scope,timeline] in
            do { try await service.restoreAlbumTiles(timeline,page:page,session:scope.session) }
            catch { /* A discarded cache is a miss. Session checks still apply before drawing. */ }
        }
        tileReads[page]=(id,read)
        await read.value
        // A partially visible window can lose its other rows under memory pressure.
        if tileReads[page]?.id == id {tileReads[page]=nil}
    }
    private var pending:[Int:(id:UUID,task:Task<[RemoteNode], Error>)] = [:]
    private var pages:[Int:[RemoteNode]] = [:]
    let localOnly: Bool
    init(_ timeline:AlbumTimeline,scope:WallScope,service:RemoteClientService,localOnly:Bool = false) {
        self.timeline=timeline;self.scope=scope;self.service=service;self.localOnly=localOnly
    }
    func thumbnail(_ node:RemoteNode, tiny:Bool, rank:Int) async throws -> UIImage {
        guard !disposed, service.account?.generation == scope.session else {throw CancellationError()}
        if localOnly {
            return try await service.localAlbumThumbnail(node:node,tiny:tiny,expectedSession:scope.session,rank:rank)
        }
        return try await service.thumbnail(node:node,tiny:tiny,expectedSession:scope.session,rank:rank)
    }
    private var displayed = WallImages<UIImage>()
    // Geometry can arrive after the first draw. Read at most one extra mapped
    // window for those draws, without a subscriber or network request.
    private var previewWindow:(page:Int, nodes:[RemoteNode])?
    func preview(_ page:Int) -> [RemoteNode]? {
        guard !disposed,service.account?.generation == scope.session else {return nil}
        if let rows=pages[page] {return rows}
        if let previewWindow, previewWindow.page == page {return previewWindow.nodes}
        guard let rows=service.cachedTimelineWindow(timeline,page:page,session:scope.session) else {return nil}
        previewWindow=(page,rows)
        return rows
    }
    func node(at rank:Int) -> RemoteNode? {
        let size = Int(timeline.windowSize)
        guard !disposed, service.account?.generation == scope.session,
              let window=pages[rank/size], window.indices.contains(rank%size) else { return nil }
        return window[rank%size]
    }
    func image(_ node:RemoteNode, at rank:Int, tiny:Bool) -> UIImage? {
        guard !disposed, service.account?.generation == scope.session else { return nil }
        let key=node.imageKey(tiny:tiny)
        if let image=displayed.image(at:rank,key:key) {return image}
        guard key.versioned else {return nil}
        return service.cachedThumbnail(node:node,tiny:tiny,session:scope.session)
    }
    func remember(_ image:UIImage, node:RemoteNode, at rank:Int, tiny:Bool) {
        guard visibleRanks.contains(rank), self.node(at:rank) == node else {return}
        displayed.remember(image,key:node.imageKey(tiny:tiny),rank:rank)
    }
    func stage(_ window:[RemoteNode], page:Int) { pages[page] = window }
    func keepWindows(_ keys:Set<Int>) { pages = pages.filter { keys.contains($0.key) } }
    /// Publish rows and their already-decoded images in one main-actor turn. Never
    /// replace the layout's identity merely because a cursor or another page changed.
    func adopt(_ next:WallPages, anchor:Int, tiny:Bool) throws -> Int? {
        guard !disposed, !next.disposed, service === next.service,
              service.account?.generation == scope.session, scope.matchesLibrary(next.scope)
        else { throw CancellationError() }
        magnification?.clear()
        let oldID = node(at:anchor)?.id
        let visibleIDs = Set(visibleRanks.compactMap { node(at:$0)?.id })
        var restoredRank:Int?
        var keys=[Int:WallImageKey]()
        let size=Int(next.timeline.windowSize)
        for (page,window) in next.pages {
            for (local,node) in window.enumerated() {
                let rank = page*size + local
                if node.id == oldID { restoredRank=rank }
                if visibleIDs.contains(node.id) { keys[rank]=node.imageKey(tiny:tiny) }
            }
        }
        tileReads.values.forEach { $0.task.cancel() };tileReads.removeAll()
        pending.values.forEach { $0.task.cancel() }
        pending.removeAll()
        displayed.refresh(from:scope,to:next.scope,visible:visibleRanks,keys:keys)
        previewWindow=nil
        pages = next.pages
        scope = next.scope
        timeline = next.timeline
        return restoredRank == anchor ? nil : restoredRank
    }

    func invalidate() {
        magnification?.clear()
        disposed=true
        geometry=nil
        tileReads.values.forEach { $0.task.cancel() };tileReads.removeAll()
        pending.values.forEach { $0.task.cancel() }
        displayed = WallImages(); previewWindow=nil
        pending.removeAll();pages.removeAll();visibleRanks.removeAll();subscribers.removeAll()
    }
    func page(at index:Int) async throws -> [RemoteNode] {
        try Task.checkCancellation()
        guard !disposed, service.account?.generation==scope.session else {throw CancellationError()}
        let key=index / Int(timeline.windowSize)
        if let cached=loadedWindow(key) {return cached}
        // A local jump never asks the captured online transport for an adjacent window.
        if localOnly {throw ClientFailure("offline_not_cached")}
        if let subscriber=pending[key] {
            let revision=scope
            let rows=try await subscriber.task.value
            try Task.checkCancellation()
            guard !disposed, scope == revision, service.account?.generation == scope.session else {throw CancellationError()}
            if visibleRanks.contains(index) { pages[key]=rows }
            return rows
        }
        let task=Task { [service, scope, timeline] in
            try await service.timelineWindow(timeline,page:key,session:scope.session)
        }
        let id = UUID()
        pending[key] = (id,task)
        defer { if pending[key]?.id == id { pending[key]=nil } }
        let items=try await task.value
        guard !disposed, pending[key]?.id == id, service.account?.generation == scope.session else {throw CancellationError()}
        // Only a presentation mapping for the current viewport. KMP owns off-screen reuse.
        if visibleRanks.contains(where: { $0 / Int(timeline.windowSize) == key }) { pages[key]=items }
        return items
    }
}

struct WallTile:View {
    let pages:WallPages
    let revision:UInt64
    let index:Int
    let tiny:Bool
    let priority:Int
    let retryGeneration:Int
    let select:(RemoteNode,[RemoteNode])->Void
    let enlarge:()->Void
    let retry:()->Void
    let onWindow: (Int, [RemoteNode]) -> Void
    let onWindowHidden: (Int) -> Void
    @State private var item:RemoteNode?
    @State private var image:UIImage?
    @State private var failed=false
    @State private var attempt=0
    @State private var paintedRevision:UInt64?
    @discardableResult private func show(_ node:RemoteNode) -> Bool {
        item=node
        paintedRevision=revision
        if let cached=pages.image(node,at:index,tiny:tiny) {
            image=cached
            pages.remember(cached,node:node,at:index,tiny:tiny)
            return true
        } else {
            image=pages.service.cachedThumbnail(node:node,tiny:!tiny,session:pages.scope.session)
            return false
        }
    }
    var body:some View {
        let current = paintedRevision == revision ? item : pages.node(at:index)
        let pixels = paintedRevision == revision ? image : current.flatMap { pages.image($0,at:index,tiny:tiny) }
        Button {
            if tiny {enlarge()}
            else if let current {
                Task {
                    guard let window=try? await pages.page(at:index), !pages.disposed,
                          pages.scope.refresh == revision else {return}
                    select(current,window)
                }
            } else if failed {attempt+=1}
        } label: {
            Color.secondary.opacity(0.10).aspectRatio(1,contentMode:.fit)
                .overlay {
                    if let pixels {Image(uiImage:pixels).resizable().scaledToFill()}
                    if !tiny,let current, current.video {
                        Image(systemName:"play.fill").font(.caption2).foregroundStyle(.white).shadow(radius:2)
                    }
                }.clipped().contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .onAppear {
            pages.visible(index)
            let size=Int(pages.timeline.windowSize)
            if let rows=pages.loadedWindow(index / size),rows.indices.contains(index % size) {
                show(rows[index % size])
            }
        }
        .onChange(of:retryGeneration) { _ in
            if failed {attempt += 1}
        }
        .onDisappear {
            if let page = pages.hidden(index) { onWindowHidden(page) }
            image=nil;item=nil;paintedRevision=nil
        }
        .accessibilityLabel(Text(current?.name ?? String(index+1)))
        .task(id:"\(revision)/\(index)/\(tiny)/\(attempt)") {
            guard pages.scope.refresh==revision else {return}
            failed=false
            do {
                let window=try await pages.page(at:index)
                try Task.checkCancellation()
                let local=index % Int(pages.timeline.windowSize)
                guard window.indices.contains(local),!pages.disposed,pages.scope.refresh==revision else {return}
                let node=window[local]
                onWindow(index / Int(pages.timeline.windowSize), window)
                if show(node) {return}
                let pixels=try await pages.thumbnail(node,tiny:tiny,rank:priority)
                try Task.checkCancellation()
                guard !pages.disposed,pages.scope.refresh==revision else {return}
                pages.remember(pixels,node:node,at:index,tiny:tiny)
                image=pixels
            } catch {
                guard !Task.isCancelled,!pages.disposed,pages.scope.refresh==revision else {return}
                failed=true
                retry()
            }
        }
    }
}

/// The scroll view owns the live cells. A pinch temporarily composites only
/// its clipped viewport, so moving the fingers never lays out the whole album.
@MainActor final class GridMagnification: ObservableObject {
    private weak var scroll: UIScrollView?
    private weak var pages: WallPages?
    private var scope: WallScope?
    private var overlay: UIView?
    private var foreground: UIView?
    private var background: UIImageView?
    private var preview: GridPinchPreview?
    private var rendering: Task<Void, Never>?
    private var timeout: Task<Void, Never>?
    private var session = UUID()
    private var origin = CGPoint.zero
    private(set) var focus: GridPinchGeometry?
    private(set) var target: Int32?
    private var source: Int32 = 0
    private var pose = CGAffineTransform.identity

    private func valid(_ wall: WallPages?) -> Bool {
        guard pages === wall, scope == wall?.scope else { return false }
        guard let wall else { return scope == nil }
        return !wall.disposed && wall.service.account?.generation == wall.scope.session
    }

    func begin(in scroll: UIScrollView, wall: WallPages?, level: Int32, photo: GridPinchGeometry, point: CGPoint) {
        clear()
        guard scroll.window != nil, !scroll.bounds.isEmpty else { return }
        // The finger anchor and level change also work without a transition snapshot.
        self.scroll = scroll
        pages = wall
        scope = wall?.scope
        source = level
        origin = point
        focus = photo
        wall?.magnification = self
        guard !UIAccessibility.isReduceMotionEnabled, let host = scroll.superview,
              let front = scroll.resizableSnapshotView(from: scroll.bounds, afterScreenUpdates: false,
                                                        withCapInsets: .zero) else { return }
        let view = UIView(frame: scroll.convert(scroll.bounds, to: host))
        view.isUserInteractionEnabled = false
        view.accessibilityElementsHidden = true
        view.clipsToBounds = true
        view.backgroundColor = .systemBackground
        front.layer.anchorPoint = .zero
        front.frame = view.bounds
        view.addSubview(front)
        host.insertSubview(view, aboveSubview: scroll)
        overlay = view
        foreground = front
    }

    func move(in scroll: UIScrollView, wall: WallPages?, point: CGPoint, scale: CGFloat, rtl: Bool) {
        guard let focus, target == nil else { return }
        guard self.scroll === scroll, valid(wall) else { clear(); return }
        pose = GridPinchGeometry.pose(origin: origin, current: point, scale: scale)
        guard let view = overlay else { return }
        guard scroll.bounds.size == view.bounds.size else { clear(); return }
        foreground?.transform = pose
        if let preview {
            background?.transform = preview.backdrop(focus, pose: pose, viewport: view.bounds.size)
        } else if let wall, source > PhotoGridZoom.shared.month, pose.a < 1, rendering == nil {
            let token = session
            rendering = Task { @MainActor [weak self, weak wall] in
                guard let self, let wall, self.session == token, self.valid(wall) else { return }
                await self.render(wall, focus: focus, size: view.bounds.size, rtl: rtl, token: token)
            }
        }
    }

    // Use only already authorised, memory-resident cells. The bitmap is built
    // once per inward gesture and never written to storage. Yield between runs.
    private func render(_ wall: WallPages, focus: GridPinchGeometry, size: CGSize, rtl: Bool, token: UUID) async {
        let level = source - 1
        let columns = Int(PhotoGridZoom.shared.columns(level: level, width: Int32(max(1, size.width - 4))))
        let dense = level <= PhotoGridZoom.shared.month
        let header = ceil(UIFont.preferredFont(forTextStyle: .subheadline).lineHeight) + (dense ? 17 : 8)
        let sections = wall.timeline.sections(level: level).map { Int($0.offset)..<Int($0.offset + $0.count) }
        guard let projection = GridPinchPreview(viewport: size, focus: focus, sections: sections, columns: columns,
                                                gap: dense ? 1 : 2, header: header, rtl: rtl),
              let context = CGContext(data: nil, width: Int(ceil(size.width)), height: Int(ceil(size.height)),
                                      bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return }
        context.translateBy(x: 0, y: size.height)
        context.scaleBy(x: 1, y: -1)
        context.interpolationQuality = .low
        let limit = Int(wall.timeline.windowSize)
        var page = -1
        var members: [RemoteNode]?
        var drawn = false
        var yieldAt = CACurrentMediaTime() + 0.002
        for (index, cell) in projection.cells.enumerated() {
            if index.isMultiple(of: 16), CACurrentMediaTime() >= yieldAt {
                await Task.yield()
                guard !Task.isCancelled, token == session, valid(wall) else { return }
                yieldAt = CACurrentMediaTime() + 0.002
            }
            if page != cell.rank / limit {
                page = cell.rank / limit
                members = wall.preview(page)
            }
            guard let members, members.indices.contains(cell.rank % limit) else { continue }
            let node = members[cell.rank % limit]
            guard let image = wall.image(node, at: cell.rank, tiny: dense) ?? wall.image(node, at: cell.rank, tiny: !dense),
                  image.size.width > 0, image.size.height > 0 else { continue }
            let rect = cell.frame
            let scale = max(rect.width / image.size.width, rect.height / image.size.height)
            let w = image.size.width * scale, h = image.size.height * scale
            context.saveGState()
            context.clip(to: rect)
            UIGraphicsPushContext(context)
            image.draw(in: CGRect(x: rect.midX - w / 2, y: rect.midY - h / 2, width: w, height: h))
            UIGraphicsPopContext()
            context.restoreGState()
            drawn = true
        }
        guard drawn, !Task.isCancelled, token == session, valid(wall),
              let image = context.makeImage(), let overlay else { return }
        let under = UIImageView(image: UIImage(cgImage: image))
        under.layer.anchorPoint = .zero
        under.frame = overlay.bounds
        under.transform = projection.backdrop(focus, pose: pose, viewport: size)
        overlay.insertSubview(under, at: 0)
        background = under
        preview = projection
    }

    func anchor(next: Int32) -> UnitPoint? {
        guard let focus, let scroll else { return nil }
        let width = max(1, scroll.bounds.width - 4)
        let columns = PhotoGridZoom.shared.columns(level: next, width: Int32(width))
        let gap: CGFloat = pages != nil && next <= PhotoGridZoom.shared.month ? 1 : 2
        let side = (width + gap) / CGFloat(columns) - gap
        return UnitPoint(x: 0.5, y: focus.anchorY(pose: pose, height: scroll.bounds.height, targetHeight: side))
    }

    func finish(_ level: Int32?) {
        guard overlay != nil else { clear(); return }
        guard let level else { animate(to: .identity); return }
        target = level
        let token = session
        // Layout can outlive the gesture. Never block scrolling or
        // leave a frozen cover while waiting on a slow or failed page.
        timeout = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(340))
            guard !Task.isCancelled, let self, self.session == token else { return }
            self.animate(to: nil)
        }
    }

    func settle(in scroll: UIScrollView, wall: WallPages?, level: Int32, photo: GridPinchGeometry) {
        guard let focus, target == level, focus.id == photo.id, let overlay else { return }
        guard self.scroll === scroll, valid(wall), scroll.bounds.size == overlay.bounds.size else { clear(); return }
        animate(to: focus.destination(in: photo))
    }

    private func animate(to transform: CGAffineTransform?) {
        guard let overlay else { return }
        rendering?.cancel()
        timeout?.cancel()
        target = nil
        focus = nil
        if UIAccessibility.isReduceMotionEnabled { clear(); return }
        let token = session
        UIView.animate(withDuration: 0.16, delay: 0, options: [.beginFromCurrentState, .curveEaseOut, .allowUserInteraction]) {
            if let transform { self.foreground?.transform = transform }
            overlay.alpha = 0
        } completion: { [weak self] _ in
            if self?.session == token { self?.clear() }
        }
    }

    func clear() {
        session = UUID()
        timeout?.cancel(); timeout = nil
        rendering?.cancel(); rendering = nil
        if pages?.magnification === self { pages?.magnification = nil }
        pages = nil; scope = nil; scroll = nil
        focus = nil; target = nil; pose = .identity
        overlay?.removeFromSuperview()
        overlay = nil; foreground = nil; background = nil; preview = nil
    }
}

/// A lazy stack can attach an entire next section to the window before it scrolls
/// into view. Only the on-screen rows should subscribe or contribute a zoom anchor.
struct VisibleWallRow: View {
    enum Space { case viewport }
    let viewport: CGRect
    let row: DenseWallRow
    @State private var visible = false

    var body: some View {
        row.displayed(visible)
            .onGeometryChange(for: Bool.self) { proxy in
                !viewport.isEmpty && !proxy.frame(in: .named(Space.viewport)).intersection(viewport).isEmpty
            } action: { visible = $0 }
    }
}

/// A tiny thumbnail must not result in a separate compositor surface. Each visible
/// row draws its own crop rectangles into a single UIKit backing store.
struct DenseWallRow: UIViewRepresentable {
    let pages: WallPages
    let revision: UInt64
    let first: Int
    let count: Int
    let columns: Int
    let retryGeneration: Int
    let enlarge: (Int) -> Void
    let failed: () -> Void

    var inViewport = false
    func displayed(_ visible: Bool) -> Self { var copy=self; copy.inViewport=visible; return copy }
    func makeUIView(context: Context) -> Surface { Surface() }
    func updateUIView(_ view: Surface, context: Context) { view.bind(self) }
    static func dismantleUIView(_ view: Surface, coordinator: ()) { view.unbind() }

    final class Surface: UIView {
        private var row: DenseWallRow?
        private var pixels = [UIImage?]()
        private var labels = [String?]()
        private var subscriptions = [Task<Void,Never>]()
        private var registered = false
        private var workID = UUID()
        private var needsRetry = false

        override init(frame: CGRect) {
            super.init(frame:frame)
            isOpaque=false
            contentMode = .redraw
            isAccessibilityElement=false
            addGestureRecognizer(UITapGestureRecognizer(target:self, action:#selector(tapped(_:))))
        }
        required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }
        override func didMoveToWindow() {
            super.didMoveToWindow()
            if window == nil { stop() } else { start() }
        }
        func bind(_ next: DenseWallRow) {
            if let old=row,old.pages === next.pages,old.first==next.first,
               old.count==next.count,old.columns==next.columns {
                row=next
                if !next.inViewport && registered { stop(); return }
                if next.inViewport && !registered { start(); return }
                if old.revision != next.revision { if registered {seed()} else {stop()} }
                else if needsRetry && old.retryGeneration != next.retryGeneration { load() }
                return
            }
            stop()
            row=next
            start()
        }
        func unbind() { stop();row=nil }
        private func stop() {
            workID=UUID()
            subscriptions.forEach { $0.cancel() }; subscriptions.removeAll()
            if registered,let row {
                for rank in row.first..<(row.first+row.count) { _=row.pages.hidden(rank) }
            }
            registered=false
            pixels=[];labels=[]
            setNeedsDisplay()
        }
        private func start() {
            guard !registered,window != nil,let row,!row.pages.disposed else {return}
            guard row.inViewport else { setNeedsDisplay();return }
            registered=true
            for rank in row.first..<(row.first+row.count) { row.pages.visible(rank) }
            seed()
        }
        private func seed() {
            guard let row, !row.pages.disposed, row.pages.scope.refresh==row.revision else {return}
            pixels=Array(repeating:nil,count:row.count)
            labels=Array(repeating:nil,count:row.count)
            let size=Int(row.pages.timeline.windowSize)
            var page = -1
            var values:[RemoteNode]?
            for column in 0..<row.count {
                let rank=row.first+column
                if page != rank/size {
                    page=rank/size
                    values=registered ? row.pages.loadedWindow(page) : row.pages.preview(page)
                }
                if let values,values.indices.contains(rank%size) {
                    let node=values[rank%size]
                    labels[column]=node.name
                    if let image=row.pages.image(node,at:rank,tiny:true) {
                        pixels[column]=image
                        if registered {row.pages.remember(image,node:node,at:rank,tiny:true)}
                    }
                }
            }
            if registered {setNeedsDisplay(); load()}
        }
        private func load() {
            guard registered,let row else {return}
            subscriptions.forEach { $0.cancel() }; subscriptions.removeAll()
            let id=UUID()
            workID=id
            needsRetry=false
            let pages=row.pages, size=Int(pages.timeline.windowSize)
            let missing=pixels.indices.filter {pixels[$0]==nil}
            let windows=Dictionary(grouping:missing) { (row.first+$0)/size }
            for page in windows.keys.sorted() {
                guard let columns=windows[page],let first=columns.first else {continue}
                subscriptions.append(Task { @MainActor [weak self] in
                    @MainActor func active() -> Bool {
                        self?.workID==id && !Task.isCancelled && !pages.disposed &&
                        pages.scope.refresh==row.revision && pages.service.account?.generation==pages.scope.session
                    }
                    guard active() else {return}
                    let values:[RemoteNode]
                    do {values=try await pages.page(at:row.first+first)}
                    catch {
                        if active() {self?.needsRetry=true; row.failed()}
                        return
                    }
                    guard active() else {return}
                    @MainActor func fillHits() -> [Int] {
                        var holes=[Int]()
                        for column in columns where self?.pixels[column] == nil {
                            let rank=row.first+column
                            guard values.indices.contains(rank%size) else {continue}
                            let node=values[rank%size]
                            self?.labels[column]=node.name
                            if let image=pages.image(node,at:rank,tiny:true) {
                                pages.remember(image,node:node,at:rank,tiny:true)
                                self?.pixels[column]=image
                            } else {holes.append(column)}
                        }
                        self?.setNeedsDisplay()
                        return holes
                    }
                    guard !fillHits().isEmpty else {return}
                    await pages.restore(page)
                    guard active() else {return}
                    // Finish the entire local pass before the first cold request.
                    for column in fillHits() {
                        guard active() else {return}
                        let rank=row.first+column
                        let node=values[rank%size]
                        let image:UIImage?
                        if let cached=pages.image(node,at:rank,tiny:true) {image=cached}
                        else {image=try? await pages.thumbnail(node,tiny:true,rank:rank)}
                        guard active() else {return}
                        guard let image else {self?.needsRetry=true;row.failed();continue}
                        pages.remember(image,node:node,at:rank,tiny:true)
                        self?.pixels[column]=image
                        self?.setNeedsDisplay()
                    }
                })
            }
        }
        private func cell(_ index:Int) -> CGRect {
            guard let row else {return .zero}
            let column=effectiveUserInterfaceLayoutDirection == .rightToLeft ? row.columns-1-index : index
            let step=(bounds.width+1)/CGFloat(row.columns)
            return CGRect(x:CGFloat(column)*step,y:0,width:max(0,step-1),height:bounds.height)
        }
        override func draw(_ rect:CGRect) {
            guard let context=UIGraphicsGetCurrentContext(),let row,!row.pages.disposed,
                  row.pages.scope.refresh == row.revision else {return}
            guard row.pages.service.account?.generation == row.pages.scope.session else {return}
            // A row can become drawable one frame before SwiftUI reports visibility.
            // Paint memory hits only. Offscreen rows never own extra pixels.
            if !registered {seed()}
            defer {if !registered {pixels=[];labels=[]}}
            context.interpolationQuality = .low
            context.setFillColor(UIColor.secondaryLabel.withAlphaComponent(0.10).cgColor)
            for column in pixels.indices {
                let box=cell(column)
                guard box.intersects(rect) else {continue}
                guard let image=pixels[column],image.size.width>0,image.size.height>0 else {context.fill(box);continue}
                let scale=max(box.width/image.size.width,box.height/image.size.height)
                let w=image.size.width*scale,h=image.size.height*scale
                context.saveGState()
                context.clip(to:box)
                image.draw(in:CGRect(x:box.midX-w/2,y:box.midY-h/2,width:w,height:h))
                context.restoreGState()
            }
        }
        @objc private func tapped(_ gesture: UITapGestureRecognizer) {
            let point=gesture.location(in:self)
            guard let row,!row.pages.disposed,row.pages.scope.refresh==row.revision,
                  let column=pixels.indices.first(where:{cell($0).contains(point)}) else {return}
            row.enlarge(row.first+column)
        }
        private final class PhotoElement: UIAccessibilityElement {
            var activate:(()->Bool)?
            override func accessibilityActivate() -> Bool {activate?() ?? false}
        }
        override func accessibilityElementCount() -> Int { pixels.count }
        override func accessibilityElement(at index:Int) -> Any? {
            guard let row,pixels.indices.contains(index) else {return nil}
            let element=PhotoElement(accessibilityContainer:self)
            element.accessibilityTraits=[.button,.image]
            element.accessibilityLabel=labels[index] ?? String(row.first+index+1)
            element.accessibilityFrameInContainerSpace=cell(index)
            element.activate={ [weak self] in
                guard let current=self?.row,current.first==row.first,current.pages === row.pages,!current.pages.disposed,
                      current.revision==row.revision,current.pages.scope.refresh==row.revision,index<current.count else {return false}
                current.enlarge(current.first+index)
                return true
            }
            return element
        }
    }
}

/// Only the space between the two controls expands. The arrows belong to the current labels.
struct WallControls: View {
    let filter:String
    let zoom:Int32
    let failed:Bool
    let openYears:(() -> Void)?
    let yearFocusReturn:Int
    @AccessibilityFocusState private var densityFocused:Bool
    let chooseFilter:(String)->Void
    let chooseZoom:(Int32)->Void
    let retry:()->Void
    private let filters=["all","photo","video","favorites","motion"]
    private let icons=["square.grid.2x2","photo","video","heart","livephoto"]
    private var levels:[Int32] {
        let p=PhotoGridZoom.shared
        return [p.month,p.day,p.photos]
    }
    private var current:Int32 {zoom == PhotoGridZoom.shared.compact ? PhotoGridZoom.shared.month : zoom}
    private func name(_ level:Int32) -> LocalizedStringKey {
        let p=PhotoGridZoom.shared
        return level==p.month ? "library.grid_month" :
            level==p.day ? "library.grid_day" : "library.grid_photos"
    }
    private func filterName(_ value:String) -> LocalizedStringKey {
        LocalizedStringKey(value=="all" ? "library.grid_all_media" : "product.filter."+value)
    }
    private var filterMenu:some View {
        Menu {
            ForEach(filters,id:\.self) { value in
                Button { chooseFilter(value) } label: {
                    if filter==value {Label(filterName(value),systemImage:"checkmark")}
                    else {Text(filterName(value))}
                }
            }
        } label: {
            HStack(spacing:6) {
                Image(systemName:icons[filters.firstIndex(of:filter) ?? 0])
                    .resizable().scaledToFit().frame(width:18,height:18)
                    .frame(width: 20, height: 20)
                Text(filterName(filter)).fixedSize(horizontal:false,vertical:true)
                Image(systemName:"chevron.down").font(.caption2.bold())
            }.font(.subheadline.weight(.semibold)).frame(minHeight:44).contentShape(Rectangle())
        }.buttonStyle(.plain).menuIndicator(.hidden).accessibilityLabel(Text(filterName(filter)))
    }
    private var densityMenu:some View {
        Menu {
            if let openYears {
                Button("library.jump_to_year",action:openYears)
                Divider()
            }
            ForEach(levels,id:\.self) { level in
                Button {chooseZoom(level)} label: {
                    if level==current {Label(name(level),systemImage:"checkmark")} else {Text(name(level))}
                }
            }
        } label: {
            HStack(spacing:6) {
                Text(name(current)).fixedSize(horizontal:false,vertical:true)
                Image(systemName:"chevron.down").font(.caption2.bold())
            }.font(.subheadline.weight(.semibold))
                .frame(minWidth:44,minHeight:44,alignment:.trailing).contentShape(Rectangle())
        }.buttonStyle(.plain).menuIndicator(.hidden).menuOrder(.fixed)
            .accessibilityFocused($densityFocused)
            .onChange(of:yearFocusReturn) { _ in densityFocused=true }
    }
    var body:some View {
        HStack(spacing:8) {
            ViewThatFits(in:.horizontal) {
                HStack(spacing:6) { filterMenu.fixedSize(); Spacer(minLength:0); densityMenu.fixedSize() }
                VStack(spacing:0) {
                    filterMenu.frame(maxWidth:.infinity,alignment:.leading)
                    densityMenu.frame(maxWidth:.infinity,alignment:.trailing)
                }
            }.frame(maxWidth:.infinity)
            if failed {
                Button(action:retry) {Image(systemName:"arrow.clockwise").frame(width:44,height:44)}
                    .accessibilityLabel(Text("product.retry"))
            }
        }.foregroundStyle(ProductPalette.accent)
    }
}

/// Only the current query's non-empty years. The current year is also a valid destination.
struct AlbumYearPicker: View {
    let years:[String]
    let current:String?
    let pick:(String)->Void
    @Environment(\.dismiss) private var dismiss
    var body:some View {
        NavigationStack {
            ScrollViewReader { reader in
                List(years,id:\.self) { year in
                    Button { pick(year) } label: {
                        HStack {
                            Text(verbatim:year)
                            Spacer()
                            if year == current { Image(systemName:"checkmark").accessibilityHidden(true) }
                        }.frame(minHeight:44).contentShape(Rectangle())
                    }
                    .foregroundStyle(year == current ? ProductPalette.accent : Color.primary)
                    .accessibilityAddTraits(year == current ? .isSelected : [])
                    .id(year)
                }
                .onAppear {
                    if let current, years.contains(current) { reader.scrollTo(current,anchor:.center) }
                }
            }
            .navigationTitle(Text("library.select_year")).navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement:.cancellationAction) {
                    Button("action.cancel") { dismiss() }.keyboardShortcut(.cancelAction)
                }
            }
        }.presentationDetents([.medium,.large])
    }
}
