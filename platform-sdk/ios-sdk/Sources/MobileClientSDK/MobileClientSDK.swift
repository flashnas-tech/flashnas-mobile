import Foundation
import MobileShared

// Explicit facade aliases, not an unrestricted re-export of all KMP internals.
public typealias IosClientRuntime = MobileShared.IosClientRuntime
public typealias IosRuntimeState = MobileShared.IosRuntimeState

/// Each app supplies its brand and retains a stable storage namespace across SDK upgrades.
public struct MobileClientConfiguration {
    let storageNamespace: String
    let logSubsystem: String
    private let brandProvider: () throws -> ClientBrand

    public init(brand: ClientBrand, storageNamespace: String = "mobile-client",
                logSubsystem: String = "com.hea.cli.mobile.sdk") {
        Self.validate(storageNamespace)
        self.storageNamespace = storageNamespace
        self.logSubsystem = logSubsystem
        self.brandProvider = { brand }
    }

    private init(bundle: Bundle, storageNamespace: String, logSubsystem: String) {
        Self.validate(storageNamespace)
        self.storageNamespace = storageNamespace
        self.logSubsystem = logSubsystem
        self.brandProvider = { try ClientBrand.load(bundle: bundle) }
    }

    /// Resolve the host's explicit brand lazily: local/offline features do not require cloud setup.
    public static func fromBundle(_ bundle: Bundle = .main, storageNamespace: String = "mobile-client") -> Self {
        Self(bundle: bundle, storageNamespace: storageNamespace,
             logSubsystem: bundle.bundleIdentifier ?? "com.hea.cli.mobile.sdk")
    }

    private static func validate(_ namespace: String) {
        precondition(ClientConfigurationRules.shared.validNamespace(value: namespace), "invalid_storage_namespace")
    }

    func brand() throws -> ClientBrand { try brandProvider() }
}

/// SDK composition root. Views never construct FS stores, adapters, routing or transport gates.
@MainActor
public final class MobileClientSDK {
    public let diagnostics: NativePlatformServices
    public let runtime: IosClientRuntime
    public let client: RemoteClientService
    public let discovery: DiscoveryService
    public let photos: PhotoLibraryService

    public init(configuration: MobileClientConfiguration) {
        LocalCrashDiagnostics.shared.start()
        let platform = NativePlatformServices(configuration: configuration)
        diagnostics = platform
        runtime = IosClientRuntime(platform: platform)
        client = RemoteClientService(platform: platform, configuration: configuration)
        discovery = DiscoveryService(backend: client.discoveryBackend, configuration: configuration)
        photos = PhotoLibraryService(platform: platform)
    }

    public func makePlayer() -> RemoteMediaPlayer { RemoteMediaPlayer(platform: diagnostics) }

    /// Call when disposing this SDK instance; UI-owned media/subscription tasks must also be closed.
    public func close() {
        discovery.close()
        client.close()
    }
}
