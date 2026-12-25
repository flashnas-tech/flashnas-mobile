import BackgroundTasks
import SwiftUI
import WebKit
import MobileClientSDK
import MobileShared
import UserNotifications
import QuickLook
import UniformTypeIdentifiers
import AVKit
import Combine

/// A management action belongs to the selection that displayed its confirmation.
struct ProductMiniSelection: Identifiable, Equatable {
    let id: String
    let name: String
    let session: UUID?
    let locale: String

    @MainActor init(id: String, name: String, service: RemoteClientService) {
        self.id = id
        self.name = name
        session = service.account?.generation
        locale = ProductStrings.text("product.mini_locale")
    }

    @MainActor func isCurrent(_ service: RemoteClientService) -> Bool {
        self == Self(id: id, name: name, service: service)
    }
}

struct ProductMiniPage:View {
    let id:String;let service:RemoteClientService
    var connectionUnavailable = false
    var recordingSession:ProductRecordingSession = .other
    @Environment(\.dismiss) private var dismiss
    @State private var container:MiniAppService?
    @State private var openedBy:UUID?
    @State private var failure: LocalizedStringKey?
    @State private var revision = 0
    @State private var presentation = UUID()
    private var needsLiveNAS: Bool { id == "download" || id == "nvr" }
    private var retainsRecording: Bool {
        container != nil && service.account?.offline == false &&
            recordingSession.retains(openedBy:openedBy,current:service.account?.generation)
    }
    private var blocksRecording: Bool {
        recordingSession != .other && (!recordingSession.canOpen(current:service.account?.generation) ||
            service.account?.offline != false || (container != nil && !retainsRecording))
    }

    var body:some View {
        Group {
            if blocksRecording || (needsLiveNAS && connectionUnavailable && !retainsRecording) {
                Label("product.nas_disconnected",systemImage:"wifi.slash")
                    .font(.subheadline).foregroundStyle(.secondary)
                    .padding().frame(maxWidth:.infinity,maxHeight:.infinity,alignment:.topLeading)
            } else if let container {
                ProductMiniWeb(container: container)
            } else if let failure {
                VStack(spacing: 20) {
                    Text(failure)
                    Button("product.retry") { reload() }
                }.padding().frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ProgressView("product.loading")
            }
        }.task(id: revision) {
            failure = nil
            let owner = UUID()
            presentation = owner
            guard !blocksRecording, !needsLiveNAS || !connectionUnavailable else { return }
            let selected = service.account?.generation
            @MainActor func current() -> Bool {
                !Task.isCancelled && presentation == owner && selected == service.account?.generation
            }
            do {
                let value = try await MiniAppService(id: id, client: service, locale: ProductStrings.text("product.mini_locale"), strings: ProductStrings.bundle)
                guard current() else { value.close(); return }
                openedBy = selected
                container = value
            } catch {
                guard current() else { return }
                let code = (error as? ClientFailure)?.code ?? ""
                failure = ["server_upgrade_required", "mini_backend_required"].contains(code) ? "product.update_on_nas" : "product.mini_failed"
                service.miniOpenFailed(id: id, error: error)
            }
        }
        .onDisappear { close() }
        .onChange(of:recordingSession) { _ in
            // An expired or replaced session cannot inherit the previous page or its requests.
            close()
            dismiss()
        }
        .onChange(of:connectionUnavailable) { _ in
            guard !retainsRecording else {return}
            if needsLiveNAS || id == "network" || id == "management" { reload() }
        }
        .safeAreaInset(edge:.top,spacing:0) {
            if connectionUnavailable && retainsRecording {
                Label("product.nas_disconnected",systemImage:"wifi.slash")
                    .font(.subheadline).foregroundStyle(.secondary)
                    .padding(.horizontal).padding(.vertical,6).frame(maxWidth:.infinity,alignment:.leading)
                    .background(.regularMaterial)
            }
        }
        .navigationBarBackButtonHidden()
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Button {
                    if let container { container.back { dismiss() } } else { dismiss() }
                } label: { Image(systemName: "chevron.left") }.accessibilityLabel(Text("product.back"))
            }
        }
    }
    private func close() {
        presentation = UUID()
        container?.close()
        container = nil
        openedBy = nil
    }
    private func reload() {
        close()
        revision += 1
    }
}

