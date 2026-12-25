import MobileClientSDK
import class MobileShared.PhotoPosition
import class MobileShared.IosSavedComputer
import class MobileShared.IosRemovalReview
import SwiftUI
import AVFoundation
import UniformTypeIdentifiers

struct ProductDownloadControlNotice:Identifiable {
    let id:UUID
    let taskID:String
    let name:String
    let action:String
}

enum RemoteFileLayout: String { case list, grid }

private enum ProductPreviewSource {
    case fixed
    case directory(path: String, options: RemoteDirectoryOptions)
    case album(request: UUID)
}

@MainActor
final class RemoteTestModel: ObservableObject {
    let service: RemoteClientService
    let discovery: DiscoveryService
    private let sdk: MobileClientSDK
    private let platform: NativePlatformServices
    private var importedConnection: AccessCodeFields?
    @Published var accessName = "" {
        didSet { if accessName != importedConnection?.accessName { importedConnection = nil } }
    }
    @Published var accessCode = ""
    @Published var directURL = ""
    @Published var userName = ""
    @Published var password = ""
    @Published var confirmation = ""
    @Published var replacementPassword = ""
    @Published private(set) var connectionStep = ""
    @Published private var registrationRecovery = ProductRegistrationRecovery.idle
    var registrationNeedsRefresh: Bool { registrationRecovery.needsRefresh }
    @Published private(set) var connectionOwner = UUID()
    @Published private(set) var trialOnPersonalSpace = false
    @Published private(set) var trialDays: Int?
    @Published var serverName = ""
    @Published var serverUpdatePlanBadge: String?
    @Published var serverVersion = ""
    @Published var personalRoot: String?
    @Published var needsPasswordChange = false
    @Published var nickname = ""
    @Published var personalFolder = ProductPersonalFolder(name: "")
    @Published private(set) var personalSetupNeedsRefresh = false
    @Published private(set) var personalSetupTargetLocked = false
    var personalSetupFieldsLocked: Bool { personalSetupNeedsRefresh || personalSetupTargetLocked }
    @Published private(set) var hostDirectories: [(name: String, path: String)] = []
    @Published private(set) var hostPath: String?
    @Published private(set) var hostParent: String?
    @Published private(set) var hostNext: Int?
    @Published private(set) var hostBrowseError: String?
    private var hostBrowserID = UUID()
    private var hostRequestedPath: String?
    @Published private(set) var productLoginCompletion: UUID? = nil
    var ready: Bool { account != nil && personalRoot != nil && !needsPasswordChange }

