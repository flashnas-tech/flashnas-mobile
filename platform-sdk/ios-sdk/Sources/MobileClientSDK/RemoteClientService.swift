import Foundation
import UIKit
import Photos
import MobileShared

public typealias CachedMediaFile = MobileShared.IosContentFile
public typealias BackupStatus = MobileShared.IosBackupStatus
public typealias BackupConfiguration = MobileShared.IosBackupConfiguration

public struct ClientDownloadTask: Identifiable {
    public let id: String; public let name: String; public let path: String; public let state: String; public let file: URL?; public let backup: Bool; public let photoAlbum: String?; public let amount:String?; public let failure:String?; public let fraction:Double; public let kind:String
}

public struct ClientFileBatchItem: Identifiable {
    public let path:String; public let status:String; public let code:String; public let result:String
    public var id:String {path}
}
public struct ClientFileBatchResult {
    public let items:[ClientFileBatchItem]
}

public struct ClientFailure: Error {
    public let code: String
    public let detail: String
    public init(_ code: String, _ detail: String = "") { self.code = code; self.detail = detail }
}

public enum RemoteDirectorySort: String, CaseIterable { case name, modifiedAt, size; case fileExtension = "extension" }
public struct RemoteDirectoryOptions: Equatable {
    public var sort: RemoteDirectorySort
    public var descending: Bool
    public var includeHidden: Bool
    public var foldersFirst: Bool
    public init(sort: RemoteDirectorySort = .name, descending: Bool = false, includeHidden: Bool = false, foldersFirst: Bool = true) {
        self.sort=sort;self.descending=descending;self.includeHidden=includeHidden;self.foldersFirst=foldersFirst
    }
}

public struct ClientBrand {
    public let id: String
    public let serviceType: String
    public let cloudRPC: URL?
    public init(id: String, serviceType: String, cloudRPC: URL?) throws {
        guard ClientConfigurationRules.shared.validBrand(id: id, serviceType: serviceType, scheme: cloudRPC?.scheme,
            host: cloudRPC?.host, hasCredentials: cloudRPC?.user != nil || cloudRPC?.password != nil) else { throw ClientFailure("brand_missing") }
        self.id = id; self.serviceType = serviceType; self.cloudRPC = cloudRPC
    }
    public static func load(bundle: Bundle = .main) throws -> ClientBrand {
        guard let values = bundle.object(forInfoDictionaryKey: "MobileClientBrand") as? [String: Any],
              let id = values["id"] as? String,
              let type = values["serviceType"] as? String,
              let address = values["cloudRPC"] as? String else {
            throw ClientFailure("brand_missing")
        }
        let url = address.isEmpty ? nil : URL(string: address)
        if !address.isEmpty && url == nil { throw ClientFailure("brand_missing") }
        return try ClientBrand(id: id, serviceType: type, cloudRPC: url)
    }
}

public struct ServiceCandidate: Identifiable, Hashable {
    public var id: String { (tailcat ? "tailcat:" : "") + url.absoluteString }
    public let url: URL
    public let lan: Bool
    public let expectedDeviceID: String?
    public let relayed: Bool
    public let tailcat: Bool
    public fileprivate(set) var tailcatPath: TailcatPath = .unknown
    public var displayAddress: String? { tailcat ? nil : url.absoluteString }
    public init(url: URL, lan: Bool, expectedDeviceID: String? = nil, relayed: Bool = false, tailcat: Bool = false) {
        self.url = url; self.lan = lan; self.expectedDeviceID = expectedDeviceID; self.relayed = relayed; self.tailcat = tailcat
    }
}
public struct ClientAccount {
    public let deviceID: String
    public let userID: String
    public let userName: String
    public let displayName: String
    public let serverName: String?
    public let candidate: ServiceCandidate
    /// Opaque session identity for resetting UI tasks, including re-login to the same account.
    /// This is not an authentication credential and remains constant within a session.
    public let generation: UUID
    public let offline: Bool
}
public struct RemoteFileLocation {
    public enum Kind { case personal, `public`, direct }
    public let kind: Kind
    public let spaceName: String
    public let directorySegments: [String]
    public let directoryPath: String
    public let authorizedRoot: String
    public func formattedPath(scopeLabel:String) -> String {
        ClientPathDisplay.shared.format(root:scopeLabel,segments:directorySegments,nativeRoot:kind == .direct)
    }
    public var navigationTarget: RemoteAuthorizedPath { RemoteAuthorizedPath(location:self) }
    init(_ value: ClientFileLocation) {
        kind = value.kind == .personal ? .personal : value.kind == .public ? .public : .direct
        spaceName=value.spaceName;directorySegments=value.directorySegments
        directoryPath=value.directoryPath;authorizedRoot=value.authorizedRoot
    }
}
/// Catalog facts for a logical object, never proof of object type or current write access.
public struct RemoteAuthorizedPath {
    public let kind: RemoteFileLocation.Kind
    public let spaceName: String
    public let path: String
    public let authorizedRoot: String
    fileprivate var shared:ClientAuthorizedPath {
        ClientAuthorizedPath(kind:kind == .personal ? .personal : kind == .public ? .public : .direct,
            spaceName:spaceName,path:path,authorizedRoot:authorizedRoot)
    }
    public func formattedBoundary(scopeLabel:String) -> String {
        ClientPathDisplay.shared.boundary(value:shared,scopeLabel:scopeLabel,descendants:[])
    }
    public func rememberingApplication(_ previous:RemoteAuthorizedPath?) -> RemoteAuthorizedPath? {
        ClientTrashScopes.shared.rememberApplication(accepted:shared,previous:previous?.shared).map(RemoteAuthorizedPath.init)
    }
    fileprivate init(location:RemoteFileLocation) {
        kind=location.kind;spaceName=location.spaceName;path=location.directoryPath;authorizedRoot=location.authorizedRoot
    }
    fileprivate init(_ value: ClientAuthorizedPath) {
        kind=value.kind == .personal ? .personal : value.kind == .public ? .public : .direct
        spaceName=value.spaceName;path=value.path;authorizedRoot=value.authorizedRoot
    }
}

/// Application trash is space-wide; the retained root validates the entry source only.
public struct RemoteAppTrashScope {
    public let spaceID:String
    public let kind:RemoteFileLocation.Kind
    public let authorizedRoot:String
    fileprivate init(_ value:ClientAppTrashScope) {
        spaceID=value.spaceId
        kind=value.kind == .personal ? .personal : value.kind == .public ? .public : .direct
        authorizedRoot=value.authorizedRoot
    }
}
public enum RemoteAccountRole:Equatable {case admin,member
    fileprivate var shared:ClientAccountRole {self == .admin ? .admin:.member}
}
public struct RemoteTrashScope {
    public let source:RemoteAuthorizedPath
    public let application:RemoteAppTrashScope?
    public let initiallySystem:Bool
    public let systemVisible:Bool
    public let entryVisible:Bool
    fileprivate init(_ value:ClientTrashScope) {
        source=RemoteAuthorizedPath(value.source)
        application=value.application.map(RemoteAppTrashScope.init)
        initiallySystem=value.initiallySystem;systemVisible=value.systemVisible;entryVisible=value.entryVisible
    }
}

/// Native holder of one account-scoped read. Mapping later pages performs no additional IO.
public struct RemoteSpaceCatalog {
    public let session: UUID
    public let offline: Bool
    private let catalog: ClientSpaceCatalog?
    fileprivate init(session: UUID, offline: Bool, catalog: ClientSpaceCatalog?) {
        self.session=session;self.offline=offline;self.catalog=catalog
    }
    public func albumUploadLocation(path: String?) -> RemoteFileLocation? {
        catalog.flatMap {ClientAlbumPresentation.shared.uploadLocation(path:path,catalog:$0)}.map(RemoteFileLocation.init)
    }
    public func containingLocation(path: String) -> RemoteFileLocation? {
        catalog.flatMap {SpacePaths.shared.containingLocation(path:path,catalog:$0)}.map(RemoteFileLocation.init)
    }
    public func navigationPath(path:String,boundary:String) -> RemoteAuthorizedPath? {
        catalog.flatMap {SpacePaths.shared.navigationPath(path:path,boundary:boundary,catalog:$0)}.map(RemoteAuthorizedPath.init)
    }
    /// nil is an invalid/unknown source; a valid direct scope may instead have no application range.
    public func trashScope(source:RemoteAuthorizedPath,previousApplication:RemoteAuthorizedPath?,role:RemoteAccountRole) -> RemoteTrashScope? {
        catalog.flatMap {ClientTrashScopes.shared.resolve(source:source.shared,
            previousApplication:previousApplication?.shared,catalog:$0,role:role.shared)}.map(RemoteTrashScope.init)
    }
    public var navigationRoots:[RemoteAuthorizedPath] {
        catalog?.roots().compactMap {navigationPath(path:$0.path,boundary:$0.path)} ?? []
    }
    /// Negative capability for menu presentation only. Each operation still checks its live grant on the NAS.
    public func offersFolderEdits(path:String) -> Bool {
        guard let root=authorizedPath(path:path)?.authorizedRoot else {return false}
        return catalog?.roots().first(where:{$0.path==root})?.writable == true
    }
    public func authorizedPath(path: String) -> RemoteAuthorizedPath? {
        catalog.flatMap {SpacePaths.shared.authorizedPath(path:path,catalog:$0)}.map(RemoteAuthorizedPath.init)
    }
}
public struct ClientDirectoryPage: Identifiable {
    public var id: Int { number }
    public let number: Int
    public let items: [RemoteNode]
    public let hasMore: Bool
    public let local: Bool
    public let observedAt: Date
}
public func albumTotalCount(known:Int,loaded:Int,unfiltered:Bool,hasMore:Bool)->Int {
    Int(ClientAlbumPresentation.shared.totalCount(knownCount:Int32(clamping:known),loadedCount:Int32(clamping:loaded),unfiltered:unfiltered,hasMore:hasMore))
}
public func taskStateMatches(_ state:String,filter:String)->Bool {ClientTaskPresentation.shared.matches(state:state,filter:filter)}
public func directorySizeText(_ bytes:Int64) -> String { ClientStorageCapacity.shared.format(bytes:bytes) }