private struct ProductMiniWeb:UIViewRepresentable {
    let container:MiniAppService
    func makeUIView(context:Context)->WKWebView { container.webView }
    func updateUIView(_ view:WKWebView,context:Context) {}
    static func dismantleUIView(_ view:WKWebView,coordinator:()) {view.stopLoading()}
}
struct ProductStorageDevices:View {
    @ObservedObject var model:RemoteTestModel
    let isPresented:()->Bool
    @State private var browser=StorageBrowserPresentation()
    @State private var revision=0
    @Environment(\.dismiss) private var dismiss
    @State private var selectedEntry=false
    @State private var visible=false
    @State private var presentation=UUID()
    @State private var reading=false
    @State private var readJob:Task<Void,Never>?
    @State private var openedOwner:RemoteTestModel.FileNavigationOwner?
    var body:some View {
        let owner=model.navigationOwner
        let cached = model.browsingCache
        let loading=reading || model.navigationLoading || (!cached && model.storageDevicesLoading)
        let failed=model.navigationFailed || model.storageDevicesFailed
        let _ = revision
        return VStack(spacing:0) {
            HStack {
                Text("product.storage_devices").font(.caption.weight(.semibold))
                Spacer()
                Button {browser.toggleLayout();revision+=1} label: {Image(systemName:browser.grid ? "list.bullet" : "square.grid.2x2").frame(width:44,height:44)}.accessibilityLabel(Text("product.view_mode"))
            }.padding(.horizontal,16)
            Divider()
            List {
            if cached {
                if model.storageDevices != nil {
                    Label("cache.viewing_local",systemImage:"icloud.slash").font(.caption).foregroundStyle(.secondary)
                } else {
                    Text("error.offline_not_cached").font(.subheadline).foregroundStyle(.secondary)
                }
            }
            if !cached && loading && model.storageDevices != nil {ProgressView()}
            if !cached && failed {
                HStack {
                    Text("product.load_failed").font(.subheadline)
                    Spacer()
                    Button("product.retry") {Task {await read(force:true)}}.disabled(loading || !isPresented())
                }
            }
            if browser.grid {
                LazyVGrid(columns:[GridItem(.flexible()),GridItem(.flexible())],spacing:16) {
                    ForEach(browser.ordered(model.storageDevices ?? [])) { device in
                        Button {open(device.entries.first.flatMap {model.navigationEntry($0.path)},owner:owner)} label: {
                            VStack(spacing:8) {
                                Image(systemName:"folder.fill").font(.system(size:48)).foregroundStyle(Color.accentColor)
                                Text(device.name).font(.subheadline).foregroundStyle(.primary)
                                Text(capacity(device)).font(.caption).foregroundStyle(.secondary)
                            }.frame(maxWidth:.infinity).padding(.vertical,12)
                        }.buttonStyle(.plain).disabled(loading || device.entries.count != 1)
                    }
                }.listRowSeparator(.hidden)
            } else {
            ForEach(browser.ordered(model.storageDevices ?? [])) { device in
                if device.entries.count == 1, let entry = device.entries.first {
                    let target=model.navigationEntry(entry.path)
                    Button { open(target,owner:owner) } label: { deviceRow(device,disclosure:true) }
                        .buttonStyle(.plain).disabled(loading || model.busy || target==nil)
                } else {
                    Section {
                        deviceRow(device,disclosure:false)
                        ForEach(device.entries) { entry in
                            let target=model.navigationEntry(entry.path)
                            Button { open(target,owner:owner) } label: {
                                HStack {
                                    Label(target?.target.boundaryLabel ?? "—",systemImage:"folder")
                                    Spacer(minLength:8)
                                    Image(systemName:"chevron.right").font(.caption).foregroundStyle(.secondary)
                                }
                            }.buttonStyle(.plain).disabled(loading || model.busy || target==nil)
                        }
                        if device.entries.isEmpty {
                            Text("product.storage_no_access").font(.subheadline).foregroundStyle(.secondary)
                        }
                    }
                }
            }
            }
            if model.storageDevices?.isEmpty == true && !loading && !failed {
                Text("product.no_storage_devices").foregroundStyle(.secondary)
            }
        }.listStyle(.plain)
        .overlay {if !cached && model.storageDevices == nil && loading {ProgressView()}}
        .task(id:model.account.map {"\($0.generation):\($0.offline)"}) {
            retirePresentation();visible=true;selectedEntry=false;openedOwner=nil
            if model.beginDeviceNavigation(owner) {openedOwner=owner}
            await read(force:true)
        }
        .onChange(of: cached) { offline in
            if !offline && visible { Task { await read(force:true) } }
        }
        .onDisappear {retirePresentation();if !isPresented() {restoreOrigin()}}
        .onChange(of:isPresented()) {shown in if !shown {retirePresentation();restoreOrigin()}}
        .refreshable {await read(force:true)}
        }
    }
    private func deviceRow(_ device:ClientStorageDeviceInfo,disclosure:Bool)->some View {
        HStack(spacing:12) {
            Image(systemName:"folder.fill").font(.system(size:28)).foregroundStyle(Color.accentColor).frame(width:28)
            VStack(alignment:.leading,spacing:5) {
                Text(device.name).font(.subheadline)
                Text(capacity(device)).font(.caption).foregroundStyle(.secondary)
            }
            Spacer(minLength:8)
            if disclosure {Image(systemName:"chevron.right").font(.caption).foregroundStyle(.secondary)}
        }.padding(.vertical,6).frame(maxWidth:.infinity,alignment:.leading).contentShape(Rectangle())
    }
    private func capacity(_ device:ClientStorageDeviceInfo)->String {
        guard device.total >= 0,device.available >= 0,device.available <= device.total else {
            return ProductStrings.text("product.storage_capacity_unknown",comment:"")
        }
        return String(format:ProductStrings.text("product.storage_usage",comment:""),
                      device.usedCapacity,device.totalCapacity)
    }
    private func read(force:Bool) async {
        guard visible,isPresented() else {return}
        if let readJob {await readJob.value;return}
        let owner=presentation
        reading=true
        let job=Task {await model.awaitStorageDevices(force:force)}
        readJob=job
        defer {if visible,presentation==owner {reading=false;readJob=nil}}
        await job.value
    }
    private func retirePresentation() {
        visible=false;presentation=UUID();reading=false;readJob?.cancel();readJob=nil
    }
    private func restoreOrigin() {
        guard !selectedEntry,let owner=openedOwner else {return}
        openedOwner=nil;model.restoreDeviceNavigation(owner)
    }
    private func open(_ target:RemoteTestModel.FileNavigationEntry?,owner:RemoteTestModel.FileNavigationOwner) {
        guard let target,model.openNavigationEntry(target,owner:owner,fromDevices:true) else {return}
        selectedEntry=true;dismiss()
    }
}
/// Only the committed download is opened here. Other documents retain Quick Look.
struct ProductDownloadPreview: View {
    let result: ProductDownloadResult
    @Environment(\.scenePhase) private var phase
    @State private var player: AVPlayer?
    @State private var unsupported = false

    var body: some View {
        ZStack {
            if unsupported || !result.movie {
                ProductLocalPreview(url: result.file)
            } else if let player, let item = player.currentItem {
                VideoPlayer(player: player)
                    .onReceive(NotificationCenter.default.publisher(for: AVPlayerItem.didPlayToEndTimeNotification,
                                                                     object: item).receive(on: RunLoop.main)) { _ in
                        guard self.player === player, player.currentItem === item else { return }
                        player.pause()
                        player.seek(to: .zero, toleranceBefore: .zero, toleranceAfter: .zero)
                    }
                    .toolbar {
                        ToolbarItem(placement: .primaryAction) {
                            ShareLink(item: result.file) { Image(systemName: "square.and.arrow.up") }
                                .accessibilityLabel(Text("product.share"))
                        }
                    }
            } else { ProgressView() }
        }
        .task(id: result.id) {
            guard result.movie, player == nil, !unsupported else { return }
            let asset = AVURLAsset(url: result.file)
            let playable = (try? await asset.load(.isPlayable)) == true
            guard !Task.isCancelled else { return }
            if playable {
                let local = AVPlayer(playerItem: AVPlayerItem(asset: asset))
                local.actionAtItemEnd = .pause
                player = local
            } else { unsupported = true }
        }
        .onChange(of: phase) { if $0 == .background { player?.pause() } }
        .onDisappear {
            player?.pause()
            player?.currentItem?.cancelPendingSeeks()
            player?.replaceCurrentItem(with: nil)
            player = nil
        }
    }
}

