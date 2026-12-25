// swift-tools-version:5.9
import PackageDescription
let package = Package(
    name: "NativeCrashCapture",
    platforms: [.iOS(.v16)],
    products: [.library(name: "NativeCrashCapture", targets: ["NativeCrashCapture"])],
    dependencies: [.package(path: "../../../third-party/KSCrash")],
    targets: [.target(name: "NativeCrashCapture", dependencies: [
        .product(name: "Recording", package: "KSCrash"),
        .product(name: "RecordingCore", package: "KSCrash")
    ], linkerSettings: [.linkedLibrary("c++")])]
)
