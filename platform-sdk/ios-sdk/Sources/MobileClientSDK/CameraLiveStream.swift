import Foundation
import Network
import MobileShared

/// AVPlayer requests HLS playlists and segments separately. Keep authentication and
/// route selection in the account-bound reader, including for each playlist refresh.
@MainActor
final class CameraLiveStream {
    let source: IosCameraLiveSource
    private let listener: NWListener
    private let prefix = "/" + UUID().uuidString + "/"
    private var connections = [ObjectIdentifier: NWConnection]()
    private var closed = false

    init(source: IosCameraLiveSource) throws {
        self.source = source
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
        listener = try NWListener(using: parameters)
    }

    func start(ready: @escaping (URL) -> Void, failed: @escaping () -> Void) {
        listener.stateUpdateHandler = { [weak self] state in
            Task { @MainActor in
                guard let self, !self.closed else { return }
                switch state {
                case .ready:
                    if let port = self.listener.port,
                       let url = URL(string: "http://127.0.0.1:\(port.rawValue)\(self.prefix)index.m3u8") {
                        ready(url)
                    } else { failed() }
                case .failed: failed()
                default: break
                }
            }
        }
        listener.newConnectionHandler = { [weak self] connection in
            Task { @MainActor in
                guard let self, !self.closed, self.connections.count < 12 else { connection.cancel(); return }
                self.connections[ObjectIdentifier(connection)] = connection
                connection.start(queue: .main)
                self.receive(connection, Data())
                DispatchQueue.main.asyncAfter(deadline: .now() + 25) { [weak self, weak connection] in
                    if let connection { self?.finish(connection) }
                }
            }
        }
        listener.start(queue: .main)
    }

    private func finish(_ connection: NWConnection) {
        connections.removeValue(forKey: ObjectIdentifier(connection))
        connection.cancel()
    }

    private func receive(_ connection: NWConnection, _ pending: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 8192 - pending.count) { [weak self] chunk, _, ended, error in
            guard let self, !self.closed else { connection.cancel(); return }
            guard error == nil, let chunk, !chunk.isEmpty else { self.finish(connection); return }
            let bytes = pending + chunk
            guard let boundary = bytes.range(of: Data("\r\n\r\n".utf8)) else {
                if bytes.count < 8192 && !ended { self.receive(connection, bytes) } else { self.finish(connection) }
                return
            }
            let request = String(decoding: bytes[..<boundary.lowerBound], as: UTF8.self)
            let line = request.components(separatedBy: "\r\n")[0].split(separator: " ")
            guard line.count == 3, ["GET", "HEAD"].contains(line[0]), line[1].hasPrefix(self.prefix) else {
                self.respond(connection, status: "404 Not Found"); return
            }
            let name = String(line[1].dropFirst(self.prefix.count))
            let playlist = name == "index.m3u8"
            guard playlist || Self.isSegment(name) else { self.respond(connection, status: "404 Not Found"); return }
            Task {
                do {
                    let body = try await self.source.read(name: name)
                    guard !self.closed, self.connections[ObjectIdentifier(connection)] != nil else { return }
                    if playlist { try Self.validate(body) }
                    self.respond(connection, status: "200 OK", type: playlist ? "application/vnd.apple.mpegurl" : "video/mp2t",
                                 body: body, head: line[0] == "HEAD")
                } catch { self.respond(connection, status: "503 Service Unavailable") }
            }
        }
    }

    private static func isSegment(_ name: String) -> Bool {
        name.range(of: #"\Aindex[0-9]{1,16}\.ts\z"#, options: .regularExpression) != nil
    }

    // Only NAS-generated media playlists are supported. Validate before AVPlayer
    // sees a manifest so an absolute URL or a URI-bearing extension cannot escape.
    private static func validate(_ data: Data) throws {
        guard let text = String(data: data, encoding: .utf8) else { throw ClientFailure("invalid_response") }
        let lines = text.components(separatedBy: .newlines).filter { !$0.isEmpty }
        guard lines.first == "#EXTM3U", lines.contains(where: isSegment) else { throw ClientFailure("invalid_response") }
        for line in lines {
            if isSegment(line) || line == "#EXTM3U" || line == "#EXT-X-INDEPENDENT-SEGMENTS" || line == "#EXT-X-ENDLIST" { continue }
            let pattern = #"\A(?:#EXT-X-(?:VERSION|TARGETDURATION|MEDIA-SEQUENCE):[0-9]+|#EXTINF:[0-9]+(?:\.[0-9]+)?,)\z"#
            guard line.range(of: pattern, options: .regularExpression) != nil else { throw ClientFailure("invalid_response") }
        }
    }

    private func respond(_ connection: NWConnection, status: String, type: String = "text/plain", body: Data = Data(), head: Bool = false) {
        guard !closed, connections[ObjectIdentifier(connection)] != nil else { return }
        var response = Data("HTTP/1.1 \(status)\r\nContent-Type: \(type)\r\nContent-Length: \(body.count)\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".utf8)
        if !head { response.append(body) }
        connection.send(content: response, completion: .contentProcessed { [weak self] _ in self?.finish(connection) })
    }

    func close() {
        guard !closed else { return }
        closed = true
        listener.cancel()
        connections.values.forEach { $0.cancel() }
        connections.removeAll()
        source.close()
    }
}