struct ProductLocalPreview:UIViewControllerRepresentable {
    let url:URL
    func makeCoordinator()->Coordinator {Coordinator(url:url)}
    func makeUIViewController(context:Context)->QLPreviewController {let controller=QLPreviewController();controller.dataSource=context.coordinator;return controller}
    func updateUIViewController(_ controller:QLPreviewController,context:Context) {}
    final class Coordinator:NSObject,QLPreviewControllerDataSource {
        let url:URL;init(url:URL){self.url=url}
        func numberOfPreviewItems(in controller:QLPreviewController)->Int {1}
        func previewController(_ controller:QLPreviewController,previewItemAt index:Int)->QLPreviewItem {url as NSURL}
    }
}
@MainActor
final class ProductNotifications:NSObject,UNUserNotificationCenterDelegate {
    static let shared=ProductNotifications()
    var diagnostics: NativePlatformServices?
    private var pendingScope: (String,String?)?
    var open:((String,String?)->Void)? {
        didSet {
            if let pendingScope, let open {
                self.pendingScope = nil
                open(pendingScope.0,pendingScope.1)
            }
        }
    }
    override init(){super.init();UNUserNotificationCenter.current().delegate=self}
    func authorize() async { _ = try? await UNUserNotificationCenter.current().requestAuthorization(options:[.alert,.sound,.badge]) }
    /// Old releases used UUID request IDs and unversioned account targets, including success notices.
    /// Withdraw only our obsolete download notices; preserve all current account summaries.
    private var publicationTail:Task<Void,Never>?
    private var publicationTickets:[String:UUID]=[:]
    private func isObsoleteDownload(_ request:UNNotificationRequest) -> Bool {
        guard request.content.threadIdentifier.hasPrefix("downloads.") else {return false}
        guard let target=request.content.userInfo["scope"] as? String else {return true}
        return RemoteClientService.downloadNotificationDecision(target:target,account:nil,settled:true,canOpen:false) == "REJECT"
    }
    func withdrawObsoleteDownloads() async {
        let center=UNUserNotificationCenter.current()
        let delivered=await center.deliveredNotifications()
        let deliveredIDs=delivered.map(\.request).filter(isObsoleteDownload).map(\.identifier)
        if !deliveredIDs.isEmpty {center.removeDeliveredNotifications(withIdentifiers:deliveredIDs)}
        let pending=await center.pendingNotificationRequests()
        let pendingIDs=pending.filter(isObsoleteDownload).map(\.identifier)
        if !pendingIDs.isEmpty {center.removePendingNotificationRequests(withIdentifiers:pendingIDs)}
    }
    func clear(scope:String) {
        guard !scope.isEmpty else { return }
        publicationTickets[scope]=nil
        removeNotice(scope:scope)
    }
    private func removeNotice(scope:String) {
        let ids = ["downloads."+scope]
        UNUserNotificationCenter.current().removePendingNotificationRequests(withIdentifiers:ids)
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers:ids)
    }
    func album(scope:String,id:String,result:String,isCurrent:@escaping ()->Bool) async {
        guard !scope.isEmpty, UUID(uuidString:id) != nil, ["complete","failed","partial"].contains(result),
              isCurrent() else {return}
        let center=UNUserNotificationCenter.current()
        let settings=await center.notificationSettings()
        guard [.authorized,.provisional,.ephemeral].contains(settings.authorizationStatus),
              !Task.isCancelled, isCurrent(), UIApplication.shared.applicationState == .background else {return}
        let key="downloads."+scope+".album."+id
        let content=UNMutableNotificationContent()
        // Never put an album, asset, account or device name on the lock screen.
        content.title=ProductStrings.text("product.download_album",comment:"")
        if UIApplication.shared.isProtectedDataAvailable {
            content.body=ProductStrings.text("product.album_import_"+result,comment:"")
        }
        content.userInfo=["scope":scope,"albumTask":id]
        content.threadIdentifier="downloads."+scope
        try? await center.add(UNNotificationRequest(identifier:key,content:content,trigger:nil))
        if Task.isCancelled || !isCurrent() {
            center.removePendingNotificationRequests(withIdentifiers:[key])
            center.removeDeliveredNotifications(withIdentifiers:[key])
        }
    }
    func failure(scope:String, isCurrent:@escaping ()->Bool) async {
        await publish(scope:scope,title:"product.download_failed",isCurrent:isCurrent)
    }
    func publish(scope:String,title:String,isCurrent:@escaping ()->Bool) async {
        guard !scope.isEmpty, !Task.isCancelled, isCurrent() else {return}
        let ticket=UUID(),previous=publicationTail
        publicationTickets[scope]=ticket
        let operation=Task { @MainActor in
            await previous?.value
            guard !Task.isCancelled,self.publicationTickets[scope]==ticket,isCurrent() else {return}
            let content=UNMutableNotificationContent()
            content.title=ProductStrings.text(title,comment:"")
            if title == "product.download_failed" {content.body=ProductStrings.text("product.notification_review_tasks",comment:"")}
            content.userInfo=["scope":scope];content.sound = .default
            content.threadIdentifier="downloads."+scope
            try? await UNUserNotificationCenter.current().add(UNNotificationRequest(identifier:"downloads."+scope,content:content,trigger:nil))
            // Finish withdrawing this stale enqueue before a newer notice is allowed to publish.
            if Task.isCancelled || self.publicationTickets[scope] != ticket || !isCurrent() {self.removeNotice(scope:scope)}
        }
        publicationTail=operation
        await withTaskCancellationHandler {await operation.value} onCancel: {operation.cancel()}
    }
    nonisolated func userNotificationCenter(_ center:UNUserNotificationCenter,didReceive response:UNNotificationResponse,withCompletionHandler completionHandler:@escaping()->Void) {
        guard response.actionIdentifier == UNNotificationDefaultActionIdentifier else {completionHandler();return}
        let scope=response.notification.request.content.userInfo["scope"] as? String
        let task=(response.notification.request.content.userInfo["albumTask"] as? String).flatMap { UUID(uuidString:$0) == nil ? nil : $0 }
        Task { @MainActor in
            self.diagnostics?.event("ios.notification.received", fields:["source":"download","complete":scope == nil ? "false":"true"])
            if let scope {
                if let open = self.open { open(scope,task) }
                else { self.pendingScope = (scope,task) }
            }
            completionHandler()
        }
    }
    nonisolated func userNotificationCenter(_ center:UNUserNotificationCenter,willPresent notification:UNNotification,withCompletionHandler completionHandler:@escaping(UNNotificationPresentationOptions)->Void) {completionHandler([.banner,.list])}
}

