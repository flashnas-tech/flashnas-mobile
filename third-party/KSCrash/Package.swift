// swift-tools-version:5.9
// Recording subset with explicit minimal-capture adapter patch of KSCrash 2.6.1; provenance in UPSTREAM.json.
import PackageDescription
let package = Package(name: "KSCrash", platforms: [.iOS(.v12)], products: [
    .library(name: "Recording", targets: ["KSCrashRecording"]),
    .library(name: "RecordingCore", targets: ["KSCrashRecordingCore"])
], targets: [
    .target(name: "KSCrashCore", resources: [.copy("Resources/PrivacyInfo.xcprivacy")], cSettings: [.define("KSLogger_Level", to: "0")]),
    .target(name: "KSCrashRecordingCore", dependencies: ["KSCrashCore"], resources: [.copy("Resources/PrivacyInfo.xcprivacy")], cSettings: [.define("KSLogger_Level", to: "0")]),
    .target(name: "KSCrashRecording", dependencies: ["KSCrashRecordingCore", "KSCrashCore"], resources: [.copy("Resources/PrivacyInfo.xcprivacy")], cSettings: [.define("RECALQUERA_MINIMAL_CAPTURE"), .define("KSLogger_Level", to: "0"), .headerSearchPath("."), .headerSearchPath("Monitors"), .headerSearchPath("../KSCrashRecordingCore/include")], cxxSettings: [.headerSearchPath("."), .headerSearchPath("Monitors"), .headerSearchPath("../KSCrashRecordingCore/include")])
], cxxLanguageStandard: .gnucxx11)
