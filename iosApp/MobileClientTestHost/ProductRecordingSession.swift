import Foundation
import UniformTypeIdentifiers

struct ProductDownload:Identifiable {
    let session: UUID
    let id:String;let name:String;let path:String
    var state:String;var file:URL?;var backup:Bool = false;var photoAlbum:String? = nil;var rawState:String="";var amount:String?=nil;var failure:String?=nil;var fraction:Double = -1;var kind:String="download"
}

/// The details sheet may finish dismissing after a refresh, removal or account switch.
/// Pin the committed file and the originating session until presentation.
struct ProductDownloadResult: Identifiable {
    let id = UUID()
    let taskID: String
    let file: URL
    let session: UUID

    init?(_ task: ProductDownload, session: UUID?) {
        guard let session, task.session == session, task.kind == "download", task.state == "finished",
              let file = task.file, file.isFileURL else { return nil }
        self.session = session
        taskID = task.id
        self.file = file
    }

    func matches(_ task: ProductDownload?, current: UUID?) -> Bool {
        guard let task, current == session, task.session == session, task.id == taskID, task.file == file else { return false }
        return task.kind == "download" && task.state == "finished"
    }

    var readable: Bool {
        // The URL may cache resource values from before the details sheet dismissed.
        let files = FileManager.default
        let type = (try? files.attributesOfItem(atPath: file.path))?[.type] as? FileAttributeType
        return type == .typeRegular && files.isReadableFile(atPath: file.path)
    }

    var movie: Bool { UTType(filenameExtension: file.pathExtension)?.conforms(to: .movie) == true }
}

/// A temporary loss of connectivity must not discard a previously opened, account-bound player.
enum ProductRecordingSession: Equatable {
    case other
    case unavailable
    case authorized(UUID)

    init(id: String, flashNAS: Bool, generation: UUID?, offline: Bool,
         authenticationRequired: Bool, needsPasswordChange: Bool) {
        guard flashNAS, id == "nvr" else { self = .other; return }
        guard let generation, !offline, !authenticationRequired, !needsPasswordChange else {
            self = .unavailable
            return
        }
        self = .authorized(generation)
    }

    func canOpen(current: UUID?) -> Bool {
        switch self {
        case .other: return true
        case .unavailable: return false
        case .authorized(let generation): return generation == current
        }
    }

    func retains(openedBy: UUID?, current: UUID?) -> Bool {
        guard case .authorized(let generation) = self else { return false }
        return generation == openedBy && generation == current
    }
}
