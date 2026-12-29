import Foundation
import CoreGraphics

/// Monotonic times keep a page read independent of wall-clock adjustments.
struct PageReadMotion {
    static let delay = 0.2
    static let fade = 0.12
    static let held: CGFloat = 0.24

    /// The leading edge is physical left in every locale. This is a wait indicator,
    /// not a byte count, so a pending read never fills the entire track.
    static func fraction(readTime: TimeInterval, fromPull: Bool, reduced: Bool) -> CGFloat? {
        guard readTime >= delay || fromPull else { return nil }
        if reduced { return held }
        let initial: CGFloat = fromPull ? held : 0.04
        let elapsed = CGFloat(max(0, readTime - delay))
        return initial + (0.94 - initial) * (elapsed / (elapsed + 1.1))
    }

    static func segment(width: CGFloat, fraction: CGFloat) -> CGRect {
        CGRect(x: 0, y: 0, width: max(0, width) * min(1, max(0, fraction)), height: 2)
    }
}

/// A revision can replace the visible result only within the same signed-in library.
struct WallScope: Hashable {
    let session:UUID
    let album:String
    let filter:String
    let zone:String
    let refresh:UInt64

    func matchesLibrary(_ other: WallScope?) -> Bool {
        guard let other else { return false }
        return session == other.session && album == other.album && filter == other.filter && zone == other.zone
    }

    static func requiresPaging(code: String, detail: String) -> Bool {
        code == "rpc_failed" && detail == "-32601"
    }

    static func revokesAccess(_ code: String) -> Bool {
        ["unauthenticated", "authentication_required", "session_closed", "permission_denied",
         "access_denied", "forbidden", "not_found", "password_change_required"].contains(code)
    }

    static func windows(anchor: Int, visible: Set<Int>, total: Int, size: Int, previousTotal: Int? = nil) -> [Int] {
        guard total > 0, size > 0 else { return [] }
        let first = min(max(anchor, 0), total - 1) / size
        let rest = Set(visible.lazy.filter { $0 >= 0 && $0 < total }.map { $0 / size })
        var wanted = [first] + rest.subtracting([first]).sorted().prefix(23)
        // One insertion or deletion can push a visible photo across a page boundary.
        // Only consider the adjacent edge, never walk intervening pages.
        if let previousTotal, previousTotal != total, wanted.count < 24,
           let edge = total > previousTotal ? visible.max() : visible.min() {
            let shifted = edge + min(size, max(-size, total - previousTotal))
            if shifted >= 0, shifted < total, !wanted.contains(shifted / size) {
                wanted.append(shifted / size)
            }
        }
        return wanted
    }
}

/// Selection is tied to one view. A new summary is not itself a new view.
struct AlbumYearContext: Equatable {
    let scope: WallScope
    let level: Int32
    let layout: UUID?
    let online: Bool

    func accepts(_ latest: AlbumYearContext?, expected: UUID, active: UUID?, moved: Bool) -> Bool {
        self == latest && active == expected && !moved
    }
}

/// The identifier changes even when a user reselects the year already being viewed.
struct AlbumYearLanding: Identifiable {
    let id = UUID()
    let layout: UUID
    let rank: Int
    let date: String

    static func bottomSpace<Counts: Sequence>(viewport: CGFloat, width: CGFloat, columns: Int,
                                              gap: CGFloat, header: CGFloat, counts: Counts) -> CGFloat
        where Counts.Element == Int {
        guard viewport > 0, width > 0, columns > 0 else { return 0 }
        let stride = (width + gap) / CGFloat(columns)
        var missing = viewport + gap
        for count in counts where count > 0 {
            missing -= header + CGFloat(1 + (count - 1) / columns) * stride
            if missing <= 0 { return 0 }
        }
        return ceil(missing)
    }
}

/// Same identity inputs as the thumbnail request. A title or favorite change keeps its pixels.
struct WallImageKey: Hashable {
    let id: String
    let path: String
    let revision: String?
    let modified: String
    let size: Int64?
    let tiny: Bool
    var versioned:Bool {
        func present(_ value:String?) -> Bool {value?.contains(where:{!$0.isWhitespace}) == true}
        return present(id) && (present(revision) || ((size ?? -1) >= 0 && present(modified)))
    }
}