public struct RemoteNode: Identifiable, Hashable, Codable {
    public let id: String
    public var name: String
    public var path: String
    public let directory: Bool
    public let mime: String
    public let size: Int64?
    public let modified: String
    public var revision: String? = nil
    public var parentID: String? = nil
    public var created: String? = nil
    public var taken: String? = nil
    public var thumbnailPath: String? = nil
    public var motionPhoto: Bool? = nil
    public var nodeKind: String? = nil
    public var favorite: Bool = false
    public var durationMillis: Int64? = nil
    public var width: Int? = nil
    public var height: Int? = nil
    public var childCount: Int64? = nil
    public private(set) var favoriteReference: String? = nil
    public var readPath: String { favoriteReference ?? path }
    public var storageReference: String? { SpacePaths.shared.storageReference(path:path,nodeId:id) }
    public var formatLabel: String? { ClientFileFormat.shared.label(name:name,mime:mime) }
    public var image: Bool { ClientMediaRules.shared.image(name: name, mime: mime) }
    public var video: Bool { ClientMediaRules.shared.video(name: name, mime: mime) }
    public var playable: Bool { ClientMediaRules.shared.playable(name: name, mime: mime) }
}

public struct LocalPreviewEntry: Identifiable {
    fileprivate let value: CachedPreview
    public var id: String { value.path.value }
    public var name: String { value.name }
    public var bytes: Int64 { value.bytes }
}

public struct ClientStorageEntry: Identifiable {
    public var id: String { path }; public let name: String; public let path: String
}
public struct ClientStorageDeviceInfo: Identifiable {
    let sharedDevice: ClientStorageDevice
    public let id: String; public let name: String; public let total: Int64; public let available: Int64; public let entries: [ClientStorageEntry]
    public var totalCapacity: String { ClientStorageCapacity.shared.format(bytes: total) }
    public var usedCapacity: String { ClientStorageCapacity.shared.used(totalBytes: total, availableBytes: available) }
}
public final class StorageBrowserPresentation {
    private let state = ClientStorageBrowser()
    public init() {}
    public var grid: Bool { state.grid }
    public func toggleLayout() { state.toggleLayout() }
    public func ordered(_ devices: [ClientStorageDeviceInfo]) -> [ClientStorageDeviceInfo] {
        let byID = Dictionary(uniqueKeysWithValues: devices.map { ($0.id,$0) })
        return state.ordered(devices:devices.map(\.sharedDevice)).compactMap { byID[$0.id] }
    }
}
public struct RemoteAlbum: Identifiable {
    public let id: String
    public let name: String
    public var count: Int
    public var cover: RemoteNode? = nil
    public var uploadDirectory: String? = nil
    public let collectionNames: String
    fileprivate init(_ value: ClientAlbum) {
        collectionNames=value.collectionNames
        id=value.id; name=value.name; count=Int(value.count)
        cover=value.cover.map(RemoteNode.init); uploadDirectory=value.uploadDirectory
    }
}
public struct RemoteCollection: Identifiable {
    fileprivate let shared: ClientCollection
    public var id: String { shared.id }
    public var name: String { shared.name }
    public var count: Int { shared.albumIds.count }
    public var covers: [RemoteNode] { shared.covers.map(RemoteNode.init) }
    public var revision: Int64 { shared.revision }
}

public struct RemoteCollectionDraft {
    fileprivate var shared: CollectionDraft
    public init(_ collection: RemoteCollection? = nil) {
        shared = collection?.shared.edit() ?? AlbumCollections.shared.create()
    }
    public var name: String {
        get { shared.name }
        set { shared = shared.renamed(value: newValue) }
    }
    public var members: [String] { shared.albumIds }
    public var iconOnly: Bool { shared.iconOnly }
    public var coverID: String? { shared.cover?.itemId }
    public mutating func toggle(_ id: String) { shared = shared.toggle(albumId:id) }
    public mutating func move(_ id: String, by delta: Int) { shared = shared.move(albumId:id,delta:Int32(delta)) }
    public mutating func automatic() { shared = shared.automatic() }
    public mutating func icon() { shared = shared.icon() }
    public mutating func select(_ file: RemoteNode) {
        shared = shared.selectReference(path:file.path,itemId:file.id)
    }
}

public struct RemoteLibrary {
    public let items: [RemoteAlbum]
    public let collections: [RemoteCollection]
    public let page: Int
    public let hasMore: Bool
    public let supported: Bool
    fileprivate init(_ value: ClientLibrary) {
        items = value.items.map(RemoteAlbum.init)
        collections = value.collections.map(RemoteCollection.init)
        page=Int(value.page); hasMore=value.hasMore; supported=value.supported
    }
}

public struct RemoteSearchHit: Identifiable {
    public var id: String { file?.id ?? album?.id ?? "" }
    public let file: RemoteNode?
    public let album: RemoteAlbum?
    public let excerpt: String?
    public init(file: RemoteNode?, album: RemoteAlbum? = nil, excerpt: String? = nil) {
        self.file=file;self.album=album;self.excerpt=excerpt
    }
}
public struct RemoteSearchGroup: Identifiable {
    public var id: String { scope }
    public let scope: String
    public var items: [RemoteSearchHit]
    public let page: Int
    public let hasMore: Bool
    public let failed: Bool
}
public struct ClientAlbumMediaPage { public let items: [RemoteNode]; public let nextPage: Int?; public let lastSourcePage: Int }
public struct ClientFileWindow { public let items: [RemoteNode]; public let page: Int; public let hasMore: Bool }
public struct ClientAlbumWindow { public let items: [RemoteAlbum]; public let page: Int; public let hasMore: Bool }
public struct ClientTaskPage { public let items:[ClientDownloadTask]; public let hasMore:Bool; public let backupActions:[String]; public let historyIDs:[String]; public let backupStates:[String]; public let activeCount:Int }
public struct ClientPage<T> { public let items: [T]; public let hasMore: Bool }
public struct ClientImage { public let image: UIImage; public let offlineAvailable: Bool }

extension ServiceCandidate {
    init(_ value: ClientEndpoint) {
        self.init(url: URL(string: value.address)!, lan: value.lan, expectedDeviceID: value.expectedDeviceId, relayed: value.connectionPath == .relay, tailcat: value.transport == .tailcat)
    }
    var shared: ClientEndpoint { ClientEndpoint(address: url.absoluteString, lan: lan, expectedDeviceId: expectedDeviceID, connectionPath: tailcat ? .unknown : relayed ? .relay : .direct, transport: tailcat ? .tailcat : .http) }
}
extension ClientAccount {
    func sameSession(as other: ClientAccount?) -> Bool {
        guard let other else { return false }
        return deviceID == other.deviceID && userID == other.userID && generation == other.generation
    }

    init(_ value: ClientSession) {
        deviceID = value.deviceId; userID = value.userId; userName = value.userName
        displayName = value.displayName; serverName = value.presentation.serverName
        candidate = ServiceCandidate(value.candidate); generation = UUID(uuidString: value.generation)!
        offline = value.offline
    }
}
extension RemoteNode {
    static func favoriteEntry(_ value: FsNode) -> RemoteNode {
        var node = RemoteNode(value)
        if node.id != node.path { node.favoriteReference = node.storageReference }
        return node
    }
    init(_ node: FsNode) {
        self.init(id: node.id, name: node.name, path: node.path.value, directory: node.kind == .directory,
                  mime: node.mimeType ?? "", size: node.sizeBytes?.int64Value, modified: node.modifiedAt ?? "",
                  revision: node.revision, parentID: node.parentId, created: node.createdAt, taken: node.takenAt,
                  thumbnailPath: node.thumbnailPath?.value, motionPhoto: node.motionPhoto, nodeKind: node.kind.name.lowercased(),
                  favorite: node.favorite, durationMillis: node.durationMillis?.int64Value,
                  width: node.width?.intValue, height: node.height?.intValue, childCount:node.childCount?.int64Value)
    }
}
func clientError(_ error: Error) -> Error {
    if let failure = (error as NSError).kotlinException as? ClientException { return ClientFailure(failure.code, failure.detail) }
    if let failure = (error as NSError).kotlinException as? IosFsException { return ClientFailure(failure.code) }
    return error
}

