import AVFoundation
import MobileShared

/// Native transport and presentation for one account-bound file.
@MainActor
public final class RemoteMediaPlayer {
    public let player = AVPlayer()
    private let backend: IosPlayerResourceLoader
    private let policy = VideoPlaybackPolicy()
    private var video: IosVideoSource?
    private var status: NSKeyValueObservation?
    private var playbackIntent: NSKeyValueObservation?
    private var intendedToPlay = true
    private var change: Task<Void, Never>?
    public var onChange: (() -> Void)?
    public private(set) var failed = false
    public private(set) var preparing = false
    public var compatible: Bool { policy.compatible }
    public var canAdapt: Bool { video != nil }
    public static var rates: [Float] {
        let policy = VideoPlaybackPolicy()
        return (0..<policy.rateCount).map { policy.rateAt(index: $0) }
    }

    init(platform: NativePlatformServices) {
        backend = IosPlayerResourceLoader(logs: platform.backend)
    }
    public func load(content: RemoteContent, mime: String) {
        player.replaceCurrentItem(with: backend.item(content: content, mime: mime))
    }
    func load(video: IosVideoSource) {
        self.video = video
        playbackIntent = player.observe(\.timeControlStatus, options: [.new]) { [weak self] player, _ in
            Task { @MainActor in
                guard let self, player.currentItem?.status == .readyToPlay else { return }
                self.intendedToPlay = player.timeControlStatus != .paused
            }
        }
        install(video.original, mime: video.mime)
    }
    private func install(_ content: RemoteContent, mime: String) {
        status = nil
        let item = backend.item(content: content, mime: mime)
        player.replaceCurrentItem(with: item)
        status = item.observe(\.status, options: [.initial, .new]) { [weak self] item, _ in
            Task { @MainActor in
                guard let self, self.player.currentItem === item, item.status == .failed else { return }
                let error = item.error as NSError?
                let decoder = error?.domain == AVFoundationErrorDomain &&
                    [AVError.Code.decoderNotFound, .decodeFailed, .fileFormatNotRecognized].contains { $0.rawValue == error?.code }
                if self.policy.fallback(decoderFailure: decoder, remoteVideo: self.canAdapt) {
                    self.switchMode(true)
                } else {
                    self.failed = true
                    self.onChange?()
                }
            }
        }
    }
    public func switchMode(_ compatible: Bool) {
        guard let video, !preparing else { return }
        failed = false
        preparing = true
        onChange?()
        change = Task {
            do {
                let content = try await video.content(compatible: compatible)
                try Task.checkCancellation()
                let time = player.currentTime()
                let resume = player.currentItem?.status == .failed ? intendedToPlay : player.timeControlStatus != .paused
                let speed = player.defaultRate
                policy.select(useCompatible: compatible)
                install(content, mime: compatible ? "video/mp4" : video.mime)
                if time.isNumeric && time.seconds > 0 { await player.seek(to: time) }
                try Task.checkCancellation()
                player.defaultRate = speed
                if resume { player.playImmediately(atRate: speed) } else { player.pause() }
            } catch {
                guard !Task.isCancelled else { return }
                failed = true
            }
            preparing = false
            onChange?()
        }
    }
    public func close() {
        change?.cancel()
        playbackIntent = nil
        status = nil
        onChange = nil
        video = nil
        player.pause()
        player.replaceCurrentItem(with: nil)
        backend.close()
    }
}