/// The view owns one reference per mounted thumbnail, independent of the evictable image cache.
/// A refresh may move a photo to another rank, but a rank alone never authorizes reuse.
struct WallImages<Pixel> {
    private var displayed: [Int: (key: WallImageKey, image: Pixel)] = [:]
    var count: Int { displayed.count }
    mutating func remember(_ image: Pixel, key: WallImageKey, rank: Int) {
        displayed[rank] = (key, image)
    }
    mutating func release(_ rank: Int) {
        displayed.removeValue(forKey:rank)
    }
    func image(at rank: Int, key: WallImageKey) -> Pixel? {
        guard let item = displayed[rank], item.key == key else { return nil }
        return item.image
    }
    mutating func refresh(from source: WallScope, to target: WallScope, visible: Set<Int>,
                          keys: [Int: WallImageKey]) {
        guard source.matchesLibrary(target) else { displayed.removeAll(); return }
        var available: [WallImageKey: Pixel] = [:]
        for (rank, pair) in displayed where visible.contains(rank) && pair.key.versioned { available[pair.key] = pair.image }
        displayed.removeAll(keepingCapacity: true)
        for (rank, key) in keys {
            if let image = available.removeValue(forKey: key) { displayed[rank] = (key, image) }
        }
    }
}

/// A saved address is opened as a web URL only. Keep the original string for copying.
enum SavedWebAddress {
    static func destination(_ address: String) -> URL? {
        guard !address.contains(where: { $0.isWhitespace || $0.isNewline }),
              let parts = URLComponents(string: address),
              let scheme = parts.scheme?.lowercased(), ["http","https"].contains(scheme),
              parts.host?.isEmpty == false, parts.user == nil, parts.password == nil,
              !address.contains("\\"), !address.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains),
              parts.port.map({ (1...65535).contains($0) }) ?? true else { return nil }
        return parts.url
    }
}

/// A confirmation may shrink as rows change but never takes ownership of newer rows.
struct TaskRecordSelection: Equatable {
    let session: UUID
    let kind: String
    let filter: String
    let ids: Set<String>

    func remaining(session: UUID?, kind: String, filter: String, eligible: Set<String>) -> Set<String> {
        guard session == self.session, kind == self.kind, filter == self.filter else { return [] }
        return ids.intersection(eligible)
    }
}

/// The home row uses all photo-backup tasks for this account, independent of the open task filter.
enum BackupIndicator {
    // Only map the shared account status to existing native strings. Counts remain tag-specific.
    static let headlines = [
        "TRANSFERRING": "product.backup_running", "CHECKING": "product.backup_scanning",
        "WAITING_WIFI": "product.backup_waiting_wifi", "OFFLINE": "product.network.offline",
        "WAITING_NETWORK": "product.backup_waiting_network", "CONNECTION_FAILED": "product.backup_connection_failed",
        "QUEUED": "product.task.queued", "PAUSED": "product.task.paused", "LOGIN": "product.task.authentication",
        "PERMISSION": "product.task.permission", "FAILED": "product.backup_run_failed",
        "FINISHED": "product.backup_finished"
    ]

    static func key(headline: String?, automatic: Bool?) -> String? {
        if let headline, let key = headlines[headline] { return key }
        return automatic.map { $0 ? "product.backup_on" : "product.backup_off" }
    }

    static func key(scanning: Bool, states: Set<String>?, automatic: Bool?) -> String? {
        if scanning { return "product.backup_scanning" }
        guard let states else { return nil }
        if !states.isDisjoint(with: ["RUNNING", "QUEUED", "RETRY_SCHEDULED"]) { return "product.backup_running" }
        if states.contains("PAUSED") { return "product.task.paused" }
        if states.contains("FAILED") { return "product.task.failed" }
        if states.contains("WAITING_NETWORK") { return "product.backup_waiting_network" }
        if !states.isDisjoint(with: ["WAITING_PERMISSION", "WAITING_AUTHENTICATION"]) { return "product.backup_waiting_access" }
        if states == ["SUCCEEDED"] { return "product.backup_finished" }
        return automatic.map { $0 ? "product.backup_on" : "product.backup_off" }
    }
}

/// Geometry in viewport points. The touch centre and the selected photo centre need
/// not coincide, including on a date heading or the blank part of a last row.
struct GridPinchGeometry: Equatable {
    let id: String
    let frame: CGRect
    var center: CGPoint { CGPoint(x: frame.midX, y: frame.midY) }