public typealias ClientFeedbackController = MobileShared.ClientFeedbackController
public typealias ClientFeedbackState = MobileShared.ClientFeedbackState

/// Swift presentation facade. Authentication, routing, FS and all transfer IO live in KMP.
@MainActor
public final class RemoteClientService {
    private var activeFileShares:Set<URL>=[]
    private let nativePlatform: NativePlatformServices
    func makeRecordingPlayer() -> RemoteMediaPlayer { RemoteMediaPlayer(platform: nativePlatform) }
    let syncPicker = SyncDirectoryPicker()
    private let backend: IosRemoteClient
    private let configuration: MobileClientConfiguration
    public private(set) var account: ClientAccount?
    public var verifiedSession: Bool { backend.recoveryState == .verified }
    public var onCachedSessionVerified: ((ClientAccount) -> Void)?
    public var onConnectionChanged: ((ClientAccount?, ServiceCandidate?) -> Void)?
    var discoveryBackend: IosDiscovery { backend.discovery }
    public func miniOpenFailed(id:String,error:Error) {backend.miniOpenFailed(id:id,code:(clientError(error) as? ClientFailure)?.code ?? "mini_open_failed")}
    public func observeP2p(session: UUID, changed: (P2pConnectionState) -> Void) async {
        for await state in backend.p2pConnectionStates(expectedSession: session.uuidString) {
            guard !Task.isCancelled, account?.generation == session else { return }
            changed(state)
        }
    }
    @discardableResult
    public func setP2pAuthorization(_ enabled: Bool, expectedSession: UUID? = nil) async throws -> P2pConnectionState {
        let session = try readSession(expectedSession)
        let result = try await call { try await backend.setP2pAuthorization(enabled: enabled, expectedSession: session.uuidString) }
        _ = try readSession(session)
        return result
    }
    public func connectionAddresses(refresh: Bool) async throws -> NasAddresses? {
        do { return try await backend.addresses(refresh: refresh) } catch { throw clientError(error) }
    }
    public func editConnectionAddress(_ url: String, enabled: Bool) async throws -> NasAddresses {
        do { return try await backend.editAddress(url: url, enabled: enabled) } catch { throw clientError(error) }
    }
    public func prepareShare() async throws -> NasShareResult {
        do { return try await backend.prepareShare() }
        catch { throw clientError(error) }
    }
    public func refreshConnection() async { try? await backend.refreshConnection() }
    public var onDownloadFailed: ((String) -> Void)?
    public var onDownloadProblemsCleared: (() -> Void)?
    public var onAlbumResult: ((UUID,String,String) -> Void)?
    public var onBackgroundRecordingCompleted: ((UUID) -> Void)?
    public var onAuthorizationRequired: ((ClientAccount, String) -> Void)?
    init(platform: NativePlatformServices, configuration: MobileClientConfiguration) {
        self.configuration = configuration
        nativePlatform = platform
        IosLivePhotoSupport.shared.preparer = LivePhotoPreparation()
        backend = IosRemoteClient(storage: platform.storageBackend, logs: platform.backend)
        backend.configureSyncPicker(picker: syncPicker)
        if let brand = try? configuration.brand() {
            backend.configureConnectionMaintenance(cloudRPC: brand.cloudRPC?.absoluteString ?? "", serviceType: brand.serviceType)
        }
        backend.cachedSessionVerified = { [weak self] account in
            self?.onCachedSessionVerified?(ClientAccount(account))
        }
        backend.connectionChanged = { [weak self] session, endpoint in
            guard let self else { return }
            var candidate = endpoint.map(ServiceCandidate.init)
            if candidate?.tailcat == true { candidate?.tailcatPath = self.backend.activeTailcatPath }
            self.onConnectionChanged?(session.map(ClientAccount.init), candidate)
        }
        backend.downloadProblemsCleared = { [weak self] in self?.onDownloadProblemsCleared?() }
        backend.downloadFailed = { [weak self] id in self?.onDownloadFailed?(id) }
        backend.albumImportPublished = { [weak self] generation,id,result in
            guard let self, let owner = UUID(uuidString:generation), self.account?.generation == owner else { return }
            self.onAlbumResult?(owner,id,result)
        }
        backend.backgroundRecordingCompleted = { [weak self] generation in
            guard let self, let owner = UUID(uuidString: generation), self.account?.generation == owner else { return }
            self.onBackgroundRecordingCompleted?(owner)
        }
        backend.authorizationRequired = { [weak self] value, state in
            self?.onAuthorizationRequired?(ClientAccount(value), state)
        }
    }
    public func miniAppOrder(session:UUID,edited:[String]?=nil) async throws -> [String] {
        let available = defaultMiniAppOrder
        return try await call {try await backend.miniAppOrder(expectedSession:session.uuidString,edited:edited,available:available)}
    }
    public var defaultMiniAppOrder:[String] { MiniAppOrder.shared.defaults }
    public func moveMiniApp(_ ids:[String],id:String,to:Int)->[String] {
        MiniAppOrder.shared.move(ids:ids,id:id,destination:Int32(to))
    }
    func miniResources(id: String, action: String) async throws -> IosRemoteClient.MiniResources {
        try await call { try await backend.miniResources(id: id, action: action) }
    }
    public func openLicensing(session: UUID) async throws -> ServerLicenseController {
        try await call { try await backend.licenseController(expectedSession: session.uuidString) }
    }
    public func openUpdates(session: UUID) async throws -> ServerUpdateController {
        try await call { try await backend.updateController(expectedSession: session.uuidString) }
    }
    public func openFeedback() async throws -> ClientFeedbackController {
        try await call { try await backend.feedback(appCloud: configuration.brand().cloudRPC?.absoluteString ?? "") }
    }
    public func openOffline(for expected: ClientAccount) throws -> ClientAccount {
        // The selected session can be awaiting reauthentication without a live connection.
        guard expected.sameSession(as: (backend.currentSession ?? backend.recoveryAccount).map(ClientAccount.init))
        else { throw ClientFailure("session_closed") }
        return try openOffline()
    }
    public func openOffline() throws -> ClientAccount {
        do { let value = ClientAccount(try backend.openOffline()); account = value; return value }
        catch { account = backend.currentSession.map(ClientAccount.init); throw clientError(error) }
    }
    public var backupScanning: Bool { backend.backupScanning }
    public var backupHeadline: String? { backend.backupHeadline }
    public func savePhotoBackupNetwork(wifiOnly: Bool, session: UUID) async throws {
        do { try await backend.savePhotoBackupNetwork(wifiOnly: wifiOnly, expectedSession: session.uuidString) }
        catch { throw clientError(error) }
    }
    public func localBackupAutomatic(session: UUID) async throws -> Bool {
        do { return try await backend.localBackupAutomatic(expectedSession: session.uuidString).boolValue }
        catch { throw clientError(error) }
    }
    public func automaticBackupEnabled() async throws -> Bool {do {return try await backend.automaticBackupEnabled().boolValue} catch {throw clientError(error)}}
    public func runBackupBackgroundWindow() async throws {do {try await backend.runBackupBackgroundWindow()} catch {throw clientError(error)}}
    public func startBackup() async throws {do {try await backend.startBackup()} catch {throw clientError(error)}}
    public func controlBackup(_ action:String) async throws {do {try await backend.controlBackup(action:action)} catch {throw clientError(error)}}
    public func backupStatus() async throws -> BackupStatus {do {return try await backend.backupStatus()} catch {throw clientError(error)}}
    public func backupConfiguration() async throws -> BackupConfiguration {
        do {return try await backend.backupConfiguration()} catch {throw clientError(error)}
    }
    public func selectBackupTag(_ tag:String) async throws -> BackupConfiguration {
        do {return try await backend.selectBackupTag(tag:tag)} catch {throw clientError(error)}
    }
    public func saveBackupConfiguration(root:String,albums:[String],automatic:Bool,chargingOnly:Bool) async throws -> BackupConfiguration {
        do {return try await backend.saveBackupConfiguration(root:root,albums:albums,automatic:automatic,chargingOnly:chargingOnly)} catch {throw clientError(error)}
    }
    @available(*, deprecated, message: "Use savePhotoBackupNetwork to change the account preference separately.")
    public func saveBackupConfiguration(root:String,albums:[String],wifiOnly _:Bool,automatic:Bool,chargingOnly:Bool) async throws -> BackupConfiguration {
        try await saveBackupConfiguration(root:root,albums:albums,automatic:automatic,chargingOnly:chargingOnly)
    }
    public var serverUpdatePlanBadge: String? { backend.serverInfo?.updatePlanBadge }
    public var serverName: String? { backend.serverInfo?.displayName }
    public var serverVersion: String? { backend.serverInfo?.serverVersion }
    public var personalRoot: String? { backend.personalRoot }
    public var needsPasswordChange: Bool { backend.needsPasswordChange }
    public var recoveryAccount: ClientAccount? { backend.recoveryAccount.map(ClientAccount.init) }
    public func bootstrap(_ candidate: ServiceCandidate) async throws -> (candidate: ServiceCandidate, name: String, step: String, updatePlanBadge: String?, serverVersion: String, trialOnPersonalSpace: Bool, trialDays: Int?) {
        let result = try await call { try await backend.bootstrap(candidate: candidate.shared) }
        return (ServiceCandidate(result.candidate), result.server.displayName, result.step.name, result.server.updatePlanBadge, result.server.serverVersion, result.trialOnPersonalSpace, result.trialDays?.intValue)
    }
    public func register(_ candidate: ServiceCandidate, name: String, password: String, confirmation: String) async throws {
        try await call {
            try await backend.register(candidate: candidate.shared, name: name, password: password, confirmation: confirmation)
        }
    }
    public func browseDirectories(path: String?, offset: Int = 0, expectedSession: UUID? = nil) async throws -> (path: String?, parent: String?, entries: [(name: String, path: String)], next: Int?) {
        let session = try readSession(expectedSession)
        let result = try await call { try await backend.browseDirectories(path: path, offset: Int32(offset), expectedSession: session.uuidString) }
        try Task.checkCancellation()
        _ = try readSession(session)
        return (result.path, result.parent, result.entries.map { ($0.name, $0.path) }, result.nextOffset?.intValue)
    }
    public func personalSetupNeedsRefresh(session: UUID) -> Bool {
        backend.personalSetupNeedsRefresh(expectedSession: session.uuidString)
    }
    public func personalSetupTargetLocked(session: UUID) -> Bool {
        backend.personalSetupTargetLocked(expectedSession: session.uuidString)
    }
    public func initialize(parent: String, directoryName: String, nickname: String?, expectedSession: UUID? = nil) async throws {
        let session = try readSession(expectedSession)
        try await call { try await backend.initialize(parent: parent, directoryName: directoryName, nickname: nickname, expectedSession: session.uuidString) }
        try acceptPersonalSetup(session)
    }
    public func initializeExisting(existingRoot: String, nickname: String?, expectedSession: UUID) async throws {
        let session = try readSession(expectedSession)
        try await call { try await backend.initializeExisting(existingRoot: existingRoot, nickname: nickname, expectedSession: session.uuidString) }
        try acceptPersonalSetup(session)
    }
    private func acceptPersonalSetup(_ session: UUID) throws {
        try Task.checkCancellation()
        _ = try readSession(session)
        guard let refreshed = backend.currentSession.map(ClientAccount.init), refreshed.sameSession(as: account) else {
            throw ClientFailure("session_closed")
        }
        account = refreshed
    }
    public func changePassword(old: String, replacement: String) async throws {
        guard let owner = account, isCurrentSession(owner) else { throw ClientFailure("session_closed") }
        try await call { try await backend.changePassword(old: old, replacement: replacement) }
        guard isCurrentSession(owner) else { throw ClientFailure("session_closed") }
        disconnect()
    }
    public func storageDevices(expectedSession:UUID? = nil) async throws -> [ClientStorageDeviceInfo] {
        let session=try readSession(expectedSession)
        let result=try await call { try await backend.storageDevices(expectedSession:session.uuidString).map { device in
            ClientStorageDeviceInfo(sharedDevice:device, id:device.id, name:device.name, total:device.totalBytes, available:device.availableBytes,
                entries:device.entries.map { ClientStorageEntry(name:$0.name,path:$0.path) })
        } }
        guard account?.generation==session else {throw ClientFailure("session_closed")}
        return result
    }
    public static func withinDirectory(path:String,directory:String) -> Bool {
        SpacePaths.shared.withinDirectory(path:path,directory:directory)
    }
    private func readSession(_ expected: UUID?) throws -> UUID {
        guard let current = account?.generation, expected == nil || expected == current else { throw ClientFailure("session_closed") }
        return current
    }
    public func search(text: String, scope: String?, page: Int = 1, expectedSession: UUID? = nil) async throws -> [RemoteSearchGroup] {
        let session = try readSession(expectedSession)
        let result = try await call { try await backend.search(text:text,scope:scope,page:Int32(page),expectedSession:session.uuidString).map { group in
            RemoteSearchGroup(scope:group.scope.wire, items:group.items.map { hit in
                RemoteSearchHit(file:hit.file.map(RemoteNode.init),album:hit.album.map {
                    RemoteAlbum($0)
                },excerpt:hit.excerpt)
            },page:Int(group.page),hasMore:group.hasMore,failed:group.failed)
        } }
        try Task.checkCancellation(); _ = try readSession(session); return result
    }
    public func searchHistory(expectedSession: UUID? = nil) async throws -> [String] {
        let session = try readSession(expectedSession)
        let result = try await call { try await backend.searchHistory(expectedSession:session.uuidString) }
        try Task.checkCancellation(); _ = try readSession(session); return result
    }
    public func removeSearchHistory(_ term: String, expectedSession: UUID? = nil) async throws {
        let session = try readSession(expectedSession)
        try await call { try await backend.removeSearchHistory(term:term,expectedSession:session.uuidString) }
        try Task.checkCancellation(); _ = try readSession(session)
    }
    public func clearSearchHistory(expectedSession: UUID? = nil) async throws {
        let session = try readSession(expectedSession)
        try await call { try await backend.clearSearchHistory(expectedSession:session.uuidString) }
        try Task.checkCancellation(); _ = try readSession(session)
    }
    func openMini(id:String,locale:String,resources:IosRemoteClient.MiniResources,recordings: IosRecordingPresenter? = nil) throws -> String {
        do { return try backend.openMini(id:id,locale:locale,resources:resources,recordings:recordings) } catch { throw clientError(error) }
    }
    public func miniRequest(handle:String,request:String) async throws -> String {
        try await call { try await backend.miniRequest(handle:handle,request:request) }
    }
    public func closeMini(handle:String) { backend.closeMini(handle:handle) }
    public func cancelOperations() { backend.cancelOperations() }
    func close() { backend.close(); account = nil }
    public func disconnect() { backend.disconnect(); account = nil }
    public func selectedAccountPresentation() async throws -> ClientAccount? {
        try await call { try await backend.selectedAccountPresentation().map(ClientAccount.init) }
    }
    public func savedAccounts() async throws -> [ClientAccount] {
        try await call { try await backend.accounts().map(ClientAccount.init) }
    }
    public func savedDirectory() async throws -> (computers: [IosSavedComputer], accounts: [ClientAccount]) {
        let snapshot = try await call { try await backend.savedDirectory() }
        return (snapshot.computers, snapshot.accounts.map(ClientAccount.init))
    }
    public func prepareRemoval(deviceID: String, userID: String?) async throws -> IosRemovalReview {
        try await call { try await backend.prepareRemoval(deviceId: deviceID, userId: userID) }
    }
    public func saveRemovalFiles(_ request: IosRemovalReview, directory: URL) async throws -> IosRemovalReview {
        try await call { try await backend.saveRemovalFiles(request: request, directory: directory) }
    }
    public func confirmRemoval(_ request: IosRemovalReview, stopPending: Bool) async throws -> IosRemovalOutcome {
        let owner = account
        let result = try await call { try await backend.confirmRemoval(request: request, stopPending: stopPending) }
        if let owner, account?.generation == owner.generation, owner.deviceID == request.deviceId,
           result.disconnectedUsers.contains(owner.userID) || result.removedUsers.contains(owner.userID) {
            account = nil
        }
        return result
    }
    public func restore(deviceID: String? = nil, userID: String? = nil) async throws -> ClientAccount? {
        try Task.checkCancellation()
        account = nil
        let restored = try await call { try await backend.restore(deviceId: deviceID, userId: userID) }
        try Task.checkCancellation()
        guard let restored else { return nil }
        return try acceptSession(ClientAccount(restored), deviceID: deviceID, userID: userID)
    }
    public func signOut() async throws {
        let owner = account?.generation
        defer { if account?.generation == owner { account = nil } }
        try await call { try await backend.signOut() }
    }
    public func resolve(name: String, code: String, imported: NasConnectionImport? = nil) async throws -> [ServiceCandidate] {
        do {
            return try await call {
                if let imported { return try await backend.resolveImported(imported: imported).map(ServiceCandidate.init) }
                return try await backend.resolve(cloudRPC: configuration.brand().cloudRPC?.absoluteString ?? "", name: name, code: code).map(ServiceCandidate.init)
            }
        } catch let failure as ClientFailure where ["feedback_cloud_failed", "feedback_cloud_rejected", "no_candidates"].contains(failure.code) {
            throw ClientFailure(imported == nil ? "access_lookup_failed" : "network_failed")
        }
    }
    private func credentialLogin(_ operation: () async throws -> ClientAccount) async throws -> ClientAccount {
        try Task.checkCancellation()
        do { return try await call(operation) }
        catch let failure as ClientFailure where failure.code == "unauthenticated" {
            throw ClientFailure("invalid_login_credentials")
        }
    }
    // The Kotlin transition may finish before Swift resumes on the main actor.
    // Do not publish an older result over another login, logout or cancellation.
    private func acceptSession(_ value: ClientAccount, deviceID: String?, userID: String? = nil) throws -> ClientAccount {
        try Task.checkCancellation()
        guard deviceID == nil || value.deviceID == deviceID, userID == nil || value.userID == userID else {
            throw ClientFailure("identity_mismatch")
        }
        guard let current = backend.currentSession.map(ClientAccount.init), current.sameSession(as: value) else {
            throw ClientFailure("session_closed")
        }
        account = current
        return current
    }
    func isCurrentSession(_ owner: ClientAccount) -> Bool {
        owner.sameSession(as: account) && owner.sameSession(as: backend.currentSession.map(ClientAccount.init))
    }
    public func login(_ candidate: ServiceCandidate, name: String, password: String) async throws -> ClientAccount {
        let value = try await credentialLogin { ClientAccount(try await backend.login(candidate: candidate.shared, name: name, password: password)) }
        return try acceptSession(value, deviceID: candidate.expectedDeviceID)
    }
    public func loginSavedAccount(_ saved: ClientAccount, candidate: ServiceCandidate, password: String) async throws -> ClientAccount {
        guard candidate.expectedDeviceID == saved.deviceID else { throw ClientFailure("identity_mismatch") }
        let value = try await credentialLogin { ClientAccount(try await backend.loginSavedAccount(deviceId: saved.deviceID,
            userId: saved.userID, candidate: candidate.shared, password: password)) }
        return try acceptSession(value, deviceID: saved.deviceID, userID: saved.userID)
    }
    public func directory(path: String, page: Int, options: RemoteDirectoryOptions = .init(), expectedSession: UUID? = nil,
                          update: (ClientDirectoryPage?, String?, Bool, Bool) -> Void) async throws {
        try await directory(path:path,page:page,options:options,expectedSession:expectedSession,reference:nil,update:update)
    }
    /// A saved folder still reads by item ID when the user changes ordering or pages.
    public func directory(path:String,page:Int,options:RemoteDirectoryOptions,expectedSession:UUID?,reference:RemoteNode?,
                          update:(ClientDirectoryPage?,String?,Bool,Bool)->Void) async throws {
        let generation = try readSession(expectedSession)
        var target=path
        if let reference {
            guard reference.directory,reference.path==path,let item=reference.storageReference,
                  account?.offline==false else {throw ClientFailure("media_unavailable")}
            try Task.checkCancellation()
            let actual=try await stat(path:item)
            try Task.checkCancellation()
            _ = try readSession(generation)
            guard actual.directory,actual.id==reference.id,actual.path==path,account?.offline==false else {throw ClientFailure("media_unavailable")}
            target=item
        }
        for await state in backend.directory(path:target,page:Int32(page),sortBy:options.sort.rawValue,descending:options.descending,
                                            includeHidden:options.includeHidden,expectedSession:generation.uuidString,foldersFirst:options.foldersFirst) {
            try Task.checkCancellation()
            guard account?.generation == generation else {throw CancellationError()}
            if reference != nil {
                if state.local && state.refreshing {continue}
                guard account?.offline==false,!state.local,state.directory != nil else {
                    throw ClientFailure(state.errorCode ?? "media_unavailable")
                }
            }
            let snapshot = state.directory.map { directory in
                let items=reference == nil ? directory.entries.map(RemoteNode.init) : directory.entries.map(RemoteNode.favoriteEntry)
                return ClientDirectoryPage(number:Int(directory.page),items:items,hasMore:directory.hasMore,
                    local:state.local,observedAt:Date(timeIntervalSince1970:Double(state.observedAtEpochMillis)/1000))
            }
            if reference != nil,let snapshot,!snapshot.items.allSatisfy({Self.containingDirectory($0.path)==path}) {
                throw ClientFailure("media_unavailable")
            }
            update(snapshot,state.errorCode,state.refreshing,state.cacheSaved)
        }
    }
    public func stat(path: String) async throws -> RemoteNode { try await call { RemoteNode(try await backend.stat(path: path)) } }
    public func videoPlayer(path: String, motion: Bool) async throws -> RemoteMediaPlayer {
        let source = try await call { try await backend.videoSource(path: path, motionVideo: motion) }
        let resource = makeRecordingPlayer()
        resource.load(video: source)
        return resource
    }
    public func cachedMedia(path: String) async throws -> CachedMediaFile {
        try await call { try await backend.contentFile(path:path,thumbnail:false,localOnly:true,refresh:false) }
    }
    public func media(path: String, motionVideo: Bool = false) async throws -> RemoteContent {
        try await call { try await backend.media(path: path, motionVideo: motionVideo) }
    }
    public static func supportsTextPreview(name:String, size:Int64?) -> Bool {
        ClientDocumentPreview.shared.supports(name:name) && (size ?? 0) <= Int64(ClientDocumentPreview.shared.maxBytes)
    }
    public func textPreview(path:String,name:String) async throws -> String {
        try await call { try await backend.textPreview(path:path,name:name) }
    }
    public func download(path: String, refresh: Bool = false, fileName: String? = nil) async throws -> URL {
        return try await call { URL(fileURLWithPath: try await backend.download(path: path, refresh: refresh, fileName:fileName)) }
    }
    public static func opensExternally(_ node: RemoteNode) -> Bool {
        ExternalDocument.shared.isWebFile(name:node.name,mime:node.mime)
    }
    public static func opensExternally(_ file: URL) -> Bool {
        ExternalDocument.shared.isWebFile(name:file.lastPathComponent,mime:nil)
    }
    public func downloadReceipt(_ id:String, session:UUID) async throws -> String {
        _ = try readSession(session)
        let phase = try await call { try await backend.downloadReceipt(id:id) }
        _ = try readSession(session)
        return phase
    }
    public static func localPreview(_ node: RemoteNode) -> Bool {
        PreviewFiles.shared.automatic(name: node.name, mime: node.mime)
    }
    public func preparePreview(_ node: RemoteNode, localOnly: Bool, refresh: Bool = false, expectedSession: UUID) async throws -> URL {
        _ = try readSession(expectedSession)
        let file = try await call {
            URL(fileURLWithPath: try await backend.previewCopy(path: node.readPath, name: node.name,
                bytes: node.size.map { KotlinLong(longLong: $0) }, modified: node.modified.isEmpty ? nil : node.modified,
                localOnly: localOnly, refresh: refresh, expectedSession: expectedSession.uuidString))
        }
        activeFileShares.insert(file)
        do {
            try Task.checkCancellation()
            _ = try readSession(expectedSession)
            return file
        } catch {
            releaseFileShare(file)
            throw error
        }
    }
    public func previewFiles(path: String? = nil, expectedSession: UUID) async throws -> [LocalPreviewEntry] {
        _ = try readSession(expectedSession)
        let items = try await call { try await backend.previewEntries(path: path, expectedSession: expectedSession.uuidString) }
        try Task.checkCancellation()
        _ = try readSession(expectedSession)
        return items.map { LocalPreviewEntry(value: $0) }
    }
    public func removePreview(_ item: LocalPreviewEntry, expectedSession: UUID) async throws -> Int64 {
        _ = try readSession(expectedSession)
        let removed = try await call { try await backend.removePreview(entry: item.value, expectedSession: expectedSession.uuidString) }
        try Task.checkCancellation()
        _ = try readSession(expectedSession)
        return removed.int64Value
    }
    public static func showPreviewNavigation(index: Int, count: Int, hasMore: Bool) -> Bool {
        ClientMediaRules.shared.showPreviewNavigation(index:Int32(index),count:Int32(count),hasMore:hasMore)
    }
    public static func downloadNotificationTarget(_ account: ClientAccount) -> String? {
        TaskNotificationRoute.shared.encode(deviceId:account.deviceID,userId:account.userID)
    }
    public static func downloadNotificationDecision(target: String, account: ClientAccount?, settled: Bool, canOpen: Bool) -> String {
        TaskNotificationRoute.shared.decide(target:target,currentDeviceId:account?.deviceID,currentUserId:account?.userID,
            restorationSettled:settled,canOpen:canOpen).name
    }
    public func importAlbums(_ albums:[RemoteAlbum], expectedSession:UUID) async throws -> (id:String, skipped:Bool) {
        let session = try readSession(expectedSession)
        let receipt = try await call {
            try await backend.importAlbums(ids:albums.map(\.id), names:albums.map(\.name), expectedSession:session.uuidString)
        }
        _ = try readSession(expectedSession)
        let skipped = receipt.hasPrefix("partial:")
        return (skipped ? String(receipt.dropFirst(8)) : receipt,skipped)
    }
    public func downloadAlbum(id:String,name:String) async throws {
        _ = try await call {try await backend.downloadAlbum(id:id,name:name)}
    }
    public func enqueueDownload(path: String, directory: Bool = false, fileName: String? = nil) async throws -> String {
        try await call { try await backend.enqueueDownload(path:path,directory:directory,fileName:fileName) }
    }
    public func controlDownload(id: String, action: String, expectedSession: UUID? = nil) async throws {
        let session = try readSession(expectedSession)
        try await call { try await backend.controlDownload(id:id,action:action,expectedSession:session.uuidString) }
    }
    public func removeTaskHistory(_ ids:[String], filter:String, kind:String, expectedSession:UUID) async throws {
        let session = try readSession(expectedSession)
        try await call { try await backend.removeTaskHistory(ids:ids,filter:filter,kind:kind,expectedSession:session.uuidString) }
    }
    public func downloadTasks(page: Int, filter: String, kind:String = "all") async throws -> ClientTaskPage {
        let result = try await call { try await backend.downloadTasks(page:Int32(page),filter:filter,kind:kind) }
        return ClientTaskPage(items:result.items.map { ClientDownloadTask(id:$0.id,name:$0.name,path:$0.path,state:$0.state,file:$0.file.map { URL(fileURLWithPath:$0) },backup:$0.backup,photoAlbum:$0.photoAlbum,amount:$0.amount,failure:$0.failure,fraction:$0.fraction,kind:$0.kind) },hasMore:result.hasMore,backupActions:result.backupActions,historyIDs:result.historyIds,backupStates:result.backupStates,activeCount:Int(result.activeCount))
    }
    public func observeDownloads(changed: () async -> Void) async {
        for await _ in backend.downloadChanges() {
            if Task.isCancelled { return }
            await changed()
        }
    }
    public func observeUploadPublications(changed: (String, String?, String) async -> Void) async {
        for await result in backend.uploadPublicationChanges() {
            if Task.isCancelled { return }
            await changed(result.directory, result.albumId, result.taskId)
        }
    }
    public func setDownloadsForeground(_ active: Bool) { backend.setDownloadsForeground(active:active) }
    /// Own only the transient export returned for this system share. KMP handles IO/cache/access.
    public func prepareFileShare(path:String,fileName:String? = nil) async throws -> URL {
        let file=try await download(path:path,fileName:fileName)
        activeFileShares.insert(file)
        if Task.isCancelled {releaseFileShare(file);throw CancellationError()}
        return file
    }
    public func releaseFileShare(_ file:URL) {
        guard activeFileShares.remove(file) != nil else {return}
        // The set contains only URLs issued by KMP download, never caller supplied paths.
        let directory=file.deletingLastPathComponent()
        Task.detached(priority:.utility) {try? FileManager.default.removeItem(at:directory)}
    }
    public func upload(file: URL, destination: String, expectedSession: UUID? = nil, fileName: String? = nil) async throws {
        let session = try readSession(expectedSession)
        let allowed = file.startAccessingSecurityScopedResource()
        defer { if allowed { file.stopAccessingSecurityScopedResource() } }
        try await call { try await backend.upload(file: file.path, fileName: fileName ?? file.lastPathComponent, destination: destination, expectedSession: session.uuidString) }
    }
    public func uploadAlbum(file: URL, albumID: String, session: UUID) async throws {
        _ = try readSession(session)
        let allowed = file.startAccessingSecurityScopedResource()
        defer { if allowed { file.stopAccessingSecurityScopedResource() } }
        try await call { try await backend.uploadAlbum(file: file.path, fileName: file.lastPathComponent, albumId: albumID, expectedSession: session.uuidString) }
        _ = try readSession(session)
    }
    public func performFileBatch(paths:[String],action:String,destination:String="",keepBoth:Bool=false,expectedSession:UUID) async throws -> ClientFileBatchResult {
        func checkOwner() throws {
            try Task.checkCancellation()
            _ = try readSession(expectedSession)
            guard account?.offline == false,!needsPasswordChange else {throw ClientFailure("session_closed")}
        }
        try checkOwner()
        do {
            let result=try await call {try await backend.performFileBatch(paths:paths,action:action,destination:destination,keepBoth:keepBoth,expectedSession:expectedSession.uuidString)}
            try checkOwner()
            return ClientFileBatchResult(items:result.items.map {ClientFileBatchItem(path:$0.path,status:$0.status,code:$0.code,result:$0.result)})
        } catch {
            try checkOwner()
            throw error
        }
    }
    public func removeFile(path:String,permanent:Bool=false) async throws {try await call {try await backend.removeFile(path:path,permanent:permanent)}}
    @discardableResult public func createDirectory(parent:String,name:String) async throws -> RemoteNode {try await call {RemoteNode(try await backend.createDirectory(parent:parent,name:name))}}
    @discardableResult public func renameFile(path:String,name:String) async throws -> RemoteNode {try await call {RemoteNode(try await backend.renameFile(path:path,name:name))}}
    public static func taskActions(_ state:String)->[String] {ClientTaskPresentation.shared.actions(state:state)}
    public static func formatDisplayPath(root:String,segments:[String],nativeRoot:Bool) -> String {
        ClientPathDisplay.shared.format(root:root,segments:segments,nativeRoot:nativeRoot)
    }
    public static func displayNativePath(_ path:String)->String {SpacePaths.shared.nativeDisplay(nativePath:path)}
    public static func displayFilePath(_ path:String)->String {SpacePaths.shared.relativeDisplay(path:path)}
    public static var publicSpaceRoot:String {SpacePaths.shared.publicRoot()}
    public static func containingDirectory(_ path:String)->String? {SpacePaths.shared.parentFile(path:path)}
    public func currentRole(session:UUID) async throws -> RemoteAccountRole {
        guard let current=account,current.generation==session else {throw ClientFailure("session_closed")}
        let role=try await call {try await backend.currentRole(expectedSession:session.uuidString)}
        try Task.checkCancellation()
        guard account?.generation==session,account?.offline==current.offline else {throw ClientFailure("session_closed")}
        if role == .admin {return .admin}
        if role == .member {return .member}
        throw ClientFailure("invalid_response")
    }
    public func loadSpaceCatalog(session:UUID, cachedNavigation:Bool = false) async throws -> RemoteSpaceCatalog {
        guard let current=account,current.generation==session else {throw ClientFailure("session_closed")}
        let catalog:ClientSpaceCatalog?
        if current.offline || cachedNavigation {catalog=try await call {try await backend.offlineSpaceCatalog(expectedSession:session.uuidString)}}
        else {catalog=try await call {try await backend.onlineSpaceCatalog(expectedSession:session.uuidString)}}
        try Task.checkCancellation()
        guard account?.generation==session,account?.offline==current.offline else {throw ClientFailure("session_closed")}
        return RemoteSpaceCatalog(session:session,offline:current.offline,catalog:catalog)
    }
    public func directorySize(path:String,refresh:Bool,session:UUID) async throws -> Int64? {
        try await call { try await backend.directorySize(path:path,refresh:refresh,expectedSession:session.uuidString) }?.int64Value
    }
    public func containingLocation(path:String,session:UUID) async throws -> RemoteFileLocation? {
        let catalog=try await loadSpaceCatalog(session:session)
        return catalog.containingLocation(path:path)
    }
    public static func destinationAllowed(source:String,destination:String,moving:Bool)->Bool {
        FileTransferRules.shared.destinationAllowed(source:source,destination:destination,moving:moving)
    }
    public static func isDefiniteFileFailure(_ code:String)->Bool {
        FileBatchOperations.shared.isDefiniteFailure(code:code)
    }
    public func transferFile(source:String,destination:String,moving:Bool,keepBoth:Bool) async throws -> String {
        try await call {try await backend.transferFile(source:source,destination:destination,moving:moving,keepBoth:keepBoth)}
    }
    public func createDestination(parent:String,name:String) async throws -> RemoteNode {
        try await call {RemoteNode(try await backend.createDestination(parent:parent,name:name))}
    }
    public func trashKind(directory:String,expectedSession:UUID?=nil) async throws -> String {
        try Task.checkCancellation();let session=try readSession(expectedSession)
        guard account?.offline == false else {throw ClientFailure("not_cached")}
        let result=try await call {try await backend.trashKind(directory:directory,expectedSession:session.uuidString)}
        try Task.checkCancellation();_ = try readSession(session)
        guard account?.offline == false else {throw ClientFailure("session_closed")}
        return result
    }
    public func recentTransferDestination(sources: [String], moving: Bool, session: UUID) async throws -> [ClientStorageEntry]? {
        _ = try readSession(session)
        let rows = try await call {
            try await backend.recentTransferDestination(sources: sources, moving: moving, expectedSession: session.uuidString)
        }
        try Task.checkCancellation()
        _ = try readSession(session)
        return rows?.map { ClientStorageEntry(name: $0.name, path: $0.path) }
    }

