import Foundation
import MetricKit
import CryptoKit
import MobileShared
import NativeCrashCapture
import Darwin

/// MetricKit is asynchronous system diagnostics, not a fatal-signal handler or an uploader.
final class LocalCrashDiagnostics: NSObject, MXMetricManagerSubscriber {
    static let shared = LocalCrashDiagnostics()
    private let queue = DispatchQueue(label: "local-crash-import")
    private var started = false
    private let fm = FileManager.default
    private var root: URL {
        fm.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("mobile-client/app/diagnostics/crashes", isDirectory: true)
    }

    func start() {
        queue.async { [self] in
            guard !started else { return }
            do {
                var directory = root
                try fm.createDirectory(at: directory, withIntermediateDirectories: true)
                var values = URLResourceValues(); values.isExcludedFromBackup = true
                try directory.setResourceValues(values)
                started = true
                MXMetricManager.shared.add(self)
                consume(MXMetricManager.shared.pastDiagnosticPayloads)
                try prune()
                startNativeCapture()
#if DEBUG
                runDebugProbeIfRequested()
#endif
            } catch { /* no free-form error logging, no product failure */ }
        }
    }

    private func startNativeCapture() {
        let path = root.deletingLastPathComponent().appendingPathComponent("native-pending").path
        for pending in NativeCrashCapture.pending(atPath: path) {
            guard let id = pending["identifier"] as? String,
                  let record = pending["record"] as? [String: Any] else { continue }
            do {
                try publish(record)
                NativeCrashCapture.acknowledge(id, atPath: path)
            } catch { /* Keep pending record for the next healthy startup. */ }
        }
        var info = utsname(); uname(&info)
        let machineCapacity = MemoryLayout.size(ofValue: info.machine)
        let machine = withUnsafePointer(to: &info.machine) {
            $0.withMemoryRebound(to: CChar.self, capacity: machineCapacity) { String(cString: $0) }
        }
        let metadata: [String: Any] = [
            "platform": "ios", "source": "ios_native", "kind": "native_crash",
            "manufacturer": "Apple", "model": machine,
            "osVersion": ProcessInfo.processInfo.operatingSystemVersionString,
            "architecture": "arm64",
            "appVersion": Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "unknown",
            "build": Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "unknown"
        ]
        _ = NativeCrashCapture.install(atPath: path, metadata: metadata)
    }

    func didReceive(_ payloads: [MXDiagnosticPayload]) {
        queue.async { [self] in consume(payloads) }
    }

    private func consume(_ payloads: [MXDiagnosticPayload]) {
        for payload in payloads {
            guard payload.timeStampEnd.timeIntervalSince1970 * 1000 >= Date().timeIntervalSince1970 * 1000 - Double(CrashPolicy.shared.retentionMillis) else { continue }
            for diagnostic in payload.crashDiagnostics ?? [] {
                do {
                    // Only the call-stack JSON is parsed. Never serialize the complete diagnostic.
                    let frames = Self.frames(from: diagnostic.callStackTree.jsonRepresentation())
                    var row: [String: Any] = [
                        "platform": "ios", "source": "ios_metrickit", "kind": "system_crash",
                        "periodStartMs": Int64(payload.timeStampBegin.timeIntervalSince1970 * 1000),
                        "periodEndMs": Int64(payload.timeStampEnd.timeIntervalSince1970 * 1000),
                        "appVersion": diagnostic.applicationVersion,
                        "build": diagnostic.metaData.applicationBuildVersion,
                        "manufacturer": "Apple", "model": diagnostic.metaData.deviceType,
                        "osVersion": diagnostic.metaData.osVersion,
                        "architecture": diagnostic.metaData.platformArchitecture,
                        "frames": frames
                    ]
                    // Period bounds are not an exact crash timestamp. No invented occurredAtMs.
                    if let signal = diagnostic.signal { row["signal"] = signal }
                    if let type = diagnostic.exceptionType { row["errorType"] = "mach_\(type.intValue)" }
                    try publish(row)
                } catch { /* isolate invalid diagnostics */ }
            }
        }
        try? prune()
    }