    static func photo(in frames: [String: CGRect], nearest point: CGPoint, viewport: CGRect,
                      columns: Int, ends: [Int], rtl: Bool, matching id: String? = nil) -> Self? {
        var best: Self?
        var distance = CGFloat.infinity
        for (key, rect) in frames where rect.intersects(viewport) && !rect.isEmpty && !rect.isInfinite {
            let candidate: Self
            if columns > 0 {
                guard key.first == "@", let first = Int(key.dropFirst()), first >= 0 else { continue }
                var low = 0, high = ends.count
                while low < high {
                    let mid = low + (high - low) / 2
                    if ends[mid] <= first { low = mid + 1 } else { high = mid }
                }
                guard low < ends.count else { continue }
                let count = min(columns, ends[low] - first)
                let step = (rect.width + 1) / CGFloat(columns)
                let column: Int
                if let id {
                    guard id.first == "@", let rank = Int(id.dropFirst()), rank >= first, rank < first + count else { continue }
                    column = rank - first
                } else {
                    let x = rtl ? rect.maxX - point.x : point.x - rect.minX
                    column = min(count - 1, Int(max(0, x + 0.5) / step))
                }
                let x = rtl ? rect.maxX - CGFloat(column + 1) * step + 1 : rect.minX + CGFloat(column) * step
                candidate = Self(id: "@\(first + column)",
                                 frame: CGRect(x: x, y: rect.minY, width: max(1, step - 1), height: rect.height))
            } else {
                if let id, key != id { continue }
                candidate = Self(id: key, frame: rect)
            }
            if id != nil || candidate.frame.contains(point) { return candidate }
            let delta = hypot(candidate.center.x - point.x, candidate.center.y - point.y)
            if delta < distance || (delta == distance && candidate.id < (best?.id ?? "")) {
                best = candidate
                distance = delta
            }
        }
        return best
    }

    func offset(x: CGFloat, y: CGFloat) -> Self {
        Self(id: id, frame: frame.offsetBy(dx: x, dy: y))
    }

    static func pose(origin: CGPoint, current: CGPoint, scale: CGFloat) -> CGAffineTransform {
        let ratio = scale.isFinite && scale > 0 ? min(2, max(0.5, scale)) : 1
        return CGAffineTransform(a: ratio, b: 0, c: 0, d: ratio,
                                 tx: current.x - origin.x * ratio, ty: current.y - origin.y * ratio)
    }

    func destination(in target: Self) -> CGAffineTransform? {
        guard id == target.id, frame.width > 0, target.frame.width > 0 else { return nil }
        let ratio = target.frame.width / frame.width
        return CGAffineTransform(a: ratio, b: 0, c: 0, d: ratio,
                                 tx: target.center.x - center.x * ratio, ty: target.center.y - center.y * ratio)
    }

    func anchorY(pose: CGAffineTransform, height: CGFloat, targetHeight: CGFloat) -> CGFloat {
        let top = center.applying(pose).y - targetHeight / 2
        return min(1, max(0, top / max(1, height - targetHeight)))
    }
}

/// A single memory-only underlay for the part of the viewport revealed by a
/// pinch towards a denser grid. Only intersecting cells are enumerated.
struct GridPinchPreview {
    let anchor: GridPinchGeometry
    let cells: [(rank: Int, frame: CGRect)]

    init?(viewport: CGSize, focus: GridPinchGeometry, sections: [Range<Int>],
          columns: Int, gap: CGFloat, header: CGFloat, rtl: Bool) {
        guard focus.id.first == "@", let rank = Int(focus.id.dropFirst()), rank >= 0,
              viewport.width > 4, viewport.height > 0, columns > 0, gap >= 0,
              viewport.width * viewport.height <= 2_097_152 else { return nil }
        let step = (viewport.width - 4 + gap) / CGFloat(columns)
        let side = step - gap
        guard side >= 1 else { return nil }
        var y: CGFloat = 8
        var focusY: CGFloat?
        var runs = [(range: Range<Int>, y: CGFloat, rows: Int)]()
        for range in sections where !range.isEmpty {
            y += header
            if range.contains(rank) { focusY = y + CGFloat((rank - range.lowerBound) / columns) * step }
            let rows = (range.count - 1) / columns + 1
            runs.append((range, y, rows))
            y += CGFloat(rows) * step
        }
        guard let focusY else { return nil }
        let top = min(max(0, y + 8 - viewport.height), max(0, focusY + side / 2 - focus.center.y))
        var box: CGRect?
        var cells = [(Int, CGRect)]()
        for run in runs {
            if run.y >= top + viewport.height { break }
            let first = max(0, Int(floor((top - run.y) / step)))
            let end = min(run.rows, Int(ceil((top + viewport.height - run.y) / step)))
            guard first < end else { continue }
            for row in first..<end {
                let firstRank = run.range.lowerBound + row * columns
                for column in 0..<min(columns, run.range.upperBound - firstRank) {
                    let index = firstRank + column
                    let x = CGFloat(rtl ? columns - 1 - column : column) * step + 2
                    let rect = CGRect(x: x, y: run.y + CGFloat(row) * step - top, width: side, height: side)
                    if index == rank { box = rect }
                    cells.append((index, rect))
                }
            }
        }
        guard let box else { return nil }
        anchor = GridPinchGeometry(id: focus.id, frame: box)
        self.cells = cells
    }

