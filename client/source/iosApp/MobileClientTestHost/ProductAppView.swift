import SwiftUI
import CoreImage
import class MobileShared.NasShareResult
import class MobileShared.IosSavedComputer
import class MobileShared.IosRemovalReview
import class MobileShared.IosRemovalMember
import class MobileShared.NasSharePreview
import class MobileShared.NasAddresses
import class MobileShared.PhotoGridZoom
import class MobileShared.AlbumTimeline
import class MobileShared.AlbumYearSelection
import class MobileShared.AppLanguages
import class MobileShared.OpeningGesture
import enum MobileShared.WaitScene
import enum MobileShared.FeedbackStage
import enum MobileShared.FeedbackDelivery
import enum MobileShared.P2pConnectionState
import class MobileShared.ClientFeedbackDraft

private struct ProductMiniScrollBounce: ViewModifier {
    @ViewBuilder func body(content: Content) -> some View {
        if #available(iOS 16.4, *) {
            content.scrollBounceBehavior(.always)
        } else {
            content
        }
    }
}
import MobileClientSDK
import UniformTypeIdentifiers
import UserNotifications
import PhotosUI
import class MobileShared.BrandSupport
import class MobileShared.BrandSupportContact

@MainActor private func fileDestinationName(_ entry:ClientStorageEntry,personalRoot:String?)->String {
    if entry.path==personalRoot {return ProductStrings.text("product.personal_space",comment:"")}
    if entry.path==RemoteClientService.publicSpaceRoot {return ProductStrings.text("product.public_space",comment:"")}
    return entry.name
}

/// The presented item is also the callback owner; a separate Bool can present an older UUID.
private struct ProductDirectoryNamePresentation: Identifiable {
    let id = UUID()
    let parent: String
    let session: UUID
}
private struct ProductSpaceSelection: Identifiable {
    let id = UUID()
    let owner: RemoteTestModel.FileNavigationOwner
    let visibleRows: Int
}
private enum FileMenuTrigger: Hashable { case space, add }
private struct FileMenuAnchors: PreferenceKey {
    static let defaultValue: [FileMenuTrigger: Anchor<CGRect>] = [:]
    static func reduce(value: inout [FileMenuTrigger: Anchor<CGRect>],
                       nextValue: () -> [FileMenuTrigger: Anchor<CGRect>]) {
        value.merge(nextValue()) { _, new in new }
    }
}
private enum ProductFileMenu: Identifiable {
    var trigger: FileMenuTrigger {
        switch self {
        case .spaces: return .space
        case .add: return .add
        }
    }

    case spaces(ProductSpaceSelection)
    case add(ProductDirectoryNamePresentation)

    var id: UUID {
        switch self {
        case .spaces(let selection): return selection.id
        case .add(let target): return target.id
        }
    }

    var rowCount: Int {
        switch self {
        case .spaces(let selection): return selection.visibleRows
        case .add: return 3
        }
    }
}
struct ProductReanalysisTarget: Identifiable {
    let id = UUID()
    let session: UUID
    let name: String
    let reference: String?
    let albumID: String?
    let folder: Bool

    init?(node: RemoteNode, session: UUID?) {
        guard let session, let reference = node.storageReference,
              node.directory || node.image || node.video || node.playable else { return nil }
        self.session = session
        self.name = node.name
        self.reference = reference
        self.albumID = nil
        self.folder = node.directory
    }

    init?(album: RemoteAlbum, session: UUID?) {
        guard let session, !album.id.isEmpty, album.id != "*" else { return nil }
        self.session = session
        self.name = album.name
        self.reference = nil
        self.albumID = album.id
        self.folder = false
    }

    var title: LocalizedStringKey {
        if folder { return "product.reanalyze_folder" }
        if albumID != nil { return "product.reanalyze_album" }
        return "product.reanalyze"
    }
}

struct ProductMediaReanalysis: View {
    @ObservedObject var model: RemoteTestModel
    let target: ProductReanalysisTarget
    @Environment(\.dismiss) private var dismiss
    @State private var media = "all"
    @State private var recursive = true
    @State private var sending = false
    @State private var submitted = false
    @State private var failure: String?
    @State private var task: Task<Void, Never>?

    var body: some View {
        NavigationStack {
            Form {
                Section { Text(target.name) }
                if submitted {
                    Label("product.reanalyze_submitted", systemImage: "checkmark.circle")
                } else {
                    if target.folder || target.albumID != nil {
                        Picker(target.title, selection: $media) {
                            Text(LocalizedStringKey(target.folder ? "product.reanalyze_all" : "product.reanalyze_album_all")).tag("all")
                            Text("product.reanalyze_images").tag("images")
                            Text("product.reanalyze_videos").tag("videos")
                            if target.folder { Text("product.reanalyze_audio").tag("audio") }
                        }.pickerStyle(.inline).disabled(sending)
                    }
                    if target.folder { Toggle("product.reanalyze_recursive", isOn: $recursive).disabled(sending) }
                    if let failure { Text(LocalizedStringKey(failure)).foregroundStyle(.red) }
                    Button(action: submit) {
                        HStack {
                            Text("product.reanalyze")
                            if sending { Spacer(); ProgressView() }
                        }
                    }.disabled(sending || !model.canMutateFiles || model.browsingCache)
                }
            }
            .navigationTitle(target.title).navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(LocalizedStringKey(submitted ? "action.done" : "action.cancel")) { dismiss() }.disabled(sending)
                }
            }
        }
        .interactiveDismissDisabled(sending)
        .onChange(of: model.account?.generation) { _ in task?.cancel(); dismiss() }
        .onDisappear { task?.cancel() }
    }

    private func submit() {
        guard !sending, !submitted, model.account?.generation == target.session,
              model.canMutateFiles, !model.browsingCache else { return }
        sending = true
        failure = nil
        task = Task { @MainActor in
            defer { sending = false }
            do {
                _ = try await model.service.reanalyzeMedia(reference: target.reference, albumID: target.albumID,
                    media: media, recursive: target.folder && recursive, expectedSession: target.session)
                guard !Task.isCancelled, model.account?.generation == target.session else { return }
                submitted = true
            } catch {
                guard !Task.isCancelled, model.account?.generation == target.session else { return }
                failure = (error as? ClientFailure)?.code == "permission_denied" ? "error.permission_denied" : "error.operation_failed"
            }
        }
    }
}

private struct ProductRenamePresentation: Identifiable {
    let id = UUID()
    let node: RemoteNode
}
private struct ProductAlbumNamePresentation: Identifiable {
    let id = UUID()
    let session: UUID
}

/// A native form is kept open until the mutation is acknowledged. Alerts dismiss on tap.
struct ProductNameForm: View {
    let title:String
    @Binding var value:String
    let available:Bool
    let isCurrent:()->Bool
    let close:()->Void
    var uncertaintyKey = "product.file_operation_uncertain"
    let submit:(@escaping (String?)->Void)->Void
    @State private var submitting=false
    @State private var failure:String?
    @State private var request:UUID?
    private var uncertain:Bool {failure==uncertaintyKey}
    var body: some View {
        NavigationStack {
            Form {
                TextField("product.name",text:$value)
                    .disabled(submitting || uncertain)
                    .accessibilityIdentifier("file-name-input")
                if let failure {Text(LocalizedStringKey(failure)).foregroundStyle(.red).accessibilityIdentifier("file-name-error")}
                Button("action.done") {
                    guard isCurrent(),!submitting,!uncertain,available else {return}
                    let ticket=UUID();request=ticket;submitting=true;failure=nil
                    submit {error in
                        guard request==ticket,isCurrent() else {return}
                        request=nil;submitting=false
                        if let error {failure=error} else {close()}
                    }
                }.disabled(!available || submitting || uncertain || value.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty)
                    .accessibilityIdentifier("file-name-submit")
            }
            .navigationTitle(LocalizedStringKey(title))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {ToolbarItem(placement:.cancellationAction) {Button("product.cancel") {request=nil;if isCurrent() {close()}}.disabled(submitting)}}
        }
        .presentationDetents([.medium,.large])
        .interactiveDismissDisabled(submitting)
        .onChange(of:value) {_ in if !uncertain {failure=nil}}
        .onDisappear {request=nil}
    }
}

private enum ProductTab: String, CaseIterable { case files, photos, apps, mine
    var key: String { "product.tab." + rawValue }
    var icon: String { switch self { case .files: "folder"; case .photos: "photo.on.rectangle"; case .apps: "square.grid.2x2"; case .mine: "person.crop.circle" } }
}
private enum ProductPage: String, Hashable { case trash, favorites, management, network, access, sync, download, nvr, connect, direct, code, nearby, savedLogin, scan, computers, licensing, serverUpdates, tasks, backup, storage, devices, search, settings, language, about, help, feedback, unavailable }
enum ProductPalette {
    static let isFlashNAS = true
    private static func rgb(_ hex: Int) -> UIColor {
        UIColor(red: CGFloat((hex >> 16) & 255) / 255, green: CGFloat((hex >> 8) & 255) / 255,
                blue: CGFloat(hex & 255) / 255, alpha: 1)
    }
    private static func pair(_ light: Int, _ dark: Int) -> Color {
        Color(UIColor { rgb($0.userInterfaceStyle == .dark ? dark : light) })
    }
    static let accent = isFlashNAS ? pair(0x405D14, 0xCAE987) : Color(UIColor { $0.userInterfaceStyle == .dark ? UIColor(red:0.55,green:0.73,blue:1,alpha:1) : UIColor(red:0.09,green:0.39,blue:0.81,alpha:1) })
    static let action = isFlashNAS ? Color(rgb(0xC8F751)) : accent
    static let actionInk = isFlashNAS ? Color(rgb(0x171815)) : Color.white
    static let page = isFlashNAS ? pair(0xFFFFFF, 0x1D1E20) : Color(UIColor.systemBackground)
    static let ink = isFlashNAS ? pair(0x141410, 0xF5F6F8) : Color.primary
    static let muted = isFlashNAS ? pair(0x5B626B, 0xBCC1C7) : Color.secondary
    static let surface = isFlashNAS ? pair(0xF3F5F7, 0x252628) : Color(UIColor.secondarySystemBackground)
    static let selection = isFlashNAS ? pair(0xE9F4D4, 0x344323) : Color.green.opacity(0.12)
    static let cameraAccent = Color(UIColor { $0.userInterfaceStyle == .dark ? UIColor(red:0.57,green:0.83,blue:0.68,alpha:1) : UIColor(red:0.14,green:0.38,blue:0.29,alpha:1) })
    static let cameraBackground = Color(UIColor { $0.userInterfaceStyle == .dark ? UIColor(red:0.17,green:0.20,blue:0.24,alpha:1) : UIColor(red:0.93,green:0.95,blue:0.97,alpha:1) })
}

/// Use the App's selected language, preserving the device timezone and the source timestamp.
/// Locale.current can describe an English region even when Bundle selects Chinese resources.
enum ProductDates {
    static var locale: Locale { ProductStrings.locale }
    static func day(_ date: Date) -> String {
        date.formatted(.dateTime.year().month().day().locale(locale))
    }
    static func dateTime(_ date: Date) -> String {
        date.formatted(.dateTime.year().month().day().hour().minute().locale(locale))
    }
    static func month(_ date: Date) -> String {
        date.formatted(.dateTime.year().month(.wide).locale(locale))
    }
}

/// Shared native fields; location and navigation remain owned by each detail presentation.
struct ProductFileDetailFields: View {
    let node: RemoteNode
    var model:RemoteTestModel? = nil
    private var size: String {
        guard !node.directory,let size=node.size else {return "—"}
        return directorySizeText(size)
    }
    private var modified: String {
        guard let millis=Int64(node.modified) else {return "—"}
        return ProductDates.dateTime(Date(timeIntervalSince1970:Double(millis)/1000))
    }
    var body: some View {
        Group {
            ProductFileProperty(label:"product.name",value:node.name)
            ProductFileProperty(label:"product.file_type",value:node.directory ? ProductStrings.text("product.file_folder",comment:"") : node.formatLabel ?? ProductStrings.text("product.format_unknown",comment:""))
            if !node.directory { ProductFileProperty(label:"product.size",value:size) }
            else if let model { ProductDirectorySize(node:node,model:model).id(node.path + (model.account?.generation.uuidString ?? "")) }
            ProductFileProperty(label:"product.modified",value:modified)
        }.textSelection(.enabled)
    }
}

private struct ProductFileProperty:View {
    let label:LocalizedStringKey
    let value:String
    var body:some View {
        HStack(alignment:.top,spacing:16) {
            Text(label).foregroundStyle(.secondary)
            Spacer(minLength:0)
            Text(value).multilineTextAlignment(.trailing).textSelection(.enabled)
        }
    }
}

private struct ProductDirectorySize:View {
    let node:RemoteNode
    @ObservedObject var model:RemoteTestModel
    @State private var size:Int64?
    @State private var attempt=0
    @State private var loading=true
    @State private var failed=false
    private var identity:String {node.path + (model.account?.generation.uuidString ?? "")}
    var body:some View {
        HStack(spacing:16) {
            Text("product.size").foregroundStyle(.secondary)
            Spacer(minLength:0)
            HStack {
                Text(size.map {directorySizeText($0)} ?? "—")
                if loading {ProgressView()}
                Button {attempt+=1} label: {Image(systemName:"arrow.clockwise")}
                    .buttonStyle(.borderless).accessibilityLabel(Text("product.refresh_size"))
                    .disabled(loading || model.account?.offline != false || model.authenticationRequired)
            }
        }.task(id:identity+String(attempt)) {
            loading=true;failed=false
            do {
                if let account=model.account,!account.offline {
                    size=try await model.directorySize(node,refresh:attempt>0,session:account.generation)
                }
            } catch is CancellationError {return}
            catch {if !Task.isCancelled {failed=true}}
            if !Task.isCancelled {loading=false}
        }
        if failed {Text("product.refresh_failed_kept").foregroundStyle(.red)}
    }
}

extension RemoteFileLocation {
    var scopeLabel:String {
        switch kind {
        case .personal:return ProductStrings.text("product.personal_space",comment:"")
        case .public:return ProductStrings.text("product.public_space",comment:"")
        case .direct:return spaceName
        }
    }
    var displayLabel:String {formattedPath(scopeLabel:scopeLabel)}
    @MainActor
    var boundaryLabel:String {
        navigationTarget.formattedBoundary(scopeLabel:scopeLabel)
    }
}

extension RemoteAuthorizedPath {
    var scopeLabel:String {
        switch kind {
        case .personal:return ProductStrings.text("product.personal_space",comment:"")
        case .public:return ProductStrings.text("product.public_space",comment:"")
        case .direct:return spaceName
        }
    }
    @MainActor
    var boundaryLabel:String {
        formattedBoundary(scopeLabel:scopeLabel)
    }
}

@MainActor final class ProductFileLocationState:ObservableObject {
    @Published private(set) var location:RemoteFileLocation?
    @Published private(set) var loading=true
    @Published private(set) var failed=false
    @Published private(set) var key=""
    @Published var retry=0
    private var request=UUID()
    static func identity(_ node:RemoteNode?,_ model:RemoteTestModel)->String {
        [node?.id ?? "",node?.path ?? "",model.account?.generation.uuidString ?? "",
         String(model.authenticationRequired),String(model.needsPasswordChange)].joined(separator:"\u{0}")
    }
    func known(_ expected:String)->RemoteFileLocation? {key==expected && !loading && !failed ? location:nil}
    func cancel() {request=UUID();key="";location=nil;loading=true;failed=false}
    func load(_ node:RemoteNode?,model:RemoteTestModel) async {
        let token=UUID();request=token
        let expected=Self.identity(node,model)
        key=expected;location=nil;loading=true;failed=false
        guard let node,let session=model.account?.generation,!model.authenticationRequired,!model.needsPasswordChange else {loading=false;return}
        do {
            let value=try await model.readFileLocation(node,session:session)
            try Task.checkCancellation()
            guard request==token,Self.identity(node,model)==expected else {return}
            location=value;loading=false
        } catch {
            guard !Task.isCancelled,request==token,Self.identity(node,model)==expected else {return}
            loading=false;failed=true
        }
    }
}

struct ProductFileLocationFields:View {
    @ObservedObject var state:ProductFileLocationState
    let identity:String
    var label:LocalizedStringKey = "product.directory_path"
    var previewStyle=false
    var singleLinePath=false
    private var previewPath:some View {
        let path=Text(state.location?.displayLabel ?? "—").foregroundStyle(.primary).textSelection(.enabled)
        return ViewThatFits(in:.horizontal) {
            path.fixedSize(horizontal:true,vertical:false)
            ScrollView(.horizontal,showsIndicators:false) {
                path.fixedSize(horizontal:true,vertical:false)
            }.fixedSize(horizontal:false,vertical:true).id(identity)
        }
    }
    var body:some View {
        let current=state.key==identity
        Group {
            if previewStyle {
                HStack(alignment:.top,spacing:16) {
                    Text(label).foregroundStyle(.secondary)
                    Spacer(minLength:0)
                    if !current || state.loading {
                        Text("—").hidden().overlay(alignment:.trailing) {
                            ProgressView().controlSize(.small).accessibilityLabel(Text("product.loading"))
                        }
                    } else if state.failed {Text("product.load_failed")}
                    else if singleLinePath {previewPath}
                    else {Text(state.location?.displayLabel ?? "—").foregroundStyle(.primary).multilineTextAlignment(.trailing).textSelection(.enabled)}
                }
            } else {
                LabeledContent(label) {
                    if !current || state.loading {ProgressView()}
                    else if state.failed {Text("product.load_failed")}
                    else {Text(state.location?.displayLabel ?? "—").multilineTextAlignment(.trailing).textSelection(.enabled)}
                }
            }
            if current && state.failed {Button("product.retry") {state.cancel();state.retry+=1}}
        }
    }
}

struct ProductFileDetailSheet:View {
    @ObservedObject var model:RemoteTestModel
    let node:RemoteNode
    @State private var session:UUID?
    let close:()->Void
    @StateObject private var location=ProductFileLocationState()
    init(model:RemoteTestModel,node:RemoteNode,session:UUID?,close:@escaping ()->Void) {
        self.model=model;self.node=node;self.close=close;_session=State(initialValue:session)
    }
    var body:some View {
        let identity=ProductFileLocationState.identity(node,model)
        NavigationStack {List {
            ProductFileDetailFields(node:node,model:model)
            ProductFileLocationFields(state:location,identity:identity,previewStyle:true)
            Button("product.open_location") {
                guard let session,session==model.account?.generation,let value=location.known(identity),
                      model.openFileLocation(value,session:session) else {return}
                close()
            }.disabled(model.busy || session != model.account?.generation || location.known(identity)==nil)
        }.navigationTitle("product.preview_details").navigationBarTitleDisplayMode(.inline)
            .toolbar {Button("action.done",action:close)}}
        .task(id:identity+String(location.retry)) {
            guard session==model.account?.generation else {return}
            await location.load(node,model:model)
        }
        .onDisappear {location.cancel()}
    }
}

private struct ProductTrashOrigin {
    let id=UUID()
    let session:UUID?
    let offline:Bool
    let directory:String
    let boundary:RemoteAuthorizedPath?
    let previousApplication:RemoteAuthorizedPath?
    let fileOwner:RemoteTestModel.FileNavigationOwner
    @MainActor
    init(_ model:RemoteTestModel) {
        session=model.account?.generation;offline=model.account?.offline ?? true;directory=model.path
        boundary=model.validFileLocationBoundary;previousApplication=model.previousApplication;fileOwner=model.navigationOwner
    }
}
private struct ProductTrashEntry {
    let id=UUID()
    let origin:ProductTrashOrigin
    let followsFileNavigation:Bool
}

private struct ProductAppsContentHeight:PreferenceKey {
    static var defaultValue:CGFloat = 0
    static func reduce(value:inout CGFloat,nextValue:()->CGFloat) {value=max(value,nextValue())}
}

/// Product navigation renders SDK state. Historical diagnostic views are not the launch surface.
struct ProductAppView: View {
    @State private var startupAttempt = 0
    @ObservedObject var host: HostModel
    @ObservedObject var model: RemoteTestModel
    @ObservedObject private var discovery: DiscoveryService
    @Environment(\.scenePhase) private var scenePhase
    @State private var tab: ProductTab = .files
    @State private var paths: [ProductTab: [ProductPage]] = [:]
    @State private var favoriteOrigins:[ProductTab:ProductTrashOrigin]=[:]
    @State private var trashEntries:[ProductTab:ProductTrashEntry]=[:]
    @State private var drawer = false
    @State private var computerDetail: ProductComputerTarget?
    @State private var reauthDetail: ProductComputerTarget?
    @State private var miniSearchVisible = false
    @State private var miniQuery = ""
    @State private var miniOrder:[String]=[]
    @State private var miniDetail: ProductMiniSelection?
    @State private var miniOrderEditing=false
    @State private var miniScrollTop: CGFloat = 0
    @State private var expandedSavedComputer: String?
    @State private var choosingReauthComputer = false
    @State private var computerQuery = ""
    @State private var consent = false
    @State private var revokeConsentConfirmation = false
    @State private var consentShown = false
    @State private var logoutConfirmation = false
    @State private var logoutSession: UUID?
    private func requestLogout() {
        guard let owner = model.account?.generation, !model.busy else { return }
        logoutSession = owner
        drawer = false
        logoutConfirmation = true
    }
    @State private var notificationStatus:UNAuthorizationStatus?
    @State private var updatingNoticeSettings = false
    @State private var noticeSettingsFailed = false
    @State private var photoSettings = false
    @Environment(\.openURL) private var openSystemURL
    @State private var guideOpenFailed = false
    private var consentAccepted: Bool { host.consentAccepted }
    @State private var pendingAction: (() -> Void)?
    @AppStorage("product.appearance") private var appearance = "system"
    @State private var albumUpload = false
    @State private var albumUploadTarget: RemoteAlbum?
    @Environment(\.dynamicTypeSize) private var fileMenuTypeSize
    @State private var fileMenu: ProductFileMenu?
    @State private var afterFileAdd:(() -> Void)?
    @State private var filePhotoPicker = false
    @State private var selectedFilePhoto:PhotosPickerItem?
    @ScaledMetric private var fileActionRowHeight:CGFloat = 48
    @State private var uploadPicker = false
    @State private var uploadDestination=""
    @State private var uploadSession:UUID?
    @State private var newFolder:ProductDirectoryNamePresentation?
    @State private var folderName=""
    @State private var connectionDetails = false
    @State private var connectionDetent: PresentationDetent = .medium
    @State private var albumRefreshRequest = UUID()
    @State private var selectingAlbums = false
    @State private var newAlbum:ProductAlbumNamePresentation?
    @State private var newAlbumName=""
    @State private var createdAlbum:RemoteAlbum?
    @State private var albumCollectionEditor: AlbumCollectionPresentation?
    private var fileDocuments:Bool {get {model.fileDocuments} nonmutating set {model.fileDocuments=newValue}}
    @State private var backupOwner: [String]?
    private var fileAccountScope:[String]? {model.account.map {[$0.deviceID,$0.userID]}}
    init(host: HostModel, model: RemoteTestModel) {
        self.host = host
        self.model = model
        self.discovery = model.discovery
    }
    private var initializing: Bool { model.account != nil && !model.ready }
    private var connectionUnavailable: Bool {
        model.account == nil || model.account?.offline == true || discovery.network == "network.offline" || model.activeConnection == nil
    }

    private var presentedContent: some View {
        Group {
            if initializing {
                NavigationStack { ProductPersonalSetup(model: model) }
            } else {
                TabView(selection: $tab) {
                    ForEach(ProductTab.allCases, id: \.self) { item in
                        NavigationStack(path: Binding(get: { paths[item] ?? [] }, set: { paths[item] = $0 })) {
                            root(item)
                                .navigationDestination(for: ProductPage.self) { page in destination(page,from:item) }
                                .toolbar(.hidden, for: .navigationBar)
                        }
                        .toolbar((paths[item] ?? []).contains(.search) && model.searchDirectoryJourneyIDs.isEmpty ? .hidden : .visible, for: .tabBar)
                        .tabItem { Label(LocalizedStringKey(item.key), systemImage: item.icon) }.tag(item)
                    }
                }
            }
        }
        .tint(ProductPalette.accent)
        .font(.system(.body, design: .default))
        .environment(\.defaultMinListRowHeight, 48)
        .overlay(alignment:.bottom) {
            if model.completedUploadID != nil {
                Label("product.upload_done",systemImage:"checkmark.circle.fill").padding(10)
                    .background(.regularMaterial,in:Capsule()).padding(.bottom,56).allowsHitTesting(false)
            }
        }
        .task(id:model.completedUploadID) {
            guard let id=model.completedUploadID else {return}
            do {try await Task.sleep(for:.seconds(3))} catch {return}
            if model.completedUploadID == id {model.completedUploadID=nil}
        }
        .accessibilityHidden(fileMenu != nil && !fileMenuTypeSize.isAccessibilitySize)
        .overlayPreferenceValue(FileMenuAnchors.self) { anchors in
            if let menu = fileMenu, !fileMenuTypeSize.isAccessibilitySize, let anchor = anchors[menu.trigger] {
                fileMenuOverlay(menu, anchor: anchor)
            }
        }
        .overlay { if drawer { computerDrawer } }
        .sheet(isPresented: $consent, onDismiss: {
            pendingAction = nil
            if !consentAccepted { pendingURL = nil }
            if !host.state.onboardingCompleted { Task { _ = await host.saveConsent(accept: false) } }
        }) { consentSheet }
        .sheet(isPresented: $connectionDetails, onDismiss: { connectionDetent = .medium }) { connectionSheet }
        .sheet(item: $computerDetail) { computerSheet($0) }
        .onChange(of: model.removalCompleted) { _ in
            computerDetail = nil; reauthDetail = nil; expandedSavedComputer = nil; computerQuery = ""
            if model.account == nil { paths = [:]; drawer = false; choosingReauthComputer = false }
        }
        .alert("product.computer_info", isPresented: Binding(
            get: { model.removalFailure != nil }, set: { if !$0 { model.removalFailure = nil } }
        )) { Button("action.done") { model.removalFailure = nil } }
        message: { Text(model.removalFailure ?? "") }
        .alert("product.help", isPresented: $guideOpenFailed) {
            Button("action.done", role: .cancel) {}
        } message: { Text("product.guide_open_failed") }
        .alert("product.logout_confirm",isPresented:$logoutConfirmation) {
            Button("product.logout",role:.destructive) {
                guard let logoutSession, model.account?.generation == logoutSession, !model.busy else { return }
                model.signOut()
                paths=[:]
            }
            Button("action.cancel",role:.cancel) {}
        } message: {Text("product.logout_note")}
        .alert("product.revoke_consent_title",isPresented:$revokeConsentConfirmation) {
            Button("product.cancel",role:.cancel) {}
            Button("product.revoke_consent",role:.destructive) {
                guard !host.consentSaving,host.state.legalReady,consentAccepted else {return}
                pendingAction=nil;pendingURL=nil;model.logout();model.discovery.stop()
                Task {await host.revokeConsent()}
            }
        } message: {Text("product.revoke_consent_note")}
        .fullScreenCover(isPresented: $model.presentingMedia) {
            ProductPreviewPresentation(model:model) { location,session,owner in
                if model.routePreviewLocation(location,session:session) { return }
                model.dismissMedia(owner:owner);paths[.files]=[];tab = .files;fileDocuments=false
                model.openFileLocation(location,session:session)
            }.id(model.previewPresentation)
        }
        .fullScreenCover(isPresented: $model.authenticationRequired, onDismiss: { importedDuringReauth = false }) {
            NavigationStack {
                ProductConnectionPage(model:model,page:importedDuringReauth ? .code : .savedLogin,network:network,owner:model.connectionOwner)
                    .id(model.connectionOwner)
                    .toolbar {
                        ToolbarItem(placement:.cancellationAction) { Button("account.open_offline") { model.openOffline() } }
                        ToolbarItem(placement:.primaryAction) { Button("product.computers") { choosingReauthComputer=true } }
                    }
                    .sheet(isPresented:$choosingReauthComputer) {
                        NavigationStack {
                            computerList(reauthenticating:true)
                                .sheet(item: $reauthDetail) { computerSheet($0) }
                                .navigationTitle(Text("product.computers")).navigationBarTitleDisplayMode(.inline)
                                .toolbar { ToolbarItem(placement:.cancellationAction) {Button("product.cancel") { choosingReauthComputer=false }} }
                        }
                    }
            }.interactiveDismissDisabled()
        }
        .alert("product.favorites",isPresented:Binding(get:{model.fileFavoriteMessage == "product.favorite_failed"},set:{if !$0 {model.fileFavoriteMessage=""}})) {
            Button("action.done") {model.fileFavoriteMessage=""}
        } message: {Text(LocalizedStringKey(model.fileFavoriteMessage))}
        .overlay(alignment:.bottom) {
            if !model.fileFavoriteMessage.isEmpty && model.fileFavoriteMessage != "product.favorite_failed" {
                Text(LocalizedStringKey(model.fileFavoriteMessage)).font(.caption)
                    .padding(.horizontal,16).padding(.vertical,10)
                    .background(.regularMaterial,in:Capsule()).padding(.bottom,72)
                    .accessibilityAddTraits(.updatesFrequently).allowsHitTesting(false)
            }
        }
    }
    private var notificationRouteKey: String {
        model.downloadNotificationRouteKey + String(consentAccepted) + String(host.ready)
    }
    private var notificationContent: some View {
        presentedContent
#if DEBUG
        .task(id:String(model.ready)+String(model.busy)) {await IosNotificationIntegrationCase.runIfRequested(model:model)}
#endif
        .task(id:notificationRouteKey) {
            model.resolveDownloadNotification(consent:host.ready && consentAccepted)
        }
        .alert("product.tasks",isPresented:$model.showDownloadAccountPrompt) {
            Button("product.computers") {drawer=true}
            Button("product.cancel",role:.cancel) {model.cancelDownloadNotification()}
        } message: {Text("product.notification_account_required")}
    }
    private var accountContent: some View {
        notificationContent
        .task(id:model.account?.generation) { await model.observeDownloads() }
        .task(id:model.account?.generation) { await model.observeUploadPublications() }
        .task(id:[model.account?.generation.uuidString ?? "",String(model.account?.offline ?? true),String(model.ready),String(model.authenticationRequired)]) {_ = try? await model.loadAccountRole(refresh:true)}
        .task(id:model.fileFavoriteMessage) {
            let message=model.fileFavoriteMessage
            guard !message.isEmpty && message != "product.favorite_failed" else {return}
            do {try await Task.sleep(for:.seconds(4))} catch {return}
            if model.fileFavoriteMessage == message {model.fileFavoriteMessage=""}
        }
        .sheet(item: $host.share) { ShareSheet(url: $0.url) }
        .task(id:model.fileOperationMessage) {
            let message=model.fileOperationMessage
            guard message == "product.file_operation_done" else {return}
            do {try await Task.sleep(for:.seconds(4))} catch {return}
            if model.fileOperationMessage == message {model.fileOperationMessage=""}
        }
        .sheet(item: Binding(get: { fileMenuTypeSize.isAccessibilitySize ? fileMenu : nil },
                             set: { fileMenu = $0 }), onDismiss: runFileMenuAction) { menu in
            ScrollView {
                fileMenuRows(menu)
                Button("product.close") { fileMenu = nil }
                    .frame(maxWidth: .infinity, minHeight: fileActionRowHeight)
            }
            .padding(.horizontal, 16)
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
        }
        .onChange(of:model.navigationOwner) { current in
            if case .spaces(let selection) = fileMenu, selection.owner != current { fileMenu = nil }
            if case .add(let target) = fileMenu, target.parent != model.path { fileMenu = nil }
        }
        .photosPicker(isPresented:$filePhotoPicker,selection:$selectedFilePhoto,matching:.any(of:[.images,.videos]),preferredItemEncoding:.current,photoLibrary:.shared())
        .onChange(of:selectedFilePhoto) { item in
            guard let item else {return}
            selectedFilePhoto = nil
            guard let session = uploadSession, session == model.account?.generation else {return}
            let directory = uploadDestination
            uploadSession = nil
            model.mutateFiles(directory:directory,session:session,successMessage:"") {
                guard let imported = try await item.loadTransferable(type:ProductPickedMedia.self) else {throw ClientFailure("invalid_media")}
                defer {try? FileManager.default.removeItem(at:imported.file.deletingLastPathComponent())}
                try Task.checkCancellation()
                try await model.service.upload(file:imported.file,destination:directory,expectedSession:session,
                                               fileName:imported.uploadName(for:item))
            }
        }
        .fileImporter(isPresented: $uploadPicker, allowedContentTypes: [.item]) { result in
            if let session=uploadSession,session==model.account?.generation {
                switch result {
                case .success(let file): model.upload(file,destination:uploadDestination,session:session)
                case .failure(let error):
                    if (error as NSError).code != NSUserCancelledError {model.fileOperationMessage="product.file_operation_failed"}
                }
            }
            uploadSession=nil
        }
        .sheet(item:$newFolder) {form in
            ProductNameForm(title:"product.new_folder",value:$folderName,available:model.canMutateFiles,isCurrent:{newFolder?.id==form.id},close:{if newFolder?.id==form.id {newFolder=nil}}) {done in
                model.createDirectory(folderName,parent:form.parent,session:form.session,completion:done)
            }.id(form.id)
        }
        .sheet(isPresented:$albumUpload) {
            if let account=model.account {
                ProductAlbumUpload(service:model.service,session:account.generation,fixedAlbum:albumUploadTarget).id(account.generation)
            }
        }
        .sheet(item:$newAlbum) {form in
            ProductNameForm(title:"product.new_album",value:$newAlbumName,available:model.canMutateFiles,
                isCurrent:{newAlbum?.id==form.id && model.account?.generation==form.session},
                close:{if newAlbum?.id==form.id {newAlbum=nil}},uncertaintyKey:"product.album_create_uncertain",submit:{done in
                    model.createAlbum(newAlbumName,session:form.session,isCurrent:{newAlbum?.id==form.id}) {album,error in
                        if let album {createdAlbum=album}
                        done(error)
                    }
                }).id(form.id)
        }
        .onChange(of:model.account?.generation) {_ in newAlbum=nil;createdAlbum=nil;albumCollectionEditor=nil;albumUpload=false;albumUploadTarget=nil;resetAccountPresentation()}
        .onChange(of:model.account?.generation) {_ in model.completedUploadID=nil;endFavoriteJourneys();afterFileAdd=nil;fileMenu=nil;filePhotoPicker=false;selectedFilePhoto=nil;uploadPicker=false;uploadSession=nil;newFolder=nil;model.fileOperationMessage="";model.createdDirectory=nil;model.endFileSelection();model.fileBatchPresentation=nil}
        .onChange(of:model.account?.offline) {_ in endFavoriteJourneys()}
        .onChange(of:model.path) {_ in model.fileOperationMessage="";model.createdDirectory=nil;model.endFileSelection();model.fileBatchPresentation=nil}
        .onChange(of:fileAccountScope) { owner in
            fileDocuments = false
            if backupOwner != owner {
                backupOwner = nil
                if paths[tab]?.last == .backup { paths[tab] = [] }
            }
        }
    }
    @State private var pendingURL: URL?
    @State private var externalOpen = false
    @State private var replayOpening = false
    @State private var openingGesture = OpeningGesture()
    @State private var opening = ProductPalette.isFlashNAS && !UserDefaults.standard.bool(forKey:"flashnas.brandIntroShown")
    @State private var importedDuringReauth = false
    private var canOpenConnectionURL: Bool {
        scenePhase == .active && pendingURL != nil && consentAccepted && !consent && !host.consentSaving &&
        (!initializing || model.authenticationRequired) && model.canAcceptConnectionLink &&
        (model.startupRestore == .finished || model.startupRestore == .failed)
    }
    private var showingOpening: Bool { replayOpening || (opening && !externalOpen) }
    private var pageScheme: ColorScheme? { appearance == "dark" ? .dark : appearance == "light" ? .light : nil }
    var body: some View {
        accountContent
        .overlay(alignment:.bottom) { if !model.presentingMedia {FileHandoffOverlay(model:model)} }
        .onChange(of:model.account?.generation) {_ in model.cancelHandoff()}
        .onChange(of:tab) {_ in model.cancelHandoff()}
        // TabView's native tab bar can otherwise intercept the replay controls.
        .allowsHitTesting(!showingOpening)
        .accessibilityHidden(showingOpening)
        .overlay {
            if showingOpening {
                FirstOpenMark(replay:replayOpening) { opening=false; replayOpening=false }
            }
        }
        .preferredColorScheme(showingOpening ? .dark : pageScheme)
        .onOpenURL { url in
            guard url.scheme == "flashnas", url.host == "connect" else { return }
            replayOpening = false
            opening = false
            externalOpen = true
            pendingURL = url
        }
        .task(id: canOpenConnectionURL) {
            guard !Task.isCancelled, canOpenConnectionURL, let url = pendingURL else { return }
            pendingURL = nil
            model.applyQR(url.absoluteString, decoded: openConnectionCard)
        }
        .task(id: startupAttempt) {
            guard startupAttempt > 0 else { return }
            await host.observe(retry: startupAttempt > 1)
        }
        .task(id: scenePhase) {
            if scenePhase == .active {
                if startupAttempt == 0 { startupAttempt = 1 }
                host.refreshSystemLanguage()
                model.service.setDownloadsForeground(true)
                host.refreshAccess()
                model.discovery.observeNetwork()
                model.refreshTrashAvailability()
            } else if scenePhase == .background { host.background() }
        }
        .task(id: scenePhase == .active && host.ready && !opening && (!consentShown || pendingURL != nil)) {
            guard !Task.isCancelled, scenePhase == .active, host.ready, !opening, !consentShown || pendingURL != nil else { return }
            consentShown = true
            if !consentAccepted { consent = true }
        }
        .task(id: scenePhase == .active && consentAccepted && !consent && !model.busy) {
            // A consent sheet may be committing a pending login on this same turn.
            if !Task.isCancelled && scenePhase == .active && consentAccepted && !consent && !model.busy {
                model.restoreOnce()
            }
        }
        .onChange(of: model.productLoginCompletion) { _ in
            if model.ready { paths = [:]; tab = .files }
        }
        .onChange(of: model.ready) { ready in
            guard ready else { return }
            if paths[tab]?.last == .backup, let backupOwner, backupOwner == fileAccountScope,
               model.account?.offline == false { return }
            paths = [:]; tab = .files
        }
        .onChange(of: model.busy) { busy in
            if !busy && consentAccepted && model.ready && model.currentListedPath.isEmpty { model.list() }
        }
        .onChange(of: tab) { _ in
            // Main tabs retain the current file directory but finish every child journey.
            model.endFavoriteDirectory()
            model.endSearchDirectoryJourneys(restore:false)
            paths=[:];favoriteOrigins=[:];trashEntries=[:]
            model.invalidateFileSelectionSource();model.dismissMedia();model.discovery.stop()
        }
        .onChange(of:paths[.files]) {_ in model.invalidateFileSelectionSource()}
        .onChange(of:model.openDownloadTasks) { value in
            if value {
                endFavoriteJourneys()
                model.dismissMedia()
                drawer = false; connectionDetails = false; computerDetail = nil; reauthDetail = nil
                if paths[tab]?.last != .tasks { go(.tasks) }
                model.openDownloadTasks = false
                host.platform.event("ios.notification.routed", fields:["source":"download"])
            }
        }
    }
    private func resetAccountPresentation() {
        logoutConfirmation = false
        logoutSession = nil
        miniQuery="";miniSearchVisible=false;miniOrderEditing=false;miniOrder=[];computerDetail=nil;reauthDetail=nil
        miniDetail=nil
    }
    private func endFavoriteJourneys() {
        model.endFavoriteDirectory()
        for source in ProductTab.allCases {
            if let stack=paths[source],let index=stack.firstIndex(of:.favorites) {paths[source]=Array(stack.prefix(index));favoriteOrigins[source]=nil}
        }
    }
    private func go(_ page: ProductPage,trashOrigin:ProductTrashOrigin?=nil) {
        if page == .backup { backupOwner = fileAccountScope }
        if page == .favorites {favoriteOrigins[tab]=ProductTrashOrigin(model)}
        if page == .trash {trashEntries[tab]=ProductTrashEntry(origin:trashOrigin ?? ProductTrashOrigin(model),followsFileNavigation:trashOrigin == nil)}
        if [.connect,.direct,.code,.nearby,.savedLogin,.scan].contains(page) {endFavoriteJourneys()}
        model.invalidateFileSelectionSource()
        if [.direct,.code,.nearby,.savedLogin,.scan].contains(page) {
            model.beginConnection()
            model.beginManualLogin()
            if let last = paths[tab]?.last, [.direct,.code,.nearby,.savedLogin,.scan].contains(last) {
                paths[tab]?.removeLast()
            }
        }
        paths[tab, default: []].append(page)
    }
    private func openConnectionCard(_ fields: AccessCodeFields) {
        guard model.canAcceptConnectionLink else { return }
        if let imported = fields.imported {
            if imported.deviceId == model.account?.deviceID, model.account?.offline == false, model.ready, !model.authenticationRequired {
                if let page = paths[tab]?.last, [.direct, .code, .nearby, .savedLogin, .scan].contains(page) {
                    model.leaveConnection(model.connectionOwner)
                    paths[tab] = []
                }
                connectionDetails = true
                return
            }
            if imported.deviceId == model.importedDeviceID { return }
        }
        if model.authenticationRequired {
            model.beginConnection()
            importedDuringReauth = true
        } else { go(.code) }
        model.installQR(fields)
        let owner = model.connectionOwner
        network {
            guard owner == model.connectionOwner else { return }
            model.loginProductCode()
        }
    }
    private func network(_ action: @escaping () -> Void) {
        if consentAccepted { action() } else { pendingAction = action; consent = true }
    }
    private func createCollection(_ session: UUID) {
        network {
            guard model.account?.generation == session, model.supportsCollections != false,
                  !model.browsingCache, model.canMutateFiles, !model.busy, !selectingAlbums else { return }
            albumCollectionEditor = AlbumCollectionPresentation(session:session, collection:nil)
        }
    }
    @ViewBuilder private func root(_ item: ProductTab) -> some View {
        VStack(spacing: 0) {
            header(item)
            switch item {
            case .files:
                if model.ready { ProductFiles(model:model,storage:{go(.devices)}) }
                else { connectionEmpty }
            case .photos:
                if model.ready { ProductAlbums(selecting: $selectingAlbums, model: model, uploadTarget:$albumUploadTarget, refreshRequest:albumRefreshRequest, createdAlbum:$createdAlbum, collectionEditor:$albumCollectionEditor, createCollection:createCollection, backup: { go(.backup) }) }
                else { connectionEmpty }
            case .apps: appsPage
            case .mine: minePage
            }
        }.background(ProductPalette.page).task { await model.loadSavedAccounts() }
    }
    private var fileSubdirectory:Bool {model.ready && !model.isFileSpaceRoot && !model.showsSavedPersonalRoot}
    private var fileDirectoryTitle:String {
        guard let target=model.validFileLocationBoundary else {return "—"}
        return model.path==target.authorizedRoot ? target.boundaryLabel:model.path.components(separatedBy:"/").last ?? "—"
    }
    private func parentDirectory(_ owner:RemoteTestModel.FileNavigationOwner) {
        guard model.navigationIsCurrent(owner),!model.busy else {return}
        if model.selectingFiles {model.endFileSelection();return}
        if fileDocuments {fileDocuments=false;return}
        if model.scopedDirectoryRoot==model.path {
            if model.validFileLocationBoundary?.kind == .direct,model.canOpenDevices(owner) {go(.devices)}
            return
        }
        model.parent()
    }
    private func header(_ item: ProductTab, directoryBack:(()->Void)?=nil,returnToFavorites:(()->Void)?=nil) -> some View {
        let owner=model.navigationOwner
        let spaceEntries=model.fileSpaceEntries
        let canSwitchSpace=model.isFileScopeNavigationRoot || model.validFileLocationBoundary == nil && !spaceEntries.isEmpty
        let controls = HStack(spacing: 2) {
            if item == .files && model.selectingFiles {
                fileSelectionHeader
            } else {
            if item == .files && (directoryBack != nil || fileSubdirectory && !canSwitchSpace || fileDocuments) {
                if directoryBack != nil || model.path != model.scopedDirectoryRoot || model.validFileLocationBoundary?.kind == .direct || fileDocuments {
                    icon("chevron.left", "product.parent_directory") {if let directoryBack {directoryBack()} else {parentDirectory(owner)}}
                }
                Text(fileDocuments ? ProductStrings.text("product.documents",comment:"") : fileDirectoryTitle).font(.subheadline.weight(.semibold)).lineLimit(1)
            } else if model.account != nil {
                Button { withAnimation { drawer = true } } label: {
                    Text(String(model.account!.displayName.prefix(1)).uppercased()).font(.subheadline.weight(.semibold))
                        .frame(width: 38, height: 38).background(ProductPalette.selection, in: Circle())
                }.frame(minWidth:44,minHeight:44).accessibilityLabel(Text("product.computers"))
                Button { connectionDetails = true } label: {
                    Group {
                        if connectionUnavailable {Image(systemName:"wifi.slash").font(.caption)}
                        else {Image(systemName:model.activeConnection?.connectionSymbol ?? "wifi.slash").font(.system(size:20)).foregroundStyle(ProductPalette.accent)}
                    }.frame(width:44,height:44).contentShape(Rectangle())
                }.accessibilityLabel(Text("product.connection_details") + Text(" · ") + Text(verbatim: connectionUnavailable ? ProductStrings.text("product.connection_unavailable", comment: "") : model.activeConnection?.connectionLabel ?? "—"))
            }
            if item == .files && model.ready && canSwitchSpace && !fileDocuments && directoryBack == nil {
                Button {
                    fileMenu = .spaces(ProductSpaceSelection(owner:owner,visibleRows:min(5,max(1,spaceEntries.count))))
                } label: {
                    HStack(spacing:3) {
                        Text(model.validFileLocationBoundary?.boundaryLabel ?? "—")
                            .lineLimit(1).minimumScaleFactor(0.9).truncationMode(.tail)
                        Image(systemName:"chevron.down").font(.caption2).fixedSize()
                    }.font(.subheadline.weight(.semibold))
                    .anchorPreference(key: FileMenuAnchors.self, value: .bounds) { [.space: $0] }
                    .frame(minHeight:44).contentShape(Rectangle())
                }.buttonStyle(.plain).layoutPriority(1).foregroundStyle(.primary)
            } else if item == .files && model.showsSavedPersonalRoot && !fileDocuments && directoryBack == nil {
                Text("product.personal_space").font(.subheadline.weight(.semibold)).lineLimit(1)
            } else if item == .mine, let account = model.account { Text(account.displayName).font(.headline).lineLimit(1) }
            else if item == .apps { Text("product.tab.apps").font(.headline) }
            else if item == .mine { Text("product.tab.mine").font(.headline) }
            Spacer(minLength:0)
            if item == .apps && model.account != nil {
                Button("product.mini_order_edit") {miniQuery="";miniSearchVisible=false;miniOrderEditing=true}.font(.subheadline)
            }
            if model.ready && (item == .files || item == .photos) {
                if returnToFavorites == nil {icon("magnifyingglass", "product.search") {go(.search)}}
                if item == .photos {
                    Menu {
                        if model.supportsCollections != false, !model.browsingCache, let session = model.account?.generation {
                            Button("library.new_collection", systemImage:"rectangle.stack.badge.plus") {
                                createCollection(session)
                            }.disabled(!model.canMutateFiles || model.busy || selectingAlbums)
                        }
                        Button("product.new_album",systemImage:"plus") {network {
                            if let session=model.account?.generation {newAlbumName="";newAlbum=ProductAlbumNamePresentation(session:session)}
                        }}.disabled(!model.canMutateFiles)
                        Button("product.album_upload_media",systemImage:"square.and.arrow.up") {network {albumUpload=true}}.disabled(!model.canMutateFiles)
                    } label: {Image(systemName:"plus").frame(width:44,height:44)}
                    .menuOrder(.fixed).accessibilityLabel(Text("product.add"))
                } else if !fileDocuments {
                    icon("plus","product.add") {
                        if let session = model.account?.generation {
                            fileMenu = .add(ProductDirectoryNamePresentation(parent:model.path,session:session))
                        }
                    }
                    .anchorPreference(key: FileMenuAnchors.self, value: .bounds) { [.add: $0] }
                }
                Menu {
                    if item == .files {
                        if returnToFavorites == nil && !model.path.isEmpty && model.account != nil {
                            Button("product.select",systemImage:"checkmark.circle") {model.beginFileSelection()}.disabled(model.busy)
                        }
                        Button("product.favorites",systemImage:"heart") {
                            if let returnToFavorites {returnToFavorites()} else {go(.favorites)}
                        }.disabled(returnToFavorites != nil && model.busy)
                        fileTrashControl
                        Toggle("product.show_hidden",isOn:Binding(get:{model.fileOptions.includeHidden},set:{value in
                            var options=model.fileOptions;options.includeHidden=value;model.setFileOptions(options)
                        })).disabled(model.busy)
                        Button("app.refresh",systemImage:"arrow.clockwise") {network {model.refreshVisibleFiles()}}.disabled(model.busy)
                    } else {
                        Button("app.refresh",systemImage:"arrow.clockwise") {network {albumRefreshRequest=UUID()}}
                        if !selectingAlbums {
                            Button("product.select",systemImage:"checkmark.circle") { selectingAlbums = true }
                        }
                    }
                } label: { Image(systemName:"ellipsis").frame(width:item == .files ? 44:40,height:44) }
                    .menuOrder(item == .files ? .fixed:.automatic).accessibilityLabel(Text("product.more_actions"))
                icon("arrow.up.arrow.down", "product.tasks") { go(.tasks) }
            }
            }
        }
        return Group {
            if item == .files {
                ViewThatFits(in: .horizontal) {
                    controls.frame(maxWidth:.infinity).padding(.horizontal, 12)
                    controls.padding(.horizontal, 6)
                }
            } else {
                controls.padding(.horizontal, 12)
            }
        }
        .foregroundStyle(.primary).frame(minHeight: 54)
        .disabled(item == .files && model.selectingFiles && model.busy)
    }
    @ViewBuilder private var fileTrashControl:some View {
        if let scope=model.fileTrashScope {
            if scope.entryVisible {
                Button("product.trash",systemImage:"trash") {go(.trash)}
            }
        } else {
            Button {model.refreshTrashAvailability()} label: {
                Label {Text("product.trash") + Text(" · ") + Text("product.retry")} icon: {
                    Image(systemName:"arrow.clockwise")
                }
            }.disabled(model.accountRoleLoading || model.navigationLoading)
        }
    }

    private func runFileMenuAction() {
        let action = afterFileAdd
        afterFileAdd = nil
        action?()
    }

    @ViewBuilder private func fileMenuRows(_ menu: ProductFileMenu) -> some View {
        switch menu {
        case .spaces(let selection): spaceChoices(selection)
        case .add(let target): fileAddActions(target)
        }
    }

    private func fileMenuOverlay(_ menu: ProductFileMenu, anchor: Anchor<CGRect>) -> some View {
        GeometryReader { geometry in
            let button = geometry[anchor]
            let width = min(248, max(1, geometry.size.width - 16))
            let desiredX = menu.trigger == .space ? button.minX : button.maxX - width
            let x = max(8, min(desiredX, geometry.size.width - width - 8))
            let height = min(fileActionRowHeight * CGFloat(menu.rowCount) + 4,
                             max(1, geometry.size.height - button.maxY - 8))
            ZStack(alignment: .topLeading) {
                Color.clear.contentShape(Rectangle()).ignoresSafeArea()
                    .onTapGesture { fileMenu = nil }
                    .accessibilityHidden(true)
                ScrollView {
                    fileMenuRows(menu)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 2)
                }
                .frame(width: width, height: height)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14))
                .overlay { RoundedRectangle(cornerRadius: 14).strokeBorder(.quaternary) }
                .shadow(color: .black.opacity(0.15), radius: 8, y: 3)
                .accessibilityElement(children: .contain)
                .accessibilityAddTraits(.isModal)
                .accessibilityAction(.escape) { fileMenu = nil }
                .offset(x: x, y: button.maxY)
            }
        }
    }

    private func spaceChoices(_ selection:ProductSpaceSelection) -> some View {
        let entries = model.fileSpaceEntries
        let request = model.navigationRetryID
        return VStack(alignment:.leading,spacing:0) {
            if model.navigationLoading {
                ProgressView("product.loading").frame(maxWidth:.infinity,minHeight:fileActionRowHeight)
            } else if model.navigationFailed {
                HStack {
                    Text("product.search_location_failed")
                    Spacer()
                    Button("product.retry") {model.retryNavigationCatalog(owner:selection.owner,request:request)}
                }.frame(minHeight:fileActionRowHeight)
            } else if entries.isEmpty {
                Text("product.unavailable").frame(maxWidth:.infinity,minHeight:fileActionRowHeight)
            } else {
                ForEach(entries,id:\.target.path) { entry in
                    let current = entry.target.path == selection.owner.path
                    Button {
                        guard model.navigationIsCurrent(selection.owner) else {fileMenu=nil;return}
                        if current || model.openNavigationEntry(entry,owner:selection.owner) {fileMenu=nil}
                    } label: {
                        HStack {
                            Text(entry.target.boundaryLabel).multilineTextAlignment(.leading)
                            Spacer()
                            if current {Image(systemName:"checkmark").foregroundStyle(ProductPalette.accent).accessibilityHidden(true)}
                        }.frame(minHeight:fileActionRowHeight).contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityAddTraits(current ? .isSelected : [])
                }
            }
        }
    }
    private func fileAddActions(_ target:ProductDirectoryNamePresentation) -> some View {
        func choose(_ key:LocalizedStringKey,_ image:String,_ action:@escaping () -> Void) -> some View {
            Button {
                afterFileAdd = {
                    guard model.account?.generation == target.session, model.path == target.parent,
                          model.canMutateFiles else {return}
                    network(action)
                }
                fileMenu = nil
                if !fileMenuTypeSize.isAccessibilitySize { runFileMenuAction() }
            } label: {
                Label(key,systemImage:image).frame(maxWidth:.infinity,minHeight:fileActionRowHeight,alignment:.leading).contentShape(Rectangle())
            }.buttonStyle(.plain)
        }
        return VStack(alignment:.leading,spacing:0) {
            choose("product.new_folder","folder.badge.plus") {folderName="";newFolder=target}
            Divider()
            choose("product.upload","square.and.arrow.up") {
                uploadDestination=target.parent;uploadSession=target.session;uploadPicker=true
            }
            Divider()
            choose("product.upload_media","photo.on.rectangle") {
                uploadDestination=target.parent;uploadSession=target.session;filePhotoPicker=true
            }
        }.disabled(!model.canMutateFiles)
    }
    private var fileSelectionCount:some View {
        Text(String.localizedStringWithFormat(ProductStrings.text("product.selected_item_count", tableName: "ItemCounts", comment: ""), model.selectedFilePaths.count))
            .font(.subheadline.weight(.semibold)).fixedSize(horizontal:false,vertical:true)
    }
    private var fileSelectionExit:some View {
        Button {model.endFileSelection()} label: {Image(systemName:"xmark").frame(minWidth:44,minHeight:44)}
            .accessibilityLabel(Text("product.selection_done"))
    }
    private var fileSelectionAll:some View {
        Button {model.selectAllDisplayedFiles()} label: {
            Text("product.select_all_displayed").fixedSize(horizontal:false,vertical:true).frame(minWidth:44,minHeight:44)
        }.disabled(model.selectableFiles.isEmpty || model.busy)
    }
    private var fileSelectionDone:some View {
        Button {model.endFileSelection()} label: {
            Text("action.done").fixedSize(horizontal:false,vertical:true).frame(minWidth:44,minHeight:44)
        }
    }
    private var fileSelectionHeader:some View {
        ViewThatFits(in:.horizontal) {
            HStack(spacing:8) {
                fileSelectionExit;fileSelectionCount
                Spacer(minLength:0)
                fileSelectionAll;fileSelectionDone
            }.fixedSize(horizontal:true,vertical:false)
            VStack(alignment:.leading,spacing:0) {
                HStack(spacing:8) {fileSelectionExit;fileSelectionCount;Spacer(minLength:0)}
                ViewThatFits(in:.horizontal) {
                    HStack(spacing:12) {fileSelectionAll;fileSelectionDone}.fixedSize(horizontal:true,vertical:false)
                    VStack(alignment:.leading,spacing:0) {fileSelectionAll;fileSelectionDone}
                }
            }
        }.font(.subheadline).frame(maxWidth:.infinity,alignment:.leading)
    }
    private func icon(_ symbol: String, _ label: String, action: @escaping () -> Void) -> some View {
        Button(action:action) { Image(systemName:symbol).frame(minWidth:40,minHeight:44) }.accessibilityLabel(Text(LocalizedStringKey(label)))
    }
    @ViewBuilder private var connectionEmpty: some View {
        if model.savedSwitch.pending {
            SavedAccountWait()
        } else if !host.ready && host.startupFailed {
            VStack(spacing: 12) {
                Text("product.load_failed")
                Button("product.retry") { startupAttempt += 1 }
            }.frame(maxWidth: .infinity, maxHeight: .infinity)
        } else if !host.ready || consentAccepted && (model.startupRestore == .pending || model.startupRestore == .restoring) {
            RecoveryWait(opening: opening) {
                let identity = host.ready && consentAccepted && model.startupRestore == .restoring ? model.restoringIdentity : nil
                Text(identity == nil ? "product.loading" : "product.restoring_connection")
                    .lineLimit(2, reservesSpace: true).multilineTextAlignment(.center).layoutPriority(1)
                VStack(spacing: 2) {
                    Text(identity?.serverName ?? "").lineLimit(1, reservesSpace: true)
                    Text(identity?.userName ?? "").lineLimit(1, reservesSpace: true)
                }.font(.subheadline).foregroundStyle(.secondary).accessibilityHidden(identity == nil)
            }
        } else if consentAccepted && model.startupRestore == .failed {
            VStack(spacing: 12) {
                Text(LocalizedStringKey(model.status))
                Button("product.retry") { model.retryStartupRestore() }
            }.frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            ProductEmpty(symbol:"desktopcomputer", title:nil, message:"product.connect_intro", welcome:true) {
                Button("product.connect") { go(.connect) }.buttonStyle(ProductPrimaryStyle())
            }
        }
    }
    private var minePage: some View {
        ScrollView {
            VStack(alignment:.leading,spacing:18) {
                if model.account != nil {
                    VStack(spacing:0) {
                        Button { if let account = model.account { computerDetail = target(account) } } label: {
                            HStack(spacing:8) {
                                Text(model.serverName).font(.headline).foregroundStyle(ProductPalette.ink).lineLimit(2)
                                if let badge = model.serverUpdatePlanBadge {
                                    Text(badge).font(.caption2.weight(.medium))
                                        .padding(.horizontal,5).padding(.vertical,2)
                                        .background(ProductPalette.surface,in:RoundedRectangle(cornerRadius:4))
                                }
                                Spacer(minLength:0)
                                Image(systemName:"info.circle").foregroundStyle(ProductPalette.accent)
                            }.font(.subheadline).foregroundStyle(ProductPalette.muted).frame(minHeight:48).contentShape(Rectangle())
                        }.buttonStyle(.plain)
                    }.padding(.horizontal,4)

                    group("product.frequent") {
                        row("product.computers","desktopcomputer",value:model.savedAccountsLoaded ? String(model.savedComputers.count) : "—") { drawer = true }
                        row("product.license_title","lock") { go(.licensing) }
                        row("product.server_updates","arrow.down.to.line") { go(.serverUpdates) }
                        row("product.tasks","arrow.up.arrow.down",value:model.activeTaskCount.map(String.init) ?? "—") { go(.tasks) }
                        row("product.local_storage","arrow.down.to.line") { go(.storage) }
                    }
                    if let session = model.account?.generation {
                        group("product.backup_group") {
                            ProductBackupSummary(model:model, session:session) { value in
                                row("product.backup","icloud",value:value) { go(.backup) }
                            }.id(session)
                        }
                    }
                } else { group(nil) {
                    row("product.computers","desktopcomputer",value:model.savedAccountsLoaded ? String(model.savedComputers.count) : "—") { drawer = true }
                    row("product.connect","desktopcomputer") { go(.connect) }
                    row("product.local_storage","arrow.down.to.line") { go(.storage) }
                } }
                group("product.help_settings") {
                    if let url = userGuideURL { row("product.help","doc.text") { openGuide(url) } }
                    row(brandSupportTitle ?? "product.feedback","text.bubble") { go(.feedback) }
                    row("product.settings","gearshape") { go(.settings) }
                }
                if model.account != nil {
                    Button(role: .destructive) { requestLogout() } label: {
                        Text("product.logout").frame(maxWidth: .infinity, minHeight: 48)
                    }
                    .background(ProductPalette.isFlashNAS ? ProductPalette.surface : Color.clear, in: RoundedRectangle(cornerRadius: 12))
                    .disabled(model.busy)
                }
                if model.status.hasPrefix("error.") && !(model.authenticationRequired && model.status == "error.authentication_required") { Text(LocalizedStringKey(model.status)).font(.footnote).foregroundStyle(.red) }
            }.padding(.horizontal,18).padding(.bottom,18).frame(maxWidth:640)
        }.background(ProductPalette.page)
    }
    private var appsPage: some View {
        ScrollView {
            VStack(spacing:12) {
                if miniSearchVisible {
                    HStack {
                        Image(systemName:"magnifyingglass").foregroundStyle(.secondary)
                        TextField("product.mini_search",text:$miniQuery)
                            .textInputAutocapitalization(.never).autocorrectionDisabled()
                            .accessibilityIdentifier("mini-search-input")
                        if !miniQuery.isEmpty {Button {miniQuery=""} label:{Image(systemName:"xmark.circle.fill")}.accessibilityLabel("product.clear_search")}
                    }.padding(.horizontal,12).frame(minHeight:48)
                        .background(ProductPalette.surface,in:RoundedRectangle(cornerRadius:12))
                }
                let query = miniQuery.trimmingCharacters(in: .whitespacesAndNewlines)
                let bundled = model.service.defaultMiniAppOrder
                let order = miniOrder.isEmpty ? bundled : miniOrder.filter(bundled.contains)
                if !query.isEmpty {
                    let matches = order.filter { id in
                        let info = miniOrderPresentation(id)
                        return [id, ProductStrings.text(info.0), ProductStrings.text(info.1)]
                            .contains { $0.localizedCaseInsensitiveContains(query) }
                    }
                    if matches.isEmpty { Text("product.search_empty").foregroundStyle(.secondary).padding() }
                    ForEach(matches, id: \.self) { id in
                        if let page = ProductPage(rawValue: id) {
                            let info = miniOrderPresentation(id)
                            Button { showMiniDetail(id, ProductStrings.text(info.0)) } label: {
                                appCard(info.0, info.1, info.2, page)
                            }.buttonStyle(.plain).accessibilityIdentifier("mini-search-" + id)
                        }
                    }
                } else {
                    ForEach(order,id:\.self) { id in miniHomeCard(id) }
                    if model.account == nil {Button("product.connect") {go(.connect)}.buttonStyle(ProductPrimaryStyle()).padding(.top,10)}
                }
            }.padding(18).frame(maxWidth:640).frame(maxWidth:.infinity)
                .background {GeometryReader { proxy in
                    Color.clear.preference(key:ProductAppsContentHeight.self,value:proxy.frame(in:.named("mini-scroll")).minY)
                }}
        }.coordinateSpace(name:"mini-scroll").modifier(ProductMiniScrollBounce())
        .onPreferenceChange(ProductAppsContentHeight.self) {miniScrollTop=$0}
        .simultaneousGesture(DragGesture().onEnded { value in
            if miniScrollTop >= -1 && value.translation.height > 60 && value.translation.height > abs(value.translation.width) {
                withAnimation {miniSearchVisible=true}
            }
        })
        .accessibilityAction(named:Text("product.mini_search")) {miniSearchVisible=true}
        .task(id:[model.account?.generation.uuidString ?? "", paths[.apps]?.last?.rawValue ?? ""]) {
            guard (paths[.apps] ?? []).isEmpty else { return }
            let session=model.account?.generation
            guard let session,let order=try? await model.service.miniAppOrder(session:session),!Task.isCancelled,model.account?.generation==session else { return }
            miniOrder=order
        }
        .sheet(item:$miniDetail) { selection in
            ProductMiniDetail(service:model.service, selection:selection) {
                guard miniDetail == selection, selection.isCurrent(model.service),
                      let page = ProductPage(rawValue: selection.id) else { return }
                miniDetail = nil
                guard model.account != nil else { go(.connect); return }
                go(page)
            }
        }
        .onChange(of: host.displayLocale.identifier) { _ in miniDetail = nil }
        .fullScreenCover(isPresented:$miniOrderEditing) {
            if let session=model.account?.generation {
                ProductMiniOrderEditor(service:model.service,session:session,cancel:{miniOrderEditing=false},saved:{order in
                    if model.account?.generation==session {miniOrder=order;miniOrderEditing=false}
                }).id(session)
            }
        }
        .onChange(of:tab) {value in if value != .apps {miniOrderEditing=false}}
    }
    private func showMiniDetail(_ id: String, _ name: String) {
        miniDetail = ProductMiniSelection(id: id, name: name, service: model.service)
    }
    @ViewBuilder private func miniHomeCard(_ id:String)->some View {
        if let page=ProductPage(rawValue:id) {
            let info=miniOrderPresentation(id)
            let open = { go(model.account == nil ? .connect : page) }
            let details = { showMiniDetail(id, ProductStrings.text(info.0)) }
            if ProductPalette.isFlashNAS {
                appCard(info.0,info.1,info.2,page)
                    .contentShape(Rectangle())
                    .gesture(LongPressGesture(minimumDuration:0.5, maximumDistance:10)
                        .exclusively(before:TapGesture())
                        .onEnded { result in
                            switch result {
                            case .first: details()
                            case .second: open()
                            }
                        })
                    .accessibilityElement(children:.combine)
                    .accessibilityAddTraits(.isButton)
                    .accessibilityAction { open() }
                    .accessibilityAction(named:Text("product.mini_details")) { details() }
                    .accessibilityIdentifier("mini-card-" + id)
            } else {
                Button(action: open) { appCard(info.0,info.1,info.2,page) }.buttonStyle(.plain)
            }
        }
    }
    private func appCard(_ title:String,_ note:String,_ symbol:String,_ page:ProductPage) -> some View {
            HStack(spacing:14) {
                Image(systemName:symbol).font(.title2).foregroundStyle(page == .nvr ? ProductPalette.cameraAccent : ProductPalette.accent).frame(width:44,height:44).background(page == .nvr ? ProductPalette.cameraBackground : ProductPalette.selection,in:RoundedRectangle(cornerRadius:12))
                VStack(alignment:.leading,spacing:4) { Text(LocalizedStringKey(title)).font(.headline).foregroundStyle(ProductPalette.ink); Text(LocalizedStringKey(note)).font(.footnote).foregroundStyle(ProductPalette.muted) }
                Spacer(minLength:0); Image(systemName:"chevron.right").font(.caption).foregroundStyle(.secondary)
            }.padding(14).background(ProductPalette.surface,in:RoundedRectangle(cornerRadius:14))
    }
    @ViewBuilder private func destination(_ page: ProductPage, from source: ProductTab) -> some View {
        Group {
            switch page {
            case .management,.network,.access,.sync,.download,.nvr:
                ProductMiniPage(id:page.rawValue,service:model.service,
                                connectionUnavailable:connectionUnavailable,
                                recordingSession:ProductRecordingSession(
                                    id:page.rawValue, flashNAS:ProductPalette.isFlashNAS,
                                    generation:model.account?.generation, offline:model.account?.offline != false,
                                    authenticationRequired:model.authenticationRequired, needsPasswordChange:model.needsPasswordChange))
            case .connect: connectChoices
            case .direct,.code,.nearby,.savedLogin,.scan:
                ProductConnectionPage(model:model, page:page, network:network, owner:model.connectionOwner,
                    showCurrent: { paths[tab] = []; connectionDetails = true })
                    .id(model.connectionOwner)
                    .toolbar {
                        if [.direct,.code,.savedLogin].contains(page) && !model.savedComputers.isEmpty && !(page == .savedLogin && model.hideSavedLogin) {
                            ToolbarItem(placement: .primaryAction) {
                                Button("product.saved_computers") {
                                    if let index = paths[tab]?.lastIndex(of: .connect) {
                                        paths[tab] = Array((paths[tab] ?? []).prefix(through: index))
                                    } else { go(.connect) }
                                }
                            }
                        }
                    }
            case .computers: computerList()
            case .licensing:
                if let account=model.account {ProductLicensePage(service:model.service,session:account.generation).id(account.generation)}
            case .serverUpdates:
                if let account=model.account {ProductServerUpdatePage(service:model.service,session:account.generation).id(account.generation)}
            case .tasks: ProductTaskPage(model:model).id(model.account?.generation)
            case .trash:
                if let entry=trashEntries[source] {
                    ProductTrashPage(model:model,entry:entry,showTasks:{go(.tasks)},exitUnavailable:{
                        paths[source]=[];favoriteOrigins[source]=nil;trashEntries[source]=nil;tab = .files
                    },
                        isPresented:{tab==source && trashEntries[source]?.id==entry.id && (paths[source] ?? []).contains(.trash)})
                        .id(entry.id)
                }
            case .favorites:
                if let origin=favoriteOrigins[source] {
                    ProductFavorites(model:model,origin:origin,
                        isPresented:{tab == source && favoriteOrigins[source]?.id==origin.id && (paths[source] ?? []).contains(.favorites)},showTrash:{
                            if favoriteOrigins[source]?.id==origin.id,origin.session==model.account?.generation,origin.offline==model.account?.offline {go(.trash,trashOrigin:origin)}
                        },directoryContent:{route,close in AnyView(presentedDirectory(route,close:close))}).id(origin.id)
                }
            case .backup: ProductBackupPage(host:host).id(model.account?.generation)
            case .search:
                ProductSearchPage(model:model,isPresented:{ tab == source && (paths[source] ?? []).contains(.search) },
                    directoryContent:{route,close in AnyView(presentedDirectory(route,close:close))})
            case .settings: settingsPage
            case .language: ProductLanguagePage(host: host)
            case .about: aboutPage
            case .help: helpPage
            case .feedback: feedbackPage
            case .devices: ProductStorageDevices(model:model,isPresented:{(paths[source] ?? []).contains(.devices)})
            case .storage: ProductAppStorage(platform:host.platform, model:model).id(model.account?.generation)
            case .unavailable: ProductEmpty(symbol:"info.circle",title:"product.unavailable",message:"product.capability_pending") { EmptyView() }
            }
        }.navigationTitle(LocalizedStringKey(page == .feedback ? (brandSupportTitle ?? "product.page.feedback") : model.connectionStep == "REGISTER" && [.direct,.code,.nearby,.savedLogin,.scan].contains(page) ? "ios.register_title" : (page == .savedLogin ? "product.login" : "product.page." + page.rawValue))).navigationBarTitleDisplayMode(.inline)
            .toolbar(page == .search || page == .trash || (page == .savedLogin && model.hideSavedLogin) ? .hidden : .visible,for:.navigationBar)
            .toolbar(page == .search && model.searchDirectoryJourneyIDs.isEmpty ? .hidden : .visible,for:.tabBar)
    }
    private func presentedDirectory(_ route:ProductSearchRoute,close:@escaping ()->Void)->some View {
        VStack(spacing:0) {
            header(.files,directoryBack:{
                guard model.navigationIsCurrent(model.navigationOwner),!model.busy else {return}
                if model.selectingFiles {model.endFileSelection()}
                else if fileDocuments {fileDocuments=false}
                else if model.path==route.path || model.path==model.scopedDirectoryRoot {close()}
                else {model.parent()}
            },returnToFavorites:route.favoriteDirectory ? close:nil)
            ProductFiles(model:model,storage:{go(.devices)})
        }.background(ProductPalette.page)
            .navigationBarBackButtonHidden().toolbar(.hidden,for:.navigationBar).toolbar(.visible,for:.tabBar)
    }
    private func switchToSavedAccount(_ saved: ClientAccount) {
        let source = model.account?.generation
        network {
            guard source == model.account?.generation, !model.busy, !model.removingLocalData,
                  model.savedAccounts.contains(where: { $0.productAccountKey == saved.productAccountKey }) else { return }
            // Do not animate the previous account out over the signed-out root.
            var transaction = Transaction()
            transaction.disablesAnimations = true
            withTransaction(transaction) {
                drawer = false
                go(.savedLogin)
                model.restoreAccount(saved)
            }
        }
    }
    private func selectPreviousComputer(_ saved: ClientAccount) {
        if model.ready && saved.productAccountKey == model.account?.productAccountKey {
            paths[tab] = []
        } else {
            switchToSavedAccount(saved)
        }
    }
    private var previousComputers: some View {
        let groups = Dictionary(grouping: model.savedAccounts, by: \.deviceID)
        let ids = model.savedComputers.map(\.deviceId)
        return VStack(alignment: .leading, spacing: 4) {
            if !ids.isEmpty || model.savedAccountsLoading || model.savedAccountsFailed {
                Text("product.saved_computers").font(.headline)
            }
            ForEach(ids, id: \.self) { id in
                if let accounts = groups[id], let first = accounts.first {
                    HStack(spacing: 4) {
                    Button {
                        if accounts.count == 1 { selectPreviousComputer(first) }
                        else { expandedSavedComputer = expandedSavedComputer == id ? nil : id }
                    } label: {
                        HStack {
                            Image(systemName: "desktopcomputer")
                            VStack(alignment: .leading) {
                                Text(computerName(first)).font(.body)
                                if accounts.count == 1 { Text(first.userName).font(.caption).foregroundStyle(.secondary) }
                            }
                            Spacer()
                            Image(systemName: expandedSavedComputer == id && accounts.count > 1 ? "chevron.down" : "chevron.right")
                                .font(.caption).foregroundStyle(.secondary)
                        }.frame(minHeight: 44).contentShape(Rectangle())
                    }.buttonStyle(.plain).disabled(model.busy)
                    if accounts.count == 1 { infoButton(target(first)) }
                    }
                    if accounts.count > 1 && expandedSavedComputer == id {
                        ForEach(accounts, id: \.productAccountKey) { account in
                            HStack {
                                Button { selectPreviousComputer(account) } label: {
                                    accountLabel(account).frame(maxWidth:.infinity,alignment:.leading)
                                }.padding(.leading, 30).frame(minHeight: 44).disabled(model.busy)
                                infoButton(target(account))
                            }
                        }
                    }
                } else if let computer = model.savedComputers.first(where: { $0.deviceId == id }) {
                    emptyComputer(computer)
                }
            }
            if model.savedAccountsLoading { ProgressView() }
            if model.savedAccountsFailed {
                Text("product.accounts_load_failed").foregroundStyle(.secondary)
                Button("product.retry") { Task { await model.loadSavedAccounts() } }.disabled(model.savedAccountsLoading)
            }
        }
    }
    private var connectChoices: some View {
        ScrollView {
            VStack(alignment:.leading,spacing:18) {
                previousComputers
                if !ProductPalette.isFlashNAS {
                    Text("product.connect_note").font(.subheadline).foregroundStyle(ProductPalette.muted).lineSpacing(3)
                }
                group(nil) {
                    row("product.scan","qrcode.viewfinder",note:"product.scan_note") {
                        go(.scan)
                    }
                    if ProductPalette.isFlashNAS {
                        row("product.connection_paste","link",note:"product.connection_paste_hint") {
                            model.pasteConnectionLink(decoded:openConnectionCard)
                        }.disabled(model.busy)
                    } else {
                        row("product.code","lock",note:"product.code_note") { go(.code) }
                    }
                    row("product.nearby","wifi",note:"product.nearby_note") { go(.nearby) }
                    row("product.direct","desktopcomputer",note:"product.direct_note") { go(.direct) }
                }
                if ProductPalette.isFlashNAS, ["error.invalid_qr", "error.connection_clipboard", "error.unsupported_qr"].contains(model.status) {
                    Text(LocalizedStringKey(model.status == "error.connection_clipboard" ? model.status : "product.connection_invalid"))
                        .font(.subheadline).foregroundStyle(.red)
                }
                Button("product.connection_help") { go(.help) }.frame(maxWidth:.infinity,minHeight:44).padding(.top,10)
            }.padding(18).frame(maxWidth:560)
        }.background(ProductPalette.page).task { await model.loadSavedAccounts() }
    }
    private var settingsPage: some View {
        ScrollView {
            VStack(alignment:.leading,spacing:ProductPalette.isFlashNAS ? 16 : 0) {
                group("product.permissions_privacy") {
                    row("product.photo_access","photo",note:ProductStrings.text("access.\(host.access.rawValue)",comment:"")) {photoSettings=true}
                    row("product.task_notifications","bell",note:ProductNoticeSettings.label(notificationStatus)) {
                        updatingNoticeSettings = true
                    }.disabled(updatingNoticeSettings)
                    if noticeSettingsFailed {
                        Text("product.operation_failed").font(.footnote).foregroundStyle(.red).padding(.horizontal)
                    }
                    row("product.network_access","lock",note:ProductStrings.text(consentAccepted ? "product.consent_accepted":"product.consent_local",comment:"")) {
                        if consentAccepted {revokeConsentConfirmation=true} else {consent=true}
                    }
                    if host.consentError {Text("product.consent_save_failed").foregroundStyle(.secondary)}
                }
                group(ProductPalette.isFlashNAS ? "product.appearance_language" : "product.appearance") {
                    Menu {
                        Picker("product.display_mode",selection:$appearance) {
                            Text("product.system").tag("system");Text("product.light").tag("light");Text("product.dark").tag("dark")
                        }
                    } label: {
                        rowLabel("product.display_mode", "sun.max", value:ProductStrings.text("product."+appearance))
                    }.buttonStyle(.plain)
                    if ProductPalette.isFlashNAS {
                        row("product.page.language", "globe",
                            value: host.selectedLanguage?.nativeName ?? ProductStrings.text("product.system")) { go(.language) }
                    }
                }
                group("product.about") {
                    let name = Bundle.main.object(forInfoDictionaryKey:"CFBundleDisplayName") as? String ?? ProcessInfo.processInfo.processName
                    Button { go(.about) } label: {
                        rowLabel("product.about_app", "info.circle", text:String(format:ProductStrings.text("product.about_app"),name))
                    }.buttonStyle(.plain)
                }
                if ProductPalette.isFlashNAS, consentAccepted, !model.browsingCache,
                   model.accountRole == .admin, let session = model.account?.generation {
                    ProductTestSettings(service:model.service, session:session, name:model.serverName)
                        .id(session)
                }
            }.padding(.horizontal,18).frame(maxWidth:640)
        }.task(id:scenePhase) {
            guard scenePhase == .active else { return }
            host.refreshAccess()
            let status = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
            if !Task.isCancelled { notificationStatus = status }
        }.task(id: updatingNoticeSettings) {
            guard updatingNoticeSettings else { return }
            defer { updatingNoticeSettings = false }
            let center = UNUserNotificationCenter.current()
            noticeSettingsFailed = false
            let status = await center.notificationSettings().authorizationStatus
            guard !Task.isCancelled else { return }
            if status == .notDetermined {
                do { _ = try await center.requestAuthorization(options: [.alert, .sound, .badge]) }
                catch { noticeSettingsFailed = true }
                notificationStatus = await center.notificationSettings().authorizationStatus
            } else if let url = URL(string: UIApplication.openNotificationSettingsURLString) {
                let opened = await UIApplication.shared.open(url)
                noticeSettingsFailed = !opened
            }
        }.sheet(isPresented:$photoSettings) {
            NavigationStack {Form {ProductPhotoAccessSection(host:host)}.navigationTitle("product.photo_access")
                .navigationBarTitleDisplayMode(.inline).toolbar {ToolbarItem(placement:.confirmationAction) {Button("action.done") {photoSettings=false}}}}
        }
    }
    private func tapOpeningIcon() {
        if openingGesture.tap(nowMillis:Int64(ProcessInfo.processInfo.systemUptime * 1_000)) {
            replayOpening = true
        }
    }
    private var aboutPage: some View {
        let name = Bundle.main.object(forInfoDictionaryKey:"CFBundleDisplayName") as? String ?? ProcessInfo.processInfo.processName
        let version = Bundle.main.object(forInfoDictionaryKey:"CFBundleShortVersionString") as? String ?? "—"
        let privacy = legalURL("privacyUrl")
        let terms = legalURL("termsUrl")
        return ScrollView {
            if ProductPalette.isFlashNAS {
                VStack(spacing: 0) {
                    if let icon = primaryAppIcon {
                        Image(uiImage: icon).resizable().scaledToFit().frame(width: 82, height: 82)
                            .clipShape(RoundedRectangle(cornerRadius: 19, style: .continuous))
                            .shadow(color: .black.opacity(0.10), radius: 5, y: 3)
                            .onTapGesture { tapOpeningIcon() }
                            .accessibilityLabel(Text(name))
                            .accessibilityAction(named:Text("product.replay_opening")) {
                                openingGesture.reset(); replayOpening = true
                            }
                            .padding(.bottom, 12)
                        Text(name).font(.title2.weight(.semibold)).foregroundStyle(ProductPalette.ink)
                    } else {
                        Text(name).font(.title2.weight(.semibold)).foregroundStyle(ProductPalette.ink)
                            .onTapGesture { tapOpeningIcon() }
                            .accessibilityAction(named:Text("product.replay_opening")) {
                                openingGesture.reset(); replayOpening = true
                            }
                    }
                    Text(version).font(.subheadline).foregroundStyle(ProductPalette.muted).padding(.top, 4)
                    BrandSignature().padding(.top, 8)
                    group(nil) {
                        if let privacy { legalDocumentLink("product.privacy", url: privacy, symbol: "lock") }
                        if privacy != nil && terms != nil { Divider().padding(.leading, 46) }
                        if let terms { legalDocumentLink("product.terms", url: terms, symbol: "doc.text") }
                    }.buttonStyle(.plain).padding(.top, 28)
                }.padding(.top, 36).padding(.horizontal, 18).frame(maxWidth: 520).padding(.bottom, 24)
            } else {
                VStack(alignment:.leading,spacing:12) {
                    Text(name).font(.title2).padding(.top,16)
                    Text(version).foregroundStyle(.secondary)
                    if let privacy { legalDocumentLink("product.privacy", url: privacy) }
                    if let terms { legalDocumentLink("product.terms", url: terms) }
                }.padding(.horizontal,18).frame(maxWidth:640)
            }
        }.background(ProductPalette.isFlashNAS ? ProductPalette.page : Color.clear)
        .onDisappear { openingGesture.reset() }
        .onChange(of:scenePhase) { phase in
            if phase != .active { openingGesture.reset() }
            if phase == .background { replayOpening = false }
        }
    }
    private var primaryAppIcon: UIImage? {
        guard let icons = Bundle.main.object(forInfoDictionaryKey: "CFBundleIcons") as? [String: Any],
              let primary = icons["CFBundlePrimaryIcon"] as? [String: Any],
              let files = primary["CFBundleIconFiles"] as? [String], let name = files.last else { return nil }
        return UIImage(named: name)
    }
    @ViewBuilder private func legalLabel(_ title: String, symbol: String?) -> some View {
        if let symbol {
            HStack(spacing: 12) {
                Image(systemName: symbol).foregroundStyle(ProductPalette.accent).frame(width: 22).accessibilityHidden(true)
                Text(LocalizedStringKey(title)).foregroundStyle(ProductPalette.ink).multilineTextAlignment(.leading)
                Spacer(minLength: 6)
                Image(systemName: "chevron.right").font(.caption).foregroundStyle(ProductPalette.muted).accessibilityHidden(true)
            }.font(.subheadline).padding(.horizontal, 12).padding(.vertical, 10).frame(minHeight: 48).contentShape(Rectangle())
        } else {
            Text(LocalizedStringKey(title))
        }
    }
    @ViewBuilder private func legalDocumentLink(_ title: String, url: URL, symbol: String? = nil) -> some View {
        if url.scheme == "bundled" {
            NavigationLink {
                let brand = Bundle.main.object(forInfoDictionaryKey:"MobileClientBrand") as? [String:Any]
                let texts = brand?["legalTexts"] as? [String:[String:String]] ?? [:]
                let language = ProductStrings.text("product.mini_locale", comment: "")
                let reading = host.runtime.legalReading(language: language, document: url.lastPathComponent)
                let selected = reading?.language ?? (texts[language] == nil ? "en" : language)
                let text = reading?.text ?? texts[selected]?[url.lastPathComponent]
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        if ProductPalette.isFlashNAS, language != "en", selected == "en", text != nil {
                            Text("product.legal_english")
                        }
                        Text(verbatim: text ?? ProductStrings.text("product.legal_unavailable"))
                            .textSelection(.enabled)
                    }.frame(maxWidth:.infinity,alignment:.leading).padding()
                }
                    .navigationTitle(LocalizedStringKey(title)).navigationBarTitleDisplayMode(.inline).toolbar(.visible, for:.navigationBar)
            } label: { legalLabel(title, symbol: symbol) }
        } else { Link(destination: url) { legalLabel(title, symbol: symbol) } }
    }
    private func legalURL(_ key:String) -> URL? {
        let brand = Bundle.main.object(forInfoDictionaryKey:"MobileClientBrand") as? [String:Any]
        return ((brand?["legal"] as? [String:Any])?[key] as? String).flatMap(URL.init(string:))
    }
    private func openGuide(_ url: URL) {
        openSystemURL(url) { accepted in
            if !accepted { guideOpenFailed = true }
        }
    }
    private var userGuideURL: URL? {
        let brand = Bundle.main.object(forInfoDictionaryKey:"MobileClientBrand") as? [String:Any]
        return ProductGuideLink.resolve(brand: brand, language: ProductStrings.text("product.mini_locale"))
    }
    private var helpPage: some View {
        ScrollView { VStack(alignment:.leading,spacing:18) {
            Label("product.help_computer",systemImage:"desktopcomputer").font(.headline)
            Text("product.help_computer_note")
            Label("product.help_connection",systemImage:"wifi").font(.headline)
            Text("product.help_connection_note")
            Label("product.help_login",systemImage:"person.crop.circle").font(.headline)
            Text("product.help_login_note")
        }.padding(22).frame(maxWidth:560) }
    }
    private var feedbackPage: some View {
        ProductFeedbackView(service: model.service, session: model.account?.generation, export: { host.exportLogs() })
            .id(model.account?.generation)
    }
    private func target(_ account: ClientAccount) -> ProductComputerTarget {
        ProductComputerTarget(deviceID: account.deviceID, name: computerName(account), account: account)
    }
    private func infoButton(_ target: ProductComputerTarget, reauthenticating: Bool = false) -> some View {
        let current = target.account.map(model.isCurrent) == true
        return Button {
            if reauthenticating { reauthDetail = target } else { computerDetail = target }
        } label: { Image(systemName:"info.circle").frame(width:44,height:48) }
            .buttonStyle(.plain).disabled(model.removingLocalData)
            .accessibilityLabel(Text("product.computer_info") + Text(" · " + target.name)
                + Text(target.account.map { " · " + accountTitle($0.userName, model.accountNumber($0), spoken: true) } ?? "")
                + Text(verbatim:current ? ", " + ProductStrings.text("mobile_current_label") : ""))
    }
    private func accountLabel(_ account:ClientAccount) -> some View {
        let number = model.accountNumber(account)
        return Text(verbatim: accountTitle(account.userName, number))
            .accessibilityLabel(Text(verbatim: accountTitle(account.userName, number, spoken: true)))
    }
    private func emptyComputer(_ computer: IosSavedComputer, reauthenticating: Bool = false) -> some View {
        let target = ProductComputerTarget(deviceID:computer.deviceId, name:computer.name, account:nil)
        return HStack {
            Image(systemName:"desktopcomputer")
            Text(verbatim:computer.name).lineLimit(2)
            Spacer()
            infoButton(target, reauthenticating:reauthenticating)
        }.padding(.leading,12)
    }
    private var matchingEmptyComputers:[IosSavedComputer] {
        let occupied = Set(model.savedAccounts.map(\.deviceID))
        let query = computerQuery.trimmingCharacters(in:.whitespacesAndNewlines)
        return model.savedComputers.filter { !occupied.contains($0.deviceId) &&
            (query.isEmpty || $0.name.localizedCaseInsensitiveContains(query)) }
    }
    private var drawerAccounts:[ClientAccount] {
        var seen=Set<ProductAccountKey>()
        return model.savedAccounts.filter {seen.insert($0.productAccountKey).inserted}
    }
    private var matchingAccounts:[ClientAccount] {
        let query=computerQuery.trimmingCharacters(in:.whitespacesAndNewlines)
        return drawerAccounts.filter { saved in
            let tag=model.accountNumber(saved).map {"#" + $0} ?? ""
            return query.isEmpty || [saved.userName,saved.displayName,computerName(saved),tag]
                .contains { $0.localizedCaseInsensitiveContains(query) }
        }
    }
    private func computerName(_ account:ClientAccount)->String {
        if let computer = model.savedComputers.first(where: { $0.deviceId == account.deviceID }) {
            return computer.name
        }
        let name = account.serverName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return name.isEmpty ? account.deviceID : name
    }
    private func computerList(reauthenticating: Bool = false) -> some View {
        VStack(spacing:8) {
            HStack(spacing:8) {
                Image(systemName:"magnifyingglass").foregroundStyle(.secondary)
                TextField("product.search_computers",text:$computerQuery)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                    .accessibilityIdentifier("computer-search")
            }.padding(.horizontal,12).frame(minHeight:48)
                .background(Color(UIColor.secondarySystemBackground),in:RoundedRectangle(cornerRadius:10))
                .overlay(RoundedRectangle(cornerRadius:10).stroke(Color(UIColor.separator),lineWidth:0.5))
                .padding(.horizontal,16)
            ScrollView {
                LazyVStack(alignment:.leading,spacing:4) {
            if model.savedAccountsLoading {ProgressView()}
            if !model.savedAccountsLoading && !model.savedAccountsLoaded && !model.savedAccountsFailed {
                Button("product.retry") {Task {await model.loadSavedAccounts()}}
            }
            if model.savedAccountsFailed {
                Text("product.accounts_load_failed").foregroundStyle(.red)
                Button("product.retry") {Task {await model.loadSavedAccounts()}}.disabled(model.savedAccountsLoading)
            }
            if model.savedAccountsLoaded && !model.savedAccountsLoading && !model.savedAccountsFailed && model.savedComputers.isEmpty && model.account == nil {
                Text("product.accounts_empty").foregroundStyle(.secondary)
            }
            if !computerQuery.isEmpty && model.savedAccountsLoaded && matchingAccounts.isEmpty && matchingEmptyComputers.isEmpty {
                Text("product.accounts_no_match")
                Button("product.clear_search") {computerQuery=""}
            }
            ForEach(matchingEmptyComputers, id: \.deviceId) { emptyComputer($0, reauthenticating:reauthenticating) }
            ForEach(matchingAccounts, id: \.productAccountKey) { saved in
                HStack(spacing:6) {
                    Button {
                        if reauthenticating {
                            choosingReauthComputer=false
                            if saved.productAccountKey != model.account?.productAccountKey {switchToSavedAccount(saved)}
                        } else if saved.productAccountKey == model.account?.productAccountKey {drawer=false}
                        else {switchToSavedAccount(saved)}
                    } label: {
                        HStack(spacing:10) {
                            Image(systemName:"desktopcomputer").frame(width:24)
                            VStack(alignment:.leading,spacing:3) {
                                if let computer = model.savedComputers.first(where: { $0.deviceId == saved.deviceID }),
                                   let service = computer.serviceName, let device = computer.deviceName,
                                   service != device {
                                    // The hidden label supplies one line of Dynamic Type height.
                                    Text(verbatim:service).lineLimit(1).font(.subheadline.weight(.medium))
                                        .frame(maxWidth:.infinity, alignment:.leading).hidden()
                                        .overlay {
                                            GeometryReader { size in
                                                HStack(spacing:0) {
                                                    Text(verbatim:service).font(.subheadline.weight(.medium))
                                                        .frame(maxWidth:size.size.width * 0.65, alignment:.leading)
                                                        .fixedSize(horizontal:true,vertical:false)
                                                    Text(verbatim:"（" + device + "）").font(.caption).foregroundStyle(.secondary)
                                                }.lineLimit(1).frame(height:size.size.height)
                                            }
                                        }
                                } else {
                                    Text(verbatim:computerName(saved)).lineLimit(1).font(.subheadline.weight(.medium))
                                }
                                if drawerAccounts.filter({$0.deviceID==saved.deviceID}).count > 1 {
                                    let number = model.accountNumber(saved)
                                    let nickname=saved.displayName.trimmingCharacters(in:.whitespacesAndNewlines)
                                    let prefix = nickname.isEmpty || nickname == saved.userName ? "" : nickname + " · "
                                    HStack(alignment:.firstTextBaseline,spacing:4) {
                                        Text(verbatim:prefix + saved.userName).lineLimit(2)
                                        if let number {
                                            Text(verbatim:"#"+number).layoutPriority(1).fixedSize(horizontal:false,vertical:true)
                                        }
                                    }.font(.caption).foregroundStyle(.secondary)
                                }
                                if model.isCurrent(saved) {
                                    Text("mobile_current_label").font(.caption.weight(.medium))
                                        .foregroundStyle(ProductPalette.accent)
                                        .fixedSize(horizontal:false,vertical:true)
                                }
                            }.padding(.vertical,4)
                            Spacer(minLength:0)
                        }.padding(.leading,12).frame(minHeight:48).contentShape(Rectangle())
                    }.buttonStyle(.plain).disabled(model.busy)
                        .accessibilityLabel(Text(verbatim:computerName(saved) + ", " +
                            accountTitle(saved.userName,model.accountNumber(saved),spoken:true) +
                            (model.isCurrent(saved) ? ", " + ProductStrings.text("mobile_current_label") : "")))
                        .accessibilityAddTraits(model.isCurrent(saved) ? .isSelected:[])
                    infoButton(target(saved), reauthenticating:reauthenticating)
                }.background(model.isCurrent(saved) ? ProductPalette.accent.opacity(0.08):Color.clear,in:RoundedRectangle(cornerRadius:10))
            }
            if !drawer && !reauthenticating {
                Button {go(.connect)} label:{Label("product.add_computer",systemImage:"plus")}
            }
            if !reauthenticating && connectionUnavailable && model.account?.offline == false {
                Button("account.open_offline") {model.openOffline();drawer=false}
            }
                }.padding(.horizontal,16).padding(.vertical,4)
            }.refreshable {await model.loadSavedAccounts()}
                .scrollDismissesKeyboard(.interactively)
        }.task { await model.loadSavedAccounts() }
    }
    private func drawerAction(_ title: LocalizedStringKey, icon: String, action: @escaping () -> Void) -> some View {
        Button(action:action) {
            HStack(spacing:12) {
                Image(systemName:icon).font(.system(size:19)).frame(width:24,height:24)
                Text(title).fixedSize(horizontal:false,vertical:true)
            }
            .padding(.horizontal,16)
            .frame(maxWidth:.infinity,minHeight:56,alignment:.leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
    private var computerDrawerActions: some View {
        VStack(spacing:0) {
            drawerAction("product.add_computer",icon:"plus") { drawer=false; go(.connect) }
            if let url = userGuideURL {
                drawerAction("product.help",icon:"doc.text") { drawer=false; openGuide(url) }
            }
            if model.account != nil {
                Button(role:.destructive,action:requestLogout) {
                    Text("product.logout").multilineTextAlignment(.center)
                        .fixedSize(horizontal:false,vertical:true).padding(.horizontal,16)
                        .frame(maxWidth:.infinity,minHeight:48).contentShape(Rectangle())
                }
                .buttonStyle(.plain).foregroundStyle(.red).disabled(model.busy)
            }
        }.font(.subheadline.weight(.medium))
    }
    private var computerDrawer: some View {
        GeometryReader { geometry in
            ZStack(alignment:.leading) {
                Color.black.opacity(0.3).ignoresSafeArea().onTapGesture { withAnimation { drawer = false } }
                VStack(alignment:.leading, spacing: 0) {
                    HStack { Text("product.computers").font(.title2.weight(.semibold)); Spacer(); icon("xmark","action.close") { drawer = false } }.padding(.horizontal,16)
                    computerList()
                    computerDrawerActions
                }.frame(width:min(360,max(0,geometry.size.width - 32))).frame(maxHeight:.infinity)
                    .background(ProductPalette.page).transition(.move(edge:.leading))
            }
        }
    }
    private func computerSheet(_ target: ProductComputerTarget) -> some View {
        let selected = target.account
        let current = selected.map(model.isCurrent) == true
        return NavigationStack {
            List {
                ProductRightValueRow(title:"product.name",value:target.name)
                ProductRightValueRow(title:"product.device_id",value:target.deviceID)
                if let selected {
                    ProductAccountValue(name:selected.userName, number:model.accountNumber(selected), current:current,
                        multiple:model.savedAccounts.contains { $0.deviceID == target.deviceID && $0.userID != selected.userID })
                }
                if current {
                ProductConnectionSummary(discovery:discovery,offline:connectionUnavailable,route:model.activeConnection,compact:true)
                LabeledContent("product.server_version",value:model.serverVersion.isEmpty ? "—" : model.serverVersion)
                if let account=model.account, !account.offline {
                    NavigationLink {ProductServerUpdatePage(service:model.service,session:account.generation)} label: {Label("product.server_updates",systemImage:"arrow.triangle.2.circlepath")}
                }
                LabeledContent("product.unfinished_transfers",value:String(model.downloads.filter{taskStateMatches($0.state,filter:"active")}.count))
                NavigationLink { connectionContent } label: { Label("product.connection_details",systemImage:"network") }
                }
                Section {
                    if let selected {
                        removalLink(target, userID: selected.userID)
                    }
                    removalLink(target, userID: nil)
                }.disabled(model.busy || model.removingLocalData)
            }.navigationTitle("product.computer_info").navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement:.confirmationAction) {
                    Button("action.done") { computerDetail = nil; reauthDetail = nil }
                }}
        }.presentationDetents([.medium,.large]).interactiveDismissDisabled(model.removingLocalData)
            .task { await model.loadSavedAccounts() }
    }
    private func removalLink(_ target:ProductComputerTarget, userID:String?) -> some View {
        NavigationLink {
            ProductLocalRemoval(model:model, target:target, userID:userID)
        } label: {
            Text(ProductStrings.text(userID == nil ? "mobile_forget_device" : "mobile_remove_local_account"))
                .foregroundStyle(.red)
        }
    }
    private var connectionContent: some View {
        List {
            ProductConnectionSummary(discovery:discovery,offline:connectionUnavailable,route:model.activeConnection)
            if !connectionUnavailable, let address = model.activeConnection?.displayAddress, !address.isEmpty {
                ProductRightValueRow(title:"product.current_address", value:address)
            }
            if let account = model.account {
                NavigationLink {
                    ProductNasAddresses(service: model.service, discovery: discovery, session: account.generation).id(account.generation)
                } label: { Label("product.view_saved_addresses", systemImage: "network") }
                NavigationLink {
                    ProductConnectionShare(service: model.service, session: account.generation, detent: $connectionDetent).id(account.generation)
                } label: { Label("product.share_connection", systemImage: "square.and.arrow.up") }
            }
            if let account = model.account {
                ProductP2pSection(service: model.service, session: account.generation).id(account.generation)
            }

            if connectionUnavailable {
                LabeledContent("product.connection_status") { Text("product.connection_unavailable") }
                NavigationLink { helpPage.navigationTitle("product.connection_help") } label: { Text("product.connection_help") }
            }
        }.navigationTitle("product.connection_details").navigationBarTitleDisplayMode(.inline)
            .task {discovery.refreshWifiName(); await model.service.refreshConnection()}
            .onReceive(NotificationCenter.default.publisher(for:UIApplication.didBecomeActiveNotification)) {_ in
                discovery.refreshWifiName(); Task {await model.service.refreshConnection()}
            }
    }
    private var connectionSheet: some View {
        NavigationStack {
            connectionContent.toolbar { ToolbarItem(placement:.confirmationAction) { Button("action.done") {connectionDetails=false} } }
        }.presentationDetents([.medium, .large, connectionDetent], selection: $connectionDetent)
            .tint(ProductPalette.accent)
    }
    @ViewBuilder private var consentDocuments: some View {
        if let url = legalURL("termsUrl") { legalDocumentLink("product.terms", url: url) }
        if let url = legalURL("privacyUrl") { legalDocumentLink("product.privacy", url: url) }
    }
    private var consentSheet: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(LocalizedStringKey(host.runtime.legalUpdated() ? "product.legal_updated_title" : "product.consent_title"))
                            .font(.title2.weight(.semibold)).accessibilityAddTraits(.isHeader)
                        Text(host.runtime.legalVersion()).font(.caption).foregroundStyle(ProductPalette.muted)
                    }
                    Text("product.consent_note").font(.subheadline).foregroundStyle(ProductPalette.muted)
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 22) { consentDocuments }.fixedSize(horizontal: true, vertical: false)
                        VStack(alignment: .leading, spacing: 4) { consentDocuments }
                    }
                    .buttonStyle(ConsentLinkStyle())
                    Button("product.agree") {
                        Task {
                            if await host.saveConsent(accept: true), consent, host.consentAccepted {
                                let action = pendingAction; pendingAction = nil; consent = false; action?()
                            }
                        }
                    }.buttonStyle(ProductPrimaryStyle()).disabled(host.consentSaving || !host.state.legalReady)
                    if host.consentSaving { ProgressView() }
                    if host.consentError { Text("product.consent_save_failed").font(.footnote).foregroundStyle(.secondary) }
                    if !host.state.legalReady { Text("product.legal_unavailable").font(.footnote).foregroundStyle(.secondary) }
                    Button {
                        pendingAction = nil
                        pendingURL = nil
                        Task { if await host.saveConsent(accept: false) { consent = false } }
                    } label: {
                        Text("product.decline").frame(maxWidth: .infinity, minHeight: 44).contentShape(Rectangle())
                    }.disabled(host.consentSaving)
                }
                .lineLimit(nil)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 24).padding(.top, 28).padding(.bottom, 16)
            }
            .background(ProductPalette.page.ignoresSafeArea())
        }
        .tint(ProductPalette.accent)
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .interactiveDismissDisabled(host.consentSaving)
    }
    private struct ConsentLinkStyle: ButtonStyle {
        func makeBody(configuration: Configuration) -> some View {
            configuration.label.foregroundStyle(ProductPalette.accent)
                .multilineTextAlignment(.leading).frame(minHeight: 44).contentShape(Rectangle())
                .opacity(configuration.isPressed ? 0.7 : 1)
        }
    }
    private func group<Content:View>(_ title:String?,@ViewBuilder content:()->Content) -> some View {
        productSettingsGroup(title,content:content)
    }
    private func row(_ title:String,_ symbol:String,note:String? = nil,value:String? = nil,action:@escaping ()->Void) -> some View {
        Button(action:action) { rowLabel(title,symbol,note:note,value:value) }.buttonStyle(.plain)
    }
    private func rowLabel(_ title:String,_ symbol:String,note:String? = nil,value:String? = nil,text:String? = nil) -> some View {
        HStack(spacing:12) {
            if ProductPalette.isFlashNAS && title == "product.scan" {
                Image(systemName:symbol).font(.title3).foregroundStyle(ProductPalette.actionInk)
                    .frame(width:36,height:36).background(ProductPalette.action,in:RoundedRectangle(cornerRadius:10))
            } else {
                Image(systemName:symbol).foregroundStyle(ProductPalette.isFlashNAS ? ProductPalette.accent : Color.primary)
                    .frame(width:note != nil && ProductPalette.isFlashNAS ? 36 : 22)
            }
            VStack(alignment:.leading,spacing:3) {
                (text.map { Text(verbatim:$0) } ?? Text(LocalizedStringKey(title))).fixedSize(horizontal:false,vertical:true).foregroundStyle(ProductPalette.ink)
                if let note { Text(LocalizedStringKey(note)).font(.footnote).foregroundStyle(ProductPalette.muted) }
            }
            Spacer(minLength:6); if let value {Text(verbatim:value).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal:false,vertical:true).multilineTextAlignment(.trailing)}; Image(systemName:"chevron.right").font(.caption).foregroundStyle(.secondary)
        }.font(.subheadline).foregroundStyle(.primary).padding(.horizontal,12).padding(.vertical,10).frame(minHeight:48).contentShape(Rectangle()).overlay(alignment:.bottom) { Rectangle().fill(Color(UIColor.separator)).frame(height:0.5).padding(.leading,46) }
    }
}

func productSettingsGroup<Content:View>(_ title:String?,@ViewBuilder content:()->Content) -> some View {
    VStack(alignment:.leading,spacing:6) {
        if let title { Text(LocalizedStringKey(title)).font(.footnote.weight(.medium)).foregroundStyle(ProductPalette.muted).padding(.horizontal,10) }
        VStack(spacing:0,content:content).background(ProductPalette.surface,in:RoundedRectangle(cornerRadius:12))
    }
}

private struct ProductBackupSummary<Content: View>: View {
    @ObservedObject var model: RemoteTestModel
    let session: UUID
    let content: (String) -> Content
    @Environment(\.scenePhase) private var phase
    @State private var automatic: Bool?
    @State private var headline: String?

    var body: some View {
        let key = BackupIndicator.key(headline: headline, automatic: automatic)
        content(key.map { ProductStrings.text($0) } ?? "—")
            .task(id: phase) {
                guard phase == .active else { return }
                let enabled = try? await model.service.localBackupAutomatic(session:session)
                guard !Task.isCancelled, model.account?.generation == session, model.service.account?.generation == session else { return }
                automatic = enabled
                // Observe the existing worker only. Opening Mine must never start a backup or initialize its location.
                while !Task.isCancelled, model.account?.generation == session, model.service.account?.generation == session {
                    headline = model.service.backupHeadline
                    do { try await Task.sleep(for:.seconds(1)) } catch { return }
                }
            }
    }
}

private struct ProductLanguagePage: View {
    @ObservedObject var host: HostModel
    @Environment(\.dismiss) private var dismiss
    @State private var saving = false
    @State private var failed = false
    @State private var saveTask: Task<Void, Never>?

    var body: some View {
        ScrollView {
            VStack(spacing: 12) {
                if failed { Text("error.storage_write_failed").foregroundStyle(.red) }
                choice(ProductStrings.text("product.system"), tag: nil, detail: host.systemLanguageName)
                    .background(ProductPalette.surface, in: RoundedRectangle(cornerRadius: 12))
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                VStack(spacing: 0) {
                    ForEach(AppLanguages.shared.options, id: \.tag) { option in
                        choice(option.nativeName, tag: option.tag)
                    }
                }
                .background(ProductPalette.surface)
                .clipShape(RoundedRectangle(cornerRadius: 12))
            }
            .frame(maxWidth: 640)
            .padding(.horizontal, 16).padding(.vertical, 12)
        }
        .background(ProductPalette.page)
        .onDisappear { saveTask?.cancel() }
    }

    private func choice(_ name: String, tag: String?, detail: String? = nil) -> some View {
        let checked = host.selectedLanguage?.tag == tag
        return Button {
            guard !saving else { return }
            saving = true
            failed = false
            saveTask = Task { @MainActor in
                defer { saving = false }
                guard !Task.isCancelled else { return }
                let saved = await host.selectLanguage(tag)
                guard !Task.isCancelled else { return }
                if saved { dismiss() } else { failed = true }
            }
        } label: {
            HStack(spacing: 8) {
                Text(verbatim: name).fontWeight(checked ? .medium : .regular)
                Spacer(minLength: 0)
                if let detail { Text(verbatim: detail).font(.footnote).foregroundStyle(ProductPalette.muted) }
                Image(systemName: "checkmark").frame(width: 22).opacity(checked ? 1 : 0).accessibilityHidden(true)
            }
            .multilineTextAlignment(.leading).font(.subheadline)
            .foregroundStyle(checked ? ProductPalette.accent : ProductPalette.ink)
            .padding(.horizontal, 12).padding(.vertical, 9)
            .frame(minHeight: 48).contentShape(Rectangle())
            .background(checked ? ProductPalette.accent.opacity(0.10) : Color.clear)
        }
        .buttonStyle(.plain)
        .disabled(saving)
        .accessibilityAddTraits(checked ? .isSelected : [])
    }
}

struct ProductPrimaryStyle: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration:Configuration) -> some View {
        configuration.label.font(.subheadline.weight(.semibold)).foregroundStyle(ProductPalette.actionInk).padding(.horizontal,18).padding(.vertical,13)
            .frame(maxWidth:.infinity,minHeight:46).background(ProductPalette.action,in:RoundedRectangle(cornerRadius:10))
            .opacity(!enabled ? 0.4 : configuration.isPressed ? 0.72 : 1)
    }
}
struct ProductEmpty<Actions:View>: View {
    let symbol:String; let title:String?; let message:String
    var welcome = false
    @ViewBuilder let actions:()->Actions
    var body:some View {
        GeometryReader { geometry in
            ScrollView {
                VStack(spacing:18) {
                    if welcome && ProductPalette.isFlashNAS, let artwork = UIImage(named: "BrandWelcome.webp") {
                        Image(uiImage: artwork).resizable().scaledToFit().frame(maxWidth: 300).accessibilityHidden(true)
                    } else {
                        Image(systemName:symbol).font(.system(size:32)).foregroundStyle(ProductPalette.accent).frame(width:100,height:100).background(ProductPalette.isFlashNAS ? ProductPalette.selection : ProductPalette.surface,in:RoundedRectangle(cornerRadius:28))
                    }
                    if let title { Text(LocalizedStringKey(title)).font(.headline) }
                    Text(LocalizedStringKey(message)).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    ViewThatFits(in: .horizontal) {
                        actions().fixedSize(horizontal: true, vertical: false)
                        actions().fixedSize(horizontal: false, vertical: true)
                    }
                }.frame(maxWidth:440).padding(.horizontal,24).padding(.top,max(28,geometry.size.height * 0.08)).frame(maxWidth:.infinity)
            }
        }
    }
}

// A horizontal pan selects the range between its first and current cells.
// The scroll view keeps vertical pans, and the cells retain their native tap actions.
private var selectedGridBadge: some View {
    Image(systemName: "checkmark.circle.fill").font(.title3.bold())
        .symbolRenderingMode(.palette).foregroundStyle(ProductPalette.actionInk, ProductPalette.action)
        .padding(5).allowsHitTesting(false).accessibilityHidden(true)
}

private struct GridCellBounds: PreferenceKey {
    static let defaultValue: [String: Anchor<CGRect>] = [:]
    static func reduce(value: inout [String: Anchor<CGRect>], nextValue: () -> [String: Anchor<CGRect>]) {
        value.merge(nextValue(), uniquingKeysWith: { _, latest in latest })
    }
}

private extension View {
    func selectionCell(_ id: String, enabled: Bool) -> some View {
        anchorPreference(key: GridCellBounds.self, value: .bounds) { enabled ? [id: $0] : [:] }
    }

    func rangeSelection(enabled: Bool, order: @autoclosure @escaping () -> [String],
                        selected: @autoclosure @escaping () -> Set<String>,
                        update: @escaping (Set<String>) -> Void) -> some View {
        overlayPreferenceValue(GridCellBounds.self) { cells in
            if enabled {
                GeometryReader { proxy in
                    GridRangePan(frames: cells.mapValues { proxy[$0] }, order: order(), selected: selected(), update: update)
                        .allowsHitTesting(false).accessibilityHidden(true)
                }
            }
        }
    }
}

private struct GridRangePan: UIViewRepresentable {
    let frames: [String: CGRect]
    let order: [String]
    let selected: Set<String>
    let update: (Set<String>) -> Void

    func makeUIView(context: Context) -> Marker { Marker() }
    func updateUIView(_ view: Marker, context: Context) {
        if let previous = view.grid, previous.order != order { view.resetRange() }
        view.grid = self
    }
    static func dismantleUIView(_ view: Marker, coordinator: Void) { view.detach() }

    final class Marker: UIView, UIGestureRecognizerDelegate {
        var grid: GridRangePan?
        private weak var scroll: UIScrollView?
        private var anchor: String?
        private var initial: Set<String> = []
        private var last: String?
        private lazy var pan: UIPanGestureRecognizer = {
            let value = UIPanGestureRecognizer(target: self, action: #selector(moved))
            value.maximumNumberOfTouches = 1
            value.delegate = self
            return value
        }()
        override func didMoveToWindow() {
            super.didMoveToWindow()
            detach()
            guard window != nil else { return }
            var parent = superview
            while let view = parent {
                if let container = view as? UIScrollView {
                    scroll = container
                    container.addGestureRecognizer(pan)
                    container.panGestureRecognizer.require(toFail: pan)
                    return
                }
                parent = view.superview
            }
        }
        func detach() {
            scroll?.removeGestureRecognizer(pan)
            scroll = nil
            resetRange()
        }
        func resetRange() { anchor = nil; last = nil; initial.removeAll() }
        private func cell(at point: CGPoint) -> String? {
            grid?.frames.first(where: { $0.value.contains(point) })?.key
        }
        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            resetRange()
            guard let id = cell(at: touch.location(in: self)), let grid else { return false }
            anchor = id
            initial = grid.selected
            return true
        }
        override func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
            guard gestureRecognizer === pan, anchor != nil else { return false }
            let delta = pan.translation(in: self)
            return abs(delta.x) > abs(delta.y)
        }
        @objc private func moved() {
            defer { if [.ended, .cancelled, .failed].contains(pan.state) { resetRange() } }
            guard [.began, .changed, .ended].contains(pan.state), let grid, let anchor,
                  let id = cell(at: pan.location(in: self)), id != last,
                  let start = grid.order.firstIndex(of: anchor), let end = grid.order.firstIndex(of: id)
            else { return }
            last = id
            let range = grid.order[min(start, end)...max(start, end)]
            grid.update(initial.contains(anchor) ? initial.subtracting(range) : initial.union(range))
        }
    }
}

private struct ProductFileControls:View {
    @ObservedObject var model:RemoteTestModel
    let missingRoot:Bool

    var body:some View {
        ViewThatFits(in:.horizontal) {
            HStack(spacing:6) {
                if model.isFileSpaceRoot || missingRoot {categories.fixedSize(horizontal:true,vertical:false)}
                if !missingRoot {sortButton.fixedSize(horizontal:true,vertical:false)}
                Spacer(minLength:0)
                if !missingRoot {layoutButton}
            }
            VStack(alignment:.leading,spacing:0) {
                if model.isFileSpaceRoot || missingRoot {categories}
                if !missingRoot {HStack(spacing:6) {sortButton;Spacer(minLength:0);layoutButton}}
            }
        }
        .font(.caption)
        .padding(.horizontal,12)
    }
    private var categories:some View {
        HStack(spacing:0) {
            category(false,"product.all")
            category(true,"product.documents")
        }.background(ProductPalette.surface,in:Capsule())
            .accessibilityElement(children:.contain).accessibilityLabel(Text("product.file_category"))
            .disabled(model.busy)
    }
    private func category(_ documents:Bool,_ title:LocalizedStringKey)->some View {
        let selected=model.fileDocuments == documents
        return Button {model.fileDocuments=documents} label: {
            Text(title).fixedSize(horizontal:false,vertical:true).padding(.horizontal,9).padding(.vertical,6)
                .background(selected ? ProductPalette.selection : .clear,in:Capsule())
                .frame(minWidth:44,minHeight:44).contentShape(Rectangle())
        }.foregroundStyle(selected ? ProductPalette.accent : Color.secondary)
            .accessibilityAddTraits(selected ? .isSelected : [])
    }
    private var sortButton:some View {
        Menu {
            Picker("product.sort",selection:Binding(get:{model.fileOptions.sort},set:{value in
                var options=model.fileOptions;options.sort=value;model.setFileOptions(options)
            })) {
                Text("product.name").tag(RemoteDirectorySort.name)
                Text("product.modified").tag(RemoteDirectorySort.modifiedAt)
                Text("product.size").tag(RemoteDirectorySort.size)
                Text("product.file_type").tag(RemoteDirectorySort.fileExtension)
            }.pickerStyle(.inline)
            Toggle("product.descending",isOn:Binding(get:{model.fileOptions.descending},set:{value in
                var options=model.fileOptions;options.descending=value;model.setFileOptions(options)
            }))
            Toggle("product.folders_first",isOn:Binding(get:{model.fileOptions.foldersFirst},set:{value in
                var options=model.fileOptions;options.foldersFirst=value;model.setFileOptions(options)
            }))
        } label: {
            Label("product.sort",systemImage:"line.3.horizontal.decrease").labelStyle(.titleAndIcon)
                .fixedSize(horizontal:false,vertical:true).frame(minWidth:44,minHeight:44).contentShape(Rectangle())
        }.menuOrder(.fixed).disabled(model.busy)
            .accessibilityLabel(Text("product.sort") + Text(" · ") + Text(LocalizedStringKey(sortLabel)) +
                Text(" · ") + Text(LocalizedStringKey(model.fileOptions.descending ? "product.descending" : "product.ascending")))
    }
    private var sortLabel:String {
        switch model.fileOptions.sort {
        case .name:"product.name"
        case .modifiedAt:"product.modified"
        case .size:"product.size"
        case .fileExtension:"product.file_type"
        }
    }
    private var layoutButton:some View {
        Button {model.fileLayout = model.fileLayout == .list ? .grid : .list} label: {
            Image(systemName:model.fileLayout == .grid ? "list.bullet":"square.grid.2x2")
                .font(.body).frame(width:44,height:44).contentShape(Rectangle())
        }.accessibilityLabel(Text("product.view_mode"))
    }
}

/// Use the live native offset on iOS 16 as well. Only the visible category owns a list and pagination.
@MainActor private final class FileViewportMemory:ObservableObject {
    private var history=FileViewportHistory()
    private weak var scroll:UIScrollView?
    private var active:FileViewportKey?

    func leave() {
        if let active,let scroll {
            history.save(active,y:scroll.contentOffset.y+scroll.adjustedContentInset.top)
        }
        active=nil
        scroll=nil
    }

    func attach(_ view:UIScrollView,key:FileViewportKey) {
        guard view !== scroll || key != active else {return}
        scroll=view
        active=key
        DispatchQueue.main.async { [weak self,weak view] in
            guard let self,let view,view===self.scroll,key==self.active,view.window != nil,
                  !view.isTracking,!view.isDragging,!view.isDecelerating else {return}
            view.layoutIfNeeded()
            let inset=view.adjustedContentInset
            let limit=view.contentSize.height+inset.top+inset.bottom-view.bounds.height
            let y=self.history.position(key,maximum:limit)
            if y > 0 {view.setContentOffset(CGPoint(x:view.contentOffset.x,y:y-inset.top),animated:false)}
        }
    }
}

private struct FileViewportProbe:UIViewRepresentable {
    let memory:FileViewportMemory
    let key:FileViewportKey
    func makeUIView(context:Context)->Probe {Probe()}
    func updateUIView(_ view:Probe,context:Context) {
        view.memory=memory;view.key=key;view.attach()
    }
    final class Probe:UIView {
        weak var memory:FileViewportMemory?
        var key:FileViewportKey?
        override func didMoveToWindow() {super.didMoveToWindow();attach()}
        func attach() {
            guard let key,window != nil else {return}
            var parent=superview
            while let view=parent {
                if let scroll=view as? UIScrollView {memory?.attach(scroll,key:key);return}
                parent=view.superview
            }
        }
    }
}

private struct ProductFiles: View {
    @ObservedObject var model:RemoteTestModel
    private var documents:Bool {model.fileDocuments}
    let storage:()->Void
    @State private var detailNode: RemoteNode?
    @State private var actionNode: RemoteNode?
    @State private var permanentlyDeleting:RemoteNode?
    private struct DeleteRequest: Identifiable {
        let id = UUID()
        let owner: RemoteTestModel.FileNavigationOwner
        let node: RemoteNode
    }
    @State private var deleting:DeleteRequest?
    @State private var folderSheet:DeleteRequest?
    @State private var folderHeight:CGFloat=410
    @State private var pendingFolderAction:FolderCommand?
    @State private var folderConfirmation:FolderCommand?
    private struct FolderCommand {
        let request:DeleteRequest
        let action:FileFolderAction
    }
    @State private var confirmPermanent = false
    @State private var deleteHeight: CGFloat = 224
    @State private var folderAlbum: FolderAlbumRequest?
    @State private var reanalysis: ProductReanalysisTarget?
    @State private var renaming:ProductRenamePresentation?
    @State private var renamed=""
    @State private var sharing:RemoteNode?
    @State private var transferring:ProductFileTransfer?
    @State private var transferredLocation:String?
    @State private var showingDirectoryPath = false
    @State private var directoryPathPresentation=UUID()
    @State private var directoryPathOwner:RemoteTestModel.FileNavigationOwner?
    @State private var frozenDirectoryItems:[(name:String,path:String)]=[]
    @State private var frozenDirectoryDirect=false
    @State private var directoryFooterVisible = false
    @State private var batchDeletion=false
    @State private var batchPermanent=false
    @State private var batchDetails=false
    @State private var pendingBatch:RemoteTestModel.FileBatchReceipt?
    @State private var permanentBatch:RemoteTestModel.FileBatchReceipt?
    private var nodes:[RemoteNode] {model.displayedFileNodes}
    @StateObject private var filePull = PagePull()
    @StateObject private var positions=FileViewportMemory()
    private var viewport:FileViewportKey {
        let owner=model.navigationOwner,options=model.fileOptions
        return FileViewportKey(session:owner.session,offline:owner.offline,root:model.validFileLocationBoundary?.authorizedRoot,
            path:owner.path,documents:documents,grid:model.fileLayout == .grid,sort:options.sort.rawValue,
            descending:options.descending,hidden:options.includeHidden,foldersFirst:options.foldersFirst)
    }
    @ViewBuilder private var fileProbes:some View {
        if ProductPalette.isFlashNAS {PagePullProbe(pull:filePull)}
        if model.currentListedPath==model.path && !model.nodes.isEmpty {
            FileViewportProbe(memory:positions,key:viewport)
        }
    }
    private var directoryContent:some View {
        VStack(spacing:0) {
            let missingRoot = model.showsSavedPersonalRoot && (model.path.isEmpty || RemoteClientService.displayFilePath(model.path)=="/")
            if !model.path.isEmpty && !model.isFileSpaceRoot && !missingRoot {
                compactDirectoryPath
                Divider()
            }
            if !model.path.isEmpty || missingRoot {
                ProductFileControls(model:model,missingRoot:missingRoot)
                Divider()
            }
            if let presentation=currentBatchPresentation {
                Button {batchDetails=true} label: {
                    HStack {Text(batchSummary(presentation)).font(.caption).multilineTextAlignment(.leading);Spacer();Image(systemName:"info.circle")}.padding(10)
                }.accessibilityIdentifier("file-batch-summary")
            }
            if let transferredLocation {Text(String(format:ProductStrings.text("product.file_transferred_to",comment:""),transferredLocation)).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal:false,vertical:true).padding(8)}
            if !model.fileOperationMessage.isEmpty {Text(LocalizedStringKey(model.fileOperationMessage)).font(.caption).foregroundStyle(.secondary).padding(8)}
            if let receipt=model.createdDirectory,receipt.session==model.account?.generation,receipt.parent==model.path {
                HStack {
                    Text(String(format:ProductStrings.text("product.directory_created",comment:""),receipt.node.name)).font(.caption).fixedSize(horizontal:false,vertical:true)
                    Spacer(minLength:8)
                    Button {model.dismissCreatedDirectory(receipt.id)} label: {Image(systemName:"xmark").frame(minWidth:44,minHeight:44)}.accessibilityLabel(Text("product.close"))
                }.foregroundStyle(.secondary).padding(.horizontal,12)
            }
            if model.busy {ProgressView().padding(6)}
            if !ProductPalette.isFlashNAS && model.directoryLoading && model.nodes.isEmpty { ProgressView().padding() }
            if model.status.hasPrefix("error.") && !(model.authenticationRequired && model.status == "error.authentication_required") { Text(LocalizedStringKey(model.status)).font(.caption).foregroundStyle(.red).padding(10) }
            if model.fileLayout == .grid {
                ScrollView {
                    // Keep one lazy layout owner: the grid virtualizes file cells.
                    VStack(spacing:0) {
                        storageEntry
                        if showsEmptyDirectory { emptyDirectory }
                        LazyVGrid(columns:[GridItem(.adaptive(minimum:130))],spacing:14) {
                            Section {
                                ForEach(nodes) { node in cell(node,grid:true).selectionCell(node.path, enabled: model.selectingFiles) }
                            } footer: {
                                nextPage
                            }
                        }.rangeSelection(enabled: model.selectingFiles && !model.busy, order: nodes.map(\.path),
                                         selected: model.selectedFilePaths, update: model.selectFilePaths)
                        .padding(16)
                    }
                    .background {fileProbes}
                }.refreshable { await refreshFiles() }.id(documents)
            } else {
                List {
                    storageEntry.listRowInsets(EdgeInsets()).listRowSeparator(.hidden)
                        .background {fileProbes}
                    if showsEmptyDirectory {
                        emptyDirectory.listRowSeparator(.hidden)
                            .background {if !hasStorageEntry {fileProbes}}
                    }
                    ForEach(nodes) { node in
                        cell(node,grid:false)
                            .background {if !hasStorageEntry && nodes.first?.id == node.id {fileProbes}}
                            .listRowInsets(EdgeInsets())
                            .swipeActions(edge:.trailing,allowsFullSwipe:false) {
                                if !model.selectingFiles {
                                Button(role:.destructive) {
                                    deleting=DeleteRequest(owner:model.navigationOwner,node:node)
                                } label: {Label("product.delete",systemImage:"trash")}
                                    .disabled(!model.canMutateFiles || (node.directory && !canEditFolder(node)))
                                Button { showActions(node) } label: {
                                    Label("product.more_actions",systemImage:"ellipsis")
                                }.tint(.gray)
                                }
                            }
                    }
                    nextPage.listRowSeparator(.hidden)
                }.listStyle(.plain).refreshable { await refreshFiles() }.id(documents)
            }
            if model.selectingFiles {batchBar}
            if missingOfflinePage {
                Text("error.offline_not_cached").font(.caption).foregroundStyle(.secondary).padding(8)
            } else if !model.directoryNotice.isEmpty { Text(LocalizedStringKey(model.directoryNotice)).font(.caption).foregroundStyle(.secondary).padding(8) }
        }
    }
    private func refreshFiles() async {
        // The model owns the request. Release the native refresh control before showing the brand track.
        let job=model.refreshVisibleFiles()
        if ProductPalette.isFlashNAS, job != nil {filePull.didRefresh()}
        if !ProductPalette.isFlashNAS { await job?.value }
    }
    private var fileNavigationContent:some View {
        directoryContent.overlay(alignment:.top) {
            if ProductPalette.isFlashNAS {
                PageReadLine(reading:model.readingFilePage,pull:filePull).id(model.fileNavigationID)
            } else if model.refreshingVisibleFiles {
                DelayedWaitMark(scene:.refresh).id(model.fileNavigationID)
            }
        }
        // @Published sends the next value before the current list is replaced.
        .onReceive(model.$fileDocuments) {if $0 != documents {positions.leave()}}
        .onReceive(model.$fileLayout) {if $0 != model.fileLayout {positions.leave()}}
        .onReceive(model.$path) {if $0 != model.path {positions.leave()}}
        .onReceive(model.$fileOptions) {if $0 != model.fileOptions {positions.leave()}}
        .onChange(of:model.account?.generation) {_ in positions.leave()}
        .onDisappear {positions.leave()}
        .task(id:model.account?.generation) {
            model.loadStorageDevices()
            if model.currentListedPath.isEmpty && !model.busy { model.list() }
        }
        .onChange(of: !model.browsingCache && model.service.verifiedSession) { ready in
            if ready { model.resumeVisibleDirectory() }
        }
        .onChange(of:model.fileSelectionRevision) {_ in
            if let receipt=pendingBatch,!model.fileBatchSelectionIsCurrent(receipt) {pendingBatch=nil;permanentBatch=nil;batchDeletion=false;batchPermanent=false}
            if let receipt=transferring?.batchReceipt,!model.fileBatchSourceIsCurrent(receipt) {transferring=nil}
        }
        .onChange(of:model.account?.generation) {_ in pendingBatch=nil;permanentBatch=nil;batchDeletion=false;batchPermanent=false;batchDetails=false}
        .confirmationDialog("product.delete",isPresented:$batchDeletion,titleVisibility:.visible) {
            if let receipt=pendingBatch {
                Button("product.recycle_action") {runBatch(receipt,action:"recycle")}
                Button("product.permanent_delete",role:.destructive) {
                    guard pendingBatch?.id==receipt.id,model.fileBatchSelectionIsCurrent(receipt) else {return}
                    permanentBatch=receipt;batchPermanent=true
                }
                Button("product.cancel",role:.cancel) {if pendingBatch?.id==receipt.id {pendingBatch=nil}}
            }
        } message: {Text(String.localizedStringWithFormat(ProductStrings.text("product.selected_item_count", tableName: "ItemCounts", comment: ""), pendingBatch?.selection.count ?? 0))}
        .alert("product.permanent_delete",isPresented:$batchPermanent) {
            if let receipt=permanentBatch {
                Button("product.permanent_delete",role:.destructive) {runBatch(receipt,action:"delete")}
                Button("product.cancel",role:.cancel) {
                    if permanentBatch?.id==receipt.id {permanentBatch=nil}
                    if pendingBatch?.id==receipt.id {pendingBatch=nil}
                }
            }
        } message: {Text(String.localizedStringWithFormat(ProductStrings.text("product.selected_item_count", tableName: "ItemCounts", comment: ""), permanentBatch?.selection.count ?? 0)+"\n"+ProductStrings.text("product.permanent_delete_warning",comment:""))}
        .sheet(isPresented:$batchDetails) {batchResultSheet}
        .sheet(isPresented:$showingDirectoryPath) {
            let owner=directoryPathOwner
            let presentation=directoryPathPresentation
            let items=frozenDirectoryItems
            NavigationStack {
                List {
                    if frozenDirectoryDirect,let owner {
                        Button("product.storage_devices") {
                            guard showingDirectoryPath,directoryPathPresentation==presentation,model.canOpenDevices(owner) else {return}
                            showingDirectoryPath=false;storage()
                        }
                    }
                    ForEach(Array(items.enumerated()),id:\.element.path) {index,item in
                        Button {
                            guard let owner,showingDirectoryPath,directoryPathPresentation==presentation,model.navigationIsCurrent(owner),!model.busy else {return}
                            if item.path==owner.path {showingDirectoryPath=false}
                            else if model.navigateDirectory(item.path,owner:owner) {showingDirectoryPath=false}
                        } label: {
                            HStack(alignment:.top,spacing:12) {
                                Text(String(index+1)).foregroundStyle(.secondary).monospacedDigit()
                                Text(item.name).fixedSize(horizontal:false,vertical:true).frame(maxWidth:.infinity,alignment:.leading)
                                if item.path==owner?.path {Image(systemName:"checkmark").foregroundStyle(.secondary)}
                            }.frame(minHeight:44).contentShape(Rectangle())
                        }.foregroundStyle(item.path==owner?.path ? Color.primary:ProductPalette.accent)
                    }
                }.navigationTitle("product.directory_path").navigationBarTitleDisplayMode(.inline)
                    .toolbar {Button("action.done") {if directoryPathPresentation==presentation {showingDirectoryPath=false}}}
            }.id(presentation)
        }
        .onChange(of:model.navigationOwner) {_ in
            showingDirectoryPath=false;directoryPathOwner=nil;deleting=nil
            pendingFolderAction=nil;folderConfirmation=nil;folderSheet=nil
        }
        .onChange(of:model.selectingFiles) {if $0 {pendingFolderAction=nil;folderConfirmation=nil;folderSheet=nil}}
        .onChange(of:model.navigationLoading) {_ in showingDirectoryPath=false;directoryPathOwner=nil}
        .onChange(of:model.path) { _ in detailNode=nil;actionNode=nil;deleting=nil;permanentlyDeleting=nil;renaming=nil;sharing=nil;transferring=nil;transferredLocation=nil;batchDetails=false }
        .onChange(of:model.account?.generation) {_ in detailNode=nil;actionNode=nil;deleting=nil;permanentlyDeleting=nil;renaming=nil;sharing=nil;transferring=nil;transferredLocation=nil}
    }
    var body:some View {
        fileNavigationContent
        .sheet(item:$folderSheet,onDismiss:performFolderAction) {request in folderPanel(request)}
        .alert(folderConfirmation.map {folderLabel($0.action)} ?? "product.delete",
               isPresented:Binding(get:{folderConfirmation != nil},set:{if !$0 {folderConfirmation=nil}}),
               presenting:folderConfirmation) { command in
            Button(folderLabel(command.action),role:.destructive) {
                guard folderActions(command.request).contains(command.action) else {return}
                model.removeFile(command.request.node,permanent:command.action == .permanent)
            }
            Button("product.cancel",role:.cancel) {}
        } message: { command in
            Text(verbatim:command.request.node.name + (command.action == .permanent
                ? "\n"+ProductStrings.text("product.permanent_delete_warning",comment:"") : ""))
        }
        .sheet(item:$deleting,onDismiss:{confirmPermanent=false}) { request in
            deletionOptions(request)
        }
        .alert("product.permanent_delete",isPresented:Binding(get:{permanentlyDeleting != nil},set:{if !$0 {permanentlyDeleting=nil}})) {
            if let node=permanentlyDeleting {Button("product.permanent_delete",role:.destructive) {model.removeFile(node,permanent:true)}}
            Button("product.cancel",role:.cancel) {}
        } message: {Text((permanentlyDeleting?.name ?? "")+"\n"+ProductStrings.text("product.permanent_delete_warning",comment:""))}
        .sheet(item:$folderAlbum) { FolderAlbumEditor(model:model,request:$0) }
        .sheet(item:$reanalysis) { target in ProductMediaReanalysis(model:model, target:target) }
        .sheet(item:$renaming) {form in
            ProductNameForm(title:"product.rename",value:$renamed,available:model.canMutateFiles,isCurrent:{renaming?.id==form.id},close:{if renaming?.id==form.id {renaming=nil}}) {done in
                model.renameFile(form.node,name:renamed,completion:done)
            }.id(form.id)
        }
        .sheet(item:$sharing) {node in ProductFileSharePage(model:model,node:node,activeNode:$sharing)}
        .sheet(item:$transferring,onDismiss:{model.list()}) {transfer in
            ProductFileDestinationPicker(model:model,transfer:transfer,selected:{result in
                guard model.account?.generation==transfer.session else {return}
                transferredLocation=result;transferring=nil
            },batchCompleted:{
                guard transferring?.id==transfer.id,let receipt=transfer.batchReceipt,model.fileBatchSourceIsCurrent(receipt) else {return}
                transferring=nil
            }).id(transfer.id)
        }
        .sheet(item:$detailNode) { node in
            ProductFileDetailSheet(model:model,node:node,session:model.account?.generation,close:{detailNode=nil})
        }
    }
    private func deletionIsCurrent(_ request:DeleteRequest) -> Bool {
        deleting?.id == request.id && model.navigationIsCurrent(request.owner) &&
            model.canMutateFiles && nodes.contains(request.node) &&
            (!request.node.directory || folderActions(request).contains(.recycle))
    }
    private func delete(_ request:DeleteRequest, permanent:Bool) {
        guard deletionIsCurrent(request) else { return }
        deleting=nil
        model.removeFile(request.node,permanent:permanent)
    }
    private func deletionOptions(_ request:DeleteRequest) -> some View {
        ScrollView {
            VStack(alignment:.leading,spacing:0) {
                Text(verbatim:request.node.name).font(.headline).fixedSize(horizontal:false,vertical:true)
                    .padding(.vertical,12)
                Divider()
                Button {delete(request,permanent:false)} label: {
                    Label(request.node.directory ? folderLabel(.recycle) : "product.recycle_action",systemImage:"trash")
                        .frame(maxWidth:.infinity,minHeight:50,alignment:.leading).contentShape(Rectangle())
                }.disabled(!deletionIsCurrent(request))
                Divider()
                Button(role:.destructive) {confirmPermanent=true} label: {
                    Label("product.permanent_delete",systemImage:"trash.slash")
                        .frame(maxWidth:.infinity,minHeight:50,alignment:.leading).contentShape(Rectangle())
                }.disabled(!deletionIsCurrent(request))
                Divider()
                Button(role:.cancel) {deleting=nil} label: {
                    Text("product.cancel").frame(maxWidth:.infinity,minHeight:50).contentShape(Rectangle())
                }
            }.padding(.horizontal,16).padding(.vertical,8)
                .onGeometryChange(for:CGFloat.self) {ceil($0.size.height)} action: {deleteHeight=$0}
        }
        .presentationDetents([.height(deleteHeight)]).presentationDragIndicator(.hidden)
        .alert("product.permanent_delete",isPresented:$confirmPermanent) {
            Button("product.permanent_delete",role:.destructive) {delete(request,permanent:true)}
            Button("product.cancel",role:.cancel) {}
        } message: {
            Text(verbatim:request.node.name+"\n"+ProductStrings.text("product.permanent_delete_warning",comment:""))
        }
    }
    private var hasStorageEntry:Bool {model.isFileSpaceRoot && !documents && !model.selectingFiles}
    @ViewBuilder private var storageEntry:some View {
        if hasStorageEntry {
            let owner=model.navigationOwner
            Button {if model.canOpenDevices(owner) {storage()}} label: {
                HStack(spacing:12) {
                    Image(systemName:"desktopcomputer").foregroundStyle(ProductPalette.accent).frame(width:36,height:42)
                    Text("product.storage_devices").fontWeight(.semibold)
                    Spacer()
                    if let devices = model.storageDevices, !model.storageDevicesFailed {
                        Text(String(format:ProductStrings.text(devices.count == 1 ? "product.device_count_one" : "product.device_count",comment:""),devices.count))
                            .font(.caption).foregroundStyle(.secondary)
                    } else {
                        Text("—").font(.caption).foregroundStyle(.secondary)
                    }
                    Image(systemName:"chevron.right")
                }.font(.subheadline).padding(.horizontal,16).frame(minHeight:60).foregroundStyle(.primary)
                    .background(ProductPalette.isFlashNAS ? ProductPalette.surface : Color(UIColor.tertiarySystemFill))
            }.buttonStyle(.plain).disabled(model.busy)
        }
    }
    private var missingOfflinePage: Bool {
        model.browsingCache && model.ready && !model.directoryLoading && model.directoryPages.isEmpty &&
            (model.directoryNotice.isEmpty || model.directoryNotice == "error.offline_not_cached")
    }
    private var showsEmptyDirectory:Bool {
        !model.directoryPages.isEmpty && nodes.isEmpty && !model.directoryLoading && model.currentListedPath == model.path &&
            !model.directoryNotice.hasPrefix("error.") && (!documents || !model.more)
    }
    private var emptyDirectory:some View {
        VStack(spacing:12) {
            Image(systemName:"folder").font(.largeTitle)
            Text("product.empty_folder")
            if !documents {Text("product.empty_folder_note").font(.caption).foregroundStyle(.secondary)}
        }.frame(maxWidth:.infinity).padding(45)
    }
    @ViewBuilder private var nextPage:some View {
        if model.directoryNotice.hasPrefix("error.") && !missingOfflinePage {
            Button("product.retry") {model.retryDirectory()}.disabled(model.directoryLoading).padding()
        } else if model.more {
            ProgressView("product.loading").opacity(model.readingFilePage ? 0 : 1).frame(maxWidth:.infinity).padding()
                .onAppear { directoryFooterVisible = true; model.nextPage() }
                .onDisappear { directoryFooterVisible = false }
                .onChange(of:model.directoryLoading) { loading in
                    if !loading && directoryFooterVisible { model.nextPage() }
                }
                .onChange(of:model.busy) { busy in
                    if !busy && directoryFooterVisible { model.nextPage() }
                }
        }
    }
    private var directoryPathItems:[(name:String,path:String)] {
        guard let boundary=model.validFileLocationBoundary else {return [("—",model.path)]}
        return [(boundary.boundaryLabel,boundary.authorizedRoot)]+directoryAncestors
    }
    private var pathChevron:some View {Image(systemName:"chevron.right").font(.caption2).foregroundStyle(.secondary).accessibilityHidden(true)}
    private func showDirectoryPath(owner:RemoteTestModel.FileNavigationOwner,items:[(name:String,path:String)],direct:Bool) {
        guard model.navigationIsCurrent(owner),!model.busy else {return}
        directoryPathPresentation=UUID();directoryPathOwner=owner;frozenDirectoryItems=items;frozenDirectoryDirect=direct;showingDirectoryPath=true
    }
    private var directoryAncestors:[(name:String,path:String)] {
        guard let root=model.validFileLocationBoundary?.authorizedRoot,model.path != root,
              RemoteClientService.withinDirectory(path:model.path,directory:root) else {return []}
        var path=root
        return model.path.dropFirst(root.count + 1).split(separator:"/").map {name in
            path += "/" + name
            return (String(name),path)
        }
    }
    private var compactDirectoryPath:some View {
        let owner=model.navigationOwner,items=directoryPathItems,direct=model.validFileLocationBoundary?.kind == .direct
        let catalogRequest=model.navigationRetryID
        return HStack(spacing:4) {
            if direct {
                Button("product.storage_devices") {if model.canOpenDevices(owner) {storage()}}.frame(minHeight:44)
                pathChevron
            }
            if items.count>1 {
                if !direct,let first=items.first {
                    Button(first.name) {_ = model.navigateDirectory(first.path,owner:owner)}.lineLimit(1).frame(minHeight:44)
                    pathChevron
                }
                if direct || items.count>2 {
                    Button {showDirectoryPath(owner:owner,items:items,direct:direct)} label: {Image(systemName:"ellipsis").frame(width:44,height:44)}
                        .accessibilityLabel(Text("product.directory_path"))
                    pathChevron
                }
            }
            Button {showDirectoryPath(owner:owner,items:items,direct:direct)} label: {
                Text(items.last?.name ?? "—").lineLimit(1).truncationMode(.tail)
                    .frame(maxWidth:.infinity,minHeight:44,alignment:.leading).contentShape(Rectangle())
            }.foregroundStyle(.primary)
            if model.navigationLoading {ProgressView()}
            if model.navigationFailed {
                Text("product.search_location_failed")
                Button("product.retry") {model.retryNavigationCatalog(owner:owner,request:catalogRequest)}.frame(minHeight:44)
            }
        }.font(.caption).padding(.horizontal,16).disabled(model.busy)
    }
    private var selectedNodes:[RemoteSelectedFile] {model.selectedFiles}
    private var batchDownload:some View {
        Button {if let receipt=captureBatch() {runBatch(receipt,action:"download")}} label: {
            Label("product.download",systemImage:"square.and.arrow.down")
                .fixedSize(horizontal:false,vertical:true).frame(minWidth:44,minHeight:44)
        }.disabled(selectedNodes.contains(where:{$0.directory}))
    }
    private var batchMove:some View {
        Button {beginBatchTransfer(moving:true)} label: {
            Label("product.move_to",systemImage:"folder")
                .fixedSize(horizontal:false,vertical:true).frame(minWidth:44,minHeight:44)
        }
    }
    private var batchDelete:some View {
        Button(role:.destructive) {if captureBatch() != nil {batchDeletion=true}} label: {
            Label("product.delete",systemImage:"trash")
                .fixedSize(horizontal:false,vertical:true).frame(minWidth:44,minHeight:44)
        }
    }
    private var batchMore:some View {
        Menu {Button("product.copy_to",systemImage:"doc.on.doc") {beginBatchTransfer(moving:false)}} label: {
            Image(systemName:"ellipsis").frame(minWidth:44,minHeight:44)
        }.accessibilityLabel(Text("product.more_actions"))
    }
    private var batchBar:some View {
        ViewThatFits(in:.horizontal) {
            HStack(spacing:12) {batchDownload;batchMove;batchDelete;batchMore}.fixedSize(horizontal:true,vertical:false)
            VStack(alignment:.leading,spacing:0) {
                HStack(spacing:12) {batchDownload;batchMove}
                HStack(spacing:12) {batchDelete;batchMore}
            }.fixedSize(horizontal:true,vertical:false)
            VStack(alignment:.leading,spacing:0) {batchDownload;batchMove;batchDelete;batchMore}
        }.font(.caption).frame(maxWidth:.infinity).padding(.horizontal,12).frame(minHeight:52)
            .disabled(selectedNodes.isEmpty || !model.canMutateFiles)
    }
    @discardableResult private func captureBatch()->RemoteTestModel.FileBatchReceipt? {
        pendingBatch=model.captureFileBatch();permanentBatch=nil;return pendingBatch
    }
    private func runBatch(_ receipt:RemoteTestModel.FileBatchReceipt,action:String) {
        guard pendingBatch?.id==receipt.id,model.fileBatchSelectionIsCurrent(receipt) else {return}
        Task {
            guard pendingBatch?.id==receipt.id,model.fileBatchSelectionIsCurrent(receipt) else {return}
            pendingBatch=nil;permanentBatch=nil
            _ = await model.performFileBatch(receipt:receipt,action:action)
        }
    }
    private func beginBatchTransfer(moving:Bool) {
        guard let receipt=model.captureFileBatch(),let first=receipt.selection.items.first else {return}
        transferring=ProductFileTransfer(name:first.name,source:first.path,moving:moving,session:receipt.session,
            additionalSources:Array(receipt.paths.dropFirst()),batch:true,batchReceipt:receipt)
    }
    private var currentBatchPresentation:RemoteTestModel.FileBatchPresentation? {
        guard let presentation=model.fileBatchPresentation,model.fileBatchSourceIsCurrent(presentation.receipt) else {return nil}
        return presentation
    }
    private func batchStatusKey(_ status:String,action:String)->String {
        status == "success" && action == "download" ? "product.batch_status.queued":"product.batch_status."+status
    }
    private func batchSummary(_ presentation:RemoteTestModel.FileBatchPresentation)->String {
        ["success","failed","pending","uncertain","skipped"].compactMap {status -> String? in
            let count=presentation.result.items.filter {$0.status==status}.count
            guard count>0 else {return nil}
            let key=status == "success" && presentation.action == "download" ? "queued":status
            return String(format:ProductStrings.text("product.batch_count."+key,comment:""),count)
        }.joined(separator:" · ")
    }
    private func batchLocation(_ item:ClientFileBatchItem,presentation:RemoteTestModel.FileBatchPresentation)->String? {
        guard item.status=="success",["copy","move"].contains(presentation.action),
              let target=presentation.destination.last,!item.result.isEmpty,
              RemoteClientService.containingDirectory(item.result)==target.path else {return nil}
        let name=(item.result as NSString).lastPathComponent
        guard !name.isEmpty else {return nil}
        guard let root=presentation.destination.first else {return nil}
        return RemoteClientService.formatDisplayPath(root:fileDestinationName(root,personalRoot:model.personalRoot),
            segments:presentation.destination.dropFirst().map {fileDestinationName($0,personalRoot:model.personalRoot)}+[name],
            nativeRoot:root.path != model.personalRoot && root.path != RemoteClientService.publicSpaceRoot)
    }
    private var batchResultSheet:some View {
        NavigationStack {
            List {
                if let presentation=currentBatchPresentation {
                    Section {Text(batchSummary(presentation))}
                    ForEach(presentation.result.items) {item in
                        VStack(alignment:.leading,spacing:5) {
                            Text((item.path as NSString).lastPathComponent).fixedSize(horizontal:false,vertical:true)
                            Text(LocalizedStringKey(batchStatusKey(item.status,action:presentation.action))).font(.caption).foregroundStyle(item.status == "success" ? Color.secondary:Color.orange)
                            if item.status != "pending" && !item.code.isEmpty {Text(LocalizedStringKey(item.status == "uncertain" ? "product.file_operation_uncertain":batchError(item.code, action: presentation.action))).font(.caption).foregroundStyle(.secondary)}
                            if let location=batchLocation(item,presentation:presentation) {Text(location).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal:false,vertical:true)}
                        }
                    }
                }
            }.navigationTitle("product.batch_results").navigationBarTitleDisplayMode(.inline)
                .toolbar {Button("action.done") {batchDetails=false}}
        }
    }
    private func batchError(_ code:String, action:String)->String {
        switch code {
        case "permission_denied":"error.permission_denied"
        case "not_found":action == "copy" || action == "move" ? "product.transfer_path_missing" : "error.media_unavailable"
        case "already_exists":"product.file_conflict"
        case "invalid_destination":"product.select_destination"
        case "invalid_file_name":"error.invalid_file_name"
        default:"product.file_operation_failed"
        }
    }
    private func canEditFolder(_ node:RemoteNode)->Bool {
        guard node.directory,model.canMutateFiles,!model.browsingCache,
              let catalog=model.navigationCatalog,catalog.session==model.account?.generation,
              !catalog.offline,!model.navigationFailed,!model.navigationLoading else {return false}
        return catalog.offersFolderEdits(path:node.path)
    }

    private func folderActions(_ request:DeleteRequest)->[FileFolderAction] {
        let node=request.node,owner=request.owner
        let current=node.directory && model.navigationIsCurrent(owner) && !model.selectingFiles &&
            owner.path==model.currentListedPath && nodes.contains(node)
        let readable=node.storageReference != nil && node.path != owner.path &&
            RemoteClientService.withinDirectory(path:node.path,directory:owner.path) &&
            model.validFileLocationBoundary != nil && model.navigationCatalog?.session==owner.session &&
            model.navigationCatalog?.authorizedPath(path:node.path) != nil
        return FileFolderAction.available(current:current,online:!model.browsingCache && !owner.offline,
            readable:readable,writable:canEditFolder(node),
            canReanalyze:ProductReanalysisTarget(node:node,session:owner.session) != nil)
    }

    private func showActions(_ node:RemoteNode) {
        guard !model.busy,!model.selectingFiles,nodes.contains(node) else {return}
        if !node.directory {actionNode=node;return}
        let request=DeleteRequest(owner:model.navigationOwner,node:node)
        guard !folderActions(request).isEmpty else {return}
        pendingFolderAction=nil
        folderSheet=request
    }

    private func folderLabel(_ action:FileFolderAction)->LocalizedStringKey {
        switch action {
        case .download: "product.download"
        case .album: "library.folder_album"
        case .rename: "product.rename"
        case .details: "product.details"
        case .reanalyze: "product.reanalyze_folder"
        case .recycle: model.validFileLocationBoundary?.kind == .direct ? "product.move_system_trash":"product.recycle_action"
        case .permanent: "product.permanent_delete"
        }
    }

    private func folderIcon(_ action:FileFolderAction)->String {
        switch action {
        case .download: "square.and.arrow.down"
        case .album: "rectangle.stack.badge.plus"
        case .rename: "pencil"
        case .details: "info.circle"
        case .reanalyze: "arrow.clockwise"
        case .recycle: "trash"
        case .permanent: "trash.slash"
        }
    }

    private func folderPanel(_ request:DeleteRequest)->some View {
        let actions=folderActions(request)
        return ScrollView {
            VStack(alignment:.leading,spacing:0) {
                Text(verbatim:request.node.name).font(.headline).fixedSize(horizontal:false,vertical:true)
                    .padding(.vertical,16)
                ForEach(actions) { action in
                    Divider()
                    Button(role:action == .recycle || action == .permanent ? .destructive:nil) {
                        guard folderSheet?.id==request.id,folderActions(request).contains(action) else {return}
                        pendingFolderAction=FolderCommand(request:request,action:action)
                        folderSheet=nil
                    } label: {
                        Label(folderLabel(action),systemImage:folderIcon(action))
                            .fixedSize(horizontal:false,vertical:true)
                            .frame(maxWidth:.infinity,minHeight:50,alignment:.leading).contentShape(Rectangle())
                    }.disabled(model.busy || (action == .download && model.downloading))
                }
                Divider()
                Button(role:.cancel) {pendingFolderAction=nil;folderSheet=nil} label: {
                    Text("product.cancel").frame(maxWidth:.infinity,minHeight:50).contentShape(Rectangle())
                }
            }.padding(.horizontal,16).padding(.vertical,8)
                .onGeometryChange(for:CGFloat.self) {ceil($0.size.height)} action: {folderHeight=$0}
        }
        .presentationDetents([.height(folderHeight),.large]).presentationDragIndicator(.visible)
    }

    private func performFolderAction() {
        defer {pendingFolderAction=nil}
        guard let command=pendingFolderAction,let session=command.request.owner.session,
              !model.busy,folderActions(command.request).contains(command.action) else {return}
        let node=command.request.node
        switch command.action {
        case .download: if !model.downloading {model.download(node)}
        case .album: folderAlbum=FolderAlbumRequest(session:session,node:node)
        case .rename: renamed=node.name;renaming=ProductRenamePresentation(node:node)
        case .details: detailNode=node
        case .reanalyze: reanalysis=ProductReanalysisTarget(node:node,session:session)
        case .recycle,.permanent: folderConfirmation=command
        }
    }

    @ViewBuilder private func fileActions(_ node:RemoteNode)->some View {
        Button("product.copy_to",systemImage:"doc.on.doc") {beginTransfer(node,moving:false)}.disabled(!model.canMutateFiles)
        Button("product.move_to",systemImage:"folder") {beginTransfer(node,moving:true)}.disabled(!model.canMutateFiles)
        Button("product.rename",systemImage:"pencil") {renamed=node.name;renaming=ProductRenamePresentation(node:node)}.disabled(!model.canMutateFiles)
        Button("product.recycle_action",systemImage:"trash",role:.destructive) {model.removeFile(node)}.disabled(!model.canMutateFiles)
        Button("product.permanent_delete",systemImage:"trash.slash",role:.destructive) {permanentlyDeleting=node}.disabled(!model.canMutateFiles)
        if !model.browsingCache, model.account?.offline == false,
           let target = ProductReanalysisTarget(node:node, session:model.account?.generation) {
            Button(target.title,systemImage:"arrow.clockwise") { reanalysis=target }.disabled(!model.canMutateFiles)
        }
        Button("product.details",systemImage:"info.circle") { detailNode=node }
        Button(model.isFileFavorite(node) ? "product.unfavorite" : "product.favorite",systemImage:"heart") {
            model.setFileFavorite(node,selected:!model.isFileFavorite(node))
        }.disabled(model.busy || model.account?.offline == true)
        if !node.directory {
            Button("library.preview_open",systemImage:"arrow.up.forward.app") {model.openInSystem(node)}.disabled(model.busy)
            Button("product.share",systemImage:"square.and.arrow.up") {sharing=node}
        }
        Button("product.download",systemImage:"square.and.arrow.down") {model.download(node)}
            .disabled(model.downloading)
    }
    private func beginTransfer(_ node:RemoteNode,moving:Bool) {
        guard model.canMutateFiles,let session=model.account?.generation else {return}
        transferring=ProductFileTransfer(name:node.name,source:node.path,moving:moving,session:session)
    }
    @ViewBuilder private func fileCellButton<Content:View>(_ node:RemoteNode,owner:RemoteTestModel.FileNavigationOwner,
                                                           @ViewBuilder label:()->Content)->some View {
        let open:()->Void = {
            guard model.navigationIsCurrent(owner),!model.busy else {return}
            if model.selectingFiles {model.toggleFileSelection(node)}
            else {model.enterDirectoryPreview(node,owner:owner)}
        }
        if node.directory && !model.selectingFiles {
            label().gesture(LongPressGesture().exclusively(before:TapGesture()).onEnded { gesture in
                guard model.navigationIsCurrent(owner),!model.selectingFiles else {return}
                switch gesture {
                case .first: showActions(node)
                case .second: open()
                }
            })
            .accessibilityElement(children:.combine).accessibilityAddTraits(.isButton)
            .accessibilityAction {open()}
            .accessibilityAction(named:Text("product.more_actions")) {if model.navigationIsCurrent(owner) {showActions(node)}}
        } else if model.selectingFiles {
            Button(action:open,label:label)
        } else {
            Button(action:open,label:label).contextMenu {fileActions(node)}
        }
    }
    private func cell(_ node:RemoteNode,grid:Bool)->some View {
        let owner=model.navigationOwner
        return HStack(spacing:0) {
            fileCellButton(node,owner:owner) {
                HStack(spacing:6) {
                    if !grid && model.selectingFiles {Image(systemName:model.selectedFilePaths.contains(node.path) ? "checkmark.circle.fill":"circle").foregroundStyle(ProductPalette.accent).padding(.leading,12)}
                    Group {
                    if grid {
                        VStack(alignment:.leading,spacing:8) {
                            RemoteFileThumbnail(node:node,service:model.service,session:model.account?.generation).frame(height:85)
                            Text(node.name).font(.subheadline).lineLimit(2)
                            Text(metadata(node)).font(.caption2).foregroundStyle(.secondary)
                        }.padding(10)
                    } else {
                        HStack(spacing:12) {
                            if node.directory {
                                Image(systemName:ProductPalette.isFlashNAS ? "folder" : "folder.fill")
                                    .font(.system(size:ProductPalette.isFlashNAS ? 25 : 29))
                                    .foregroundStyle(ProductPalette.accent).frame(width:36,height:42)
                            }
                            else {RemoteFileThumbnail(node:node,service:model.service,session:model.account?.generation).frame(width:36,height:42)}
                            VStack(alignment:.leading,spacing:4) {
                                Text(node.name).font(.subheadline).foregroundStyle(ProductPalette.ink).lineLimit(1)
                                Text(metadata(node)).font(.caption).foregroundStyle(ProductPalette.muted)
                            }
                            Spacer(minLength:4)
                        }.padding(.horizontal,16).frame(minHeight:60)
                    }
                    }
                }.frame(maxWidth:.infinity,alignment:.leading).contentShape(Rectangle())
            }.buttonStyle(.plain).disabled(model.busy)
                .accessibilityValue(model.selectingFiles ? ProductStrings.text(model.selectedFilePaths.contains(node.path) ? "product.selected":"product.not_selected",comment:"") : "")
                .overlay(alignment:.topTrailing) {
                    if grid && model.selectingFiles && model.selectedFilePaths.contains(node.path) { selectedGridBadge }
                }
            if grid && !model.selectingFiles {
                Button { showActions(node) } label: {
                    Image(systemName:"ellipsis").foregroundStyle(Color.secondary).frame(width:44,height:44).contentShape(Rectangle())
                }.buttonStyle(.plain).accessibilityLabel(Text("product.more_actions"))
            }
        }.background(grid ? Color(UIColor.secondarySystemBackground):Color.clear,in:RoundedRectangle(cornerRadius:grid ? 12:0))
        .overlay(alignment:.trailing) {
            // Keep the presentation anchor alive when native swipe actions retract.
            Color.clear.frame(width:44,height:44).allowsHitTesting(false)
                .confirmationDialog(node.name,isPresented:Binding(
                    get: {!node.directory && actionNode?.id == node.id && actionNode?.path == node.path},
                    set: {if !$0 && actionNode?.id == node.id {actionNode = nil}}
                ),titleVisibility:.visible) { fileActions(node) }
        }
    }
    private func metadata(_ node:RemoteNode)->String {
        let date = Int64(node.modified).map { ProductDates.day(Date(timeIntervalSince1970:Double($0)/1000)) } ?? ""
        return (node.directory ? node.childCount.map {String.localizedStringWithFormat(ProductStrings.text("product.item_count", tableName: "ItemCounts", comment: ""), Int($0))} ?? "—" : node.size.map {ByteCountFormatter.string(fromByteCount:$0,countStyle:.file)} ?? "—") + (date.isEmpty ? "" : " · " + date)
    }
}

private struct ProductTrashHelpHeight:PreferenceKey {
    static var defaultValue:CGFloat = 0
    static func reduce(value:inout CGFloat,nextValue:()->CGFloat) {value=max(value,nextValue())}
}

private struct ProductTrashPage:View {
    @ObservedObject var model:RemoteTestModel
    let entry:ProductTrashEntry
    let showTasks:()->Void
    let exitUnavailable:()->Void
    var isPresented:()->Bool
    @Environment(\.dismiss) private var dismiss
    @State private var showingHelp=false
    @State private var helpContentHeight:CGFloat=300
    private var session:UUID? {entry.origin.session}
    private var offline:Bool {entry.origin.offline}
    private var directory:String {entry.origin.directory}
    @State private var resolvedScope:RemoteTrashScope?
    @State private var displayedRole:RemoteAccountRole?
    @State private var systemPermissionRejected=false
    private var operationDirectory:String? {
        system ? resolvedScope?.source.path : resolvedScope?.application?.authorizedRoot
    }
    private var showDeletedBy:Bool { !system && resolvedScope?.application?.kind == .public }
    private var systemVisible:Bool {resolvedScope?.systemVisible == true && model.accountRole == .admin}
    private var rangeAvailable:Bool {resolvedScope != nil && model.accountRole != nil && (!system || systemVisible)}
    @State private var visible=false
    @State private var kindGeneration=UUID()
    @State private var kindLoading=false
    @State private var displayedSystem:Bool?
    @State private var rows:[ClientTrashItem]=[]
    @State private var page=0
    @State private var more=true
    @State private var loading=false
    @State private var working=false
    @State private var failure:String?
    @State private var mutationFailed=false
    @State private var restoredName:String?
    @State private var loaded=false
    @State private var loadGeneration=UUID()
    @State private var operationJob:Task<Void,Never>?
    @State private var system=false
    @State private var kind:String?
    private struct DeletionConfirmation {
        let id=UUID()
        let scope:UUID
        let item:ClientTrashItem
    }
    private struct ReadState: Equatable {
        let system: Bool
        let online: Bool
    }
    private var online: Bool { !model.browsingCache && model.service.verifiedSession }
    @State private var connectionGeneration = UUID()
    @State private var scopeID=UUID()
    @State private var operationID:UUID?
    @State private var deleting:DeletionConfirmation?
    private struct BatchSelection: Identifiable {
        let id = UUID()
        let scope: UUID
        let items: [ClientTrashItem]
    }
    private struct BatchReport: Identifiable {
        let id = UUID()
        let snapshot: BatchSelection
        let result: ClientFileBatchResult
    }
    @State private var selecting = false
    @State private var selectedIDs = Set<String>()
    @State private var batchDeletion: BatchSelection?
    @State private var batchReport: BatchReport?
    @State private var details:ClientTrashItem?
    private func current()->Bool {
        visible && isPresented() && (!entry.followsFileNavigation || model.navigationIsCurrent(entry.origin.fileOwner)) && session != nil && model.account?.generation == session && model.service.account?.generation == session &&
        model.account?.offline == offline && model.service.account?.offline == offline && !model.authenticationRequired && !model.needsPasswordChange
    }
    var body:some View {
        VStack(spacing:0) {
            if selecting { selectionHeader } else { trashHeader }
            if !online {
                Text("product.nas_disconnected").font(.subheadline).foregroundStyle(.secondary).padding()
                Spacer()
            } else {
                trashContent
            }
        }.background(ProductPalette.page).navigationBarBackButtonHidden().toolbar(.hidden,for:.navigationBar)
        .toolbar(.visible,for:.tabBar)
        .sheet(item: $batchReport) { report in batchResults(report) }
        .alert("product.permanent_delete", isPresented: Binding(get: { batchDeletion != nil }, set: { if !$0 { batchDeletion = nil } }), presenting: batchDeletion) { snapshot in
            Button("product.permanent_delete", role: .destructive) { runBatch(snapshot, restore: false) }
            Button("product.cancel", role: .cancel) {}
        } message: { snapshot in
            Text(String.localizedStringWithFormat(ProductStrings.text("product.selected_item_count", tableName: "ItemCounts", comment: ""), snapshot.items.count) + "\n" + ProductStrings.text("product.permanent_delete_warning", comment: ""))
        }
        .sheet(isPresented:$showingHelp) {
            ScrollView {
            VStack(alignment:.leading,spacing:20) {
                HStack {
                    Text("product.system_trash").font(.title3.weight(.semibold))
                    Spacer()
                    Button {showingHelp=false} label: {Image(systemName:"xmark").frame(width:44,height:44)}.accessibilityLabel(Text("product.close"))
                }
                Text("product.system_trash_help").font(.subheadline).foregroundStyle(.secondary).fixedSize(horizontal:false,vertical:true)
                Button("product.understood") {showingHelp=false}.buttonStyle(ProductPrimaryStyle())
            }.padding(22).frame(maxWidth:.infinity,alignment:.leading)
                .background {GeometryReader {geometry in
                    Color.clear.preference(key:ProductTrashHelpHeight.self,value:geometry.size.height)
                }}
            }.frame(maxWidth:.infinity,maxHeight:.infinity,alignment:.topLeading)
                .onPreferenceChange(ProductTrashHelpHeight.self) {height in
                    if height>0 {helpContentHeight=ceil(height)}
                }
                .presentationDetents([.height(helpContentHeight),.large]).presentationDragIndicator(.visible)
        }
        .task(id:ReadState(system:system, online:online)) {
            visible=true
            guard current() else {invalidateSourcePresentation();return}
            guard online else {
                connectionGeneration = UUID()
                endSelection(); deleting = nil; details = nil
                kindGeneration = UUID(); loadGeneration = UUID()
                kindLoading = false; loading = false; loaded = false
                rows = []; kind = nil; failure = nil; restoredName = nil
                return
            }
            if displayedSystem != system {
                rows=[];page=0;more=true;loaded=false;failure=nil;restoredName=nil;displayedSystem=system
            }
            if kind == nil {await loadKind(loadEntries: !systemPermissionRejected)} else if !loaded && failure == nil && !systemPermissionRejected {await load(reset:true)}
        }
        .onChange(of:model.accountRoleFailed) {failed in
            if failed && current() {failure="product.load_failed"}
        }
        .onChange(of:model.accountRole) {role in
            guard current(),resolvedScope != nil else {return}
            if role == nil {
                displayedRole=nil;retireScope();loadGeneration=UUID();loading=false;rows=[];loaded=false;more=false
            } else if role != displayedRole && !kindLoading {
                Task {await loadKind(refreshRole:false,loadEntries:!systemPermissionRejected)}
            }
        }
        .onChange(of:model.navigationOwner) {_ in
            if visible && !current() {invalidateSourcePresentation()}
        }
        .onChange(of:model.authenticationRequired) {_ in if visible && !current() {invalidateSourcePresentation()}}
        .onChange(of:model.needsPasswordChange) {_ in if visible && !current() {invalidateSourcePresentation()}}
        .onDisappear {visible=false;retireScope();kindGeneration=UUID();loadGeneration=UUID();loading=false;kindLoading=false}

        .alert("product.permanent_delete",isPresented:deletionPresented) {
            if let confirmation=deleting {
                Button("product.permanent_delete",role:.destructive){confirmDeletion(confirmation)}
                Button("product.cancel",role:.cancel){if deleting?.id==confirmation.id {deleting=nil}}
            }
        } message: {Text((deleting?.item.name ?? "")+"\n"+ProductStrings.text("product.permanent_delete_warning",comment:""))}
        .sheet(item:$details) {item in NavigationStack {List {
            LabeledContent("product.name",value:item.name)
            LabeledContent("product.original_location",value:item.path.isEmpty ? ProductStrings.text("product.original_location_unknown",comment:""):(item.systemTrash ? RemoteClientService.displayNativePath(item.path):RemoteClientService.displayFilePath(item.path)))
            if showDeletedBy,let name=item.deletedByDisplayName {LabeledContent("product.deleted_by",value:name)}
            if let date=item.deletedAt {LabeledContent("product.deleted_at",value:ProductDates.day(date))}
            if let size=item.size {LabeledContent("product.size",value:ByteCountFormatter.string(fromByteCount:size,countStyle:.file))}
        }.navigationTitle("product.details").toolbar {Button("action.done"){details=nil}}}}
    }
    @ViewBuilder private var trashContent: some View {
        if rangeAvailable {Picker("product.trash",selection:Binding(get:{system},set:{selectSystem($0)})) {
            if let application=resolvedScope?.application {Text(LocalizedStringKey(application.kind == .public ? "product.public_trash":"product.personal_trash")).tag(false)}
            if systemVisible {Text("product.system_trash").tag(true)}
        }.pickerStyle(.segmented).frame(minHeight:44).padding(.horizontal).disabled(working)}
        if let failureKey=failure {Text(LocalizedStringKey(failureKey)).font(.caption).foregroundStyle(.red).fixedSize(horizontal:false,vertical:true).padding(8);if current() {Button(LocalizedStringKey(mutationFailed ? "product.refresh_trash":"product.retry")){Task {
            await loadKind()
        }}}}
        if let restoredName {Text(String(format:ProductStrings.text("product.restored_as",comment:""),restoredName)).font(.caption).foregroundStyle(.secondary).padding(8)}
        if (loading || kindLoading || model.accountRoleLoading) && rows.isEmpty {ProgressView().padding()}
        if rows.isEmpty && loaded && !loading && !kindLoading && rangeAvailable && failure == nil {
            ScrollView {
                VStack(spacing:18) {
                    Image(systemName:"trash").font(.system(size:43,weight:.light)).foregroundStyle(ProductPalette.accent)
                        .frame(width:100,height:100).background(ProductPalette.surface,in:RoundedRectangle(cornerRadius:30)).accessibilityHidden(true)
                    Text("product.trash_empty").font(.title3.weight(.semibold)).multilineTextAlignment(.center)
                }.frame(maxWidth:.infinity).padding(.horizontal,26).padding(.top,65).padding(.bottom,30)
            }.refreshable {await loadKind()}
        } else {
        List {
            ForEach(rangeAvailable ? rows:[]) {item in
                let rowScope=scopeID
                HStack {
                    if selecting {
                        Image(systemName: selectedIDs.contains(item.id) ? "checkmark.circle.fill" : "circle")
                            .foregroundStyle(ProductPalette.accent).accessibilityHidden(true)
                            .onTapGesture { toggleSelection(item, scope: rowScope) }
                    }
                    Button {
                        if selecting { toggleSelection(item, scope: rowScope) }
                        else if rowIsCurrent(item,scope:rowScope) {details=item}
                    } label: {VStack(alignment:.leading,spacing:5) {
                        Text(item.name).foregroundStyle(.primary)
                        if selecting { Text(item.systemTrash ? RemoteClientService.displayNativePath(item.path) : RemoteClientService.displayFilePath(item.path)).font(.caption).foregroundStyle(.secondary) }
                        let metadata=[showDeletedBy ? item.deletedByDisplayName:nil,item.deletedAt.map {ProductDates.day($0)}].compactMap {$0}.joined(separator:" · ")
                        if !metadata.isEmpty {Text(metadata).font(.caption).foregroundStyle(.secondary)}
                    }.frame(maxWidth:.infinity,alignment:.leading).contentShape(Rectangle())}.buttonStyle(.plain)
                    .accessibilityAddTraits(selectedIDs.contains(item.id) ? .isSelected : [])
                    if !selecting { Group {
                        Button {operate(item,restore:true,scope:rowScope)} label: {Image(systemName:"arrow.uturn.backward").frame(width:44,height:44)}.accessibilityLabel(Text("product.restore"))
                        Button(role:.destructive) {if rowIsCurrent(item,scope:rowScope),!working {deleting=DeletionConfirmation(scope:rowScope,item:item)}} label: {Image(systemName:"trash").frame(width:44,height:44)}.accessibilityLabel(Text("product.permanent_delete"))
                    }
                    .disabled(working || !model.canMutateFiles) }
                }.buttonStyle(.borderless)
            }
            if rangeAvailable && more && loaded && failure == nil {ProgressView().frame(maxWidth:.infinity).onAppear {Task {await load()}}.id(page)}
        }.id(system).listStyle(.plain).refreshable {await loadKind()}
        }
        if selecting {
            HStack {
                Button("product.restore") { if let snapshot = captureSelection() { runBatch(snapshot, restore: true) } }
                Spacer()
                Button("product.permanent_delete", role: .destructive) { batchDeletion = captureSelection() }
            }.padding(.horizontal).frame(minHeight: 48).disabled(selectedIDs.isEmpty || working || !model.canMutateFiles)
        }
    }
    private var trashHeader:some View {
        HStack(spacing:2) {
            Button {dismiss()} label: {Image(systemName:"chevron.left").frame(width:44,height:44)}.accessibilityLabel(Text("product.back"))
            Text("product.page.trash").font(.headline)
                .lineLimit(1).truncationMode(.tail).frame(maxWidth:.infinity,alignment:.leading)
            if system && systemVisible {
                Button {showingHelp=true} label: {Image(systemName:"info.circle").frame(width:44,height:44)}.accessibilityLabel(Text("product.trash_help"))
            }
            if online && rangeAvailable && loaded && !rows.isEmpty {
                Menu {
                    Button("product.select") { selectedIDs.removeAll(); selecting = true }
                } label: { Image(systemName: "ellipsis.circle").frame(width:44,height:44) }
                .accessibilityLabel(Text("product.more_actions")).disabled(working || !model.canMutateFiles)
            }
            Button(action:showTasks) {Image(systemName:"arrow.up.arrow.down").frame(width:44,height:44)}.accessibilityLabel(Text("product.tasks"))
        }.foregroundStyle(.primary).padding(.horizontal,8).frame(minHeight:57)
    }
    private var selectionHeader: some View {
        HStack {
            Button { endSelection() } label: { Image(systemName: "xmark").frame(width:44,height:44) }
                .accessibilityLabel(Text("product.selection_done"))
            Text(String.localizedStringWithFormat(ProductStrings.text("product.selected_item_count", tableName: "ItemCounts", comment: ""), selectedIDs.count)).font(.headline)
            Spacer()
            Button("product.select_all_displayed") { selectedIDs = Set(rows.map(\.id)) }
            Button("action.done") { endSelection() }
        }.padding(.horizontal,8).frame(minHeight:57).disabled(working)
    }
    private func endSelection() {
        selecting = false
        selectedIDs.removeAll()
        batchDeletion = nil
    }
    private func toggleSelection(_ item: ClientTrashItem, scope: UUID) {
        guard selecting, !working, rowIsCurrent(item, scope: scope) else { return }
        if !selectedIDs.insert(item.id).inserted { selectedIDs.remove(item.id) }
    }
    private func captureSelection() -> BatchSelection? {
        let items = rows.filter { selectedIDs.contains($0.id) }
        guard online, selecting, current(), !working, !items.isEmpty, items.count == selectedIDs.count else { return nil }
        return BatchSelection(scope: scopeID, items: items)
    }
    private func runBatch(_ snapshot: BatchSelection, restore: Bool) {
        guard online, let session, let directory = operationDirectory, !working, model.canMutateFiles, selecting,
              snapshot.items.allSatisfy({ rowIsCurrent($0, scope: snapshot.scope) }) else { return }
        let operation = UUID(), owner = entry.origin.fileOwner, systemScope = system, connection = connectionGeneration
        operationID = operation; working = true; loadGeneration = UUID(); loading = false
        failure = nil; restoredName = nil
        operationJob = Task {
            defer { if operationID == operation { operationID = nil; operationJob = nil; working = false } }
            do {
                let result = try await model.service.performTrashBatch(directory: directory, items: snapshot.items,
                    system: systemScope, restore: restore, expectedSession: session,
                    scopeActive: { online && connection == connectionGeneration && operationIsCurrent(operation, scope: snapshot.scope) && model.canMutateFiles })
                guard operationIsCurrent(operation, scope: snapshot.scope), !Task.isCancelled else { return }
                let completed = Set(result.items.filter { $0.status == "success" }.map(\.path))
                rows.removeAll { completed.contains($0.id) }
                selectedIDs.subtract(completed)
                working = false
                if selectedIDs.isEmpty || result.items.contains(where: { $0.status == "uncertain" || $0.status == "pending" }) {
                    endSelection()
                }
                batchReport = BatchReport(snapshot: snapshot, result: result)
                await load(reset: true)
                if restore, !completed.isEmpty, operationIsCurrent(operation, scope: snapshot.scope), model.navigationIsCurrent(owner) { model.list() }
            } catch {
                if operationIsCurrent(operation, scope: snapshot.scope), !Task.isCancelled { failure = message(error); mutationFailed = true }
            }
        }
    }
    private func batchResults(_ report: BatchReport) -> some View {
        let items = Dictionary(uniqueKeysWithValues: report.snapshot.items.map { ($0.id, $0) })
        let summary = ["success","failed","uncertain","pending"].compactMap { state -> String? in
            let count = report.result.items.filter { $0.status == state }.count
            return count == 0 ? nil : String(format: ProductStrings.text("product.batch_count."+state, comment:""), count)
        }.joined(separator:" · ")
        return NavigationStack {
            List {
                Text(summary)
                ForEach(report.result.items) { outcome in
                    if let item = items[outcome.path] {
                        VStack(alignment:.leading, spacing:4) {
                            Text(item.name)
                            Text(item.systemTrash ? RemoteClientService.displayNativePath(item.path) : RemoteClientService.displayFilePath(item.path)).font(.caption)
                            Text(LocalizedStringKey("product.batch_status."+outcome.status)).font(.caption)
                            if outcome.status == "uncertain" {
                                Text("product.file_operation_uncertain").font(.caption)
                            } else if !outcome.code.isEmpty {
                                Text(LocalizedStringKey(message(ClientFailure(outcome.code)))).font(.caption)
                            }
                        }
                    }
                }
            }.navigationTitle("product.batch_results").navigationBarTitleDisplayMode(.inline)
                .toolbar { Button("action.done") { batchReport = nil } }
        }
    }
    private func loadKind(refreshRole:Bool=true,loadEntries:Bool=true) async {
        guard online,current(),let session else {return}
        if loadEntries {systemPermissionRejected=false}
        let request=UUID();kindGeneration=request;kindLoading=true
        defer {if current(),kindGeneration==request {kindLoading=false}}
        do {
            let role=try await model.loadAccountRole(refresh:refreshRole)
            try Task.checkCancellation();guard current(),kindGeneration==request else {return}
            let catalog=try await model.service.loadSpaceCatalog(session:session)
            try Task.checkCancellation();guard current(),kindGeneration==request else {return}
            let boundary=entry.origin.boundary
            guard catalog.session==session,catalog.offline==offline,
                  let source=catalog.navigationPath(path:directory,boundary:boundary?.authorizedRoot ?? directory),
                  boundary == nil || source.kind==boundary?.kind,
                  let scope=catalog.trashScope(source:source,previousApplication:entry.origin.previousApplication,role:role) else {
                failure="product.search_location_failed";return
            }
            model.acceptTrashCatalog(catalog)
            let initial=resolvedScope == nil
            displayedRole=role;resolvedScope=scope
            guard scope.entryVisible else {retireScope();rows=[];loaded=false;exitUnavailable();return}
            kind=scope.source.kind == .direct ? "direct" : scope.source.kind == .public ? "public":"personal"
            let nextSystem=initial ? scope.initiallySystem:(system && scope.systemVisible)
            if system != nextSystem {failure=nil;selectSystem(nextSystem)}
            else if loadEntries {failure=nil;await load(reset:true)}
        } catch {if current(),kindGeneration==request,!Task.isCancelled,!(error is CancellationError),(error as? ClientFailure)?.code != "session_closed" {failure=message(error)}}
    }
    private func load(reset:Bool=false) async {
        guard online,current(),rangeAvailable,!working,let session,let directory=operationDirectory else {return}
        if loading && !reset {return}
        let request=UUID();loadGeneration=request
        let selectedSystem=system
        loading=true;failure=nil;mutationFailed=false
        defer {if current(),loadGeneration==request,system==selectedSystem {loading=false}}
        let target=reset ? 1:page+1
        do {
            let result=try await model.service.trash(directory:directory,page:target,system:selectedSystem,expectedSession:session)
            try Task.checkCancellation()
            guard current(),loadGeneration==request,system==selectedSystem else {return}
            var known=Set((reset ? []:rows).map(\.id));let added=result.items.filter {known.insert($0.id).inserted}
            rows=(reset ? []:rows)+added
            if reset { selectedIDs.formIntersection(rows.map(\.id)) }
            page=target;more=result.hasMore && !added.isEmpty;loaded=true
        } catch {
            if current(),loadGeneration==request,system==selectedSystem,!Task.isCancelled,!(error is CancellationError),(error as? ClientFailure)?.code != "session_closed" {
                failure=message(error)
                if selectedSystem,(error as? ClientFailure)?.code == "permission_denied" {reloadAfterPermissionFailure()}
            }
        }
    }
    private func message(_ error:Error)->String {
        switch (error as? ClientFailure)?.code {
        case "permission_denied": return "product.trash_permission_required"
        case "not_cached": return "error.offline_not_cached"
        case "unsupported": return "product.trash_operation_unsupported"
        case "not_found": return "product.trash_item_missing"
        default: return "product.file_operation_failed"
        }
    }
    private var deletionPresented:Binding<Bool> {
        let confirmationID=deleting?.id
        return Binding(get:{confirmationID != nil && deleting?.id==confirmationID},set:{value in
            if !value,deleting?.id==confirmationID {deleting=nil}
        })
    }
    private func invalidateSourcePresentation() {
        retireScope();kindGeneration=UUID();loadGeneration=UUID();loading=false;kindLoading=false
        rows=[];loaded=false;more=false;resolvedScope=nil;kind=nil;restoredName=nil
        failure="product.search_location_failed"
    }
    private func retireScope() {
        scopeID=UUID();operationID=nil;operationJob?.cancel();operationJob=nil;working=false
        endSelection();batchReport=nil;deleting=nil;details=nil;showingHelp=false
    }
    private func selectSystem(_ value:Bool) {
        guard value != system,!working,resolvedScope != nil,(value ? systemVisible:resolvedScope?.application != nil) else {return}
        retireScope();loadGeneration=UUID();loading=false;system=value
    }
    private func rowIsCurrent(_ item:ClientTrashItem,scope:UUID)->Bool {
        current() && rangeAvailable && scopeID==scope && item.systemTrash==system && rows.contains(where:{$0.id==item.id})
    }
    private func confirmDeletion(_ confirmation:DeletionConfirmation) {
        guard deleting?.id==confirmation.id,rowIsCurrent(confirmation.item,scope:confirmation.scope),!working else {return}
        deleting=nil
        operate(confirmation.item,restore:false,scope:confirmation.scope)
    }
    private func operationIsCurrent(_ operation:UUID,scope:UUID)->Bool {
        current() && scopeID==scope && operationID==operation
    }
    private func operate(_ item:ClientTrashItem,restore:Bool,scope:UUID) {
        guard online,rowIsCurrent(item,scope:scope),!working,model.canMutateFiles,let session,let directory=operationDirectory else {return}
        let operation=UUID(),fileOwner=entry.origin.fileOwner
        operationID=operation;working=true;failure=nil;mutationFailed=false;restoredName=nil;loadGeneration=UUID();loading=false
        operationJob=Task {
            defer {if operationID==operation {working=false;operationJob=nil;operationID=nil}}
            do {
                try Task.checkCancellation()
                guard operationIsCurrent(operation,scope:scope) else {return}
                var restored:String?
                if restore {restored=try await model.service.restoreTrash(directory:directory,item:item,expectedSession:session)}
                else {try await model.service.deleteTrash(directory:directory,item:item,expectedSession:session)}
                try Task.checkCancellation();guard operationIsCurrent(operation,scope:scope) else {return}
                if restore {restoredName=restored.map {($0 as NSString).lastPathComponent} ?? item.name}
                rows.removeAll {$0.id==item.id};working=false
                await load(reset:true)
                try Task.checkCancellation();guard operationIsCurrent(operation,scope:scope) else {return}
                if model.navigationIsCurrent(fileOwner) {model.list()}
            } catch {
                if operationIsCurrent(operation,scope:scope),!Task.isCancelled,!(error is CancellationError),
                   (error as? ClientFailure)?.code != "session_closed" {
                    mutationFailed=true
                    if restore {
                        switch (error as? ClientFailure)?.code {
                        case "unsupported", "invalid_params": failure="product.restore_original_unavailable"
                        case "permission_denied": failure="product.trash_permission_required"
                        case "not_found": failure="product.restore_original_failed"
                        default: failure="product.restore_original_failed"
                        }
                    } else {failure=message(error)}
                    if system,(error as? ClientFailure)?.code == "permission_denied" {reloadAfterPermissionFailure()}
                }
            }
        }
    }
    private func reloadAfterPermissionFailure() {
        // A denied system operation invalidates this range, not proof of a member role.
        systemPermissionRejected=true
        retireScope();loadGeneration=UUID();loading=false;rows=[];loaded=false;more=false
        model.invalidateAccountRole()
        // Do not automatically replay a denied system read, even if the role remains admin.
        Task {await loadKind(loadEntries:false)}
    }
}

/// Platform presentation and temporary file lifetime; content access stays in KMP.
private struct ProductFileSharePage:View {
    @ObservedObject var model:RemoteTestModel
    let node:RemoteNode
    @Binding var activeNode:RemoteNode?
    @Environment(\.dismiss) private var dismiss
    @State private var request=UUID()
    @State private var closed=false
    @State private var loading=true
    @State private var failed=false
    @State private var share:SystemShareExport?
    var body:some View {
        let presented=share
        NavigationStack {
            VStack(spacing:20) {
                Text(node.name).font(.headline).fixedSize(horizontal:false,vertical:true)
                if loading {ProgressView("product.preparing_share")}
                if failed {
                    Text("product.export_failed").foregroundStyle(.red)
                    Button("product.retry") {request=UUID()}
                }
                Spacer()
            }.padding().navigationTitle("product.share").navigationBarTitleDisplayMode(.inline)
                .toolbar {ToolbarItem(placement:.cancellationAction) {Button("product.cancel") {close()}}}
        }
        .task(id:request) {
            let expected=request
            guard !closed,share == nil,activeNode?.path==node.path,let session=model.account?.generation else {return}
            loading=true;failed=false
            do {
                let url=try await model.service.preparePreview(node,localOnly:model.browsingCache,expectedSession:session)
                guard !closed,request==expected,activeNode?.path==node.path,!Task.isCancelled,session==model.account?.generation else {
                    model.service.releaseFileShare(url);return
                }
                let owner=SystemShareExport(url:url,service:model.service)
                loading=false;share=owner
            } catch {
                if !closed,request==expected,activeNode?.path==node.path,!Task.isCancelled,session==model.account?.generation {loading=false;failed=true}
            }
        }
        .sheet(item:Binding(get:{share},set:{value in
            guard value == nil,let presented else {return}
            presented.retirePresentation()
            guard share?.id==presented.id else {return}
            close()
        })) {item in
            ShareSheet(url:item.url,preparePresentation:{item.handToSystem()},onCompleted:{
                item.finish()
                guard share?.id==item.id else {return}
                close()
            })
        }
        .onChange(of:model.account?.generation) {_ in close()}
        .onChange(of:activeNode?.path) {path in if path != node.path {retire()}}
        .onDisappear {if activeNode?.path != node.path {retire()}}
    }
    private func retire() {
        closed=true;share?.retirePresentation();share=nil
    }
    private func close() {retire();dismiss()}
}

final class ProductFileTransfer: ObservableObject, Identifiable {
    let id = UUID()
    let name: String
    let source: String
    let moving: Bool
    let session: UUID
    let additionalSources: [String]
    let batch: Bool
    let batchReceipt: RemoteTestModel.FileBatchReceipt?

    // iOS can recreate the sheet when switching displays within the same transfer.
    @Published fileprivate var stack: [ClientStorageEntry] = []
    @Published fileprivate var creating: ProductDirectoryNamePresentation?
    @Published fileprivate var folderName = ""
    @Published fileprivate var batchKeepBoth = true
    fileprivate var needsRecentDestination = true

    init(name: String, source: String, moving: Bool, session: UUID,
         additionalSources: [String] = [], batch: Bool = false,
         batchReceipt: RemoteTestModel.FileBatchReceipt? = nil) {
        self.name = name
        self.source = source
        self.moving = moving
        self.session = session
        self.additionalSources = additionalSources
        self.batch = batch
        self.batchReceipt = batchReceipt
    }
    var sources:[String] {[source]+additionalSources}
}

/// Copy/move presentation only; KMP owns authorized roots, paging and mutations.
struct ProductFileDestinationPicker:View {
    @ObservedObject var model:RemoteTestModel
    @ObservedObject var transfer: ProductFileTransfer
    let selected:(String)->Void
    var batchCompleted:(()->Void)?=nil
    @Environment(\.dismiss) private var dismiss
    @State private var rows:[ClientStorageEntry]=[]
    @State private var page=0
    @State private var more=false
    @State private var loading=false
    @State private var failure=false
    @State private var failedPage:Int?
    @State private var request=UUID()
    @State private var session:UUID?
    @State private var working=false
    @State private var operation:Task<Void,Never>?
    @State private var operationID=UUID()
    @State private var conflict=false
    @State private var openingRecent:String?
    @State private var recentUnavailable=false
    @State private var operationError:String?
    private var current:ClientStorageEntry? {transfer.stack.last}
    private func displayName(_ entry:ClientStorageEntry)->String {
        fileDestinationName(entry,personalRoot:model.personalRoot)
    }
    private var destinationLabel:String {
        guard let root=transfer.stack.first else {return ""}
        return RemoteClientService.formatDisplayPath(root:displayName(root),segments:transfer.stack.dropFirst().map(displayName),
            nativeRoot:root.path != model.personalRoot && root.path != RemoteClientService.publicSpaceRoot)
    }

    private var title:LocalizedStringKey {transfer.moving ? "product.move_to":"product.copy_to"}
    private var confirmTitle:LocalizedStringKey {transfer.moving ? "product.move_here":"product.copy_here"}
    private var batchSelectionCurrent:Bool {
        !transfer.batch || transfer.batchReceipt.map {model.fileBatchSelectionIsCurrent($0)} == true
    }
    private var validDestination:Bool {
        guard let current else {return false}
        return transfer.sources.allSatisfy {RemoteClientService.destinationAllowed(source:$0,destination:current.path,moving:transfer.moving)}
    }
    private func canVisit(_ row:ClientStorageEntry)->Bool {
        transfer.sources.allSatisfy {RemoteClientService.destinationAllowed(source:$0,destination:row.path,moving:false)}
    }
    var body:some View {
        NavigationStack {
            VStack(spacing:0) {
                Text(String.localizedStringWithFormat(ProductStrings.text("product.selected_item_count", tableName: "ItemCounts", comment: ""), transfer.sources.count)).font(.caption).foregroundStyle(.secondary).padding(.top,8)
                if current != nil {Text(destinationLabel).font(.subheadline).fixedSize(horizontal:false,vertical:true).padding(8).accessibilityIdentifier("file-transfer-destination")}
                else {Text("product.select_destination").font(.caption).foregroundStyle(.secondary).padding(8)}
                if loading && rows.isEmpty {ProgressView().padding()}
                if current == nil && recentUnavailable {Text("product.recent_destination_unavailable").font(.caption).foregroundStyle(.secondary)}
                if let operationError {Text(LocalizedStringKey(operationError)).font(.caption).foregroundStyle(.red).fixedSize(horizontal:false,vertical:true).padding(8)}
                if working {ProgressView().padding(8)}
                if failure {
                    Text("product.file_operation_failed").foregroundStyle(.red).padding(8)
                    Button("product.retry") {
                        guard let retry=failedPage else {return}
                        let owner=request, directory=current?.path, scope=model.account?.generation
                        Task {
                            guard request==owner,current?.path==directory,model.account?.generation==scope else {return}
                            await load(retryPage:retry)
                        }
                    }.disabled(loading)
                }
                List {
                    ForEach(rows) {row in
                        Button {recentUnavailable=false;transfer.stack.append(row)} label: {Label(displayName(row),systemImage:"folder").frame(minHeight:44)}.disabled(working || !canVisit(row))
                    }
                    if more && !failure {ProgressView().onAppear {Task {await load()}}.id(page)}
                }.listStyle(.plain)
                if current != nil {
                    Button("product.new_folder") {if let current,let session {transfer.folderName="";transfer.creating=ProductDirectoryNamePresentation(parent:current.path,session:session)}}.disabled(working || loading || failure || !model.canMutateFiles)
                }
                if transfer.batch {
                    Picker("product.file_conflict",selection:$transfer.batchKeepBoth) {
                        Text("product.keep_both").tag(true)
                        Text("product.skip_item").tag(false)
                    }.pickerStyle(.segmented).padding(.horizontal).disabled(working)
                }
                Button(confirmTitle) {submit()}
                    .buttonStyle(.borderedProminent).padding().disabled(!validDestination || page==0 || loading || failure || working || !model.canMutateFiles || !batchSelectionCurrent)
            }.navigationTitle(title).navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement:.cancellationAction) {Button("product.cancel") {dismiss()}.disabled(working)}
                    ToolbarItem(placement:.navigationBarTrailing) {if !transfer.stack.isEmpty {Button("product.parent_directory") {transfer.stack.removeLast()}.disabled(working)}}
                }
        }.task(id:current?.path) {
            rows=[];page=0;more=false;failedPage=nil;operationError=nil
            guard let owner = model.account?.generation, owner == transfer.session else { return }
            session = owner
            if transfer.needsRecentDestination {
                loading = true
                do {
                    let recent = try await model.service.recentTransferDestination(
                        sources: transfer.sources, moving: transfer.moving, session: owner)
                    guard !Task.isCancelled, model.account?.generation == owner else { return }
                    transfer.needsRecentDestination = false
                    if let recent {
                        if !recent.isEmpty {
                            openingRecent = recent.last?.path
                            transfer.stack = recent
                            return
                        }
                        recentUnavailable = true
                    }
                } catch {
                    guard !Task.isCancelled, model.account?.generation == owner else { return }
                    transfer.needsRecentDestination = false
                    recentUnavailable = true
                }
            }
            await load(reset:true)
        }
        .interactiveDismissDisabled(working)
        .onDisappear {request=UUID();operation?.cancel()}
        .onChange(of:model.account?.generation) {_ in operation?.cancel();dismiss()}
        .alert("product.file_conflict",isPresented:$conflict) {
            Button("product.keep_both") {submit(keepBoth:true)}
            Button("product.skip_item") {dismiss()}
            Button("product.choose_another_location",role:.cancel) {}
        } message: {Text(transfer.name+"\n"+ProductStrings.text("product.file_conflict_message",comment:""))}
        .sheet(item:$transfer.creating) {form in
            ProductNameForm(title:"product.new_folder",value:$transfer.folderName,available:!working && model.canMutateFiles,isCurrent:{transfer.creating?.id==form.id},close:{if transfer.creating?.id==form.id {transfer.creating=nil}}) {done in createFolder(form:form,completion:done)}.id(form.id)
        }
    }
    private func submit(keepBoth:Bool=false) {
        guard !working,validDestination,model.canMutateFiles,let current,let session,session==model.account?.generation else {return}
        guard transfer.session==session else {dismiss();return}
        if transfer.batch {guard let receipt=transfer.batchReceipt,model.fileBatchSelectionIsCurrent(receipt) else {return}}
        let destinationEntries=transfer.stack
        let invocation=UUID();operationID=invocation
        working=true;operationError=nil
        operation=Task {
            defer {if operationID==invocation {working=false;operation=nil}}
            do {
                try Task.checkCancellation()
                guard model.account?.generation==session else {return}
                if transfer.batch {
                    guard let receipt=transfer.batchReceipt,model.fileBatchSelectionIsCurrent(receipt) else {return}
                    let result=await model.performFileBatch(receipt:receipt,action:transfer.moving ? "move":"copy",destination:current.path,keepBoth:transfer.batchKeepBoth,destinationEntries:destinationEntries)
                    guard !Task.isCancelled,operationID==invocation,model.fileBatchSourceIsCurrent(receipt) else {return}
                    if result != nil {batchCompleted?()}
                    else if !model.fileOperationMessage.isEmpty {operationError=model.fileOperationMessage}
                    return
                }
                let result=try await model.service.transferFile(source:transfer.source,destination:current.path,moving:transfer.moving,keepBoth:keepBoth)
                try Task.checkCancellation()
                guard model.account?.generation==session else {return}
                selected(destinationLabel+" / "+(result as NSString).lastPathComponent)
            } catch {
                guard model.account?.generation==session,!Task.isCancelled else {return}
                let code = (error as? ClientFailure)?.code ?? ""
                switch code {
                case "already_exists": conflict = true
                case "not_found": operationError = "product.transfer_path_missing"
                case "permission_denied": operationError = "error.permission_denied"
                default:
                    operationError = RemoteClientService.isDefiniteFileFailure(code)
                        ? "product.file_operation_rejected" : "product.file_operation_uncertain"
                }
            }
        }
    }
    private func createFolder(form:ProductDirectoryNamePresentation,completion:@escaping (String?)->Void) {
        guard transfer.creating?.id==form.id,!working,form.session==model.account?.generation,form.parent==current?.path,model.canMutateFiles else {return}
        let session=form.session
        let name=transfer.folderName
        working=true;operationError=nil
        operation=Task {
            defer {working=false;operation=nil}
            do {
                try Task.checkCancellation()
                guard model.account?.generation==session else {return}
                _ = try await model.service.createDestination(parent:form.parent,name:name)
                try Task.checkCancellation()
                guard model.account?.generation==session else {return}
                completion(nil)
                await load(reset:true)
            } catch {
                if model.account?.generation==session,!Task.isCancelled {
                    completion(model.fileNameFailure(error))
                }
            }
        }
    }
    private func load(reset:Bool=false,retryPage:Int?=nil) async {
        if loading && !reset {return}
        guard let session=model.account?.generation else {return}
        let id=UUID();request=id;loading=true;failure=false
        let directory=current?.path;let target=retryPage ?? (reset ? 1:page+1)
        let replaceWindow=target==1
        defer {if request==id {loading=false}}
        do {
            let result=try await model.service.restoreDestinations(directory:directory,page:target)
            try Task.checkCancellation()
            guard request==id,session==model.account?.generation,directory==current?.path else {return}
            openingRecent=nil
            var known=Set((replaceWindow ? []:rows).map(\.id))
            let added=result.items.filter {known.insert($0.id).inserted}
            rows=(replaceWindow ? []:rows)+added;more=result.hasMore && !added.isEmpty;page=target;failedPage=nil
        } catch {
            guard request==id,session==model.account?.generation,directory==current?.path,!Task.isCancelled else {return}
            if let directory, openingRecent==directory && target==1 {
                openingRecent=nil;recentUnavailable=true;transfer.stack=[]
            } else { failure=true;failedPage=target }
        }
    }
}

/// UIKit supplies the two finger positions before pinch recognition. Use the
/// actual moving midpoint, including a diagonal drag or a reversal before lift.
private final class AlbumPinchRecognizer: UIPinchGestureRecognizer {
    private var contacts: Set<UITouch> = []
    private var distance: CGFloat = 0
    private(set) var start: CGPoint?
    private(set) var point = CGPoint.zero
    private(set) var factor: CGFloat = 1
    private(set) var rejected = false
    var interrupt: (() -> Void)?

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
        if contacts.isEmpty { interrupt?() }
        contacts.formUnion(touches)
        if contacts.count > 2 { rejected = true; interrupt?() }
        sample()
        super.touchesBegan(touches, with: event)
    }
    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent) {
        sample()
        super.touchesMoved(touches, with: event)
    }
    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent) {
        sample()
        super.touchesEnded(touches, with: event)
        contacts.subtract(touches)
    }
    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent) {
        rejected = true
        interrupt?()
        super.touchesCancelled(touches, with: event)
        contacts.subtract(touches)
    }
    override func reset() {
        super.reset()
        contacts.removeAll()
        start = nil; factor = 1; distance = 0; rejected = false
    }
    private func sample() {
        guard !rejected, contacts.count == 2, let view else { return }
        let pair = contacts.map { $0.location(in: view) }
        let length = hypot(pair[0].x - pair[1].x, pair[0].y - pair[1].y)
        guard length.isFinite, length > 0 else { return }
        point = CGPoint(x: (pair[0].x + pair[1].x) / 2 - view.bounds.minX,
                        y: (pair[0].y + pair[1].y) / 2 - view.bounds.minY)
        if start == nil { start = point; distance = length }
        factor = length / distance
    }
}

/// Reuse the same cell geometry as range selection. A marker may be replaced
/// during a level change, while the viewport transition belongs to the album.
private struct PhotoGridPinch: UIViewRepresentable {
    var wall: WallPages?
    let frames: [String: CGRect]
    let motion: GridMagnification
    let level: Int32
    let change: (CGFloat, String, UnitPoint) -> Int32?
    let interaction: () -> Void
    var denseColumns = 0
    var denseEnds = [Int]()

    func makeUIView(context: Context) -> Marker { Marker() }
    func updateUIView(_ view: Marker, context: Context) {
        if let previous = view.grid, previous.wall !== wall || previous.level != level {
            view.cancelTracking()
        }
        if let previous = view.grid?.wall, previous !== wall, previous.geometry === view {
            previous.geometry = nil
        }
        view.grid = self
        wall?.geometry = view
        view.checkDestination()
    }
    static func dismantleUIView(_ view: Marker, coordinator: Void) {
        if let wall = view.grid?.wall, wall.geometry === view { wall.geometry = nil }
        view.detach()
        view.grid = nil
    }

    final class Marker: UIView, WallGeometry {
        var grid: PhotoGridPinch?
        private weak var scroll: UIScrollView?
        private var tracking = false
        private var settlement: Task<Void, Never>?
        private lazy var pinch: AlbumPinchRecognizer = {
            let gesture = AlbumPinchRecognizer(target: self, action: #selector(pinched))
            gesture.interrupt = { [weak self] in
                guard let self, let grid = self.grid else { return }
                self.tracking = false
                grid.motion.clear()
            }
            return gesture
        }()

        override func didMoveToWindow() {
            super.didMoveToWindow()
            detach()
            guard window != nil else { return }
            var ancestor = superview
            while let view = ancestor {
                if let container = view as? UIScrollView {
                    scroll = container
                    container.addGestureRecognizer(pinch)
                    container.panGestureRecognizer.addTarget(self,action:#selector(moved(_:)))
                    checkDestination()
                    return
                }
                ancestor = view.superview
            }
        }

        @objc private func moved(_ pan:UIPanGestureRecognizer) {
            if pan.state == .began { grid?.interaction() }
        }
        var isScrolling: Bool {
            guard let scroll else { return false }
            return scroll.isTracking || scroll.isDragging || scroll.isDecelerating
        }
        func firstVisibleRank() -> Int? {
            guard let scroll, window != nil, let grid else { return nil }
            let viewport = convert(scroll.bounds, from: scroll).intersection(bounds)
            guard !viewport.isEmpty else { return nil }
            return grid.frames.lazy.compactMap { key, frame -> Int? in
                guard key.first == "@", frame.intersects(viewport) else { return nil }
                return Int(key.dropFirst())
            }.min()
        }
        func cancelTracking() {
            if tracking { grid?.motion.clear() }
            tracking = false
        }
        func detach() {
            cancelTracking()
            settlement?.cancel(); settlement = nil
            scroll?.panGestureRecognizer.removeTarget(self,action:#selector(moved(_:)))
            scroll?.removeGestureRecognizer(pinch)
            scroll = nil
        }

        private var rtl: Bool { effectiveUserInterfaceLayoutDirection == .rightToLeft }
        private func photo(in scroll: UIScrollView, grid: PhotoGridPinch, at point: CGPoint,
                           matching id: String? = nil) -> GridPinchGeometry? {
            let viewport = convert(scroll.bounds, from: scroll)
            let local = CGPoint(x: viewport.minX + point.x, y: viewport.minY + point.y)
            return GridPinchGeometry.photo(in: grid.frames, nearest: local, viewport: viewport,
                                           columns: grid.denseColumns, ends: grid.denseEnds, rtl: rtl, matching: id)?
                .offset(x: -viewport.minX, y: -viewport.minY)
        }

        func checkDestination() {
            guard let grid, grid.motion.target == grid.level, settlement == nil, scroll != nil else { return }
            // Allow SwiftUI to apply scrollTo before resolving the new cell.
            settlement = Task { @MainActor [weak self] in
                defer { self?.settlement = nil }
                for _ in 0..<12 {
                    try? await Task.sleep(for: .milliseconds(16))
                    guard !Task.isCancelled, let self, let scroll = self.scroll, let grid = self.grid,
                          grid.motion.target == grid.level, let focus = grid.motion.focus else { return }
                    if let cell = self.photo(in: scroll, grid: grid, at: focus.center, matching: focus.id) {
                        grid.motion.settle(in: scroll, wall: grid.wall, level: grid.level, photo: cell)
                        return
                    }
                }
            }
        }

        @objc private func pinched() {
            guard let scroll, let grid, !pinch.rejected else { return }
            switch pinch.state {
            case .began:
                guard let origin = pinch.start,
                      CGRect(origin: .zero, size: scroll.bounds.size).contains(origin),
                      let cell = photo(in: scroll, grid: grid, at: origin) else { return }
                grid.interaction()
                grid.motion.begin(in: scroll, wall: grid.wall, level: grid.level, photo: cell, point: origin)
                tracking = grid.motion.focus != nil
                fallthrough
            case .changed, .ended:
                guard tracking else { return }
                grid.motion.move(in: scroll, wall: grid.wall, point: pinch.point, scale: pinch.factor, rtl: rtl)
                guard pinch.state == .ended else { return }
                tracking = false
                let next = PhotoGridZoom.shared.afterPinch(level: grid.level, scale: Double(pinch.factor))
                guard next != grid.level, let id = grid.motion.focus?.id,
                      let point = grid.motion.anchor(next: next) else { grid.motion.finish(nil); return }
                grid.motion.finish(grid.change(pinch.factor, id, point))
            case .cancelled, .failed:
                if tracking { grid.motion.finish(nil) }
                tracking = false
            default: break
            }
        }
    }
}

private struct AlbumDownloadChoice:Identifiable {
    let id = UUID()
    let session:UUID
    let albums:[RemoteAlbum]
}

private struct AlbumDownloadSheet:View {
    let choice:AlbumDownloadChoice
    @ObservedObject var model:RemoteTestModel
    let accepted:([String])->Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var zip=false
    @State private var working=false
    @State private var error=""
    @State private var queued=Set<String>()
    private var pending:[RemoteAlbum] {choice.albums.filter { !queued.contains($0.id) }}
    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("product.download_album",selection:$zip) {
                        Text("product.album_import_library").tag(false)
                        Text("product.album_import_zip").tag(true)
                    }.pickerStyle(.inline).disabled(working || !queued.isEmpty)
                    ForEach(pending) { album in
                        Text(verbatim:zip ? String(format:ProductStrings.text("product.download_album_message",comment:""),album.name) : album.name)
                    }
                    if zip {
                        Text("product.tasks")
                        Text("product.album_import_extract").font(.footnote).foregroundStyle(.secondary)
                    }
                }
                if !error.isEmpty {
                    Section {
                        Text(LocalizedStringKey(error))
                        if error == "product.photo_album_access_denied" {
                            Button("product.album_import_open_settings") {
                                if let url=URL(string:UIApplication.openSettingsURLString) { openURL(url) }
                            }
                        }
                    }
                }
                if working {ProgressView()}
            }
            .navigationTitle("product.download_album").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement:.cancellationAction) {
                    Button("action.cancel") {dismiss()}.disabled(working)
                }
                ToolbarItem(placement:.confirmationAction) {
                    Button(LocalizedStringKey(error.isEmpty ? "product.download" : "product.retry")) {working=true}
                        .disabled(working || pending.isEmpty || !model.canMutateFiles || model.browsingCache)
                }
            }
        }
        .interactiveDismissDisabled(working)
        .onChange(of:zip) { _ in error="" }
        .task(id:working) {if working {await submit()}}
    }
    @MainActor private func submit() async {
        defer {working=false}
        guard choice.session == model.account?.generation, model.canMutateFiles, !model.browsingCache else {return}
        error=""
        do {
            if zip {
                for album in pending {
                    try Task.checkCancellation()
                    guard model.account?.generation == choice.session else {return}
                    try await model.service.downloadAlbum(id:album.id,name:album.name)
                    guard model.account?.generation == choice.session else {return}
                    queued.insert(album.id)
                    accepted([album.id])
                }
                model.albumRefreshNotice="product.download_queued"
                await model.loadDownloads()
            } else {
                let result = try await model.service.importAlbums(pending,expectedSession:choice.session)
                guard !Task.isCancelled, model.account?.generation == choice.session else {return}
                model.trackAlbum(result.id,session:choice.session,skipped:result.skipped)
                accepted(pending.map(\.id))
            }
            dismiss()
        } catch {
            guard !Task.isCancelled, model.account?.generation == choice.session else {return}
            switch (error as? ClientFailure)?.code {
            case "photo_album_access_denied": self.error="product.photo_album_access_denied"
            case "album_import_empty": self.error="product.album_import_empty"
            default: self.error="product.download_failed"
            }
        }
    }
}

private struct ProductAlbums: View {
    @Binding var selecting: Bool
    @ObservedObject var model:RemoteTestModel
    @Environment(\.openURL) private var openURL
    @Binding var uploadTarget: RemoteAlbum?
    let refreshRequest: UUID
    @Binding var createdAlbum:RemoteAlbum?
    @Binding var collectionEditor: AlbumCollectionPresentation?
    let createCollection: (UUID) -> Void
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let backup:()->Void
    @State private var overview = false
    @State private var selectedAlbum: RemoteAlbum?
    @State private var createdCollection: RemoteCollection?
    @State private var albumInfo = false
    @State private var reanalysis: ProductReanalysisTarget?
    @State private var albumDownload:AlbumDownloadChoice?
    @State private var chosen = Set<String>()
    @State private var batchTask: Task<Void, Never>?
    @State private var batchToken: UUID?
    @State private var batchNotice = ""

    private struct AlbumDeletion {
        let session: UUID
        let album: String
        let filter: String
        let nodes: [RemoteNode]
    }
    @State private var deletion: AlbumDeletion?
    @State private var confirmDeletion = false
    @State private var confirmPermanent = false

    private func captureDeletion() {
        guard let session = model.account?.generation, let album = model.albumID,
              currentMedia, !showingOverview, model.canMutateFiles, !model.browsingCache else { return }
        let nodes = selectionNodes.filter { chosen.contains($0.id) }
        guard !nodes.isEmpty else { return }
        deletion = AlbumDeletion(session: session, album: album, filter: filter, nodes: nodes)
        confirmDeletion = true
    }

    private func deleteSelection(_ action: String) {
        guard let target = deletion, batchToken == nil, selecting, !model.browsingCache,
              model.canMutateFiles, target.session == model.account?.generation,
              target.album == model.albumID, target.filter == filter,
              Set(target.nodes.map(\.id)) == chosen else { return }
        let token = UUID()
        deletion = nil
        batchToken = token
        batchNotice = ""
        model.cancelAlbumLoading()
        batchTask = Task { @MainActor in
            defer { if batchToken == token { batchToken = nil; batchTask = nil } }
            do {
                let result = try await model.service.performFileBatch(paths:target.nodes.map(\.path),
                    action:action, expectedSession:target.session)
                guard batchToken == token, model.account?.generation == target.session,
                      model.albumID == target.album, filter == target.filter else { return }
                let paths = Set(result.items.filter { $0.status == "success" }.map(\.path))
                let ids = Set(target.nodes.filter { paths.contains($0.path) }.map(\.id))
                chosen.subtract(ids)
                model.albumNodes.removeAll { ids.contains($0.id) }
                if let index = model.albums.firstIndex(where: { $0.id == target.album }) {
                    model.albums[index].count = max(0, model.albums[index].count - ids.count)
                }
                if result.items.contains(where: { $0.status != "success" }) {
                    batchNotice = result.items.contains(where: { $0.status == "uncertain" })
                        ? "product.file_operation_uncertain" : "product.file_operation_rejected"
                }
                let previousRevision = model.albumWindowRevision
                await model.refreshAlbumMedia()
                if batchToken == token, !ids.isEmpty, model.albumWindowRevision == previousRevision {
                    model.invalidateAlbumWindow()
                }
                if batchToken == token && chosen.isEmpty { selecting = false }
            } catch {
                guard batchToken == token, model.account?.generation == target.session else { return }
                batchNotice = "product.file_operation_uncertain"
            }
        }
    }

    @State private var selectionWindows: [Int:[RemoteNode]] = [:]
    @State private var offscreenChoices: [String:RemoteNode] = [:]
    private var loadedNodes: [RemoteNode] {
        guard selecting, visibleWall != nil else {return filtered}
        return selectionWindows.keys.sorted().flatMap {selectionWindows[$0] ?? []}
    }
    private var selectionNodes: [RemoteNode] {
        guard selecting, visibleWall != nil else {return filtered}
        return loadedNodes + offscreenChoices.values
    }
    private func trackWindow(_ page: Int, _ nodes: [RemoteNode]) {
        guard selectionWindows[page] == nil else { return }
        selectionWindows[page] = nodes
        if !offscreenChoices.isEmpty {
            for node in nodes where offscreenChoices[node.id] != nil { offscreenChoices[node.id] = nil }
        }
    }
    private func releaseWindow(_ page: Int) {
        guard let nodes = selectionWindows.removeValue(forKey: page) else { return }
        for node in nodes where chosen.contains(node.id) { offscreenChoices[node.id] = node }
    }
    private var loadedIDs: Set<String> {
        showingOverview ? Set(model.albums.map(\.id)) : Set(loadedNodes.map(\.id))
    }
    private func toggleChoice(_ id: String) {
        if !chosen.insert(id).inserted { chosen.remove(id) }
    }
    private func endPicking() {
        deletion = nil; confirmDeletion = false; confirmPermanent = false
        batchTask?.cancel()
        batchTask = nil
        batchToken = nil
        chosen.removeAll()
        selectionWindows.removeAll()
        offscreenChoices.removeAll()
        selecting = false
    }
    private func downloadChoices() {
        guard let session = model.account?.generation, model.canMutateFiles, batchToken == nil else { return }
        let albums = showingOverview ? model.albums.filter { chosen.contains($0.id) } : []
        let nodes = showingOverview ? [] : selectionNodes.filter { chosen.contains($0.id) }
        if !albums.isEmpty {
            albumDownload = AlbumDownloadChoice(session:session,albums:albums)
            return
        }
        guard !nodes.isEmpty else { return }
        let token = UUID()
        batchToken = token
        batchNotice = ""
        batchTask = Task { @MainActor in
            defer { if batchToken == token { batchToken = nil; batchTask = nil } }
            do {
                if !nodes.isEmpty {
                    let result = try await model.service.performFileBatch(paths:nodes.map(\.readPath), action:"download", expectedSession:session)
                    guard batchToken == token, model.account?.generation == session else { return }
                    let queued = Set(result.items.filter { $0.status == "success" }.map(\.path))
                    chosen.subtract(nodes.filter { queued.contains($0.readPath) }.map(\.id))
                    if result.items.contains(where: { $0.status != "success" }) { batchNotice = "product.download_failed"; return }
                }
                guard batchToken == token, model.account?.generation == session else { return }
                selecting = false
                model.albumRefreshNotice = "product.download_queued"
                await model.loadDownloads()
            } catch {
                guard batchToken == token, model.account?.generation == session, !Task.isCancelled else { return }
                batchNotice = (error as? ClientFailure)?.code == "photo_album_access_denied" ? "product.photo_album_access_denied" : "product.download_failed"
            }
        }
    }
    private var selectionBar: some View {
        HStack {
            Text(String.localizedStringWithFormat(ProductStrings.text("product.selected_item_count", tableName:"ItemCounts", comment:""), chosen.count))
            Spacer(minLength:2)
            Button("product.select_all_displayed") {
                let ids = loadedIDs
                if ids.isSubset(of: chosen) { chosen.subtract(ids) } else { chosen.formUnion(ids) }
            }.disabled(loadedIDs.isEmpty)
            Button("product.download", action:downloadChoices).disabled(chosen.isEmpty || !model.canMutateFiles || model.browsingCache)
            if !showingOverview {
                Button(role:.destructive, action:captureDeletion) {
                    Image(systemName:"trash").frame(minWidth:44,minHeight:44)
                }.accessibilityLabel("product.delete")
                    .disabled(chosen.isEmpty || !model.canMutateFiles || model.browsingCache)
            }
            Button("action.done", action:endPicking)
        }.font(.subheadline).padding(.horizontal,12).frame(minHeight:44).disabled(batchToken != nil)
    }
    private var displayedAlbum: RemoteAlbum? { selectedAlbum.map { selected in model.albums.first { $0.id == selected.id } ?? selected } }
    private var showingOverview: Bool { overview && selectedAlbum == nil }
    private var currentMedia: Bool { model.albumID == (selectedAlbum?.id ?? "*") && model.albumFilter == filter }
    private var hasMore: Bool { showingOverview ? model.moreAlbums : currentMedia && model.moreAlbumMedia }
    private var errorKey: String {
        let key = showingOverview ? (model.status.hasPrefix("error.") ? model.status : "") : model.albumError
        if key == "error.not_found", selectedAlbum != nil { return "product.album_not_found" }
        return key == "error.not_cached" ? "error.offline_not_cached" : key
    }
    private var loading: Bool { showingOverview ? model.busy : model.albumLoading }
    private var isEmpty: Bool { showingOverview ? (model.albums.isEmpty && model.collections.isEmpty) : filtered.isEmpty }
    private var collectionHeader: some View {
        HStack(spacing:8) {
            if let collection=model.openCollection {
                Button { endPicking(); model.showCollection(nil) } label: {
                    Image(systemName:"chevron.left").frame(width:44,height:44)
                }.accessibilityLabel(Text("product.album_back")).disabled(model.busy)
                Text(collection.name).font(.headline).lineLimit(2)
            } else { Text("product.my_albums").font(.headline) }
            Spacer(minLength:4)
            if model.supportsCollections != false, !selecting,
               !model.browsingCache, model.account?.offline == false, let session = model.account?.generation {
                if let collection = model.openCollection {
                    if model.supportsCollections == true {
                        Button("library.edit_collection") {
                            guard model.account?.generation == session, model.openCollection?.id == collection.id else { return }
                            collectionEditor = AlbumCollectionPresentation(session:session, collection:collection)
                        }.frame(minHeight:44).disabled(model.busy || !model.canMutateFiles)
                    }
                } else {
                    Button {
                        guard model.openCollection == nil else { return }
                        createCollection(session)
                    } label: {
                        Image(systemName:"rectangle.stack.badge.plus").font(.title3)
                            .frame(width:44,height:44,alignment:.trailing).contentShape(Rectangle())
                    }
                    .accessibilityLabel(Text("library.new_collection"))
                    .disabled(model.busy || !model.canMutateFiles)
                }
            }
        }.padding(.horizontal,16)
    }
    private func loadMore() {
        if showingOverview { model.listAlbums(next:true) } else { model.nextAlbumPage() }
    }
    private func retry() {
        if errorKey == "product.download_failed", let album = displayedAlbum, let session=model.account?.generation {
            albumDownload=AlbumDownloadChoice(session:session,albums:[album])
        }
        else if model.albumRefreshFailed { Task { await refresh() } }
        else if showingOverview { model.listAlbums(next:!model.albums.isEmpty && model.moreAlbums) }
        else if currentMedia { model.nextAlbumPage() }
        else { model.openAlbum(selectedAlbum?.id ?? "*",name:selectedAlbum?.name ?? "",filter:filter) }
    }
    private func refresh() async {
        cancelYears()
        magnification.clear()
        if showingOverview { await model.refreshAlbumOverview() }
        else {
            if selecting && visibleWall != nil { endPicking() }
            guard !awaitingWall else { return }
            await model.refreshAlbumMedia(keepVisible:visibleWall != nil)
        }
    }
    @State private var filter = "all"
    private var filtered:[RemoteNode] {
        currentMedia ? model.albumNodes : []
    }
    @State private var savedZoom = PhotoGridZoom.shared.photos
    private var zoom: Int32 {
        get { PhotoGridZoom.shared.restored(level:savedZoom) }
        nonmutating set { savedZoom=PhotoGridZoom.shared.restored(level:newValue) }
    }
    private struct YearOptions: Identifiable {
        let id = UUID()
        let context: AlbumYearContext
        let selection: AlbumYearSelection
        let years: [String]
        let current: String?
    }
    private struct YearRead: Identifiable {
        let id = UUID()
        let context: AlbumYearContext
        let choice: (selection: AlbumYearSelection, year: String)?
    }
    @State private var yearRead: YearRead?
    @State private var yearOptions: YearOptions?
    @State private var landing: AlbumYearLanding?
    @State private var yearFocusReturn = 0
    @State private var noYearMethod: UUID?

    private var yearScope: WallScope? {
        guard !showingOverview, currentMedia, model.supportsAlbumTimeline, !model.authenticationRequired,
              !model.needsPasswordChange, let session=model.account?.generation else { return nil }
        return WallScope(session:session,album:selectedAlbum?.id ?? "*",filter:filter,
                         zone:wallZone.identifier,refresh:model.albumWindowRevision)
    }
    private var yearContext: AlbumYearContext? {
        guard let scope=yearScope, scope.session != noYearMethod, !selecting,
              !model.presentingMedia, model.service.account?.generation == scope.session else {return nil}
        return AlbumYearContext(scope:scope,level:zoom,layout:visibleWall?.layoutID,online:!model.browsingCache)
    }
    private func cancelYears() {
        if yearRead != nil { yearRead=nil }
        if yearOptions != nil { yearOptions=nil }
    }
    private func openYears() {
        guard let context=yearContext else {return}
        magnification.clear()
        yearRead=YearRead(context:context,choice:nil)
    }
    private func chooseYear(_ year:String, from options:YearOptions) {
        guard yearOptions?.id == options.id, options.context == yearContext else {return}
        yearOptions=nil
        yearRead=YearRead(context:options.context,choice:(options.selection,year))
    }
    private func browsingYear() -> String? {
        if let wall=visibleWall, let first=wall.firstVisibleRank {
            return wall.timeline.yearAt(ordinal:Int32(clamping:first))
        }
        let nodes=model.orderedAlbumPreview()
        guard let index=visiblePhotos.anchor(in:nodes) else {return nil}
        let date=RemoteTestModel.mediaDate(nodes[index])
        guard date != .distantPast else {return nil}
        var calendar=Calendar(identifier:.gregorian)
        calendar.timeZone=wallZone
        return String(format:"%04d",calendar.component(.year,from:date))
    }

    /// The normal menu never calls this. Read into a private snapshot and commit only the last choice.
    @MainActor private func readYears(_ read:YearRead) async {
        let context=read.context, scope=context.scope
        func valid() -> Bool {
            !Task.isCancelled && context.accepts(yearContext,expected:read.id,active:yearRead?.id,
                moved:visibleWall?.geometry?.isScrolling == true || magnification.focus != nil)
        }
        defer { if yearRead?.id == read.id {yearRead=nil} }
        guard valid() else {return}
        let failure=context.online ? "product.load_failed" : "library.year_jump_offline"
        do {
            guard let choice=read.choice else {
                let current=browsingYear()
                let options=try await model.service.openAlbumYears(id:scope.album,filter:scope.filter,zone:scope.zone,
                    session:scope.session,revision:String(scope.refresh),online:context.online)
                guard valid() else {return}
                guard let options else {model.albumRefreshNotice=failure;return}
                let years=options.summary.jumpYears.compactMap { $0.date }
                guard !years.isEmpty else {model.albumRefreshNotice="product.media_filter_empty";return}
                yearOptions=YearOptions(context:context,selection:options,years:years,current:current)
                return
            }
            let target=try await model.service.resolveAlbumYear(choice.year,in:choice.selection,session:scope.session)
            guard valid() else {return}
            guard let target,
                  let window=model.service.cachedTimelineWindow(target.timeline,page:Int(target.position.page),session:scope.session),
                  window.indices.contains(Int(target.position.local)),
                  let period=target.timeline.sections(level:context.level).first(where:{$0.offset==target.position.index}),
                  let date=period.date else {model.albumRefreshNotice=failure;return}
            let next=WallPages(target.timeline,scope:scope,service:model.service,localOnly:!context.online)
            next.stage(window,page:Int(target.position.page))
            guard target.publish() else {model.albumRefreshNotice=failure;return}
            wall?.invalidate()
            zoomAnchor=nil
            wallAnchor=nil
            failedScope=nil
            emptyScope=nil
            wallFailed=false
            wallRevision=scope.refresh
            wall=next
            landing=AlbumYearLanding(layout:next.layoutID,rank:Int(target.position.index),date:date)
            model.albumRefreshNotice=""
            model.completeAlbumWindow(scope,total:Int(target.timeline.total))
        } catch {
            guard valid() else {return}
            if let error=error as? ClientFailure {
                if WallScope.requiresPaging(code:error.code,detail:error.detail) { noYearMethod=scope.session }
                if WallScope.revokesAccess(error.code) {
                    wall?.invalidate()
                    wall=nil
                    failedScope=scope
                    landing=nil
                }
            }
            model.albumRefreshNotice=failure
        }
    }

    private func yearSpace(_ wall:WallPages) -> CGFloat {
        guard let landing, landing.layout == wall.layoutID else {return 0}
        let dense=zoom<=PhotoGridZoom.shared.month && !selecting
        let gap:CGFloat=dense ? 1 : 2
        let periods=wall.timeline.sections(level:zoom)
        guard let index=periods.firstIndex(where:{Int($0.offset)==landing.rank}) else {return 0}
        let header=floor(UIFont.preferredFont(forTextStyle:.subheadline).lineHeight)+(dense ? 16 : 6)
        return AlbumYearLanding.bottomSpace(viewport:wallViewport.height,width:max(1,wallViewport.width-4),
            columns:wallColumns,gap:gap,header:header,counts:periods[index...].lazy.map {Int($0.count)})
    }


    @Environment(\.scenePhase) private var albumScene
    @StateObject private var magnification = GridMagnification()
    private struct AlbumReadID:Hashable {
        let session:UUID?
        let overview:Bool
        let album:String?
        let collection:String?
        let filter:String
        let zone:String
    }
    @State private var wall:WallPages?
    // WallPages stays mounted across refreshes. Pass the committed value to both kinds of row.
    @State private var wallRevision:UInt64 = 0
    @State private var wallViewport: CGRect = .zero
    @State private var visiblePhotos = VisiblePhotoIDs()
    @State private var retryWindows=0
    @State private var retryTimeline=0
    private struct WallRequest:Equatable {
        let scope:WallScope?
        let attempt:Int
    }
    @State private var wallFailed=false
    @State private var wallAnchor:Int?
    @Environment(\.timeZone) private var wallZone
    @State private var emptyScope: WallScope?
    @State private var failedScope: WallScope?
    private var wallScope: WallScope? {
        guard let scope=yearScope else {return nil}
        if model.usesAlbumTimeline {return scope}
        return wall?.localOnly == true && wall?.scope == scope ? scope : nil
    }
    private var wallRequest: WallRequest { WallRequest(scope:wallScope, attempt:retryTimeline) }
    private var visibleWall: WallPages? {
        guard let wall, !wall.disposed, wall.localOnly == model.browsingCache, let scope = wallScope, scope.matchesLibrary(wall.scope) else { return nil }
        return scope == wall.scope || model.retainedWallRevision == scope.refresh ? wall : nil
    }
    private var wallEmpty: Bool { emptyScope != nil && emptyScope == wallScope }
    private var timelineFailed: Bool { failedScope != nil && failedScope == wallScope }
    private var awaitingWall: Bool {
        wallScope != nil && wallScope != visibleWall?.scope && !timelineFailed && !wallEmpty
    }

    @MainActor private func loadWall(_ request: WallRequest) async {
        guard !Task.isCancelled, request == wallRequest else { return }
        guard let target = request.scope else {
            wall?.invalidate()
            wall = nil
            failedScope = nil
            emptyScope = nil
            wallFailed = false
            return
        }
        if wall?.scope == target, wall?.disposed == false, wall?.localOnly == model.browsingCache { return }
        guard !model.browsingCache else {return}
        let previous = visibleWall
        if previous == nil {
            wall?.invalidate()
            wall = nil
            wallAnchor = nil
        }
        wallFailed = false
        failedScope = nil
        emptyScope = nil
        do {
            let data:AlbumTimeline
            if let cached=model.service.cachedAlbumTimeline(id:target.album,filter:target.filter,zone:target.zone,
                session:target.session,revision:String(target.refresh)) {
                data=cached
            } else {
                data=try await model.service.albumTimeline(id:target.album,filter:target.filter,zone:target.zone,
                    session:target.session,revision:String(target.refresh))
            }
            guard !Task.isCancelled, request == wallRequest else { return }
            let total = Int(data.total)
            guard total > 0 else {
                previous?.invalidate()
                wall = nil
                emptyScope = target
                model.completeAlbumWindow(target, total:0)
                return
            }
            let next = WallPages(data, scope:target, service:model.service)
            let size = Int(data.windowSize)
            func anchor() -> Int {
                min(max(previous?.firstVisibleRank ?? wallAnchor ?? 0, 0), total - 1)
            }
            // Stage the visible windows without detaching the old grid. The anchor can
            // move during a slow refresh. Never fetch intervening, off-screen pages.
            var staged = Set<Int>()
            while true {
                let wanted = WallScope.windows(anchor:anchor(), visible:previous?.visibleRanks ?? [],
                                               total:total, size:size, previousTotal:previous.map {Int($0.timeline.total)})
                staged.formIntersection(wanted)
                next.keepWindows(staged)
                guard let page = wanted.first(where: { !staged.contains($0) }) else { break }
                if next.loadedWindow(page) != nil {
                    staged.insert(page)
                    continue
                }
                let batch=[page]+wanted.filter { $0 != page && !staged.contains($0) }.prefix(1)
                async let first = next.page(at:page * size)
                if batch.count == 2 {
                    let second = try await next.page(at:batch[1] * size)
                    try Task.checkCancellation()
                    next.stage(second,page:batch[1])
                }
                let window = try await first
                guard !Task.isCancelled, request == wallRequest else { return }
                next.stage(window,page:page)
                staged.formUnion(batch)
            }
            if let previous {
                let before = previous.firstVisibleRank ?? wallAnchor ?? 0
                let moved = try previous.adopt(next,anchor:before,tiny:zoom<=PhotoGridZoom.shared.month && !selecting)
                wallAnchor = moved ?? (before >= total ? total - 1 : nil)
            } else {
                wallAnchor = anchor()
                wall = next
            }
            wallRevision = target.refresh
            model.completeAlbumWindow(target, total:total)
        } catch {
            guard !Task.isCancelled, request == wallRequest else { return }
            if let failure = error as? ClientFailure, WallScope.revokesAccess(failure.code) {
                previous?.invalidate()
                wall = nil
                wallAnchor = nil
            }
            if previous == nil, let failure = error as? ClientFailure,
               WallScope.requiresPaging(code:failure.code, detail:failure.detail) {
                model.useAlbumPaging(for:target)
                return
            }
            failedScope = target
            model.completeAlbumWindow(target, total:nil)
            if visibleWall == nil { model.albumRefreshNotice = "" }
        }
    }
    private func chooseDensity(_ level:Int32) {
        cancelYears()
        guard !selecting, zoom != level else {return}
        magnification.clear()
        if let rank=visibleWall?.firstVisibleRank {
            model.traceAlbumScroll("density",fields:["previousState":String(zoom),"targetState":String(level),"sourceIndex":String(rank)])
            zoomAnchor=("@"+String(rank),.top)
        } else {wallAnchor=visiblePhotos.anchor(in:model.orderedAlbumPreview())}
        zoom=level
    }
    @StateObject private var albumPull = PagePull()
    private var readingAlbum: Bool {
        awaitingWall || yearRead != nil || (loading && (isEmpty || model.albumRefreshNotice == "product.refreshing"))
    }
    private var wallControls:some View {
        WallControls(filter:filter,zoom:zoom,failed:wallFailed || (timelineFailed && visibleWall != nil),
            openYears:yearContext == nil ? nil : openYears,yearFocusReturn:yearFocusReturn,chooseFilter:{ value in
            cancelYears()
            guard value != filter else {return}
            filter=value
            model.openAlbum(selectedAlbum?.id ?? "*",name:selectedAlbum?.name ?? "",filter:value)
        },chooseZoom:chooseDensity,retry:{
            wallFailed=false
            if timelineFailed || visibleWall == nil { retryWall() } else { retryWindows += 1 }
        }).disabled(selecting).padding(.horizontal,16).padding(.vertical,4)
    }
    @State private var gridWidth: CGFloat = 0
    @State private var zoomAnchor: (id: String, point: UnitPoint)?

    private func retryWall() {
        guard timelineFailed else { return }
        failedScope = nil
        if visibleWall != nil {
            model.albumRefreshFailed = false
            model.albumRefreshNotice = "product.refreshing"
        }
        retryTimeline += 1
    }
    private var ordinaryZoom:Int32 {zoom}
    private var sections: [(date: Date, items: [RemoteNode])] {
        guard currentMedia else { return [] }
        let calendar = Calendar.current
        let period: Calendar.Component = ordinaryZoom == PhotoGridZoom.shared.day ? .day : .month
        let groups = Dictionary(grouping: model.orderedAlbumPreview()) { node -> Date in
            let date = RemoteTestModel.mediaDate(node)
            guard date != .distantPast else { return .distantPast }
            return calendar.dateInterval(of: period, for: date)?.start ?? .distantPast
        }
        return groups.map { (date: $0.key, items: $0.value) }.sorted { $0.date > $1.date }
    }
    private func periodTitle(_ date: Date) -> String {
        if date == .distantPast { return ProductStrings.text("product.unknown_date", comment: "") }
        if zoom == PhotoGridZoom.shared.day { return ProductDates.day(date) }
        return ProductDates.month(date)
    }
    private func changeZoom(_ scale: CGFloat, id: String, point: UnitPoint) -> Int32? {
        let next = PhotoGridZoom.shared.afterPinch(level: zoom, scale: Double(scale))
        guard next != zoom, !selecting else {return nil}
        cancelYears()
        if visibleWall==nil {
            guard let rank=model.orderedAlbumPreview().firstIndex(where:{$0.id==id}) else {return nil}
            wallAnchor=rank
        }
        zoomAnchor = (id, point)
        zoom = next
        return next
    }
    private var wallColumns:Int {
        Int(PhotoGridZoom.shared.columns(level:zoom,width:Int32(gridWidth>0 ? gridWidth:390)))
    }
    private func wallID(_ rank:Int) -> String {
        guard let wall=visibleWall,zoom<=PhotoGridZoom.shared.month,
              let period=wall.timeline.sections(level:zoom).last(where:{Int($0.offset)<=rank}) else {return "@"+String(rank)}
        let first=Int(period.offset)
        return "@"+String(first+(rank-first)/wallColumns*wallColumns)
    }
    private struct DenseLayoutID: Hashable {
        let layout: UUID
        let level: Int32
        let columns: Int
    }
    private func denseWall(_ wall:WallPages) -> some View {
        let columns=wallColumns
        let periods=wall.timeline.sections(level:zoom)
        let width=gridWidth>0 ? gridWidth:390
        let height=max(1,(width+1)/CGFloat(columns)-1)
        return LazyVStack(spacing:1) {
            ForEach(periods,id:\.offset) { period in
                HStack {
                    Text(verbatim:period.date ?? ProductStrings.text("product.unknown_date",comment:"")).font(.subheadline.weight(.semibold))
                    Spacer()
                }.padding(.horizontal,14).padding(.vertical,8)
                    .id("period:"+String(period.offset))
                ForEach(0..<((Int(period.count)+columns-1)/columns),id:\.self) { row in
                    let first=Int(period.offset)+row*columns
                    let count=min(columns,Int(period.count)-row*columns)
                    VisibleWallRow(viewport:wallViewport,row:DenseWallRow(pages:wall,revision:wallRevision,first:first,count:count,columns:columns,
                        retryGeneration:retryWindows,enlarge:{ rank in
                            guard visibleWall === wall else {return}
                            zoomAnchor=("@"+String(rank),.center)
                            cancelYears()
                            zoom+=1
                        },failed:{if visibleWall === wall && !wallFailed {wallFailed=true}}))
                        .frame(maxWidth:.infinity).frame(height:height)
                        .id("@"+String(first))
                        .selectionCell("@"+String(first),enabled:true)
                }
            }
        }
        .overlayPreferenceValue(GridCellBounds.self) { frames in
            GeometryReader { proxy in
                PhotoGridPinch(wall:wall,frames:frames.mapValues {proxy[$0]},motion:magnification,level:zoom,change:changeZoom,interaction:cancelYears,
                    denseColumns:columns,denseEnds:periods.map {Int($0.offset+$0.count)})
                Color.clear.onAppear {gridWidth=proxy.size.width}.onChange(of:proxy.size.width) {gridWidth=$0}
            }.allowsHitTesting(false).accessibilityHidden(true)
        }
        // Recreate the row layout at a new width while keeping the same timeline and pixels.
        .id(DenseLayoutID(layout:wall.layoutID,level:zoom,columns:columns))
        .padding(.horizontal,2)
    }
    private func wallGrid(_ wall:WallPages)->some View {
        let count = wallColumns
        let gap:CGFloat = 2
        let periods = wall.timeline.sections(level:zoom)
        return LazyVGrid(columns:Array(repeating:GridItem(.flexible(minimum:0),spacing:gap),count:count),spacing:gap) {
            ForEach(periods,id:\.offset) { period in
                Section {
                    ForEach(Int(period.offset)..<Int(period.offset+period.count),id:\.self) { rank in
                        let size = Int(wall.timeline.windowSize)
                        let member = selectionWindows[rank / size].flatMap { rows in
                            rows.indices.contains(rank % size) ? rows[rank % size] : nil
                        }
                        WallTile(pages:wall,revision:wallRevision,index:rank,tiny:false,
                            priority:rank,
                            retryGeneration:retryWindows,select:{node,nodes in
                            guard visibleWall===wall else {return}
                            if selecting { toggleChoice(node.id) }
                            else {model.enterWallPreview(node,window:nodes,wall:wall,index:rank)}
                        },enlarge:{
                            zoomAnchor=("@"+String(rank),.center)
                            cancelYears()
                            zoom+=1
                        },retry:{if visibleWall === wall && !wallFailed {wallFailed=true}},onWindow:{page, nodes in
                            if selecting, visibleWall === wall { trackWindow(page, nodes) }
                        },onWindowHidden:{page in
                            if selecting, visibleWall === wall { releaseWindow(page) }
                        })
                        .disabled(batchToken != nil)
                        .overlay(alignment:.topTrailing) {
                            if selecting, let member, chosen.contains(member.id) {selectedGridBadge}
                        }
                        .id("@"+String(rank))
                        .selectionCell(selecting ? member?.id ?? "" : "@"+String(rank),enabled: !selecting || member != nil)
                    }
                } header: {
                    HStack {
                        Text(verbatim:period.date ?? ProductStrings.text("product.unknown_date",comment:"")).font(.subheadline.weight(.semibold))
                        Spacer()
                    }.padding(.horizontal,14).padding(.vertical,3)
                    .id("period:"+String(period.offset))
                }
            }
        }
        .rangeSelection(enabled:selecting && batchToken == nil,order:loadedNodes.map(\.id),selected:chosen) {chosen=$0}
        .overlayPreferenceValue(GridCellBounds.self) { frames in
            GeometryReader { proxy in
                if !selecting {
                    PhotoGridPinch(wall:wall,frames:frames.mapValues {proxy[$0]},motion:magnification,level:zoom,change:changeZoom,interaction:cancelYears)
                }
                Color.clear.onAppear {gridWidth=proxy.size.width}.onChange(of:proxy.size.width) {gridWidth=$0}
            }.allowsHitTesting(false).accessibilityHidden(true)
        }
        .id(wall.layoutID)
        .padding(.horizontal,2)
    }
    private var photoGrid: some View {
        let count = PhotoGridZoom.shared.columns(level: ordinaryZoom, width: Int32(gridWidth))
        let columns = Array(repeating: GridItem(.flexible(minimum: 0), spacing: 2), count: Int(count))
        let sections = self.sections
        return LazyVGrid(columns: columns, spacing: 2) {
            ForEach(sections,id:\.date) {section in
                Section {
                    ForEach(section.items) {node in
                        Button {
                            if selecting {toggleChoice(node.id)}
                            else if ordinaryZoom <= PhotoGridZoom.shared.month {
                                zoomAnchor=(node.id,.center)
                                wallAnchor=model.orderedAlbumPreview().firstIndex(where:{$0.id == node.id})
                                zoom += 1
                            } else {model.enterAlbumPreview(node)}
                        } label: {
                            RemoteFileThumbnail(node: node, service: model.service, session: model.account?.generation,
                                                fillsTile: true, tinyTile: ordinaryZoom <= PhotoGridZoom.shared.month)
                                .aspectRatio(1,contentMode:.fit).contentShape(Rectangle())
                                .overlay(alignment:.topTrailing) { if selecting && chosen.contains(node.id) { selectedGridBadge } }
                                .overlay(alignment:.topLeading) {
                                    if ordinaryZoom > PhotoGridZoom.shared.month && node.favorite { Image(systemName:"heart").font(.caption).foregroundStyle(.white).padding(4).background(.black.opacity(0.55),in:Circle()).padding(4).accessibilityLabel(Text("product.favorite")) }
                                }
                        }.buttonStyle(.plain).disabled(batchToken != nil).accessibilityAddTraits(selecting && chosen.contains(node.id) ? .isSelected : []).accessibilityLabel(node.motionPhoto == true ? Text(verbatim:node.name) + Text(" · ") + Text("product.filter.motion") : Text(verbatim:node.name))
                        .id(node.id)
                        .onAppear {visiblePhotos.ids.insert(node.id)}
                        .onDisappear {visiblePhotos.ids.remove(node.id)}
                        .selectionCell(node.id, enabled: true)
                    }
                } header: {
                    HStack {
                        Text(periodTitle(section.date)).font(.subheadline.weight(.semibold))
                        Spacer()
                    }.padding(.horizontal,14).padding(.vertical,4)
                }
            }
        }.rangeSelection(enabled: selecting && batchToken == nil, order: sections.flatMap { $0.items.map(\.id) }, selected: chosen) { chosen = $0 }
        .overlayPreferenceValue(GridCellBounds.self) { frames in
            GeometryReader { proxy in
                if !selecting {
                    PhotoGridPinch(frames: frames.mapValues { proxy[$0] }, motion:magnification, level:zoom, change: changeZoom, interaction:cancelYears)
                        .allowsHitTesting(false).accessibilityHidden(true)
                }
                Color.clear
                    .onAppear { gridWidth = proxy.size.width }
                    .onChange(of: proxy.size.width) { gridWidth = $0 }
            }.allowsHitTesting(false)
        }
        .padding(.horizontal,2)
    }

    var body:some View {
        VStack(spacing:0) {
            if selecting { selectionBar }
            if !batchNotice.isEmpty { Text(LocalizedStringKey(batchNotice)).font(.caption) }
            if model.browsingCache {
                Label("cache.viewing_local", systemImage:"icloud.slash").font(.caption)
                    .frame(maxWidth:.infinity,alignment:.leading).padding(.horizontal,16).padding(.vertical,4)
            }
            if let album = displayedAlbum {
                HStack(spacing:8) {
                    Button { model.cancelAlbumLoading(); model.albumRefreshNotice=""; model.albumRefreshFailed=false; selectedAlbum=nil; filter="all" } label: {
                        Image(systemName:"chevron.left").frame(width:44,height:44)
                    }.accessibilityLabel(Text("product.album_back"))
                    Text(album.name).font(.headline).lineLimit(2)
                    Spacer(minLength:4)
                    if album.count >= 0 {
                        Text(String.localizedStringWithFormat(ProductStrings.text("product.item_count", tableName: "ItemCounts", comment: ""), album.count))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    Button {
                        if let session=model.account?.generation {albumDownload=AlbumDownloadChoice(session:session,albums:[album])}
                    } label: {
                        Image(systemName:"arrow.down.to.line").frame(width:44,height:44)
                    }.accessibilityLabel(Text("product.download_album")).disabled(model.busy)
                    Menu {
                        Button("product.album_info",systemImage:"info.circle") { albumInfo=true }
                        if !model.browsingCache, model.account?.offline == false,
                           let target = ProductReanalysisTarget(album:album, session:model.account?.generation) {
                            Button(target.title,systemImage:"arrow.clockwise") { reanalysis=target }
                                .disabled(!model.canMutateFiles || selecting)
                        }
                    } label: {
                        Image(systemName:"ellipsis.circle").frame(width:44,height:44)
                    }.accessibilityLabel(Text("product.more_actions"))
                }.padding(.horizontal,8).padding(.vertical,4)
            } else {
                Picker("product.tab.photos",selection:$overview) {Text("product.all").tag(false);Text("library.collection_albums").tag(true)}
                    .pickerStyle(.segmented).disabled(model.busy).padding(.horizontal,16).padding(.vertical,8)
            }
            if !showingOverview {wallControls}
            ScrollViewReader { reader in
            ScrollView {
                VStack(alignment:.leading,spacing:12) {
                    if showingOverview {
                        collectionHeader
                        LazyVGrid(columns:dynamicTypeSize.isAccessibilitySize ? [GridItem(.flexible())] : horizontalSizeClass == .regular ? [GridItem(.adaptive(minimum:145),spacing:12)] : Array(repeating:GridItem(.flexible(),spacing:12),count:2),spacing:16) {
                            ForEach(model.collections) { collection in
                                Button { model.showCollection(collection) } label: {
                                    AlbumCollectionCard(collection:collection,service:model.service,session:model.account?.generation)
                                }.buttonStyle(.plain).disabled(selecting || model.busy || batchToken != nil)
                            }
                            ForEach(model.albums) { album in
                                Button {if selecting { toggleChoice(album.id) } else {selectedAlbum=album;filter="all";model.openAlbum(album.id,name:album.name)}} label: {
                                    VStack(alignment:.leading,spacing:6) {
                                        ZStack {
                                            if let cover=album.cover { RemoteFileThumbnail(node:cover,service:model.service,session:model.account?.generation,fillsTile:true) }
                                            else { Rectangle().fill(Color(UIColor.secondarySystemBackground)).overlay {Image(systemName:"photo.on.rectangle").font(.largeTitle).foregroundStyle(.secondary)} }
                                        }.aspectRatio(1.4,contentMode:.fit).clipShape(RoundedRectangle(cornerRadius:9))
                                        .overlay(alignment:.topTrailing) { if selecting && chosen.contains(album.id) { selectedGridBadge } }
                                        Text(album.name).font(.subheadline).lineLimit(dynamicTypeSize.isAccessibilitySize ? 3 : 1)
                                        if !album.collectionNames.isEmpty {
                                            Text(album.collectionNames).font(.caption).lineLimit(1).foregroundStyle(.secondary)
                                        }
                                        if album.count>=0 {Text(String.localizedStringWithFormat(ProductStrings.text("product.item_count", tableName: "ItemCounts", comment: ""), album.count)).font(.caption).foregroundStyle(.secondary)}
                                    }.contentShape(Rectangle())
                                }.buttonStyle(.plain).disabled(model.busy || batchToken != nil)
                                .accessibilityAddTraits(selecting && chosen.contains(album.id) ? .isSelected : [])
                                .selectionCell(album.id, enabled: selecting)
                            }
                        }.rangeSelection(enabled: selecting && batchToken == nil, order: model.albums.map(\.id), selected: chosen) { chosen = $0 }
                        .padding(.horizontal,16)

                    } else {
                        if let wall=visibleWall {
                            Group {
                                if zoom<=PhotoGridZoom.shared.month && !selecting {denseWall(wall)}
                                else {wallGrid(wall)}
                            }.padding(.bottom,yearSpace(wall))
                        } else if wallScope == nil { photoGrid }
                    }
                    // Keep the paging trigger lazy even though the surrounding layout has a stable height.
                    LazyVStack {
                    if !showingOverview && (awaitingWall || timelineFailed || (loading && isEmpty)) {
                        // Waiting and initial failures are pinned outside the lazy grid.
                        EmptyView()
                    } else if loading {
                        if !ProductPalette.isFlashNAS || !readingAlbum {
                            ProgressView().frame(maxWidth:.infinity).padding(.vertical,16)
                        }
                    } else if !errorKey.isEmpty {
                        VStack(spacing:8) {
                            Text(LocalizedStringKey(errorKey)).font(.caption).foregroundStyle(.secondary)
                            if errorKey == "product.photo_album_access_denied" {
                                Button("photos.settings") {
                                    if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                                }.frame(minHeight:44)
                            } else if errorKey != "error.offline_not_cached" || !model.browsingCache {
                                Button("product.retry",action:retry).frame(minHeight:44)
                            }
                        }.frame(maxWidth:.infinity).padding(16)
                    } else if hasMore && visibleWall == nil && !awaitingWall && !wallEmpty {
                        ProgressView().frame(maxWidth:.infinity).padding(.vertical,12)
                            .onAppear { loadMore() }
                    } else if (isEmpty && !awaitingWall && visibleWall == nil) || (!showingOverview && wallEmpty) {
                        VStack(spacing:12) {
                            Image(systemName:showingOverview ? "photo.on.rectangle" : filter == "favorites" ? "heart" : "photo")
                                .font(.largeTitle).foregroundStyle(.secondary)
                            Text(LocalizedStringKey(showingOverview ? "product.albums_empty" : filter == "favorites" ? "product.favorites_empty" : filter == "all" ? (selectedAlbum == nil ? "product.no_photos" : "product.album_empty") : "product.media_filter_empty"))
                                .font(.subheadline).foregroundStyle(.secondary)
                            if showingOverview || filter != "all" {
                                Button("product.show_all") {
                                    if showingOverview { overview = false }
                                    else {
                                        filter = "all"
                                        model.openAlbum(selectedAlbum?.id ?? "*", name:selectedAlbum?.name ?? "")
                                    }
                                }.frame(minHeight:44)
                            }
                        }.frame(maxWidth:.infinity).padding(.top,48)
                    }
                    }
                }.padding(.vertical,8).background(scrollProbe)
                    .background { if ProductPalette.isFlashNAS { PagePullProbe(pull:albumPull) } }
            }
            .coordinateSpace(name:VisibleWallRow.Space.viewport)
            // The named space is already local to the laid-out scroll view. Subtracting
            // the tab bar's safe area again would hide the last few visible rows.
            .onGeometryChange(for: CGRect.self) { CGRect(origin:.zero,size:$0.size) }
                action: {
                    if wallViewport.size != $0.size { magnification.clear() }
                    wallViewport = $0
                }
            .refreshable {
                if ProductPalette.isFlashNAS {
                    guard !readingAlbum else {return}
                    albumPull.didRefresh()
                    Task {
                        await refresh()
                        if !readingAlbum {albumPull.finish()}
                    }
                }
                else {await refresh()}
            }
            .overlay {
                if !showingOverview && visibleWall == nil {
                    if timelineFailed {
                        VStack(spacing:8) {
                            Text("product.load_failed").foregroundStyle(.secondary)
                            Button("product.retry", action:retryWall).frame(minHeight:44)
                        }
                    } else if !ProductPalette.isFlashNAS && (awaitingWall || (loading && isEmpty)) {
                        ProgressView("product.loading").allowsHitTesting(false)
                    }
                }
            }
            .task(id:yearRead?.id) { [yearRead] in
                if let yearRead { await readYears(yearRead) }
            }
            .onChange(of:landing?.id) { _ in
                guard let landing, landing.layout == visibleWall?.layoutID else {return}
                reader.scrollTo("period:"+String(landing.rank),anchor:.top)
                if UIAccessibility.isVoiceOverRunning {
                    UIAccessibility.post(notification:.announcement,argument:landing.date)
                }
            }
            .task(id:wallRequest) { [wallRequest] in await loadWall(wallRequest) }
            .onChange(of:visibleWall?.scope) { scope in
                if !selectionWindows.isEmpty || !offscreenChoices.isEmpty {endPicking()}
                if scope != nil,let rank=wallAnchor {
                    if rank > 0 {reader.scrollTo(wallID(rank),anchor:.top)}
                    wallAnchor=nil
                }
            }
            .onChange(of:selecting) { active in
                guard active else {return}
                magnification.clear()
                cancelYears()
                if let wall=visibleWall {
                    let size = Int(wall.timeline.windowSize)
                    for page in Set(wall.visibleRanks.map {$0 / size}) {
                        if let rows = wall.loadedWindow(page) { trackWindow(page, rows) }
                    }
                    if let rank = wall.firstVisibleRank, zoom != PhotoGridZoom.shared.photos {
                        zoomAnchor=("@"+String(rank),.top)
                    }
                }
                zoom=PhotoGridZoom.shared.photos
            }
            .onChange(of: zoom) { _ in
                guard let anchor = zoomAnchor else { return }
                zoomAnchor = nil
                if anchor.id.first=="@",let rank=Int(anchor.id.dropFirst()) {
                    reader.scrollTo(wallID(rank),anchor:anchor.point)
                } else { reader.scrollTo(anchor.id, anchor: anchor.point) }
            }
            }
        }.task {
            if !showingOverview && (!currentMedia || (!model.usesAlbumTimeline && model.albumNodes.isEmpty)) && !model.albumLoading {
                model.openAlbum(selectedAlbum?.id ?? "*",name:selectedAlbum?.name ?? "",filter:filter)
            }
        }
        .overlay(alignment:.top) {
            if ProductPalette.isFlashNAS {
                PageReadLine(reading:readingAlbum,pull:albumPull)
                    .id(AlbumReadID(session:model.account?.generation,overview:showingOverview,
                                    album:selectedAlbum?.id,collection:model.openCollection?.id,filter:filter,zone:wallZone.identifier))
            }
        }
        .overlay(alignment:.bottom) {
            if !model.albumRefreshNotice.isEmpty && (!ProductPalette.isFlashNAS || model.albumRefreshNotice != "product.refreshing") {
                Text(LocalizedStringKey(model.albumRefreshNotice)).font(.caption)
                    .padding(.horizontal,16).padding(.vertical,10)
                    .background(.regularMaterial,in:Capsule()).padding(12)
                    .accessibilityAddTraits(.updatesFrequently).allowsHitTesting(false)
            }
        }
        .task(id:model.albumRefreshNotice) {
            let notice=model.albumRefreshNotice
            guard !notice.isEmpty && notice != "product.refreshing" else { return }
            do { try await Task.sleep(for:.seconds(4)) } catch { return }
            if model.albumRefreshNotice == notice { model.albumRefreshNotice="" }
        }
        .onChange(of: !model.browsingCache && model.service.verifiedSession) { ready in
            guard ready, errorKey == "error.offline_not_cached" else { return }
            if showingOverview { model.listAlbums() }
            else { model.openAlbum(selectedAlbum?.id ?? "*", name:selectedAlbum?.name ?? "", filter:filter) }
        }
        .onChange(of:selecting) { active in
            batchNotice = ""
            if !active { endPicking() }
        }
        .onChange(of:model.albumWindowRevision) { _ in
            magnification.clear()
            if !showingOverview, let current = wall, current.scope.matchesLibrary(wallScope) {
                wallAnchor = current.firstVisibleRank
            } else if selecting { chosen.formIntersection(loadedIDs) }
        }
        .onChange(of:albumScene) { phase in if phase != .active { cancelYears(); magnification.clear() } }
        .onChange(of:yearContext) { context in
            if yearRead?.context != context || yearOptions?.context != context { cancelYears() }
        }
        .onChange(of:wallScope) { scope in
            magnification.clear()
            if wall?.scope != scope { landing=nil }
        }
        .onChange(of:model.account?.generation) { _ in albumDownload=nil;magnification.clear();wallAnchor=nil;cancelYears();endPicking() }
        .onChange(of:model.browsingCache) { cached in
            cancelYears()
            magnification.clear()
            endPicking()
            if !showingOverview, currentMedia {
                model.openAlbum(selectedAlbum?.id ?? "*", name:selectedAlbum?.name ?? "", filter:filter)
            }
        }
        .onChange(of:filter) { _ in magnification.clear();wallAnchor=nil;endPicking() }
        .onChange(of:selectedAlbum?.id) {_ in magnification.clear();wallAnchor=nil;endPicking(); uploadTarget=selectedAlbum}
        .onDisappear {albumDownload=nil;cancelYears();magnification.clear();endPicking(); uploadTarget=nil}
        .sheet(item:$yearOptions,onDismiss:{yearFocusReturn &+= 1}) { options in
            AlbumYearPicker(years:options.years,current:options.current) { chooseYear($0,from:options) }
        }
        .onChange(of:refreshRequest) { _ in Task { await refresh() } }
        .onChange(of:createdAlbum?.id) {_ in
            consumeCreatedAlbum()
        }
        .onAppear {consumeCreatedAlbum()}
        .onDisappear { if !model.presentingMedia { model.cancelAlbumLoading() } }
        .confirmationDialog("product.delete", isPresented:$confirmDeletion, titleVisibility:.visible) {
            Button("product.recycle_action") { deleteSelection("recycle") }
            Button("product.permanent_delete", role:.destructive) { confirmPermanent = true }
            Button("product.cancel", role:.cancel) { deletion = nil }
        } message: {
            Text(String.localizedStringWithFormat(ProductStrings.text("product.selected_item_count", tableName:"ItemCounts", comment:""), deletion?.nodes.count ?? 0))
        }
        .alert("product.permanent_delete", isPresented:$confirmPermanent) {
            Button("product.permanent_delete", role:.destructive) { deleteSelection("delete") }
            Button("product.cancel", role:.cancel) { deletion = nil }
        } message: { Text("product.permanent_delete_warning") }
        .sheet(item:$albumDownload) { choice in
            AlbumDownloadSheet(choice:choice,model:model) { ids in
                guard choice.session == model.account?.generation else {return}
                chosen.subtract(ids)
                if chosen.isEmpty && selecting {endPicking()}
            }.presentationDetents([.medium,.large])
        }
        .sheet(item:$reanalysis) { target in ProductMediaReanalysis(model:model, target:target) }
        .sheet(item:$collectionEditor) { request in
            AlbumCollectionEditor(model:model,request:request) { collection in
                guard request.session == model.account?.generation else { return }
                if overview {
                    selectedAlbum = nil
                    model.cancelAlbumLoading()
                    model.showCollection(collection)
                } else {
                    createdCollection = collection
                    overview = true
                }
            }
        }
        .sheet(isPresented:$albumInfo) {
            if let album=displayedAlbum {
                ProductAlbumInformation(album:album,model:model) {albumInfo=false}
            }
        }
        .onChange(of:overview) {value in
            endPicking(); selectedAlbum=nil; filter="all"
            if value {model.cancelAlbumLoading();model.showCollection(createdCollection);createdCollection=nil}
            else {model.openAlbum("*",name:"")}
        }
    }
    private func consumeCreatedAlbum() {
        guard let album=createdAlbum else {return}
        createdAlbum=nil
        selectedAlbum=album;filter="all";model.openAlbum(album.id,name:album.name)
    }
    @ViewBuilder private var scrollProbe: some View {
        #if DEBUG
        ProductScrollProbe(sampleKey:"\(showingOverview)-\(filtered.count)-\(model.albums.count)-\(loading)") { event, fields in
            model.traceAlbumScroll(event,fields:fields)
        }.allowsHitTesting(false)
        #endif
    }
}

#if DEBUG
/// Public UIKit observations only: no replacement delegate, input injection or scrolling changes.
private struct ProductScrollProbe: UIViewRepresentable {
    let sampleKey: String
    let report: (String,[String:String])->Void
    func makeUIView(context:Context)->ProbeView { ProbeView() }
    func updateUIView(_ view:ProbeView,context:Context) {
        view.report=report
        if view.sampleKey != sampleKey {
            view.sampleKey=sampleKey
            DispatchQueue.main.async { [weak view] in view?.attach();view?.sample("snapshot") }
        }
    }
    static func dismantleUIView(_ view:ProbeView,coordinator:Void) {view.detach()}
    final class ProbeView:UIView {
        var report:((String,[String:String])->Void)?
        var sampleKey=""
        weak var scroll:UIScrollView?
        func attach() {
            var ancestor=superview
            while let view=ancestor {
                if let candidate=view as? UIScrollView {
                    if scroll !== candidate {
                        detach();scroll=candidate
                        candidate.panGestureRecognizer.addTarget(self,action:#selector(panned(_:)))
                    }
                    return
                }
                ancestor=view.superview
            }
        }
        func detach() {scroll?.panGestureRecognizer.removeTarget(self,action:#selector(panned(_:)));scroll=nil}
        @objc func panned(_ pan:UIPanGestureRecognizer) {
            if [.began,.ended,.cancelled,.failed].contains(pan.state) {sample("pan_\(pan.state.rawValue)")}
        }
        func sample(_ event:String) {
            guard let scroll else {report?(event,["attached":"false"]);return}
            let velocity=scroll.panGestureRecognizer.velocity(in:scroll)
            report?(event,["attached":"true","offsetY":"\(Int(scroll.contentOffset.y))",
                "height":"\(Int(scroll.contentSize.height))","viewport":"\(Int(scroll.bounds.height))",
                "insetTop":"\(Int(scroll.adjustedContentInset.top))","bounces":"\(scroll.bounces)",
                "alwaysBounce":"\(scroll.alwaysBounceVertical)","refreshControl":"\(scroll.refreshControl != nil)",
                "refreshing":"\(scroll.refreshControl?.isRefreshing == true)","velocityY":"\(Int(velocity.y))",
                "dragging":"\(scroll.isDragging)","decelerating":"\(scroll.isDecelerating)"])
        }
    }
}
#endif

private struct SavedAccountWait: View {
    @State private var waiting = false

    var body: some View {
        ProductPalette.page
            .overlay { if waiting { ProgressView() } }
            .task {
                do { try await Task.sleep(for: .milliseconds(200)) } catch { return }
                if !Task.isCancelled { waiting = true }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text("product.restoring_connection"))
    }
}

private struct ProductConnectionPage: View {
    @ObservedObject var model:RemoteTestModel
    let page:ProductPage
    let network:(@escaping ()->Void)->Void
    let owner: UUID
    @State private var address = ""
    @State private var port = "39090"
    @State private var secure = false
    @State private var showPassword = false
    @State private var showCode = false
    var showCurrent: () -> Void = {}
    @State private var didOpenScanner = false
    private struct ScanAttempt: Identifiable { let id = UUID() }
    @State private var camera: ScanAttempt?
    @State private var imagePicker: ScanAttempt?
    @State private var cameraError: String?
    @State private var selectedDiscovery = false
    @State private var scannedAddress = false
    private func applyAddress(_ url: URL) {
        address = url.host ?? ""
        secure = url.scheme == "https"
        port = String(url.port ?? (secure ? 443 : 80))
    }
    private var codeEntry: Bool { page == .code || page == .scan }
    private var useCode: Bool { codeEntry && !scannedAddress }
    private var loginReady: Bool { page == .savedLogin || model.connectionStep == "LOGIN" }
    private func whenAuthorized(_ action: @escaping () -> Void) {
        guard owner == model.connectionOwner else { return }
        network {
            guard owner == model.connectionOwner else { return }
            model.beginManualLogin()
            action()
        }
    }
    private func applyScan(_ fields: AccessCodeFields) {
        guard owner == model.connectionOwner, !model.busy, !model.registrationNeedsRefresh else { return }
        if let imported = fields.imported, imported.deviceId == model.account?.deviceID,
           model.account?.offline == false, model.ready, !model.authenticationRequired {
            showCurrent()
            return
        }
        model.installQR(fields)
        scannedAddress = !fields.directURL.isEmpty
        if scannedAddress, let url = URL(string:fields.directURL) {
            applyAddress(url)
        } else if fields.imported != nil {
            whenAuthorized { model.loginProductCode() }
        }
    }
    var body:some View {
        // Keep the selected NAS, address and scanner lifetime across register → login.
        VStack(spacing: 0) {
            if page == .savedLogin && model.hideSavedLogin {
                SavedAccountWait()
            } else if model.connectionStep == "REGISTER" {
                ProductRegistration(model:model,network:whenAuthorized)
            } else {
                connectionForm
            }
        }.onDisappear {
            // The reauthentication cover takes over this same connection form.
            // Hiding the navigation page must not clear the saved account under it.
            camera = nil
            imagePicker = nil
            if !model.authenticationRequired { model.leaveConnection(owner, discardScan:page == .scan) }
        }
    }
    private var connectionForm: some View {
        ScrollView {
            VStack(alignment:.leading,spacing:16) {
                if page == .nearby && !selectedDiscovery {
                    ProductDiscovery(discovery:model.discovery, select: { candidate in
                        whenAuthorized {
                            guard !model.busy else { return }
                            applyAddress(candidate.url)
                            model.choose(candidate)
                            selectedDiscovery = true
                        }
                    }, start: {whenAuthorized { model.discovery.start() }})
                } else {
                    if !model.serverName.isEmpty && !codeEntry {
                        HStack(spacing:12) { Image(systemName:"desktopcomputer").font(.title2); VStack(alignment:.leading,spacing:4) { Text("product.login_to").font(.caption).foregroundStyle(.secondary); Text(model.serverName).font(.headline) } }.padding(16).frame(maxWidth:.infinity,alignment:.leading).background(Color(UIColor.secondarySystemBackground),in:RoundedRectangle(cornerRadius:12))
                    } else if ProductPalette.isFlashNAS && useCode {
                        if let name = model.importedNasName {
                            Label { Text(verbatim: name) } icon: { Image(systemName:"desktopcomputer") }
                                .font(.title3.weight(.semibold))
                        } else if page != .scan {
                            Text("product.connection_nas").font(.title2.weight(.semibold))
                        }
                    } else { Text(page == .savedLogin ? "product.login" : useCode ? "product.connect_by_code" : "product.connect_by_address").font(.title2.weight(.semibold)).padding(.top,18) }
                    if page == .savedLogin && model.authenticationRequired { Text("product.signin_ended").font(.subheadline).foregroundStyle(.secondary) }
                    Group {
                    if useCode && ProductPalette.isFlashNAS {
                        if model.importedNasName == nil {
                            scanActions
                        }
                    } else if useCode {
                        field("product.device_name") { HStack { TextField("product.device_name_hint", text: Binding(get: { model.accessName }, set: { value in
                            if value.hasPrefix("flashnas://connect/") || value.hasPrefix("https://flashnas.tech/connect/#") {
                                model.applyQR(value, decoded: applyScan)
                            } else { model.editConnectionTarget(); model.accessName = value }
                        })); Button { camera = ScanAttempt() } label:{Image(systemName:"qrcode.viewfinder").frame(width:40,height:44)} } }
                        HStack { Text("product.address_auto").font(.caption).foregroundStyle(.secondary); Spacer(); Button { whenAuthorized { model.resolve() } } label:{Image(systemName:"arrow.clockwise").frame(width:44,height:44)}.accessibilityLabel(Text("app.refresh")) }
                    } else if page != .savedLogin {
                        field("product.host") { TextField("192.168.31.20",text:targetField($address)).keyboardType(.URL) }
                        HStack(alignment:.top,spacing:16) {
                            field("product.protocol") { Picker("product.protocol",selection:Binding(get:{secure},set:{ value in
                                guard value != secure, invalidateDirectTarget() else { return }
                                secure = value; port = value ? "443" : "39090"
                            })) { Text("HTTP").tag(false); Text("HTTPS").tag(true) }.pickerStyle(.menu) }
                            field("product.port") { TextField("39090",text:targetField($port)).keyboardType(.numberPad) }
                        }
                    }
                    if !ProductPalette.isFlashNAS && (page == .scan || camera != nil) { scanActions }
                    }.disabled(model.registrationNeedsRefresh)
                    if !useCode || !ProductPalette.isFlashNAS || model.importedNasName != nil {
                    if loginReady && !model.registrationNeedsRefresh {
                    field("remote.user") { TextField("product.user_hint",text:$model.userName).textContentType(.username).disabled(page == .savedLogin) }
                    field("remote.password") { HStack { if showPassword { TextField("product.password_hint",text:$model.password) } else { SecureField("product.password_hint",text:$model.password) }; Button(showPassword ? "product.hide" : "product.show") { showPassword.toggle() }.font(.caption) } }
                    }
                    if let error = model.connectionError { Text(LocalizedStringKey(error)).font(.subheadline).foregroundStyle(.red) }
                    Button(model.registrationNeedsRefresh ? "app.refresh" : loginReady ? "product.login" : "product.help_connection") {
                        whenAuthorized {
                            if model.registrationNeedsRefresh { model.register() }
                            else if useCode { model.loginProductCode() }
                            else if page == .savedLogin { model.reloginSavedAccount() }
                            else if page == .nearby { model.loginSelectedAccount(host:address,port:port,secure:secure) }
                            else { model.loginProductDirect(host:address,port:port,secure:secure) }
                        }
                    }.buttonStyle(ProductPrimaryStyle()).disabled(model.busy || (!model.registrationNeedsRefresh && loginReady && (model.userName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || model.password.isEmpty)))
                    if model.busy && !ProductPalette.isFlashNAS {ProgressView().frame(maxWidth:.infinity)}
                    } else if let error = model.connectionError {
                        Text(LocalizedStringKey(error))
                            .font(.subheadline).foregroundStyle(.red)
                    }
                }
            }.disabled(model.busy).padding(20).frame(maxWidth:560).frame(maxWidth:.infinity)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
        }.overlay(alignment:.top) {
            if model.busy && ProductPalette.isFlashNAS && (page != .nearby || selectedDiscovery) {
                DelayedWaitMark(scene:.refresh).accessibilityHidden(false)
                    .accessibilityElement(children:.ignore).accessibilityLabel(Text("product.loading"))
            }
        }.onAppear {
            if !ProductPalette.isFlashNAS && page == .scan && !didOpenScanner {
                didOpenScanner = true
                camera = ScanAttempt()
            }
            if page == .savedLogin, let url = URL(string:model.directURL) { applyAddress(url) }
        }
        .sheet(item:$imagePicker) { attempt in
            MediaPicker(imagesOnly:true) { provider in
                guard imagePicker?.id == attempt.id, owner == model.connectionOwner else { return }
                imagePicker = nil
                if let provider { model.readQRImage(provider, decoded:applyScan) }
            }
        }
        .onDisappear { showPassword = false }
    }

    private func scanner(_ attempt: ScanAttempt) -> some View {
            QRScannerView(completion: { value in
                guard camera?.id == attempt.id, owner == model.connectionOwner else { return }
                guard !model.busy else { camera = nil; return }
                camera = nil
                model.applyQR(value, decoded:applyScan)
            }, failure: { key, reason in
                guard camera?.id == attempt.id, owner == model.connectionOwner else { return }
                camera = nil
                cameraError = key
                model.reportQRScannerFailure(reason)
            })
            .id(attempt.id)
            .accessibilityLabel(Text("product.scan"))
    }

    private func chooseImage() {
        guard owner == model.connectionOwner, !model.busy else { return }
        camera = nil
        cameraError = nil
        model.status = "remote.idle"
        imagePicker = ScanAttempt()
    }

    private func openCamera() {
        guard owner == model.connectionOwner, !model.busy, camera == nil else { return }
        cameraError = nil
        model.status = "remote.idle"
        camera = ScanAttempt()
    }

    @ViewBuilder private var scanActions: some View {
        if ProductPalette.isFlashNAS {
            VStack(spacing: 10) {
                ZStack {
                    if let attempt = camera { scanner(attempt) }
                    else {
                        Image(systemName: "qrcode.viewfinder").font(.system(size: 68))
                            .foregroundStyle(ProductPalette.accent).accessibilityHidden(true)
                    }
                }
                .frame(width: 150, height: 150)
                .clipShape(RoundedRectangle(cornerRadius: 15))
                .overlay(RoundedRectangle(cornerRadius: 15).strokeBorder(ProductPalette.accent, lineWidth: 3))
                .padding(.vertical, 8)
                Text("product.scan_instructions").font(.subheadline).foregroundStyle(.secondary)
                if let cameraError { Text(LocalizedStringKey(cameraError)).font(.subheadline).foregroundStyle(.red) }
                Button(action: chooseImage) {
                    Label("product.scan_from_image", systemImage: "photo")
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .background(ProductPalette.accent.opacity(0.12), in: RoundedRectangle(cornerRadius: 9))
                }.padding(.top, 12)
                Button(action: openCamera) {
                    Text("product.start_scanning").frame(maxWidth: .infinity, minHeight: 48)
                }.disabled(camera != nil)
                Button {
                    guard owner == model.connectionOwner, !model.busy else { return }
                    camera = nil
                    cameraError = nil
                    model.pasteConnectionLink(decoded: applyScan)
                } label: {
                    Text("product.connection_paste").frame(maxWidth: .infinity, minHeight: 48)
                }
            }
            .frame(maxWidth: .infinity).multilineTextAlignment(.center).tint(ProductPalette.accent)
        } else {
            if let attempt = camera {
                scanner(attempt).aspectRatio(1, contentMode:.fit).frame(maxWidth:360)
                    .clipShape(RoundedRectangle(cornerRadius:16))
            } else {
                if let cameraError { Text(LocalizedStringKey(cameraError)).foregroundStyle(.secondary) }
                Button("product.scan", action: openCamera).frame(minHeight:44)
            }
            Button("qr.image", action: chooseImage).frame(minHeight:44)
        }
    }

    private func targetField(_ binding: Binding<String>) -> Binding<String> {
        Binding(get: { binding.wrappedValue }, set: { value in
            guard value != binding.wrappedValue, invalidateDirectTarget() else { return }
            binding.wrappedValue = value
        })
    }
    private func invalidateDirectTarget() -> Bool {
        guard owner == model.connectionOwner, !model.busy, !model.registrationNeedsRefresh else { return false }
        model.editConnectionTarget(keepingDiscovery: page == .nearby)
        showPassword = false
        return true
    }
    private func field<Content:View>(_ title:String,@ViewBuilder content:()->Content)->some View {
        VStack(alignment:.leading,spacing:7) { Text(LocalizedStringKey(title)).font(.subheadline); content().font(.subheadline).padding(.horizontal,12).frame(minHeight:46).background(Color(UIColor.secondarySystemBackground),in:RoundedRectangle(cornerRadius:9)) }
    }
}
private struct ProductDiscovery:View {
    @ObservedObject var discovery:DiscoveryService
    let select:(ServiceCandidate)->Void; let start:()->Void
    var body:some View {
        VStack(alignment:.leading,spacing:20) {
            Text("product.nearby").font(.title2.weight(.semibold))
            Text("product.nearby_note").font(.subheadline).foregroundStyle(.secondary)
            Button("product.search_nearby",action:start).buttonStyle(ProductPrimaryStyle()).disabled(discovery.browsing)
            if discovery.browsing { ProgressView() }
            ForEach(discovery.services) { service in Button { select(service.candidate) } label:{ HStack { Image(systemName:"desktopcomputer"); Text(service.name); Spacer(); Image(systemName:"chevron.right") }.padding(.vertical,12) } }
            Text(LocalizedStringKey(discovery.status)).font(.caption).foregroundStyle(.secondary)
        }
    }
}
/// Keep the presented owner in view state; body recomputation cannot adopt a later preview's token.
private struct ProductPreviewPresentation: View {
    @ObservedObject var model: RemoteTestModel
    @State private var owner: UUID
    let openLocation: (RemoteFileLocation,UUID,UUID) -> Void
    init(model:RemoteTestModel,openLocation:@escaping (RemoteFileLocation,UUID,UUID)->Void) {
        self.model=model;self.openLocation=openLocation
        _owner=State(initialValue:model.previewPresentation)
    }
    var body: some View {
        RemotePreviewSheet(model:model,openLocation:{location,session in
            guard model.previewPresentation==owner,model.account?.generation==session,!model.busy else {return}
            openLocation(location,session,owner)
        }).onDisappear { model.dismissMedia(owner:owner) }
    }
}

@MainActor
private final class ProductSearchState: ObservableObject {
    @Published var draft = ""
    @Published var term = ""
    @Published var scope = "all"
    @Published var groups: [RemoteSearchGroup] = []
    @Published var history: [String] = []
    @Published var busy = false
    @Published var errorKey = ""
    @Published private(set) var canLoadMore = false
    @Published private(set) var locationLoading = false
    @Published private(set) var locationFailed = false
    private var catalog: RemoteSpaceCatalog?
    private var locationLoaded = false
    private var locationJob: Task<Void,Never>?
    private var locationRevision = UUID()
    private(set) var presentation = UUID()
    private var covered = false
    private var closed = true
    private var offline: Bool?
    private struct Request { let text: String; let scope: String; let page: Int }
    private var lastRequest: Request?
    private var completedPage = 0
    private var job: Task<Void,Never>?
    private var historyJob: Task<Void,Never>?
    private var revision = UUID()
    private var sessionIdentity: UUID?
    var canPresent: () -> Bool = { true }
    let service: RemoteClientService
    init(service: RemoteClientService) { self.service = service }
    func isCurrent(_ owner: UUID? = nil) -> Bool {
        !closed && canPresent() && (owner == nil || owner == presentation) && sessionIdentity != nil &&
            sessionIdentity == service.account?.generation && offline == service.account?.offline && !service.needsPasswordChange
    }
    private var visible: Bool { isCurrent() && !covered }
    private func cancelQuery() { revision = UUID(); job?.cancel(); job = nil; historyJob?.cancel(); historyJob=nil; busy = false }
    private func resetLocations() {
        locationRevision = UUID(); locationJob?.cancel(); locationJob = nil
        catalog = nil; locationLoaded = false; locationLoading = false; locationFailed = false
    }
    func cancel() { closed = true; covered = true; presentation = UUID(); cancelQuery(); resetLocations() }
    func cover() { covered = true; cancelQuery(); if locationLoading { resetLocations() } }
    func resume() { guard isCurrent() else { return }; covered = false; ensureLocations() }
    private func queryIsCurrent(_ token: UUID) -> Bool { visible && revision == token && !Task.isCancelled }
    private func run(_ action: @escaping (UUID) async throws -> Void) {
        cancelQuery(); guard visible else { return }; let current = revision
        busy = true; errorKey = ""
        job = Task {
            defer { if queryIsCurrent(current) { busy = false; job = nil } }
            do { guard queryIsCurrent(current) else { return }; try await action(current) }
            catch { if queryIsCurrent(current) { errorKey = "error.\((error as? ClientFailure)?.code ?? "operation_failed")" } }
        }
    }
    func activate() {
        if !closed, sessionIdentity == service.account?.generation, offline == service.account?.offline { resume(); return }
        cancel(); sessionIdentity = service.account?.generation; offline = service.account?.offline
        closed = false; covered = false
        term = ""; draft = ""; scope = "all"; groups = []; history = []
        canLoadMore = false; completedPage = 0; lastRequest = nil
        loadHistory()
    }
    func loadHistory() {
        run { token in
            let values = try await self.service.searchHistory(expectedSession:self.sessionIdentity)
            guard self.queryIsCurrent(token) else { return }
            self.history = values
        }
    }
    func clearInput() {
        cancelQuery(); resetLocations(); presentation = UUID()
        draft = ""; term = ""; groups = []; canLoadMore = false; completedPage = 0; lastRequest = nil
        loadHistory()
    }
    func submit(scope: String? = nil) {
        guard visible else { return }
        let value = draft.trimmingCharacters(in:.whitespacesAndNewlines)
        guard !value.isEmpty else { clearInput(); return }
        guard value.count <= 200, value.utf8.count <= 512 else { cancelQuery(); errorKey = "product.search_too_long"; return }
        let selected = scope ?? self.scope
        if value != term || selected != self.scope { groups = []; canLoadMore = false; completedPage = 0 }
        self.scope = selected; term = value; draft = value
        fetch(Request(text:value,scope:selected,page:1))
    }
    func loadNext() {
        guard visible, !busy, errorKey.isEmpty, canLoadMore, scope != "all", !term.isEmpty else { return }
        fetch(Request(text:term,scope:scope,page:completedPage+1))
    }
    func refresh() async {
        guard visible, !busy else { return }
        if term.isEmpty { loadHistory() } else { fetch(Request(text:term,scope:scope,page:1)) }
        await job?.value
    }
    func retry() {
        guard visible, !busy else { return }
        if term.isEmpty { loadHistory() } else if let lastRequest { fetch(lastRequest) }
    }
    private func fetch(_ request: Request) {
        if request.page == 1 { presentation = UUID(); resetLocations() }
        lastRequest = request
        run { token in
            var results = try await self.service.search(text:request.text,scope:request.scope == "all" ? nil : request.scope,page:request.page,expectedSession:self.sessionIdentity)
            guard self.queryIsCurrent(token) else { return }
            var continues = false
            if request.scope == "all", !self.groups.isEmpty, results.contains(where: \.failed) { throw ClientFailure("network_failed") }
            if request.scope != "all" {
                guard results.count == 1, var next = results.first, next.scope == request.scope, !next.failed else { throw ClientFailure("network_failed") }
                var seen = Set((request.page == 1 ? [] : self.groups.first?.items ?? []).map(\.id))
                let added = next.items.filter { seen.insert($0.id).inserted }
                continues = next.hasMore && !added.isEmpty
                next.items = (request.page == 1 ? [] : self.groups.first?.items ?? []) + added
                results = [next]
            }
            self.groups = results; self.completedPage = request.page; self.canLoadMore = continues
            self.ensureLocations()
            if request.page == 1 {
                self.historyJob = Task {
                    defer {if self.revision == token {self.historyJob=nil}}
                    guard self.queryIsCurrent(token) else {return}
                    if let history = try? await self.service.searchHistory(expectedSession:self.sessionIdentity) {
                        guard self.queryIsCurrent(token) else {return}
                        self.history = history
                    }
                }
            }
        }
    }
    private func ensureLocations() {
        guard visible, !locationLoaded, !locationLoading, !locationFailed,
              groups.contains(where: { ["files","documents"].contains($0.scope) && $0.items.contains(where: { $0.file != nil }) }),
              let session = sessionIdentity else { return }
        let token = UUID(); locationRevision = token; locationLoading = true
        locationJob = Task {
            defer { if locationRevision == token && isCurrent() { locationLoading = false; locationJob = nil } }
            do {
                guard visible, locationRevision == token, !Task.isCancelled else { return }
                let value = try await service.loadSpaceCatalog(session:session)
                guard visible, locationRevision == token, !Task.isCancelled else { return }
                catalog = value; locationLoaded = true
            } catch {
                guard visible, locationRevision == token, !Task.isCancelled, !(error is CancellationError) else { return }
                locationFailed = true
            }
        }
    }
    func retryLocations() { guard visible, locationFailed else { return }; resetLocations(); ensureLocations() }
    func location(_ node: RemoteNode) -> RemoteFileLocation? {
        guard isCurrent(), locationLoaded, !locationFailed else { return nil }
        return catalog?.containingLocation(path:node.path)
    }
    func authorizedPath(_ node: RemoteNode) -> RemoteAuthorizedPath? {
        guard visible, node.directory, locationLoaded, !locationFailed else { return nil }
        return catalog?.authorizedPath(path:node.path)
    }
    func removeHistory(_ value: String?) {
        run { token in
            if let value { try await self.service.removeSearchHistory(value,expectedSession:self.sessionIdentity) } else { try await self.service.clearSearchHistory(expectedSession:self.sessionIdentity) }
            guard self.queryIsCurrent(token) else { return }
            let values = try await self.service.searchHistory(expectedSession:self.sessionIdentity)
            guard self.queryIsCurrent(token) else { return }
            self.history = values
        }
    }
}

private struct ProductSearchPage: View {
    @ObservedObject var model: RemoteTestModel
    let isPresented: () -> Bool
    let directoryContent:(ProductSearchRoute,@escaping ()->Void)->AnyView
    @StateObject private var state: ProductSearchState
    @Environment(\.dismiss) private var dismiss
    @State private var clearHistory = false
    @State private var tailVisible = false
    @State private var opened: ProductSearchRoute?
    @State private var activatedIdentity: String?
    @FocusState private var focused: Bool
    init(model: RemoteTestModel, isPresented: @escaping () -> Bool,
         directoryContent:@escaping (ProductSearchRoute,@escaping ()->Void)->AnyView) {
        self.model = model; self.isPresented = isPresented;self.directoryContent=directoryContent
        _state = StateObject(wrappedValue:ProductSearchState(service:model.service))
    }
    var body: some View {
        VStack(spacing:0) {
            HStack(spacing:10) {
                HStack {
                    Image(systemName:"magnifyingglass").foregroundStyle(.secondary)
                    TextField("product.search_hint",text:$state.draft).focused($focused)
                        .submitLabel(.search).textInputAutocapitalization(.never).autocorrectionDisabled()
                        .onSubmit { focused = false; state.submit() }
                    if !state.draft.isEmpty {
                        Button { state.clearInput() } label: {
                            Image(systemName:"xmark.circle.fill").foregroundStyle(.secondary)
                        }.accessibilityLabel(Text("product.search_clear_input"))
                    }
                }.padding(.horizontal,12).frame(minHeight:44).background(ProductPalette.surface,in:RoundedRectangle(cornerRadius:12))
                Button("action.cancel") { state.cancel(); dismiss() }.frame(minHeight:44)
            }.padding(.horizontal,16).padding(.vertical,8)
            ScrollView(.horizontal,showsIndicators:false) {
                HStack(spacing:24) {
                    ForEach(["all","files","documents","albums","media"],id:\.self) { value in
                        Button {
                            focused = false
                            if state.term.isEmpty {state.scope = value}
                            else {state.draft = state.term; state.submit(scope:value)}
                        } label: {
                            Text(LocalizedStringKey("product.search." + value)).font(.subheadline)
                                .foregroundStyle(state.scope == value ? ProductPalette.accent:Color.primary)
                                .frame(minHeight:44)
                                .overlay(alignment:.bottom) { if state.scope == value { Rectangle().fill(ProductPalette.accent).frame(height:2) } }
                        }.buttonStyle(.plain)
                    }
                }.padding(.horizontal,16)
            }
            if state.busy && state.groups.isEmpty { ProgressView().frame(maxWidth:.infinity).padding(6) }
            if !state.errorKey.isEmpty {
                HStack { Text(LocalizedStringKey(state.errorKey)).font(.caption); Spacer(); Button("product.retry") {
                    state.retry()
                }.accessibilityIdentifier("search-query-retry") }.padding(12)
            }
            if state.locationFailed {
                HStack {
                    Text("product.search_location_failed").font(.caption)
                    Spacer()
                    Button("product.retry") { state.retryLocations() }.accessibilityIdentifier("search-location-retry")
                }.padding(12)
            }
            List {
                if state.term.isEmpty {
                    if !state.history.isEmpty {
                        HStack {Text("product.search_history");Spacer();Button("product.search_clear_history"){clearHistory = true}.disabled(state.busy)}
                            .listRowSeparator(.hidden)
                    }
                    ForEach(state.history,id:\.self) { value in
                        HStack {
                            Button { state.draft = value; focused = false; state.submit() } label: {
                                Text(value).lineLimit(2).frame(maxWidth:.infinity,alignment:.leading).frame(minHeight:44).contentShape(Rectangle())
                            }.buttonStyle(.plain)
                            Button { state.removeHistory(value) } label: {Image(systemName:"xmark").frame(width:44,height:44)}
                                .buttonStyle(.plain).disabled(state.busy).accessibilityLabel(Text("product.search_remove_history"))
                        }
                    }
                } else {
                    ForEach(state.groups) { group in
                        Section {
                            if group.failed { Button("product.retry") { state.draft = state.term; state.submit(scope:group.scope) } }
                            else if group.items.isEmpty { Text("product.search_empty").foregroundStyle(.secondary) }
                            ForEach(group.items) { hit in
                                Button {
                                    focused = false
                                    if let file = hit.file, !file.directory {
                                        openPreview(file,group.items.compactMap(\.file),false)
                                    } else if let session=model.account?.generation, state.isCurrent() {
                                        if let file=hit.file, let target=state.authorizedPath(file) {
                                            let route=ProductSearchRoute(hit:hit,path:target.path,name:file.name,authorizedRoot:target.authorizedRoot,
                                                session:session,offline:model.account?.offline ?? false,owner:state.presentation,target:target)
                                            if model.beginSearchDirectory(target,id:route.id,session:session,offline:route.offline) {opened=route}
                                        } else if hit.album != nil {
                                            opened=ProductSearchRoute(hit:hit,path:nil,name:hit.album?.name ?? "",authorizedRoot:nil,
                                                session:session,offline:model.account?.offline ?? false,owner:state.presentation)
                                        }
                                        if opened != nil {state.cover()}
                                    }
                                } label: { searchRow(hit,scope:group.scope) }.buttonStyle(.plain)
                                    .disabled(model.busy || state.busy || !state.isCurrent() || (hit.file?.directory == true && hit.file.flatMap(state.authorizedPath) == nil))
                                    .accessibilityIdentifier("search-result:" + group.scope + ":" + hit.id)
                            }
                            if state.scope == "all", group.hasMore {
                                Button("product.search_view_all") {
                                    state.draft = state.term; state.submit(scope:group.scope)
                                }.disabled(state.busy)
                            } else if state.canLoadMore {
                                Group {
                                    if state.busy { ProgressView() }
                                    else { Color.clear }
                                }.frame(height:24)
                                    .onAppear { tailVisible = true; state.loadNext() }
                                    .onDisappear { tailVisible = false }
                                    .onChange(of:state.busy) { busy in if !busy && tailVisible { state.loadNext() } }
                            }
                        } header: { if state.scope == "all" {Text(LocalizedStringKey("product.search."+group.scope))} }
                    }
                }
            }.listStyle(.plain).scrollDismissesKeyboard(.interactively)
                .refreshable { await state.refresh() }
        }
        .toolbar(.hidden,for:.navigationBar).toolbar(.hidden,for:.tabBar)
        .task(id:searchIdentity) {
            let changed = activatedIdentity != searchIdentity
            if changed { closeDirectory(); activatedIdentity = searchIdentity }
            state.canPresent = { isPresented() && !model.authenticationRequired && !model.needsPasswordChange &&
                model.account?.generation == model.service.account?.generation && model.account?.offline == model.service.account?.offline }
            if !isPresented() || model.authenticationRequired || model.needsPasswordChange { state.cancel() }
            else if changed { state.activate() }
            else if opened == nil && !model.presentingMedia { state.resume() }
        }
        .onAppear { if opened == nil && !model.presentingMedia { state.resume() } }
        .onChange(of:model.presentingMedia) { value in if !value && opened == nil { state.resume() } }
        .onDisappear { if isPresented() { state.cover() } else { closeDirectory();state.cancel() } }
        .alert("product.search_clear_confirm",isPresented:$clearHistory) {
            Button("action.cancel",role:.cancel) {}
            Button("product.search_clear_history",role:.destructive) {state.removeHistory(nil)}
        }
        .navigationDestination(isPresented:Binding(get:{opened != nil},set:{if !$0 {closeDirectory()}})) {
            if let opened {
                if opened.target != nil {
                    directoryContent(opened,closeDirectory).id(opened.id)
                } else {
                    ProductSearchContents(model:model,hit:opened.hit,route:opened,isPresented:{state.isCurrent(opened.owner) && self.opened?.id == opened.id},openPreview:openPreview)
                        .id(opened.id)
                }
            }
        }
    }
    private func closeDirectory() {
        if let opened {model.endSearchDirectory(opened.id,restore:isPresented())}
        opened=nil
    }
    private func openPreview(_ node:RemoteNode,_ context:[RemoteNode],_ fromAlbum:Bool) {
        let owner=state.presentation
        guard state.isCurrent(owner),let session=model.account?.generation,let offline=model.account?.offline else {return}
        if model.enter(node,previewContext:context,fromAlbum:fromAlbum,locationHandler:{location,returnedSession in
            guard state.isCurrent(owner),session==returnedSession,model.account?.offline==offline else {return false}
            let route=ProductSearchRoute(hit:nil,path:location.directoryPath,name:location.directorySegments.last ?? location.scopeLabel,
                authorizedRoot:location.authorizedRoot,session:session,offline:offline,owner:owner,target:location.navigationTarget)
            guard model.beginSearchDirectory(location.navigationTarget,id:route.id,session:session,offline:offline) else {return false}
            state.cover();opened=route
            return true
        }) {state.cover()}
    }
    private var searchIdentity: String {
        [model.account?.generation.uuidString ?? "", String(model.account?.offline ?? false),
         String(model.authenticationRequired), String(model.needsPasswordChange), String(isPresented())].joined(separator:"|")
    }
    private func highlighted(_ value: String) -> Text {
        guard !state.term.isEmpty else { return Text(value) }
        var result = Text("")
        var cursor = value.startIndex
        while cursor < value.endIndex,
              let match = value.range(of:state.term,options:.caseInsensitive,range:cursor..<value.endIndex) {
            result = result + Text(String(value[cursor..<match.lowerBound]))
                + Text(String(value[match])).foregroundColor(ProductPalette.accent).bold()
            cursor = match.upperBound
        }
        return result + Text(String(value[cursor...]))
    }
    private func searchRow(_ hit: RemoteSearchHit, scope: String) -> some View {
        HStack(spacing:12) {
            if let file = hit.file { RemoteFileThumbnail(node:file,service:model.service,session:model.account?.generation).frame(width:44,height:44) }
            else { Image(systemName:"photo.on.rectangle").frame(width:44,height:44) }
            VStack(alignment:.leading,spacing:4) {
                highlighted(hit.file?.name ?? hit.album?.name ?? "").font(.subheadline).lineLimit(2)
                if let names=hit.album?.collectionNames, !names.isEmpty {
                    Text(names).font(.caption).lineLimit(2).foregroundStyle(.secondary)
                }
                if let excerpt = hit.excerpt, !excerpt.isEmpty {highlighted(excerpt).font(.caption).foregroundStyle(.secondary).lineLimit(3)}
                if let file = hit.file {
                    if scope == "media" {
                        Text(file.taken.flatMap(Int64.init).map { ProductDates.day(Date(timeIntervalSince1970:Double($0)/1000)) } ?? "—")
                            .font(.caption).foregroundStyle(.secondary)
                    } else if ["files","documents"].contains(scope) {
                        if state.locationLoading { ProgressView().controlSize(.small) }
                        else { Text(state.location(file)?.displayLabel ?? "—").font(.caption2).foregroundStyle(.secondary).lineLimit(1) }
                    }
                }
            }
        }.frame(maxWidth:.infinity,minHeight:52,alignment:.leading).contentShape(Rectangle())
    }
}

/// Favorites retain their own window and catalog while ordinary overlays cover the page.
private struct ProductFavorites:View {
    @ObservedObject var model:RemoteTestModel
    let origin:ProductTrashOrigin
    private var session:UUID? {origin.session}
    private var offline:Bool {origin.offline}
    var isPresented:()->Bool
    var showTrash:()->Void
    let directoryContent:(ProductSearchRoute,@escaping ()->Void)->AnyView
    @State private var directoryLayout:RemoteFileLayout = .list
    @State private var owner=UUID()
    @State private var nodes:[RemoteNode]=[]
    @State private var page=0
    @State private var more=false
    @State private var loading=false
    @State private var loaded=false
    @State private var readSettled=false
    @State private var readInvalidated=false
    @State private var errorKey=""
    @State private var request=UUID()
    @State private var readInvocation=UUID()
    @State private var requestedPage=1
    @State private var opened:ProductSearchRoute?
    @State private var grid=false
    @State private var listTail=false
    @State private var gridTail=false
    @State private var catalog:RemoteSpaceCatalog?
    @State private var locationRequest=UUID()
    @State private var locationInvocation=UUID()
    @State private var locationLoading=false
    @State private var locationFailed=false
    private func current()->Bool {
        session != nil && isPresented() && model.account?.generation == session && model.service.account?.generation == session &&
        model.account?.offline == offline && model.service.account?.offline == offline && !model.authenticationRequired && !model.needsPasswordChange
    }
    private func allows(_ node:RemoteNode)->Bool {
        current() && !model.busy && (!node.directory || catalog?.authorizedPath(path:node.path) != nil)
    }
    var body:some View {
        VStack(spacing:0) {
            HStack(spacing:8) {favoritesLabel;Spacer(minLength:0);trashButton;viewButton}
                .font(.subheadline).padding(.horizontal,12)
            if locationFailed {
                HStack {Text("product.search_location_failed").font(.caption);Spacer();Button("product.retry") {locationFailed=false;locationRequest=UUID()}}
                    .padding(.horizontal,16)
            }
            // Keep both native scroll containers mounted so switching layouts preserves each offset.
            ZStack {
                List {
                    ForEach(nodes,id:\.path) {node in
                        favoriteButton(node,tile:false)
                            .swipeActions(edge:.trailing,allowsFullSwipe:false) {
                                if !node.directory {
                                    Button {model.setFileFavorite(node,selected:false)} label:{Label("product.unfavorite",systemImage:"heart")}
                                        .tint(.orange).disabled(!current() || model.busy || offline)
                                }
                            }
                    }
                    footer(tile:false).listRowSeparator(.hidden)
                }.listStyle(.plain).refreshable {await refresh()}
                    .simultaneousGesture(DragGesture().onChanged {_ in loadNext(tile:false)})
                    .opacity(grid ? 0:1).allowsHitTesting(!grid).accessibilityHidden(grid)
                ScrollView {
                    LazyVGrid(columns:[GridItem(.adaptive(minimum:140),spacing:8)],spacing:12) {
                        Section {ForEach(nodes,id:\.path) {favoriteButton($0,tile:true)}} footer:{footer(tile:true)}
                    }.padding(.horizontal,12)
                }.refreshable {await refresh()}
                    .simultaneousGesture(DragGesture().onChanged {_ in loadNext(tile:true)})
                    .opacity(grid ? 1:0).allowsHitTesting(grid).accessibilityHidden(!grid)
            }
        }
        .task(id:request) {await load()}
        .task(id:locationRequest) {await loadLocations()}
        .onChange(of:model.fileFavoritesRevision) {_ in requestedPage=1;readSettled=false;request=UUID()}
        .navigationDestination(isPresented:Binding(get:{opened != nil},set:{if !$0 {closeDirectory()}})) {
            if let opened {directoryContent(opened,closeDirectory).id(opened.id)}
        }
        .onDisappear {if !isPresented() {closeDirectory()}}
    }
    private func closeDirectory() {
        guard let route=opened else {return}
        if model.searchDirectoryJourneyIDs.last==route.id {directoryLayout=model.fileLayout}
        model.endSearchDirectory(route.id)
        opened=nil
    }
    private func enterDirectory(_ target:RemoteAuthorizedPath,name:String,node:RemoteNode?=nil)->Bool {
        guard current(),opened==nil,let session else {return false}
        let route=ProductSearchRoute(hit:nil,path:target.path,name:name,authorizedRoot:target.authorizedRoot,
            session:session,offline:offline,owner:owner,target:target,favoriteDirectory:true)
        guard model.beginSearchDirectory(target,id:route.id,session:session,offline:offline,
            favoriteLayout:directoryLayout,reference:node) else {return false}
        opened=route
        return true
    }
    private var favoritesLabel:some View {
        Button {} label:{Text("product.favorites").frame(minHeight:44)}.disabled(true)
    }
    @ViewBuilder private var trashButton:some View {
        if let scope=model.trashScope(directory:origin.directory,boundary:origin.boundary,previousApplication:origin.previousApplication,session:session,offline:offline) {
            if scope.entryVisible {
                Button {
                    if current() && !model.busy && !loading && opened==nil && !model.presentingMedia {showTrash()}
                } label:{Text("product.trash").fixedSize(horizontal:false,vertical:true).frame(minHeight:44)}
                    .disabled(!current() || model.busy || loading || opened != nil || model.presentingMedia)
            }
        } else {
            Button {model.refreshTrashAvailability()} label: {
                HStack(spacing:4) {Text("product.trash");if model.accountRoleLoading {ProgressView().controlSize(.small)} else {Image(systemName:"arrow.clockwise")}}.frame(minHeight:44)
            }.disabled(!current() || model.accountRoleLoading || model.navigationLoading)
                .accessibilityLabel(Text("product.trash")+Text(" · ")+Text("product.retry"))
        }
    }
    private var viewButton:some View {
        Button {grid.toggle()} label:{Image(systemName:grid ? "list.bullet":"square.grid.2x2").frame(minWidth:44,minHeight:44)}
            .accessibilityLabel(Text("product.view_mode"))
    }
    @ViewBuilder private func favoriteButton(_ node:RemoteNode,tile:Bool)->some View {
        Button {open(node)} label: {
            if tile {
                VStack(alignment:.leading,spacing:5) {
                    thumbnail(node,tile:true).aspectRatio(1,contentMode:.fit)
                    Text(node.name).font(.subheadline).lineLimit(2)
                    location(node)
                }.frame(maxWidth:.infinity,alignment:.leading).contentShape(Rectangle())
            } else {
                HStack(spacing:12) {
                    thumbnail(node,tile:false).frame(width:36,height:42)
                    VStack(alignment:.leading,spacing:4) {Text(node.name).font(.subheadline).lineLimit(2);location(node)}
                    Spacer(minLength:0)
                    if node.directory {Image(systemName:"chevron.right").font(.caption).foregroundStyle(.secondary)}
                }.frame(maxWidth:.infinity,minHeight:60,alignment:.leading).contentShape(Rectangle())
            }
        }.buttonStyle(.plain).disabled(!allows(node))
        .contextMenu {
            if !node.directory {
                Button("product.unfavorite",systemImage:"heart") {model.setFileFavorite(node,selected:false)}
                    .disabled(!current() || model.busy || offline)
            }
            Button("product.download",systemImage:"square.and.arrow.down") {model.download(node)}.disabled(!current() || model.downloading)
        }
    }
    @ViewBuilder private func thumbnail(_ node:RemoteNode,tile:Bool)->some View {
        if grid == tile {RemoteFileThumbnail(node:node,service:model.service,session:session,fillsTile:tile)}
        else {Image(systemName:node.directory ? "folder":"doc").resizable().scaledToFit().foregroundStyle(.secondary)}
    }
    @ViewBuilder private func location(_ node:RemoteNode)->some View {
        if locationLoading {ProgressView().controlSize(.small)}
        else {Text(catalog?.containingLocation(path:node.path)?.displayLabel ?? "—").font(.caption).foregroundStyle(.secondary).lineLimit(2)}
    }
    private func footer(tile:Bool)->some View {
        VStack(spacing:8) {
            if loading {ProgressView()}
            else if readInvalidated {Button("product.retry"){readSettled=false;request=UUID()}}
            else if !errorKey.isEmpty {Text(LocalizedStringKey(errorKey)).font(.caption);Button("product.retry"){readSettled=false;request=UUID()}}
            else if loaded && nodes.isEmpty {Image(systemName:"heart").font(.largeTitle);Text("product.favorites_empty")}
            if more && errorKey.isEmpty {
                Color.clear.frame(height:1)
                    .onAppear {if tile {gridTail=true} else {listTail=true};loadNext(tile:tile)}
                    .onDisappear {if tile {gridTail=false} else {listTail=false}}
                    .onChange(of:loading) {value in if !value {loadNext(tile:tile)}}
            }
        }.frame(maxWidth:.infinity).padding()
    }
    private func loadNext(tile:Bool) {
        guard grid==tile,current(),opened == nil,!model.presentingMedia,!loading,!readInvalidated,!model.busy,more,errorKey.isEmpty,grid ? gridTail:listTail else {return}
        loading=true;requestedPage=page+1;readSettled=false;request=UUID()
    }
    private func refresh() async {
        guard current(),!loading,!model.busy else {return}
        requestedPage=1;readSettled=false
        await load()
    }
    private func load() async {
        guard current(),!readSettled,let session else {return}
        let ticket=request,target=requestedPage,revision=model.fileFavoritesRevision,invocation=UUID()
        readInvocation=invocation
        func owns()->Bool {current() && ticket==request && revision==model.fileFavoritesRevision && readInvocation==invocation}
        loading=true;readInvalidated=false;errorKey=""
        defer {if owns() {loading=false}}
        do {
            let incoming:[RemoteNode],hasMore:Bool,completed:Int
            if target==1 {
                let result=try await model.service.refreshFileFavorites(loadedPages:max(page,1),expectedSession:session)
                incoming=result.items;hasMore=result.hasMore;completed=result.page
            } else {
                let result=try await model.service.fileFavorites(page:target,expectedSession:session)
                incoming=result.items;hasMore=result.hasMore;completed=target
            }
            try Task.checkCancellation();guard owns() else {return}
            var seen=Set<String>()
            let combined=((target==1 ? []:nodes)+incoming).filter {seen.insert($0.path).inserted}
            if target>1 && hasMore && combined.count==nodes.count {throw ClientFailure("invalid_response")}
            nodes=combined;page=completed;more=hasMore;loaded=true;readSettled=true
            model.observeFileFavorites(nodes,complete:!hasMore)
            if catalog==nil && !locationLoading && !locationFailed && !nodes.isEmpty {locationRequest=UUID()}
        } catch {
            guard owns(),!Task.isCancelled else {return}
            if error is CancellationError || (error as? ClientFailure)?.code == "session_closed" {
                readInvalidated=true;return
            }
            errorKey=offline ? "error.offline_not_cached":"product.favorites_load_failed"
        }
    }
    private func loadLocations() async {
        guard current(),catalog==nil,!locationFailed,!nodes.isEmpty,let session else {return}
        let ticket=locationRequest,invocation=UUID()
        locationInvocation=invocation
        func owns()->Bool {current() && ticket==locationRequest && locationInvocation==invocation}
        locationLoading=true
        defer {if owns() {locationLoading=false}}
        do {
            let value=try await model.service.loadSpaceCatalog(session:session)
            try Task.checkCancellation();guard owns() else {return}
            catalog=value
        } catch {if owns() && !Task.isCancelled && !(error is CancellationError) {locationFailed=true}}
    }
    private func open(_ node:RemoteNode) {
        guard allows(node) else {return}
        if node.directory {
            guard let target=catalog?.authorizedPath(path:node.path) else {return}
            _ = enterDirectory(target,name:node.name,node:node)
        } else {openPreview(node,nodes,false)}
    }
    private func openPreview(_ node:RemoteNode,_ context:[RemoteNode],_ fromAlbum:Bool) {
        guard current(),let session else {return}
        let presentation=owner
        model.enter(node,previewContext:context,fromAlbum:fromAlbum,locationHandler:{location,returnedSession in
            guard current(),owner==presentation,returnedSession==session else {return false}
            return enterDirectory(location.navigationTarget,name:location.directorySegments.last ?? location.scopeLabel)
        })
    }
}

/// Search and Favorites keep their lists while Files presents a temporary directory.
private struct ProductSearchRoute: Identifiable {
    let id = UUID()
    let hit: RemoteSearchHit?
    let path: String?
    let name: String
    let authorizedRoot: String?
    let session: UUID
    let offline: Bool
    let owner: UUID
    var target:RemoteAuthorizedPath? = nil
    var favoriteDirectory = false
}

private struct ProductSearchContents: View {
    @ObservedObject var model: RemoteTestModel
    let hit: RemoteSearchHit?
    var route: ProductSearchRoute? = nil
    var isPresented: () -> Bool = { true }
    var openPreview: ((RemoteNode,[RemoteNode],Bool) -> Void)? = nil
    @Environment(\.dismiss) private var dismiss
    @State private var directories: [RemoteNode] = []
    @State private var nodes: [RemoteNode] = []
    @State private var page = 1
    @State private var more = false
    @State private var busy = false
    @State private var errorKey = ""
    @State private var request = UUID()
    @State private var requestedPage = 1
    @State private var tailVisible = false
    @State private var readSettled = false
    private var folder: RemoteNode? { directories.last ?? hit?.file }
    private var folderPath: String? { directories.last?.path ?? route?.path ?? hit?.file?.path }
    private var album: RemoteAlbum? { hit?.album }
    private func current() -> Bool {
        guard isPresented(), !model.authenticationRequired, !model.needsPasswordChange else { return false }
        guard let route else { return true }
        if album == nil {
            guard let path=folderPath, let root=route.authorizedRoot, RemoteClientService.withinDirectory(path:path,directory:root) else {return false}
        }
        return model.account?.generation == route.session && model.service.account?.generation == route.session &&
            model.account?.offline == route.offline && model.service.account?.offline == route.offline
    }
    private func allows(_ node:RemoteNode) -> Bool {
        guard current() else {return false}
        guard route != nil, album == nil else {return true}
        guard let root=route?.authorizedRoot,let path=folderPath else {return false}
        return RemoteClientService.withinDirectory(path:node.path,directory:root) && RemoteClientService.withinDirectory(path:node.path,directory:path)
    }
    private func preview(_ node:RemoteNode) {
        guard allows(node), !busy, !model.busy else { return }
        let context = nodes.filter(allows)
        if let openPreview { openPreview(node,context,album != nil) }
        else { model.enter(node,previewContext:context,fromAlbum:album != nil) }
    }
    var body: some View {
        Group {
            if album != nil {
                ScrollView {
                    LazyVGrid(columns:Array(repeating:GridItem(.flexible(),spacing:2),count:3),spacing:2) {
                        ForEach(nodes) {node in Button {preview(node)} label: {
                            RemoteFileThumbnail(node:node,service:model.service,session:model.account?.generation,fillsTile:true).aspectRatio(1,contentMode:.fit)
                        }.buttonStyle(.plain).accessibilityLabel(node.motionPhoto == true ? Text(verbatim:node.name) + Text(" · ") + Text("product.filter.motion") : Text(verbatim:node.name))
                            .accessibilityIdentifier((route == nil ? "favorites-content:" : "search-content:")+node.id)}
                    }
                    footer
                }
            } else {
                List {
                    ForEach(nodes) {node in Button {
                        guard allows(node), !busy else {return}
                        if node.directory {directories.append(node); reload()}
                        else {preview(node)}
                    } label: {
                        HStack(spacing:12) {
                            RemoteFileThumbnail(node:node,service:model.service,session:model.account?.generation).frame(width:36,height:42)
                            Text(node.name).font(.subheadline).lineLimit(2)
                        }.frame(maxWidth:.infinity,minHeight:52,alignment:.leading).contentShape(Rectangle())
                    }.buttonStyle(.plain).disabled(!allows(node)).accessibilityIdentifier((route == nil ? "favorites-content:" : "search-content:")+node.id)}
                    footer.listRowSeparator(.hidden)
                }.listStyle(.plain)
            }
        }.refreshable {
            guard !busy else { return }
            requestedPage = 1; readSettled=false
            await load()
        }.navigationTitle(album?.name ?? directories.last?.name ?? route?.name ?? folder?.name ?? "")
            .navigationBarTitleDisplayMode(.inline).navigationBarBackButtonHidden()
            .toolbar(.visible,for:.navigationBar).toolbar(.hidden,for:.tabBar)
            .toolbar {ToolbarItem(placement:.navigationBarLeading) {
                Button {
                    if !directories.isEmpty {directories.removeLast();reload()} else {dismiss()}
                } label:{Image(systemName:"chevron.left").frame(width:44,height:44)}.accessibilityLabel(Text("product.back"))
            }}
            .task(id:request) {await load()}
            .onDisappear { request=UUID(); busy=false }
    }
    private var footer: some View {
        VStack(spacing:12) {
            if busy {ProgressView()}
            if !errorKey.isEmpty { Text(LocalizedStringKey(errorKey)).font(.caption); Button("product.retry"){readSettled=false;request = UUID()} }
            else if more {
                Color.clear.frame(height:1)
                    .onAppear { tailVisible = true; loadNext() }
                    .onDisappear { tailVisible = false }
                    .onChange(of:busy) { value in if !value && tailVisible { loadNext() } }
            }
            else if nodes.isEmpty && !busy {Text(album == nil ? "product.empty_folder":"product.no_photos").foregroundStyle(.secondary)}
        }.frame(maxWidth:.infinity).padding()
    }
    private func loadNext() {
        guard current(), !model.presentingMedia, !model.busy, !busy, more, errorKey.isEmpty else { return }
        readSettled=false; busy = true; requestedPage = page+1; request = UUID()
    }
    private func reload() { readSettled=false; nodes = [];page = 1;more = false;requestedPage = 1;request = UUID() }
    private func load() async {
        guard self.current(), !readSettled else {return}
        let current = request; let session = route?.session ?? model.account?.generation; let target = requestedPage
        busy = true;errorKey = ""
        defer {if request == current && self.current() {busy = false}}
        do {
            var items: [RemoteNode] = []; var hasMore = false
            if let album = album {
                let result = try await model.service.albumMedia(id:album.id,page:target,expectedSession:session)
                items = result.items; hasMore = result.hasMore
            } else if let path = folderPath {
                try await model.service.directory(path:path,page:target,expectedSession:session) {snapshot,error,_,_ in
                    guard current == request, self.current(), !Task.isCancelled, session == model.account?.generation else {return}
                    if let snapshot {items = snapshot.items;hasMore = snapshot.hasMore}
                    if let error {errorKey = "error."+error}
                }
                if !errorKey.isEmpty {if current == request && self.current() {readSettled=true};return}
            }
            try Task.checkCancellation()
            guard current == request,self.current(),session == model.account?.generation else {return}
            var known = Set((target == 1 ? [] : nodes).map(\.id))
            let added = items.filter { known.insert($0.id).inserted }
            nodes = (target == 1 ? [] : nodes) + added
            page = target;more = hasMore && !added.isEmpty;readSettled=true
        } catch {if current == request && self.current() && session == model.account?.generation && !Task.isCancelled {
            readSettled=true;errorKey = "error.\((error as? ClientFailure)?.code ?? "network_failed")"
        }}
    }
}

private struct ProductRecordsEmpty: View {
    var body: some View {
        VStack(spacing:12) {
            Image(systemName:"arrow.up.arrow.down").font(.largeTitle).accessibilityHidden(true)
            Text("product.no_tasks").multilineTextAlignment(.center).fixedSize(horizontal:false,vertical:true)
        }.foregroundStyle(.secondary).frame(maxWidth:.infinity,minHeight:240)
    }
}

struct ProductTaskPage:View {
    @StateObject private var recordsPull = PagePull()
    @State private var refreshingRecords = false
    @ObservedObject var model:RemoteTestModel
    @State private var filter = "all"
    @State private var kind:String
    let backupOnly:Bool
    init(model:RemoteTestModel,initialKind:String="all") {self.model=model;backupOnly=initialKind == "backup";_kind=State(initialValue:initialKind)}
    @State private var preview: ProductDownloadResult?
    @State private var pendingResult: ProductDownloadResult?
    @State private var selected:ProductDownload?
    @State private var cancelling:ProductDownload?
    @State private var picking = false
    @State private var picks = Set<String>()
    @State private var pendingCancel: TaskRecordSelection?
    @State private var pendingHistory: TaskRecordSelection?
    @State private var backupSession: UUID?
    @State private var bulkCancel=false
    @State private var bulkBusy=false
    @State private var bulkFailed=false
    @State private var resultUnavailable=false
    private var currentFilter:Bool {model.downloadsFilter == filter && model.downloadsKind == kind}
    private var rows: [ProductDownload] {
        currentFilter ? model.downloads.filter { $0.session == model.account?.generation } : []
    }
    private var history: Set<String> {
        guard currentFilter, !rows.isEmpty else { return [] }
        return picking ? model.taskHistoryIDs.intersection(picks) : model.taskHistoryIDs
    }
    private var removable: Set<String> {
        pendingHistory?.remaining(session:model.account?.generation,kind:kind,filter:filter,eligible:history) ?? []
    }
    private var cancellable: [ProductDownload] { pendingCancel.map(cancellableRows) ?? [] }
    private func cancellableRows(_ request: TaskRecordSelection) -> [ProductDownload] {
        let ids = request.remaining(session:model.account?.generation,kind:kind,filter:filter,eligible:picks)
        return rows.filter { ids.contains($0.id) && RemoteClientService.taskActions($0.rawState).contains("cancel") }
    }
    private var cancellationTitle: String {
        if cancellable.count <= 1 { return ProductStrings.text("product.task_cancel_title") }
        return String.localizedStringWithFormat(ProductStrings.text("product.tasks_cancel_title",tableName:"ItemCounts",comment:""),cancellable.count)
    }
    private func selection(_ ids:Set<String>) -> TaskRecordSelection? {
        guard let session = model.account?.generation, !ids.isEmpty, currentFilter else { return nil }
        return TaskRecordSelection(session:session,kind:kind,filter:filter,ids:ids)
    }
    private var historyButton: some View {
        Button {
            pendingHistory = selection(history)
        } label: {
            Image(systemName:"trash").frame(width:44,height:44)
        }.accessibilityLabel(Text(LocalizedStringKey(picking ? "product.remove_download_history" : "product.clear_download_history")))
        .disabled(bulkBusy)
    }
    var body:some View {
        VStack(spacing:8) {
            if !backupOnly {HStack {
                Menu {
                    ForEach(["all","backup","upload","download"],id:\.self) {value in
                        Button {kind=value} label: {if kind==value {Label(LocalizedStringKey("product.task_kind."+value),systemImage:"checkmark")} else {Text(LocalizedStringKey("product.task_kind."+value))}}
                    }
                } label: {HStack(spacing:5){Text(LocalizedStringKey("product.task_kind."+kind));Image(systemName:"chevron.down").font(.caption)}}
                Spacer()
                if !picking && !history.isEmpty { historyButton }
                if !rows.isEmpty {
                    if picking {
                        Button("product.select_all_displayed") { selectAllDownloads() }.disabled(bulkBusy)
                    }
                    Button(picking ? "action.done" : "product.select") { picks.removeAll(); picking.toggle() }
                        .disabled(bulkBusy)
                }
            }.disabled(bulkBusy).padding(.horizontal,16).padding(.top,8)}
            HStack(spacing:0) {
            ViewThatFits(in:.horizontal) {
                HStack(spacing:3) {
                    ForEach(["all","active","finished","failed","cancelled"],id:\.self) { value in
                        Button {filter=value} label: {
                            statusLabel(value).font(.footnote.weight(filter == value ? .semibold : .regular)).lineLimit(1).fixedSize()
                                .padding(.horizontal,8).padding(.vertical,6)
                                .background(filter==value ? ProductPalette.accent:Color.secondary.opacity(0.09),in:Capsule())
                                .foregroundStyle(filter==value ? Color.white:Color.primary)
                                .frame(minHeight:44)
                        }.buttonStyle(.plain).accessibilityAddTraits(filter==value ? .isSelected:[])
                    }
                }.fixedSize(horizontal:true,vertical:false)
                Menu {ForEach(["all","active","finished","failed","cancelled"],id:\.self) { value in
                    Button {filter=value} label: {
                        if filter == value { Label { statusLabel(value) } icon: { Image(systemName:"checkmark") } }
                        else { statusLabel(value) }
                    }
                }} label: {HStack {statusLabel(filter);Image(systemName:"chevron.down").font(.caption)}}
            }.frame(maxWidth:.infinity,alignment:.leading).padding(.horizontal,10)
            if backupOnly && !model.backupRecordActions.isEmpty {
                Menu {
                    Text("product.backup_bulk_scope")
                    Button("product.pause_all") {bulk("pause")}.disabled(!model.backupRecordActions.contains("pause"))
                    Button("product.resume_all") {bulk("resume")}.disabled(!model.backupRecordActions.contains("resume"))
                    Button("product.retry_all") {bulk("retry")}.disabled(!model.backupRecordActions.contains("retry"))
                    Button("product.cancel_all",role:.destructive) {backupSession=model.account?.generation;bulkCancel=true}
                } label:{Image(systemName:"ellipsis").frame(width:44,height:44)}.disabled(bulkBusy).accessibilityLabel("product.more_actions")
            }
            }.disabled(bulkBusy)
            if picking && !rows.isEmpty {
                HStack(spacing:2) {
                    Text("\(picks.count)").accessibilityLabel(Text("product.selected") + Text(" \(picks.count)"))
                    Spacer(minLength:0)
                    if !history.isEmpty { historyButton }
                    ForEach(["pause","resume","retry","cancel"],id:\.self) { action in
                        let eligible = rows.filter {picks.contains($0.id) && RemoteClientService.taskActions($0.rawState).contains(action)}.map(\.id)
                        if !eligible.isEmpty {
                            Button {if action == "cancel" {pendingCancel=selection(Set(eligible))} else {applyDownloads(eligible,action)}} label: {
                                Image(systemName:action == "pause" ? "pause" : action == "resume" ? "play" : action == "retry" ? "arrow.clockwise" : "xmark").frame(width:44,height:44)
                            }.accessibilityLabel(LocalizedStringKey(action == "cancel" ? (eligible.count == 1 ? "product.task_cancel_action" : "product.tasks_cancel_action") : "product."+action)).disabled(bulkBusy)
                        }
                    }
                }.padding(.horizontal,16)
            }
            List {
            ForEach(model.downloadControlNotices) {notice in
                VStack(alignment:.leading,spacing:6) {
                    if !notice.name.isEmpty {Text(notice.name).font(.subheadline)}
                    Text(LocalizedStringKey("product."+notice.action)).font(.caption)
                    Text("product.task_control_unconfirmed").font(.subheadline).foregroundStyle(.secondary)
                    Button("product.close") {model.dismissDownloadControlNotice(notice.id)}
                }.frame(maxWidth:.infinity,alignment:.leading).padding(.horizontal,16)
            }
            if currentFilter && !model.downloadsError.isEmpty {
                VStack(spacing:8) {
                    Text(LocalizedStringKey(model.downloadsError)).font(.subheadline).foregroundStyle(.secondary)
                    Button("product.retry") {Task {await model.loadDownloads()}}.disabled(model.downloadsLoading)
                }.padding()
            }
            if model.account == nil {Text("product.connect").foregroundStyle(.secondary).padding()}
            else if !currentFilter || (rows.isEmpty && (model.downloadsLoading || (!model.downloadsLoaded && model.downloadsError.isEmpty))) {
                if !ProductPalette.isFlashNAS {ProgressView().frame(maxWidth:.infinity).listRowSeparator(.hidden).listSectionSeparator(.hidden)}
            }
            else if rows.isEmpty && model.downloadsLoaded && model.downloadsError.isEmpty {
                ProductRecordsEmpty().listRowSeparator(.hidden).listSectionSeparator(.hidden)
                    .background {if ProductPalette.isFlashNAS {PagePullProbe(pull:recordsPull)}}
            }
            else if !rows.isEmpty {ForEach(rows) {item in Group {
                    HStack(spacing:7) {
                        Button {if picking {if !picks.insert(item.id).inserted {picks.remove(item.id)}} else {selected=item}} label: {
                            HStack(spacing:8) {
                                if picking {
                                    Image(systemName:picks.contains(item.id) ? "checkmark.circle.fill" : "circle")
                                        .foregroundStyle(ProductPalette.accent).frame(width:20).accessibilityHidden(true)
                                } else {
                                    Image(systemName:item.backup ? "photo.on.rectangle":item.kind == "upload" ? "arrow.up.to.line":"arrow.down.to.line")
                                        .foregroundStyle(ProductPalette.accent).frame(width:20).accessibilityHidden(true)
                                }
                                Text(item.name).font(.subheadline).foregroundStyle(.primary).lineLimit(1).truncationMode(.tail).frame(maxWidth:.infinity,alignment:.leading)
                                Text(LocalizedStringKey("product.task."+item.state)).font(.caption).foregroundStyle(item.state == "failed" ? Color.red : .secondary).lineLimit(1)
                                if let amount = item.amount { Text(amount).font(.caption.monospacedDigit()).foregroundStyle(.secondary).lineLimit(1) }
                            }.frame(maxWidth:.infinity,alignment:.leading).frame(minHeight:44).contentShape(Rectangle())
                            .overlay(alignment:.bottom){if item.rawState=="RUNNING" && item.fraction>=0 {ProgressView(value:item.fraction).scaleEffect(x:1,y:0.5,anchor:.bottom)}}
                        }.buttonStyle(.plain).accessibilityAddTraits(picking && picks.contains(item.id) ? .isSelected : [])
                            .disabled(bulkBusy)
                        if !picking { HStack(spacing:0) {
                        ForEach(RemoteClientService.taskActions(item.rawState),id:\.self) {action in
                            Button {perform(action,item)} label: {
                                Image(systemName:action == "pause" ? "pause":action == "resume" ? "play":action == "retry" ? "arrow.clockwise":"xmark").frame(width:44,height:44)
                            }.buttonStyle(.borderless).accessibilityLabel(LocalizedStringKey(action == "cancel" ? "product.task_cancel_action" : "product."+action))
                        }
                        if item.state == "finished" {
                            Button {if item.kind != "download" || item.photoAlbum != nil {selected=item} else {openResult(ProductDownloadResult(item, session:model.account?.generation))}} label:{Image(systemName:"chevron.right").frame(width:44,height:44)}
                                .buttonStyle(.borderless).accessibilityLabel(item.kind != "download" ? "product.task_details":"product.view_result")
                        }
                        } }
                    }.frame(minHeight:44)
            }.background { if ProductPalette.isFlashNAS && item.id == rows.first?.id {PagePullProbe(pull:recordsPull)} }
                .listRowInsets(EdgeInsets(top:2,leading:16,bottom:2,trailing:16)).onAppear {if item.id == rows.last?.id {Task {await model.loadDownloads(next:true)}}}}
            }
            }.listStyle(.plain).refreshable {
                guard !model.downloadsLoading, !refreshingRecords else {return}
                recordsPull.didRefresh()
                refreshingRecords=true
                defer {refreshingRecords=false}
                await model.loadDownloads()
            }
        }.overlay(alignment:.top) {
            if ProductPalette.isFlashNAS, let session=model.account?.generation {
                PageReadLine(reading:refreshingRecords || !currentFilter || (!model.downloadsLoaded && model.downloadsLoading),pull:recordsPull)
                    .id(session.uuidString+":"+filter+":"+kind)
            }
        }.task(id:filter+":"+kind) {await model.selectDownloadFilter(filter,kind:kind)}
        .task(id:model.focusedAlbumTask) {
            guard let id=model.focusedAlbumTask, let session=model.account?.generation else {return}
            kind="all";filter="all"
            guard !Task.isCancelled, session == model.account?.generation else {return}
            if let hit=model.downloads.first(where:{$0.session==session && $0.id==id && $0.photoAlbum != nil}) {
                selected=hit
                model.focusedAlbumTask=nil
            }
        }
        .onChange(of:rows.map(\.id)) { _ in
            if let id=model.focusedAlbumTask,let hit=rows.first(where:{$0.id==id && $0.photoAlbum != nil}) {
                selected=hit
                model.focusedAlbumTask=nil
            }
        }
        .onChange(of:filter) { _ in clearDownloadSelection() }
        .onChange(of:kind) { _ in clearDownloadSelection() }
        .onChange(of:rows.map(\.id)) { ids in
            picks.formIntersection(ids)
            if ids.isEmpty { clearDownloadSelection() }
        }
        .onChange(of:removable.isEmpty) { if $0 { pendingHistory = nil } }
        .onChange(of:cancellable.isEmpty) { if $0 { pendingCancel = nil } }
        .onChange(of:model.account?.generation) { _ in
            clearDownloadSelection()
            closeResults()
            bulkCancel = false
            backupSession = nil
            selected = nil
            cancelling = nil
        }
        .onChange(of:model.authenticationRequired) { if $0 { closeResults() } }
        .onChange(of:model.needsPasswordChange) { if $0 { closeResults() } }
        .onDisappear { closeResults() }
        .alert("product.remove_download_history",isPresented:Binding(get:{!removable.isEmpty},set:{if !$0 {pendingHistory=nil}}),presenting:pendingHistory) { request in
            Button("product.remove_download_history",role:.destructive) { removeHistory(request) }
            Button("product.back",role:.cancel) {pendingHistory=nil}
        } message: { _ in
            Text(String.localizedStringWithFormat(ProductStrings.text("product.keep_download_files",tableName:"ItemCounts"),removable.count))
        }
        .alert(Text(verbatim:cancellationTitle),isPresented:Binding(get:{!cancellable.isEmpty},set:{if !$0 {pendingCancel=nil}}),presenting:pendingCancel) { request in
            Button(LocalizedStringKey(cancellable.count == 1 ? "product.task_cancel_action" : "product.tasks_cancel_action"),role:.destructive) {
                let ids = cancellableRows(request).map(\.id)
                pendingCancel = nil
                if !ids.isEmpty { applyDownloads(ids,"cancel") }
            }
            Button("product.back",role:.cancel) {pendingCancel=nil}
        } message:{ _ in if cancellable.count == 1, let row = cancellable.first {Text(row.name)} }
        .alert("product.task_cancel_title",isPresented:Binding(get:{cancelling != nil},set:{if !$0{cancelling=nil}}),presenting:cancelling) { item in
            Button("product.task_cancel_action",role:.destructive) {
                if item.session == model.account?.generation,
                   let row=rows.first(where:{$0.id==item.id}), RemoteClientService.taskActions(row.rawState).contains("cancel") {
                    model.controlDownload(item.id,action:"cancel")
                }
                cancelling=nil
            }
            Button("product.back",role:.cancel) {cancelling=nil}
        } message:{item in Text(item.name)}
        .alert("product.cancel_all",isPresented:$bulkCancel) {
            Button("product.cancel_all",role:.destructive) {
                if let backupSession, backupSession == model.account?.generation { bulk("cancel") }
            }
            Button("product.back",role:.cancel) {}
        } message:{Text("product.backup_bulk_scope")}
        .alert("product.task_control_unconfirmed",isPresented:$bulkFailed) {Button("action.done",role:.cancel){}}
        .alert("product.result_unavailable",isPresented:$resultUnavailable) {Button("action.done",role:.cancel){}}
        .sheet(item:$selected, onDismiss: presentPendingResult) {original in
            let item=model.downloads.first(where:{$0.session==original.session && $0.id==original.id}) ?? original
            NavigationStack {
                Form {
                    LabeledContent("product.name",value:item.name)
                    LabeledContent("product.task_state") {Text(LocalizedStringKey("product.task."+item.state))}
                    if item.photoAlbum == nil {
                        LabeledContent("product.directory_path",value:RemoteClientService.displayFilePath(item.path))
                    }
                    if let amount=item.amount {
                        if item.photoAlbum != nil {LabeledContent("product.album_import_progress",value:amount)}
                        else {LabeledContent("product.size",value:amount)}
                    }
                    if let album=item.photoAlbum,item.state=="finished" {Text(String(format:ProductStrings.text("product.saved_to_album",comment:""),album))}
                    if let code=item.failure {
                        if item.photoAlbum != nil && ["photo_album_access_denied","photo_group_failed","photo_receipt_unconfirmed"].contains(code) {
                            Text(LocalizedStringKey(code == "photo_album_access_denied" ? "product.photo_album_access_denied":"product.album_import_group"))
                            Button("product.album_import_open_settings") {
                                if let url=URL(string:UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                            }
                        } else {
                            let key="error."+code
                            Text(ProductStrings.text(key,comment:"")==key ? ProductStrings.text(item.photoAlbum == nil ? "product.load_failed":"product.album_import_failed",comment:""):ProductStrings.text(key,comment:""))
                        }
                    }
                    ForEach(RemoteClientService.taskActions(item.rawState),id:\.self) {action in
                        Button(LocalizedStringKey(action == "cancel" ? "product.task_cancel_action" : "product."+action)) {if action=="cancel" {selected=nil};perform(action,item)}
                    }
                    if let file=shareableFile(item) {ShareLink(item:file){Text("product.share")}}
                    if item.state=="finished" && item.kind == "download" && item.photoAlbum == nil {
                        Button("product.view_result") {
                            pendingResult = ProductDownloadResult(item, session: model.account?.generation)
                            selected=nil
                            if pendingResult == nil { resultUnavailable = true }
                        }
                    }
                }.navigationTitle("product.task_details").navigationBarTitleDisplayMode(.inline)
                    .toolbar {ToolbarItem(placement:.confirmationAction) {Button("action.done") {selected=nil}}}
            }
        }
        .sheet(item:$preview) { result in
            NavigationStack {
                ProductDownloadPreview(result:result).id(result.id)
                    .navigationTitle(result.file.lastPathComponent).navigationBarTitleDisplayMode(.inline)
                    .toolbar { ToolbarItem(placement:.cancellationAction) { Button("product.close") {
                        if preview?.id == result.id { preview = nil }
                    } } }
            }
        }
    }
    private func statusLabel(_ value:String) -> Text {
        Text(LocalizedStringKey(value == "failed" || value == "cancelled" ? "product.task."+value : "product."+value))
    }
    private func clearDownloadSelection() {
        picking=false; picks.removeAll(); pendingCancel=nil; pendingHistory=nil
    }
    private func removeHistory(_ request: TaskRecordSelection) {
        let ids = request.remaining(session:model.account?.generation,kind:kind,filter:filter,eligible:history)
        guard !ids.isEmpty, !bulkBusy else { return }
        pendingHistory=nil
        bulkBusy=true
        Task { @MainActor in
            defer {bulkBusy=false}
            do {
                try await model.service.removeTaskHistory(Array(ids),filter:request.filter,kind:request.kind,expectedSession:request.session)
            } catch { if model.account?.generation == request.session {bulkFailed=true} }
            guard model.account?.generation == request.session else { return }
            clearDownloadSelection()
            await model.loadDownloads()
        }
    }
    private func selectAllDownloads() {
        let session=model.account?.generation, requestedFilter=filter, requestedKind=kind
        bulkBusy=true
        Task { @MainActor in
            defer {bulkBusy=false}
            while model.downloadsMore && picking && kind==requestedKind && session==model.account?.generation && filter==requestedFilter {
                let previous=model.downloadsPage
                await model.loadDownloads(next:true)
                if model.downloadsPage<=previous {return}
            }
            guard picking,kind==requestedKind,currentFilter,session==model.account?.generation,filter==requestedFilter else {return}
            let ids=Set(rows.map(\.id))
            picks = ids.isSubset(of:picks) ? [] : ids
        }
    }
    private func applyDownloads(_ ids:[String], _ action:String) {
        let session=model.account?.generation
        bulkBusy=true
        Task { @MainActor in
            defer {bulkBusy=false}
            for id in ids {
                guard session != nil,model.account?.generation==session else {return}
                guard let item=rows.first(where:{$0.id==id}),RemoteClientService.taskActions(item.rawState).contains(action) else {continue}
                do {try await model.service.controlDownload(id:id,action:action,expectedSession:session)}
                catch {if model.account?.generation==session {bulkFailed=true}}
            }
            if model.account?.generation==session {clearDownloadSelection();await model.loadDownloads()}
        }
    }
    private func bulk(_ action:String) {
        bulkBusy=true
        Task {let ok=await model.controlBackupRecords(action);bulkBusy=false;if !ok {bulkFailed=true}}
    }
    private func perform(_ action:String,_ item:ProductDownload) {
        guard item.session == model.account?.generation else { return }
        if action=="cancel" {cancelling=item} else {model.controlDownload(item.id,action:action)}
    }
    private func closeResults() {
        pendingResult = nil; preview = nil; selected = nil; resultUnavailable = false
    }
    private func presentPendingResult() {
        guard let result = pendingResult else { return }
        pendingResult = nil
        guard selected == nil, preview == nil, model.account?.generation == result.session else { return }
        openResult(result)
    }
    private func currentResult(_ result: ProductDownloadResult) -> Bool {
        !model.authenticationRequired && !model.needsPasswordChange && model.service.account?.generation == result.session &&
            result.matches(rows.first(where: { $0.id == result.taskID }), current: model.account?.generation) && result.readable
    }
    private func shareableFile(_ item: ProductDownload) -> URL? {
        guard item.session == model.account?.generation else { return nil }
        if item.kind != "download" { return item.file }
        guard item.photoAlbum == nil, let result = ProductDownloadResult(item, session: item.session), currentResult(result) else { return nil }
        return result.file
    }
    private func openResult(_ result: ProductDownloadResult?) {
        guard let result, currentResult(result) else { resultUnavailable = true; return }
        if RemoteClientService.opensExternally(result.file) {
            model.cancelHandoff()
            model.externalFailure = false
            model.externalDocument = SystemShareExport(savedFile:result.file)
        } else { preview = result }
    }

}
private struct ProductPhotoAccessSection:View {
    @ObservedObject var host:HostModel
    @Environment(\.openURL) private var openURL
    @State private var limitedPicker = false
    var body:some View {
        Section("product.photo_access") {
            LabeledContent("photos.access",value:ProductStrings.text("access.\(host.access.rawValue)",comment:""))
            if host.access == .notDetermined {
                Button("photos.authorize") {Task {await host.requestPhotos()}}.disabled(host.requestingPhotos)
            }
            if host.access == .limited {
                Button("photos.manage_limited") {
                    host.refreshAccess()
                    if host.access == .limited {limitedPicker = true}
                }
            }
            if [.full,.limited,.denied].contains(host.access) {
                Button("photos.settings") {
                    if let url=URL(string:UIApplication.openSettingsURLString) {openURL(url)}
                }
            }
            if host.access == .unknown {Button("app.refresh",action:host.refreshAccess)}
        }
        .onAppear(perform:host.refreshAccess)
        .sheet(isPresented:$limitedPicker,onDismiss:host.refreshAccess) {
            LimitedLibrarySheet {limitedPicker=false;host.refreshAccess()}
        }
    }
}
private struct ProductBackupToggle: View {
    let title: LocalizedStringKey
    let symbol: String
    @Binding var isOn: Bool

    var body: some View {
        Toggle(isOn:$isOn) {
            HStack(spacing:12) {
                Image(systemName:symbol).frame(width:22).accessibilityHidden(true)
                Text(title).fixedSize(horizontal:false,vertical:true)
            }.frame(maxWidth:.infinity,alignment:.leading)
        }.padding(.horizontal,12).padding(.vertical,8).frame(minHeight:52)
    }
}

private struct ProductBackupPage:View {
    @ObservedObject var host:HostModel
    @State private var status:BackupStatus?
    @State private var pendingAuto=false
    @State private var pendingStart=false
    @State private var configuration:BackupConfiguration?
    @State private var path=""
    @State private var wifi=true
    @State private var charging=false
    @State private var permissions=false
    @State private var sources=false
    @State private var location=false
    @State private var tags=false
    @State private var tag=""
    @Environment(\.scenePhase) private var scenePhase
    @State private var available:[DeviceAlbum]=[]
    @State private var readableIDs: Set<String>?
    @State private var sourceRead = UUID()
    private var needsSources: Bool {
        selected.isEmpty || readableIDs.map { !selected.isSubset(of: $0) } == true
    }
    @State private var selected=Set<String>()
    @State private var draft=Set<String>()
    @State private var busy=false
    @State private var failed=false
    @State private var sourcesFailed=false
    @State private var sourcesDenied=false
    private var session:UUID? {host.remote.account?.generation}
    private func field(_ title:String,_ symbol:String,_ value:String,_ accessory:String="chevron.right") -> some View {
        HStack(spacing:12) {
            Image(systemName:symbol).frame(width:22)
            VStack(alignment:.leading,spacing:4) {Text(LocalizedStringKey(title));Text(value).font(.caption).foregroundStyle(.secondary)}.frame(maxWidth:.infinity,alignment:.leading)
            Image(systemName:accessory).font(.system(size:18)).foregroundStyle(.secondary)
        }.padding(.horizontal,12).padding(.vertical,8).frame(minHeight:56).contentShape(Rectangle())
    }
    private var summaryMessage: String? {
        guard let status else { return nil }
        if let key = BackupIndicator.key(headline: status.headline, automatic: nil) { return key }
        if status.error != nil || status.failed > 0 { return "product.backup_run_failed" }
        return status.paused ? "product.task.paused" : nil
    }

    private func quantity(_ key: LocalizedStringKey, value: String?, id: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(key).font(.subheadline).foregroundStyle(.secondary)
            Text(value ?? "—").font(.title2.monospacedDigit())
                .accessibilityIdentifier(id)
        }.frame(maxWidth: .infinity, alignment: .leading)
    }

    private var quantities: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .top, spacing: 16) {
                quantity("product.backup_completed_label", value: status.map { String($0.completed) }, id: "backup-completed-count")
                quantity("product.backup_remaining_label", value: status?.remainingText,
                         id: "backup-remaining-count")
            }
            ZStack(alignment: .topLeading) {
                ForEach(BackupIndicator.headlines.values.sorted(), id: \.self) { key in
                    Text(LocalizedStringKey(key)).hidden().accessibilityHidden(true)
                }
                if let message = summaryMessage {
                    Text(LocalizedStringKey(message))
                        .foregroundStyle(message == "product.backup_run_failed" ? Color.red : Color.secondary)
                }
            }.font(.caption).frame(maxWidth: .infinity, alignment: .leading)
        }.padding(.horizontal, 12)
    }

    var body:some View {
        ScrollView {
            VStack(alignment:.leading,spacing:14) {
                quantities
                if let configuration {
                    VStack(spacing:0) {
                        Button {location=true} label:{field("product.backup_location","folder",path,configuration.root == nil ? "chevron.right":"info.circle")}.buttonStyle(.plain)
                        Button {tag="";tags=true} label:{field("product.backup_tag","doc.text",configuration.tag == "default" ? ProductStrings.text("product.backup_default_tag",comment:""):configuration.tag)}.buttonStyle(.plain)
                    }.disabled(busy)
                    VStack(spacing:0) {
                        ProductBackupToggle(title:"product.auto_backup",symbol:"icloud",isOn:Binding(get:{configuration.automatic},set:{value in if value { Task { await prepareSources(enable: true) } } else { Task { await save(automaticValue: false) } }})).disabled(busy)
                        Button {draft=selected;sources=true;Task {await loadSources()}} label:{field("product.source_albums","photo.on.rectangle",needsSources ? ProductStrings.text("product.choose_source_albums",comment:""):String(format:ProductStrings.text("product.selected_source_albums",comment:""),selected.count))}.buttonStyle(.plain).disabled(busy || configuration.selectionRequired)
                        Button {permissions=true} label:{field("product.backup_range","photo.on.rectangle",ProductStrings.text(host.access == .full ? "product.backup_access_full":"access.\(host.access.rawValue)",comment:""))}.buttonStyle(.plain)
                        ProductBackupToggle(title:"product.wifi_only",symbol:"wifi",isOn:Binding(get:{wifi},set:{value in Task {await saveNetwork(value)}})).disabled(busy)
                        ProductBackupToggle(title:"product.charging_backup",symbol:"battery.100",isOn:Binding(get:{charging},set:{value in Task {await save(chargingValue:value)}})).disabled(busy || selected.isEmpty)
                    }
                }
                if failed {Text(configuration == nil ? "product.backup_config_load_failed":"product.backup_config_failed").foregroundStyle(.red);Button("product.retry") {Task {await load()}}}
            }.padding(.horizontal,16).padding(.top,12).padding(.bottom,16)
        }.safeAreaInset(edge:.bottom) {
            Button(status?.paused == true ? "product.backup_resume" : (status?.scanning == true || (status?.completed ?? 0)+(status?.failed ?? 0)<(status?.total ?? 0)) ? "product.backup_pause":"product.backup_now") {
                if status?.paused == true {Task {await control("resume")}}
                else if status?.scanning == true || (status?.completed ?? 0)+(status?.failed ?? 0)<(status?.total ?? 0) {Task {await control("pause")}}
                else { Task { await prepareSources(enable: false) } }
            }.buttonStyle(ProductPrimaryStyle()).disabled(busy || configuration == nil || configuration?.selectionRequired == true).padding(16).background(.bar)
        }.task(id: scenePhase) {
            if scenePhase == .active { await refreshSourceList() }
        }.task(id:session) {
            let owner = session
            configuration=nil;selected=[];status=nil;await load()
            while !Task.isCancelled, owner == session {
                let snapshot = try? await host.remote.service.backupStatus()
                guard !Task.isCancelled, owner == session else { return }
                status = snapshot
                try? await Task.sleep(nanoseconds:1_000_000_000)
            }
        }
        .toolbar {ToolbarItem(placement:.navigationBarTrailing) {
            NavigationLink {ProductTaskPage(model:host.remote,initialKind:"backup").navigationTitle("product.backup_history").navigationBarTitleDisplayMode(.inline)} label:{Image(systemName:"clock.arrow.circlepath").frame(width:44,height:44)}.accessibilityLabel("product.backup_history")
        }}
        .sheet(isPresented:$permissions) {
            NavigationStack {Form {ProductPhotoAccessSection(host:host)}.navigationTitle("product.backup_range").navigationBarTitleDisplayMode(.inline)
                .toolbar {ToolbarItem(placement:.confirmationAction) {Button("action.done") {permissions=false}}}}
        }
        .sheet(isPresented:$sources, onDismiss: { pendingAuto=false; pendingStart=false }) {
            NavigationStack {
                List {
                    if busy {ProgressView()}
                    if sourcesDenied {
                        Text("product.backup_permission_needed")
                        Button("product.photo_access") {sources=false;permissions=true}
                    } else if sourcesFailed {Text("product.load_failed");Button("product.retry") {Task {await loadSources()}}}
                    ForEach(available) {album in
                        Button {if draft.contains(album.id) {draft.remove(album.id)} else {draft.insert(album.id)}} label: {
                            HStack {Text(album.name);Spacer();if draft.contains(album.id) {Image(systemName:"checkmark")}}
                        }.disabled(busy)
                    }
                    if !busy && !sourcesFailed && !sourcesDenied && available.isEmpty {Text("product.no_source_albums")}
                    if failed {Text("product.backup_config_failed").foregroundStyle(.red)}
                }.navigationTitle("product.source_albums").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement:.cancellationAction) {Button("action.cancel") {sources=false;pendingAuto=false;pendingStart=false}.disabled(busy)}
                    ToolbarItem(placement:.confirmationAction) {Button("action.done") {Task {await save(albums:draft)}}.disabled(busy || draft.isEmpty || sourcesFailed || sourcesDenied)}
                }
            }.interactiveDismissDisabled(busy)
        }
        .sheet(isPresented:$location) {
            NavigationStack {Form {
                if configuration?.root != nil {Text(path)} else {TextField("product.backup_location",text:$path).textInputAutocapitalization(.never).autocorrectionDisabled()}
                Text("product.backup_location_note").font(.footnote).foregroundStyle(.secondary)
            }.navigationTitle("product.backup_location").navigationBarTitleDisplayMode(.inline)
                .toolbar {ToolbarItem(placement:.confirmationAction) {Button("action.done") {location=false}}}}
        }
        .sheet(isPresented:$tags) {
            NavigationStack {List {
                ForEach(configuration?.tags ?? [],id:\.self) {value in Button(value == "default" ? ProductStrings.text("product.backup_default_tag",comment:""):value) {Task {await selectTag(value)}}.disabled(busy)}
                TextField("product.backup_new_tag",text:$tag)
                Button("action.done") {Task {await selectTag(tag)}}.disabled(busy || tag.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty)
                if failed {Text("product.backup_config_failed").foregroundStyle(.red)}
            }.navigationTitle("product.backup_tag").navigationBarTitleDisplayMode(.inline)
                .toolbar {ToolbarItem(placement:.cancellationAction) {Button("action.cancel") {tags=false}.disabled(busy)}}
            }.interactiveDismissDisabled(busy)
        }
    }
    @MainActor private func begin() async {
        guard !busy else{return};busy=true;failed=false;defer{busy=false}
        do {try await host.remote.service.startBackup();status=try await host.remote.service.backupStatus()} catch {failed=true}
    }
    @MainActor private func control(_ action:String) async {
        do {try await host.remote.service.controlBackup(action);status=try await host.remote.service.backupStatus()}catch{failed=true}
    }
    @MainActor private func apply(_ value:BackupConfiguration) {
        configuration=value;path=value.root ?? value.suggestion;selected=Set(value.albums);wifi=value.wifiOnly;charging=value.chargingOnly
    }
    @MainActor private func load() async {
        guard !busy,let owner=session else {return};busy=true;failed=false
        defer {busy=false}
        do {let value=try await host.remote.service.backupConfiguration();guard owner==session,!Task.isCancelled else{return};apply(value)} catch {if owner==session && !Task.isCancelled {failed=true}}
    }
    // A limited Photos grant may hide a source. Keep the saved IDs until the user confirms.
    @MainActor @discardableResult private func refreshSourceList() async -> Bool {
        let request = UUID()
        sourceRead = request
        let granted = host.photos.access.canRead
        let albums = granted ? try? await PhotoBrowserService.albums() : nil
        guard request == sourceRead, !Task.isCancelled else { return false }
        available = albums ?? []
        readableIDs = Set(available.map(\.id))
        sourcesDenied = !granted
        sourcesFailed = granted && albums == nil
        if sources { draft.formIntersection(readableIDs ?? []) }
        return !sourcesDenied && !sourcesFailed
    }

    @MainActor private func prepareSources(enable: Bool) async {
        guard !busy, let owner=session else { return }
        busy=true
        let ready = await refreshSourceList()
        busy=false
        guard owner==session, !Task.isCancelled else { return }
        if ready && !needsSources {
            if enable { await save(automaticValue:true) } else { await begin() }
        } else {
            pendingAuto=enable
            pendingStart = !enable
            draft=selected.intersection(readableIDs ?? [])
            sources=true
            await loadSources()
        }
    }

    @MainActor private func loadSources() async {
        guard !busy,let owner=session else {return};busy=true;sourcesFailed=false;sourcesDenied=false;defer {busy=false}
        let access=await host.photos.requestAccess();host.refreshAccess()
        guard owner==session,!Task.isCancelled else {return}
        if access.canRead { draft=selected }
        await refreshSourceList()
    }
    @MainActor private func saveNetwork(_ value: Bool) async {
        guard !busy, let owner = session else { return }
        busy = true
        failed = false
        defer { busy = false }
        do {
            try await host.remote.service.savePhotoBackupNetwork(wifiOnly: value, session: owner)
            guard owner == session, !Task.isCancelled else { return }
            wifi = value
        } catch {
            if owner == session { failed = true }
        }
    }
    @MainActor private func save(albums:Set<String>?=nil,chargingValue:Bool?=nil,automaticValue:Bool?=nil) async {
        guard !busy,let owner=session else{return};busy=true;failed=false;defer {busy=false}
        do {
            if let albums {
                guard await refreshSourceList(), owner==session, !Task.isCancelled else { return }
                guard !albums.isEmpty, albums.isSubset(of: readableIDs ?? []) else { return }
            }
            let value=try await host.remote.service.saveBackupConfiguration(root:path,albums:Array(albums ?? selected),automatic:automaticValue ?? (pendingAuto || configuration?.automatic == true),chargingOnly:chargingValue ?? charging)
            guard owner==session,!Task.isCancelled else{return}
            let shouldStart = pendingStart && albums != nil
            apply(value);pendingStart=false;pendingAuto=false;sources=false;ProductBackupBackground.shared.schedule()
            if shouldStart {try await host.remote.service.startBackup()}
        } catch {if owner==session {failed=true}}
    }
    @MainActor private func selectTag(_ value:String) async {
        guard !busy,let owner=session else{return};busy=true;failed=false;defer {busy=false}
        do {let result=try await host.remote.service.selectBackupTag(value);guard owner==session,!Task.isCancelled else{return};apply(result);tags=false}
        catch {if owner==session {failed=true}}
    }
}

private struct ProductRegistration:View {
    @State private var showingTrialInfo = false
    @ObservedObject var model:RemoteTestModel
    let network:(@escaping ()->Void)->Void
    @State private var visible = false
    @State private var confirmationVisible = false
    var body:some View {
        ScrollView {
            VStack(alignment:.leading,spacing:16) {
                VStack(alignment:.leading,spacing:8) { Text(model.serverName).font(.headline); Text("product.first_admin_note").font(.subheadline).foregroundStyle(.secondary) }.padding(16).frame(maxWidth:.infinity,alignment:.leading).background(Color(UIColor.secondarySystemBackground),in:RoundedRectangle(cornerRadius:12))
                Group {
                    ProductFormField("remote.user") { TextField("product.user_hint",text:$model.userName) }
                    ProductFormField("remote.password") { HStack { Group { if visible { TextField("product.password_hint",text:$model.password) } else { SecureField("product.password_hint",text:$model.password) } }; Button(visible ? "product.hide" : "product.show") { visible.toggle() }.accessibilityLabel(Text(visible ? "product.hide" : "product.show") + Text(" ") + Text("remote.password")) } }
                    ProductFormField("ios.confirm_password") { HStack { Group { if confirmationVisible { TextField("ios.confirm_password",text:$model.confirmation) } else { SecureField("ios.confirm_password",text:$model.confirmation) } }; Button(confirmationVisible ? "product.hide" : "product.show") { confirmationVisible.toggle() }.accessibilityLabel(Text(confirmationVisible ? "product.hide" : "product.show") + Text(" ") + Text("ios.confirm_password")) } }
                }.disabled(model.busy || model.registrationNeedsRefresh)
                if !model.confirmation.isEmpty && model.password != model.confirmation { Text("error.password_confirmation_mismatch").font(.caption).foregroundStyle(.red) }
                if let error = model.connectionError { Text(LocalizedStringKey(error)).font(.caption).foregroundStyle(.red) }
                Button(model.registrationNeedsRefresh ? "app.refresh" : "product.register_continue") {
                    network { model.register() }
                }.buttonStyle(ProductPrimaryStyle())
                    .disabled(model.busy || (!model.registrationNeedsRefresh && (model.userName.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty || model.password.isEmpty || model.password != model.confirmation)))
                if model.busy { ProgressView().frame(maxWidth:.infinity) }
            }.padding(20).frame(maxWidth:560).frame(maxWidth:.infinity).textInputAutocapitalization(.never).autocorrectionDisabled()
        }.toolbar(.hidden,for:.tabBar)
        .toolbar {
            if ProductPalette.isFlashNAS && model.trialOnPersonalSpace {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { showingTrialInfo = true } label: {
                        Image(systemName: "info.circle")
                    }.accessibilityLabel(Text("product.trial_info"))
                }
            }
        }
        .alert("product.trial_info", isPresented: $showingTrialInfo) {
            Button("action.close", role: .cancel) {}
        } message: {
            Text(verbatim: productTrialHint(model.trialDays))
        }
        .onChange(of: model.selected) { _ in showingTrialInfo = false }
        .onChange(of: model.trialOnPersonalSpace) { if !$0 { showingTrialInfo = false } }
        .onDisappear { showingTrialInfo = false; visible = false; confirmationVisible = false }
    }
}
private struct ProductFormField<Content:View>:View {
    let title:String; let content:()->Content
    init(_ title:String,@ViewBuilder content:@escaping ()->Content) { self.title = title; self.content = content }
    var body:some View { VStack(alignment:.leading,spacing:7) { Text(LocalizedStringKey(title)).font(.subheadline); content().font(.subheadline).padding(12).frame(minHeight:46).background(Color(UIColor.secondarySystemBackground),in:RoundedRectangle(cornerRadius:9)) } }
}
private struct ProductPersonalSetup:View {
    @ObservedObject var model:RemoteTestModel
    @State private var picker = false
    var body:some View {
        ScrollView {
            VStack(alignment:.leading,spacing:18) {
                if !model.needsPasswordChange && model.accountRole == .admin {
                    Text("ios.setup_title").font(.title2.weight(.semibold)).padding(.top,10)
                    Text("product.setup_intro").font(.subheadline).foregroundStyle(.secondary)
                }
                HStack(spacing:12) { Image(systemName:"desktopcomputer").font(.title2); VStack(alignment:.leading,spacing:5) { Text(model.serverName).font(.subheadline.weight(.semibold)); Text(model.account?.userName ?? "").font(.caption).foregroundStyle(.secondary) } }.frame(maxWidth:.infinity,alignment:.leading).padding(16).background(Color(UIColor.secondarySystemBackground),in:RoundedRectangle(cornerRadius:12))
                if model.needsPasswordChange {
                    ProductFormField("remote.password") { SecureField("remote.password",text:$model.password) }
                    ProductFormField("ios.new_password") { SecureField("ios.new_password",text:$model.replacementPassword) }
                    Button("ios.change_password",action:model.changePassword).buttonStyle(ProductPrimaryStyle()).disabled(model.busy || model.password.isEmpty || model.replacementPassword.isEmpty)
                } else if model.accountRole == .member {
                    Text("product.space_waiting").font(.headline)
                    Button("app.refresh", action:model.refreshAssignedSpace)
                        .buttonStyle(ProductPrimaryStyle()).disabled(model.busy)
                } else if model.accountRole == nil {
                    if model.accountRoleFailed {
                        Button("product.retry") { Task { try? await model.loadAccountRole(refresh:true) } }
                    } else if !model.busy { ProgressView().frame(maxWidth:.infinity) }
                } else {
                    setupFields.disabled(model.busy || model.personalSetupFieldsLocked)
                    Button(model.personalSetupNeedsRefresh ? LocalizedStringKey("app.refresh") :
                            (model.personalSetupTargetLocked ? LocalizedStringKey("product.retry") : LocalizedStringKey("ios.finish_setup")),
                           action:model.initialize)
                        .buttonStyle(ProductPrimaryStyle())
                        .disabled(model.busy || model.personalFolder.destination == nil)
                }
                if model.busy { ProgressView().frame(maxWidth:.infinity) }
                if model.status.hasPrefix("error.") && !(model.authenticationRequired && model.status == "error.authentication_required") { Text(LocalizedStringKey(model.status)).font(.caption).foregroundStyle(.red) }
            }.padding(20).frame(maxWidth:560).frame(maxWidth:.infinity).textInputAutocapitalization(.never).autocorrectionDisabled()
        }.navigationTitle(model.needsPasswordChange ? LocalizedStringKey("ios.change_password") : LocalizedStringKey("product.personal_space")).navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement:.topBarTrailing) { Button("remote.logout",action:model.signOut).font(.subheadline).foregroundStyle(.secondary) } }
            .task(id:model.account?.generation) {
                guard !model.needsPasswordChange, model.accountRole == nil else {return}
                _ = try? await model.loadAccountRole()
            }
            .onChange(of:model.account?.generation) { _ in closePicker() }
            .onChange(of:model.accountRole) { role in if role != .admin { closePicker() } }
            .onChange(of:model.personalFolder.mode) { _ in closePicker() }
            .onDisappear { closePicker() }
            .sheet(isPresented:Binding(get:{ picker }, set:{ if !$0 { closePicker() } })) { folderBrowser }
    }
    private func closePicker() {
        guard picker else { return }
        picker = false
        model.closeHostBrowser()
    }

    private var modePicker: some View {
        Picker("product.location", selection:$model.personalFolder.mode) {
            Text("product.new_folder").tag(ProductPersonalFolder.Mode.create)
            Text("product.use_existing_folder").tag(ProductPersonalFolder.Mode.existing)
        }
    }

    @ViewBuilder private var setupFields: some View {
        ProductFormField("ios.nickname") { TextField("product.nickname_hint",text:$model.nickname) }
        VStack(alignment:.leading,spacing:7) {
            Text("product.location").font(.subheadline)
            ViewThatFits(in:.horizontal) {
                modePicker.pickerStyle(.segmented).fixedSize(horizontal:true, vertical:false)
                modePicker.pickerStyle(.menu).labelsHidden()
            }.frame(maxWidth:.infinity, minHeight:44)
        }
        Button {
            model.browseHost(model.personalFolder.selectedPath)
            picker = true
        } label: {
            HStack(spacing:12) {
                Image(systemName:"folder")
                VStack(alignment:.leading,spacing:5) {
                    Text("ios.choose_parent")
                    if let path = model.personalFolder.selectedPath {
                        Text(verbatim: RemoteClientService.displayNativePath(path))
                            .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal:false,vertical:true)
                    }
                }
                Spacer()
                Image(systemName:"chevron.right")
            }
            .font(.subheadline).foregroundStyle(.primary).multilineTextAlignment(.leading)
            .padding(14).frame(maxWidth:.infinity,alignment:.leading)
            .background(RoundedRectangle(cornerRadius:10).stroke(Color.secondary.opacity(0.25)))
        }
        if model.personalFolder.mode == .existing {
            Text("product.existing_folder_index").font(.caption).foregroundStyle(.secondary)
        } else {
            Text("product.location_note").font(.caption).foregroundStyle(.secondary)
            ProductFormField("ios.directory_name") { TextField("ios.directory_name",text:$model.personalFolder.name) }
            if let path = model.personalFolder.selectedPath {
                VStack(alignment:.leading,spacing:8) {
                    Text(verbatim:RemoteClientService.displayNativePath(path)).font(.caption).foregroundStyle(.secondary)
                    Label(model.personalFolder.name,systemImage:"folder").font(.subheadline).padding(.leading,12)
                }.padding(14).frame(maxWidth:.infinity,alignment:.leading)
                    .background(Color(UIColor.secondarySystemBackground),in:RoundedRectangle(cornerRadius:10))
            }
            Text("product.default_folders").font(.caption).foregroundStyle(.secondary)
        }
    }

    private var folderBrowser: some View {
        NavigationStack {
            List {
                if let current = model.hostPath {
                    Text(verbatim:RemoteClientService.displayNativePath(current)).font(.caption)
                    Button("remote.parent") { model.browseHost(model.hostParent) }
                    Button("ios.select_current") {
                        if model.selectCurrentHostFolder() { closePicker() }
                    }
                }
                ForEach(model.hostDirectories,id:\.path) { entry in
                    Button { model.browseHost(entry.path) } label: { Label(entry.name,systemImage:"folder") }
                }
                if model.busy {
                    ProgressView()
                } else if let error = model.hostBrowseError {
                    Text(LocalizedStringKey(error)).foregroundStyle(.red)
                    Button("product.retry", action: model.retryHostBrowse)
                } else if let next = model.hostNext {
                    ProgressView().task(id:next) {
                        if !Task.isCancelled && picker && model.hostNext == next {
                            model.browseHost(model.hostPath,next:true)
                        }
                    }
                }
            }.disabled(model.busy)
            .navigationTitle("ios.choose_parent").navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("action.close") { closePicker() } }
        }
    }
}

private struct ProductComputerTarget: Identifiable {
    let id = UUID()
    let deviceID: String
    let name: String
    let account: ClientAccount?
}

private func accountTitle(_ name: String, _ number: String?, spoken: Bool = false) -> String {
    guard let number else { return name }
    let format = ProductStrings.text(spoken ? "mobile_numbered_account" : "mobile_account_with_number")
    return String(format:format, locale:ProductStrings.locale, arguments:spoken ? [number, name] : [name, number])
}

private struct ProductAccountValue: View {
    let name: String
    let number: String?
    let current: Bool
    let multiple: Bool
    var body: some View {
        HStack(alignment:.firstTextBaseline, spacing:16) {
            Text("remote.user")
            Spacer(minLength:0)
            HStack(spacing:4) {
                if current && multiple { Image(systemName:"checkmark").foregroundStyle(ProductPalette.accent) }
                Text(verbatim:accountTitle(name, number)).multilineTextAlignment(.trailing)
                    .foregroundStyle(.secondary).fixedSize(horizontal:false,vertical:true)
            }.accessibilityElement(children:.ignore)
                .accessibilityLabel(Text(verbatim:accountTitle(name, number, spoken:true) +
                    (current ? ", " + ProductStrings.text("mobile_current_label") : "")))
        }
    }
}

private struct ProductLocalRemoval: View {
    @ObservedObject var model: RemoteTestModel
    let target: ProductComputerTarget
    let userID: String?
    @State private var review: IosRemovalReview?
    @State private var failure: String?
    @State private var working = false
    @State private var picking = false
    @Environment(\.dismiss) private var dismiss
    private var titleKey: String { userID == nil ? "mobile_forget_device" : "mobile_remove_local_account" }
    private func message(_ problem:String) -> String {
        switch problem {
        case "CHANGED": return "mobile_removal_changed"
        case "READ_FAILED": return "mobile_removal_unreadable"
        case "SYNC_DISCONNECT": return "mobile_removal_sync_retry"
        case "SHARED_OWNER": return "mobile_removal_unreadable"
        case "UNCOMMITTED_FILES": return "mobile_removal_private"
        case "SOURCE_UNAVAILABLE": return "mobile_removal_source"
        default: return "mobile_removal_incomplete"
        }
    }
    private func check() async {
        guard !working else { return }
        working = true; failure = nil; review = nil
        defer { working = false }
        do {
            review = try await model.service.prepareRemoval(deviceID:target.deviceID, userID:userID)
        } catch { failure = "mobile_removal_unreadable" }
    }
    private func save(_ snapshot:IosRemovalReview, to directory:URL) async {
        guard !working, review === snapshot else { return }
        working = true
        defer { working = false }
        do {
            review = try await model.service.saveRemovalFiles(snapshot, directory:directory)
            failure = nil
        } catch { failure = "mobile_removal_save_failed" }
    }
    private func confirm(_ snapshot:IosRemovalReview, stopPending:Bool) async {
        guard !working, review === snapshot else { return }
        working = true
        defer { working = false }
        let before = model.removalCompleted
        do {
            if let problem = try await model.removeReviewed(snapshot, stopPending:stopPending) {
                let key = message(problem)
                if before != model.removalCompleted { model.removalFailure = ProductStrings.text(key) }
                else { review = nil; failure = key }
            }
        } catch { review = nil; failure = "mobile_removal_changed" }
    }
    @ViewBuilder private func member(_ row:IosRemovalMember, multiple:Bool) -> some View {
        let counts = row.counts
        let current = model.account.map { $0.deviceID == target.deviceID && $0.userID == row.userId && model.isCurrent($0) } == true
        Section {
            ProductAccountValue(name:row.name, number:row.number, current:current, multiple:multiple)
            if row.disconnectsSync { Text(ProductStrings.text("mobile_removal_shared")) }
            if counts.pendingTasks > 0 {
                Text(String(format:ProductStrings.text("mobile_removal_tasks"), counts.uploads, counts.backups, counts.albums))
            }
            if counts.remainingFiles > 0 {
                Text(String(format:ProductStrings.text("mobile_removal_files"), counts.staged, counts.sync, counts.offline))
            }
            if counts.saved > 0 {
                Text(String(format:ProductStrings.text("mobile_removal_saved"), counts.saved))
            }
            if let problem = row.problem { Text(ProductStrings.text(message(problem))).foregroundStyle(.red) }
        }
    }
    var body: some View {
        List {
            Section {
                ProductRightValueRow(title:"product.name",value:target.name)
                ProductRightValueRow(title:"product.device_id",value:target.deviceID)
            } footer: { Text(ProductStrings.text(titleKey + "_note")) }
            if let review {
                ForEach(review.members, id:\.userId) { member($0, multiple:review.members.count > 1) }
                if review.canSave {
                    Section {
                        Text(ProductStrings.text("mobile_removal_private"))
                        Button { picking = true } label: { Text(ProductStrings.text("mobile_removal_save")) }
                    }
                }
                if review.needsTaskConsent { Text(ProductStrings.text("mobile_removal_stop_note")) }
                if review.canRemove {
                    Section {
                        if review.needsTaskConsent {
                            Button(role:.destructive) { Task { await confirm(review, stopPending:true) } } label: {
                                Text(ProductStrings.text(review.wholeDevice ? "mobile_removal_stop_device" : "mobile_removal_stop_account"))
                            }
                        } else {
                            Button(role:.destructive) { Task { await confirm(review, stopPending:false) } } label: {
                                Text(ProductStrings.text(titleKey))
                            }
                        }
                    }.disabled(model.busy || model.removingLocalData)
                }
            }
            if working { ProgressView() }
            if let failure { Text(ProductStrings.text(failure)).foregroundStyle(.red) }
            if failure != nil || review?.canRemove == false {
                Button { Task { await check() } } label: { Text(ProductStrings.text("mobile_removal_check_again")) }
            }
        }.disabled(working).navigationTitle(Text(ProductStrings.text(titleKey)))
            .navigationBarTitleDisplayMode(.inline).navigationBarBackButtonHidden(true)
            .toolbar { ToolbarItem(placement:.cancellationAction) {
                Button("action.cancel") { dismiss() }.disabled(working)
            }}
            .interactiveDismissDisabled(working)
            .fileImporter(isPresented:$picking, allowedContentTypes:[.folder]) { result in
                guard let review else { return }
                switch result {
                case .success(let directory): Task { await save(review, to:directory) }
                case .failure(let error):
                    if (error as? CocoaError)?.code != .userCancelled { failure = "mobile_removal_save_failed" }
                }
            }.task { if review == nil { await check() } }
    }
}

private struct ProductRightValueRow: View {
    let title: LocalizedStringKey
    let value: String
    var body: some View {
        HStack(alignment:.top,spacing:16) {
            Text(title).fixedSize(horizontal:true,vertical:false)
            Text(value).multilineTextAlignment(.trailing).fixedSize(horizontal:false,vertical:true)
                .frame(maxWidth:.infinity,alignment:.trailing).foregroundStyle(.secondary).textSelection(.enabled)
        }.frame(maxWidth:.infinity,alignment:.leading)
    }
}

/// The platform observer supplies the local interface independently of the server route.
private extension ServiceCandidate {
    var connectionLabel: String {
        if !tailcat {
            return ProductStrings.text(relayed ? "product.relay_connection" : "product.direct_connection", comment: "")
        }
        let label: String
        switch tailcatPath {
        case .directIpv4: label = ProductStrings.text("product.direct_connection", comment: "") + " (IPv4)"
        case .directIpv6: label = ProductStrings.text("product.direct_connection", comment: "") + " (IPv6)"
        case .relay: label = ProductStrings.text("product.relay_connection", comment: "")
        default: label = ProductStrings.text("product.path_pending", comment: "")
        }
        return "Tailcat · " + label
    }

    var connectionSymbol: String {
        if !tailcat { return relayed ? "arrow.triangle.branch" : "bolt.fill" }
        switch tailcatPath {
        case .directIpv4, .directIpv6: return "bolt.fill"
        case .relay: return "arrow.triangle.branch"
        default: return "link"
        }
    }
}

private struct ProductConnectionSummary: View {
    @ObservedObject var discovery: DiscoveryService
    let offline: Bool
    let route: ServiceCandidate?
    private var routeLabel: String {
        if !offline, let route { return route.connectionLabel }
        return ProductStrings.text("product.connection_unavailable", comment: "")
    }
    var compact = false
    private var interface: String {
        switch discovery.network {
        case "network.wifi": "wifi"
        case "network.cellular": "cellular"
        case "network.wired": "wired"
        case "network.offline": "offline"
        case "network.available": "available"
        default: "unknown"
        }
    }
    var body: some View {
        if compact {
            LabeledContent("product.connection_status") {
                Text(ProductStrings.text("product.network." + interface,comment:"") + " · " + routeLabel)
            }
        } else {
            LabeledContent("product.network_interface") { Text(LocalizedStringKey("product.network." + interface)) }
            if interface == "wifi" {
                LabeledContent("product.network_name") {
                    if let name=discovery.wifiName {Text(name).multilineTextAlignment(.trailing)}
                    else {Text(LocalizedStringKey(discovery.wifiNameStatus == "permission" || discovery.wifiNameStatus == "denied" ? "product.wifi_permission" : discovery.wifiNameStatus == "disabled" ? "product.wifi_location_off" : "product.system_not_provided"))}
                }
                if discovery.wifiNameStatus == "permission" {Button("product.wifi_read") {discovery.refreshWifiName(request:true)}}
                else if discovery.wifiNameStatus == "denied" || discovery.wifiNameStatus == "disabled" {
                    Button("product.wifi_settings") {if let url=URL(string:UIApplication.openSettingsURLString) {UIApplication.shared.open(url)}}
                }
            }
            LabeledContent("product.connection_route") { Text(verbatim: routeLabel) }
        }
    }
}

// A saved row identifies an account, not the temporary session returned by a read.
private struct ProductAccountKey:Hashable {let deviceID:String;let userID:String}
private extension ClientAccount {
    var productAccountKey:ProductAccountKey {ProductAccountKey(deviceID:deviceID,userID:userID)}
}


private struct ProductAlbumInformation:View {
    let album:RemoteAlbum
    @ObservedObject var model:RemoteTestModel
    let close:()->Void
    @State private var location:RemoteFileLocation?
    @State private var loading=true
    @State private var failed=false
    @State private var retry=0
    var body:some View {
        NavigationStack {
            Form {
                LabeledContent("product.album_name",value:album.name)
                if !album.collectionNames.isEmpty {LabeledContent("library.collection_info",value:album.collectionNames)}
                LabeledContent("product.album_content",value:album.count >= 0 ? String.localizedStringWithFormat(ProductStrings.text("product.item_count", tableName: "ItemCounts", comment: ""), album.count) : "—")
                LabeledContent("product.album_upload_location") {
                    if loading {ProgressView()}
                    else if failed {Button("action.retry") {retry+=1}}
                    else {Text(location?.displayLabel ?? "—").multilineTextAlignment(.trailing).textSelection(.enabled)}
                }
            }.navigationTitle("product.album_info").navigationBarTitleDisplayMode(.inline)
                .toolbar {ToolbarItem(placement:.confirmationAction) {Button("action.done",action:close)}}
        }.task(id:"\(album.id)|\(model.account?.generation.uuidString ?? "")|\(retry)") {
            location=nil;loading=true;failed=false
            guard let session=model.account?.generation else {loading=false;return}
            do {
                let catalog=try await model.service.loadSpaceCatalog(session:session)
                try Task.checkCancellation()
                guard model.account?.generation==session else {return}
                location=catalog.albumUploadLocation(path:album.uploadDirectory);loading=false
            } catch {
                guard !Task.isCancelled,model.account?.generation==session else {return}
                loading=false;failed=true
            }
        }
    }
}


/// Native presentation only; shared controller owns both independent reporting paths.
private struct FeedbackSendLabel: View {
    let stage: FeedbackStage?
    @Binding var attempt: FeedbackFlight?

    private var message: LocalizedStringKey {
        if stage == .collecting { return "product.feedback_collecting" }
        if stage == .uploading { return "product.feedback_uploading" }
        if stage == .waitingForNas { return "product.feedback_waiting_nas" }
        return "product.feedback_transmitting"
    }

    var body: some View {
        VStack(spacing:2) {
            DelayedWaitMark(scene:.feedback,feedback:$attempt)
            Text(message).font(.footnote.weight(.semibold)).multilineTextAlignment(.center)
        }
        .frame(maxWidth:.infinity,minHeight:68)
        .accessibilityElement(children:.combine).accessibilityAddTraits(.updatesFrequently)
    }
}

private extension ClientFeedbackDraft {
    // Kotlin's description is exported with a suffix to avoid NSObject.description.
    var messageText: String { description_ }
}

private extension ClientFeedbackState {
    var visiblePending: [ClientFeedbackDraft] {
        pending.filter { item in
            if item.submissionId == draft?.submissionId && submitted { return false }
            return item.savedDelivery != .complete
        }
    }
}

private struct ProductFeedbackView: View {
    let service: RemoteClientService
    let session: UUID?
    let export: () -> Void
    @State private var controller: ClientFeedbackController?
    @State private var feedback: ClientFeedbackState?
    @State private var description = ""
    @FocusState private var editing:Bool
    @State private var appLogs = false
    @State private var serverLogs = false
    @State private var stage: FeedbackStage?
    @State private var attempt: FeedbackFlight?
    @Environment(\.scenePhase) private var phase
    @State private var statusFailed = false
    @State private var removal: ClientFeedbackDraft?
    @State private var changing = false
    @State private var removeFailed = false
    private var sending: Bool { attempt != nil }
    private var locked: Bool { sending || changing }
    @State private var failed = false
    @State private var job: Task<Void, Never>?
    private var offerNew: Bool { feedback?.offerNew == true }
    private var primaryTitle: LocalizedStringKey {
        if offerNew { return "product.feedback_new" }
        return feedback?.draft == nil ? "product.feedback_submit" : "product.retry"
    }
    var body: some View {
        Form {
            Section {
                if !offerNew {
                    if feedback?.draft != nil {
                        Text(description).textSelection(.enabled)
                    } else {
                        TextField("product.feedback_message", text: $description, axis:.vertical)
                            .lineLimit(3...6).focused($editing).disabled(locked)
                    }
                    Toggle("product.feedback_app_logs", isOn: $appLogs)
                        .disabled(locked || feedback?.draft != nil || feedback?.appUnavailable == true)
                    if feedback?.serverState == "available" || serverLogs {
                        Toggle("product.feedback_server_logs", isOn: $serverLogs).disabled(locked || feedback?.draft != nil)
                    } else {
                        Text(feedback?.serverState == "offline" ? "product.feedback_desktop" : "product.feedback_checking").foregroundStyle(.secondary)
                    }
                    Text("product.feedback_consent").font(.footnote).foregroundStyle(.secondary)
                }
                let rows = feedback?.visiblePending ?? []
                ForEach(Array(rows.enumerated()), id: \.element.submissionId) { index, pending in
                    if pending.savedDelivery == .nasPending {
                        Button { resume(pending) } label: {
                            (Text("product.feedback_status") + Text(verbatim:rows.count > 1 ? " · \(index + 1)" : ""))
                                .frame(maxWidth:.infinity,minHeight:44,alignment:.leading)
                        }.disabled(locked)
                    } else {
                        draftRow(pending)
                    }
                }
            }
            Button(action: export) { Label("product.export_logs", systemImage:"square.and.arrow.up") }.disabled(locked)
            ProductBrandSupportView()
        }
        .alert("product.feedback_remove_title", isPresented: Binding(
            get: { removal != nil }, set: { if !$0 { removal = nil } }
        ), presenting: removal) { pending in
            Button("product.feedback_remove", role: .destructive) { discard(pending) }
            Button("product.cancel", role: .cancel) {}
        } message: { pending in
            Text(verbatim:String(pending.messageText.prefix(60)) + "\n\n") + Text("product.feedback_remove_note")
        }
        .scrollDismissesKeyboard(.interactively)
        .safeAreaInset(edge:.bottom,spacing:0) {
            VStack(spacing:0) {
                Divider()
                if sending {FeedbackSendLabel(stage:stage,attempt:$attempt).id(attempt?.id)}
                else {
                    if hasReceipt && !editing {
                        ViewThatFits(in: .vertical) {
                            receipt
                            ScrollView { receipt }
                        }.frame(maxHeight:104).fixedSize(horizontal:false,vertical:true)
                    }
                    Button(primaryTitle) { if offerNew { startNew() } else { submit() } }
                        .buttonStyle(ProductPrimaryStyle())
                        .disabled(locked || controller == nil || (!offerNew && (
                            description.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty ||
                            (feedback?.appUnavailable == true && !serverLogs))))
                        .frame(minHeight:68)
                }
            }.padding(.horizontal,16).background(.bar)
        }
        .task(id: session) {
            job?.cancel(); attempt = nil; stage = nil
            controller = nil; feedback = nil; failed = false; removal = nil; changing = false; removeFailed = false
            do {
                let owner = try await service.openFeedback()
                let result = try await owner.prepare()
                try Task.checkCancellation()
                controller = owner; feedback = result
            } catch is CancellationError { }
            catch { failed = true }
        }
        .task(id:ReceiptWatch(id:feedback?.draft?.submissionId, state:feedback?.nasState,
                              session:session, active:phase == .active && !locked && feedback?.canPollNas == true)) {
            statusFailed = false
            guard phase == .active, !locked, feedback?.canPollNas == true, let owner = controller,
                  let id = feedback?.draft?.submissionId else { return }
            while feedback?.canPollNas == true {
                do {
                    try await Task.sleep(for:.seconds(3))
                    guard !Task.isCancelled, !locked, controller === owner, feedback?.draft?.submissionId == id,
                          feedback?.canPollNas == true else {return}
                    let result = try await owner.refreshServerStatus()
                    guard !Task.isCancelled, controller === owner, feedback?.draft?.submissionId == id,
                          result.draft?.submissionId == id else {return}
                    applyReceipt(result)
                    statusFailed = false
                } catch {
                    guard !Task.isCancelled, controller === owner else {return}
                    statusFailed = true
                }
            }
        }
        .onDisappear { attempt = nil; stage = nil; job?.cancel() }
    }
    private var hasReceipt: Bool {
        feedback?.retired == true || removeFailed || failed || statusFailed || ["failed","materialMissing","sent"].contains(feedback?.appState ?? "") ||
            (feedback?.nasState ?? "none") != "none"
    }

    private var receipt: some View {
        VStack(alignment:.leading,spacing:4) {
            if removeFailed { Text("product.feedback_remove_failed").foregroundStyle(.red) }
            if feedback?.appUnavailable == true { Text("product.feedback_unavailable") }
            else if failed || feedback?.appState == "failed" { Text("product.feedback_failed") }
            if feedback?.retired == true { Text("product.feedback_retired") }
            else if feedback?.appState == "sent" {
                Text("product.feedback_sent")
                Text(feedback?.feedbackId ?? "").font(.caption).textSelection(.enabled)
            }
            if statusFailed && feedback?.nasState != "uncertain" {
                Text("product.feedback_status_unavailable").foregroundStyle(.secondary)
            }
            if feedback?.retired != true && feedback?.nasState == "attachmentDeleted" {
                Text("product.feedback_attachment_removed")
            } else if feedback?.retired != true, let status = feedback?.nasState, status != "none" {
                switch status {
                case "ready": Text("product.feedback_nas_ready")
                case "queued", "pending": Text("product.feedback_nas_queued")
                case "desktopRequired": Text("product.feedback_desktop")
                case "uncertain", "expired", "cancelRequested", "cancelled": Text("product.feedback_status_unavailable")
                default: Text("product.feedback_nas_failed")
                }
            }
        }
        .font(.footnote).frame(maxWidth:.infinity,alignment:.leading)
        .padding(.top,6)
        .accessibilityElement(children:.contain)
    }

    private func draftRow(_ pending: ClientFeedbackDraft) -> some View {
        HStack(spacing: 12) {
            if pending.submissionId != feedback?.draft?.submissionId {
                Button { resume(pending) } label: {
                    (Text(pending.statusOnly ? "product.feedback_status" : "product.feedback_resume") + Text(verbatim:" · " + pending.messageText))
                        .lineLimit(2).frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                }
            } else if offerNew {
                Text(verbatim:pending.messageText).lineLimit(2)
            } else {
                Button("product.feedback_new", action: startNew).frame(minHeight: 44)
            }
            Spacer(minLength: 0)
            Button(role: .destructive) { editing = false; removal = pending } label: {
                Text("product.feedback_remove").frame(minWidth: 44, minHeight: 44)
            }.fixedSize(horizontal: true, vertical: false)
        }.buttonStyle(.borderless).disabled(locked)
    }

    private func applyReceipt(_ result: ClientFeedbackState) {
        feedback = result
        failed = false
        if result.submitted {
            description = ""; appLogs = false; serverLogs = false
            editing = false
        } else if let draft = result.draft {
            // A status query can turn a queued NAS request into a retryable failure.
            description = draft.messageText
            appLogs = draft.includeAppLogs
            serverLogs = draft.includeServer
        }
    }

    private func resume(_ pending: ClientFeedbackDraft) {
        guard !locked, let owner = controller else { return }
        changing = true; removeFailed = false
        job = Task { @MainActor in
            defer { if controller === owner { changing = false } }
            do {
                let result = try await owner.resume(id: pending.submissionId)
                try Task.checkCancellation()
                guard controller === owner else { return }
                applyReceipt(result)
            } catch is CancellationError { }
            catch { if controller === owner { failed = true } }
        }
    }

    private func discard(_ pending: ClientFeedbackDraft) {
        guard !locked, let owner = controller else { return }
        let current = feedback?.draft?.submissionId == pending.submissionId
        changing = true; removeFailed = false
        job = Task { @MainActor in
            defer { if controller === owner { changing = false } }
            do {
                let result = try await owner.discard(id: pending.submissionId)
                try Task.checkCancellation()
                guard controller === owner else { return }
                feedback = result
                if current {
                    description = ""; appLogs = false; serverLogs = false
                    failed = false; statusFailed = false
                }
            } catch is CancellationError { }
            catch { if controller === owner { removeFailed = true } }
        }
    }

    private func startNew() {
        guard !locked, let owner = controller else { return }
        changing = true; removeFailed = false
        job = Task { @MainActor in
            defer { if controller === owner { changing = false } }
            do {
                let result = try await owner.doNewSubmission()
                try Task.checkCancellation()
                guard controller === owner else { return }
                feedback = result; description = ""; appLogs = false; serverLogs = false; failed = false
                editing = true
            } catch is CancellationError { }
            catch { if controller === owner { failed = true } }
        }
    }

    private func submit() {
        guard !locked, let owner = controller else { return }
        editing=false
        let flight = FeedbackFlight()
        let id = flight.id
        attempt = flight; stage = .sending; failed = false
        job = Task { @MainActor in
            defer { if attempt?.id == id { attempt = nil; stage = nil } }
            do {
                let result = try await owner.submitWithProgress(description: description, includeAppLogs: appLogs, includeServer: serverLogs) { next in
                    Task { @MainActor in
                        guard attempt?.id == id, controller === owner else { return }
                        stage = next
                    }
                }
                try Task.checkCancellation()
                guard attempt?.id == id, controller === owner else { return }
                applyReceipt(result)
            } catch is CancellationError { }
            catch { if attempt?.id == id, controller === owner { failed = true } }
        }
    }
    private struct ReceiptWatch: Equatable {
        let id:String?
        let state:String?
        let session:UUID?
        let active:Bool
    }
}

private var brandSupportTitle: String? {
    BrandSupport.shared.content(language: ProductDates.locale.identifier)?.labels["title"]
}
private struct ProductBrandSupportView: View {
    var body: some View {
        if let content = BrandSupport.shared.content(language: ProductDates.locale.identifier) {
            ForEach(content.channels, id: \.id) { channel in
                Section {
                    if channel.type == "email", channel.qrBase64 == nil {
                        ProductSupportEmail(channel: channel, labels: content.labels)
                    } else {
                        ProductSupportContactView(channel: channel, labels: content.labels)
                    }
                }
            }
        }
    }
}

private struct ProductSupportEmail: View {
    let channel: BrandSupportContact
    let labels: [String: String]
    @State private var copied = false
    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                Text(channel.title).font(.caption).foregroundStyle(.secondary)
                Text(channel.account).textSelection(.enabled)
                if copied { Text(labels["copied"] ?? "").font(.caption) }
            }
            Spacer(minLength: 4)
            Button {
                UIPasteboard.general.string = channel.account
                copied = true
                UIAccessibility.post(notification: .announcement, argument: labels["copied"])
            } label: {
                Image(systemName: "doc.on.doc").frame(width: 44, height: 44)
            }.buttonStyle(.borderless).accessibilityLabel(labels["copyEmail"] ?? channel.title)
        }
    }
}

private struct ProductSupportContactView: View {
    let channel: BrandSupportContact
    let labels: [String: String]
    @State private var expanded = false
    @State private var saving = false
    @State private var message = ""
    private var bytes: Data? { channel.qrBase64.flatMap { Data(base64Encoded: $0) } }
    var body: some View {
        DisclosureGroup(channel.title, isExpanded: $expanded) {
            if let bytes, let image = UIImage(data: bytes) {
                Image(uiImage: image).resizable().interpolation(.none).scaledToFit()
                    .frame(maxWidth: 200, maxHeight: 200).accessibilityLabel(channel.qrLabel ?? "")
                Text(channel.qrLabel ?? "").font(.caption)
            }
            Text(channel.account).textSelection(.enabled)
            Text(channel.instructions)
            Button(labels[channel.type == "email" ? "copyEmail" : "copyName"] ?? "") {
                UIPasteboard.general.string = channel.account
                message = labels["copied"] ?? ""
            }.buttonStyle(.bordered)
            if bytes != nil {
                Text(labels["mobileHint"] ?? "").font(.caption)
                Button(labels["saveQr"] ?? "") {
                    guard let data = bytes else { return }
                    message = ""; saving = true
                    Task { @MainActor in
                        let permission = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
                        guard permission == .authorized || permission == .limited else {
                            message = labels["saveFailed"] ?? ""; saving = false; return
                        }
                        do {
                            try await PHPhotoLibrary.shared().performChanges {
                                PHAssetCreationRequest.forAsset().addResource(with: .photo, data: data, options: nil)
                            }
                            message = labels["saved"] ?? ""
                        } catch { message = labels["saveFailed"] ?? "" }
                        saving = false
                    }
                }.buttonStyle(.bordered).disabled(saving)
            }
            if !message.isEmpty { Text(message).font(.caption) }
        }
    }
}

/// File-backed Photo Picker import: never materialize the image/movie as Swift Data.
private struct ProductPickedMedia: Transferable {
    let file: URL
    func uploadName(for item:PhotosPickerItem) -> String {
        // The picker can grant one file without granting general Photos library access.
        let access = PHPhotoLibrary.authorizationStatus(for:.readWrite)
        if (access == .limited || access == .authorized), let id = item.itemIdentifier,
           let asset = PHAsset.fetchAssets(withLocalIdentifiers:[id],options:nil).firstObject {
            let type:PHAssetResourceType = asset.mediaType == .video ? .video : .photo
            if let resource = PHAssetResource.assetResources(for:asset).first(where:{$0.type == type}),
               !resource.originalFilename.isEmpty,
               (resource.originalFilename as NSString).pathExtension.caseInsensitiveCompare(file.pathExtension) == .orderedSame {
                return resource.originalFilename
            }
        }
        return file.lastPathComponent
    }
    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { received in try await copy(received.file) }
        FileRepresentation(importedContentType: .movie) { received in try await copy(received.file) }
    }
    private static func copy(_ source: URL) async throws -> ProductPickedMedia {
        try await Task.detached(priority: .utility) {
            let folder = FileManager.default.temporaryDirectory.appendingPathComponent("album-import-" + UUID().uuidString)
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            let file = folder.appendingPathComponent(source.lastPathComponent)
            do { try FileManager.default.copyItem(at: source, to: file); return ProductPickedMedia(file: file) }
            catch { try? FileManager.default.removeItem(at: folder); throw error }
        }.value
    }
}

private struct ProductAlbumUpload: View {
    let service: RemoteClientService
    let session: UUID
    let fixedAlbum: RemoteAlbum?
    @Environment(\.dismiss) private var dismiss
    @State private var albums: [RemoteAlbum] = []
    @State private var target: RemoteAlbum?
    @State private var page = 1
    @State private var more = true
    @State private var busy = false
    @State private var failed = false
    @State private var newName = ""
    @State private var createError: String?
    @State private var createUncertain = false
    @State private var photo: PhotosPickerItem?
    @State private var filePicker = false
    @State private var owner = UUID()
    var body: some View {
        NavigationStack {
            List {
                if let album = target {
                    Section {
                        LabeledContent("library.collection_albums", value: album.name)
                        PhotosPicker(selection: $photo, matching: .any(of: [.images, .videos]), preferredItemEncoding: .current) {
                            Label("product.upload_phone_media", systemImage: "photo")
                        }.disabled(busy)
                        Button { filePicker = true } label: { Label("product.upload_local_media", systemImage: "folder") }.disabled(busy)
                        if fixedAlbum == nil { Button("product.choose_album") { target = nil }.disabled(busy) }
                    }
                } else {
                    Section("product.choose_album") {
                        ForEach(albums) { album in Button(album.name) { target = album }.disabled(busy) }
                        if more { Button(failed ? "product.retry" : "product.load_more") { Task { await load() } }.disabled(busy) }
                    }
                    Section("product.new_album") {
                        TextField("product.name", text: $newName).disabled(busy)
                        Button("product.create") { Task { await create() } }
                            .disabled(busy || createUncertain || newName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        if let createError {Text(LocalizedStringKey(createError)).foregroundStyle(.red)}
                    }
                }
                if busy { ProgressView() }
                if failed { Text("product.operation_failed").foregroundStyle(.red) }
            }.navigationTitle("product.upload_media").navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("action.done") { dismiss() } } }
        }
        .task { target = fixedAlbum; if target == nil { await load() } }
        .task(id: photo) {
            guard let photo else { return }
            busy = true; failed = false
            let token = owner
            defer { busy = false }
            do {
                guard let imported = try await photo.loadTransferable(type: ProductPickedMedia.self) else { throw ClientFailure("invalid_media") }
                defer { try? FileManager.default.removeItem(at: imported.file.deletingLastPathComponent()) }
                try Task.checkCancellation()
                guard owner == token else { return }
                try await upload(imported.file, token: token)
            } catch is CancellationError {} catch { if owner == token { failed = true } }
            self.photo = nil
        }
        .fileImporter(isPresented: $filePicker, allowedContentTypes: [.image, .movie]) { result in
            guard case .success(let file) = result else { return }
            let token = owner
            Task {
                busy = true; failed = false
                defer { busy = false }
                do { try await upload(file, token: token) }
                catch is CancellationError {} catch { if owner == token { failed = true } }
            }
        }
        .onDisappear { owner = UUID() }
    }
    @MainActor private func upload(_ file: URL, token: UUID) async throws {
        guard owner == token, service.account?.generation == session, let target else { return }
        try await service.uploadAlbum(file: file, albumID: target.id, session: session)
        if owner == token { dismiss() }
    }
    @MainActor private func load() async {
        busy = true; failed = false
        let token = owner
        defer { busy = false }
        do {
            let result = try await service.albums(page: page)
            try Task.checkCancellation()
            guard owner == token, service.account?.generation == session else { return }
            albums += result.items; more = result.hasMore; page += 1
        } catch is CancellationError {} catch { if owner == token { failed = true } }
    }
    @MainActor private func create() async {
        guard !busy, !createUncertain else {return}
        busy = true; failed = false; createError = nil
        let token = owner
        defer { busy = false }
        do {
            let album = try await service.createAlbum(name: newName, expectedSession: session)
            guard owner == token else { return }
            target = album; albums.insert(album, at: 0); newName = ""
        } catch is CancellationError {} catch {
            if owner == token {
                let code = (error as? ClientFailure)?.code ?? ""
                createUncertain = code != "invalid_album_name" && !RemoteClientService.isDefiniteFileFailure(code)
                createError = code == "invalid_album_name" ? "product.album_name_invalid" : createUncertain ? "product.album_create_uncertain" : "product.album_create_failed"
            }
        }
    }
}

private enum ConnectionShareHeight: CustomPresentationDetent {
    static func height(in context: Context) -> CGFloat? {
        if context.dynamicTypeSize.isAccessibilitySize { return context.maxDetentValue }
        // Leave room for the first address without shifting the code as details open.
        let target: CGFloat = context.dynamicTypeSize > .large ? 660 : 610
        return min(context.maxDetentValue, target)
    }
}

private struct ProductConnectionShare: View {
    let service: RemoteClientService
    let session: UUID
    @Binding var detent: PresentationDetent
    @State private var previousDetent: PresentationDetent?
    @State private var request = 0
    @State private var result: NasShareResult?
    @State private var failed = false
    @State private var acceptedOld = false

    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                if let result {
                    let preview = result.preview
                    Text(preview.serverName).font(.title3.weight(.semibold))
                        .foregroundStyle(ProductPalette.ink).multilineTextAlignment(.center)
                    if result.stale {
                        let time = Date(timeIntervalSince1970: Double(preview.observedAt) / 1000)
                        Text(String(format: ProductStrings.text("product.share_stale", comment: ""), ProductDates.dateTime(time)))
                            .font(.subheadline).multilineTextAlignment(.center)
                        Button("product.retry", action: retry).frame(minHeight: 44)
                    }
                    if result.stale && !acceptedOld {
                        ProductShareAddresses(preview: preview)
                        Button("product.share_use_saved") { acceptedOld = true }.buttonStyle(ProductPrimaryStyle())
                    } else {
                        ProductSharePreview(preview: preview, service: service, session: session).id(request)
                    }
                } else if failed {
                    Image(systemName: "exclamationmark.circle").font(.largeTitle).foregroundStyle(ProductPalette.muted)
                    Text("product.share_missing").multilineTextAlignment(.center)
                    Button("product.retry", action: retry).buttonStyle(ProductPrimaryStyle())
                } else {
                    ProgressView().frame(height: 220)
                }
            }
            .frame(maxWidth: 360).padding(24).frame(maxWidth: .infinity)
        }
        .background(ProductPalette.page)
        .tint(ProductPalette.accent)
        .navigationTitle("product.share_connection").navigationBarTitleDisplayMode(.inline)
        .onAppear {
            guard previousDetent == nil else { return }
            previousDetent = detent
            if detent == .medium {
                detent = ProductPalette.isFlashNAS ? .custom(ConnectionShareHeight.self) : .large
            }
        }
        .onDisappear {
            if let previousDetent { detent = previousDetent }
        }
        .task(id: request) {
            do {
                guard service.account?.generation == session else { return }
                let fresh = try await service.prepareShare()
                try Task.checkCancellation()
                guard service.account?.generation == session else { return }
                result = fresh
            } catch { if !Task.isCancelled { failed = true } }
        }
    }

    private func retry() {
        result = nil
        failed = false
        acceptedOld = false
        request += 1
    }
}

private struct ProductShareAddresses: View {
    let preview: NasSharePreview
    @State private var expanded = false

    var body: some View {
        if !preview.addresses.isEmpty {
            DisclosureGroup(isExpanded: $expanded) {
                ForEach(preview.addresses, id: \.self) { url in
                    Text(verbatim: url).font(.footnote).foregroundStyle(ProductPalette.ink)
                        .frame(maxWidth: .infinity, alignment: .leading).padding(.bottom, 8)
                }
            } label: {
                HStack(spacing: 5) {
                    Text("product.connection_addresses")
                    Text(verbatim: "· \(preview.addresses.count)")
                    if preview.hasTailcat { Text(verbatim: "· Tailcat") }
                }.font(.subheadline.weight(.medium)).foregroundStyle(ProductPalette.accent).frame(minHeight: 44)
            }
            .padding(.horizontal, 14).background(ProductPalette.surface, in: RoundedRectangle(cornerRadius: 12))
        } else if preview.hasTailcat {
            Text(verbatim: "Tailcat").font(.subheadline.weight(.medium))
        }
    }
}

private struct ConnectionPNG: Identifiable {
    let id = UUID()
    let data: Data
    static let name = "FlashNAS-connection.png"
}

/// Present a PNG item, not a pasted link. No Photos access is involved.
private struct ConnectionShareSheet: UIViewControllerRepresentable {
    let item: ConnectionPNG
    let close: () -> Void
    func makeUIViewController(context: Context) -> UIViewController {
        let provider = NSItemProvider()
        provider.suggestedName = ConnectionPNG.name
        let data = item.data
        provider.registerDataRepresentation(forTypeIdentifier: UTType.png.identifier, visibility: .all) { done in
            done(data, nil)
            return nil
        }
        let config = UIActivityItemsConfiguration(itemProviders: [provider])
        let controller = UIActivityViewController(activityItemsConfiguration: config)
        controller.completionWithItemsHandler = { _, _, _, _ in DispatchQueue.main.async { close() } }
        if let popover = controller.popoverPresentationController {
            popover.sourceView = controller.view
            popover.sourceRect = CGRect(x: 1, y: 1, width: 1, height: 1)
            popover.permittedArrowDirections = []
        }
        return controller
    }
    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

private struct ProductSharePreview: View {
    let preview: NasSharePreview
    let service: RemoteClientService
    let session: UUID
    @State private var sharing: ConnectionPNG?
    @State private var exportTask: Task<Void, Never>?
    @State private var exportMessage: String?
    @State private var image: CGImage?
    @State private var ready = false
    @State private var copyFeedback: String?
    @State private var copyAttempt = 0

    var body: some View {
        VStack(spacing: 14) {
            if let image {
                Image(image, scale: 1, label: Text("product.share_qr")).interpolation(.none).resizable().scaledToFit()
                    .frame(maxWidth: 220)
                if let name = Bundle.main.object(forInfoDictionaryKey: "CFBundleDisplayName") as? String {
                    Text(String(format: ProductStrings.text("product.share_scan", comment: ""), name))
                        .font(.subheadline).foregroundStyle(ProductPalette.ink).multilineTextAlignment(.center)
                }
            } else if ready {
                Text("product.share_qr_long").multilineTextAlignment(.center)
            } else {
                ProgressView().frame(height: 220)
            }
            ProductShareAddresses(preview: preview)
            Text("product.share_private").font(.footnote).foregroundStyle(ProductPalette.muted)
                .multilineTextAlignment(.center)
            Button(action: copy) {
                HStack(spacing: 6) {
                    if copyFeedback == "product.share_copied" { Image(systemName: "checkmark") }
                    Text(LocalizedStringKey(copyFeedback ?? "product.share_copy"))
                }
            }
            .buttonStyle(ProductPrimaryStyle())
            if let image {
                HStack(spacing: 12) {
                    Button { export(image, save: true) } label: {
                        Text("product.share_save").frame(maxWidth: .infinity, minHeight: 48)
                    }.accessibilityLabel(Text("product.save_photo"))
                    Button { export(image, save: false) } label: {
                        Text("product.share").frame(maxWidth: .infinity, minHeight: 48)
                    }
                }
                .disabled(exportTask != nil || sharing != nil)
                if let exportMessage {
                    Text(LocalizedStringKey(exportMessage)).font(.subheadline).multilineTextAlignment(.center)
                }
            }
        }
        .sheet(item: $sharing) { item in
            if service.account?.generation == session {
                ConnectionShareSheet(item: item) { if sharing?.id == item.id { sharing = nil } }
            }
        }
        .onDisappear { exportTask?.cancel(); exportTask = nil }
        .task {
            guard !ready, service.account?.generation == session else { return }
            let rendered = await ConnectionCodeRenderer.shared.image(for: preview.linkForExport())
            guard !Task.isCancelled, service.account?.generation == session else { return }
            image = rendered
            ready = true
        }
        .task(id: copyAttempt) {
            guard copyAttempt > 0 else { return }
            do { try await Task.sleep(nanoseconds: 2_000_000_000) } catch { return }
            copyFeedback = nil
        }
    }

    private func export(_ image: CGImage, save: Bool) {
        guard exportTask == nil, sharing == nil, service.account?.generation == session else { return }
        exportMessage = nil
        exportTask = Task { @MainActor in
            defer { if !Task.isCancelled { exportTask = nil } }
            let bytes = await ConnectionCodeRenderer.shared.png(for: image)
            guard !Task.isCancelled, service.account?.generation == session else { return }
            guard let bytes else { report("product.export_failed"); return }
            guard save else { sharing = ConnectionPNG(data: bytes); return }
            let permission = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
            guard !Task.isCancelled, service.account?.generation == session else { return }
            guard permission == .authorized || permission == .limited else {
                report("product.photo_add_denied")
                return
            }
            do {
                try await PHPhotoLibrary.shared().performChanges {
                    let options = PHAssetResourceCreationOptions()
                    options.originalFilename = ConnectionPNG.name
                    PHAssetCreationRequest.forAsset().addResource(with: .photo, data: bytes, options: options)
                }
                report("product.photo_saved")
            } catch { report("product.export_failed") }
        }
    }
    private func report(_ key: String) {
        guard !Task.isCancelled, service.account?.generation == session else { return }
        exportMessage = key
        UIAccessibility.post(notification: .announcement, argument: ProductStrings.text(key, comment: ""))
    }
    private func copy() {
        guard service.account?.generation == session else { return }
        let board = UIPasteboard.general
        let previous = board.changeCount
        board.setItems([["public.utf8-plain-text": preview.linkForExport()]], options: [.localOnly: true])
        let key = board.changeCount != previous ? "product.share_copied" : "product.share_copy_failed"
        copyFeedback = key
        copyAttempt += 1
        UIAccessibility.post(notification: .announcement, argument: ProductStrings.text(key, comment: ""))
    }
}

private struct ProductP2pSection: View {
    let service: RemoteClientService
    let session: UUID
    @State private var state: P2pConnectionState?
    @State private var reading = 0
    @State private var updating = false
    @State private var confirmClear = false
    @State private var problem: String?

    private var statusKey: String {
        if updating { return state == .saved ? "product.loading" : "product.p2p_acquiring" }
        switch state {
        case .saved: return "product.p2p_saved"
        case .missing: return "product.p2p_missing"
        case .cleared: return "product.p2p_cleared"
        case .unavailable: return "product.p2p_unavailable"
        default: return "product.p2p_reading"
        }
    }

    var body: some View {
        Section {
            LabeledContent("product.p2p_information") {
                Text(LocalizedStringKey(statusKey)).multilineTextAlignment(.trailing)
            }
            if updating || state == nil {
                ProgressView().accessibilityLabel(Text(LocalizedStringKey(statusKey)))
            } else if state == .saved {
                Button("product.p2p_clear",role:.destructive) { confirmClear = true }
            } else if state == .unavailable {
                Button("product.retry") { state = nil; problem = nil; reading += 1 }
            } else {
                Button(LocalizedStringKey(state == .cleared ? "product.p2p_restore" : "product.p2p_authorize")) {
                    update(enabled: true)
                }
            }
            if let problem { Text(LocalizedStringKey(problem)).font(.footnote).foregroundStyle(.red) }
        }
        .task(id:reading) {
            await service.observeP2p(session:session) { next in
                if state != next { problem = nil }
                state = next
                if next != .saved { confirmClear = false }
            }
        }
        .alert("product.p2p_clear",isPresented:$confirmClear) {
            Button("product.p2p_clear",role:.destructive) { update(enabled:false) }
            Button("product.cancel",role:.cancel) {}
        } message: { Text("product.p2p_clear_hint") }
    }

    private func update(enabled:Bool) {
        guard service.account?.generation == session, !updating,
              enabled ? (state == .cleared || state == .missing) : state == .saved else { return }
        updating = true
        problem = nil
        Task {
            defer { updating = false }
            do {
                let result = try await service.setP2pAuthorization(enabled,expectedSession:session)
                guard service.account?.generation == session else { return }
                state = result
                if enabled && result != .saved { problem = "error.p2p_local_login_required" }
            } catch {
                guard service.account?.generation == session else { return }
                switch (error as? ClientFailure)?.code {
                case "p2p_local_login_required": problem = "error.p2p_local_login_required"
                case "permission_denied": problem = "error.permission_denied"
                case "authentication_required": problem = "error.authentication_required"
                case "network_failed", "network_changed": problem = "error.network_failed"
                default: problem = "error.operation_failed"
                }
            }
        }
    }
}

private struct ProductAddressRow: View {
    let address: String
    let service: RemoteClientService
    let session: UUID
    @Environment(\.openURL) private var openURL
    @State private var notice: String?
    @State private var attempt = 0

    var body: some View {
        VStack(alignment:.leading,spacing:4) {
            HStack {
                Button {
                    guard service.account?.generation == session, let url = SavedWebAddress.destination(address) else { return }
                    openURL(url) { accepted in
                        if !accepted && service.account?.generation == session { announce("error.operation_failed") }
                    }
                } label: {
                    Text(verbatim:address).multilineTextAlignment(.leading).fixedSize(horizontal:false,vertical:true)
                        .frame(maxWidth:.infinity,minHeight:44,alignment:.leading).contentShape(Rectangle())
                }.disabled(SavedWebAddress.destination(address) == nil)
                Button {
                    guard service.account?.generation == session else { return }
                    let board = UIPasteboard.general, previous = board.changeCount
                    board.setItems([["public.utf8-plain-text":address]],options:[.localOnly:true])
                    announce(board.changeCount != previous ? "product.share_copied" : "product.share_copy_failed")
                } label: {
                    Image(systemName:"doc.on.doc").frame(width:44,height:44).contentShape(Rectangle())
                }.accessibilityLabel(Text("product.share_copy")).accessibilityValue(Text(verbatim:address))
            }.buttonStyle(.borderless)
            if let notice { Text(LocalizedStringKey(notice)).font(.caption) }
        }.task(id:attempt) {
            guard attempt > 0 else { return }
            do { try await Task.sleep(nanoseconds:2_000_000_000) } catch { return }
            notice = nil
        }
    }
    private func announce(_ key:String) {
        notice = key
        attempt += 1
        UIAccessibility.post(notification:.announcement,argument:ProductStrings.text(key))
    }
}

private struct ProductNasAddresses: View {
    let service: RemoteClientService
    @ObservedObject var discovery: DiscoveryService
    let session: UUID
    @State private var current: NasAddresses?
    @State private var request = 0
    @State private var busy = true
    @State private var failed = false
    private struct Load: Equatable { let attempt: Int; let network: String }

    var body: some View {
        List {
            if let saved = current, !saved.lanUrls.isEmpty {
                Section {
                    ForEach(saved.lanUrls, id: \.self) { url in
                        ProductAddressRow(address:url,service:service,session:session)
                    }
                } header: { Text("product.lan_addresses") }
                  footer: { Text("product.lan_only_hint") }
            }
            if let saved = current, !saved.publicUrls.isEmpty {
                Section("product.public_addresses") {
                    ForEach(saved.publicUrls, id: \.self) { url in
                        ProductAddressRow(address:url,service:service,session:session)
                    }
                }
            }
            if failed {
                if current?.urls.isEmpty == false { Text("product.addresses_stale") }
                else { Text("product.addresses_failed") }
            } else if current?.urls.isEmpty != false {
                if busy { Text("product.loading") }
                else { Text("product.addresses_empty") }
            }
            Button("app.refresh") { request += 1 }.disabled(busy)
        }.navigationTitle("product.saved_addresses")
         .task(id: Load(attempt: request, network: discovery.networkGeneration)) {
            guard service.account?.generation == session else { return }
            busy = true
            failed = false
            defer { if !Task.isCancelled { busy = false } }
            if current == nil {
                let saved = try? await service.connectionAddresses(refresh: false)
                guard !Task.isCancelled, service.account?.generation == session else { return }
                current = saved
            }
            do {
                let fresh = try await service.connectionAddresses(refresh: true)
                guard !Task.isCancelled, service.account?.generation == session else { return }
                current = fresh
            } catch { if !Task.isCancelled { failed = true } }
        }
    }
}