    @Published var qrText = ""
    @Published var candidates: [ServiceCandidate] = []
    @Published var selected = ""
    @Published var activeConnection: ServiceCandidate?
    @Published var account: ClientAccount? {
        didSet {
            if let oldValue, oldValue.generation != account?.generation {
                resetDownloadPresentation()
                priorityJob?.cancel(); priorityJob = nil
                priorityProbeRunning = false; priorityProbeStatus = "remote.idle"
            }
            if oldValue?.generation != account?.generation || oldValue?.offline != account?.offline {
                activeConnection = nil
                closeHostBrowser()
                personalFolder = ProductPersonalFolder(name: account?.userName ?? "")
                nickname = ""
                personalSetupNeedsRefresh = false
                personalSetupTargetLocked = false
                if let session=account?.generation {Task {
                    guard self.account?.generation == session else {return}
                    await self.service.refreshConnection()
                }}
                if fileBatchOperation != nil {fileBatchOperation=nil;busy=false}
                previousApplication=nil
                invalidateAccountRole()
                invalidateNavigationCatalog()
                fileNavigationID=UUID()
                listingGeneration=UUID();listingJob?.cancel();listingJob=nil;directoryLoading=false
                if oldValue?.deviceID != account?.deviceID || oldValue?.userID != account?.userID {
                    needsInitialNavigation=true
                    clearFileLocationBoundary();nodes=[];directoryPages=[];listedPath=""
                } else if !path.isEmpty {needsInitialNavigation=false}
                storageDevices=nil;storageDevicesRequest=UUID();storageDevicesJob?.cancel();storageDevicesJob=nil
                storageDevicesLoading=false;storageDevicesFailed=false
            }
        }
    }
    @Published var authenticationRequired = false
    private var interruptedAccount: ClientAccount?
    private var savedLoginAccount: ClientAccount?
    // Only an explicit restore owns this transition. Login forms and a true first launch
    // keep their existing state. A later selection cannot be cleared by an older reply.
    @Published private(set) var savedSwitch = SavedAccountTransition()
    var hideSavedLogin: Bool {
        savedSwitch.hideLogin(ready: ready, authenticationRequired: authenticationRequired)
    }
    struct FileNavigationOwner:Equatable {
        let session:UUID?
        let offline:Bool
        let navigation:UUID
        let path:String
    }
    @Published private(set) var fileNavigationID=UUID() {didSet {if oldValue != fileNavigationID {invalidateFileSelectionSource()}}}
    @Published private(set) var fileLocationBoundary:RemoteAuthorizedPath?
    @Published private(set) var previousApplication:RemoteAuthorizedPath?
    private var fileLocationBoundarySession:UUID?
    private var fileLocationBoundaryOffline=false
    @Published private(set) var navigationCatalog:RemoteSpaceCatalog?
    @Published private(set) var navigationLoading=false
    @Published private(set) var navigationFailed=false
    private var needsInitialNavigation=true
    private var navigationCatalogID=UUID()
    private var navigationAttempted=false
    private var navigationRequest=UUID()
    private var navigationJob:Task<Void,Never>?
    var navigationOwner:FileNavigationOwner {
        FileNavigationOwner(session:account?.generation,offline:account?.offline == true,navigation:fileNavigationID,path:path)
    }
    func navigationIsCurrent(_ owner:FileNavigationOwner)->Bool {
        owner==navigationOwner && owner.session != nil && service.account?.generation==owner.session &&
            service.account?.offline==owner.offline && !authenticationRequired && !needsPasswordChange
    }
    var validFileLocationBoundary:RemoteAuthorizedPath? {
        guard fileLocationBoundarySession==account?.generation,fileLocationBoundaryOffline==(account?.offline == true),
              !authenticationRequired,!needsPasswordChange else {return nil}
        return fileLocationBoundary
    }
    var showsSavedPersonalRoot: Bool {
        ready && !authenticationRequired && validFileLocationBoundary == nil && path == personalRoot
    }
    var scopedDirectoryRoot:String? {validFileLocationBoundary?.authorizedRoot ?? (path.isEmpty ? nil:path)}
    var isFileScopeNavigationRoot:Bool {
        guard let boundary=validFileLocationBoundary,boundary.kind != .direct else {return false}
        return path==boundary.authorizedRoot
    }
    var navigationRetryID:UUID {navigationRequest}
    func retryNavigationCatalog(owner:FileNavigationOwner,request:UUID) {
        guard navigationIsCurrent(owner),navigationRequest==request,navigationFailed,!navigationLoading else {return}
        ensureNavigationCatalog(retry:true)
    }
    var fileSpaceEntries:[FileNavigationEntry] {
        guard let catalog=navigationCatalog,!navigationLoading,!navigationFailed,
              catalog.session==account?.generation,catalog.offline==(account?.offline == true),
              !authenticationRequired,!needsPasswordChange else {return []}
        var paths=Set<String>()
        return catalog.navigationRoots.compactMap {target in
            guard target.kind != .direct,paths.insert(target.path).inserted else {return nil}
            return FileNavigationEntry(target:target,catalogID:navigationCatalogID)
        }
    }
    var isFileSpaceRoot:Bool {
        guard let boundary=validFileLocationBoundary,boundary.kind != .direct else {return false}
        return path==boundary.authorizedRoot && RemoteClientService.displayFilePath(boundary.authorizedRoot)=="/"
    }
    struct FileNavigationEntry {
        let target:RemoteAuthorizedPath
        let catalogID:UUID
    }
    func navigationEntry(_ path:String)->FileNavigationEntry? {
        guard let catalog=navigationCatalog,!navigationLoading,!navigationFailed,catalog.session==account?.generation,catalog.offline==(account?.offline == true),
              !authenticationRequired,!needsPasswordChange else {return nil}
        return catalog.navigationPath(path:path,boundary:path).map {FileNavigationEntry(target:$0,catalogID:navigationCatalogID)}
    }
    @Published private(set) var accountRole:RemoteAccountRole?
    @Published private(set) var accountRoleLoading=false
    @Published private(set) var accountRoleFailed=false
    private var accountRoleRequest=UUID()
    private var accountRoleJob:Task<RemoteAccountRole,Error>?
    func invalidateAccountRole() {
        accountRoleRequest=UUID();accountRoleJob?.cancel();accountRoleJob=nil
        accountRole=nil;accountRoleLoading=false;accountRoleFailed=false
    }
    @discardableResult func loadAccountRole(refresh:Bool=false) async throws -> RemoteAccountRole {
        guard let session=account?.generation,navigationIsCurrent(navigationOwner) else {throw ClientFailure("session_closed")}
        let offline=account?.offline == true
        if let job=accountRoleJob {
            let request=accountRoleRequest
            let role=try await job.value
            try Task.checkCancellation()
            guard accountRoleRequest==request,account?.generation==session,account?.offline==offline,
                  navigationIsCurrent(navigationOwner) else {throw ClientFailure("session_closed")}
            return role
        }
        if !refresh,let role=accountRole {return role}
        let request=UUID();accountRoleRequest=request
        accountRole=nil;accountRoleLoading=true;accountRoleFailed=false
        let job=Task {try await self.service.currentRole(session:session)}
        accountRoleJob=job
        defer {if accountRoleRequest==request {accountRoleLoading=false;accountRoleJob=nil}}
        do {
            let role=try await job.value
            try Task.checkCancellation()
            guard accountRoleRequest==request,account?.generation==session,account?.offline==offline,
                  navigationIsCurrent(navigationOwner) else {throw ClientFailure("session_closed")}
            accountRole=role;return role
        } catch {
            if accountRoleRequest==request,account?.generation==session,account?.offline==offline,!Task.isCancelled {accountRoleFailed=true}
            throw error
        }
    }
    func refreshTrashAvailability() {
        ensureNavigationCatalog(retry:true)
        Task {_ = try? await loadAccountRole(refresh:true)}
    }
    func acceptTrashCatalog(_ catalog:RemoteSpaceCatalog) {
        guard catalog.session==account?.generation,catalog.offline==(account?.offline == true),
              navigationIsCurrent(navigationOwner) else {return}
        navigationRequest=UUID();navigationJob?.cancel();navigationJob=nil
        navigationLoading=false;navigationFailed=false;navigationAttempted=true
        navigationCatalog=catalog;navigationCatalogID=UUID()
    }
    var fileTrashScope:RemoteTrashScope? {
        trashScope(directory:path,boundary:validFileLocationBoundary,previousApplication:previousApplication,session:account?.generation,offline:account?.offline == true)
    }
    func trashScope(directory:String,boundary:RemoteAuthorizedPath?,previousApplication:RemoteAuthorizedPath?,session:UUID?,offline:Bool)->RemoteTrashScope? {
        guard !navigationLoading,!navigationFailed,let role=accountRole,let catalog=navigationCatalog,
              session==account?.generation,offline==(account?.offline == true),catalog.session==session,catalog.offline==offline,
              navigationIsCurrent(navigationOwner),
              let source=catalog.navigationPath(path:directory,boundary:boundary?.authorizedRoot ?? directory),
              boundary == nil || source.kind==boundary?.kind else {return nil}
        return catalog.trashScope(source:source,previousApplication:previousApplication,role:role)
    }
    private func invalidateNavigationCatalog() {
        clearDeviceNavigation()
        searchDirectoryOrigins=[:];searchDirectoryJourneyIDs=[];favoriteDirectoryReferences=[:]
        navigationCatalogID=UUID()
        navigationRequest=UUID();navigationJob?.cancel();navigationJob=nil
        navigationCatalog=nil;navigationLoading=false;navigationFailed=false;navigationAttempted=false
    }
    func ensureNavigationCatalog(retry:Bool=false) {
        guard ready,!authenticationRequired,let session=account?.generation,!navigationLoading,
              retry || !navigationAttempted else {return}
        navigationAttempted=true;navigationLoading=true;navigationFailed=false
        let owner=navigationOwner,request=UUID();navigationRequest=request
        let lowerBound=fileLocationBoundary?.authorizedRoot ?? path
        navigationJob=Task {
            defer {if navigationRequest==request {navigationLoading=false;navigationJob=nil}}
            do {
                let value=try await service.loadSpaceCatalog(session:session, cachedNavigation:browsingCache)
                try Task.checkCancellation()
                guard navigationRequest==request,account?.generation==session,account?.offline==owner.offline,
                      !authenticationRequired,!needsPasswordChange else {return}
                navigationCatalog=value;navigationCatalogID=UUID()
                // Authentication may finish setting the initial path while the catalog loads.
                // Use the current path if it still needs a boundary in this same session.
                let sameLocation = navigationOwner == owner
                guard sameLocation || validFileLocationBoundary == nil else { return }
                let boundary = sameLocation ? lowerBound : path
                if let target=value.navigationPath(path:path,boundary:boundary) {
                    installNavigation(target,session:session,offline:owner.offline,replaceIdentity:false)
                } else if needsInitialNavigation,
                          let target=value.navigationRoots.first {
                    installNavigation(target,session:session,offline:owner.offline)
                    startListing(page:1)
                }
                needsInitialNavigation=false
            } catch {
                guard navigationRequest==request,account?.generation==session,account?.offline==owner.offline,!Task.isCancelled else {return}
                navigationFailed=true
            }
        }
    }
    private func installNavigation(_ target:RemoteAuthorizedPath,session:UUID,offline:Bool,replaceIdentity:Bool=true) {
        if replaceIdentity {fileNavigationID=UUID()}
        needsInitialNavigation=false
        path=target.path
        previousApplication=target.rememberingApplication(previousApplication)
        fileLocationBoundary=target;fileLocationBoundarySession=session;fileLocationBoundaryOffline=offline
    }
    private struct FileNavigationSnapshot {
        let owner:FileNavigationOwner
        let target:RemoteAuthorizedPath?
        let previousApplication:RemoteAuthorizedPath?
        let nodes:[RemoteNode]
        let pages:[ClientDirectoryPage]
        let listedPath:String
        let options:RemoteDirectoryOptions?
        let fileOptions:RemoteDirectoryOptions
        let documents:Bool
        let layout:RemoteFileLayout
        let notice:String
        let requestedPage:Int
        let resumePage:Int?
        let more:Bool
        let page:Int
    }
    private var deviceOrigin:FileNavigationSnapshot?
    private var deviceNavigation:UUID?
    private func clearDeviceNavigation() {deviceOrigin=nil;deviceNavigation=nil}
    private func captureFileNavigation(_ owner:FileNavigationOwner)->FileNavigationSnapshot {
        FileNavigationSnapshot(owner:owner,target:validFileLocationBoundary,previousApplication:previousApplication,nodes:nodes,pages:directoryPages,
            listedPath:listedPath,options:listedOptions,fileOptions:fileOptions,documents:fileDocuments,layout:fileLayout,notice:directoryNotice,
            requestedPage:listingRequestedPage,
            resumePage:directoryLoading ? listingRequestedPage : (listedPath != path ? 1:nil),more:more,page:page)
    }
    @discardableResult func beginDeviceNavigation(_ owner:FileNavigationOwner)->Bool {
        guard canOpenDevices(owner) else {return false}
        if deviceOrigin?.owner.session != owner.session || deviceOrigin?.owner.offline != owner.offline || deviceNavigation != owner.navigation {
            deviceOrigin=captureFileNavigation(owner)
        }
        deviceNavigation=owner.navigation
        return true
    }
    func restoreDeviceNavigation(_ owner:FileNavigationOwner) {
        guard navigationIsCurrent(owner),let origin=deviceOrigin,origin.owner.session==owner.session,origin.owner.offline==owner.offline else {return}
        // A simple push/pop must retain any list/catalog completion received while covered.
        if origin.owner==owner {clearDeviceNavigation();return}
        restoreFileNavigation(origin)
        clearDeviceNavigation()
    }
    private func restoreFileNavigation(_ origin:FileNavigationSnapshot) {
        guard origin.owner.session==account?.generation,origin.owner.offline==(account?.offline == true),
              navigationIsCurrent(navigationOwner) else {return}
        listingGeneration=UUID();listingJob?.cancel();listingJob=nil;directoryLoading=false
        path=origin.owner.path;fileNavigationID=UUID();previousApplication=origin.previousApplication
        fileLocationBoundary=origin.target ?? navigationCatalog?.navigationPath(path:origin.owner.path,boundary:origin.owner.path)
        fileLocationBoundarySession=origin.owner.session;fileLocationBoundaryOffline=origin.owner.offline
        nodes=origin.nodes;directoryPages=origin.pages;listedPath=origin.listedPath;listedOptions=origin.options
        fileOptions=origin.fileOptions;fileDocuments=origin.documents;fileLayout=origin.layout;directoryNotice=origin.notice;listingRequestedPage=origin.requestedPage
        more=origin.more;page=origin.page
        if let pendingPage=origin.resumePage {startListing(page:pendingPage)}
        ensureNavigationCatalog()
    }
    // Search and Favorites share the ordinary Files surface with a restorable source window.
    // A stack keeps nested searches separate; the session owns every retained window.
    @Published private(set) var searchDirectoryJourneyIDs:[UUID]=[]
    private var searchDirectoryOrigins:[UUID:FileNavigationSnapshot]=[:]
    private var favoriteDirectoryReferences:[UUID:[String:RemoteNode]]=[:]
    @discardableResult func beginSearchDirectory(_ target:RemoteAuthorizedPath,id:UUID,session:UUID,offline:Bool,
                                                 favoriteLayout:RemoteFileLayout?=nil,reference:RemoteNode?=nil)->Bool {
        guard navigationIsCurrent(navigationOwner),account?.generation==session,account?.offline==offline,!busy,
              RemoteClientService.withinDirectory(path:target.path,directory:target.authorizedRoot) else {return false}
        if let reference {
            guard reference.directory,reference.path==target.path,!offline else {return false}
        }
        searchDirectoryOrigins[id]=captureFileNavigation(navigationOwner)
        if let favoriteLayout {
            favoriteDirectoryReferences[id]=reference.map {[$0.path:$0]} ?? [:]
            fileDocuments=false;fileLayout=favoriteLayout
            // Even if the source is displaying the same path, revalidate the saved item first.
            nodes=[];directoryPages=[];more=false;page=1
        }
        searchDirectoryJourneyIDs.append(id)
        clearDeviceNavigation()
        installNavigation(target,session:session,offline:offline)
        list();return true
    }
    func endSearchDirectory(_ id:UUID,restore:Bool=true) {
        guard let index=searchDirectoryJourneyIDs.firstIndex(of:id) else {return}
        let origin=searchDirectoryOrigins[id]
        for retired in searchDirectoryJourneyIDs[index...] {
            searchDirectoryOrigins[retired]=nil
            favoriteDirectoryReferences[retired]=nil
        }
        searchDirectoryJourneyIDs=Array(searchDirectoryJourneyIDs.prefix(index))
        clearDeviceNavigation()
        if restore,let origin {restoreFileNavigation(origin)}
    }
    func endFavoriteDirectory() {
        if let id=searchDirectoryJourneyIDs.first(where:{favoriteDirectoryReferences[$0] != nil}) {
            endSearchDirectory(id)
        }
    }
    func endSearchDirectoryJourneys(restore:Bool) {
        if let first=searchDirectoryJourneyIDs.first {endSearchDirectory(first,restore:restore)}
    }
    @discardableResult func openNavigationEntry(_ entry:FileNavigationEntry,owner:FileNavigationOwner,fromDevices:Bool=false)->Bool {
        guard navigationIsCurrent(owner),entry.catalogID==navigationCatalogID,!navigationLoading,!navigationFailed,!busy,let session=owner.session else {return false}
        // Update the origin immediately before leaving it; background reads may have finished.
        if fromDevices,deviceOrigin?.owner==owner {deviceOrigin=captureFileNavigation(owner)}
        installNavigation(entry.target,session:session,offline:owner.offline)
        if fromDevices {deviceNavigation=fileNavigationID} else {clearDeviceNavigation()}
        list();return true
    }
    @discardableResult func navigateDirectory(_ target:String,owner:FileNavigationOwner)->Bool {
        guard navigationIsCurrent(owner),!busy,let root=validFileLocationBoundary?.authorizedRoot,
              RemoteClientService.withinDirectory(path:target,directory:root) else {return false}
        if let id=searchDirectoryJourneyIDs.last,var references=favoriteDirectoryReferences[id] {
            // Keep only the current chain, never grant a path on the strength of a saved ID.
            references=references.filter {RemoteClientService.withinDirectory(path:target,directory:$0.key)}
            if let child=nodes.first(where:{$0.directory && $0.path==target}) {references[target]=child}
            favoriteDirectoryReferences[id]=references
        }
        let continuingDeviceJourney=deviceNavigation==owner.navigation
        fileNavigationID=UUID();needsInitialNavigation=false
        if continuingDeviceJourney {deviceNavigation=fileNavigationID}
        path=target;list();return true
    }
    func canOpenDevices(_ owner:FileNavigationOwner)->Bool {navigationIsCurrent(owner) && !busy}
    @Published var path = "" {
        didSet {if path != oldValue {
            fileDocuments=false;invalidateFileSelectionSource()
            if let boundary=fileLocationBoundary,!RemoteClientService.withinDirectory(path:path,directory:boundary.authorizedRoot) {
                clearFileLocationBoundary()
            }
        }}
    }
    @Published var mediaPath = ""
    @Published var presentingMedia = false
    @Published var nodes: [RemoteNode] = []
    @Published var directoryPages: [ClientDirectoryPage] = []
    @Published var directoryLoading = false
    @Published var directoryNotice = ""
    @Published private(set) var storageDevices: [ClientStorageDeviceInfo]?
    @Published private(set) var storageDevicesLoading = false
    @Published private(set) var storageDevicesFailed = false
    private var storageDevicesJob: Task<Void,Never>?
    private var storageDevicesRequest = UUID()
    @Published var imageNotice = ""
    @Published private(set) var previewOriginal = false
    @Published private(set) var previewOriginalCached: Bool?
    @Published private(set) var previewFromAlbum = false
    @Published var previewActionMessage = ""
    @Published private(set) var previewShareExport: SystemShareExport?
    private var listingJob: Task<Void, Never>?
    private var listingGeneration = UUID()
    private var listingRequestedPage = 1
    private var visibleRefreshID:UUID?
    var readingFilePage:Bool { directoryLoading && listingRequestedPage == 1 }
    var refreshingVisibleFiles:Bool { directoryLoading && visibleRefreshID == listingGeneration }
    @discardableResult func refreshVisibleFiles() -> Task<Void,Never>? {
        guard !busy, !readingFilePage else {return readingFilePage ? listingJob : nil}
        list()
        visibleRefreshID = listingGeneration
        return listingJob
    }
    @Published private(set) var fileFavoriteOverrides:[String:Bool]=[:]
    @Published private(set) var fileFavoritesRevision=0
    @Published var fileFavoriteMessage=""
    @Published private(set) var fileOptions=RemoteDirectoryOptions(sort:.modifiedAt,descending:true)
    private var listedOptions:RemoteDirectoryOptions?
    @Published var fileLayout: RemoteFileLayout = .list
    @Published var albums: [RemoteAlbum] = []
    @Published var collections: [RemoteCollection] = []
    @Published var openCollection: RemoteCollection?
    @Published var supportsCollections: Bool?
    private func resetLibrary() {
        albums = []; collections = []; openCollection = nil
        supportsCollections = nil; albumPage = 1; moreAlbums = false
    }
    @Published var albumID: String?
    @Published var albumName = ""
    @Published var albumNodes: [RemoteNode] = []
    @Published var albumMediaPage = 1
    @Published var albumFilter = "all"
    @Published var albumLoading = false
    @Published var albumError = ""
    @Published private(set) var albumWindowRevision: UInt64 = 0
    private var pagingSession: UUID?
    private(set) var retainedWallRevision: UInt64?
    var supportsAlbumTimeline: Bool {
        guard let session = account?.generation else { return false }
        return pagingSession != session
    }
    var usesAlbumTimeline: Bool { !browsingCache && supportsAlbumTimeline }
    func invalidateAlbumWindow() {
        retainedWallRevision = nil
        albumWindowRevision &+= 1
    }
    func useAlbumPaging(for scope: WallScope) {
        guard account?.generation == scope.session, albumID == scope.album,
              albumFilter == scope.filter, albumWindowRevision == scope.refresh else { return }
        pagingSession = scope.session
        albumRefreshNotice = ""
        loadAlbumPage()
    }
    func completeAlbumWindow(_ scope: WallScope, total: Int?) {
        guard account?.generation == scope.session, albumID == scope.album,
              albumFilter == scope.filter, albumWindowRevision == scope.refresh else { return }
        if let total, scope.filter == "all", let index = albums.firstIndex(where: { $0.id == scope.album }) {
            albums[index].count = total
        }
        if albumRefreshNotice == "product.refreshing" {
            albumRefreshFailed = total == nil
            albumRefreshNotice = total == nil ? "product.refresh_failed_kept" : "product.refreshed"
        }
    }
    @Published var albumRefreshNotice = ""
    @Published var albumRefreshFailed = false
    private var albumRequest = UUID()
    private var albumJob: Task<Void,Never>?
    private var albumNextPage: Int?
    @Published var moreAlbumMedia = false
    @Published var page = 1
    @Published var more = false
    @Published var albumPage = 1
    @Published var moreAlbums = false
    @Published var status = "remote.idle"
    @Published var detail = ""
    @Published var busy = false
    @Published var priorityProbeRunning = false
    @Published var priorityProbeStatus = "remote.idle"
    private var priorityJob: Task<Void, Never>?
    @Published var transferStatus = "remote.idle"
    @Published var downloadedFile: URL?
    @Published var documentPreview: URL?
    @Published var documentHtml: String?
    @Published var downloading = false
    @Published var downloads:[ProductDownload]=[]
    @Published var openDownloadTasks=false
    @Published var externalDocument:SystemShareExport?
    @Published var externalFailure=false
    @Published var filePreparationFailed=false
    @Published var filePreparing=false
    @Published var downloadFeedback="" {
        didSet {feedbackToken = UUID()}
    }
    @Published private(set) var feedbackToken = UUID()
    private var receiptIDs = Set<String>()
    private var handoffID=UUID()
    private var downloadJob:Task<Void,Never>?
    private var downloadNoticeJob:Task<Void,Never>?
    private var downloadAdmission=UUID()
    @Published private(set) var downloadsLoaded = false
    @Published var downloadsLoading = false
    @Published var downloadsMore = false
    @Published var downloadsError = ""
    @Published private(set) var downloadControlNotices:[ProductDownloadControlNotice]=[]
    private(set) var downloadsPage = 1
    @Published private(set) var downloadsFilter = "all"
    @Published private(set) var downloadsKind = "all"
    @Published private(set) var backupRecordActions:[String] = []
    @Published private(set) var backupStates: Set<String>?
    @Published private(set) var activeTaskCount: Int?
    @Published private(set) var taskHistoryIDs = Set<String>()
    private var downloadsRequest = UUID()
    var downloadScope:String { account.flatMap { RemoteClientService.downloadNotificationTarget($0) } ?? "" }
    @Published private(set) var pendingDownloadNotification:String?
    private var pendingAlbumTask:String?
    @Published var focusedAlbumTask:String?
    private var lastAlbumResultID: String?
    @Published private(set) var downloadNotificationReceipt=UUID()
    @Published var showDownloadAccountPrompt=false
    private var promptedDownloadNotification:String?
    var notificationRestorationSettled:Bool { attemptedRestore && !busy }
    var downloadNotificationRouteKey:String {
        [downloadNotificationReceipt.uuidString,pendingDownloadNotification ?? "",account?.generation.uuidString ?? "",String(notificationRestorationSettled),
         String(ready),String(authenticationRequired),String(needsPasswordChange)].joined(separator:"|")
    }
    func cancelDownloadNotification() {
        pendingDownloadNotification=nil;pendingAlbumTask=nil;promptedDownloadNotification=nil;showDownloadAccountPrompt=false
    }
    func resolveDownloadNotification(consent:Bool) {
        guard let target=pendingDownloadNotification else {return}
        let decision=RemoteClientService.downloadNotificationDecision(target:target,account:account,
            settled:consent && notificationRestorationSettled,
            canOpen:ready && account?.offline==false && !authenticationRequired && !needsPasswordChange)
        switch decision {
        case "REJECT":
            cancelDownloadNotification()
            platform.event("ios.notification.rejected",fields:["reason":"invalid_target"])
        case "OPEN_TASKS":
            focusedAlbumTask=pendingAlbumTask
            cancelDownloadNotification();openDownloadTasks=true
            platform.event("ios.notification.accepted",fields:["source":"download"])
        case "SELECT_ACCOUNT":
            if authenticationRequired || needsPasswordChange {return}
            if promptedDownloadNotification != target {
                promptedDownloadNotification=target;showDownloadAccountPrompt=true
            }
        default:break
        }
    }
    @Published var selectedNode: RemoteNode?
    @Published private(set) var previewPresentation = UUID()
    private var previewLocationHandler: ((RemoteFileLocation,UUID) -> Bool)?
    @Published private(set) var previewSequence: [RemoteNode] = []
    @Published private(set) var previewPaging = false
    @Published private(set) var previewMutationRunning = false
    @Published private(set) var previewPageError = ""
    private var previewSource: ProductPreviewSource = .fixed
    private var previewWall: WallPages?
    private var wallFavoritesChanged = false
    @Published private var wallPosition: PhotoPosition?
    private var wallRetryDirection = 1
    private var previewPageJob: Task<Void,Never>?
    private var previewRequest = UUID()
    private var previewRetryPage: Int?
    var previewPosition: Int? { wallPosition.map { Int($0.index) } ?? previewSequence.firstIndex { $0.path == selectedNode?.path } }
    var previewCount: Int { wallPosition.map { Int($0.total) } ?? previewSequence.count }
    var previewHasMore: Bool {
        switch previewSource {
        case .fixed: return false
        case .directory(let path,let options): return listedPath == path && listedOptions == options && (more || previewRetryPage != nil)
        case .album(let request): return albumRequest == request && moreAlbumMedia
        }
    }
    var canPreviewPrevious: Bool { !busy && !previewPaging && (previewPosition ?? 0) > 0 }
    var canPreviewNext: Bool { !busy && !previewPaging && previewPosition.map { $0 + 1 < previewCount || previewHasMore } == true }
    @Published var preview: UIImage?
    @Published var player: AVPlayer?
    @Published var playbackError = ""
    @Published private(set) var videoNeedsConnection = false
    var browsingCache: Bool { account?.offline == true || activeConnection == nil }
    private var cachedMediaFile: CachedMediaFile?
    private var mediaLoader: RemoteMediaPlayer?
    private var playerObservation: NSKeyValueObservation?
    private var job: Task<Void, Never>?
    private enum JobScope { case general, startupRestore, connection, hostBrowser }
    private var jobScope = JobScope.general
    private var jobID = UUID()
    private var generation = UUID()
    private var mediaGeneration = UUID()
    private var listedPath = ""
    var currentListedPath: String { listedPath }

