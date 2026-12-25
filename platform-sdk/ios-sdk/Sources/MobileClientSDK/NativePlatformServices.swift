import Foundation
import OSLog
import MobileShared

public typealias LocalAppStorageUsage = MobileShared.AppStorageUsage
public typealias LocalCacheReview = MobileShared.CacheCleanupReview
public typealias LocalCacheResult = MobileShared.CacheCleanupOutcome

public enum PlatformFailure: String, Error {
    case storageUnavailable = "storage_unavailable"
    case storageWriteFailed = "storage_write_failed"
    case permissionDenied = "permission_denied"
    case libraryChanged = "library_changed"
    case operationCancelled = "operation_cancelled"
    case mediaUnavailable = "media_unavailable"
    case fileTooLarge = "file_too_large"
}

/// Swift bridge for OSLog formatting and the Kotlin diagnostics facade.
public final class NativePlatformServices: NSObject, IosPlatformServices {
    let storageBackend: IosPlatformStorage
    private lazy var appStorage = IosAppStorage(storage: storageBackend)
    let backend: IosDiagnosticLogs
    public let durable: URL
    public let cache: URL
    public let temporary: URL
    public let logs: URL
    public let reports: URL
    init(configuration: MobileClientConfiguration) {
        let storage = IosPlatformStorage(namespace: configuration.storageNamespace)
        storageBackend = storage
        backend = IosDiagnosticLogs(storageBackend: storage, console: SystemConsole(subsystem: configuration.logSubsystem))
        durable = URL(fileURLWithPath: storage.durable, isDirectory: true)
        cache = URL(fileURLWithPath: storage.cache, isDirectory: true)
        temporary = URL(fileURLWithPath: storage.temporary, isDirectory: true)
        logs = URL(fileURLWithPath: storage.logs, isDirectory: true)
        reports = URL(fileURLWithPath: storage.reports, isDirectory: true)
        super.init()
    }
    public func prepare() throws { do { try storageBackend.prepare() } catch { throw platformError(error) } }
    public func legalDocuments() -> IosLegalDocuments? { IosLegalDocuments(storage: storageBackend, logs: backend) }
    public func storage() -> IosStorageInfo { backend.storage() }
    public func readPreferences() -> IosPreferences { backend.readPreferences() }
    public func writePreferences(value: IosPreferences) -> Bool { backend.writePreferences(value: value) }
    public func write(event: LogEvent) { backend.write(event: event) }
    public func event(_ name: String, level: String = "INFO", fields: [String: String] = [:]) {
        backend.event(name: name, level: level, fields: fields)
    }
    public func exportLogs() throws -> URL { do { return URL(fileURLWithPath: try backend.exportLogs()) } catch { throw platformError(error) } }
    /// Container total plus KMP ownership classification; cleanup uses a fixed review snapshot.
    public func appStorageUsage() async throws -> LocalAppStorageUsage {
        do { return try await appStorage.readUsage() }
        catch {
            event("storage.measurement.failed",level:"ERROR",fields:["reason":String(describing:error)])
            throw error
        }
    }

    public func prepareCacheCleanup() async throws -> CacheCleanupReview {try await appStorage.prepareCleanup()}
    public func cancelCacheCleanup(_ id:Int64) async throws {try await appStorage.cancelCleanup(id:id)}
    public func executeCacheCleanup(_ id:Int64) async throws -> CacheCleanupOutcome {try await appStorage.executeCleanup(id:id)}

    public func clearTestCache() throws { do { try backend.clearCache() } catch { throw platformError(error) } }

}

private final class SystemConsole: NSObject, IosConsoleOutput {
    private let log: OSLog
    init(subsystem: String) { log = OSLog(subsystem: subsystem, category: "MobileClientLogs"); super.init() }
    func emit(level: String, line: String) {
        let type: OSLogType = level == "ERROR" ? .error : level == "WARN" ? .default : level == "DEBUG" || level == "TRACE" ? .debug : .info
        os_log("%{public}@", log: log, type: type, line)
    }
}

func platformError(_ error: Error) -> Error {
    if let failure = (error as NSError).kotlinException as? ClientException {
        if failure.code == "operation_cancelled" { return CancellationError() }
        return PlatformFailure(rawValue: failure.code) ?? error
    }
    return error
}
