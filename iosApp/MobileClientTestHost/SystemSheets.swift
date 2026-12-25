import MobileClientSDK
import SwiftUI
import PhotosUI
import UniformTypeIdentifiers

/// Owns only one SDK-issued copy during native system presentation.
@MainActor
final class SystemShareExport: Identifiable {
    let id=UUID()
    let url:URL
    private let service:RemoteClientService?
    private var handedToSystem=false
    private var finished=false
    init(url:URL,service:RemoteClientService) {self.url=url;self.service=service}
    /// Committed downloads belong to the user, and must survive dismissal.
    init(savedFile:URL) {url=savedFile;service=nil}
    func handToSystem() -> Bool {
        guard !finished else {return false}
        handedToSystem=true;return true
    }
    func retirePresentation() {if !handedToSystem {finish()}}
    func finish() {
        guard !finished else {return}
        finished=true;service?.releaseFileShare(url)
    }
}

struct ShareSheet: UIViewControllerRepresentable {
    let url: URL
    var preparePresentation: (@MainActor () -> Bool)? = nil
    var onCompleted: (@MainActor () -> Void)? = nil
    func makeUIViewController(context: Context) -> UIViewController {
        guard preparePresentation?() ?? true else {
            if let onCompleted {Task { @MainActor in onCompleted() }}
            return UIViewController()
        }
        let controller = UIActivityViewController(activityItems: [url], applicationActivities: nil)
        if let popover = controller.popoverPresentationController {
            popover.sourceView = controller.view
            popover.sourceRect = CGRect(x: 1, y: 1, width: 1, height: 1)
            popover.permittedArrowDirections = []
        }
        if let onCompleted {
            controller.completionWithItemsHandler = { _,_,_,_ in
                Task { @MainActor in onCompleted() }
            }
        }
        return controller
    }
    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

struct MediaPicker: UIViewControllerRepresentable {
    var imagesOnly = false
    let completion: (NSItemProvider?) -> Void
    func makeCoordinator() -> Coordinator { Coordinator(completion: completion) }
    func makeUIViewController(context: Context) -> PHPickerViewController {
        var configuration = PHPickerConfiguration()
        configuration.selectionLimit = 1
        configuration.filter = imagesOnly ? .images : .any(of: [.images, .videos])
        configuration.preferredAssetRepresentationMode = .current
        let controller = PHPickerViewController(configuration: configuration)
        controller.delegate = context.coordinator
        return controller
    }
    func updateUIViewController(_ controller: PHPickerViewController, context: Context) {}

    final class Coordinator: NSObject, PHPickerViewControllerDelegate {
        let completion: (NSItemProvider?) -> Void
        init(completion: @escaping (NSItemProvider?) -> Void) { self.completion = completion }
        func picker(_ picker: PHPickerViewController, didFinishPicking results: [PHPickerResult]) {
            completion(results.first?.itemProvider)
        }
    }
}

/// A view-owned presenter avoids selecting an unrelated application's window/scene.
struct LimitedLibrarySheet: UIViewControllerRepresentable {
    let completion: () -> Void
    func makeUIViewController(context: Context) -> LimitedPresenter { LimitedPresenter(completion: completion) }
    func updateUIViewController(_ controller: LimitedPresenter, context: Context) {}
}
final class LimitedPresenter: UIViewController {
    let completion: () -> Void
    private var presented = false
    init(completion: @escaping () -> Void) { self.completion = completion; super.init(nibName: nil, bundle: nil) }
    required init?(coder: NSCoder) { fatalError("init(coder:) is not supported") }
    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        guard !presented else { return }
        presented = true
        PHPhotoLibrary.shared().presentLimitedLibraryPicker(from: self) { _ in
            DispatchQueue.main.async { self.completion() }
        }
    }
}

/// Ask iOS for an external receiving app. This never presents a Quick Look preview.
struct ProductOpenIn: UIViewControllerRepresentable {
    let export: SystemShareExport
    let finished: (Bool) -> Void
    func makeUIViewController(context:Context) -> Host { Host(export,finished) }
    func updateUIViewController(_ controller:Host,context:Context) {}
    static func dismantleUIViewController(_ controller:Host,coordinator:()) { controller.retire() }

    final class Host:UIViewController, UIDocumentInteractionControllerDelegate {
        let item:SystemShareExport
        let document:UIDocumentInteractionController
        var completion:((Bool)->Void)?
        var shown=false, sending=false
        private var sendingOwner: Host?
        init(_ item:SystemShareExport,_ done:@escaping (Bool)->Void) {
            self.item=item; completion=done
            document=UIDocumentInteractionController(url:item.url)
            super.init(nibName:nil,bundle:nil)
            document.delegate=self
        }
        required init?(coder:NSCoder) { nil }
        override func viewDidAppear(_ animated:Bool) {
            super.viewDidAppear(animated)
            presentWhenAttached()
        }
        override func viewDidLayoutSubviews() {
            super.viewDidLayoutSubviews()
            if !shown { DispatchQueue.main.async { [weak self] in self?.presentWhenAttached() } }
        }
        private func presentWhenAttached() {
            guard !shown, completion != nil, viewIfLoaded?.window != nil else {return}
            shown=true
            guard item.handToSystem() else {finish(false);return}
            let anchor=CGRect(x:view.bounds.midX,y:view.bounds.midY,width:1,height:1)
            if !document.presentOpenInMenu(from:anchor,in:view,animated:true) {finish(false)}
        }
        func documentInteractionController(_ controller:UIDocumentInteractionController,willBeginSendingToApplication application:String?) {
            // UIDocumentInteractionController holds its delegate weakly during the handoff.
            sending=true
            sendingOwner=self
        }
        func documentInteractionController(_ controller:UIDocumentInteractionController,didEndSendingToApplication application:String?) { finish(true) }
        func documentInteractionControllerDidDismissOpenInMenu(_ controller:UIDocumentInteractionController) {
            if !sending {finish(true)}
        }
        private func finish(_ available:Bool) {
            let callback=completion
            completion=nil;item.finish()
            sendingOwner=nil
            DispatchQueue.main.async {callback?(available)}
        }
        func retire() {
            completion=nil
            document.dismissMenu(animated:false)
            if !sending {item.finish()}
        }
    }
}

struct FileHandoffOverlay: View {
    @ObservedObject var model:RemoteTestModel
    var body:some View {
        ZStack(alignment:.bottom) {
            if let item=model.externalDocument {
                ProductOpenIn(export:item) { available in
                    guard model.externalDocument?.id==item.id else {return}
                    model.externalDocument=nil
                    model.externalFailure = !available
                }.id(item.id).frame(width:2,height:2).allowsHitTesting(false)
            }
            if model.filePreparing {
                ProgressView("library.file_preparing").padding(14).background(.regularMaterial,in:Capsule())
            } else if !model.downloadFeedback.isEmpty {
                HStack(spacing:12) {
                    Text(LocalizedStringKey(model.downloadFeedback)).font(.subheadline)
                    Button("product.tasks") { model.downloadFeedback="";model.openDownloadTasks=true }
                }
                .padding(14).background(.regularMaterial,in:RoundedRectangle(cornerRadius:16))
                .task(id:model.feedbackToken) {
                    do {try await Task.sleep(for:.seconds(5))} catch {return}
                    model.downloadFeedback=""
                }
            }
        }.padding()
        .alert("library.external_missing",isPresented:$model.externalFailure) {Button("product.close",role:.cancel) {}}
        .alert("product.preview_failed",isPresented:$model.filePreparationFailed) {Button("product.close",role:.cancel) {}}
    }
}
