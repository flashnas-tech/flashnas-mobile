import Foundation
import WebKit
import CryptoKit
import UIKit
import AVKit
import AVFoundation
import MobileShared
import UniformTypeIdentifiers

/// One container per visible mini-app. Credentials and semantic RPC stay in KMP.
@MainActor
public final class MiniAppService: NSObject, WKScriptMessageHandler, WKURLSchemeHandler, WKNavigationDelegate {
    public private(set) var webView: WKWebView!
    private let client:RemoteClientService
    private let owner: ClientAccount
    private let recordingPresenter: MiniRecordingPresenter?
    private let handle:String
    private let origin:String
    public let version:String
    private let appId:String
    private var files:[String:(Data,String)] = [:]
    private var symbols:[String:String] = [:]
    private var symbolImages:[String:Data] = [:]
    private var requests:[UUID:Task<Void,Never>] = [:]
    private var closed = false
    /// Details and launch always read the same descriptor from this host.
    public static func localVersion(id: String) async throws -> MiniLocalVersion? {
        try await Task.detached(priority: .utility) {
            let app = try IosBundledMini.shared.descriptor(id: id)
            return MiniLocalVersion(version: app.descriptor().app.version, label: nil, bundled: true)
        }.value
    }

    public init(id:String,client:RemoteClientService,locale:String,action:String = "open",strings:Bundle = .main) async throws {
        guard action == "open", MiniAppsKt.MINI_APP_IDS.contains(id) else { throw ClientFailure("invalid_params") }
        guard let root = Bundle.main.resourceURL?.appendingPathComponent("MiniApps") else { throw ClientFailure("service_unavailable") }
        self.client=client; appId=id; origin="miniapp://\(id)"
        guard let owner = client.account else { throw ClientFailure("session_expired") }
        self.owner = owner
        let resources = try await client.miniResources(id: id, action: action)
        let installed = resources.installed
        version = installed.descriptor().app.version
        files = try await Task.detached(priority: .utility) {
            try NativeMiniStorage.resources(installed, root: root)
        }.value
        try Task.checkCancellation()
        let mapping=try JSONDecoder().decode([String:String].self,from:Data(contentsOf:root.appendingPathComponent("platform-symbols.json")))
        for path in files.keys where path.hasPrefix("/shared/icons/") {
            guard let name=mapping[path],UIImage(systemName:name) != nil else {throw ClientFailure("service_unavailable")}
            symbols[path]=name
        }
        guard client.isCurrentSession(owner) else {throw ClientFailure("session_expired")}
        let recordings = id == "nvr" ? MiniRecordingPresenter(client: client, strings: strings) : nil
        recordingPresenter = recordings
        handle=try client.openMini(id:id,locale:locale,resources:resources,recordings:recordings)
        super.init()
        let configuration=WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.setURLSchemeHandler(self,forURLScheme:"miniapp")
        configuration.userContentController.add(self,name:"MiniNative")
        configuration.userContentController.addUserScript(WKUserScript(source:"window.MiniNative={postMessage:function(m){window.webkit.messageHandlers.MiniNative.postMessage(m)},onmessage:null};",injectionTime:.atDocumentStart,forMainFrameOnly:true))
        configuration.preferences.javaScriptCanOpenWindowsAutomatically=false
        webView=WKWebView(frame:.zero,configuration:configuration)
        recordingPresenter?.sourceView = webView
        webView.navigationDelegate=self
        if id == "sync" { client.syncPicker.sourceView = webView }
        webView.isOpaque=false
        webView.load(URLRequest(url:URL(string:origin+"/index.html")!))
    }
    public func userContentController(_ userContentController:WKUserContentController,didReceive message:WKScriptMessage) {
        guard !closed, client.isCurrentSession(owner), message.frameInfo.isMainFrame,message.frameInfo.request.url?.absoluteString==origin+"/index.html",
              let raw=message.body as? String,raw.utf8.count<=65_536,requests.count<32 else { return }
        let id=UUID()
        requests[id]=Task { [weak self] in
            guard let self else { return }
            defer { requests[id]=nil }
            guard !closed, !Task.isCancelled, client.isCurrentSession(owner) else { return }
            do {
                let response=try await client.miniRequest(handle:handle,request:raw)
                try Task.checkCancellation()
                guard !closed, client.isCurrentSession(owner) else { return }
                _ = try await webView.callAsyncJavaScript("if(window.MiniNative.onmessage)window.MiniNative.onmessage({data:reply})",arguments:["reply":response],in:nil,contentWorld:.page)
            } catch { /* Closing or session changes must never deliver into a new container. */ }
        }
    }
    public func webView(_ webView:WKWebView,start urlSchemeTask:WKURLSchemeTask) {
        guard !closed,let url=urlSchemeTask.request.url,url.scheme=="miniapp",url.host==URL(string:origin)?.host,url.query==nil,
              urlSchemeTask.request.httpMethod=="GET" else { urlSchemeTask.didFailWithError(ClientFailure("capability_denied"));return }
        guard let (payload,mime)=files[url.path] else {urlSchemeTask.didFailWithError(ClientFailure("capability_denied"));return}
        do {
            // The shared package keeps semantic IDs; iOS renders its own system symbols as alpha masks.
            // Only paths already present in the verified package may reach this adapter.
            if let symbol=symbols[url.path] {
                let bytes=try symbolMask(path:url.path,name:symbol)
                urlSchemeTask.didReceive(URLResponse(url:url,mimeType:"image/png",expectedContentLength:bytes.count,textEncodingName:nil))
                urlSchemeTask.didReceive(bytes);urlSchemeTask.didFinish();return
            }
            var bytes=payload
            if mime=="text/html",let html=String(data:bytes,encoding:.utf8) {
                let csp="default-src 'none'; script-src 'self' miniapp:; style-src 'self' miniapp: 'unsafe-inline'; img-src 'self' miniapp: data:; connect-src 'none'; media-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'"
                bytes=Data(html.replacingOccurrences(of:"<head>",with:"<head><meta http-equiv=\"Content-Security-Policy\" content=\"\(csp)\">").utf8)
            }
            urlSchemeTask.didReceive(URLResponse(url:url,mimeType:mime,expectedContentLength:bytes.count,textEncodingName:"utf-8"))
            urlSchemeTask.didReceive(bytes);urlSchemeTask.didFinish()
        } catch { urlSchemeTask.didFailWithError(error) }
    }
    private func symbolMask(path:String,name:String) throws -> Data {
        if let cached=symbolImages[path] {return cached}
        guard let image=UIImage(systemName:name,withConfiguration:UIImage.SymbolConfiguration(pointSize:22,weight:.regular))?.withTintColor(.black,renderingMode:.alwaysOriginal),
              image.size.width>0,image.size.height>0 else {throw ClientFailure("service_unavailable")}
        let format=UIGraphicsImageRendererFormat()
        format.scale=webView.traitCollection.displayScale
        format.opaque=false
        let ratio=min(22/image.size.width,22/image.size.height)
        let size=CGSize(width:image.size.width*ratio,height:image.size.height*ratio)
        let bytes=UIGraphicsImageRenderer(size:CGSize(width:24,height:24),format:format).pngData { _ in
            image.draw(in:CGRect(x:(24-size.width)/2,y:(24-size.height)/2,width:size.width,height:size.height))
        }
        symbolImages[path]=bytes
        return bytes
    }
    public func webView(_ webView:WKWebView,stop urlSchemeTask:WKURLSchemeTask) {}
    public func webView(_ webView:WKWebView,decidePolicyFor navigationAction:WKNavigationAction,decisionHandler:@escaping(WKNavigationActionPolicy)->Void) {
        if !closed, navigationAction.navigationType == .linkActivated,
           navigationAction.targetFrame?.isMainFrame == true,
           let url=navigationAction.request.url,
           MiniExternalLinks.shared.isAllowed(appId:appId,url:url.absoluteString) {
            decisionHandler(.cancel)
            UIApplication.shared.open(url,options:[:]) { [weak self] opened in
                guard let self, !self.closed, !opened else { return }
                self.webView.evaluateJavaScript("window.dispatchEvent(new Event('mini-external-open-failed'))",completionHandler:nil)
            }
            return
        }
        decisionHandler(navigationAction.request.url?.absoluteString==origin+"/index.html" && navigationAction.targetFrame?.isMainFrame==true ? .allow : .cancel)
    }
    public func back(exit:@escaping()->Void) {
        guard !closed else { return }
        webView.evaluateJavaScript("(() => {if(document.querySelector('.sheet')){window.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape'}));return true;}return !window.dispatchEvent(new Event('mini-back',{cancelable:true}));})()") { value,_ in if value as? Bool != true { exit() } }
    }
    public func close() {
        guard !closed else { return };closed=true
        requests.values.forEach{$0.cancel()};requests.removeAll();client.closeMini(handle:handle)
        if client.syncPicker.sourceView === webView { client.syncPicker.sourceView = nil }
        webView.stopLoading();webView.configuration.userContentController.removeScriptMessageHandler(forName:"MiniNative")
        webView.navigationDelegate=nil;webView.removeFromSuperview();webView=nil
        symbolImages.removeAll();symbols.removeAll()
    }
}