/// The OS owns timing and expiration; KMP owns policy, queue and cancellation.
@MainActor
final class ProductBackupBackground {
    static let shared=ProductBackupBackground()
    static let identifier = Bundle.main.bundleIdentifier! + ".photo-backup"
    weak var host:HostModel?
    func register() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier:Self.identifier,using:nil) { task in
            Task {@MainActor in self.run(task)}
        }
    }
    func schedule() {
        guard let host else{return}
        Task {
            guard host.consentAccepted, host.state.onboardingCompleted,
                (try? await host.remote.service.automaticBackupEnabled()) == true, host.consentAccepted else {
                BGTaskScheduler.shared.cancel(taskRequestWithIdentifier:Self.identifier);return
            }
            let request=BGProcessingTaskRequest(identifier:Self.identifier)
            request.requiresNetworkConnectivity=true
            do {try BGTaskScheduler.shared.submit(request)} catch { /* Existing pending request or OS restriction; foreground still works. */ }
        }
    }
    private func run(_ task:BGTask) {
        guard let host else {task.setTaskCompleted(success:false);return}
        let work=Task {
            var success=false
            defer {task.setTaskCompleted(success:success);schedule()}
            guard !host.consentBlockedInMemory else{return}
            do {
                await host.prepareForUse()
                try Task.checkCancellation()
                guard host.consentAccepted, host.state.onboardingCompleted else{return}
                guard let session = await host.remote.prepareBackgroundBackup(), host.consentAccepted else { return }
                try await host.remote.service.runBackupBackgroundWindow()
                try Task.checkCancellation()
                guard host.consentAccepted, host.remote.account?.generation == session else { return }
                success=true
            }catch {success=false}
        }
        task.expirationHandler={work.cancel()}
    }
}

/// Register before launch finishes so notification launches are not lost before the view appears.
final class ProductAppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, supportedInterfaceOrientationsFor window: UIWindow?) -> UIInterfaceOrientationMask {
        ProductMediaOrientation.mask(for:window?.windowScene)
    }
    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        ProductBackupBackground.shared.register()
        let notifications=ProductNotifications.shared
        Task {await notifications.withdrawObsoleteDownloads()}
        return true
    }
}

/// A preview owns the orientation request only for its scene and lifetime.
@MainActor
final class ProductMediaOrientation: ObservableObject {
    private static weak var active: ProductMediaOrientation?
    private weak var scene: UIWindowScene?
    private var original: UIInterfaceOrientation = .unknown
    private var request = UUID()
    @Published private(set) var forced = false
    @Published private(set) var attached = false
    @Published var failed = false
    static func mask(for scene: UIWindowScene?) -> UIInterfaceOrientationMask {
        guard let active, let scene, active.scene === scene, active.forced else {return .allButUpsideDown}
        return .landscape
    }
    func attach(_ scene: UIWindowScene) {
        guard !attached else {return}
        self.scene=scene;original=scene.interfaceOrientation;attached=true
        Self.active=self
    }
    func toggle() {
        guard let scene, attached else {return}
        let previous=forced
        forced.toggle();failed=false;request=UUID()
        let current=request
        invalidate(scene)
        scene.requestGeometryUpdate(.iOS(interfaceOrientations:forced ? .landscape : originalMask)) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, self.request == current, self.attached else {return}
                self.forced=previous;self.failed=true
                self.invalidate(scene)
            }
        }
    }
    private var originalMask: UIInterfaceOrientationMask {
        switch original {
        case .portrait: return .portrait
        case .landscapeLeft: return .landscapeLeft
        case .landscapeRight: return .landscapeRight
        default: return .allButUpsideDown
        }
    }
    private func invalidate(_ scene:UIWindowScene) {
        for window in scene.windows {
            var controller=window.rootViewController
            while let current=controller {
                current.setNeedsUpdateOfSupportedInterfaceOrientations()
                controller=current.presentedViewController
            }
        }
    }
    func restore() {
        guard attached else {return}
        let shouldRestore=forced
        forced=false;attached=false;request=UUID()
        if Self.active === self {Self.active=nil}
        if let scene {
            invalidate(scene)
            if shouldRestore {scene.requestGeometryUpdate(.iOS(interfaceOrientations:originalMask))}
        }
        scene=nil
    }
}

struct ProductOrientationAnchor: UIViewControllerRepresentable {
    let orientation:ProductMediaOrientation
    func makeUIViewController(context:Context)->Controller {Controller(orientation:orientation)}
    func updateUIViewController(_ controller:Controller,context:Context) {}
    static func dismantleUIViewController(_ controller:Controller,coordinator:Void) {controller.orientation.restore()}
    final class Controller:UIViewController {
        let orientation:ProductMediaOrientation
        init(orientation:ProductMediaOrientation) {self.orientation=orientation;super.init(nibName:nil,bundle:nil)}
        required init?(coder:NSCoder) {fatalError("init(coder:) has not been implemented")}
        override func viewDidAppear(_ animated:Bool) {
            super.viewDidAppear(animated)
            if let scene=view.window?.windowScene {orientation.attach(scene)}
        }
    }
}