    init(sdk: MobileClientSDK) {
        self.sdk = sdk
        self.platform = sdk.diagnostics
        service = sdk.client
        discovery = sdk.discovery
        service.onCachedSessionVerified = { [weak self] account in
            guard let self, self.account?.generation == account.generation else { return }
            self.objectWillChange.send()
        }
        service.onConnectionChanged = { [weak self] session, endpoint in
            guard let self, self.account?.generation == session?.generation else {return}
            let connectionModeChanged = (self.activeConnection == nil) != (endpoint == nil)
            self.activeConnection = endpoint
            if connectionModeChanged && self.navigationAttempted {
                self.navigationRequest = UUID()
                self.navigationJob?.cancel()
                self.navigationLoading = false
                self.ensureNavigationCatalog(retry: true)
            }
        }
        service.onDownloadProblemsCleared = { [weak self] in
            guard let self else {return}
            self.downloadNoticeJob?.cancel()
            ProductNotifications.shared.clear(scope:self.downloadScope)
        }
        service.onDownloadFailed = { [weak self] _ in
            guard let self, let generation=self.account?.generation else {return}
            let scope=self.downloadScope
            self.downloadNoticeJob?.cancel()
            self.downloadNoticeJob=Task { await ProductNotifications.shared.failure(scope:scope) { self.account?.generation == generation } }
        }
        service.onAlbumResult = { [weak self] session,id,result in
            guard let self, self.account?.generation == session, self.ready, !self.authenticationRequired,
                  ["complete", "partial", "failed"].contains(result) else { return }
            self.lastAlbumResultID = id
            // The task can finish while hidden by the current transfer filter or page.
            guard UIApplication.shared.applicationState == .background else {
                self.albumRefreshNotice = "product.album_import_" + result
                return
            }
            let scope=self.downloadScope
            Task {
                await ProductNotifications.shared.album(scope:scope,id:id,result:result) {
                    self.account?.generation == session && self.ready && !self.authenticationRequired
                }
            }
        }
        service.onBackgroundRecordingCompleted = { [weak self] generation in
            guard let self, self.account?.generation == generation, self.ready, !self.authenticationRequired,
                  UIApplication.shared.applicationState == .background else { return }
            let scope = self.downloadScope
            self.downloadNoticeJob?.cancel()
            self.downloadNoticeJob = Task {
                await ProductNotifications.shared.publish(scope:scope, title:"product.download_complete") {
                    self.account?.generation == generation && self.ready && !self.authenticationRequired
                }
            }
        }
        service.onAuthorizationRequired = { [weak self] account, state in
            self?.requireAuthentication(account, state: state)
        }
    }
    private func requireAuthentication(_ failed: ClientAccount, state: String) {
        guard account?.generation == failed.generation else { return }
        beginConnection()
        invalidateNavigationCatalog();fileNavigationID=UUID()
        fileBatchOperation=nil
        invalidateSavedAccountsRead(); generation = UUID(); job?.cancel(); job = nil; busy = false
        listingGeneration = UUID(); listingJob?.cancel(); listingJob = nil; directoryLoading = false
        cancelAlbumLoading(); cancelPreviewPaging(); downloadJob?.cancel(); stopMedia()
        dismissPreviewShare(); presentingMedia = false; priorityJob?.cancel(); priorityProbeRunning = false
        storageDevicesJob?.cancel(); storageDevicesLoading = false
        password = ""; replacementPassword = ""; confirmation = ""
        userName = failed.userName; candidates = [failed.candidate]; selected = failed.candidate.id
        directURL = failed.candidate.displayAddress ?? ""; connectionStep = "LOGIN"
        serverName = failed.serverName ?? ""
        savedLoginAccount = failed
        needsPasswordChange = state == "PASSWORD_CHANGE_REQUIRED"
        if !needsPasswordChange { interruptedAccount = failed; authenticationRequired = true }
        status = needsPasswordChange ? "error.password_change_required" : "error.authentication_required"
    }
    func execute(_ block: @escaping () async throws -> Void) {
        execute(.general, block)
    }
    private func cancelJob(_ scope: JobScope) {
        guard jobScope == scope, let job else { return }
        jobID = UUID()
        job.cancel()
        self.job = nil
        jobScope = .general
        busy = false
    }
    private func execute(_ scope: JobScope, _ block: @escaping () async throws -> Void) {
        guard !busy else { return }
        busy = true; status = "remote.working"; detail = ""
        let current = generation
        let request = UUID()
        jobID = request; jobScope = scope
        job = Task {
            defer {
                if generation == current, jobID == request {
                    if scope == .startupRestore, startupRestore == .restoring {
                        restoringIdentity = nil
                        if Task.isCancelled && account == nil {
                            attemptedRestore = false
                            startupRestore = .pending
                        } else { startupRestore = .finished }
                    }
                    busy = false; job = nil; jobScope = .general
                }
            }
            do {
                try Task.checkCancellation()
                try await block()
                try Task.checkCancellation()
                if generation == current, jobID == request { status = "remote.completed" }
            }
            catch {
                guard generation == current, jobID == request else { return }
                let failure = error as? ClientFailure
                let networkError = error as? URLError
                status = error is CancellationError || Task.isCancelled ? "error.operation_cancelled" :
                    "error.\(failure?.code ?? (networkError == nil ? "operation_failed" : "network_failed"))"
                detail = failure?.detail ?? networkError.map { String($0.code.rawValue) } ?? ""
            }
        }
    }
    var importedNasName: String? { importedConnection?.imported?.name }
    var importedDeviceID: String? { importedConnection?.imported?.deviceId }
    var canAcceptConnectionLink: Bool { !removingLocalData && (!busy || jobScope == .connection) }
    var connectionError: String? {
        guard status.hasPrefix("error."), !(authenticationRequired && status == "error.authentication_required") else { return nil }
        if status == "error.invalid_qr" || status == "error.unsupported_qr" { return "product.connection_invalid" }
        if status == "error.registration_disabled" { return "ios.setup_unavailable" }
        return ProductStrings.text(status) == status ? "product.operation_failed" : status
    }

    private func resetConnectionTarget(keepingDiscovery: Bool = false) {
        savedLoginAccount = nil
        if !keepingDiscovery { candidates = []; selected = "" }
        userName = ""; password = ""; confirmation = ""
        connectionStep = ""; registrationRecovery = .idle
        trialOnPersonalSpace = false; trialDays = nil
        serverName = ""; serverUpdatePlanBadge = nil; serverVersion = ""
        status = "remote.idle"; detail = ""
    }
    func beginConnection() {
        if savedSwitch.pending { savedSwitch.finish(connectionOwner) }
        cancelJob(.connection)
        connectionOwner = UUID()
        discovery.stop()
        importedConnection = nil
        accessName = ""; accessCode = ""; directURL = ""; qrText = ""
        resetConnectionTarget()
    }
    func leaveConnection(_ owner: UUID, discardScan: Bool = false) {
        guard connectionOwner == owner else { return }
        let previousStatus = discardScan ? "remote.idle" : status
        beginConnection()
        if let account {
            serverName = service.serverName ?? account.serverName ?? ""
            serverUpdatePlanBadge = service.serverUpdatePlanBadge
            serverVersion = service.serverVersion ?? ""
            status = previousStatus
        }
    }
    func editConnectionTarget(keepingDiscovery: Bool = false) {
        guard !busy, !registrationNeedsRefresh else { return }
        resetConnectionTarget(keepingDiscovery: keepingDiscovery)
    }

    func pasteConnectionLink(decoded: (AccessCodeFields) -> Void) {
        guard !busy else { return }
        let board = UIPasteboard.general
        guard let value = ConnectionPaste.value(count: board.numberOfItems,
            hasText: board.hasStrings, hasURL: board.hasURLs,
            text: { board.string }, url: { board.url?.absoluteString }) else {
            status = "error.connection_clipboard"
            return
        }
        applyQR(value, decoded:decoded)
    }

    // Decode before changing the current form. A duplicate URL or a link to
    // the active NAS must not discard an in-progress form or start a login.
    func applyQR(_ raw: String, decoded: (AccessCodeFields) -> Void) {
        do {
            decoded(try AccessCodeService.parse(raw, connectionCardOnly: ProductPalette.isFlashNAS))
        } catch { status = "error.\((error as? ClientFailure)?.code ?? "invalid_qr")" }
    }
    func installQR(_ fields: AccessCodeFields) {
        guard !busy, !registrationNeedsRefresh else { return }
        resetConnectionTarget()
        accessName = fields.accessName; importedConnection = fields
        accessCode = fields.accessCode; directURL = fields.directURL
        userName = fields.userName; password = fields.password; qrText = ""
        status = "qr.ready"
    }
    func reportQRScannerFailure(_ stage: String) {
        platform.event("ios.qr_scanner.failed", level: "WARN", fields: ["stage": stage])
    }
    func readQRImage(_ provider: NSItemProvider, decoded: @escaping (AccessCodeFields) -> Void) {
        executeConnection { request in
            let imported = try await LocalMediaService.importProvider(provider, platform: self.platform)
            defer { try? FileManager.default.removeItem(at: imported.url) }
            try self.checkConnection(request)
            let raw = try await AccessCodeService.recognize(imported.url)
            try self.checkConnection(request)
            let fields = try AccessCodeService.parse(raw, connectionCardOnly: ProductPalette.isFlashNAS)
            // Release the recognition job before the consent-gated connection check.
            self.jobID = UUID(); self.job = nil; self.jobScope = .general; self.busy = false
            decoded(fields)
        }
    }
    func resolve() {
        let name = accessName.trimmingCharacters(in: .whitespacesAndNewlines)
        let code = accessCode.trimmingCharacters(in: .whitespacesAndNewlines)
        let imported = importedConnection?.imported
        guard !registrationNeedsRefresh else { return }
        executeConnection { request in
            let values = try await self.service.resolve(name: name, code: code, imported: imported)
            try self.checkConnection(request)
            self.candidates = values; self.selected = values.first?.id ?? ""
        }
    }
    func useDirect() {
        do {
            let url = try RemoteClientService.origin(directURL, allowLocalHTTP: true)
            choose(ServiceCandidate(url: url, lan: RemoteClientService.localHost(url.host ?? ""), expectedDeviceID: nil))
        } catch { status = "error.invalid_address" }
    }
    private var connectionRequest: ProductConnectionRequest {
        ProductConnectionRequest(owner: connectionOwner, generation: generation, session: account?.generation)
    }
    private func checkConnection(_ request: ProductConnectionRequest) throws {
        try Task.checkCancellation()
        guard connectionRequest == request else { throw CancellationError() }
    }
    private func executeConnection(_ block: @escaping (ProductConnectionRequest) async throws -> Void) {
        guard !busy else { return }
        beginManualLogin()
        let request = connectionRequest
        execute(.connection) {
            try self.checkConnection(request)
            try await block(request)
        }
    }
    private var selectedCandidate: ServiceCandidate? { candidates.first(where: { $0.id == selected }) }

