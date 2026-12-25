import MobileClientSDK
import SwiftUI
import AVFoundation
import os
import class MobileShared.AppLanguage
import class MobileShared.AppLanguages

/// Explicit lookups (including notifications) need the same bundle as SwiftUI.
/// Keep only immutable presentation resources here. KMP owns the preference.
enum ProductStrings {
    private struct Resources: Sendable {
        let bundle: Bundle
        let locale: Locale
    }
    private static let resources = OSAllocatedUnfairLock(initialState: Resources(
        bundle: .main, locale: Locale(identifier: Bundle.main.preferredLocalizations.first ?? Locale.current.identifier)
    ))
    static var locale: Locale { resources.withLock { $0.locale } }
    static var bundle: Bundle { resources.withLock { $0.bundle } }

    static func use(_ identifier: String) {
        let path = Bundle.main.url(forResource: identifier, withExtension: "lproj")
        let value = Resources(bundle: path.flatMap { Bundle(url: $0) } ?? .main, locale: Locale(identifier: identifier))
        resources.withLock { $0 = value }
    }

    static func text(_ key: String, tableName: String? = nil, comment: String = "") -> String {
        NSLocalizedString(key, tableName: tableName, bundle: bundle, comment: comment)
    }
}


@MainActor
final class HostModel: ObservableObject {
    let sdk: MobileClientSDK
    let platform: NativePlatformServices
    let runtime: IosClientRuntime
    let photos: PhotoLibraryService
    let remote: RemoteTestModel
    let libraryBrowser = DeviceLibraryModel()
    @Published var state: IosRuntimeState {
        didSet { if oldValue.localeTag != state.localeTag { applyLanguage() } }
    }
    @Published private(set) var systemLanguage = Locale.preferredLanguages.first ?? Locale.current.identifier
    @Published private(set) var displayLocale = ProductStrings.locale
    var selectedLanguage: AppLanguage? { AppLanguages.shared.selected(tag: state.localeTag) }
    var systemLanguageName: String {
        if let matched = AppLanguages.shared.match(identifier: systemLanguage) { return matched.nativeName }
        let locale = Locale(identifier: systemLanguage)
        return locale.localizedString(forIdentifier: systemLanguage) ?? systemLanguage
    }

    private func applyLanguage() {
        guard ProductPalette.isFlashNAS else { return }
        let resolved = selectedLanguage ?? AppLanguages.shared.match(identifier: systemLanguage)
        ProductStrings.use(resolved?.resourceId ?? "en")
        let updated = ProductStrings.locale
        if displayLocale != updated { displayLocale = updated }
    }

    func refreshSystemLanguage() {
        let current = Locale.preferredLanguages.first ?? Locale.current.identifier
        guard ProductPalette.isFlashNAS, current != systemLanguage else { return }
        systemLanguage = current
        applyLanguage()
    }

    func selectLanguage(_ tag: String?) async -> Bool {
        guard ProductPalette.isFlashNAS else { return false }
        do {
            guard let saved = try await runtime.selectLanguage(tag: tag) else { return false }
            state = saved
            return saved.localeTag == tag
        } catch { return false }
    }

    @Published var access: PhotoAccess
    @Published private(set) var requestingPhotos = false
    @Published var status = "status.idle"
    @Published var inventory: PhotoInventory?
    @Published var media: ImportedMedia?
    @Published var player: AVPlayer?
    @Published var scanning = false
    @Published var probing = false
    @Published var importing = false
    @Published private(set) var ready = false
    @Published private(set) var startupFailed = false
    private let startup = ProductStartupPreparation()
    @Published var consentSaving = false
    @Published var consentError = false
    @Published var consentBlockedInMemory = false
    @Published var share: ShareItem?
    private var scanTask: Task<Void, Never>?
    private var probeTask: Task<Void, Never>?
    private var importTask: Task<Void, Never>?

