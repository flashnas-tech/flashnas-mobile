import MobileClientSDK
import SwiftUI
import AVKit

@MainActor
final class DeviceLibraryModel: ObservableObject {
    @Published var albums: [DeviceAlbum] = []
    @Published var assets: [DeviceAsset] = []
    @Published var albumID: String?
    @Published var more = false
    @Published var busy = false
    @Published var status = ""
    @Published var preview: UIImage?
    @Published var player: AVPlayer?
    private var page = 1
    private var job: Task<Void, Never>?
    func run(_ block: @escaping () async throws -> Void) {
        guard !busy else { return }
        busy = true; status = ""
        job = Task {
            defer { busy = false; job = nil }
            do { try await block() }
            catch { status = Task.isCancelled ? "error.operation_cancelled" : "error.media_unavailable" }
        }
    }
    func loadAlbums() {
        run { let value = try await PhotoBrowserService.albums(); try Task.checkCancellation(); self.albums = value }
    }
    func open(_ id: String?, next: Bool = false) {
        run {
            let page = next ? self.page + 1 : 1
            let result = try await PhotoBrowserService.assets(album: id, page: page)
            try Task.checkCancellation()
            self.albumID = id; self.page = page; self.more = result.hasMore
            self.assets = next ? self.assets + result.items.filter { item in !self.assets.contains { $0.id == item.id } } : result.items
            self.player?.pause(); self.player = nil; self.preview = nil
        }
    }
    func select(_ asset: DeviceAsset) {
        run {
            self.player?.pause(); self.player = nil; self.preview = nil
            if asset.video {
                let item = try await PhotoBrowserService.video(id: asset.id)
                try Task.checkCancellation(); self.player = AVPlayer(playerItem: item)
            } else {
                let image = try await PhotoBrowserService.image(id: asset.id, original: true)
                try Task.checkCancellation(); self.preview = image
            }
        }
    }
    func stop() { job?.cancel(); player?.pause() }
    func invalidate() { stop(); assets = []; albums = []; preview = nil; player = nil; more = false }
}