    @discardableResult
    private func readSetup(_ candidate: ServiceCandidate, expectedDeviceID: String?, request: ProductConnectionRequest) async throws -> ServiceCandidate {
        try checkConnection(request)
        if let expectedDeviceID, let actual = candidate.expectedDeviceID, actual != expectedDeviceID {
            throw ClientFailure("identity_mismatch")
        }
        let setup = try await service.bootstrap(candidate)
        try checkConnection(request)
        guard ProductConnectionRequest.matchesDevice(setup.candidate.expectedDeviceID,
            expected: expectedDeviceID, candidate: candidate.expectedDeviceID) else {
            throw ClientFailure("identity_mismatch")
        }
        guard registrationRecovery.accept(step: setup.step) else { throw ClientFailure("invalid_response") }
        if connectionStep == "LOGIN", setup.step == "REGISTER" {
            userName = ""; password = ""; confirmation = ""
        }
        candidates = [setup.candidate]; selected = setup.candidate.id
        trialOnPersonalSpace = setup.step == "REGISTER" && setup.trialOnPersonalSpace
        trialDays = trialOnPersonalSpace ? setup.trialDays : nil
        connectionStep = setup.step; serverName = setup.name
        serverVersion = setup.serverVersion; serverUpdatePlanBadge = setup.updatePlanBadge
        if setup.step != "REGISTER" { confirmation = "" }
        if setup.step == "SETUP_UNAVAILABLE" {
            password = ""
            throw ClientFailure("registration_disabled")
        }
        return setup.candidate
    }
    func choose(_ candidate: ServiceCandidate) {
        guard !busy, !registrationNeedsRefresh else { return }
        discovery.stop()
        resetConnectionTarget()
        candidates = [candidate]; selected = candidate.id
        directURL = candidate.displayAddress ?? ""
        executeConnection { request in
            try await self.readSetup(candidate, expectedDeviceID: candidate.expectedDeviceID, request: request)
        }
    }
    func loginProductDirect(host: String, port: String, secure: Bool) {
        connectProduct {
            try RemoteClientService.directCandidate(host: host, port: port, secure: secure)
        }
    }
    func reloginSavedAccount() {
        guard let saved = savedLoginAccount, !registrationNeedsRefresh else { return }
        let submittedPassword = password
        executeConnection { request in
            let value = try await self.service.loginSavedAccount(saved, candidate: saved.candidate, password: submittedPassword)
            try self.checkConnection(request)
            guard value.deviceID == saved.deviceID, value.userID == saved.userID else { throw ClientFailure("identity_mismatch") }
            self.acceptProductLogin(value)
        }
    }
    func loginSelectedAccount(host: String, port: String, secure: Bool) {
        guard let existing = selectedCandidate, let identity = existing.expectedDeviceID else {
            status = "error.identity_mismatch"; return
        }
        connectProduct {
            if existing.tailcat { return existing }
            let updated = try RemoteClientService.directCandidate(host: host, port: port, secure: secure)
            return ServiceCandidate(url: updated.url, lan: updated.lan, expectedDeviceID: identity)
        }
    }
    func loginProductCode() {
        let name = accessName, code = accessCode, imported = importedConnection?.imported
        connectProduct {
            let values = try await self.service.resolve(name: name, code: code, imported: imported)
            guard let candidate = values.first else { throw ClientFailure("no_candidates") }
            return candidate
        }
    }
    private func connectProduct(_ resolveCandidate: @escaping () async throws -> ServiceCandidate) {
        guard !registrationNeedsRefresh, connectionStep != "REGISTER" else { return }
        let previous = selectedCandidate?.expectedDeviceID ?? importedDeviceID
        let login = connectionStep == "LOGIN" && previous != nil
        let submittedName = userName.trimmingCharacters(in: .whitespacesAndNewlines)
        let submittedPassword = password
        executeConnection { request in
            let candidate = try await resolveCandidate()
            let checked = try await self.readSetup(candidate, expectedDeviceID: previous, request: request)
            // Only a second, explicit login to the same NAS may send credentials.
            guard login, self.connectionStep == "LOGIN" else { return }
            let value = try await self.service.login(checked, name: submittedName, password: submittedPassword)
            try self.checkConnection(request)
            self.acceptProductLogin(value)
        }
    }
    private func acceptProductLogin(_ value: ClientAccount) {
        let sameAccount = interruptedAccount.map { $0.deviceID == value.deviceID && $0.userID == value.userID } == true
        // Adding a NAS can replace a live account without going through logout.
        // Only retire the old UI. The SDK already owns the verified new session.
        if account != nil && !sameAccount { clearSessionPresentation() }
        serverName = service.serverName ?? value.serverName ?? ""
        serverVersion = service.serverVersion ?? ""; connectionStep = "LOGIN"
        account = value; personalRoot = service.personalRoot; needsPasswordChange = service.needsPasswordChange
        serverUpdatePlanBadge = service.serverUpdatePlanBadge
        if !sameAccount { path = personalRoot ?? ""; nodes = []; directoryPages = []; listedPath = ""; resetLibrary(); albumNodes = [] }
        password = ""; confirmation = ""; accessCode = ""; importedConnection = nil
        registrationRecovery = .idle; trialOnPersonalSpace = false; trialDays = nil
        interruptedAccount = nil; authenticationRequired = false; savedLoginAccount = nil
        productLoginCompletion = UUID()
    }
    func register() {
        guard !busy, registrationNeedsRefresh || connectionStep == "REGISTER",
              let candidate = selectedCandidate, let deviceID = candidate.expectedDeviceID, !deviceID.isEmpty else { return }
        let submittedName = userName.trimmingCharacters(in: .whitespacesAndNewlines)
        let submittedPassword = password
        let submittedConfirmation = confirmation
        let recovery = registrationRecovery
        executeConnection { request in
            let value = try await recovery.submit(
                check: { try self.checkConnection(request) },
                update: { state in
                    self.registrationRecovery = state
                    if state == .checkingLogin {
                        self.connectionStep = "LOGIN"; self.confirmation = ""
                        self.trialOnPersonalSpace = false; self.trialDays = nil
                    }
                },
                register: {
                    try await self.service.register(candidate, name: submittedName, password: submittedPassword, confirmation: submittedConfirmation)
                },
                login: { try await self.service.login(candidate, name: submittedName, password: submittedPassword) },
                refresh: { try await self.readSetup(candidate, expectedDeviceID: deviceID, request: request) }
            )
            if let value {
                try self.checkConnection(request)
                self.acceptProductLogin(value)
            }
        }
    }
    private var setupSession: UUID? {
        guard let account, accountRole == .admin, !account.offline, !needsPasswordChange,
              !authenticationRequired, personalRoot == nil,
              account.generation == service.account?.generation else { return nil }
        return account.generation
    }
    func closeHostBrowser() {
        cancelJob(.hostBrowser)
        hostBrowserID = UUID()
        hostRequestedPath = nil
        hostBrowseError = nil
        hostDirectories = []; hostPath = nil; hostParent = nil; hostNext = nil
    }
    func retryHostBrowse() {
        guard hostBrowseError != nil else { return }
        browseHost(hostRequestedPath, next: hostNext != nil)
    }
    func browseHost(_ path: String?, next: Bool = false) {
        guard !busy, !personalSetupFieldsLocked, let session = setupSession else { return }
        let offset: Int
        if next {
            guard let more = hostNext, path == hostPath else { return }
            offset = more
        } else {
            // Don't leave an older directory selectable after a failed navigation.
            closeHostBrowser()
            offset = 0
        }
        hostRequestedPath = path
        hostBrowseError = nil
        let browser = hostBrowserID
        let mode = personalFolder.mode
        execute(.hostBrowser) {
            guard self.hostBrowserID == browser, self.setupSession == session, self.personalFolder.mode == mode else { return }
            do {
                let result = try await self.service.browseDirectories(path: path, offset: offset, expectedSession: session)
                try Task.checkCancellation()
                guard self.hostBrowserID == browser, self.setupSession == session, self.personalFolder.mode == mode else { return }
                if next && self.hostPath != result.path { throw ClientFailure("invalid_response") }
                self.hostDirectories = next ? self.hostDirectories + result.entries : result.entries
                self.hostPath = result.path; self.hostParent = result.parent; self.hostNext = result.next
            } catch {
                guard self.hostBrowserID == browser, self.setupSession == session, self.personalFolder.mode == mode, !Task.isCancelled else { return }
                self.hostBrowseError = "error.\((error as? ClientFailure)?.code ?? "operation_failed")"
            }
        }
    }
    func selectCurrentHostFolder() -> Bool {
        guard !busy, !personalSetupFieldsLocked, setupSession != nil, let path = hostPath, !path.isEmpty else { return false }
        personalFolder.select(path)
        return true
    }
    func initialize() {
        guard !busy, let session = setupSession, let destination = personalFolder.destination else { return }
        let submittedNickname = nickname
        execute {
            guard self.setupSession == session else { return }
            defer {
                if self.setupSession == session {
                    self.personalSetupNeedsRefresh = self.service.personalSetupNeedsRefresh(session: session)
                    self.personalSetupTargetLocked = self.service.personalSetupTargetLocked(session: session)
                }
            }
            switch destination {
            case let .create(parent, name):
                try await self.service.initialize(parent: parent, directoryName: name, nickname: submittedNickname, expectedSession: session)
            case let .existing(root):
                try await self.service.initializeExisting(existingRoot: root, nickname: submittedNickname, expectedSession: session)
            }
            try Task.checkCancellation()
            guard self.setupSession == session else { return }
            self.account = self.service.account
            self.personalRoot = self.service.personalRoot; self.path = self.personalRoot ?? ""
            self.personalFolder = ProductPersonalFolder(name: self.account?.userName ?? "")
            self.nickname = ""
        }
    }
    func refreshAssignedSpace() {
        guard let session = account?.generation, accountRole == .member, !needsPasswordChange, personalRoot == nil else {return}
        execute {
            guard self.account?.generation == session, self.service.account?.generation == session else {return}
            try await self.service.priorityProbe()
            try Task.checkCancellation()
            guard self.account?.generation == session, self.service.account?.generation == session else {return}
            self.account = self.service.account
            self.personalRoot = self.service.personalRoot
            self.path = self.personalRoot ?? ""
        }
    }
    func changePassword() {
        guard let session = account?.generation else { return }
        let old = password, replacement = replacementPassword
        execute {
            guard self.account?.generation == session else { return }
            try await self.service.changePassword(old: old, replacement: replacement)
            guard self.account?.generation == session else { return }
            self.clearSession(); self.password = ""; self.replacementPassword = ""; self.confirmation = ""
        }
    }
    private func clearSession() {
        beginConnection()
        clearSessionPresentation()
        service.disconnect()
        account = nil
    }
    private func clearSessionPresentation() {
        cancelHandoff()
        externalFailure=false;filePreparationFailed=false
        savedLoginAccount = nil
        invalidateNavigationCatalog()
        clearFileLocationBoundary()
        previewPresentation = UUID(); previewLocationHandler = nil
        invalidateSavedAccountsRead()
        ProductNotifications.shared.clear(scope:downloadScope)
        openDownloadTasks = false
        interruptedAccount = nil; authenticationRequired = false
        storageDevicesRequest = UUID(); storageDevicesJob?.cancel(); storageDevicesJob = nil
        storageDevices = nil; storageDevicesLoading = false; storageDevicesFailed = false
        dismissPreviewShare();previewActionMessage="";previewOriginal=false;previewOriginalCached=nil;previewFromAlbum=false
        fileFavoriteOverrides=[:];fileFavoritesRevision=0;fileFavoriteMessage=""
        fileOptions=RemoteDirectoryOptions(sort:.modifiedAt,descending:true);listedOptions=nil
        resetPreviewSequence()
        cancelAlbumLoading()
        listingGeneration = UUID(); listingJob?.cancel(); listingJob = nil
        directoryPages = []; directoryLoading = false; directoryNotice = ""; imageNotice = ""
        stopMedia(); nodes = []; resetLibrary(); albumID = nil
        selectedNode = nil; preview = nil; previewSequence = []; previewMutationRunning=false; path = ""; more = false; moreAlbums = false
        personalRoot = nil; needsPasswordChange = false
        listedPath = ""; mediaPath = ""; presentingMedia = false
        albumNodes = []; albumName = ""; albumMediaPage = 1; moreAlbumMedia = false
        page = 1; albumPage = 1
    }
    private func resetDownloadPresentation() {
        downloadNoticeJob?.cancel(); downloadNoticeJob=nil
        lastAlbumResultID=nil; focusedAlbumTask=nil
        receiptIDs.removeAll(); downloadFeedback=""; completedUploadID=nil
        downloadJob?.cancel(); downloadJob=nil; downloadAdmission=UUID(); downloads=[]; downloading=false;backupRecordActions=[];taskHistoryIDs=[]
        downloadControlNotices=[]
        backupStates = nil; activeTaskCount = nil
        downloadsRequest=UUID(); downloadsLoaded=false; downloadsLoading=false; downloadsError=""; downloadsMore=false; downloadsPage=1
        downloadedFile = nil; transferStatus = "remote.idle"
    }
    @Published private(set) var savedAccounts: [ClientAccount] = []
    @Published private(set) var savedComputers: [IosSavedComputer] = []
    @Published private(set) var removingLocalData = false
    @Published var removalFailure: String?
    @Published private(set) var removalCompleted: UUID?
    func isCurrent(_ value: ClientAccount) -> Bool {
        guard let active = account, !authenticationRequired, !needsPasswordChange,
              let connected = service.account, active.generation == connected.generation,
              active.deviceID == connected.deviceID, active.userID == connected.userID else { return false }
        return active.deviceID == value.deviceID && active.userID == value.userID
    }
    func accountNumber(_ value: ClientAccount) -> String? {
        savedComputers.contains { $0.deviceId == value.deviceID && $0.numberedUsers.contains(value.userID) } ? value.userID : nil
    }
    func removeReviewed(_ review: IosRemovalReview, stopPending: Bool) async throws -> String? {
        guard !busy, !removingLocalData, review.canRemove, !review.needsTaskConsent || stopPending else {
            return "CHANGED"
        }
        removingLocalData = true
        defer { removingLocalData = false }
        let previous = account?.generation
        let device = review.deviceId
        let result = try await service.confirmRemoval(review, stopPending: stopPending)
        func removed(_ value: ClientAccount) -> Bool {
            value.deviceID == device && (result.forgotten || result.removedUsers.contains(value.userID))
        }
        func disconnected(_ value: ClientAccount) -> Bool {
            removed(value) || (value.deviceID == device && result.disconnectedUsers.contains(value.userID))
        }
        invalidateSavedAccountsRead()
        for value in savedAccounts.filter(removed) {
            if let scope = RemoteClientService.downloadNotificationTarget(value) {
                ProductNotifications.shared.clear(scope: scope)
            }
        }
        savedAccounts.removeAll(where: removed)
        if result.forgotten { savedComputers.removeAll { $0.deviceId == device } }
        let reset = previous == account?.generation && (account.map(disconnected) == true ||
            (account == nil && interruptedAccount.map(disconnected) == true))
        if reset {
            logout()
        } else {
            if interruptedAccount.map(disconnected) == true { interruptedAccount = nil; authenticationRequired = false }
            if savedLoginAccount.map(removed) == true || (result.forgotten &&
                (importedDeviceID == device || selectedCandidate?.expectedDeviceID == device)) {
                leaveConnection(connectionOwner)
            }
        }
        if restoringIdentity.map(removed) == true { restoringIdentity = nil }
        if reset || !result.removedUsers.isEmpty || result.forgotten { removalCompleted = UUID() }
        await loadSavedAccounts()
        return result.problem
    }
    @Published private(set) var savedAccountsLoaded=false
    @Published private(set) var savedAccountsLoading=false
    @Published private(set) var savedAccountsFailed=false
    private var savedAccountsRequest=UUID()
    private var savedAccountsJob:Task<Void,Never>?
    enum StartupRestore { case pending, restoring, failed, finished }
    @Published private(set) var startupRestore: StartupRestore = .pending
    @Published private(set) var restoringIdentity: ClientAccount?
    private var attemptedRestore = false
    private func invalidateSavedAccountsRead() {
        savedAccountsRequest=UUID();savedAccountsJob?.cancel();savedAccountsJob=nil;savedAccountsLoading=false
    }
    func loadSavedAccounts() async {
        if let savedAccountsJob {await savedAccountsJob.value;return}
        let request=UUID()
        savedAccountsRequest=request;savedAccountsLoading=true;savedAccountsFailed=false
        let task=Task { @MainActor in
            defer {if self.savedAccountsRequest==request {self.savedAccountsLoading=false;self.savedAccountsJob=nil}}
            do {
                let result=try await self.service.savedDirectory()
                try Task.checkCancellation()
                guard self.savedAccountsRequest==request else {return}
                self.savedComputers=result.computers
                self.savedAccounts=result.accounts;self.savedAccountsLoaded=true
            } catch {
                if self.savedAccountsRequest==request,!Task.isCancelled {self.savedAccountsFailed=true}
            }
        }
        savedAccountsJob=task
        await task.value
    }
    /// After first consent the user may already be signing in to a specific NAS.
    /// A delayed automatic restore would reset that form or select a different account.
    func beginManualLogin() {
        guard !attemptedRestore, !busy, account == nil else { return }
        attemptedRestore = true
        startupRestore = .finished
    }
    func restoreOnce() {
        guard !attemptedRestore, !busy, account == nil else { return }
        attemptedRestore = true
        restoreAccount(nil, atStartup: true)
    }
    func retryStartupRestore() {
        guard startupRestore == .failed, !busy else { return }
        restoreAccount(nil, atStartup: true)
    }
    func prepareBackgroundBackup() async -> UUID? {
        guard !Task.isCancelled else { return nil }
        restoreOnce()
        if jobScope == .startupRestore { await job?.value }
        guard !Task.isCancelled, !busy, ready, !authenticationRequired, let account, !account.offline,
              account.generation == service.account?.generation else { return nil }
        return account.generation
    }
    func restoreAccount(_ target: ClientAccount?, atStartup: Bool = false) {
        guard !busy else { return }
        if !atStartup { beginManualLogin() }
        logout()
        savedLoginAccount = target
        let owner = generation
        let form = connectionOwner
        if atStartup { startupRestore = .restoring }
        if let target {
            savedSwitch.begin(form)
            serverName = target.serverName ?? ""; userName = target.userName
            candidates = [target.candidate]; selected = target.candidate.id; directURL = target.candidate.displayAddress ?? ""
            connectionStep = "LOGIN"
        }
        execute(atStartup ? .startupRestore : .connection) {
            defer { if target != nil { self.savedSwitch.finish(form) } }
            guard self.generation == owner, atStartup || self.connectionOwner == form else { throw CancellationError() }
            let restored: ClientAccount?
            do {
                if atStartup {
                    let selected = try await self.service.selectedAccountPresentation()
                    try Task.checkCancellation()
                    guard self.generation == owner, let selected else { return }
                    self.restoringIdentity = selected
                    restored = try await self.service.restore(deviceID: selected.deviceID, userID: selected.userID)
                } else {
                    restored = try await self.service.restore(deviceID: target?.deviceID, userID: target?.userID)
                }
            }
            catch {
                guard self.generation == owner, atStartup || self.connectionOwner == form, !Task.isCancelled else { return }
                if let known = self.service.recoveryAccount,
                   let expected = target ?? self.restoringIdentity,
                   known.deviceID == expected.deviceID, known.userID == expected.userID {
                    if atStartup { self.startupRestore = .finished; self.restoringIdentity = nil }
                    self.account = known
                    self.requireAuthentication(known, state: "LOGIN_REQUIRED")
                    return
                }
                if atStartup { self.startupRestore = .failed; self.restoringIdentity = nil }
                throw error
            }
            guard let value = restored else {
                if target != nil { throw ClientFailure("offline_account_missing") }
                return
            }
            try Task.checkCancellation()
            if let target, target.deviceID != value.deviceID || target.userID != value.userID {
                throw ClientFailure("session_changed")
            }
            guard self.generation == owner, atStartup || self.connectionOwner == form else { throw CancellationError() }
            self.account = value; self.personalRoot = self.service.personalRoot
            self.serverUpdatePlanBadge = self.service.serverUpdatePlanBadge
            self.needsPasswordChange = self.service.needsPasswordChange
            self.path = self.personalRoot ?? ""; self.userName = value.userName
            self.candidates = [value.candidate]; self.selected = value.candidate.id
            self.password = ""; self.accessCode = ""
            if !value.offline {
                self.serverName = self.service.serverName ?? value.serverName ?? ""
                self.serverVersion = self.service.serverVersion ?? ""
                self.serverUpdatePlanBadge = self.service.serverUpdatePlanBadge
            }
        }
    }
    func signOut() {
        guard !busy else { return }
        let owner = generation
        cancelDownloadNotification()
        execute {
            do { try await self.service.signOut() }
            catch { if self.generation == owner { self.clearSession() }; throw error }
            guard self.generation == owner else { return }
            self.clearSession(); self.password = ""; self.serverName = ""; self.serverUpdatePlanBadge = nil
            await self.loadSavedAccounts()
        }
    }
    // Runtime reset for navigation. Explicit user logout uses signOut().
    func logout() {
        startupRestore = .finished
        restoringIdentity = nil
        invalidateSavedAccountsRead(); generation = UUID(); job?.cancel(); job = nil; busy = false
        priorityJob?.cancel(); priorityJob = nil; priorityProbeRunning = false; priorityProbeStatus = "remote.idle"
        clearSession(); serverName = ""; serverUpdatePlanBadge = nil; serverVersion = ""; password = ""; confirmation = ""; replacementPassword = ""; status = "remote.signed_out"
    }
    func openOffline() {
        guard !busy, !removingLocalData, let target = account else { return }
        let returning = authenticationRequired
        let originalPath = path
        do {
            // Do not log out before choosing the offline owner. A different account may
            // have been the last one to enter a password on this phone.
            let value = try service.openOffline(for: target)
            if !returning {
                generation = UUID()
                priorityJob?.cancel(); priorityJob = nil; priorityProbeRunning = false; priorityProbeStatus = "remote.idle"
                clearSessionPresentation()
            }
            beginConnection()
            serverName = value.serverName ?? ""
            authenticationRequired = false; interruptedAccount = nil
            account = value; personalRoot = service.personalRoot
            serverUpdatePlanBadge = service.serverUpdatePlanBadge
            path = returning && !originalPath.isEmpty ? originalPath : personalRoot ?? ""
            status = "account.offline_mode"
        } catch { status = "error.\((error as? ClientFailure)?.code ?? "operation_failed")" }
    }
    func isFileFavorite(_ node:RemoteNode) -> Bool { node.storageReference.flatMap { fileFavoriteOverrides[$0] } ?? node.favorite }
    func observeFileFavorites(_ nodes:[RemoteNode],complete:Bool) {
        let paths=Set(nodes.compactMap(\.storageReference))
        var updated=fileFavoriteOverrides
        if complete {
            for path in updated.keys {updated[path]=paths.contains(path)}
        }
        for path in paths {updated[path]=true}
        fileFavoriteOverrides=updated
    }
    func setFileFavorite(_ node:RemoteNode, selected:Bool) {
        guard !busy, let reference=node.storageReference, let session=account?.generation else {return}
        execute {
            do {
                try await self.service.setFileFavorite(path:reference,selected:selected)
                try Task.checkCancellation()
                guard self.account?.generation == session else {return}
                self.fileFavoriteOverrides[reference]=selected
                self.fileFavoritesRevision += 1
                self.fileFavoriteMessage=selected ? "product.favorite_added" : "product.favorite_removed"
            } catch {
                if !Task.isCancelled && self.account?.generation == session {self.fileFavoriteMessage="product.favorite_failed"}
                throw error
            }
        }
    }
    func resumeVisibleDirectory() {
        guard ready, !authenticationRequired, !path.isEmpty else { return }
        if path == personalRoot { loadStorageDevices() }
        if directoryPages.first?.local != false { startListing(page: 1) }
    }
    func refresh() { list() }
    func list() {
        guard !busy else { return }
        ensureNavigationCatalog()
        if path == personalRoot { loadStorageDevices(force:true) }
        stopMedia(); selectedNode = nil; preview = nil
        startListing(page: 1)
    }
    /// Both reads are account-owned and shared with the file root. A page waits for the
    /// existing jobs instead of ending pull-to-refresh when those jobs are merely launched.
    func awaitStorageDevices(force:Bool=false) async {
        guard !Task.isCancelled else {return}
        if browsingCache {
            if navigationCatalog == nil || navigationFailed {
                ensureNavigationCatalog(retry:true)
            }
            await navigationJob?.value
            return
        }
        ensureNavigationCatalog(retry:force || navigationFailed)
        loadStorageDevices(force:force)
        let catalogRead=navigationJob,devicesRead=storageDevicesJob
        await catalogRead?.value
        await devicesRead?.value
    }
    func loadStorageDevices(force: Bool = false) {
        ensureNavigationCatalog()
        guard ready, !browsingCache, let session = account?.generation, !storageDevicesLoading,
              force || storageDevices == nil else { return }
        guard account?.offline != true,!authenticationRequired,!needsPasswordChange else { storageDevicesFailed = true; return }
        let source=account?.offline == true
        let request = UUID(); storageDevicesRequest = request
        storageDevicesLoading = true; storageDevicesFailed = false
        storageDevicesJob = Task {
            defer {
                if storageDevicesRequest == request {
                    storageDevicesLoading = false; storageDevicesJob = nil
                }
            }
            do {
                let devices = try await service.storageDevices(expectedSession:session)
                guard !Task.isCancelled, storageDevicesRequest == request,
                      account?.generation == session,account?.offline==source,
                      service.account?.generation==session,service.account?.offline==source,
                      !authenticationRequired,!needsPasswordChange else { return }
                storageDevices = devices
            } catch {
                guard !Task.isCancelled, storageDevicesRequest == request,
                      account?.generation == session,account?.offline==source,
                      service.account?.generation==session,service.account?.offline==source,
                      !authenticationRequired,!needsPasswordChange else { return }
                storageDevicesFailed = true
            }
        }
    }
    @discardableResult func enter(_ node: RemoteNode, previewContext: [RemoteNode] = [], fromAlbum: Bool = false,
                                  locationHandler: ((RemoteFileLocation,UUID) -> Bool)? = nil) -> Bool {
        guard !busy else { return false }
        if !node.directory && RemoteClientService.opensExternally(node) {
            openInSystem(node)
            return false
        }
        previewPresentation = UUID(); previewLocationHandler = locationHandler
        resetPreviewSequence()
        previewFromAlbum=fromAlbum
        previewSequence = Self.previewable(previewContext)
        if !previewSequence.contains(where: { $0.path == node.path }) { previewSequence = [] }
        openPreviewNode(node)
        return true
    }
    /// A search handler owns this action even when its origin has expired; never fall back to global Files.
    func routePreviewLocation(_ location:RemoteFileLocation,session:UUID) -> Bool {
        guard let handler = previewLocationHandler else { return false }
        let owner = previewPresentation
        guard presentingMedia, account?.generation == session, !busy, !authenticationRequired, !needsPasswordChange else { return true }
        if handler(location,session) { dismissMedia(owner:owner) }
        return true
    }
    private static func previewable(_ nodes:[RemoteNode])->[RemoteNode] {
        var seen = Set<String>()
        return nodes.filter { !$0.directory && ($0.image || $0.playable) && seen.insert($0.path).inserted }
    }
    func setFileOptions(_ options:RemoteDirectoryOptions) {
        guard !busy,fileOptions != options else {return}
        resetPreviewSequence()
        // Filtering changes the source; ordering only changes the loaded window.
        if fileOptions.includeHidden != options.includeHidden {invalidateFileSelectionSource()}
        fileOptions=options
        list()
    }
    static func mediaDate(_ node: RemoteNode) -> Date {
        guard let millis = node.taken.flatMap({ Int64($0) }) ?? Int64(node.modified) else { return .distantPast }
        return Date(timeIntervalSince1970: Double(millis) / 1000)
    }
    func enterDirectoryPreview(_ node:RemoteNode,owner:FileNavigationOwner?=nil) {
        guard !busy,navigationIsCurrent(owner ?? navigationOwner) else {return}
        if node.directory {_ = navigateDirectory(node.path,owner:owner ?? navigationOwner);return}
        let source=ProductPreviewSource.directory(path:listedPath,options:listedOptions ?? fileOptions)
        var locationHandler:((RemoteFileLocation,UUID)->Bool)?
        if let journey=searchDirectoryJourneyIDs.last {
            locationHandler = { [weak self] location,session in
                guard let self,self.searchDirectoryJourneyIDs.last==journey else {return false}
                return self.openFileLocation(location,session:session)
            }
        }
        enter(node,previewContext:nodes,locationHandler:locationHandler)
        if previewPosition != nil {previewSource=source}
    }
    func enterAlbumPreview(_ node:RemoteNode) {
        guard !busy else {return}
        let source=ProductPreviewSource.album(request:albumRequest)
        enter(node,previewContext:orderedAlbumPreview(),fromAlbum:true)
        if previewPosition != nil {previewSource=source}
    }
    func orderedAlbumPreview() -> [RemoteNode] {
        // The NAS already sorts captured media. Files without capture metadata can fall on any day.
        guard albumNodes.contains(where: { $0.taken == nil || $0.taken?.isEmpty == true }) else { return albumNodes }
        return albumNodes.sorted { Self.mediaDate($0) > Self.mediaDate($1) }
    }
    func enterWallPreview(_ node: RemoteNode, window: [RemoteNode], wall: WallPages, index: Int) {
        guard !busy, !wall.disposed, account?.generation == wall.scope.session,
              let position = wall.timeline.position(index:Int32(index)),
              window.indices.contains(Int(position.local)), window[Int(position.local)].id == node.id,
              enter(node,previewContext:window,fromAlbum:true) else {return}
        previewWall = wall
        wallPosition = position
    }

