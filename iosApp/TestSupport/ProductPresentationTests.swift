import Foundation
import CoreGraphics

/// Compile with ProductPresentationState.swift. No account, camera, simulator or network needed.
@main
struct ProductPresentationTests {
    private static func checkGridPinch() {
        let screen = CGRect(x: 0, y: 0, width: 399, height: 480)
        let rows = ["@188": CGRect(x: 0, y: 40, width: 399, height: 99),
                    "@192": CGRect(x: 0, y: 140, width: 399, height: 99),
                    "@194": CGRect(x: 0, y: 280, width: 399, height: 99),
                    "@888": CGRect(x: 0, y: 980, width: 399, height: 99)]
        func photo(_ x: CGFloat, _ y: CGFloat, rtl: Bool = false, id: String? = nil) -> GridPinchGeometry? {
            GridPinchGeometry.photo(in: rows, nearest: CGPoint(x: x, y: y), viewport: screen,
                                    columns: 4, ends: [194, 198, 892], rtl: rtl, matching: id)
        }
        let source = photo(145, 151)!
        precondition(source.id == "@193" && source.center == CGPoint(x: 149.5, y: 189.5))
        precondition(photo(145, 20)?.id == "@189")
        precondition(photo(380, 150)?.id == "@191") // nearer real tile in the preceding full row
        precondition(photo(194, 196)?.id == "@193")
        precondition(photo(250, 181, rtl: true)?.id == "@193")
        precondition(photo(0, 460, rtl: true)?.id == "@197")
        precondition(photo(11, 5, id: "@193") == source)
        precondition(photo(0, 0, id: "@888") == nil && photo(0, 0, id: "@887") == nil)
        let cells = ["one": CGRect(x: 0, y: 40, width: 130, height: 130),
                     "two": CGRect(x: 132, y: 40, width: 130, height: 130)]
        let sparse = GridPinchGeometry.photo(in: cells, nearest: CGPoint(x: 223, y: 12), viewport: screen,
                                             columns: 0, ends: [], rtl: false)!
        precondition(sparse.id == "two" && sparse.destination(in: source) == nil)
        let origin = CGPoint(x: 147, y: 170), now = CGPoint(x: 169, y: 214)
        let pose = GridPinchGeometry.pose(origin: origin, current: now, scale: 1.25)
        precondition(origin.applying(pose) == now && pose.a == pose.d)
        let target = GridPinchGeometry(id: source.id, frame: CGRect(x: 41, y: 80, width: 199, height: 199))
        let transform = source.destination(in: target)!
        let projected = source.center.applying(transform)
        precondition(abs(projected.x-target.center.x) < 0.01 && abs(projected.y-target.center.y) < 0.01)
        precondition(abs(source.frame.width * transform.a - target.frame.width) < 0.01)
        let y = source.anchorY(pose: pose, height: 752, targetHeight: 120)
        precondition(abs(y * 632 + 60 - source.center.applying(pose).y) < 0.01)
        precondition(source.anchorY(pose: .init(translationX: 0, y: -500), height: 480, targetHeight: 130) == 0)
        precondition(source.anchorY(pose: .init(translationX: 0, y: 500), height: 480, targetHeight: 130) == 1)
        precondition(GridPinchGeometry.pose(origin: origin, current: now, scale: .nan).a == 1)
        for width in [320, 394, 430, 644, 1024] {
            for rtl in [false, true] {
                for rank in [0, 191, 192, 193, 194, 2999, 3000, 49999] {
                    let focus = GridPinchGeometry(id: "@\(rank)", frame: source.frame)
                    let viewport = CGSize(width: width, height: 752)
                    let preview = GridPinchPreview(viewport: viewport, focus: focus,
                        sections: [0..<194, 194..<3000, 3000..<50000], columns: width / 13,
                        gap: 1, header: 38, rtl: rtl)!
                    let ranks = preview.cells.map(\.rank)
                    precondition(ranks.contains(rank) && Set(ranks).count == ranks.count)
                    precondition(preview.anchor.id == focus.id && preview.anchor.frame.intersects(CGRect(origin: .zero, size: viewport)))
                    precondition(ranks.count < 5000 && ranks.allSatisfy { (0..<50000).contains($0) })
                    for ratio in [0.5, 0.7, 0.8, 0.99] {
                        let pose = GridPinchGeometry.pose(origin: origin, current: now, scale: ratio)
                        let underlay = preview.backdrop(focus, pose: pose, viewport: viewport)
                        let rect = CGRect(origin: .zero, size: viewport).applying(underlay)
                        precondition(rect.minX <= 0 && rect.minY <= 0 && underlay.a == underlay.d)
                        precondition(rect.maxX + 0.01 >= viewport.width && rect.maxY + 0.01 >= viewport.height)
                    }
                }
            }
        }
        print("PASS grid pinch anchor, short rows, mirrored layout, translation, limits and 80 projected viewports")
    }

