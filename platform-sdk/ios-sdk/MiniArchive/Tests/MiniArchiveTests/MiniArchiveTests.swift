import XCTest
import CryptoKit
import ZIPFoundation
@testable import MiniArchive
final class MiniArchiveTests: XCTestCase {
    func testVerifiedExtractionAndRejectedInputsLeaveNoActivation() throws {
        let data = Data("hello".utf8)
        let hash = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
        let archive = try Archive(accessMode: .create)
        try archive.addEntry(with: "index.html", type: .file, uncompressedSize: Int64(data.count), compressionMethod: .deflate) { at, count in data.subdata(in: Int(at)..<Int(at)+count) }
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        try MiniArchive.extract(try XCTUnwrap(archive.data), files: [MiniArchiveFile(path: "index.html", size: 5, sha256: hash)], to: root)
        XCTAssertEqual(try Data(contentsOf: root.appendingPathComponent("index.html")), data)
        for file in [MiniArchiveFile(path: "../escape", size: 5, sha256: hash),
                     MiniArchiveFile(path: "index.html", size: 4, sha256: hash),
                     MiniArchiveFile(path: "index.html", size: 5, sha256: String(repeating: "0", count: 64)),
                     MiniArchiveFile(path: "missing.html", size: 5, sha256: hash)] {
            XCTAssertThrowsError(try MiniArchive.extract(try XCTUnwrap(archive.data), files: [file], to: root.appendingPathComponent(UUID().uuidString)))
        }
        XCTAssertFalse(FileManager.default.fileExists(atPath: root.appendingPathComponent("active.json").path))
    }
}