    public func restoreDestinations(directory:String?,page:Int) async throws -> ClientPage<ClientStorageEntry> {
        let value=try await call {try await backend.restoreDestinations(directory:directory,page:Int32(page))}
        return ClientPage(items:value.items.map {ClientStorageEntry(name:$0.name,path:$0.path)},hasMore:value.hasMore)
    }
    public func trash(directory:String,page:Int,system:Bool=false,expectedSession:UUID?=nil) async throws -> ClientPage<ClientTrashItem> {
        try Task.checkCancellation();let session=try readSession(expectedSession)
        guard account?.offline == false else {throw ClientFailure("not_cached")}
        let result:ClientPage<ClientTrashItem>
        if system {
            let rows=try await call {try await backend.systemTrash(page:Int32(page),expectedSession:session.uuidString)}
            result=ClientPage(items:rows.items.map(ClientTrashItem.init),hasMore:rows.hasMore)
        } else {
            let rows=try await call {try await backend.trash(directory:directory,page:Int32(page),expectedSession:session.uuidString)}
            result=ClientPage(items:rows.items.map(ClientTrashItem.init),hasMore:rows.hasMore)
        }
        try Task.checkCancellation();_ = try readSession(session)
        guard account?.offline == false else {throw ClientFailure("session_closed")}
        return result
    }
    private func checkTrashWriteSession(_ expectedSession:UUID) throws {
        try Task.checkCancellation();_ = try readSession(expectedSession)
        guard account?.offline == false else {throw ClientFailure("session_closed")}
    }
    public func performTrashBatch(directory: String, items: [ClientTrashItem], system: Bool, restore: Bool,
                                  expectedSession: UUID, scopeActive: @escaping () -> Bool) async throws -> ClientFileBatchResult {
        try checkTrashWriteSession(expectedSession)
        guard !items.isEmpty, items.allSatisfy({ $0.systemTrash == system && (system || $0.backend != nil) }) else {
            throw ClientFailure("invalid_trash_entry")
        }
        let result = try await call {
            try await backend.performTrashBatch(directory: directory, entries: items.compactMap(\.backend),
                systemIds: system ? items.map(\.id) : [], restore: restore, expectedSession: expectedSession.uuidString,
                scopeActive: { KotlinBoolean(bool: scopeActive()) })
        }
        try checkTrashWriteSession(expectedSession)
        return ClientFileBatchResult(items: result.items.map { ClientFileBatchItem(path: $0.path, status: $0.status, code: $0.code, result: $0.result) })
    }
    public func restoreTrash(directory:String,item:ClientTrashItem,expectedSession:UUID) async throws -> String? {
        try checkTrashWriteSession(expectedSession)
        do {
            let result:String?
            if item.systemTrash {result=try await call {try await backend.restoreSystemTrash(id:item.id,destination:nil,expectedSession:expectedSession.uuidString)}}
            else if let entry=item.backend {result=try await call {try await backend.restoreTrash(directory:directory,entry:entry,expectedSession:expectedSession.uuidString)}}
            else {throw ClientFailure("invalid_trash_entry")}
            try checkTrashWriteSession(expectedSession)
            return result
        } catch {try checkTrashWriteSession(expectedSession);throw error}
    }
    public func deleteTrash(directory:String,item:ClientTrashItem,expectedSession:UUID) async throws {
        try checkTrashWriteSession(expectedSession)
        do {
            if item.systemTrash {try await call {try await backend.deleteSystemTrash(id:item.id,expectedSession:expectedSession.uuidString)}}
            else if let entry=item.backend {try await call {try await backend.deleteTrash(directory:directory,entry:entry,expectedSession:expectedSession.uuidString)}}
            else {throw ClientFailure("invalid_trash_entry")}
            try checkTrashWriteSession(expectedSession)
        } catch {try checkTrashWriteSession(expectedSession);throw error}
    }
    public func priorityProbe() async throws {
        let owner = account
        try await call { try await backend.priorityProbe() }
        try Task.checkCancellation()
        guard let owner, owner.sameSession(as: account),
              let current = backend.currentSession.map(ClientAccount.init), owner.sameSession(as: current)
        else { throw ClientFailure("session_closed") }
        account = current
    }
    public func refreshContent(path: String) async throws { _ = try await download(path: path, refresh: true) }
    public func fileFavorites(page: Int, expectedSession: UUID? = nil) async throws -> ClientPage<RemoteNode> {
        try Task.checkCancellation()
        let session = try readSession(expectedSession)
        guard account?.offline == false else {throw ClientFailure("not_cached")}
        let result = try await call { try await backend.fileFavorites(page:Int32(page),expectedSession:session.uuidString) }
        try Task.checkCancellation(); _ = try readSession(session)
        guard account?.offline == false else {throw ClientFailure("session_closed")}
        return ClientPage(items:result.items.map(RemoteNode.favoriteEntry),hasMore:result.hasMore)
    }
    public func verifyFavoriteFile(_ node: RemoteNode) async throws {
        guard let reference = node.favoriteReference else { return }
        let session = try readSession(nil)
        if account?.offline == true { return }
        try await call { try await backend.verifyFavoriteFile(reference:reference,expectedSession:session.uuidString) }
        try Task.checkCancellation()
        _ = try readSession(session)
    }
    public func favoriteDirectory(_ node: RemoteNode, page: Int, session: UUID) async throws -> ClientPage<RemoteNode> {
        _ = try readSession(session)
        let result = try await call {
            try await backend.favoriteDirectory(path:node.path,itemId:node.id,page:Int32(page),expectedSession:session.uuidString)
        }
        try Task.checkCancellation()
        _ = try readSession(session)
        return ClientPage(items:result.items.map(RemoteNode.favoriteEntry),hasMore:result.hasMore)
    }
    public func refreshFileFavorites(loadedPages: Int, expectedSession: UUID? = nil) async throws -> ClientFileWindow {
        try Task.checkCancellation()
        let session = try readSession(expectedSession)
        guard account?.offline == false else {throw ClientFailure("not_cached")}
        let result = try await call {try await backend.refreshFileFavorites(loadedPages:Int32(loadedPages),expectedSession:session.uuidString)}
        try Task.checkCancellation(); _ = try readSession(session)
        guard account?.offline == false else {throw ClientFailure("session_closed")}
        return ClientFileWindow(items:result.items.map(RemoteNode.favoriteEntry),page:Int(result.page),hasMore:result.hasMore)
    }
    public func setFileFavorite(path: String, selected: Bool) async throws {
        try await call { try await backend.setFileFavorite(path:path,selected:selected) }
    }
    public func reanalyzeMedia(reference: String?, albumID: String?, media: String,
                               recursive: Bool, expectedSession: UUID) async throws -> String {
        try Task.checkCancellation()
        _ = try readSession(expectedSession)
        let job = try await call {
            try await backend.reanalyzeMedia(reference:reference, albumId:albumID, media:media,
                                             recursive:recursive, expectedSession:expectedSession.uuidString)
        }
        try Task.checkCancellation()
        _ = try readSession(expectedSession)
        return job
    }
    public func createAlbum(name: String, expectedSession: UUID) async throws -> RemoteAlbum {
        _ = try readSession(expectedSession)
        let result = try await call { try await backend.createAlbum(name:name,expectedSession:expectedSession.uuidString) }
        try Task.checkCancellation(); _ = try readSession(expectedSession)
        return RemoteAlbum(result)
    }
    public func library(page: Int = 1, loadedPages: Int = 0, collectionID: String? = nil, expectedSession: UUID) async throws -> RemoteLibrary {
        _ = try readSession(expectedSession)
        let value = try await call {
            try await backend.library(page:Int32(page), loadedPages:Int32(loadedPages),
                collectionId:collectionID, expectedSession:expectedSession.uuidString)
        }
        try Task.checkCancellation(); _ = try readSession(expectedSession)
        return RemoteLibrary(value)
    }
    public func albumChoices(expectedSession: UUID) async throws -> [RemoteAlbum] {
        _ = try readSession(expectedSession)
        let result = try await call { try await backend.albumChoices(expectedSession:expectedSession.uuidString) }
        try Task.checkCancellation(); _ = try readSession(expectedSession)
        return result.map(RemoteAlbum.init)
    }
    public func saveCollection(_ draft: RemoteCollectionDraft, expectedSession: UUID) async throws -> RemoteCollection {
        _ = try readSession(expectedSession)
        let value = try await call { try await backend.saveCollection(draft:draft.shared,expectedSession:expectedSession.uuidString) }
        try Task.checkCancellation(); _ = try readSession(expectedSession)
        return RemoteCollection(shared:value)
    }
    public func removeCollection(_ collection: RemoteCollection, expectedSession: UUID) async throws {
        _ = try readSession(expectedSession)
        try await call { try await backend.removeCollection(collection:collection.shared,expectedSession:expectedSession.uuidString) }
        try Task.checkCancellation(); _ = try readSession(expectedSession)
    }
    public func importAlbumDirectory(_ node: RemoteNode, merged: Bool, track: Bool, visible: Bool,
                                     collectionID: String?, future: Bool, expectedSession: UUID) async throws {
        _ = try readSession(expectedSession)
        _ = try await call { try await backend.importAlbumDirectory(path:node.path,merged:merged,track:track,visible:visible,
            collectionId:collectionID,future:future,expectedSession:expectedSession.uuidString) }
        try Task.checkCancellation(); _ = try readSession(expectedSession)
    }
    public func albums(page: Int) async throws -> ClientPage<RemoteAlbum> {
        let result = try await call { try await backend.albums(page: Int32(page)) }
        return ClientPage(items: result.items.map { RemoteAlbum($0) }, hasMore: result.hasMore)
    }
    public func cachedAlbumTimeline(id:String,filter:String,zone:String,session:UUID,revision:String) -> AlbumTimeline? {
        guard (try? readSession(session)) != nil else {return nil}
        return backend.cachedAlbumTimeline(id:id,filter:filter,zone:zone,expectedSession:session.uuidString,revision:revision)
    }
    public func albumTimeline(id:String,filter:String,zone:String,session:UUID,revision:String = "") async throws -> AlbumTimeline {
        _ = try readSession(session)
        let timeline = try await call {try await backend.albumTimelineForRevision(id:id,filter:filter,zone:zone,expectedSession:session.uuidString,revision:revision)}
        _ = try readSession(session)
        return timeline
    }
    public func openAlbumYears(id:String, filter:String, zone:String, session:UUID, revision:String,
                               online:Bool) async throws -> AlbumYearSelection? {
        _ = try readSession(session)
        let years = try await call {
            try await backend.openAlbumYears(id:id,filter:filter,zone:zone,expectedSession:session.uuidString,
                                             revision:revision,online:online)
        }
        try Task.checkCancellation()
        _ = try readSession(session)
        return years
    }
    public func resolveAlbumYear(_ year:String, in years:AlbumYearSelection,
                                 session:UUID) async throws -> AlbumYearTarget? {
        _ = try readSession(session)
        let result = try await call {try await years.resolve(year:year)}
        try Task.checkCancellation()
        _ = try readSession(session)
        return result
    }
    public func prepareAlbumYear(_ timeline:AlbumTimeline, session:UUID, anchor:Int, columns:Int,
                                 rowHeight:Int, headerHeight:Int, height:Int, anchorTop:Int) async throws {
        _ = try readSession(session)
        try await call {
            try await backend.prepareAlbumYear(timeline:timeline,expectedSession:session.uuidString,
                anchor:Int32(clamping:anchor),columns:Int32(clamping:columns),rowHeight:Int32(clamping:rowHeight),
                headerHeight:Int32(clamping:headerHeight),height:Int32(clamping:height),anchorTop:Int32(clamping:anchorTop))
        }
        try Task.checkCancellation()
        _ = try readSession(session)
    }
    public func discardPreviewImages() { backend.discardPreviewImages() }
    public func restoreAlbumTiles(_ timeline:AlbumTimeline, page:Int, session:UUID) async throws {
        _ = try readSession(session)
        try await call {
            try await backend.restoreAlbumTiles(timeline:timeline,expectedSession:session.uuidString,page:Int32(page))
        }
        try Task.checkCancellation()
        _ = try readSession(session)
    }
    public func cachedTimelineWindow(_ timeline:AlbumTimeline,page:Int,session:UUID) -> [RemoteNode]? {
        guard account?.generation == session else {return nil}
        return timeline.cachedWindow(page:Int32(page))?.map(RemoteNode.init)
    }
    public func timelineWindow(_ timeline:AlbumTimeline,page:Int,session:UUID) async throws -> [RemoteNode] {
        _ = try readSession(session)
        let nodes = try await call {try await timeline.window(page:Int32(page))}
        _ = try readSession(session)
        return nodes.map(RemoteNode.init)
    }
    public func albumMedia(id: String, page: Int, expectedSession: UUID? = nil) async throws -> ClientPage<RemoteNode> {
        let session = try readSession(expectedSession)
        let result = try await call { try await backend.albumMedia(id: id, page: Int32(page),expectedSession:session.uuidString) }
        try Task.checkCancellation(); _ = try readSession(session)
        return ClientPage(items: result.items.map(RemoteNode.init), hasMore: result.hasMore)
    }
    public func refreshAlbums(loadedPages: Int) async throws -> ClientAlbumWindow {
        let result = try await call { try await backend.refreshAlbums(loadedPages:Int32(loadedPages)) }
        try Task.checkCancellation()
        return ClientAlbumWindow(items:result.items.map { RemoteAlbum($0) },page:Int(result.page),hasMore:result.hasMore)
    }
    public func beginAlbumQuery(_ requestID: UUID) { backend.beginAlbumQuery(requestID:requestID.uuidString) }
    public func filteredAlbumMedia(id: String, sourcePage: Int, filter: String, requestID: UUID, refreshLoadedPages: Int = 0) async throws -> ClientAlbumMediaPage {
        try Task.checkCancellation()
        let result = try await call { try await backend.filteredAlbumMedia(id:id,sourcePage:Int32(sourcePage),filter:filter,requestID:requestID.uuidString,refreshLoadedPages:Int32(refreshLoadedPages)) }
        try Task.checkCancellation()
        return ClientAlbumMediaPage(items:result.items.map(RemoteNode.init),nextPage:result.nextPage.map { Int(truncating:$0) },lastSourcePage:Int(result.lastSourcePage))
    }
    public func image(path: String, original: Bool) async throws -> ClientImage {
        let result = try await call { try await backend.image(path: path, original: original) }
        return ClientImage(image: result.image, offlineAvailable: result.offlineAvailable)
    }
    public func originalCached(path: String) async throws -> Bool {
        try await call { try await backend.originalCached(path:path).boolValue }
    }
    public func setMediaFavorite(path: String, selected: Bool) async throws {
        try await call { try await backend.setMediaFavorite(path:path,selected:selected) }
    }
    public func saveImageToPhotos(file: URL, motion: Bool = false, stillOnly: Bool = false) async throws {
        let access = await PHPhotoLibrary.requestAuthorization(for:.addOnly)
        guard access == .authorized || access == .limited else {throw ClientFailure("photo_add_denied")}
        try Task.checkCancellation()
        let parts = motion ? try await call {
            try await IosPreviewPhotoExport.shared.prepare(file: file.path, stillOnly: stillOnly)
        } : nil
        defer { parts?.release() }
        try Task.checkCancellation()
        let image = parts.map { URL(fileURLWithPath: $0.image) } ?? file
        let video = parts?.video.map { URL(fileURLWithPath: $0) }
        do {
            try await PHPhotoLibrary.shared().performChanges {
                let asset = PHAssetCreationRequest.forAsset()
                let options = PHAssetResourceCreationOptions()
                options.originalFilename = file.lastPathComponent
                asset.addResource(with: .photo, fileURL: image, options: options)
                if let video { asset.addResource(with: .pairedVideo, fileURL: video, options: nil) }
            }
        } catch {throw ClientFailure("photo_export_failed")}
    }
    public func savedThumbnail(path: String) async throws -> UIImage {
        try await call { try await backend.savedThumbnail(path: path) }
    }
    public func cachedThumbnail(node:RemoteNode,tiny:Bool,session:UUID) -> UIImage? {
        guard account?.generation == session else {return nil}
        return backend.cachedThumbnail(path:node.readPath, modified:node.modified,
            size:node.size.map { KotlinLong(longLong:$0) }, itemId:node.id, revision:node.revision,
            tiny:tiny, expectedSession:session.uuidString)
    }
    public func localAlbumThumbnail(node: RemoteNode, tiny: Bool, expectedSession: UUID, rank: Int) async throws -> UIImage {
        let session = try readSession(expectedSession)
        let image = try await call { try await backend.localAlbumThumbnail(path:node.readPath, modified:node.modified,
            size:node.size.map { KotlinLong(longLong:$0) }, itemId:node.id, revision:node.revision,
            tiny:tiny, expectedSession:session.uuidString, rank:Int32(clamping:rank)) }
        try Task.checkCancellation()
        _ = try readSession(session)
        return image
    }

