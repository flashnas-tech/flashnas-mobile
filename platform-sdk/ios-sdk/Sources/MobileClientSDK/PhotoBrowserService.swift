import Foundation
import UIKit
import AVFoundation
import MobileShared

public struct DeviceAlbum: Identifiable {
    public let id: String
    public let name: String
}
public struct DeviceAsset: Identifiable {
    public let id: String
    public let video: Bool
}

/// Native library browsing is independent of the metadata scan/report pipeline.
public enum PhotoBrowserService {
    public static func albums() async throws -> [DeviceAlbum] {
        do { return try await IosPhotoBrowser.shared.albums().map { DeviceAlbum(id: $0.id, name: $0.name) } }
        catch { throw platformError(error) }
    }
    public static func assets(album: String?, page: Int) async throws -> ClientPage<DeviceAsset> {
        do {
            let value = try await IosPhotoBrowser.shared.assets(album: album, page: Int32(page))
            return ClientPage(items: value.items.map { DeviceAsset(id: $0.id, video: $0.video) }, hasMore: value.hasMore)
        } catch { throw platformError(error) }
    }
    public static func image(id: String, original: Bool = false) async throws -> UIImage {
        do { return try await IosMediaPresentation.shared.photoImage(id: id, original: original) }
        catch { throw platformError(error) }
    }
    public static func video(id: String) async throws -> AVPlayerItem {
        do { return try await IosMediaPresentation.shared.photoVideo(id: id) }
        catch { throw platformError(error) }
    }
}
