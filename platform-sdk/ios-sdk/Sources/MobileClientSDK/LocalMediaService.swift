import Foundation
import AVFoundation
import UIKit
import UniformTypeIdentifiers
import MobileShared

public struct ImportedMedia {
    public let url: URL
    public let preview: UIImage?
    public let playable: Bool
}

/// Copies only explicitly selected files. Input is bounded and never loaded as one Data value.
public enum LocalMediaService {
    public static let maximumBytes: Int64 = IosSelectedFiles.shared.maximumBytes

    public static func importFile(_ source: URL, platform: NativePlatformServices) async throws -> ImportedMedia {
        // The picker grant is acquired before scheduling IO and held until the copy finishes.
        let scoped = source.startAccessingSecurityScopedResource()
        defer { if scoped { source.stopAccessingSecurityScopedResource() } }
        let worker = Task.detached(priority: .userInitiated) {
            try copyFile(source, platform: platform)
        }
        let url = try await withTaskCancellationHandler(operation: { try await worker.value }, onCancel: { worker.cancel() })
        return try await describe(url)
    }

    /// PHPicker's temporary URL must be copied inside its loadFileRepresentation callback.
    static func copyFile(_ source: URL, platform: NativePlatformServices,
                         checkCancellation: @escaping () throws -> Void = { try Task.checkCancellation() }) throws -> URL {
        do {
            let path = try IosSelectedFiles.shared.doCopy(source: source.path, storage: platform.storageBackend, cancelled: SelectedCopyCancellation(checkCancellation))
            platform.event("ios.file.imported")
            return URL(fileURLWithPath: path)
        } catch { throw platformError(error) }
    }

    public static func importProvider(_ provider: NSItemProvider, platform: NativePlatformServices) async throws -> ImportedMedia {
        let request = ProviderRequest()
        let url: URL = try await withTaskCancellationHandler(operation: {
            try await withCheckedThrowingContinuation { continuation in
                request.install(continuation)
                let type = provider.hasItemConformingToTypeIdentifier(UTType.movie.identifier)
                    ? UTType.movie.identifier : UTType.image.identifier
                let progress = provider.loadFileRepresentation(forTypeIdentifier: type) { url, error in
                    let result: Result<URL, Error>
                    if let url {
                        result = Result {
                            try request.check()
                            return try copyFile(url, platform: platform, checkCancellation: request.check)
                        }
                    } else { result = .failure(error ?? PlatformFailure.mediaUnavailable) }
                    request.finish(result)
                }
                request.setProgress(progress)
            }
        }, onCancel: { request.cancel() })
        try Task.checkCancellation()
        return try await describe(url)
    }

    public static func describe(_ url: URL) async throws -> ImportedMedia {
        if IosMediaPresentation.shared.localImage(url: url) {
            let preview = try? await IosMediaPresentation.shared.decodeImage(url: url, maxPixels: 1024)
            try Task.checkCancellation()
            return ImportedMedia(url: url, preview: preview, playable: false)
        }
        let asset = AVURLAsset(url: url)
        let playable = (try? await asset.load(.isPlayable)) ?? false
        return ImportedMedia(url: url, preview: nil, playable: playable)
    }
}

/// Ensures cancellation resumes the Swift task once even when a provider callback arrives late.
private final class ProviderRequest: @unchecked Sendable {
    private let lock = NSLock()
    private var cancelled = false
    private var continuation: CheckedContinuation<URL, Error>?
    private var progress: Progress?
    func install(_ value: CheckedContinuation<URL, Error>) {
        lock.lock()
        let stopped = cancelled
        if !stopped { continuation = value }
        lock.unlock()
        if stopped { value.resume(throwing: CancellationError()) }
    }
    func setProgress(_ value: Progress) {
        lock.lock(); progress = value; let stopped = cancelled; lock.unlock()
        if stopped { value.cancel() }
    }
    func check() throws {
        lock.lock(); let stopped = cancelled; lock.unlock()
        if stopped { throw CancellationError() }
    }
    func finish(_ result: Result<URL, Error>) {
        lock.lock(); let callback = continuation; continuation = nil; let stopped = cancelled; lock.unlock()
        if stopped {
            if case .success(let url) = result { try? FileManager.default.removeItem(at: url) }
            callback?.resume(throwing: CancellationError())
        } else { callback?.resume(with: result) }
    }
    func cancel() {
        lock.lock(); cancelled = true; let callback = continuation; continuation = nil; let current = progress; lock.unlock()
        current?.cancel()
        callback?.resume(throwing: CancellationError())
    }
}

private final class SelectedCopyCancellation: NSObject, IosCopyCancellation {
    private let check: () throws -> Void
    init(_ check: @escaping () throws -> Void) { self.check = check; super.init() }
    func isCancelled() -> Bool {
        do { try check(); return false } catch { return true }
    }
}