    init() {
        // Preserve existing simulator data while the SDK default is host-independent.
        let sdk = MobileClientSDK(configuration: .fromBundle(storageNamespace: "mobile-client/ios-test-host"))
        self.sdk = sdk
        let platform = sdk.diagnostics
        let runtime = sdk.runtime
        let photos = sdk.photos
        self.platform = platform
        self.runtime = runtime
        self.photos = photos
        remote = RemoteTestModel(sdk: sdk)
        state = runtime.currentState()
        access = photos.access
        applyLanguage()
        ProductBackupBackground.shared.host = self
        ProductNotifications.shared.diagnostics = platform
        ProductNotifications.shared.open = { [weak remote] scope, albumTask in
            remote?.openDownloadNotification(scope: scope, albumTask:albumTask)
        }
    }

    // A scene losing focus must not abandon the app-wide legal check. A cold background
    // launch and the first visible scene share the same preparation and consent decision.
    func prepareForUse(retry: Bool = false) async {
        await startup.run(ready: ready, failed: startupFailed, retry: retry) {
            self.startupFailed = false
            await self.prepareStartup()
        }
    }

    private func prepareStartup() async {
        refreshSystemLanguage()
        var stage = "prepare"
        do {
            try platform.prepare()
            stage = "preferences"
            _ = try await runtime.initialize()
            try Task.checkCancellation()
            stage = "legal"
            guard let brand = Bundle.main.object(forInfoDictionaryKey: "MobileClientBrand") as? [String: Any],
                  let legal = brand["legal"] as? [String: Any] else { throw ClientFailure("legal_documents_unavailable") }
            let initial: IosRuntimeState
            if let manifest = legal["manifestUrl"] as? String, !manifest.isEmpty {
                guard let product = legal["productId"] as? String, let version = legal["version"] as? String,
                      let timeout = legal["checkTimeoutMs"] as? NSNumber,
                      let texts = brand["legalTexts"], JSONSerialization.isValidJSONObject(texts),
                      let raw = String(data: try JSONSerialization.data(withJSONObject: texts), encoding: .utf8)
                else { throw ClientFailure("legal_documents_unavailable") }
                initial = try await runtime.configureCloudLegal(productId: product, version: version,
                    manifestUrl: manifest, timeoutMs: timeout.int64Value, rawDocuments: raw)
            } else {
                guard !ProductPalette.isFlashNAS,
                      let privacy = legal["privacyUrl"] as? String, let terms = legal["termsUrl"] as? String
                else { throw ClientFailure("legal_documents_unavailable") }
                initial = try await runtime.configureLegal(privacyUrl: privacy, termsUrl: terms)
            }
            try Task.checkCancellation()
            guard initial.legalReady else { throw ClientFailure("legal_documents_unavailable") }
            state = initial
            ready = true
        } catch {
            guard !Task.isCancelled else { return }
            failure(error)
            if !ready {
                startupFailed = true
                platform.event("ios.startup.failed", level: "WARN", fields: ["stage": stage])
            }
        }
    }

    /// SwiftUI owns only the subscription. SKIE propagates cancellation to the collector.
    func observe(retry: Bool = false) async {
        await prepareForUse(retry: retry)
        guard ready, !Task.isCancelled else { return }
        for await value in runtime.state {
            if Task.isCancelled { break }
            if value.revision >= state.revision { state = value }
        }
    }

    var consentAccepted: Bool {
        ready && state.legalReady && state.consentAccepted && !consentBlockedInMemory
    }

