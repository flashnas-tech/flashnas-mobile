import MobileClientSDK
import SwiftUI
import AVKit
import UniformTypeIdentifiers
import WebKit

struct RemotePreviewSheet: View {
    @ObservedObject var model: RemoteTestModel
    var openLocation:((RemoteFileLocation,UUID)->Void)? = nil
    @StateObject private var location=ProductFileLocationState()
    @StateObject private var orientation = ProductMediaOrientation()
    @State private var offlinePlayNotice: UUID?
    @State private var fullscreen=false
    @State private var scale:CGFloat=1
    @State private var offset:CGSize = .zero
    @GestureState private var magnification:CGFloat=1
    @GestureState private var translation:CGSize = .zero
    private enum Panel: String, Identifiable {
        case info, more, file
        var id: String { rawValue }
    }
    @State private var panel: Panel?
    @State private var afterPanel: (() -> Void)?
    @State private var removal: PreviewSelection?
    @State private var recycle: PreviewSelection?
    @State private var expandedName = false
    @State private var motionEnded = false
    @State private var reanalysis: ProductReanalysisTarget?
    @State private var renaming:RemoteNode?
    @State private var renameFormID=UUID()
    @State private var renamed=""
    @State private var actionSession:UUID?
    @State private var permanentlyDeleting:RemoteNode?
    @State private var transferring:ProductFileTransfer?
    var body: some View {
        let presentedExportID=model.previewShareExport?.id
        let locationIdentity=ProductFileLocationState.identity(model.selectedNode,model)
        NavigationStack {
            GeometryReader { geometry in
                let landscape=geometry.size.width > geometry.size.height
                VStack(spacing: 0) {
                    if !landscape && RemoteClientService.showPreviewNavigation(index:model.previewPosition ?? -1,count:model.previewCount,hasMore:model.previewHasMore) { navigation.padding(.horizontal,12) }
                    mediaStage.frame(maxWidth:.infinity,maxHeight:.infinity)
                        .overlay(alignment: .topLeading) {
                            if model.browsingCache || model.videoNeedsConnection {offlineLabel.background(.regularMaterial, in:Capsule()).padding(8)}
                        }
                        .overlay(alignment: .bottom) {VStack(spacing:4) {notices}.padding(6).background(.thinMaterial, in:RoundedRectangle(cornerRadius:8)).opacity(showNotices ? 1 : 0).allowsHitTesting(showNotices)}
                    if let node=model.selectedNode { details(node).padding(.horizontal, 10) }
                }
            }
            .navigationTitle(model.selectedNode?.name ?? ProductStrings.text("product.preview",comment:""))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement:.topBarLeading) {
                    Button(action:model.dismissMedia) {Image(systemName:"chevron.left")}
                        .disabled(model.previewMutationRunning)
                        .accessibilityLabel(Text("action.close"))
                }
                ToolbarItem(placement:.topBarTrailing) {
                    Button { panel = .info } label: {Image(systemName:"info.circle")}
                        .accessibilityLabel(Text("product.preview_details"))
                }
                ToolbarItem(placement:.topBarTrailing) {
                    if model.selectedNode?.image == true || model.selectedNode?.playable == true {
                        Button(action:orientation.toggle) {
                            Image(systemName:orientation.forced ? "arrow.triangle.2.circlepath" : "rectangle.landscape.rotate")
                        }.disabled(!orientation.attached)
                            .accessibilityLabel(Text(orientation.forced ? "product.orientation_auto" : "product.orientation_landscape"))
                    }
                }
            }
        }
        .fullScreenCover(isPresented:$fullscreen) {
            ZStack(alignment:.topTrailing) {
                Color.black.ignoresSafeArea()
                mediaStage.ignoresSafeArea()
                VStack {
                    HStack {if model.browsingCache {offlineLabel};Spacer();Button {fullscreen=false;scale=1;offset = .zero} label:{Image(systemName:"xmark").font(.title3).padding(16)}.accessibilityLabel(Text("action.close"))}
                    Spacer()
                    navigation.padding(.horizontal,16).background(.black.opacity(0.45))
                }.foregroundStyle(.white)
            }.onChange(of:model.account?.generation) {_ in fullscreen=false}
        }
        .background(ProductOrientationAnchor(orientation:orientation).allowsHitTesting(false))
        .overlay(alignment:.bottom) {
            if offlinePlayNotice != nil {
                Text("cache.video_connect").padding(12).background(.regularMaterial,in:Capsule()).padding()
                    .allowsHitTesting(false)
            }
        }
        .task(id:offlinePlayNotice) {
            guard offlinePlayNotice != nil else { return }
            do { try await Task.sleep(for:.seconds(3)) } catch {return}
            offlinePlayNotice=nil
        }
        .onChange(of:model.browsingCache) { offline in
            offlinePlayNotice=nil
            if !offline, model.videoNeedsConnection { model.retryPreview() }
        }
        .onChange(of: model.previewSelection) { _ in
            offlinePlayNotice = nil; scale = 1; offset = .zero; motionEnded = false
            panel = nil; afterPanel = nil; removal = nil; recycle = nil; reanalysis = nil
            renaming = nil; permanentlyDeleting = nil; transferring = nil; actionSession = nil
        }
        .task(id:locationIdentity+String(location.retry)+String(model.browsingCache)) {
            if model.browsingCache { location.cancel() }
            else { await location.load(model.selectedNode, model: model) }
        }
        .onDisappear {orientation.restore();location.cancel()}

        .sheet(item:$reanalysis) { target in ProductMediaReanalysis(model:model, target:target) }
        .sheet(item: $panel, onDismiss: {
            let action = afterPanel
            afterPanel = nil
            expandedName = false
            action?()
        }) { content in
            if let node = model.selectedNode {
                previewPanel(content, node: node)
            }
        }
        .overlay(alignment:.bottom) { FileHandoffOverlay(model:model) }
        .sheet(item:Binding(get:{model.previewShareExport},set:{value in
            if value == nil,let expected=presentedExportID {model.dismissPreviewShare(expected:expected)}
        })) { exported in
            if model.previewSaveAs {
                PreviewSaveAs(item: exported) { model.dismissPreviewShare(expected: exported.id) }
            } else {
                ShareSheet(url:exported.url,preparePresentation:{exported.handToSystem()},onCompleted:{
                    exported.finish();model.dismissPreviewShare(expected:exported.id)
                })
            }
        }
        .alert("library.preview_remove", isPresented: Binding(get: { removal != nil }, set: { if !$0 { removal = nil } }),
               presenting: removal) { target in
            Button("action.cancel",role:.cancel) {}
            Button("library.preview_remove",role:.destructive) { model.clearLocalPreview(target) }
        } message: { _ in
            Text(verbatim: (model.selectedNode?.name ?? "") + "\n" + ProductStrings.text("library.preview_remove_note",comment:""))
        }
        .alert(trashTitle, isPresented: Binding(get: { recycle != nil }, set: { if !$0 { recycle = nil } }),
               presenting: recycle) { target in
            Button("action.cancel", role: .cancel) {}
            Button(trashTitle, role: .destructive) {
                if target == model.previewSelection, let node = model.selectedNode {
                    model.mutatePreview(node, session: target.session)
                }
            }
        } message: { _ in Text(verbatim: model.selectedNode?.name ?? "") }
        .alert("product.orientation_unavailable",isPresented:$orientation.failed) {Button("action.done",role:.cancel){}}
        .alert(LocalizedStringKey(model.previewActionMessage),isPresented:Binding(get:{!model.previewActionMessage.isEmpty},set:{if !$0 {model.previewActionMessage=""}})) {
            Button("action.done",role:.cancel){model.previewActionMessage=""}
        }
        .onChange(of:model.fileFavoriteMessage) {message in
            if !message.isEmpty {model.previewActionMessage=message;model.fileFavoriteMessage=""}
        }
        .sheet(isPresented:Binding(get:{renaming != nil},set:{if !$0 {renaming=nil}})) {
            let owner=renameFormID
            ProductNameForm(title:"product.rename",value:$renamed,available:model.canMutateFiles && !model.previewPaging,isCurrent:{renaming != nil && renameFormID==owner},close:{if renameFormID==owner {renaming=nil}}) {done in
                if let node=renaming,let session=actionSession {model.mutatePreview(node,session:session,name:renamed,completion:done)}
            }.id(owner)
        }
        .alert("product.permanent_delete",isPresented:Binding(get:{permanentlyDeleting != nil},set:{if !$0 {permanentlyDeleting=nil}})) {
            if let node=permanentlyDeleting,let session=actionSession {
                Button("product.permanent_delete",role:.destructive) {model.mutatePreview(node,session:session,permanent:true)}
            }
            Button("product.cancel",role:.cancel) {}
        } message: {Text((permanentlyDeleting?.name ?? "")+"\n"+ProductStrings.text("product.permanent_delete_warning",comment:""))}
        .sheet(item:$transferring) {transfer in
            ProductFileDestinationPicker(model:model,transfer:transfer) {_ in
                guard model.account?.generation==transfer.session,let node=model.selectedNode,node.path==transfer.source else {return}
                transferring=nil
                model.finishPreviewTransfer(node,moving:transfer.moving,session:transfer.session)
            }.id(transfer.id)
        }
    }
    private var navigation:some View {
        HStack {
            Button {model.movePreview(-1)} label:{Image(systemName:"chevron.left").frame(width:44,height:44)}
                .disabled(!model.canPreviewPrevious).accessibilityLabel(Text("product.preview_previous"))
            Spacer()
            if model.previewPaging {ProgressView()}
            else if let position=model.previewPosition {
                Text(String(format:ProductStrings.text("product.preview_position",comment:""),position+1,model.previewCount)+(model.previewHasMore ? "+":""))
                    .font(.caption).foregroundStyle(.secondary).monospacedDigit().lineLimit(1)
            }
            Spacer()
            Button {model.movePreview(1)} label:{Image(systemName:"chevron.right").frame(width:44,height:44)}
                .disabled(!model.canPreviewNext).accessibilityLabel(Text("product.preview_next"))
        }
    }
    private var offlineLabel: some View {
        Label("cache.viewing_local", systemImage:"icloud.slash").font(.caption)
            .padding(.horizontal,8).padding(.vertical,4)
    }
    private var showNotices: Bool {
        !model.imageNotice.isEmpty || !model.playbackError.isEmpty || previewUnavailable || !model.previewPageError.isEmpty
    }
    private var previewUnavailable:Bool {
        !model.loadingPhotoPreview && !model.videoNeedsConnection && model.preview==nil && model.player==nil && model.documentPreview==nil && model.documentHtml==nil && !model.busy
    }
    private var mediaStage:some View {
        GeometryReader { geometry in
            ZStack {
                Color.black
                if let html=model.documentHtml {ProductDocumentPreview(html:html)}
                else if let file=model.documentPreview {ProductLocalPreview(url:file).id(file)}
                else if let image=model.preview {
                    let zoom=min(4,max(1,scale*magnification))
                    let moved=bounded(CGSize(width:offset.width+translation.width,height:offset.height+translation.height),scale:zoom,size:geometry.size,image:image)
                    Image(uiImage:image).resizable().scaledToFit()
                        .frame(width:geometry.size.width,height:geometry.size.height)
                        .scaleEffect(zoom).offset(moved)
                        .gesture(MagnificationGesture().updating($magnification) {value,state,_ in state=value}
                            .onEnded {value in scale=min(4,max(1,scale*value));offset=bounded(offset,scale:scale,size:geometry.size,image:image)})
                        .simultaneousGesture(DragGesture(minimumDistance:12).updating($translation) {value,state,_ in if scale>1 {state=value.translation}}
                            .onEnded {value in
                                if scale>1 {offset=bounded(CGSize(width:offset.width+value.translation.width,height:offset.height+value.translation.height),scale:scale,size:geometry.size,image:image)}
                                else if abs(value.translation.width)>55,abs(value.translation.width)>abs(value.translation.height)*1.3 {model.movePreview(value.translation.width<0 ? 1:-1)}
                            })
                        .onTapGesture(count:2,perform:toggleZoom)
                        .onTapGesture {if !fullscreen {scale=1;offset = .zero;fullscreen=true}}
                        .allowsHitTesting(model.player == nil || motionEnded || !model.playbackError.isEmpty)
                }
                if model.videoNeedsConnection {
                    Button { offlinePlayNotice=UUID() } label: {
                        Image(systemName:"play.circle.fill").font(.system(size:52))
                            .foregroundStyle(.white).shadow(radius:3)
                    }.accessibilityLabel(Text("cache.play_video"))
                }
                if let player = model.player, model.selectedNode?.image == true, model.selectedNode?.motionPhoto == true {
                    if model.playbackError.isEmpty && (!motionEnded || model.preview == nil) {
                        MotionCanvas(player: player)
                            .frame(width: geometry.size.width, height: geometry.size.height)
                            .contentShape(Rectangle())
                            .gesture(DragGesture(minimumDistance: 12).onEnded { value in
                                let delta = value.translation
                                if abs(delta.width) > 55 && abs(delta.width) > 1.3 * abs(delta.height) {
                                    model.movePreview(delta.width < 0 ? 1 : -1)
                                }
                            })
                            .onReceive(NotificationCenter.default.publisher(for: .AVPlayerItemDidPlayToEndTime,
                                                                            object: player.currentItem)) { note in
                                guard let item = note.object as? AVPlayerItem, item === model.player?.currentItem else { return }
                                motionEnded = true
                            }
                    }
                } else if let player = model.player {
                    VideoPlayer(player:player)
                        .overlay(alignment:.topTrailing) {
                            if model.selectedNode?.video == true || model.canAdaptVideo {
                                Menu {
                                    ForEach(RemoteMediaPlayer.rates,id:\.self) { rate in
                                        Button(rate.formatted() + "×") { model.setVideoRate(rate) }
                                    }
                                    if model.canAdaptVideo {
                                        Divider()
                                        Button(LocalizedStringKey(model.compatibleVideo ? "playback.original" : "playback.compatible")) { model.switchVideoMode() }
                                    }
                                } label: {
                                    Text(player.defaultRate.formatted() + "×").padding(8)
                                        .foregroundStyle(.white).background(.black.opacity(0.7),in:Capsule())
                                }.disabled(model.changingVideoMode).padding(8)
                            }
                        }
                }
                if (model.busy || model.loadingPhotoPreview) && model.preview == nil {
                    VStack(spacing:12) {
                        if model.busy, !model.browsingCache, model.documentPreview == nil, model.player == nil,
                           let node = model.selectedNode, RemoteClientService.localPreview(node) {
                            DelayedWaitMark(scene:.original).id(node.readPath)
                        }
                        ProgressView().tint(.white)
                    }
                }
                if previewUnavailable && model.playbackError.isEmpty {
                    Text("product.preview_failed").foregroundStyle(.white).padding()
                }
            }.clipped()
        }
    }
    private func bounded(_ value:CGSize,scale:CGFloat,size:CGSize,image:UIImage)->CGSize {
        let fit=min(size.width/max(1,image.size.width),size.height/max(1,image.size.height))
        let x=max(0,(image.size.width*fit*scale-size.width)/2),y=max(0,(image.size.height*fit*scale-size.height)/2)
        return CGSize(width:min(x,max(-x,value.width)),height:min(y,max(-y,value.height)))
    }
    private func toggleZoom() {scale=scale>1 ? 1:2.5;offset = .zero}
    @ViewBuilder private var notices:some View {
        if !model.imageNotice.isEmpty && !(previewUnavailable && model.imageNotice == "product.preview_failed") {Text(LocalizedStringKey(model.imageNotice)).font(.caption).foregroundStyle(.secondary)}
        if !model.playbackError.isEmpty {Text(LocalizedStringKey(model.playbackError)).font(.caption).foregroundStyle(.red)}
        if previewUnavailable || (!model.playbackError.isEmpty && model.selectedNode?.motionPhoto == true) {
            Button("product.retry",action:model.retryPreview)
        }
        if !model.previewPageError.isEmpty {
            HStack {Text(LocalizedStringKey(model.previewPageError)).font(.caption);Button("product.retry"){model.retryPreviewPage()}}
        }
    }
    private var trashTitle: LocalizedStringKey {
        !model.previewFromAlbum && model.validFileLocationBoundary?.kind == .direct
            ? "product.move_system_trash" : "product.recycle_action"
    }

    private var editable: Bool { model.canMutateFiles && !model.browsingCache && !model.previewPaging }
    private var inactive: Bool { model.busy || model.previewPaging || model.previewSelection == nil }

    /// Only run the next presentation after the native sheet is gone, and only
    /// for the exact session, source, version and preview that opened it.
    private func perform(_ action: @escaping () -> Void) {
        guard !inactive, let owner = model.previewSelection else { return }
        afterPanel = {
            guard owner == model.previewSelection, !inactive else { return }
            action()
        }
        panel = nil
    }

    private func favorite(_ node: RemoteNode) -> some View {
        Button(action: model.togglePreviewFavorite) {
            Label(node.favorite ? "product.unfavorite" : "product.favorite", systemImage: node.favorite ? "heart.fill" : "heart")
                .frame(minWidth: 44, minHeight: 44)
        }.labelStyle(.iconOnly).disabled(inactive || model.browsingCache || model.account?.offline != false)
    }

    private func details(_ node:RemoteNode) -> some View {
        HStack {
            if model.previewFromAlbum { favorite(node); Spacer() }
            if !node.image && (node.mime.hasPrefix("audio/") || node.mime == "application/pdf") {
                Button { model.openInSystem(node) } label: {
                    Label("library.preview_open", systemImage: "arrow.up.forward.app").frame(width: 44, height: 44)
                }.disabled(inactive)
                Spacer()
            }
            Button { model.exportPreview(toPhotos: false, saveAs: true) } label: {
                Label("library.preview_save_as", systemImage: "arrow.down.to.line").frame(width: 44, height: 44)
            }.disabled(inactive)
            Spacer()
            Button { model.exportPreview(toPhotos: false) } label: {
                Label("product.share", systemImage: "square.and.arrow.up").frame(width: 44, height: 44)
            }.disabled(inactive)
            Spacer()
            Button { panel = .more } label: {
                Label("product.more_actions", systemImage: "ellipsis.circle").frame(width: 44, height: 44)
            }.disabled(inactive)
        }.labelStyle(.iconOnly).frame(minHeight: 50)
    }

    private func previewPanel(_ content: Panel, node: RemoteNode) -> some View {
        let title: LocalizedStringKey = content == .info ? "product.media_information" :
            (content == .file ? "product.preview_details" : "product.more_actions")
        return NavigationStack {
            List {
                switch content {
                case .info: previewInfo(node)
                case .more: previewActions(node)
                case .file:
                    ProductFileDetailFields(node: node)
                    locationFields(node, label: "product.directory_path")
                    locationButton(node)
                }
            }
            .navigationTitle(title).navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("action.done") { panel = nil } }
        }.presentationDetents(content == .more && model.previewFromAlbum ? [.medium, .large] : [.large])
            .presentationDragIndicator(.visible)
    }

    @ViewBuilder private func locationFields(_ node: RemoteNode, label: LocalizedStringKey) -> some View {
        if model.browsingCache { LabeledContent(label, value: "—") }
        else {
            ProductFileLocationFields(state: location, identity: ProductFileLocationState.identity(node, model),
                                      label: label, previewStyle: true)
        }
    }

    private func locationButton(_ node: RemoteNode) -> some View {
        Button("product.open_location", systemImage: "folder") { perform { showLocation(node) } }
            .disabled(inactive || model.browsingCache || location.known(ProductFileLocationState.identity(node, model)) == nil)
    }

    @ViewBuilder private func previewActions(_ node: RemoteNode) -> some View {
        if !model.previewFromAlbum {
            Section {
                Text(verbatim: node.name).font(.headline).textSelection(.enabled)
                Button("library.open_file", systemImage: "arrow.up.forward.app") { perform { model.openInSystem(node) } }
                Button("product.share", systemImage: "square.and.arrow.up") { perform { model.exportPreview(toPhotos: false) } }
                Button("product.download", systemImage: "arrow.down.to.line") { perform { model.download(node) } }
                    .disabled(model.downloading)
            }.disabled(inactive)
            Section {
                Button("product.copy_to", systemImage: "doc.on.doc") { perform { beginTransfer(node, moving: false) } }
                Button("product.move_to", systemImage: "folder") { perform { beginTransfer(node, moving: true) } }
                Button(model.isFileFavorite(node) ? "product.unfavorite" : "product.favorite", systemImage: "heart") {
                    perform { model.setFileFavorite(node, selected: !model.isFileFavorite(node)) }
                }
            }.disabled(!editable)
        }
        Section {
            Button("product.rename", systemImage: "pencil") {
                perform { renamed = node.name; actionSession = model.account?.generation; renameFormID = UUID(); renaming = node }
            }.disabled(!editable)
            if !model.previewFromAlbum {
                Button("product.preview_details", systemImage: "info.circle") { perform { panel = .file } }.disabled(inactive)
            }
            if !model.browsingCache, model.account?.offline == false,
               let target = ProductReanalysisTarget(node: node, session: model.account?.generation) {
                Button(target.title, systemImage: "arrow.clockwise") { perform { reanalysis = target } }.disabled(!editable)
            }
        }
        Section {
            Button(trashTitle, systemImage: "trash", role: .destructive) {
                perform { recycle = model.previewSelection }
            }.disabled(!editable)
            if model.previewFromAlbum { locationButton(node) }
            else {
                Button("product.permanent_delete", systemImage: "trash.slash", role: .destructive) {
                    perform { actionSession = model.account?.generation; permanentlyDeleting = node }
                }.disabled(!editable)
            }
        }
    }

    @ViewBuilder private func previewInfo(_ node: RemoteNode) -> some View {
        HStack {
            Button { expandedName.toggle() } label: {
                Text(verbatim: node.name).font(.headline).lineLimit(expandedName ? nil : 2)
                    .frame(maxWidth: .infinity, alignment: .leading).multilineTextAlignment(.leading)
            }.buttonStyle(.plain)
            if model.previewFromAlbum { favorite(node).buttonStyle(.borderless) }
        }
        Section {
            let summary = information(node)
            if !summary.isEmpty { Text(verbatim: summary).textSelection(.enabled) }
            locationFields(node, label: "product.media_location")
        }
        if node.image {
            Section {
                Button("product.original_image", systemImage: "photo") { perform { model.image(original: true) } }
                    .disabled(inactive || model.previewOriginal || (model.browsingCache && model.previewOriginalCached != true))
                if node.motionPhoto == true && !model.browsingCache && (model.player == nil || motionEnded || !model.playbackError.isEmpty) {
                    Button("product.play_motion", systemImage: "play.circle") { perform { model.play() } }.disabled(inactive)
                }
                Button(scale > 1 ? "product.fit_image" : "product.zoom_image",
                       systemImage: scale > 1 ? "arrow.down.right.and.arrow.up.left" : "plus.magnifyingglass") {
                    perform { toggleZoom() }
                }.disabled(inactive || model.preview == nil || (model.player != nil && !motionEnded && model.playbackError.isEmpty))
            }
        }
        Section {
            Button("product.download", systemImage: "arrow.down.to.line") { perform { model.download(node) } }.disabled(model.downloading)
            Button("product.share", systemImage: "square.and.arrow.up") { perform { model.exportPreview(toPhotos: false) } }
            if node.image {
                Button(node.motionPhoto == true ? "product.save_live_photo" : "product.save_photo", systemImage: "photo.badge.arrow.down") {
                    perform { model.exportPreview(toPhotos: true) }
                }
                if node.motionPhoto == true {
                    Button("product.save_still_photo", systemImage: "photo") { perform { model.exportPreview(toPhotos: true, stillOnly: true) } }
                }
            }
            Button("library.preview_save_as", systemImage: "folder") { perform { model.exportPreview(toPhotos: false, saveAs: true) } }
            if RemoteClientService.localPreview(node) && !model.browsingCache {
                Button("library.preview_replace", systemImage: "arrow.clockwise") { perform { model.replaceLocalPreview() } }
            }
        }.disabled(inactive)
        Section {
            Button("library.preview_remove", systemImage: "minus.circle", role: .destructive) {
                perform { removal = model.previewSelection }
            }.disabled(inactive)
        }
    }

    private func beginTransfer(_ node:RemoteNode,moving:Bool) {
        guard model.canMutateFiles,!model.previewPaging,let session=model.account?.generation else {return}
        transferring=ProductFileTransfer(name:node.name,source:node.path,moving:moving,session:session)
    }
    private func showLocation(_ node:RemoteNode) {
        guard !model.busy,!model.previewPaging,let session=model.account?.generation,
              model.selectedNode?.id==node.id,model.selectedNode?.path==node.path,
              let value=location.known(ProductFileLocationState.identity(node,model)),
              !model.authenticationRequired,!model.needsPasswordChange else {return}
        if let openLocation {openLocation(value,session)}
        else {model.dismissMedia();model.openFileLocation(value,session:session)}
    }
    private func information(_ node: RemoteNode) -> String {
        var parts = [String]()
        if let millis = node.taken.flatMap(Int64.init) ?? Int64(node.modified) {
            parts.append(ProductDates.day(Date(timeIntervalSince1970: Double(millis) / 1000)))
        }
        if let bytes = node.size { parts.append(directorySizeText(bytes)) }
        if let width = node.width, let height = node.height, width > 0, height > 0 {
            parts.append("\(width) × \(height)")
        }
        return parts.joined(separator: " · ")
    }
}