    func retryPreviewPage() {movePreview(previewWall == nil ? 1 : wallRetryDirection)}

    private func moveInWall(_ wall: WallPages, by offset: Int) {
        guard let current = wallPosition, let next = current.adjacent(direction:Int32(offset)),
              wall.scope.session == account?.generation, !wall.disposed else {return}
        let request = previewRequest
        previewPaging = true
        wallRetryDirection = offset
        previewPageJob = Task { @MainActor in
            defer {if previewRequest == request {previewPaging = false; previewPageJob = nil}}
            do {
                let window: [RemoteNode]
                if current.page == next.page { window = previewSequence }
                else { window = try await wall.page(at:Int(next.index)) }
                guard !Task.isCancelled, previewRequest == request, presentingMedia, !wall.disposed,
                      previewWall === wall, account?.generation == wall.scope.session,
                      window.indices.contains(Int(next.local)) else {return}
                wallPosition = next
                previewSequence = window
                openPreviewNode(window[Int(next.local)])
            } catch {
                if !Task.isCancelled, previewRequest == request, account?.generation == wall.scope.session {
                    previewPageError = "product.preview_page_failed"
                }
            }
        }
    }

    func movePreview(_ offset: Int) {
        guard !busy, !previewPaging, offset == -1 || offset == 1, let position = previewPosition else {return}
        previewPageError=""
        if let wall = previewWall {moveInWall(wall, by:offset); return}
        if previewSequence.indices.contains(position + offset) {openPreviewNode(previewSequence[position + offset])}
        else if offset == 1 && previewHasMore {loadNextPreview()}
    }
    private func loadNextPreview() {
        let request=previewRequest, session=account?.generation, source=previewSource
        previewPaging=true;previewPageError=""
        previewPageJob=Task {
            defer {if previewRequest == request {previewPaging=false;previewPageJob=nil}}
            do {
                // Reuse the source page window. Only read another page when the user reaches its edge.
                repeat {
                    let items:[RemoteNode]
                    switch source {
                    case .fixed: return
                    case .directory(let path,let options):
                        guard listedPath == path,listedOptions == options else {throw CancellationError()}
                        if !directoryLoading {startListing(page:previewRetryPage ?? page + 1)}
                        previewRetryPage=listingRequestedPage
                        await listingJob?.value
                        try Task.checkCancellation()
                        guard listedPath == path,listedOptions == options else {throw CancellationError()}
                        if directoryNotice.hasPrefix("error.") {throw ClientFailure(String(directoryNotice.dropFirst(6)))}
                        previewRetryPage=nil
                        items=nodes
                    case .album(let albumToken):
                        guard albumRequest == albumToken else {throw CancellationError()}
                        if !albumLoading {loadAlbumPage()}
                        await albumJob?.value
                        try Task.checkCancellation()
                        guard albumRequest == albumToken else {throw CancellationError()}
                        if !albumError.isEmpty {throw ClientFailure(String(albumError.dropFirst(6)))}
                        items=orderedAlbumPreview()
                    }
                    guard previewRequest == request,account?.generation == session,presentingMedia else {return}
                    previewSequence=Self.previewable(items)
                    guard let position=previewPosition else {throw ClientFailure("operation_failed")}
                    if previewSequence.indices.contains(position + 1) {
                        openPreviewNode(previewSequence[position + 1]);return
                    }
                } while previewHasMore
            } catch {
                guard previewRequest == request,account?.generation == session,!Task.isCancelled else {return}
                previewPageError="product.preview_page_failed"
            }
        }
    }
    private func cancelPreviewPaging() {
        previewRequest=UUID();previewPageJob?.cancel();previewPageJob=nil
        if previewPaging {
            switch previewSource {
            case .directory(let path,let options) where listedPath == path && listedOptions == options:
                listingGeneration=UUID();listingJob?.cancel();listingJob=nil;directoryLoading=false
            case .album(let request) where albumRequest == request:
                cancelAlbumLoading();previewSource = .album(request:albumRequest)
            default: break
            }
        }
        previewPaging=false;previewPageError=""
    }
    private func resetPreviewSequence() {
        cancelPreviewPaging()
        if wallFavoritesChanged {
            if previewWall?.scope.session == account?.generation { albumWindowRevision &+= 1 }
            wallFavoritesChanged = false
        }
        previewWall = nil
        wallPosition = nil
        previewPaging=false;previewPageError="";previewSource = .fixed;previewSequence=[];previewRetryPage=nil
    }
    func cancelHandoff() {
        handoffID=UUID();filePreparing=false
        externalDocument?.retirePresentation();externalDocument=nil
    }
    func openInSystem(_ node:RemoteNode) {
        guard !busy, !node.directory, let session=account?.generation else {return}
        let nav=navigationOwner
        cancelHandoff()
        let id=handoffID
        filePreparing=true;filePreparationFailed=false;externalFailure=false
        execute {
            defer {if self.handoffID==id {self.filePreparing=false}}
            do {
                try await self.service.verifyFavoriteFile(node)
                guard self.handoffID==id,self.navigationIsCurrent(nav) else {return}
                let url=try await self.service.preparePreview(node,localOnly:self.browsingCache,expectedSession:session)
                guard !Task.isCancelled, self.handoffID==id, self.navigationIsCurrent(nav),
                      UIApplication.shared.applicationState == .active else {self.service.releaseFileShare(url);return}
                self.externalDocument=SystemShareExport(url:url,service:self.service)
            } catch {
                if !Task.isCancelled && self.handoffID==id && self.navigationIsCurrent(nav) {self.filePreparationFailed=true}
                throw error
            }
        }
    }
    private func openPreviewNode(_ node: RemoteNode) {
        if node.directory { _ = navigateDirectory(node.path,owner:navigationOwner) }
        else {
            stopMedia(); selectedNode = node; preview = nil; mediaPath = node.readPath; imageNotice = ""
            presentingMedia = true
            previewOriginal=false;previewOriginalCached=nil;previewActionMessage="";dismissPreviewShare()
            startPreview(node)
        }
    }

    var previewSelection: PreviewSelection? {
        guard presentingMedia, let session = account?.generation, let node = selectedNode,
              !authenticationRequired, !needsPasswordChange else { return nil }
        return PreviewSelection(session: session, presentation: previewPresentation, media: mediaGeneration,
            id: node.id, path: node.path, readPath: node.readPath, modified: node.modified,
            revision: node.revision, size: node.size, album: previewFromAlbum)
    }

