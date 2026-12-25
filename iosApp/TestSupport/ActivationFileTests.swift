import Foundation

/// IOS-FN-05. Link with ProductActivationFile.swift as a standalone Swift test.
/// The generated text has no license value. JSON shape and receipts are checked by KMP.
@main
struct ActivationFileTests {
    enum Failure: Error { case wrongContent, acceptedInvalidFile, ignoredCancellation }

    static func main() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let input = ProductActivationFile(url: root.appendingPathComponent("sample.json"), session: UUID())
        let text = " \n[{\"fixture\":\"中文\"}]\r\n"
        let maximum = text + String(repeating: " ", count: 16_384 - text.utf8.count)
        for expected in ["{}", text, maximum] {
            try Data(expected.utf8).write(to: input.url)
            guard try await input.read() == expected else { throw Failure.wrongContent }
        }
        for invalid in [Data(), Data([0x80]), Data((maximum + " ").utf8)] {
            try invalid.write(to: input.url)
            do {
                _ = try await input.read()
                throw Failure.acceptedInvalidFile
            } catch let error as CocoaError where error.code == .fileReadCorruptFile {}
        }
        try Data(text.utf8).write(to: input.url)
        let task = Task {
            withUnsafeCurrentTask { $0?.cancel() }
            return try await input.read()
        }
        do {
            _ = try await task.value
            throw Failure.ignoredCancellation
        } catch is CancellationError {}
        print("IOS-FN-05 PASS 7 checks: object, unchanged UTF-8, 16384, empty, invalid UTF-8, 16385, cancelled")
    }
}