/// Per-container presentation. Only the account-bound KMP resource reader reaches AVPlayer.
@MainActor
private final class MiniRecordingPresenter: NSObject, IosRecordingPresenter, UIAdaptivePresentationControllerDelegate {
    weak var sourceView: UIView?
    private let client: RemoteClientService
    private var player: RemoteMediaPlayer?
    private weak var controller: UINavigationController?

    private var localPlayer: AVPlayer?
    private var liveStream: CameraLiveStream?
    private var livePlayer: AVPlayer?
    private var liveStatus: NSKeyValueObservation?

    private let strings: Bundle
    init(client: RemoteClientService, strings: Bundle) {
        self.client = client
        self.strings = strings
    }

    func show(source: IosVideoSource) -> Bool {
        let resource = client.makeRecordingPlayer()
        resource.load(video: source)
        guard present(resource.player) else { resource.close(); return false }
        player = resource
        resource.onChange = { [weak self] in self?.updatePlaybackMenu() }
        updatePlaybackMenu()
        return true
    }

    private func updatePlaybackMenu() {
        guard let resource = player, let screen = controller?.topViewController else { return }
        let native = resource.player
        let rates = RemoteMediaPlayer.rates.map { rate in
            UIAction(title: rate.formatted() + "×", state: native.defaultRate == rate ? .on : .off) { [weak self, weak native] _ in
                guard let native else { return }
                native.defaultRate = rate
                if native.rate != 0 { native.rate = rate }
                self?.updatePlaybackMenu()
            }
        }
        let modes = [false, true].map { compatible in
            UIAction(title: NSLocalizedString(compatible ? "playback.compatible" : "playback.original", bundle: strings, comment: ""),
                     state: resource.compatible == compatible ? .on : .off) { [weak resource] _ in
                if resource?.compatible != compatible || resource?.failed == true { resource?.switchMode(compatible) }
            }
        }
        let menu = UIMenu(children: [UIMenu(options: .displayInline, children: rates), UIMenu(options: .displayInline, children: modes)])
        let item = UIBarButtonItem(title: native.defaultRate.formatted() + "×", menu: menu)
        item.isEnabled = !resource.preparing
        screen.navigationItem.leftBarButtonItem = item
        screen.navigationItem.title = resource.failed ? NSLocalizedString("error.playback_failed", bundle: strings, comment: "") : nil
    }