/// Local-only native page. SwiftUI task lifetime cancels the background file enumeration.
struct ProductAppStorage: View {
    let platform: NativePlatformServices
    @ObservedObject var model: RemoteTestModel
    @State private var previews: [LocalPreviewEntry] = []
    @State private var removing: LocalPreviewEntry?
    @State private var partialRemoval = false
    @State private var snapshot: LocalAppStorageUsage?
    @State private var loading = false
    @State private var failed = false
    @State private var revision = 0
    @State private var expanded = false
    @State private var review: LocalCacheReview?
    @State private var confirming = false
    @State private var cleaning = false
    @State private var result: LocalCacheResult?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                if let snapshot {
                    VStack(spacing:8) {
                        Text(directorySizeText(snapshot.reclaimableBytes)).font(.largeTitle.bold()).accessibilityIdentifier("app-storage-total")
                        Text("product.storage_reclaimable")
                    }.frame(maxWidth:.infinity).padding(.top,24).padding(.bottom,16)
                    Text("product.storage_scope").font(.subheadline).foregroundStyle(.secondary)
                    Button {Task {await prepare()}} label: {
                        Text("product.storage_clear")
                    }.buttonStyle(ProductPrimaryStyle()).disabled(loading || cleaning || failed || snapshot.reclaimableBytes == 0)
                    HStack(spacing:4) {
                        Text("product.storage_observed")
                        Text(Date(timeIntervalSince1970:Double(snapshot.observedAtMillis)/1000),format:.dateTime.hour().minute())
                    }.font(.caption).foregroundStyle(.secondary)
                    if !previews.isEmpty {
                        NavigationLink {
                            List(previews) { item in
                                HStack {
                                    VStack(alignment: .leading) {
                                        Text(item.name).lineLimit(1)
                                        Text(item.id).font(.caption).foregroundStyle(.secondary).lineLimit(1).truncationMode(.middle)
                                        Text(directorySizeText(item.bytes)).font(.caption.monospacedDigit())
                                    }
                                    Spacer()
                                    Button(role: .destructive) {removing = item} label: {Image(systemName: "trash")}
                                        .accessibilityLabel(Text("library.preview_remove")).buttonStyle(.borderless)
                                        .disabled(cleaning || loading)
                                }
                            }
                            .navigationTitle("library.preview_files")
                            .alert("library.preview_remove", isPresented: Binding(get: {removing != nil}, set: {if !$0 {removing=nil}}), presenting: removing) { item in
                                Button("action.cancel", role: .cancel) {}
                                Button("library.preview_remove", role: .destructive) {Task {await remove(item)}}
                            } message: { _ in Text("library.preview_remove_note") }
                            .alert("product.storage_partial", isPresented: $partialRemoval) {Button("action.done",role:.cancel) {}}
                        } label: {
                            HStack {
                                Text("library.preview_files").fixedSize(horizontal:false,vertical:true)
                                Spacer(minLength:8)
                                Text(directorySizeText(previews.reduce(Int64(0)) { $0 + $1.bytes }))
                                    .monospacedDigit().foregroundStyle(.secondary)
                            }.frame(maxWidth:.infinity,minHeight:48).contentShape(Rectangle())
                        }.buttonStyle(.plain)
                    }
                    DisclosureGroup("product.storage_breakdown",isExpanded:$expanded) {
                        VStack(spacing:0) {
                            storageRow("product.storage_data_only",snapshot.managedBytes);Divider()
                            storageRow("product.storage_cache",snapshot.temporaryCacheBytes);Divider()
                            storageRow("product.storage_saved",snapshot.savedBytes);Divider()
                            storageRow("product.storage_transfers",snapshot.transferBytes);Divider()
                            storageRow("product.storage_other",snapshot.otherDataBytes)
                            if !snapshot.classificationComplete {Divider();storageRow("product.storage_unclassified",snapshot.unclassifiedBytes)}
                        }.padding(.horizontal,16).background(Color(UIColor.secondarySystemBackground),in:RoundedRectangle(cornerRadius:14))
                        Text("product.storage_explanation").font(.footnote).foregroundStyle(.secondary).padding(.top,8)
                    }
                    if let result {
                        Text(String(format:ProductStrings.text("product.storage_released",comment:""),directorySizeText(result.removedBytes))).font(.footnote)
                        if result.failedFiles > 0 || result.skippedFiles > 0 {Text("product.storage_partial").font(.footnote).foregroundStyle(.secondary)}
                    }
                }
                if loading { ProgressView("product.loading").frame(maxWidth: .infinity) }
                if failed {
                    Text(snapshot == nil ? "product.load_failed" : "product.refresh_failed_kept").foregroundStyle(.secondary)
                    Button("product.retry") { revision += 1 }
                }
            }.padding(18).frame(maxWidth: 640).frame(maxWidth: .infinity)
        }
        .alert("product.storage_clear",isPresented:$confirming) {
            Button("action.cancel",role:.cancel) {cancelReview()}
            Button("product.storage_clear",role:.destructive) {Task {await clean()}}
        } message: {
            Text(String(format:ProductStrings.text("product.storage_confirm",comment:""),directorySizeText(review?.bytes ?? 0)))
        }
        .onDisappear {if !cleaning {cancelReview()}}
        .refreshable {await refresh()}
        .task(id: revision) {await refresh()}
        .onChange(of: model.account?.generation) { _ in removing=nil;previews=[];revision += 1 }
    }
    private func storageRow(_ label:String,_ bytes:Int64)->some View {
        HStack {Text(LocalizedStringKey(label));Spacer();Text(directorySizeText(bytes))}.font(.subheadline).padding(.vertical,12)
    }
    @MainActor private func prepare() async {
        guard !cleaning else {return};cleaning=true;failed=false
        do {review=try await platform.prepareCacheCleanup();confirming=true}
        catch {failed=true}
        cleaning=false
    }
    private func cancelReview() {
        guard let id=review?.id else {return};review=nil
        Task {try? await platform.cancelCacheCleanup(id)}
    }
    @MainActor private func clean() async {
        guard let id=review?.id,!cleaning else {return}
        review=nil;cleaning=true;failed=false
        model.service.discardPreviewImages()
        do {result=try await platform.executeCacheCleanup(id)} catch {failed=true}
        model.service.discardPreviewImages()
        cleaning=false
        let cleanupFailed=failed
        await refresh()
        failed=failed || cleanupFailed
    }
    @MainActor private func remove(_ item: LocalPreviewEntry) async {
        guard let session = model.account?.generation, !cleaning else {return}
        cleaning=true
        do {
            let removed = try await model.service.removePreview(item, expectedSession: session)
            if session == model.account?.generation {partialRemoval = removed < item.bytes}
        } catch {if session == model.account?.generation {partialRemoval=true}}
        cleaning=false
        await refresh()
    }
    @MainActor private func refresh() async {
        guard !loading else {return}
        loading=true;failed=false
        do {
            let value=try await platform.appStorageUsage()
            try Task.checkCancellation()
            snapshot=value
            if let session=model.account?.generation {
                let result=try await model.service.previewFiles(expectedSession:session)
                if model.account?.generation==session {previews=result}
            } else {previews=[]}
            loading=false
        } catch {if !Task.isCancelled {failed=true};loading=false}

    }
}