    private func startPreview(_ node: RemoteNode) {
        switch PreviewStart.mode(image: node.image, motion: node.motionPhoto == true, playable: node.playable,
                                 localDocument: RemoteClientService.localPreview(node), offline: browsingCache) {
        case .still: image(original: false)
        case .motion, .player: play()
        case .document: previewDocument(node)
        }
    }
    private func previewDocument(_ node: RemoteNode, refresh: Bool = false) {
        guard !busy, let session = account?.generation else { return }
        if !refresh { releaseDocument() }
        documentHtml=nil;imageNotice="";presentingMedia=true
        let currentMedia=mediaGeneration
        execute {
            do {
                try await self.service.verifyFavoriteFile(node)
                if RemoteClientService.supportsTextPreview(name:node.name,size:node.size) {
                    let html=try await self.service.textPreview(path:node.readPath,name:node.name)
                    try Task.checkCancellation()
                    guard self.mediaGeneration==currentMedia else {throw CancellationError()}
                    self.documentHtml=html
                    return
                }
                let file = try await self.service.preparePreview(node, localOnly: self.browsingCache, refresh: refresh, expectedSession: session)
                guard !Task.isCancelled, self.mediaGeneration == currentMedia, self.account?.generation == session,
                      self.selectedNode?.readPath == node.readPath, self.presentingMedia else {
                    self.service.releaseFileShare(file)
                    throw CancellationError()
                }
                self.releaseDocument()
                self.documentPreview = file
            } catch {
                if self.mediaGeneration==currentMedia && !Task.isCancelled {self.imageNotice="product.preview_failed"}
                throw error
            }
        }
    }
    private func releaseDocument() {
        if let file = documentPreview {
            documentPreview = nil
            service.releaseFileShare(file)
        }
    }
    func replaceLocalPreview() {
        guard let node = selectedNode, !browsingCache, RemoteClientService.localPreview(node) else {return}
        previewDocument(node, refresh: true)
    }
    func clearLocalPreview(_ target: PreviewSelection) {
        guard previewSelection == target, !busy, !previewPaging else { return }
        // Do not let an in-flight still re-populate the preview after clearing.
        photoPreviewJob?.cancel()
        let pendingRead = photoPreviewJob
        execute {
            do {
                await pendingRead?.value
                try Task.checkCancellation()
                guard self.previewSelection == target else { throw CancellationError() }
                let items = try await self.service.previewFiles(path: target.readPath, expectedSession: target.session)
                for item in items {
                    try Task.checkCancellation()
                    guard self.previewSelection == target else { throw CancellationError() }
                    let removed = try await self.service.removePreview(item, expectedSession: target.session)
                    guard self.previewSelection == target else { throw CancellationError() }
                    if removed < item.bytes { self.previewActionMessage = "product.storage_partial"; return }
                }
                try Task.checkCancellation()
                guard self.previewSelection == target else { return }
                self.dismissMedia()
            } catch {
                if self.previewSelection == target && !Task.isCancelled { self.previewActionMessage = "product.storage_partial" }
                throw error
            }
        }
    }
    func retryPreview() {
        guard !busy, let node = selectedNode else { return }
        startPreview(node)
    }
    func parent() {
        guard let parent=RemoteClientService.containingDirectory(path) else {return}
        _ = navigateDirectory(parent,owner:navigationOwner)
    }
    func directorySize(_ node:RemoteNode,refresh:Bool,session:UUID) async throws -> Int64? {
        let started=generation
        guard account?.generation==session,!authenticationRequired,!needsPasswordChange else {throw ClientFailure("session_closed")}
        let result=try await service.directorySize(path:node.path,refresh:refresh,session:session)
        try Task.checkCancellation()
        guard generation==started,account?.generation==session,!authenticationRequired,!needsPasswordChange else {throw ClientFailure("session_closed")}
        return result
    }
    func readFileLocation(_ node:RemoteNode,session:UUID) async throws -> RemoteFileLocation? {
        let started=generation
        guard account?.generation==session,!authenticationRequired,!needsPasswordChange else {throw ClientFailure("session_closed")}
        let location=try await service.containingLocation(path:node.path,session:session)
        try Task.checkCancellation()
        guard generation==started,account?.generation==session,!authenticationRequired,!needsPasswordChange else {throw ClientFailure("session_closed")}
        return location
    }
    @discardableResult func openFileLocation(_ location:RemoteFileLocation,session:UUID)->Bool {
        guard account?.generation==session,!busy,!authenticationRequired,!needsPasswordChange else {return false}
        clearDeviceNavigation()
        installNavigation(location.navigationTarget,session:session,offline:account?.offline == true)
        list();return true
    }
    func clearFileLocationBoundary() {fileNavigationID=UUID();fileLocationBoundary=nil;fileLocationBoundarySession=nil}
    private func startListing(page: Int) {
        let enteredPath = path // Logical directory names may end in whitespace; never rename them here.
        let directory = enteredPath.isEmpty ? personalRoot ?? "" : enteredPath
        let requestedPath = page == 1 ? directory : listedPath
        let options=page == 1 ? fileOptions : listedOptions ?? fileOptions
        listingJob?.cancel(); listingGeneration = UUID()
        let generation = listingGeneration
        if requestedPath != listedPath || listedOptions != options { nodes = []; directoryPages = []; more = false; self.page = 1 }
        listedPath = requestedPath; path = requestedPath;listedOptions=options
        listingRequestedPage=page
        let owner=navigationOwner
        guard let session=owner.session else {return}
        // A saved directory can be renamed or replaced at the old path. Sort and page
        // by its stable identity, but keep the logical path for breadcrumbs and actions.
        let reference=searchDirectoryJourneyIDs.last.flatMap {favoriteDirectoryReferences[$0]?[requestedPath]}
        let linked=reference.flatMap {$0.id != requestedPath ? $0:nil}
        directoryLoading = true; directoryNotice = ""
        listingJob = Task {
            defer {
                if listingGeneration == generation && navigationIsCurrent(owner) {
                    directoryLoading = false; listingJob = nil
                    platform.event("ios.directory.finished",fields:["page":String(page),"count":String(nodes.count),"complete":String(!more),"code":directoryNotice])
                }
            }
            do {
                try await service.directory(path:requestedPath,page:page,options:options,expectedSession:session,reference:linked) { snapshot, error, refreshing, cacheSaved in
                    guard self.listingGeneration == generation,self.navigationIsCurrent(owner) else { return }
                    self.platform.event("ios.directory.snapshot",fields:["page":String(page),"count":String(snapshot?.items.count ?? 0),"source":snapshot?.local == true ? "LOCAL" : "REMOTE","refreshing":String(refreshing),"complete":String(snapshot?.hasMore == false),"code":error ?? ""])
                    if let snapshot {
                        // Pages remain visibly separate snapshots; an older saved page is never
                        // presented as part of a complete fresh server listing.
                        if page == 1 && !snapshot.local && !refreshing { self.directoryPages = [] }
                        self.directoryPages.removeAll { $0.number == page }
                        self.directoryPages.append(snapshot)
                        self.directoryPages.sort { $0.number < $1.number }
                        self.nodes = self.directoryPages.flatMap(\.items)
                        self.page = self.directoryPages.last?.number ?? page
                        self.more = self.directoryPages.last?.hasMore ?? false
                    }
                    self.directoryNotice = error.map { "error.\($0)" } ?? (!cacheSaved ? "cache.save_failed" : snapshot?.local == true ? "cache.saved_pages" : "")
                }
            } catch {
                guard listingGeneration == generation,navigationIsCurrent(owner), !Task.isCancelled else { return }
                if linked != nil {nodes=[];directoryPages=[];more=false}
                directoryNotice = "error.\((error as? ClientFailure)?.code ?? "network_failed")"
            }
        }
    }
    func createAlbum(_ name:String,session:UUID,isCurrent:@escaping ()->Bool,completion:@escaping (RemoteAlbum?,String?)->Void) {
        guard account?.generation==session,canMutateFiles,isCurrent() else {return}
        Task {
            do {
                try Task.checkCancellation()
                guard account?.generation==session,isCurrent() else {return}
                let album=try await service.createAlbum(name:name,expectedSession:session)
                guard account?.generation==session,isCurrent(),!Task.isCancelled else {return}
                albums.removeAll {$0.id==album.id};albums.insert(album,at:0)
                completion(album,nil)
            } catch {
                guard account?.generation==session,isCurrent(),!Task.isCancelled else {return}
                let code=(error as? ClientFailure)?.code ?? ""
                let message=code=="invalid_album_name" ? "product.album_name_invalid" :
                    RemoteClientService.isDefiniteFileFailure(code) ? "product.album_create_failed" : "product.album_create_uncertain"
                completion(nil,message)
            }
        }
    }
    func showCollection(_ value: RemoteCollection?) {
        guard !busy else { return }
        openCollection = value
        collections = []; albums = []; albumPage = 1; moreAlbums = false
        albumWindowRevision &+= 1
        listAlbums()
    }
    private func applyLibrary(_ result: RemoteLibrary, next: Bool) {
        if !next {
            supportsCollections=result.supported
            if let selected=openCollection {
                openCollection=result.collections.first { $0.id == selected.id } ?? selected
            } else {
                collections=result.collections
            }
        }
        let known = Set(albums.map(\.id))
        albums = next ? albums + result.items.filter { !known.contains($0.id) } : result.items
        albumPage=result.page; moreAlbums=result.hasMore
    }
    func listAlbums(next: Bool = false) {
        guard let session = account?.generation else { return }
        let target = openCollection?.id
        if !next { albumRefreshNotice=""; albumRefreshFailed=false }
        execute {
            let page = next ? self.albumPage + 1 : 1
            let result = try await self.service.library(page:page,collectionID:target,expectedSession:session)
            try Task.checkCancellation()
            guard self.openCollection?.id == target, self.account?.generation == session else { return }
            self.applyLibrary(result,next:next)
        }
    }
    func refreshAlbumOverview() async {
        guard !busy else { return }
        traceAlbumScroll("refresh_started",fields:["scope":"overview"])
        albumRefreshNotice="product.refreshing"; albumRefreshFailed=false
        execute {
            do {
                guard let session=self.account?.generation else {return}
                let target=self.openCollection?.id
                let result=try await self.service.library(loadedPages:self.albumPage,collectionID:target,expectedSession:session)
                try Task.checkCancellation()
                guard self.openCollection?.id == target, self.account?.generation == session else {return}
                self.applyLibrary(result,next:false)
                self.albumWindowRevision &+= 1
                self.albumRefreshNotice="product.refreshed"
            } catch {
                if !Task.isCancelled {
                    self.albumRefreshNotice="product.refresh_failed_kept"; self.albumRefreshFailed=true
                }
                throw error
            }
        }
        await job?.value
    }
    func cancelAlbumLoading() {
        albumRequest=UUID(); albumJob?.cancel(); albumJob=nil; albumLoading=false
        albumRefreshNotice=""; albumRefreshFailed=false
        service.beginAlbumQuery(albumRequest)
    }
    func openAlbum(_ id: String, name: String, filter: String = "all") {
        cancelAlbumLoading()
        stopMedia(); selectedNode=nil; preview=nil
        albumID=id; albumName=name; albumFilter=filter
        albumNodes=[]; albumNextPage=1; albumMediaPage=1; moreAlbumMedia=false; albumError=""
        albumRefreshNotice=""; albumRefreshFailed=false
        retainedWallRevision = nil
        if !usesAlbumTimeline { loadAlbumPage() }
    }
    func refreshAlbumMedia(keepVisible: Bool = false) async {
        guard !albumLoading, albumID != nil, !keepVisible || albumRefreshNotice != "product.refreshing" else { return }
        traceAlbumScroll("refresh_started",fields:["scope":"media","filter":albumFilter])
        albumRefreshNotice="product.refreshing"; albumRefreshFailed=false
        if usesAlbumTimeline {
            retainedWallRevision = keepVisible ? albumWindowRevision &+ 1 : nil
            albumWindowRevision &+= 1
            return
        }
        loadAlbumPage(refresh:true)
        await albumJob?.value
    }
    func traceAlbumScroll(_ event: String, fields: [String:String]) {
        #if DEBUG
        platform.event("ios.album_scroll."+event,fields:fields)
        #endif
    }
    private func loadAlbumPage(refresh: Bool = false) {
        if usesAlbumTimeline {
            if refresh { invalidateAlbumWindow() }
            return
        }
        guard !albumLoading, let id=albumID, let next=refresh ? 1 : albumNextPage else { return }
        albumLoading=true; albumError=""
        let request=albumRequest
        let filter=albumFilter
        let loadedPages=refresh ? albumMediaPage : 0
        albumJob=Task {
            defer { if albumRequest == request { albumLoading=false; albumJob=nil } }
            do {
                let result=try await service.filteredAlbumMedia(id:id,sourcePage:next,filter:filter,requestID:request,refreshLoadedPages:loadedPages)
                try Task.checkCancellation()
                guard albumRequest == request else { return }
                if refresh {
                    albumNodes=result.items; albumWindowRevision &+= 1; albumRefreshNotice="product.refreshed"
                } else {
                    let known=Set(albumNodes.map(\.id))
                    albumNodes += result.items.filter { !known.contains($0.id) }
                }
                albumMediaPage=result.lastSourcePage; albumNextPage=result.nextPage; moreAlbumMedia=result.nextPage != nil
                albums=albums.map { album in
                    guard album.id == id else {return album}
                    var updated=album
                    updated.count=albumTotalCount(known:album.count,loaded:albumNodes.count,unfiltered:filter == "all",hasMore:result.nextPage != nil)
                    return updated
                }
            } catch {
                guard albumRequest == request, !Task.isCancelled else { return }
                albumError="error.\((error as? ClientFailure)?.code ?? "network_failed")"
                if refresh {albumRefreshNotice="product.refresh_failed_kept";albumRefreshFailed=true}
            }
        }
    }
    func nextPage() {
        guard !busy, !directoryLoading,more,!directoryNotice.hasPrefix("error.") else { return }
        startListing(page: page + 1)
    }
    func retryDirectory() {
        guard !busy,!directoryLoading else {return}
        startListing(page:listingRequestedPage)
    }
    func nextAlbumPage() { loadAlbumPage() }
    func stat() {
        let target = path.trimmingCharacters(in: .whitespacesAndNewlines)
        execute {
            let result = try await self.service.stat(path: target)
            try Task.checkCancellation(); self.selectedNode = result
        }
    }
    @Published private(set) var loadingPhotoPreview=false
    private var photoPreviewJob:Task<Void,Never>?
    func image(original: Bool) {
        guard !busy else { return }
        let target = mediaPath.trimmingCharacters(in: .whitespacesAndNewlines)
        let placeholder = original ? preview : nil
        stopMedia(); preview = placeholder; imageNotice = original ? "cache.loading_original" : ""
        let currentMedia = mediaGeneration
        let session=account?.generation
        loadingPhotoPreview=true
        photoPreviewJob = Task { @MainActor in
            defer { if self.mediaGeneration==currentMedia {self.loadingPhotoPreview=false} }
            do {
                if let node=self.selectedNode, node.favoriteReference != nil {
                    do { try await self.service.verifyFavoriteFile(node) }
                    catch {
                        if self.mediaGeneration == currentMedia && !Task.isCancelled {
                            self.preview=nil; self.imageNotice="product.preview_failed"
                        }
                        throw error
                    }
                }
                if self.preview == nil, let thumbnail = try? await self.service.savedThumbnail(path:target) {
                    try Task.checkCancellation()
                    guard self.mediaGeneration == currentMedia,self.account?.generation==session else {return}
                    self.preview=thumbnail
                }
                let cached = try? await self.service.originalCached(path:target)
                try Task.checkCancellation()
                guard self.mediaGeneration == currentMedia else {throw CancellationError()}
                self.previewOriginalCached=cached
                let image: ClientImage
                do { image = try await self.service.image(path:target,original:original) }
                catch {
                    if self.mediaGeneration == currentMedia, !Task.isCancelled {
                        self.imageNotice = self.preview == nil ? "product.preview_failed" : (original ? "cache.original_unavailable" : "")
                    }
                    throw error
                }
                try Task.checkCancellation()
                guard self.mediaGeneration == currentMedia else {throw CancellationError()}
                self.preview=image.image;self.previewOriginal=original;self.presentingMedia=true
                if original {self.previewOriginalCached=image.offlineAvailable}
                self.imageNotice=image.offlineAvailable ? "" : "cache.save_failed"
                if !self.browsingCache, let node=self.selectedNode, node.width == nil || node.height == nil {
                    if let detail=try? await self.service.stat(path:target) {
                        try Task.checkCancellation()
                        guard self.mediaGeneration == currentMedia else {throw CancellationError()}
                        var updated=node;updated.width=detail.width;updated.height=detail.height
                        self.selectedNode=updated
                    }
                }
            } catch {
                guard self.mediaGeneration==currentMedia,self.account?.generation==session,!Task.isCancelled else {return}
                if self.preview==nil {self.imageNotice="product.preview_failed"}
            }
        }
    }
    func togglePreviewFavorite() {
        guard let node=selectedNode,previewFromAlbum,canMutateFiles,!browsingCache,!previewPaging else {return}
        let session=account?.generation
        execute {
            do {
                // Let an already running page publish before updating its favorite state.
                await self.albumJob?.value
                try Task.checkCancellation()
                try await self.service.setMediaFavorite(path:node.path,selected:!node.favorite)
                try Task.checkCancellation()
                guard self.account?.generation==session else {return}
                func updated(_ value:RemoteNode)->RemoteNode {
                    var result=value;if value.path==node.path {result.favorite = !node.favorite};return result
                }
                if self.previewWall != nil { self.wallFavoritesChanged = true }
                self.albumNodes=self.albumNodes.map(updated).filter {self.albumFilter != "favorites" || $0.favorite}
                self.previewSequence=self.previewSequence.map(updated)
                if let current=self.selectedNode {self.selectedNode=updated(current)}
            } catch {
                if !Task.isCancelled,self.account?.generation==session {self.previewActionMessage="product.favorite_failed"}
                throw error
            }
        }
    }
    func dismissPreviewShare(expected:UUID? = nil) {
        guard let exported=previewShareExport,expected == nil || expected == exported.id else {return}
        exported.retirePresentation();previewShareExport=nil
    }
    private(set) var previewSaveAs = false
    func exportPreview(toPhotos:Bool, stillOnly:Bool = false, saveAs:Bool = false) {
        guard let node=selectedNode,!busy,let session=account?.generation else {return}
        let media=mediaGeneration
        previewActionMessage="";dismissPreviewShare()
        execute {
            do {
                try Task.checkCancellation()
                guard self.account?.generation==session,self.mediaGeneration==media else {throw CancellationError()}
                try await self.service.verifyFavoriteFile(node)
                let file = try await self.service.preparePreview(node, localOnly: self.browsingCache, expectedSession: session)
                var transferredToSheet=false
                defer {if !transferredToSheet {self.service.releaseFileShare(file)}}
                try Task.checkCancellation()
                guard self.account?.generation==session,self.mediaGeneration==media else {throw CancellationError()}
                let cached=try? await self.service.originalCached(path:node.readPath)
                try Task.checkCancellation()
                guard self.account?.generation==session,self.mediaGeneration==media else {throw CancellationError()}
                self.previewOriginalCached=cached
                if toPhotos {
                    try await self.service.saveImageToPhotos(file:file, motion:node.motionPhoto == true, stillOnly:stillOnly)
                    try Task.checkCancellation()
                    guard self.account?.generation==session,self.mediaGeneration==media else {return}
                    self.previewActionMessage="product.photo_saved"
                } else {
                    self.previewSaveAs = saveAs
                    self.previewShareExport = SystemShareExport(url: file, service: self.service)
                    transferredToSheet = true
                }
            } catch {
                if !Task.isCancelled,self.account?.generation==session,self.mediaGeneration==media {
                    self.previewActionMessage=(error as? ClientFailure)?.code == "photo_add_denied" ? "product.photo_add_denied" : "product.export_failed"
                }
                throw error
            }
        }
    }
    /// Cover and paired video share a fixed viewport. Never request an original just for the cover.
    private func loadMotionCover(_ path: String, owner: PreviewSelection) {
        guard preview == nil, previewSelection == owner else { return }
        if let node = selectedNode, let thumbnail = service.cachedThumbnail(node: node, tiny: false, session: owner.session) {
            preview = thumbnail
            return
        }
        photoPreviewJob = Task {
            let cover = try? await service.savedThumbnail(path: path)
            guard !Task.isCancelled, previewSelection == owner, preview == nil else { return }
            preview = cover
        }
    }