    private static func checkConnectionsAndPreview() {
        let first = UUID(), next = UUID(), media = UUID()
        var transition = SavedAccountTransition()
        precondition(!transition.hideLogin(ready: false, authenticationRequired: false))
        transition.begin(first)
        precondition(transition.hideLogin(ready: false, authenticationRequired: false))
        transition.begin(next)
        transition.finish(first)
        precondition(transition.owner == next)
        transition.finish(next)
        precondition(!transition.pending && transition.hideLogin(ready: true, authenticationRequired: false))
        precondition(!transition.hideLogin(ready: false, authenticationRequired: true))
        transition.begin(first)
        transition.finish(first)
        precondition(!transition.hideLogin(ready: false, authenticationRequired: false))

        func unread() -> String? { preconditionFailure("unrequested clipboard read") }
        precondition(ConnectionPaste.value(count: 2, hasText: true, hasURL: true, text: unread, url: unread) == nil)
        precondition(ConnectionPaste.value(count: 1, hasText: false, hasURL: false, text: unread, url: unread) == nil)
        precondition(ConnectionPaste.value(count: 1, hasText: true, hasURL: true, text: { "  " }, url: unread) == nil)
        precondition(ConnectionPaste.value(count: 1, hasText: true, hasURL: true, text: { " bad code " }, url: unread) == "bad code")
        precondition(ConnectionPaste.value(count: 1, hasText: false, hasURL: true, text: unread, url: { "https://example.invalid/%2B" }) == "https://example.invalid/%2B")

        func source(_ image: Bool, _ motion: Bool, _ playable: Bool = false, _ offline: Bool = false) -> PreviewStart {
            .mode(image: image, motion: motion, playable: playable, localDocument: false, offline: offline)
        }
        precondition(source(true, true) == .motion && source(true, true, false, true) == .still)
        precondition(source(true, false) == .still && source(false, false, true) == .player)
        precondition(source(false, false) == .document)
        precondition(PreviewStart.mode(image: false, motion: false, playable: true, localDocument: true, offline: false) == .document)
        func target(session: UUID = first, screen: UUID = next, generation: UUID = media,
                    path: String = "/a", version: String = "1", album: Bool = true) -> PreviewSelection {
            PreviewSelection(session: session, presentation: screen, media: generation, id: "same", path: "/a",
                             readPath: path, modified: "1", revision: version, size: 1, album: album)
        }
        precondition(target() == target())
        for other in [target(session: next), target(screen: first), target(generation: first), target(path: "/b"),
                      target(version: "2"), target(album: false)] { precondition(target() != other) }
        print("PASS saved-account transition, clipboard selection, media start and confirmation identity")
    }

    private static func checkFolderMenu() {
        func options(current:Bool=true, online:Bool=true, access:Bool=true, edit:Bool=true, review:Bool=true) -> [FileFolderAction] {
            FileFolderAction.available(current:current,online:online,readable:access,writable:edit,canReanalyze:review)
        }
        precondition(options()==[.download,.album,.rename,.details,.reanalyze,.recycle,.permanent])
        precondition(options(review:false)==[.download,.album,.rename,.details,.recycle,.permanent])
        precondition(options(edit:false)==[.download,.details])
        precondition(options(online:false)==[.details] && options(access:false)==[.details])
        precondition(options(current:false).isEmpty)
        print("PASS folder sheet order, read-only, offline, missing object, capability and stale owner")
    }