struct ProductServerUpdatePage:View {
    let service:RemoteClientService
    let session:UUID
    var releaseId:String?=nil
    var onReady:(()->Void)?=nil
    @State private var controller:ServerUpdateController?
    @State private var check:NasUpdateCheck?
    @State private var confirmUpdate=false
    @State private var busy=true
    @State private var waiting=false
    @State private var failed=false
    var body:some View {
        List {
            if waiting {Text("product.update_waiting")}
            else if let check,check.items.isEmpty {
                switch check.reason {
                case "ready", "noCompatibleRelease": Text("product.update_current")
                case "serverUpgradeRequired": Text("product.update_on_nas")
                default: Text("product.update_unavailable")
                }
            }
            if failed {Text("product.update_failed").foregroundStyle(.red)}
            if busy {
                if waiting { DelayedWaitMark(scene:.upgrade).frame(maxWidth:.infinity) }
                else { ProgressView() }
            }
            if !waiting,controller?.administrator==true,let check,check.reason=="ready",!check.items.isEmpty {
                Button("product.update_apply") {confirmUpdate=true}.disabled(busy)
            }
            Button(waiting ? "product.retry" : "product.update_check") {Task {await run()}}.disabled(busy)
            if let check {ForEach(check.items,id:\.componentId) {item in
                LabeledContent(item.componentId,value:"\(item.installedVersion ?? "—") → \(item.targetVersion)")
            }}
        }.navigationTitle("product.server_updates").navigationBarTitleDisplayMode(.inline)
        .confirmationDialog("product.update_apply",isPresented:$confirmUpdate,titleVisibility:.visible) {
            Button("product.update_apply") {Task {await run(apply:true)}}
            Button("action.cancel",role:.cancel) {}
        }
        .task(id:session) {await run()}
    }
    @MainActor private func run(apply:Bool=false) async {
        busy=true;failed=false
        defer {waiting=controller?.waiting==true;busy=false}
        do {
            let owner:ServerUpdateController
            if let controller {owner=controller}else {owner=try await service.openUpdates(session:session);controller=owner}
            if apply {try await owner.start()}
            waiting=owner.waiting
            if owner.waiting {
                if try await owner.waitForReady(attempts:150).boolValue {waiting=false;check=try await owner.check(releaseId:releaseId);onReady?()}
                else {failed=true}
            }else {check=try await owner.check(releaseId:releaseId)}
        }catch is CancellationError {} catch {failed=true}
    }
}


/// Both long press and search use the same read-only, on-device details.
struct ProductMiniDetail: View {
    let service: RemoteClientService
    let selection: ProductMiniSelection
    let open: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var version: String?
    @State private var failed = false
    @State private var revision = 0

    var body: some View {
        NavigationStack {
            List {
                Text(selection.name).font(.headline)
                if let version {
                    LabeledContent("product.mini_bundled", value: version)
                    Button(LocalizedStringKey(selection.session == nil ? "product.connect" : "product.mini_open")) {
                        guard selection.isCurrent(service) else { dismiss(); return }
                        open()
                    }
                } else if failed {
                    Text("product.mini_version_failed")
                    Button("product.retry") { revision += 1 }
                } else {
                    ProgressView()
                }
            }
            .navigationTitle("product.mini_details")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("action.done") { dismiss() } } }
            .task(id: revision) {
                failed = false
                let local = try? await MiniAppService.localVersion(id: selection.id)
                guard !Task.isCancelled, selection.isCurrent(service) else { return }
                version = local?.version
                failed = local == nil
            }
        }
    }
}

func productTrialHint(_ days: Int?) -> String {
    guard let days, days > 0, let count = Int32(exactly: days) else {
        return ProductStrings.text("product.trial_personal_folder_unspecified", comment: "")
    }
    return String(format: ProductStrings.text("product.trial_personal_folder", comment: ""), count)
}

private struct TrialExplanationButton: View {
    let days: Int?
    @State private var showing = false
    var body: some View {
        Button { showing = true } label: { Image(systemName: "info.circle") }
            .buttonStyle(.borderless)
            .accessibilityLabel(Text("product.trial_info"))
            .alert("product.trial_info", isPresented: $showing) {
                Button("action.close", role: .cancel) {}
            } message: {
                Text(verbatim: productTrialHint(days))
            }
    }
}