    /// A paired resource can also fail after AVPlayer has accepted the item.
    /// Fall back to the still only after the original file reference was checked.
    private func recoverMotionCover(_ owner: PreviewSelection) {
        guard previewSelection == owner, preview == nil else { return }
        let localRead = photoPreviewJob
        photoPreviewJob = Task {
            await localRead?.value
            guard !Task.isCancelled, previewSelection == owner, preview == nil else { return }
            let cover = try? await service.image(path: owner.readPath, original: false)
            guard !Task.isCancelled, previewSelection == owner, preview == nil else { return }
            preview = cover?.image
        }
    }

    func play() {
        guard !busy else { return }
        let target = mediaPath.trimmingCharacters(in: .whitespacesAndNewlines)
        let motion = selectedNode?.motionPhoto == true && selectedNode?.image == true
        stopMedia()
        if !motion { preview = nil }
        let currentMedia = mediaGeneration
        execute { [self] in
            var verifiedMotion: PreviewSelection?
            do {
                if let node=self.selectedNode { try await self.service.verifyFavoriteFile(node) }
                try Task.checkCancellation()
                guard self.mediaGeneration == currentMedia else { throw CancellationError() }
                if motion, let owner = self.previewSelection {
                    guard !self.browsingCache else {
                        await self.showOfflineVideo(target, generation:currentMedia)
                        return
                    }
                    verifiedMotion = owner
                    self.loadMotionCover(target, owner: owner)
                }
                let declared = self.selectedNode?.mime ?? ""
                let mime = declared.isEmpty ? UTType(filenameExtension:(target as NSString).pathExtension)?.preferredMIMEType ?? "" : declared
                if self.browsingCache, self.selectedNode?.video == true, let file = try? await self.service.cachedMedia(path:target) {
                    guard !Task.isCancelled, self.mediaGeneration == currentMedia else {
                        try? await file.release()
                        throw CancellationError()
                    }
                    self.cachedMediaFile = file
                    let url = URL(fileURLWithPath:file.path)
                    let asset: AVURLAsset
                    if #available(iOS 17, *), !mime.isEmpty {
                        asset = AVURLAsset(url:url, options:[AVURLAssetOverrideMIMETypeKey:mime])
                    } else {
                        asset = AVURLAsset(url:url)
                    }
                    self.startPlayer(AVPlayer(playerItem:AVPlayerItem(asset:asset)), generation:currentMedia)
                    return
                }
                try Task.checkCancellation()
                guard self.mediaGeneration == currentMedia else { throw CancellationError() }
                if self.selectedNode?.video == true && self.browsingCache {
                    await self.showOfflineVideo(target, generation:currentMedia)
                    return
                }
                let loader: RemoteMediaPlayer
                if self.selectedNode?.video == true || motion {
                    loader = try await self.service.videoPlayer(path:target, motion:motion)
                } else {
                    let content = try await self.service.media(path:target)
                    loader = self.sdk.makePlayer()
                    loader.load(content:content, mime:mime)
                }
                guard !Task.isCancelled, self.mediaGeneration == currentMedia else { loader.close(); throw CancellationError() }
                self.mediaLoader = loader
                loader.onChange = { [weak self, weak loader, verifiedMotion] in
                    guard let self, self.mediaGeneration == currentMedia, let loader else { return }
                    if loader.failed, let verifiedMotion { self.recoverMotionCover(verifiedMotion) }
                    self.playbackError = loader.failed ? "error.playback_failed" : ""
                    self.objectWillChange.send()
                }
                self.startPlayer(loader.player, generation:currentMedia)
            } catch {
                if self.mediaGeneration == currentMedia, !Task.isCancelled {
                    let code = (error as? ClientFailure)?.code
                    if self.selectedNode?.video == true && (self.browsingCache || ["network_failed","connection_unavailable"].contains(code ?? "")) {
                        await self.showOfflineVideo(target, generation:currentMedia)
                        return
                    }
                    if let verifiedMotion { self.recoverMotionCover(verifiedMotion) }
                    self.playbackError = "error.playback_failed"
                }
                throw error
            }
        }
    }
    var canAdaptVideo: Bool { mediaLoader?.canAdapt == true && !browsingCache }
    var compatibleVideo: Bool { mediaLoader?.compatible == true }
    var changingVideoMode: Bool { mediaLoader?.preparing == true }
    func switchVideoMode() { mediaLoader?.switchMode(!compatibleVideo) }
    func setVideoRate(_ rate: Float) {
        guard let player else { return }
        player.defaultRate = rate
        if player.rate != 0 { player.rate = rate }
        objectWillChange.send()
    }
    private func startPlayer(_ value: AVPlayer, generation: UUID) {
        player = value
        playerObservation = value.currentItem?.observe(\.status, options:[.initial,.new]) { [weak self] item, _ in
            let status = item.status
            Task { @MainActor [weak self] in
                guard let self, self.mediaGeneration == generation else { return }
                if status == .failed && self.mediaLoader?.canAdapt != true {
                    self.playbackError = "error.playback_failed"
                    self.platform.event("ios.player.failed", level:"WARN", fields:["code":"avplayer_failed"])
                } else if status == .readyToPlay {
                    self.platform.event("ios.player.ready", fields:["source":self.cachedMediaFile == nil ? "remote" : "cache"])
                }
            }
        }
        presentingMedia = true
        value.play()
    }
    private func showOfflineVideo(_ path: String, generation: UUID) async {
        let cover = try? await service.savedThumbnail(path:path)
        guard !Task.isCancelled, mediaGeneration == generation else { return }
        preview = cover
        videoNeedsConnection = true
        playbackError = ""
    }
    func probePriority() {
        guard !priorityProbeRunning, let owner = account?.generation else { return }
        priorityProbeRunning = true; priorityProbeStatus = "remote.working"
        let session = generation
        priorityJob = Task {
            defer { if generation == session, account?.generation == owner { priorityProbeRunning = false; priorityJob = nil } }
            do {
                guard generation == session, account?.generation == owner, !Task.isCancelled else { return }
                try await service.priorityProbe()
                try Task.checkCancellation()
                if generation == session, account?.generation == owner, service.account?.generation == owner {
                    account = service.account; priorityProbeStatus = "remote.completed"
                }
            } catch { if generation == session, account?.generation == owner { priorityProbeStatus = "transfer.failed" } }
        }
    }
    var canMutateFiles:Bool {ready && !busy && account?.offline == false && !authenticationRequired && !needsPasswordChange}
    @Published private(set) var fileSelection:RemoteFileSelectionReceipt? {didSet {fileSelectionRevision=UUID()}}
    @Published private(set) var fileSelectionRevision=UUID()
    @Published var fileDocuments=false {didSet {if oldValue != fileDocuments {invalidateFileSelectionSource()}}}
    var displayedFileNodes:[RemoteNode] {
        fileDocuments ? nodes.filter { !$0.directory && !$0.image && !$0.playable } : nodes
    }
    var selectableFiles:[RemoteSelectedFile] {displayedFileNodes.map {RemoteSelectedFile($0)}}
    private var fileSelectionPresentation=UUID()
    private var fileBatchOperation:UUID?
    var selectingFiles:Bool {fileSelection != nil}
    var selectedFilePaths:Set<String> {Set(fileSelection?.items.map(\.path) ?? [])}
    var selectedFiles:[RemoteSelectedFile] {fileSelection?.items ?? []}
    private var fileSelectionSource:RemoteFileSelectionSource? {
        guard let account,service.account?.generation==account.generation,service.account?.offline==account.offline,
              !path.isEmpty,!authenticationRequired,!needsPasswordChange else {return nil}
        return RemoteFileSelectionSource(account:account,
            presentation:fileNavigationID.uuidString+":"+fileSelectionPresentation.uuidString,
            directory:path,documents:fileDocuments,includeHidden:fileOptions.includeHidden)
    }
    struct FileBatchReceipt {
        let id=UUID()
        let session:UUID
        let selection:RemoteFileSelectionReceipt
        var paths:[String] {selection.items.map(\.path)}
    }
    struct FileBatchPresentation {
        let result:ClientFileBatchResult
        let action:String
        let destination:[ClientStorageEntry]
        let receipt:FileBatchReceipt
        var session:UUID {receipt.session}
    }
    @Published var fileBatchPresentation:FileBatchPresentation?
    func invalidateFileSelectionSource() {
        fileSelectionPresentation=UUID();endFileSelection();fileBatchPresentation=nil;fileOperationMessage=""
    }
    func endFileSelection() {fileSelection=nil}
    private func publishFileSelection(_ items:[RemoteSelectedFile]) {
        guard let source=fileSelectionSource else {endFileSelection();return}
        do {fileSelection=try RemoteFileSelectionReceipt(source:source,selection:UUID(),items:items)}
        catch {fileOperationMessage="product.file_operation_rejected"}
    }
    func beginFileSelection() {publishFileSelection([])}
    func toggleFileSelection(_ node:RemoteNode) {
        guard !busy,let current=fileSelection,let source=fileSelectionSource,current.source.matches(source) else {return}
        do {fileSelection=try current.toggling(RemoteSelectedFile(node),selection:UUID())}
        catch {fileOperationMessage="product.file_operation_rejected"}
    }
    func selectFilePaths(_ paths: Set<String>) {
        guard !busy, let current = fileSelection, let source = fileSelectionSource,
              current.source.matches(source), paths != selectedFilePaths else { return }
        let kept = current.items.filter { paths.contains($0.path) }
        let existing = Set(kept.map(\.path))
        publishFileSelection(kept + selectableFiles.filter { paths.contains($0.path) && !existing.contains($0.path) })
    }
    func selectAllDisplayedFiles() {
        guard !busy,let current=fileSelection,let source=fileSelectionSource,current.source.matches(source) else {return}
        let loaded=selectableFiles
        guard !loaded.isEmpty else {return}
        do {fileSelection=try current.togglingLoaded(loaded,selection:UUID())}
        catch {fileOperationMessage="product.file_operation_rejected"}
    }
    func captureFileBatch()->FileBatchReceipt? {
        guard let session=account?.generation,let selection=fileSelection,selection.count>0,
              let source=fileSelectionSource,selection.source.matches(source),canMutateFiles else {return nil}
        return FileBatchReceipt(session:session,selection:selection)
    }
    func fileBatchSourceIsCurrent(_ receipt:FileBatchReceipt)->Bool {
        guard account?.generation==receipt.session,let source=fileSelectionSource else {return false}
        return receipt.selection.source.matches(source)
    }
    func fileBatchSelectionIsCurrent(_ receipt:FileBatchReceipt)->Bool {
        fileBatchSourceIsCurrent(receipt) && fileSelection?.matchesSelection(receipt.selection)==true
    }
    func performFileBatch(receipt:FileBatchReceipt,action:String,destination:String="",keepBoth:Bool=false,destinationEntries:[ClientStorageEntry]=[]) async -> ClientFileBatchResult? {
        guard fileBatchSelectionIsCurrent(receipt),canMutateFiles,!receipt.paths.isEmpty else {return nil}
        let operation=UUID();fileBatchOperation=operation
        listingJob?.cancel();listingGeneration=UUID();directoryLoading=false
        busy=true;fileOperationMessage=""
        defer {
            if fileBatchOperation==operation {
                fileBatchOperation=nil;busy=false
                if fileBatchSourceIsCurrent(receipt) {list()}
            }
        }
        do {
            let result=try await service.performFileBatch(paths:receipt.paths,action:action,destination:destination,keepBoth:keepBoth,expectedSession:receipt.session)
            guard fileBatchOperation==operation,fileBatchSourceIsCurrent(receipt),!Task.isCancelled else {return nil}
            var remainder:RemoteFileSelectionReceipt?
            if let current=fileSelection {remainder=try receipt.selection.remaining(current:current,result:result)}
            fileBatchPresentation=FileBatchPresentation(result:result,action:action,destination:destinationEntries,receipt:receipt)
            if let remainder {
                if remainder.count==0 {endFileSelection()} else {publishFileSelection(remainder.items)}
            }
            return result
        } catch {
            guard fileBatchOperation==operation,fileBatchSelectionIsCurrent(receipt),!Task.isCancelled,
                  (error as? ClientFailure)?.code != "session_closed" else {return nil}
            fileOperationMessage="product.file_operation_uncertain"
            endFileSelection()
            return nil
        }
    }
    @Published var fileOperationMessage=""
    @Published var completedUploadID: String?
    struct CreatedDirectoryNotice: Identifiable {
        let id=UUID()
        let session:UUID
        let parent:String
        let node:RemoteNode
    }
    @Published var createdDirectory:CreatedDirectoryNotice?
    func dismissCreatedDirectory(_ id:UUID) {if createdDirectory?.id==id {createdDirectory=nil}}
    func mutateFiles(directory:String,session:UUID,completion:((String?)->Void)?=nil,successMessage:String="product.file_operation_done",isCurrent:@escaping ()->Bool={true},operation:@escaping () async throws -> Void) {
        guard account?.generation==session,canMutateFiles,isCurrent() else {return}
        listingJob?.cancel();listingGeneration=UUID();directoryLoading=false
        fileOperationMessage="";busy=true
        job=Task {
            defer {if account?.generation==session {busy=false;job=nil;if path==directory {list()}}}
            do {
                try Task.checkCancellation()
                guard account?.generation==session,isCurrent() else {return}
                try await operation();try Task.checkCancellation()
                guard account?.generation==session,isCurrent() else {return}
                fileOperationMessage=successMessage
                completion?(nil)
            } catch {
                guard account?.generation==session,isCurrent() else {return}
                if let completion {completion(fileNameFailure(error))}
                else {fileOperationMessage=Task.isCancelled ? "error.operation_cancelled" : "product.file_operation_failed"}
                platform.event("ios.files.operation_failed",level:"WARN",fields:["code":(error as? ClientFailure)?.code ?? "operation_failed"])
            }
        }
    }
    func upload(_ file:URL,destination:String,session:UUID) {
        mutateFiles(directory:destination,session:session,successMessage:"") {try await self.service.upload(file:file,destination:destination)}
    }
    func upload(_ file:URL) {if let session=account?.generation {upload(file,destination:path,session:session)}}
    func createDirectory(_ name:String) {
        guard let session=account?.generation else {return};let parent=path
        createDirectory(name,parent:parent,session:session)
    }
    func createDirectory(_ name:String,parent:String,session:UUID,completion:((String?)->Void)?=nil) {
        guard path==parent else {return}
        mutateFiles(directory:parent,session:session,completion:completion,successMessage:"",isCurrent:{self.path==parent}) {
            let result=try await self.service.createDirectory(parent:parent,name:name)
            try Task.checkCancellation()
            guard self.account?.generation==session,self.path==parent else {return}
            self.createdDirectory=CreatedDirectoryNotice(session:session,parent:parent,node:result)
        }
    }
    func renameFile(_ node:RemoteNode,name:String,completion:((String?)->Void)?=nil) {
        guard let session=account?.generation else {return};let directory=path
        mutateFiles(directory:directory,session:session,completion:completion) {_ = try await self.service.renameFile(path:node.path,name:name)}
    }
    func fileNameFailure(_ error:Error)->String {
        guard let code=(error as? ClientFailure)?.code,
              RemoteClientService.isDefiniteFileFailure(code) else {return "product.file_operation_uncertain"}
        switch code {
        case "already_exists": return "product.name_exists"
        case "invalid_file_name","invalid_params": return "error.invalid_file_name"
        case "permission_denied": return "product.destination_permission_required"
        case "entitlement_required" where ProductPalette.isFlashNAS: return "product.trial_expired_access"
        case "entitlement_verification_required" where ProductPalette.isFlashNAS: return "product.license_unknown"
        default: return "product.file_operation_rejected"
        }
    }
    /// Native presentation state only. Validation, mutation and cache invalidation stay in KMP.
    func mutatePreview(_ node:RemoteNode,session:UUID,name:String?=nil,permanent:Bool=false,completion:((String?)->Void)?=nil) {
        guard account?.generation == session, canMutateFiles, !previewPaging, !browsingCache,
              !(permanent && previewFromAlbum), presentingMedia, selectedNode?.id == node.id,
              selectedNode?.path == node.path, selectedNode?.readPath == node.readPath,
              selectedNode?.revision == node.revision, selectedNode?.modified == node.modified,
              selectedNode?.size == node.size else { return }
        cancelPreviewPaging()
        listingGeneration=UUID();listingJob?.cancel();listingJob=nil;directoryLoading=false
        cancelAlbumLoading()
        if previewFromAlbum {previewSource = .album(request:albumRequest)}
        let media=mediaGeneration
        previewMutationRunning=true;busy=true;previewActionMessage=""
        job=Task {
            var reopen:RemoteNode?
            defer {if account?.generation==session {
                previewMutationRunning=false;busy=false;job=nil
                if let reopen,presentingMedia,mediaGeneration==media,!Task.isCancelled {openPreviewNode(reopen)}
            }}
            do {
                try Task.checkCancellation()
                guard account?.generation==session else {return}
                if let name {
                    var updated=try await service.renameFile(path:node.readPath,name:name)
                    guard account?.generation==session,mediaGeneration==media else {return}
                    updated.favorite=node.favorite
                    let destination=updated.path
                    func replace(_ value:RemoteNode)->RemoteNode {value.path==node.path ? updated:value}
                    nodes=nodes.map(replace);albumNodes=albumNodes.map(replace)
                    previewSequence=previewSequence.map(replace);selectedNode=updated;mediaPath=destination
                    if let previous=node.storageReference, let next=updated.storageReference, previous != next,
                       let favorite=fileFavoriteOverrides.removeValue(forKey:previous) {fileFavoriteOverrides[next]=favorite}
                    fileFavoritesRevision += 1
                    reopen=updated
                    completion?(nil)
                } else {
                    try await service.removeFile(path:node.readPath,permanent:permanent)
                    guard account?.generation==session,mediaGeneration==media else {return}
                    nodes.removeAll {$0.path==node.path};albumNodes.removeAll {$0.path==node.path}
                    if let reference=node.storageReference {fileFavoriteOverrides.removeValue(forKey:reference)}
                    fileFavoritesRevision += 1
                    // The source list is visible again; never keep a deleted photo in the viewer.
                    busy=false;job=nil;presentingMedia=false;dismissMedia()
                    if albumID != nil {loadAlbumPage(refresh:true)}
                    startListing(page:1)
                }
            } catch {
                guard account?.generation==session,mediaGeneration==media else {return}
                let code=(error as? ClientFailure)?.code
                if let completion {completion(fileNameFailure(error))}
                else {previewActionMessage=code=="invalid_file_name" ? "error.invalid_file_name" :
                    code=="already_exists" ? "product.file_conflict" : "product.file_operation_uncertain"}
                platform.event("ios.preview.operation_failed",level:"WARN",fields:["code":code ?? "operation_failed"])
            }
        }
    }
    func finishPreviewTransfer(_ node:RemoteNode,moving:Bool,session:UUID) {
        guard account?.generation==session else {return}
        if moving {
            nodes.removeAll {$0.path==node.path};albumNodes.removeAll {$0.path==node.path}
            dismissMedia()
            if albumID != nil {loadAlbumPage(refresh:true)}
        }
        startListing(page:1)
    }
    func removeFile(_ node:RemoteNode,permanent:Bool=false) {
        guard let session=account?.generation else {return};let directory=path
        mutateFiles(directory:directory,session:session) {try await self.service.removeFile(path:node.path,permanent:permanent)}
    }
    func openDownloadNotification(scope: String, albumTask:String? = nil) {
        pendingAlbumTask = albumTask
        downloadNotificationReceipt=UUID()
        pendingDownloadNotification=scope
        promptedDownloadNotification=nil
    }
    func trackAlbum(_ id:String, session:UUID, skipped:Bool) {
        guard account?.generation == session else { return }
        if lastAlbumResultID != id {
            albumRefreshNotice = skipped ? "product.album_import_skipped" : "product.download_queued"
        }
        Task {
            guard account?.generation == session else { return }
            await ProductNotifications.shared.authorize()
        }
        Task {
            guard account?.generation == session else { return }
            await loadDownloads()
        }
    }
    func download(_ node:RemoteNode) {
        startDownload(path:node.readPath,name:node.name,refresh:false,directory:node.directory)
    }
    func downloadSelected(refresh: Bool = false) {
        let target=mediaPath
        let name=selectedNode?.readPath==target ? selectedNode!.name : target.components(separatedBy:"/").last ?? ""
        startDownload(path:target,name:name,refresh:refresh)
    }
    private func startDownload(path:String,name:String,refresh:Bool,directory:Bool=false) {
        guard downloadJob==nil,let session=account?.generation,!path.isEmpty else {return}
        let admission=UUID();downloadAdmission=admission
        transferStatus="transfer.downloading"
        downloadFeedback="library.file_preparing"
        downloadJob=Task {
            defer {if downloadAdmission==admission {downloadJob=nil}}
            do {
                try Task.checkCancellation()
                guard account?.generation == session else {return}
                if refresh {try await service.refreshContent(path:path)}
                try Task.checkCancellation()
                guard account?.generation == session else {return}
                let accepted = try await service.enqueueDownload(path:path,directory:directory,fileName:name)
                guard account?.generation==session, downloadAdmission==admission else {return}
                receiptIDs.insert(accepted);downloadFeedback="library.download_added"
                // The system prompt can remain unanswered. It must not gate admission or receipts.
                Task { await ProductNotifications.shared.authorize() }
                await refreshReceipt(session)
                await loadDownloads()
            } catch {
                guard account?.generation==session,!Task.isCancelled else {return}
                transferStatus="transfer.failed"
                downloadFeedback="library.download_failed_hint"
                downloadsError="product.load_failed"
            }
        }
    }
    private func refreshReceipt(_ session:UUID) async {
        var saved = false, failed = false
        for id in receiptIDs {
            guard !Task.isCancelled, account?.generation == session else {return}
            guard let phase = try? await service.downloadReceipt(id,session:session),
                  !Task.isCancelled, account?.generation == session, phase != "queued",
                  receiptIDs.remove(id) != nil else {continue}
            if phase == "failed" {failed = true}
            if phase == "saved" {saved = true}
        }
        guard !Task.isCancelled, account?.generation == session else {return}
        if failed {downloadFeedback = "library.download_failed_hint"}
        else if saved {downloadFeedback = "library.saved_in_tasks"}
        else if receiptIDs.isEmpty && downloadFeedback == "library.download_added" {downloadFeedback = ""}
    }
    func observeDownloads() async {
        guard let session=account?.generation else {return}
        await service.observeDownloads {
            guard self.account?.generation==session,!Task.isCancelled else {return}
            await self.refreshReceipt(session)
            guard self.account?.generation == session, !Task.isCancelled else {return}
            await self.loadDownloads()
        }
    }
    func observeUploadPublications() async {
        guard let session=account?.generation else {return}
        await service.observeUploadPublications { directory, album, taskID in
            guard self.account?.generation == session, !Task.isCancelled else {return}
            if UIApplication.shared.applicationState == .background {
                await ProductNotifications.shared.publish(scope:self.downloadScope, title:"product.upload_done") {
                    self.account?.generation == session
                }
            } else {
                self.completedUploadID = taskID
            }
            guard self.account?.generation == session, self.ready else {return}
            if self.path == directory {
                await self.listingJob?.value
                if self.path == directory && self.account?.generation == session { self.startListing(page:1) }
            }
            if let selected = self.albumID, selected == "*" || selected == album {
                await self.albumJob?.value
                if self.albumID == selected && self.account?.generation == session { self.loadAlbumPage(refresh:true) }
            }
        }
    }
    func selectDownloadFilter(_ value:String, kind:String) async {
        downloadsKind=kind;downloadsFilter=value;downloadsPage=1;downloads=[];downloadsLoaded=false;taskHistoryIDs=[]
        await loadDownloads()
    }
    func loadDownloads(next:Bool=false) async {
        guard let session=account?.generation, service.account?.generation == session, !Task.isCancelled,
              !next || (!downloadsLoading && downloadsMore && downloadsError.isEmpty) else {return}
        let request=UUID(), filter=downloadsFilter, kind=downloadsKind, count=next ? downloadsPage+1:downloadsPage
        downloadsRequest=request;downloadsLoading=true;downloadsError=""
        defer {if downloadsRequest==request {downloadsLoading=false}}
        do {
            var rows:[ProductDownload]=[],more=false,loadedPage=1
            var history = Set<String>()
            for page in 1...count {
                let result=try await service.downloadTasks(page:page,filter:filter,kind:kind)
                try Task.checkCancellation()
                guard account?.generation==session,service.account?.generation==session,downloadsRequest==request else {return}
                backupRecordActions=result.backupActions
                if page == 1 {
                    history = Set(result.historyIDs)
                    backupStates = Set(result.backupStates)
                    activeTaskCount = result.activeCount
                }
                rows += result.items.map { value in
                    let state:String
                    switch value.state {
                    case "SUCCEEDED":state="finished"
                    case "FAILED","ORPHANED","RECONCILIATION_REQUIRED":state="failed"
                    case "CANCELLED":state="cancelled"
                    case "PAUSED":state="paused"
                    case "WAITING_AUTHENTICATION":state="authentication"
                    case "WAITING_PERMISSION":state="permission"
                    case "WAITING_NETWORK","RETRY_SCHEDULED":state="waiting"
                    case "QUEUED":state="queued"
                    default:state="active"
                    }
                    return ProductDownload(session:session,id:value.id,name:value.name,path:value.path,state:state,file:value.file,backup:value.backup,photoAlbum:value.photoAlbum,rawState:value.state,amount:value.amount,failure:value.failure,fraction:value.fraction,kind:value.kind)
                }
                more=result.hasMore;loadedPage=page
                if !more {break}
            }
            var ids=Set<String>()
            taskHistoryIDs = history
            downloads=rows.filter {ids.insert($0.id).inserted};downloadsPage=loadedPage;downloadsMore=more;downloadsLoaded=true
            downloading=rows.contains { ["active","queued","waiting"].contains($0.state) }
            if let latest=rows.first(where:{$0.state=="finished"}) {
                downloadedFile=latest.file;transferStatus="remote.completed"
                if presentingMedia,selectedNode?.path==latest.path {previewOriginalCached=true}
            }
        } catch {
            if account?.generation==session,downloadsRequest==request,!Task.isCancelled {
                backupStates = nil; activeTaskCount = nil
                downloadsError="product.load_failed"
            }
        }
    }
    func controlBackupRecords(_ action:String) async -> Bool {
        guard let session=account?.generation else {return false}
        do {
            try await service.controlBackup(action)
            guard account?.generation==session else {return false}
            await loadDownloads()
            return true
        } catch {return false}
    }
    func dismissDownloadControlNotice(_ id:UUID) {downloadControlNotices.removeAll {$0.id==id}}
    func controlDownload(_ id:String,action:String) {
        guard let session=account?.generation else {return}
        let name=downloads.first {$0.id==id}?.name ?? ""
        Task {
            guard account?.generation==session,!Task.isCancelled else {return}
            do {try await service.controlDownload(id:id,action:action,expectedSession:session)}
            catch {
                if account?.generation==session,!Task.isCancelled {
                    downloadControlNotices.append(ProductDownloadControlNotice(id:UUID(),taskID:id,name:name,action:action))
                }
            }
            if account?.generation==session {await loadDownloads()}
        }
    }
    func dismissMedia(owner:UUID) { guard previewPresentation == owner else { return }; dismissMedia() }
    func dismissMedia() { previewLocationHandler=nil; previewPresentation=UUID(); if presentingMedia {job?.cancel()}; dismissPreviewShare();previewActionMessage="";previewOriginal=false;previewOriginalCached=nil;previewFromAlbum=false; presentingMedia = false; resetPreviewSequence(); stopMedia(); preview = nil; documentPreview=nil; imageNotice = "" }
    func stopMedia() {
        photoPreviewJob?.cancel();photoPreviewJob=nil;loadingPhotoPreview=false
        videoNeedsConnection = false
        player?.pause()
        player?.replaceCurrentItem(with:nil)
        if let file = cachedMediaFile {
            cachedMediaFile = nil
            Task { try? await file.release() }
        }
        documentHtml=nil;releaseDocument(); mediaGeneration = UUID(); playerObservation = nil; mediaLoader?.close(); mediaLoader = nil; player = nil; playbackError = "" }
    func cancel() { job?.cancel(); listingJob?.cancel(); service.cancelOperations() }
    func background() { if filePreparing {cancelHandoff()}; service.setDownloadsForeground(false); cancelPreviewPaging(); downloadJob?.cancel(); priorityJob?.cancel(); cancel(); player?.pause(); discovery.background() }
}