    /// Persist before allowing the pending network action; a closed sheet never grants consent.
    func saveConsent(accept: Bool) async -> Bool {
        guard ready, state.legalReady, !consentSaving else { return false }
        consentSaving = true; consentError = false
        defer { consentSaving = false }
        do {
            state = accept ? try await runtime.acceptConsent(atEpochMillis: Int64(Date().timeIntervalSince1970 * 1000))
                           : try await runtime.dismissConsent()
            consentError = state.errorCode != nil
            if accept && !consentError && state.legalReady && state.consentAccepted { consentBlockedInMemory = false }
            return !consentError && (!accept || consentAccepted)
        } catch { consentError = true; return false }
    }
    func revokeConsent() async {
        consentBlockedInMemory = true
        guard !consentSaving else { return }
        consentSaving = true; consentError = false
        defer { consentSaving = false }
        do {
            state = try await runtime.revokeConsent()
            consentError = state.errorCode != nil
        } catch { consentError = true }
    }

    func setOnboarding(_ value: Bool) async {
        do { state = try await runtime.setOnboardingCompleted(completed: value) }
        catch { if !Task.isCancelled { failure(error) } }
    }

    func startProbe() {
        guard !probing else { return }
        probing = true
        probeTask = Task {
            defer { probing = false; probeTask = nil }
            do { state = try await runtime.cancellationProbe() }
            catch { if !Task.isCancelled { failure(error) } }
        }
    }
    func cancelProbe() { probeTask?.cancel() }

    func requestPhotos() async {
        guard !requestingPhotos else { return }
        refreshAccess()
        guard access == .notDetermined else { return }
        requestingPhotos = true
        defer { requestingPhotos = false }
        access = await photos.requestAccess()
        refreshAccess()
    }
    func refreshAccess() {
        let latest = photos.access
        if latest != access || latest == .limited { libraryBrowser.invalidate() }
        access = latest
    }
    func startScan() {
        guard !scanning else { return }
        scanning = true
        inventory = nil
        status = "status.scanning"
        scanTask = Task {
            defer { scanning = false; scanTask = nil; refreshAccess() }
            do {
                let result = try await photos.scan()
                try Task.checkCancellation()
                inventory = result
                status = "status.completed"
            } catch { failure(error) }
        }
    }
    func cancelScan() { scanTask?.cancel() }

    func selectFile(_ result: Result<[URL], Error>) {
        guard !importing else { return }
        switch result {
        case .failure(let error): failure(error)
        case .success(let urls):
            guard let url = urls.first else { return }
            importing = true
            importTask = Task {
                defer { importing = false; importTask = nil }
                do {
                    let result = try await LocalMediaService.importFile(url, platform: platform)
                    try Task.checkCancellation()
                    present(result)
                } catch { failure(error) }
            }
        }
    }

    func selectedPhoto(_ provider: NSItemProvider) {
        guard !importing else { return }
        importing = true
        importTask = Task {
            defer { importing = false; importTask = nil }
            do {
                let result = try await LocalMediaService.importProvider(provider, platform: platform)
                try Task.checkCancellation()
                present(result)
            } catch { failure(error) }
        }
    }
    func cancelImport() { importTask?.cancel() }
    private func present(_ result: ImportedMedia) {
        player?.pause()
        player = nil
        media = result
        status = "status.imported"
    }

    func playLocal() {
        guard let media, media.playable else { return }
        player?.pause()
        player = AVPlayer(url: media.url)
        player?.play()
    }
    func stopLocal() { player?.pause(); player = nil }


    func clearCache() {
        do { try platform.clearTestCache(); status = "status.cache_cleared" }
        catch { failure(error) }
    }
    func exportLogs() {
        do { share = ShareItem(url: try platform.exportLogs()) }
        catch { failure(error) }
    }
    func background() {
        ProductBackupBackground.shared.schedule()
        remote.background()
        libraryBrowser.stop()
        cancelScan()
        cancelProbe()
        importTask?.cancel()
        player?.pause()
    }
    func failure(_ error: Error) {
        if error is CancellationError { status = "error.operation_cancelled" }
        else { status = "error.\((error as? PlatformFailure)?.rawValue ?? "operation_failed")" }
    }
}

struct ShareItem: Identifiable {
    let id = UUID()
    let url: URL
}
