import MobileClientSDK
import SwiftUI
import AVFoundation

/// Embedded in the scan page so one Back leaves the scanner, even without a camera.
struct QRScannerView: UIViewControllerRepresentable {
    let completion: (String) -> Void
    let failure: (String, String) -> Void
    func makeUIViewController(context: Context) -> QRScannerController { QRScannerController(completion: completion, failure: failure) }
    func updateUIViewController(_ controller: QRScannerController, context: Context) {}
    static func dismantleUIViewController(_ controller: QRScannerController, coordinator: ()) { controller.stop() }
}
final class QRScannerController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    private let capture = AVCaptureSession()
    private let queue = DispatchQueue(label: "mobile.ios.qr-camera")
    private let completion: (String) -> Void
    private let failure: (String, String) -> Void
    private var preview: AVCaptureVideoPreviewLayer?
    private var finished = false
    private var stopped = false // only touched on capture queue
    private var backgroundObserver: NSObjectProtocol?
    init(completion: @escaping (String) -> Void, failure: @escaping (String, String) -> Void) {
        self.completion = completion; self.failure = failure
        super.init(nibName: nil, bundle: nil)
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) is not supported") }
    override func viewDidLoad() {
        super.viewDidLoad()
        let preview = AVCaptureVideoPreviewLayer(session: capture)
        preview.videoGravity = .resizeAspectFill
        view.layer.addSublayer(preview); self.preview = preview
        backgroundObserver = NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            self?.finishFailure("error.camera_stopped", "background")
        }
        #if targetEnvironment(simulator)
        DispatchQueue.main.async { [weak self] in self?.finishFailure("error.camera_unavailable", "simulator") }
        #else
        // A device without video input has nothing to authorize. Image and paste
        // remain available even if AVFoundation cannot start a capture session.
        guard AVCaptureDevice.default(for: .video) != nil else {
            DispatchQueue.main.async { [weak self] in self?.finishFailure("error.camera_unavailable", "default_device") }
            return
        }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized: start()
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
                DispatchQueue.main.async { if granted { self?.start() } else { self?.finishFailure("error.camera_unavailable", "permission") } }
            }
        default:
            DispatchQueue.main.async { [weak self] in self?.finishFailure("error.camera_unavailable", "permission") }
        }
        #endif
    }
    override func viewDidLayoutSubviews() { super.viewDidLayoutSubviews(); preview?.frame = view.bounds }
    private func start() {
        guard !finished else { return }
        queue.async {
            guard !self.stopped else { return }
            var stage = "default_device"
            do {
                guard let camera = AVCaptureDevice.default(for: .video) else { throw PlatformFailure.mediaUnavailable }
                stage = "device_input"
                let input = try AVCaptureDeviceInput(device: camera)
                let output = AVCaptureMetadataOutput()
                self.capture.beginConfiguration()
                stage = "add_input"
                guard self.capture.canAddInput(input) else {
                    self.capture.commitConfiguration(); throw PlatformFailure.mediaUnavailable
                }
                self.capture.addInput(input)
                stage = "add_metadata_output"
                guard self.capture.canAddOutput(output) else {
                    self.capture.commitConfiguration(); throw PlatformFailure.mediaUnavailable
                }
                self.capture.addOutput(output)
                output.setMetadataObjectsDelegate(self, queue: .main)
                self.capture.commitConfiguration()
                stage = "qr_metadata_type"
                guard output.availableMetadataObjectTypes.contains(.qr) else {
                    throw PlatformFailure.mediaUnavailable
                }
                output.metadataObjectTypes = [.qr]
                self.capture.startRunning()
            } catch {
                let reason = stage
                DispatchQueue.main.async { self.finishFailure("error.camera_unavailable", reason) }
            }
        }
    }
    private func finishFailure(_ key: String, _ reason: String) {
        guard !finished else { return }
        stop()
        failure(key, reason)
    }
    func stop() {
        finished = true
        queue.async { self.stopped = true; self.capture.stopRunning() }
    }
    func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput metadataObjects: [AVMetadataObject], from connection: AVCaptureConnection) {
        guard !finished, let value = metadataObjects.compactMap({ ($0 as? AVMetadataMachineReadableCodeObject)?.stringValue }).first else { return }
        stop(); completion(value)
    }
    deinit { if let backgroundObserver { NotificationCenter.default.removeObserver(backgroundObserver) } }
}