    func backdrop(_ focus: GridPinchGeometry, pose: CGAffineTransform, viewport: CGSize) -> CGAffineTransform {
        let zoom = max(1, pose.a * focus.frame.width / anchor.frame.width)
        let point = focus.center.applying(pose)
        func shift(_ delta: CGFloat, extent: CGFloat) -> CGFloat { min(0, max(extent * (1 - zoom), delta)) }
        return CGAffineTransform(a: zoom, b: 0, c: 0, d: zoom,
                                 tx: shift(point.x - anchor.center.x * zoom, extent: viewport.width),
                                 ty: shift(point.y - anchor.center.y * zoom, extent: viewport.height))
    }
}

/// Never use the current server, a display name or a URL as the identity of a pending switch.
struct SavedAccountTransition {
    private(set) var owner: UUID?
    var pending: Bool { owner != nil }
    func hideLogin(ready: Bool, authenticationRequired: Bool) -> Bool {
        pending || (ready && !authenticationRequired)
    }
    mutating func begin(_ request: UUID) { owner = request }
    mutating func finish(_ request: UUID) {
        if owner == request { owner = nil }
    }
}

/// Read a single representation only after an explicit paste action. Let the
/// shared connection-card parser decide validity. Never open or fetch the URL.
enum ConnectionPaste {
    static func value(count: Int, hasText: Bool, hasURL: Bool,
                      text: () -> String?, url: () -> String?) -> String? {
        guard count == 1 else { return nil }
        let raw = hasText ? text() : (hasURL ? url() : nil)
        guard let value = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
              !value.isEmpty else { return nil }
        return value
    }
}

/// Ownership for a panel, a deferred action and its eventual confirmation.
/// Metadata enrichment and toggling a favorite do not change file identity.
struct PreviewSelection: Equatable {
    let session, presentation, media: UUID
    let id, path, readPath, modified: String
    let revision: String?
    let size: Int64?
    let album: Bool
}

enum PreviewStart {
    case still, motion, player, document

    static func mode(image: Bool, motion: Bool, playable: Bool, localDocument: Bool, offline: Bool) -> Self {
        if image { return motion && !offline ? .motion : .still }
        return playable && !localDocument ? .player : .document
    }
}


/// Folders have their own action sheet. Batch transfer, file preview and favorite actions belong to other presentations.
enum FileFolderAction:String, Identifiable {
    case download, album, rename, details, reanalyze, recycle, permanent
    var id:String { rawValue }
    static func available(current:Bool, online:Bool, readable:Bool, writable:Bool, canReanalyze:Bool) -> [Self] {
        guard current else {return []}
        guard online && readable else {return [.details]}
        guard writable else {return [.download, .details]}
        var actions:[Self]=[.download, .album, .rename, .details]
        if canReanalyze {actions.append(.reanalyze)}
        return actions + [.recycle, .permanent]
    }
}


/// Offsets are in content points, excluding the transient top inset of a refresh.
struct FileViewportKey:Hashable {
    let session:UUID?
    let offline:Bool
    let root:String?
    let path:String
    let documents:Bool
    let grid:Bool
    let sort:String
    let descending:Bool
    let hidden:Bool
    let foldersFirst:Bool
}

struct FileViewportHistory {
    private var offsets:[(key:FileViewportKey,y:CGFloat)]=[]
    mutating func save(_ key:FileViewportKey, y:CGFloat) {
        guard key.session != nil,y.isFinite else {return}
        offsets.removeAll {$0.key.session != key.session || $0.key == key}
        offsets.append((key,max(0,y)))
        if offsets.count > 24 {offsets.removeFirst()}
    }
    func position(_ key:FileViewportKey, maximum:CGFloat)->CGFloat {
        min(max(0,maximum),offsets.first {$0.key == key}?.y ?? 0)
    }
}