    // The native task owner has resolved and checked this account's committed copy.
    // Local playback never asks the NAS for a stream or a live session.
    func showLocal(path: String) -> Bool {
        guard controller == nil, FileManager.default.isReadableFile(atPath: path) else { return false }
        let url = URL(fileURLWithPath: path)
        let playback = AVPlayer(url: url)
        guard present(playback), let video = controller?.topViewController else { return false }
        localPlayer = playback
        video.navigationItem.leftBarButtonItem = UIBarButtonItem(barButtonSystemItem: .action,
                                                                 target: self, action: #selector(shareLocal))
        return true
    }

    @objc private func shareLocal() {
        guard let url = (localPlayer?.currentItem?.asset as? AVURLAsset)?.url, url.isFileURL,
              let video = controller?.topViewController, video.presentedViewController == nil,
              FileManager.default.isReadableFile(atPath: url.path) else { return }
        let sheet = UIActivityViewController(activityItems: [url], applicationActivities: nil)
        sheet.popoverPresentationController?.barButtonItem = video.navigationItem.leftBarButtonItem
        video.present(sheet, animated: true)
    }

    func showLive(source: IosCameraLiveSource) -> Bool {
        guard controller == nil, let stream = try? CameraLiveStream(source: source) else { return false }
        let playback = AVPlayer()
        guard present(playback) else { stream.close(); return false }
        liveStream = stream
        livePlayer = playback
        stream.start(ready: { [weak self, weak stream] url in
            guard let self, let stream, self.liveStream === stream else { return }
            let item = AVPlayerItem(url: url)
            self.liveStatus = item.observe(\.status, options: [.new]) { [weak self] observed, _ in
                Task { @MainActor in
                    guard let self, self.liveStream === stream else { return }
                    switch observed.status {
                    case .readyToPlay: source.playerReady()
                    case .failed: self.closePlayer()
                    default: break
                    }
                }
            }
            playback.replaceCurrentItem(with: item)
            playback.play()
        }, failed: { [weak self, weak stream] in
            if let self, let stream, self.liveStream === stream { self.closePlayer() }
        })
        return true
    }

    private func present(_ playback: AVPlayer) -> Bool {
        guard controller == nil, let window = sourceView?.window, var presenter = window.rootViewController else { return false }
        while let next = presenter.presentedViewController { presenter = next }
        guard !presenter.isBeingDismissed, !presenter.isBeingPresented else { return false }
        let video = AVPlayerViewController()
        video.player = playback
        video.navigationItem.rightBarButtonItem = UIBarButtonItem(barButtonSystemItem: .done, target: self, action: #selector(finish))
        let panel = UINavigationController(rootViewController: video)
        panel.modalPresentationStyle = .pageSheet
        panel.sheetPresentationController?.detents = [.large()]
        panel.presentationController?.delegate = self
        controller = panel
        presenter.present(panel, animated: true) { [weak self, weak panel] in
            guard let self, let panel, self.controller === panel else { return }
            playback.play()
        }
        return true
    }

    @objc private func finish() { closePlayer() }

    func presentationControllerDidDismiss(_ presentationController: UIPresentationController) {
        guard controller === presentationController.presentedViewController else { return }
        controller = nil
        closePlayer()
    }

    func closePlayer() {
        localPlayer?.pause()
        localPlayer?.replaceCurrentItem(with: nil)
        localPlayer = nil
        liveStatus = nil
        livePlayer?.pause()
        livePlayer?.replaceCurrentItem(with: nil)
        livePlayer = nil
        if let stream = liveStream {
            liveStream = nil
            stream.close()
            if let web = sourceView as? WKWebView {
                web.callAsyncJavaScript("window.dispatchEvent(new CustomEvent('mini-media-closed',{detail:{sessionId:id}}))",
                                        arguments: ["id": stream.source.sessionId], in: nil, in: .page, completionHandler: nil)
            }
        }
        player?.close()
        player = nil
        controller?.dismiss(animated: false)
        controller = nil
    }
}

/// Hand only the verified bytes to WebKit. No mutable cache or downloaded file is opened.
private enum NativeMiniStorage {
    static func resources(_ app: InstalledMiniApp, root: URL) throws -> [String: (Data, String)] {
        var result: [String: (Data, String)] = [:]
        let base = root.resolvingSymlinksInPath()
        for (bundle, prefix) in [(app.descriptor().app, "/"), (app.descriptor().ui, "/shared/")] {
            for file in bundle.files {
                let path = prefix + file.path
                let url = base.appendingPathComponent("\(bundle.id)/\(bundle.version)/\(file.path)")
                let attributes = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
                guard result[path] == nil, attributes.isRegularFile == true, attributes.isSymbolicLink != true,
                      attributes.fileSize == Int(file.size), url.resolvingSymlinksInPath().path == url.path else {
                    throw ClientFailure("invalid_response")
                }
                let bytes = try Data(contentsOf: url)
                let hash = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
                guard bytes.count == Int(file.size), hash == file.sha256 else { throw ClientFailure("invalid_digest") }
                let mime = ["html":"text/html", "js":"application/javascript", "css":"text/css", "svg":"image/svg+xml", "json":"application/json"][url.pathExtension] ?? "application/octet-stream"
                result[path] = (bytes, mime)
            }
        }
        return result
    }
}

/// Presentation only; KMP owns grants, file IO, account guards and synchronization.
@MainActor
final class SyncDirectoryPicker: NSObject, IosSyncPicker {
    weak var sourceView: UIView?
    private var active: Selection?
    func choose(directory: Bool, completion: @escaping (URL?) -> Void) -> any IosSyncSelection {
        let selection = Selection(completion: completion) { [weak self] selection in
            if self?.active === selection { self?.active = nil }
        }
        guard active == nil, let root = sourceView?.window?.rootViewController else {
            selection.finish(nil); return selection
        }
        var presenter = root
        while let presented = presenter.presentedViewController { presenter = presented }
        guard !presenter.isBeingDismissed, !presenter.isBeingPresented else {
            selection.finish(nil); return selection
        }
        let controller = UIDocumentPickerViewController(forOpeningContentTypes: [directory ? .folder : .item], asCopy: false)
        controller.allowsMultipleSelection = false
        controller.delegate = selection
        controller.presentationController?.delegate = selection
        selection.controller = controller
        active = selection
        presenter.present(controller, animated: true) {
            controller.presentationController?.delegate = selection
        }
        return selection
    }
    private final class Selection: NSObject, IosSyncSelection, UIDocumentPickerDelegate, UIAdaptivePresentationControllerDelegate {
        weak var controller: UIDocumentPickerViewController?
        private var completion: ((URL?) -> Void)?
        private let released: (Selection) -> Void
        init(completion: @escaping (URL?) -> Void, released: @escaping (Selection) -> Void) {
            self.completion = completion; self.released = released
        }
        func finish(_ url: URL?) {
            guard let done = completion else { return }
            completion = nil
            controller?.dismiss(animated: true)
            released(self); done(url)
        }
        func cancel() { finish(nil) }
        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) { finish(urls.count == 1 ? urls[0] : nil) }
        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { finish(nil) }
        func presentationControllerDidDismiss(_ presentationController: UIPresentationController) { finish(nil) }
    }
}