    private static func checkFilePositions() {
        let session=UUID()
        func key(_ docs:Bool,grid:Bool=false,account:UUID?=nil,hidden:Bool=false)->FileViewportKey {
            FileViewportKey(session:account ?? session,offline:false,root:"p",path:"p",documents:docs,grid:grid,
                            sort:"name",descending:false,hidden:hidden,foldersFirst:true)
        }
        var history=FileViewportHistory()
        history.save(key(false),y:431.5)
        history.save(key(true),y:82)
        history.save(key(true,grid:true),y:56)
        precondition(history.position(key(false),maximum:900)==431.5)
        precondition(history.position(key(true),maximum:400)==82)
        precondition(history.position(key(true,grid:true),maximum:40)==40)
        precondition(history.position(key(false,hidden:true),maximum:1000)==0)
        history.save(key(true),y:-30)
        precondition(history.position(key(true),maximum:900)==0)
        let other=key(false,account:UUID())
        precondition(history.position(other,maximum:700)==0)
        history.save(other,y:12)
        precondition(history.position(key(false),maximum:700)==0)
        print("PASS independent category, layout, hidden, inset, bounds and session offsets")
    }

    static func main() {
        checkFilePositions()
        checkFolderMenu()
        checkConnectionsAndPreview()
        checkGridPinch()
        func indicator(_ states: Set<String>?, _ automatic: Bool? = nil, scanning: Bool = false) -> String? {
            BackupIndicator.key(scanning: scanning, states: states, automatic: automatic)
        }
        precondition(indicator(nil, false) == nil && indicator([]) == nil)
        precondition(indicator([], true) == "product.backup_on")
        precondition(indicator(["SUCCEEDED", "CANCELLED"], false) == "product.backup_off")
        precondition(indicator(["RUNNING"], scanning: true) == "product.backup_scanning")
        for state in ["RUNNING", "QUEUED", "RETRY_SCHEDULED"] {
            precondition(indicator([state, "FAILED", "PAUSED"]) == "product.backup_running")
        }
        precondition(indicator(["PAUSED", "FAILED"]) == "product.task.paused")
        precondition(indicator(["FAILED", "WAITING_NETWORK"]) == "product.task.failed")
        precondition(indicator(["WAITING_NETWORK", "WAITING_PERMISSION"]) == "product.backup_waiting_network")
        for state in ["WAITING_PERMISSION", "WAITING_AUTHENTICATION"] {
            precondition(indicator([state, "SUCCEEDED"]) == "product.backup_waiting_access")
        }
        precondition(indicator(["SUCCEEDED"]) == "product.backup_finished")
        precondition(BackupIndicator.key(headline: "WAITING_WIFI", automatic: true) == "product.backup_waiting_wifi")
        precondition(BackupIndicator.key(headline: "OFFLINE", automatic: false) == "product.network.offline")
        precondition(BackupIndicator.key(headline: "CHECKING", automatic: false) == "product.backup_scanning")
        precondition(BackupIndicator.key(headline: "TRANSFERRING", automatic: false) == "product.backup_running")
        precondition(BackupIndicator.key(headline: "QUEUED", automatic: true) == "product.task.queued")
        precondition(BackupIndicator.key(headline: nil, automatic: true) == "product.backup_on")
        precondition(BackupIndicator.key(headline: nil, automatic: nil) == nil)
        print("PASS backup summary priority and unavailable local state")
        let owner = UUID()
        let anotherLogin = UUID()
        func wall(_ session: UUID, album: String = "*", filter: String = "all",
                  zone: String = "UTC", revision: UInt64 = 0) -> WallScope {
            WallScope(session: session, album: album, filter: filter, zone: zone, refresh: revision)
        }
        let active = wall(owner)
        let visit = UUID(), token = UUID()
        let reading = AlbumYearContext(scope:active,level:1,layout:visit,online:true)
        func accepted(_ context:AlbumYearContext?, pending:UUID? = token, moved:Bool = false) -> Bool {
            reading.accepts(context,expected:token,active:pending,moved:moved)
        }
        precondition(accepted(reading))
        precondition(!accepted(nil) && !accepted(reading,pending:nil) && !accepted(reading,pending:UUID()))
        precondition(!accepted(reading,moved:true))
        for scope in [wall(owner, revision:1),wall(owner, album:"trip"),wall(owner, filter:"photo"),
                      wall(owner, zone:"Asia/Shanghai"),wall(anotherLogin)] {
            precondition(!accepted(AlbumYearContext(scope:scope,level:1,layout:visit,online:true)))
        }
        precondition(!accepted(AlbumYearContext(scope:active,level:1,layout:UUID(),online:true)))
        precondition(!accepted(AlbumYearContext(scope:active,level:2,layout:visit,online:true)))
        precondition(!accepted(AlbumYearContext(scope:active,level:1,layout:visit,online:false)))
        let first = AlbumYearLanding(layout:visit,rank:2574,date:"2016-03-01")
        precondition(first.id != AlbumYearLanding(layout:visit,rank:first.rank,date:first.date).id)
        for columns in [2,3,7,13,22,48] {
            let step = CGFloat(390) / CGFloat(columns)
            let one = AlbumYearLanding.bottomSpace(viewport:700,width:388,columns:columns,gap:2,header:26,counts:[1])
            precondition(one > 0 && one + step - 2 + 26 >= 700)
            precondition(AlbumYearLanding.bottomSpace(viewport:700,width:388,columns:columns,gap:2,header:26,counts:[1,5000]) == 0)
        }
        print("PASS year navigation ownership, reselection, cancellation and sparse last group")
        precondition(active != wall(owner, revision: 1))
        precondition(active.matchesLibrary(wall(owner, revision: 1)))
        for other in [nil, wall(anotherLogin), wall(owner, album: "trip"), wall(owner, filter: "videos"),
                      wall(owner, zone: "Asia/Shanghai")] {
            precondition(!active.matchesLibrary(other))
        }
        precondition(WallScope.requiresPaging(code: "rpc_failed", detail: "-32601"))
        for (code, detail) in [("network_failed", "-32601"), ("rpc_failed", "-32602"),
                               ("unauthenticated", ""), ("timeline_changed", "")] {
            precondition(!WallScope.requiresPaging(code: code, detail: detail))
        }
        precondition(WallScope.windows(anchor: 50, visible: [], total: 0, size: 50).isEmpty)
        precondition(WallScope.windows(anchor: 50, visible: [], total: 11, size: 0).isEmpty)
        precondition(WallScope.windows(anchor: -10, visible: [], total: 20, size: 10) == [0])
        precondition(WallScope.windows(anchor: 4000, visible: [-1,0,1,150,151,999], total: 251, size: 50) == [5,0,3])
        precondition(WallScope.windows(anchor: 51, visible: [49,50,99,100], total: 100, size: 50) == [1,0])
        let large = WallScope.windows(anchor: 980, visible: Set(0..<1000), total: 1000, size: 10)
        precondition(large.count == 24 && large.first == 98 && Set(large).count == 24)
        precondition(WallScope.windows(anchor: 49, visible: [48,49], total: 101, size: 50, previousTotal: 100) == [0,1])
        precondition(WallScope.windows(anchor: 50, visible: [50,51], total: 99, size: 50, previousTotal: 100) == [1,0])
        precondition(WallScope.revokesAccess("permission_denied") && WallScope.revokesAccess("unauthenticated"))
        precondition(!WallScope.revokesAccess("network_failed"))
        print("PASS album ownership, refresh, sparse windows and capability fallback")

        func key(_ id:String, tiny:Bool, path:String = "path", revision:String? = "v1",
                 modified:String = "date", size:Int64? = 42) -> WallImageKey {
            WallImageKey(id:id, path:path, revision:revision, modified:modified, size:size, tiny:tiny)
        }
        precondition(!key(" ",tiny:true).versioned)
        precondition(!key("a",tiny:true,revision:" ",size:-1).versioned)
        precondition(!key("a",tiny:true,revision:nil,modified:" ",size:0).versioned)
        precondition(key("a",tiny:true,revision:nil,size:0).versioned)
        precondition(key("a",tiny:true,modified:"",size:nil).versioned)
        for width: CGFloat in [320,394,430,640,1024] {
            for fromPull in [false,true] {
                var last: CGFloat = 0
                for ms in [0,1,199,200,201,500,1300,1850,2200,8000,60000,86400000] {
                    let time=Double(ms)/1000
                    let animated=PageReadMotion.fraction(readTime:time,fromPull:fromPull,reduced:false)
                    let reduced=PageReadMotion.fraction(readTime:time,fromPull:fromPull,reduced:true)
                    if ms < 200 && !fromPull {
                        precondition(animated == nil && reduced == nil)
                        continue
                    }
                    if ms <= 200 {precondition(animated == (fromPull ? 0.24 : 0.04))}
                    precondition(reduced == 0.24)
                    let rect=PageReadMotion.segment(width:width,fraction:animated!)
                    precondition(rect.minX==0 && rect.width >= last && rect.width < width && rect.height==2)
                    if ms==201 {precondition(rect.width>last)}
                    last=rect.width
                }
            }
            let half=PageReadMotion.segment(width:width,fraction:PageReadMotion.held*0.5)
            precondition(half.minX==0 && half.width==width*0.12)
        }
        print("PASS versioned wall keys, page line bounds, pull and reduced motion")
        for tiny in [false,true] {
            let a=key("a",tiny:tiny), b=key("b",tiny:tiny)
            var pixels=WallImages<Int>()
            pixels.remember(10,key:a,rank:48)
            pixels.remember(20,key:b,rank:49)
            for step in 1...20 {
                pixels.refresh(from:wall(owner,revision:UInt64(step-1)),to:wall(owner,revision:UInt64(step)),
                               visible:[48,49],keys:[48:a,49:b])
                precondition(pixels.image(at:48,key:a)==10 && pixels.image(at:49,key:b)==20)
            }
            pixels.refresh(from:active,to:wall(owner,revision:21),visible:[48,49],keys:[49:a,50:b])
            precondition(pixels.count==2 && pixels.image(at:49,key:a)==10 && pixels.image(at:50,key:b)==20)
            precondition(pixels.image(at:49,key:b)==nil)
            for changed in [key("x",tiny:tiny),key("a",tiny:!tiny),key("a",tiny:tiny,path:"other"),
                            key("a",tiny:tiny,revision:"v2"),key("a",tiny:tiny,modified:"later"),
                            key("a",tiny:tiny,size:43)] {
                var trial=pixels
                trial.refresh(from:active,to:wall(owner,revision:22),visible:[49,50],keys:[49:changed,50:b])
                precondition(trial.count==1 && trial.image(at:49,key:changed)==nil && trial.image(at:50,key:b)==20)
            }
            for other in [wall(anotherLogin),wall(owner,album:"trip"),wall(owner,filter:"videos"),
                          wall(owner,zone:"Asia/Shanghai")] {
                var trial=pixels
                trial.refresh(from:active,to:other,visible:[49,50],keys:[49:a,50:b])
                precondition(trial.count==0)
            }
            pixels.refresh(from:active,to:wall(owner,revision:23),visible:[49,50],keys:[49:b])
            precondition(pixels.count==1 && pixels.image(at:49,key:b)==20)
            pixels.release(49)
            precondition(pixels.count==0)
        }
        print("PASS ordinary and dense thumbnails across refresh, reordering, changes, deletion and scope changes")

        let selection = TaskRecordSelection(session: owner, kind: "download", filter: "all", ids: ["a","b"])
        func remaining(_ session: UUID?, kind: String = "download", filter: String = "all") -> Set<String> {
            selection.remaining(session: session, kind: kind, filter: filter, eligible: ["b","c"])
        }
        precondition(remaining(owner) == ["b"])
        precondition(remaining(nil).isEmpty && remaining(anotherLogin).isEmpty)
        precondition(remaining(owner, kind: "backup").isEmpty && remaining(owner, filter: "done").isEmpty)
        precondition(selection.remaining(session: owner, kind: "download", filter: "all", eligible: []).isEmpty)
        print("PASS record confirmation can only shrink for the original signed-in view")

        for address in ["https://nas.local", "http://127.0.0.1:39090/a?b=c",
                        "https://[::1]:443/", "HTTPS://example.com/path%20with%20spaces"] {
            precondition(SavedWebAddress.destination(address) != nil, address)
        }
        for address in ["", "file:///tmp/test", "flashnas://server", "http://", "https://a b",
                        "https://a\\bad", "https://name@example.com", "https://example.com:65536",
                        "http://example.com:0", "https://example.com/\n", "https://example.com/non\u{0}web"] {
            precondition(SavedWebAddress.destination(address) == nil, address)
        }
        print("PASS web address validation for IPv4, IPv6, scheme, credentials and ports")
    }
}