/// AVPlayerViewController adds chrome and a black background. A transparent
/// player layer reveals the existing cover until the first moving frame is ready.
private struct MotionCanvas: UIViewRepresentable {
    let player: AVPlayer
    final class Surface: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
        var video: AVPlayerLayer { layer as! AVPlayerLayer }
    }
    func makeUIView(context: Context) -> Surface {
        let view = Surface()
        view.isOpaque = false
        view.backgroundColor = .clear
        view.video.videoGravity = .resizeAspect
        view.video.player = player
        return view
    }
    func updateUIView(_ view: Surface, context: Context) {
        if view.video.player !== player { view.video.player = player }
    }
    static func dismantleUIView(_ view: Surface, coordinator: ()) { view.video.player = nil }
}

private struct PreviewSaveAs: UIViewControllerRepresentable {
    let item: SystemShareExport
    let done: () -> Void
    func makeCoordinator() -> Coordinator { Coordinator(item, done) }
    func makeUIViewController(context: Context) -> UIViewController {
        guard item.handToSystem() else {
            Task { @MainActor in done() }
            return UIViewController()
        }
        let picker = UIDocumentPickerViewController(forExporting: [item.url], asCopy: true)
        picker.delegate = context.coordinator
        return picker
    }
    func updateUIViewController(_ controller: UIViewController, context: Context) {}
    static func dismantleUIViewController(_ controller: UIViewController, coordinator: Coordinator) {
        coordinator.item.finish()
    }
    @MainActor final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let item: SystemShareExport
        let done: () -> Void
        init(_ item: SystemShareExport, _ done: @escaping () -> Void) { self.item = item; self.done = done }
        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { item.finish(); done() }
        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) { item.finish(); done() }
    }
}

