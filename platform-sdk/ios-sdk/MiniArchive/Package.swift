// swift-tools-version:5.9
import PackageDescription
let package = Package(
    name: "MiniArchive", platforms: [.iOS(.v16), .macOS(.v13)],
    products: [.library(name: "MiniArchive", targets: ["MiniArchive"])],
    dependencies: [.package(url: "https://github.com/weichsel/ZIPFoundation.git", exact: "0.9.20")],
    targets: [.target(name: "MiniArchive", dependencies: ["ZIPFoundation"]),
              .testTarget(name: "MiniArchiveTests", dependencies: ["MiniArchive", "ZIPFoundation"])])
