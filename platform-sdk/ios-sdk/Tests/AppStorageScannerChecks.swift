import Foundation

/// Run with AppStorageScanner.swift via swiftc; fixtures are preserved under the provided new folder.
@main struct AppStorageScannerChecks {
    static func main() throws {
        let fm = FileManager.default
        let output = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
        precondition(!fm.fileExists(atPath: output.path))
        let root = output.appendingPathComponent("container", isDirectory: true)
        try fm.createDirectory(at: root, withIntermediateDirectories: true)
        for (path, bytes) in [("Library/accounts/one/db-wal", 11), ("Library/accounts/two/offline/content", 23), ("tmp/work.partial", 37), ("Library/Caches/shared", 41), ("Library/logs/run.jsonl", 53)] {
            let file = root.appendingPathComponent(path)
            try fm.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            try Data(repeating: 1, count: bytes).write(to: file)
        }
        let external = output.appendingPathComponent("external")
        try Data(repeating: 1, count: 1000).write(to: external)
        try fm.createSymbolicLink(at: root.appendingPathComponent("external-link"), withDestinationURL: external)
        try fm.linkItem(at: root.appendingPathComponent("Library/Caches/shared"), to: root.appendingPathComponent("hardlink"))
        try fm.createSymbolicLink(at: root.appendingPathComponent("directory-link"), withDestinationURL: output)
        var checks: [[String: Any]] = []
        func record(_ id: String, _ passed: Bool) {
            checks.append(["id": id, "passed": passed]); precondition(passed, id)
        }
        let total = try AppStorageScanner.dataBytes(root: root) {}
        record("ALL-ACCOUNTS-WAL-LOGS-WORK-AND-SYMLINK-HARDLINK", total == 165)
        var visits = 0
        do {
            _ = try AppStorageScanner.dataBytes(root: root) { visits += 1; if visits == 3 { throw CancellationError() } }
            record("CANCELLATION", false)
        } catch is CancellationError { record("CANCELLATION", true) }
        do {
            _ = try AppStorageScanner.dataBytes(root: root.appendingPathComponent("missing")) {}
            record("MISSING-ROOT-NOT-ZERO", false)
        } catch { record("MISSING-ROOT-NOT-ZERO", true) }
        let blocked = root.appendingPathComponent("unreadable")
        try fm.createDirectory(at: blocked, withIntermediateDirectories: false)
        try Data(repeating: 1, count: 101).write(to: blocked.appendingPathComponent("secret"))
        try fm.setAttributes([.posixPermissions: 0], ofItemAtPath: blocked.path)
        do {
            _ = try AppStorageScanner.dataBytes(root: root) {}
            try fm.setAttributes([.posixPermissions: 0o700], ofItemAtPath: blocked.path)
            record("UNREADABLE-NOT-ZERO", false)
        } catch {
            try fm.setAttributes([.posixPermissions: 0o700], ofItemAtPath: blocked.path)
            record("UNREADABLE-NOT-ZERO", true)
        }
        record("READ-ONLY", try Data(contentsOf: external).count == 1000 && AppStorageScanner.dataBytes(root: root) {} == total + 101)
        let data = try JSONSerialization.data(withJSONObject: ["checks":checks,"passed":true], options:[.prettyPrinted,.sortedKeys])
        try data.write(to: output.appendingPathComponent("result.json"))
        print(String(decoding:data,as:UTF8.self))
    }
}