struct ProductLicensePage: View {
    let service: RemoteClientService
    let session: UUID
    @State private var controller: ServerLicenseController?
    @State private var status: ClientLicenseStatus?
    @State private var receivedAt = ContinuousClock.now
    @State private var operation: ClientLicenseOperation?
    @State private var code = ""
    @State private var activationFile: ProductActivationFile?
    @State private var choosingCertificate = false
    @State private var invalidCertificate = false
    @State private var busy = true
    @State private var failed = false
    var body: some View {
        List {
            Section {
                TimelineView(.periodic(from: .now, by: 30)) { _ in
                    let elapsed = receivedAt.duration(to: .now).components
                    let millis = elapsed.seconds * 1000 + elapsed.attoseconds / 1_000_000_000_000_000
                    let display = status?.presentation(elapsedMillis: millis)
                    if ProductPalette.isFlashNAS, display?.phase == .unstarted, !failed {
                        HStack {
                            Text(statusText(display))
                            TrialExplanationButton(days: display?.trialDays?.intValue)
                        }
                    } else {
                        Text(statusText(display))
                    }
                    if ProductPalette.isFlashNAS, display?.phase == .expired, status?.status?.trial != nil, !failed {
                        Text("product.trial_expired_access").font(.subheadline)
                        if controller?.administrator == false { Text("product.trial_contact_admin") }
                    }
                    if let until = display?.until?.int64Value {
                        let date = Date(timeIntervalSince1970: Double(until) / 1000)
                        LabeledContent("product.license_until", value: ProductPalette.isFlashNAS
                            ? date.formatted(.dateTime.year().month().day().hour().minute().second().timeZone().locale(ProductDates.locale))
                            : ProductDates.dateTime(date))
                    }
                }
                if controller?.awaitingResult == true {
                    Text("product.license_pending")
                } else if invalidCertificate {
                    Text("product.license_invalid_certificate").foregroundStyle(.red)
                } else if failed {
                    Text("product.license_failed").foregroundStyle(.red)
                } else if operation?.state == .rejected {
                    Text("product.license_rejected")
                } else if operation?.state == .needsInput {
                    Text(ProductPalette.isFlashNAS ? "product.license_invalid_certificate" : "product.license_input")
                }
                if busy { ProgressView() }
                Button("product.license_refresh") { Task { await run(refresh: true) } }.disabled(busy)
            }
            if controller?.administrator == true, let status, !ProductPalette.isFlashNAS || status.status != nil {
                Section {
                    let mayStartTrial = !ProductPalette.isFlashNAS && status.status?.formalActivation != true && status.status?.trial == nil
                    if mayStartTrial {
                        Button("product.license_start") { Task { await run(submit: true) } }
                            .disabled(busy || controller?.awaitingResult == true)
                    }
                    if ProductPalette.isFlashNAS {
                        Button("product.license_import") { choosingCertificate = true }
                            .disabled(busy || controller?.awaitingResult == true)
                    } else {
                        TextField("product.license_code", text: $code)
                            .textInputAutocapitalization(.never).autocorrectionDisabled().disabled(busy)
                        Button("product.license_activate") {
                            let value = code.trimmingCharacters(in: .whitespacesAndNewlines)
                            code = ""
                            Task { await run(submit: true, code: value) }
                        }.disabled(busy || code.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || controller?.awaitingResult == true)
                    }
                }
            }
        }.navigationTitle("product.license_title").navigationBarTitleDisplayMode(.inline)
            .task(id: session) { await run() }
            .fileImporter(isPresented: $choosingCertificate, allowedContentTypes: [.json, .plainText, .data]) { result in
                guard !busy, activationFile == nil, service.account?.generation == session,
                      controller?.administrator == true, controller?.awaitingResult == false else { return }
                switch result {
                case .failure(let error):
                    if (error as? CocoaError)?.code != .userCancelled { invalidCertificate = true }
                case .success(let url):
                    activationFile = ProductActivationFile(url: url, session: session)
                }
            }
            .task(id: activationFile?.id) {
                if let file = activationFile { await importCertificate(file) }
            }
            .onDisappear { code = ""; activationFile = nil }
    }
    @MainActor private func importCertificate(_ file: ProductActivationFile) async {
        @MainActor func current() -> Bool {
            !Task.isCancelled && file == activationFile && file.session == session && service.account?.generation == session
        }
        guard current(), !busy, let controller, controller.administrator, !controller.awaitingResult else { return }
        busy = true
        defer {
            busy = false
            if file == activationFile { activationFile = nil }
        }
        do {
            let source = try await file.read()
            guard current() else { return }
            guard controller.acceptsActivationFile(source: source) else {
                invalidCertificate = true
                return
            }
            await run(submit: true, code: source)
        } catch {
            if current() { invalidCertificate = true }
        }
    }
    private func statusText(_ display: ClientLicensePresentation?) -> String {
        guard let display else { return ProductStrings.text("product.license_unknown", comment: "") }
        switch display.phase {
        case .active: return ProductStrings.text("product.license_active", comment: "")
        case .unstarted: return ProductStrings.text("product.license_unstarted", comment: "")
        case .expired: return ProductStrings.text("product.license_expired", comment: "")
        case .clockInvalid: return ProductStrings.text("product.license_clock", comment: "")
        case .trial: break
        default: return ProductStrings.text("product.license_unknown", comment: "")
        }
        let minutes = display.minutes
        if minutes >= 1440 { return String(format: ProductStrings.text("product.license_days", comment: ""), minutes / 1440, minutes % 1440 / 60) }
        if minutes >= 60 { return String(format: ProductStrings.text("product.license_hours", comment: ""), minutes / 60, minutes % 60) }
        return String(format: ProductStrings.text("product.license_remaining", comment: ""), minutes)
    }
    @MainActor private func run(refresh: Bool = false, submit: Bool = false, code: String? = nil) async {
        busy = true; failed = false; invalidCertificate = false
        defer { busy = false }
        do {
            let owner: ServerLicenseController
            if let controller { owner = controller }
            else { owner = try await service.openLicensing(session: session); controller = owner }
            let result = submit ? try await owner.submit(code: code) : refresh ? try await owner.refresh() : try await owner.load()
            try Task.checkCancellation()
            guard service.account?.generation == session else { return }
            receivedAt = .now
            status = result; operation = owner.operation
        } catch is CancellationError {} catch {
            guard service.account?.generation == session, !Task.isCancelled else { return }
            operation = controller?.operation
            invalidCertificate = controller?.certificateRejected == true
            failed = true
        }
    }
}

// More-page layout is host-owned; shared KMP owns the order and account-scoped persistence.
func miniOrderPresentation(_ id:String)->(String,String,String) {
    switch id {
    case "access": ("product.remote_access","product.remote_access_note","network")
    case "sync": ("product.sync","product.sync_note","arrow.triangle.2.circlepath")
    case "download": ("product.remote_download","product.remote_download_note","arrow.down.to.line")
    case "nvr": ("product.nvr","product.nvr_note","web.camera")
    case "network": ("product.network","product.network_note","folder")
    default: ("product.management","product.management_note","gearshape")
    }
}

