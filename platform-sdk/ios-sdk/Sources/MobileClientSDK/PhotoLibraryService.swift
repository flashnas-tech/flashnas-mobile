import Foundation
import MobileShared

public enum PhotoAccess: String {
    case notDetermined = "not_determined", full, limited, denied, restricted, unknown
    public var canRead: Bool { self == .full || self == .limited }
}

public struct PhotoInventory {
    public let images: Int
    public let videos: Int
    public let albums: Int
    public let access: PhotoAccess
    public let report: URL
}

/// Typed Swift adapter; PhotoKit enumeration and scan reports are implemented by iosMain.
public final class PhotoLibraryService {
    private let backend: IosPhotoLibrary
    init(platform: NativePlatformServices) {
        backend = IosPhotoLibrary(storage: platform.storageBackend, logs: platform.backend)
    }
    public var access: PhotoAccess { PhotoAccess(rawValue: IosPhotoBrowser.shared.access()) ?? .unknown }
    public func requestAccess() async -> PhotoAccess {
        let value = try? await IosPhotoBrowser.shared.requestAccess()
        return value.flatMap(PhotoAccess.init(rawValue:)) ?? access
    }
    public func scan() async throws -> PhotoInventory {
        do {
            let value = try await backend.scan()
            return PhotoInventory(images: Int(value.images), videos: Int(value.videos), albums: Int(value.albums),
                                  access: PhotoAccess(rawValue: value.access) ?? .unknown, report: URL(fileURLWithPath: value.report))
        } catch { throw platformError(error) }
    }
}
