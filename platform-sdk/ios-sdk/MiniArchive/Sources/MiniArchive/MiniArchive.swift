import Foundation
import CryptoKit
import ZIPFoundation

public struct MiniArchiveFile {
    public let path: String
    public let size: Int
    public let sha256: String
    public init(path: String, size: Int, sha256: String) { self.path = path; self.size = size; self.sha256 = sha256 }
}
public enum MiniArchiveError: Error { case invalidArchive }
public enum MiniArchive {
    public static func extract(_ data: Data, files: [MiniArchiveFile], to root: URL) throws {
        guard !files.isEmpty, files.count <= 128, files.reduce(0, { $0 + max(0, $1.size) }) <= 12_582_912,
              data.count <= 16_777_216, Set(files.map(\.path)).count == files.count else { throw MiniArchiveError.invalidArchive }
        var expected: [String: MiniArchiveFile] = [:]
        for file in files {
            guard file.size > 0, file.size <= 4_194_304,
                  file.path.range(of: #"^[A-Za-z0-9_-][A-Za-z0-9_.-]*(/[A-Za-z0-9_-][A-Za-z0-9_.-]*)*$"#, options: .regularExpression) != nil,
                  file.sha256.range(of: #"^[a-f0-9]{64}$"#, options: .regularExpression) != nil else { throw MiniArchiveError.invalidArchive }
            expected[file.path] = file
        }
        let archive = try Archive(data: data, accessMode: .read)
        var seen: Set<String> = []
        for entry in archive {
            try Task.checkCancellation()
            guard entry.type == .file, let file = expected[entry.path], entry.uncompressedSize == file.size,
                  seen.insert(entry.path).inserted else { throw MiniArchiveError.invalidArchive }
            var bytes = Data()
            _ = try archive.extract(entry, bufferSize: 16_384) { chunk in
                try Task.checkCancellation()
                guard bytes.count + chunk.count <= file.size else { throw MiniArchiveError.invalidArchive }
                bytes.append(chunk)
            }
            guard bytes.count == file.size, SHA256.hash(data: bytes).map({ String(format: "%02x", $0) }).joined() == file.sha256 else { throw MiniArchiveError.invalidArchive }
            let output = root.appendingPathComponent(file.path)
            try FileManager.default.createDirectory(at: output.deletingLastPathComponent(), withIntermediateDirectories: true)
            try bytes.write(to: output, options: .withoutOverwriting)
        }
        guard seen == Set(expected.keys) else { throw MiniArchiveError.invalidArchive }
    }
}