    public func thumbnail(node: RemoteNode, tiny: Bool = false, expectedSession: UUID? = nil, rank: Int = Int.max) async throws -> UIImage {
        let session = try readSession(expectedSession)
        let image = try await call { try await backend.orderedThumbnail(path:node.readPath, modified:node.modified,
            size:node.size.map { KotlinLong(longLong:$0) }, itemId:node.id, revision:node.revision,
            tiny:tiny, expectedSession:session.uuidString, rank:Int32(clamping:rank)) }
        try Task.checkCancellation()
        _ = try readSession(session)
        return image
    }

    private func call<T>(_ operation: () async throws -> T) async throws -> T {
        do { return try await operation() } catch { throw clientError(error) }
    }
    public nonisolated static func directCandidate(host: String, port: String, secure: Bool) throws -> ServiceCandidate {
        guard let number = Int(port), (1...65535).contains(number), !host.isEmpty,
              !host.contains(where: { $0.isWhitespace || "/\\@?#".contains($0) }) else { throw ClientFailure("invalid_address") }
        var components = URLComponents()
        components.scheme = secure ? "https" : "http"; components.host = host; components.port = number
        guard let address = components.url else { throw ClientFailure("invalid_address") }
        let url = try origin(address.absoluteString, allowLocalHTTP: true)
        return ServiceCandidate(url: url, lan: localHost(url.host ?? ""))
    }
    public nonisolated static func origin(_ text: String, allowLocalHTTP: Bool) throws -> URL {
        do { return URL(string: try IosClientAddresses.shared.origin(text: text, allowLocalHTTP: allowLocalHTTP))! }
        catch { throw clientError(error) }
    }
    public nonisolated static func localHost(_ raw: String) -> Bool { IosClientAddresses.shared.localHost(raw: raw) }
}

public struct ClientTrashItem:Identifiable {
    public let id:String,name:String,path:String
    public let deletedBy:ClientTrashActorSnapshot?
    public let deletedByDisplayName:String?
    public let deletedAt:Date?
    public let systemTrash:Bool
    public let size:Int64?
    fileprivate let backend:ClientTrashEntry?
    init(_ value:ClientTrashEntry) {
        backend=value;id=value.id;name=value.name;path=value.path;deletedBy=value.deletedBy;deletedByDisplayName=value.deletedBy.displayName
        deletedAt=value.deletedAt.map {Date(timeIntervalSince1970:Double($0.int64Value)/1000)}
        systemTrash=value.systemTrash;size=nil
    }
    init(_ value:ClientSystemTrashEntry) {
        backend=nil;id=value.id;name=value.name;path=value.originalPath ?? "";deletedBy=nil;deletedByDisplayName=nil
        deletedAt=value.deletedAt.map {Date(timeIntervalSince1970:Double($0.int64Value)/1000)}
        systemTrash=true;size=value.size?.int64Value
    }
}
