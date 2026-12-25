import Foundation

/// IOS-FN-07. Compile with ProductRecordingSession.swift.
@main
struct RecordingSessionTests {
    static func main() {
        let owner = UUID(), other = UUID()
        func state(_ account: UUID?, id: String = "nvr", flash: Bool = true, offline: Bool = false,
                   reauth: Bool = false, password: Bool = false) -> ProductRecordingSession {
            ProductRecordingSession(id: id, flashNAS: flash, generation: account, offline: offline,
                                    authenticationRequired: reauth, needsPasswordChange: password)
        }
        let active = state(owner)
        precondition(active.canOpen(current: owner))
        precondition(active.retains(openedBy: owner, current: owner))
        precondition(!active.retains(openedBy: nil, current: owner))
        precondition(!active.retains(openedBy: other, current: owner))
        precondition(!active.retains(openedBy: owner, current: other))
        precondition(!active.retains(openedBy: owner, current: nil))
        precondition(!active.canOpen(current: other))
        precondition(!active.canOpen(current: nil))
        for blocked in [state(nil), state(owner, offline: true), state(owner, reauth: true), state(owner, password: true)] {
            precondition(!blocked.canOpen(current: owner))
            precondition(!blocked.retains(openedBy: owner, current: owner))
        }
        for unmodified in [state(owner, id: "download"), state(owner, flash: false)] {
            precondition(unmodified == .other)
            precondition(!unmodified.retains(openedBy: owner, current: owner))
        }
        // IOS-FN-03. Only an unchanged, completed task owned by this session
        // can hand a committed local movie to the replayable preview.
        var task = ProductDownload(session: owner, id: "one", name: "clip.MP4", path: "/recordings",
                                   state: "finished", file: URL(fileURLWithPath: "/fixture/clip.MP4"))
        let result = ProductDownloadResult(task, session: owner)!
        precondition(result.movie && result.matches(task, current: owner))
        precondition(ProductDownloadResult(task, session: owner)?.id != result.id)
        let duplicate = ProductDownload(session: other, id: task.id, name: task.name, path: task.path,
                                        state: task.state, file: task.file)
        precondition(ProductDownloadResult(task, session: other) == nil)
        precondition(!result.matches(duplicate, current: owner) && !result.matches(duplicate, current: other))
        precondition(ProductDownloadResult(duplicate, session: other)?.matches(duplicate, current: other) == true)
        precondition(!result.matches(nil, current: owner) && !result.matches(task, current: other))
        precondition(!result.matches(task, current: nil) && ProductDownloadResult(task, session: nil) == nil)
        task.state = "running"
        precondition(!result.matches(task, current: owner) && ProductDownloadResult(task, session: owner) == nil)
        task.state = "finished"; task.kind = "backup"
        precondition(!result.matches(task, current: owner) && ProductDownloadResult(task, session: owner) == nil)
        task.kind = "download"; task.file = URL(fileURLWithPath: "/fixture/replacement.mov")
        precondition(!result.matches(task, current: owner) && ProductDownloadResult(task, session: owner)?.movie == true)
        task.file = URL(fileURLWithPath: "/fixture/photo.jpg")
        precondition(ProductDownloadResult(task, session: owner)?.movie == false)
        task.file = URL(string: "https://example.invalid/movie.mp4")
        precondition(ProductDownloadResult(task, session: owner) == nil)
        task.file = nil
        precondition(ProductDownloadResult(task, session: owner) == nil)

        // A readable directory, symlink or removed file is not a committed movie.
        let files = FileManager.default
        let directory = files.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try! files.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? files.removeItem(at: directory) }
        task.file = directory
        precondition(ProductDownloadResult(task, session: owner)?.readable == false)
        let file = directory.appendingPathComponent("local.mov")
        try! Data([1]).write(to: file)
        task.file = file
        let committed = ProductDownloadResult(task, session: owner)!
        precondition(committed.readable)
        let link = directory.appendingPathComponent("link.mov")
        try! files.createSymbolicLink(at: link, withDestinationURL: file)
        task.file = link
        precondition(ProductDownloadResult(task, session: owner)?.readable == false)
        try! files.removeItem(at: file)
        precondition(!committed.readable)
        print("IOS-FN-07 recording session checks passed")
        print("IOS-FN-03 download result routing checks passed")
    }
}
