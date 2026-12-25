import Foundation

/// One document picker result, valid only for the page and session that requested it.
struct ProductActivationFile: Equatable, Sendable {
    let id = UUID()
    let url: URL
    let session: UUID

    /// Keep the file and its security scope off the main actor. KMP validates the envelope.
    nonisolated func read() async throws -> String {
        try Task.checkCancellation()
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        let byteLimit = 16_384
        var data = Data()
        while data.count <= byteLimit {
            try Task.checkCancellation()
            guard let chunk = try handle.read(upToCount: byteLimit + 1 - data.count), !chunk.isEmpty else { break }
            data.append(chunk)
        }
        try Task.checkCancellation()
        guard (1...byteLimit).contains(data.count), let source = String(data: data, encoding: .utf8) else {
            throw CocoaError(.fileReadCorruptFile)
        }
        return source
    }
}