private struct RemoteThumbnailRequest: Hashable {
    let tiny:Bool
    let node: RemoteNode
    let session: UUID?
    let active: Bool
}

struct RemoteFileThumbnail: View {
    let node: RemoteNode
    let service: RemoteClientService
    let session: UUID?
    var fillsTile = false
    var compactVideo = false
    var tinyTile = false
    @Environment(\.scenePhase) private var scenePhase
    @State private var image: UIImage?
    @State private var loading = false
    @State private var failed = false

    private var request: RemoteThumbnailRequest {
        RemoteThumbnailRequest(tiny:tinyTile, node: node, session: session, active: scenePhase == .active)
    }
    private var symbol: String {
        node.directory ? "folder.fill" : node.image ? "photo" : node.video ? "video" : node.playable ? "music.note" : "doc"
    }
    var body: some View {
        ZStack(alignment: .bottomTrailing) {
            Color.secondary.opacity(0.08)
            if let image {
                if fillsTile {
                    GeometryReader { geometry in
                        Image(uiImage:image).resizable().scaledToFill().frame(width:geometry.size.width,height:geometry.size.height).clipped()
                    }
                } else { Image(uiImage: image).resizable().scaledToFit().frame(maxWidth: .infinity, maxHeight: .infinity) }
            } else if !tinyTile {
                Image(systemName: symbol).font(.title2)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            if !tinyTile && loading { ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity) }
            if !tinyTile && node.motionPhoto == true {
                Image(systemName:"livephoto").font(.caption.weight(.semibold)).foregroundStyle(.white)
                    .padding(2).background(.black.opacity(0.65),in:Circle()).padding(3)
                    .frame(maxWidth:.infinity,maxHeight:.infinity,alignment:.bottomLeading)
            }
            if !tinyTile && node.video {
                ViewThatFits(in:.horizontal) {
                    HStack(spacing:3) {
                        Image(systemName:"play.fill")
                        if !compactVideo, let duration=node.durationMillis { Text(String(format:"%d:%02d",duration/60000,(duration/1000)%60)).monospacedDigit() }
                    }.fixedSize(horizontal:true,vertical:false)
                    Image(systemName:"play.fill")
                }.font(.caption2).foregroundStyle(.white).padding(4).background(.black.opacity(0.55),in:RoundedRectangle(cornerRadius:4)).padding(3)
            }
            if !tinyTile && failed { Image(systemName: "exclamationmark.circle").padding(4).background(.regularMaterial) }
        }
        .clipShape(RoundedRectangle(cornerRadius: fillsTile ? 2 : 6))
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(LocalizedStringKey(node.motionPhoto == true ? "product.filter.motion" : failed ? "remote.thumbnail_unavailable" : node.directory ? "remote.folder" : node.video ? "remote.video" : "remote.thumbnail")))
        .task(id: request) {
            failed = false; loading = false
            guard request.active, let session, !node.directory, node.image || node.video else { image=nil;return }
            if let hit=service.cachedThumbnail(node:node,tiny:tinyTile,session:session) {image=hit;return}
            image=service.cachedThumbnail(node:node,tiny:!tinyTile,session:session)
            loading = image == nil
            do {
                let value = try await service.thumbnail(node:node,tiny:tinyTile,expectedSession:session)
                try Task.checkCancellation()
                image = value; loading = false
            } catch {
                guard !Task.isCancelled else { return }
                failed = true; loading = false
            }
        }
        .onDisappear { image = nil }
    }
}