    private static func frames(from data: Data) -> [[String: Any]] {
        guard let tree = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return [] }
        var output: [[String: Any]] = []
        var visited = 0
        func walk(_ value: [String: Any], _ depth: Int) {
            guard depth < 128, output.count < Int(CrashPolicy.shared.maxFrames), visited < 1024 else { return }
            visited += 1
            if let uuid = value["binaryUUID"] as? String,
               let offset = value["offsetIntoBinaryTextSegment"] as? NSNumber {
                output.append(["imageUuid": uuid, "offset": offset])
            }
            for frame in value["subFrames"] as? [[String: Any]] ?? [] { walk(frame, depth + 1) }
        }
        let stacks = tree["callStacks"] as? [[String: Any]] ?? []
        let crashed = stacks.filter { ($0["threadAttributed"] as? Bool) == true }
        for stack in (crashed.isEmpty ? stacks : crashed).prefix(16) {
            for frame in (stack["callStackRootFrames"] as? [[String: Any]] ?? []).prefix(128) { walk(frame, 0) }
        }
        return output
    }

    private func publish(_ fields: [String: Any]) throws {
        var row = fields
        row["reportId"] = "0000000000000000"
        row["receivedAtMs"] = 0
        let input = String(decoding: try JSONSerialization.data(withJSONObject: row, options: [.sortedKeys]), as: UTF8.self)
        guard let normalized = CrashPolicy.shared.normalize(input: input) else { throw CocoaError(.fileReadCorruptFile) }
        // Stable per diagnostic for replayed system payloads, never an installation identity.
        let id = SHA256.hash(data: Data(normalized.utf8)).map { String(format: "%02x", $0) }.joined()
        let file = root.appendingPathComponent(id + ".json")
        guard !fm.fileExists(atPath: file.path) else { return }
        row["reportId"] = id; row["receivedAtMs"] = Int64(Date().timeIntervalSince1970 * 1000)
        let finalInput = String(decoding: try JSONSerialization.data(withJSONObject: row), as: UTF8.self)
        guard let safe = CrashPolicy.shared.normalize(input: finalInput) else { throw CocoaError(.fileReadCorruptFile) }
        try Data(safe.utf8).write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    private func prune() throws {
        let files = try fm.contentsOfDirectory(at: root, includingPropertiesForKeys: [.fileSizeKey]).filter { $0.pathExtension == "json" }
        var metadata: [CrashFile] = []
        for file in files {
            let size = (try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            guard size > 0,
                  let data = try? Data(contentsOf: file),
                  let safe = CrashPolicy.shared.normalize(input: String(decoding: data, as: UTF8.self)),
                  let row = try? JSONSerialization.jsonObject(with: Data(safe.utf8)) as? [String: Any],
                  let received = row["receivedAtMs"] as? NSNumber else { continue }
            metadata.append(CrashFile(name: file.lastPathComponent, bytes: Int64(size), receivedAtMs: (row["testFixture"] as? Bool) == true ? received.int64Value : (row["periodEndMs"] as? NSNumber)?.int64Value ?? (row["occurredAtMs"] as? NSNumber)?.int64Value ?? received.int64Value))
        }
        let keep = Set(CrashPolicy.shared.keep(files: metadata, nowMs: Int64(Date().timeIntervalSince1970 * 1000)))
        for file in files where !keep.contains(file.lastPathComponent) { try fm.removeItem(at: file) }
    }

#if DEBUG
    // Explicit on-device test request, removed before fault injection. Never compiled into Release.
    private func runDebugProbeIfRequested() {
        let documents = fm.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let request = documents.appendingPathComponent("local-crash-probe.json")
        guard let data = try? Data(contentsOf: request),
              let row = try? JSONSerialization.jsonObject(with: data) as? [String: String],
              row["authorization"] == "local-crash-acceptance" else { return }
        try? fm.removeItem(at: request)
        if row["mode"] == "native-stderr", Bundle.main.bundleIdentifier == "tech.flashnas.test.syncacceptance" {
            // One-shot isolated synthetic fixture only, never a production diagnostic attachment.
            var output = fm.temporaryDirectory.appendingPathComponent("sync-native-stderr.txt")
            guard fm.createFile(atPath: output.path, contents: nil, attributes: [.posixPermissions: 0o600]) else { return }
            var values = URLResourceValues(); values.isExcludedFromBackup = true
            guard (try? output.setResourceValues(values)) != nil else { return }
            output.path.withCString { path in _ = freopen(path, "w", stderr) }
        } else if row["mode"] == "crash" {
            DispatchQueue.main.asyncAfter(deadline: .now() + 2) {
                fatalError("CRASH_PRIVATE_SENTINEL phone=15500001111 token=secret")
            }
        } else if row["mode"] == "objc" {
            DispatchQueue.main.asyncAfter(deadline: .now() + 2) { NSException(name: .init("ProbeException"), reason: "CRASH_PRIVATE_SENTINEL phone=15500001111 token=secret", userInfo: nil).raise() }
        } else if row["mode"] == "fixture" {
            let tree = """
            {"callStacks":[{"threadAttributed":true,"threadName":"CRASH_PRIVATE_SENTINEL","callStackRootFrames":[{"binaryUUID":"11111111-2222-3333-4444-555555555555","offsetIntoBinaryTextSegment":120,"binaryName":"/private/CRASH_PRIVATE_SENTINEL"}]}]}
            """
            do {
                let fixture: [String: Any] = ["platform": "ios", "source": "ios_metrickit", "kind": "system_crash",
                    "appVersion": "fixture", "build": "fixture", "model": "fixture", "osVersion": "fixture",
                    "testFixture": true, "periodStartMs": 100, "periodEndMs": 200,
                    "message": "CRASH_PRIVATE_SENTINEL", "frames": Self.frames(from: Data(tree.utf8))]
                try publish(fixture); try publish(fixture); try prune()
                let result = ["fixtureOnly": true, "completed": true, "excludedFromBackup": (try root.resourceValues(forKeys: [.isExcludedFromBackupKey])).isExcludedFromBackup == true]
                try JSONSerialization.data(withJSONObject: result).write(to: documents.appendingPathComponent("local-crash-probe-result.json"))
            } catch { }
        }
    }
#endif
}