struct ProductMiniOrderEditor:View {
    let service:RemoteClientService
    let session:UUID
    let cancel:()->Void
    let saved:([String])->Void
    @State private var draft:[String]=[]
    @State private var ready=false
    @State private var saving=false
    @State private var failed=false
    @State private var retry=0
    var body:some View {
        NavigationStack {
            List {
                if failed {
                    Text(ready ? "product.mini_order_save_failed" : "product.mini_order_load_failed").foregroundStyle(.red)
                    if !ready {Button("product.retry"){retry += 1}}
                }
                if !ready && !failed || saving {ProgressView()}
                ForEach(draft,id:\.self) {id in
                    let info=miniOrderPresentation(id)
                    Label(LocalizedStringKey(info.0),systemImage:info.2).padding(.vertical,10)
                        .accessibilityAction(named:Text("product.mini_order_up")) {move(id,-1)}
                        .accessibilityAction(named:Text("product.mini_order_down")) {move(id,1)}
                        .moveDisabled(!ready || saving)
                }.onMove {source,destination in
                    guard ready,!saving,source.count==1,let index=source.first else{return}
                    draft=service.moveMiniApp(draft,id:draft[index],to:destination>index ? destination-1 : destination)
                }
                Button("product.mini_order_reset") {draft=service.defaultMiniAppOrder}.disabled(!ready || saving)
                    .moveDisabled(true)
            }
            .environment(\.editMode,.constant(.active))
            .navigationTitle("product.mini_order_edit").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement:.cancellationAction) {Button("action.cancel",action:cancel).disabled(saving)}
                ToolbarItem(placement:.confirmationAction) {
                    Button("action.done") {Task {await save()}}.disabled(!ready || saving)
                }
            }
            .interactiveDismissDisabled(saving)
            .task(id:retry) {
                failed=false
                do {
                    let value=try await service.miniAppOrder(session:session)
                    try Task.checkCancellation()
                    guard service.account?.generation==session else {return}
                    draft=value;ready=true
                }catch {if !Task.isCancelled {failed=true}}
            }
        }
    }
    private func move(_ id:String,_ delta:Int) {
        guard ready,!saving,let index=draft.firstIndex(of:id) else{return}
        draft=service.moveMiniApp(draft,id:id,to:index+delta)
    }
    @MainActor private func save() async {
        guard service.account?.generation==session else{return}
        saving=true;failed=false
        defer {saving=false}
        do {
            let result=try await service.miniAppOrder(session:session,edited:draft)
            try Task.checkCancellation()
            if service.account?.generation==session {saved(result)}
        } catch {if !Task.isCancelled {failed=true}}
    }
}

struct ProductTestSettings: View {
    let service: RemoteClientService
    let session: UUID
    let name: String
    @State private var owner: ServerUpdateController?
    @State private var plan: NasTestPlan?
    @State private var approval: NasTestPlan?
    @State private var failed = false
    @State private var saving = false
    @State private var unchanged = false
    @State private var retry = 0
    @State private var operation: Task<Void, Never>?

    private func target(_ plan: NasTestPlan) -> String {
        name.isEmpty ? plan.deviceId : name
    }

    var body: some View {
        Group {
            if owner?.administrator == true || owner == nil {
                productSettingsGroup("product.updates_group") {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 4) {
                            Label("library.nas_test", systemImage: "externaldrive")
                            Group {
                                if saving { Text("library.nas_saving") }
                                else if failed { Text("library.nas_plan_retry") }
                                else if unchanged { Text("library.nas_unchanged") }
                                else if let plan { Text(verbatim: target(plan)) }
                            }.font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 0)
                        Group {
                            if saving { ProgressView() }
                            else if failed { Button("product.retry") { retry += 1 } }
                            else if let plan, owner?.administrator == true {
                                Toggle("library.nas_test", isOn: Binding(
                                    get: { plan.test },
                                    set: { if $0 != plan.test { approval = plan } }
                                )).labelsHidden()
                            } else { ProgressView() }
                        }.frame(minWidth: 54, minHeight: 44)
                    }.frame(minHeight: 60)
                    .font(.subheadline).foregroundStyle(ProductPalette.ink)
                    .padding(.horizontal,12)
                }
            }
        }
        .task(id: retry) {
            guard service.account?.generation == session else { return }
            failed = false
            do {
                let current = try await service.openUpdates(session: session)
                guard !Task.isCancelled, service.account?.generation == session else { return }
                owner = current
                if current.administrator {
                    let next = try await current.readPlan()
                    guard !Task.isCancelled, service.account?.generation == session,
                          service.account?.deviceID == next.deviceId else { return }
                    plan = next
                }
            } catch {
                if !Task.isCancelled, service.account?.generation == session { failed = true }
            }
        }
        .alert("library.nas_test", isPresented: Binding(get: { approval != nil },
            set: { if !$0 { approval = nil } }), presenting: approval) { previous in
            Button(LocalizedStringKey(previous.test ? "library.leave_testing" : "library.join_testing")) { write(previous) }
            Button("action.cancel", role: .cancel) {}
        } message: { previous in Text(verbatim: target(previous)) }
        .onDisappear { approval = nil; operation?.cancel() }
    }

    private func write(_ previous: NasTestPlan) {
        guard let owner, owner.administrator, plan === previous, service.account?.generation == session,
              service.account?.deviceID == previous.deviceId, !saving else { return }
        saving = true
        unchanged = false
        operation = Task { @MainActor in
            defer { saving = false }
            do {
                let next = try await owner.setPlan(current: previous, enabled: !previous.test)
                guard !Task.isCancelled, service.account?.generation == session, next.deviceId == previous.deviceId else { return }
                plan = next
                unchanged = next.test == previous.test
            } catch {
                guard !Task.isCancelled, service.account?.generation == session else { return }
                plan = nil
                failed = true
            }
        }
    }
}

enum ProductNoticeSettings {
    static func label(_ status: UNAuthorizationStatus?) -> String {
        guard let status else {return "—"}
        let key = status == .notDetermined ? "access.not_determined" :
            ([.authorized,.provisional,.ephemeral].contains(status) ? "product.permission_allowed" : "product.permission_denied")
        return ProductStrings.text(key,comment:"")
    }
}