private struct ProductDocumentPreview:UIViewRepresentable {
    let html:String
    func makeCoordinator()->Coordinator {Coordinator()}
    func makeUIView(context:Context)->WKWebView {
        let config=WKWebViewConfiguration();config.defaultWebpagePreferences.allowsContentJavaScript=false
        config.websiteDataStore = .nonPersistent()
        let view=WKWebView(frame:.zero,configuration:config);view.navigationDelegate=context.coordinator
        view.isOpaque=false;view.backgroundColor = .white;view.scrollView.backgroundColor = .white
        view.loadHTMLString(html,baseURL:nil);context.coordinator.html=html;return view
    }
    func updateUIView(_ view:WKWebView,context:Context) {if context.coordinator.html != html {context.coordinator.html=html;view.loadHTMLString(html,baseURL:nil)}}
    static func dismantleUIView(_ view:WKWebView,coordinator:Coordinator) {view.stopLoading();view.navigationDelegate=nil}
    final class Coordinator:NSObject,WKNavigationDelegate {
        var html=""
        func webView(_ webView:WKWebView,decidePolicyFor action:WKNavigationAction,decisionHandler:@escaping(WKNavigationActionPolicy)->Void) {
            decisionHandler(action.navigationType == .other && action.request.url?.absoluteString == "about:blank" ? .allow:.cancel)
        }
    }
}
