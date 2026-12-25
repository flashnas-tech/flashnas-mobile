import Foundation
import MobileShared

/// Presentation inputs only. Common code owns source and selection equality.
public struct RemoteFileSelectionSource {
    fileprivate let shared: ClientFileSelectionSource

    public init(account: ClientAccount, presentation: String, directory: String, documents: Bool, includeHidden: Bool) {
        shared = ClientFileSelectionSource(
            scope: AccountScope(server: ServerIdentity(deviceId: account.deviceID), userId: account.userID),
            generation: account.generation.uuidString, local: account.offline,
            presentation: presentation, directory: directory,
            category: documents ? "documents" : "all", includeHidden: includeHidden)
    }

    fileprivate init(_ value: ClientFileSelectionSource) { shared = value }

    public func matches(_ other: RemoteFileSelectionSource) -> Bool {
        ClientFileSelections.shared.sameSource(first: shared, second: other.shared)
    }
}

/// The fields observed at selection time; this is not a persistent object reference.
public struct RemoteSelectedFile {
    fileprivate let shared: ClientFileSelectionItem
    public var id: String { shared.observedId }
    public var path: String { shared.path }
    public var name: String { shared.name }
    public var directory: Bool { shared.directory }

    public init(_ node: RemoteNode) {
        shared = ClientFileSelectionItem(observedId: node.id, path: node.path, name: node.name, directory: node.directory)
    }

    fileprivate init(_ value: ClientFileSelectionItem) { shared = value }
}

/// An immutable confirmation receipt. Retain it across the picker instead of consulting the latest page.
public struct RemoteFileSelectionReceipt {
    fileprivate let shared: ClientFileSelectionSnapshot
    public var source: RemoteFileSelectionSource { RemoteFileSelectionSource(shared.owner.source) }
    public var items: [RemoteSelectedFile] { shared.items.map { RemoteSelectedFile($0) } }
    public var count: Int { Int(shared.count) }

    public init(source: RemoteFileSelectionSource, selection: UUID, items: [RemoteSelectedFile]) throws {
        do {
            shared = try ClientFileSelections.shared.capture(
                owner: ClientFileSelectionOwner(source: source.shared, selection: selection.uuidString),
                items: items.map(\.shared))
        } catch { throw clientError(error) }
    }

    private init(_ value: ClientFileSelectionSnapshot) { shared = value }

    public func matchesSelection(_ other: RemoteFileSelectionReceipt) -> Bool {
        ClientFileSelections.shared.sameSelection(first: shared.owner, second: other.shared.owner)
    }

    /// Creates the next local selection value without changing an already captured confirmation.
    public func replacing(items: [RemoteSelectedFile]) throws -> RemoteFileSelectionReceipt {
        do {
            return RemoteFileSelectionReceipt(try ClientFileSelections.shared.capture(
                owner: shared.owner, items: items.map(\.shared)))
        } catch { throw clientError(error) }
    }

    public func toggling(_ item: RemoteSelectedFile, selection: UUID) throws -> RemoteFileSelectionReceipt {
        do {
            return RemoteFileSelectionReceipt(try ClientFileSelections.shared.toggle(
                receipt: shared, item: item.shared, selection: selection.uuidString))
        } catch { throw clientError(error) }
    }

    public func togglingLoaded(_ items: [RemoteSelectedFile], selection: UUID) throws -> RemoteFileSelectionReceipt {
        do {
            return RemoteFileSelectionReceipt(try ClientFileSelections.shared.toggleLoaded(
                receipt: shared, loaded: items.map(\.shared), selection: selection.uuidString))
        } catch { throw clientError(error) }
    }

    /// nil means expired; a zero-count receipt means a valid terminal result with no selected remainder.
    public func remaining(current: RemoteFileSelectionReceipt, result: ClientFileBatchResult) throws -> RemoteFileSelectionReceipt? {
        do {
            let rows = result.items.map { FileBatchItem(path: $0.path, status: $0.status, code: $0.code, result: $0.result) }
            guard let value = try ClientFileSelections.shared.remaining(
                receipt: shared, currentOwner: current.shared.owner, result: FileBatchResult(items: rows)) else { return nil }
            return RemoteFileSelectionReceipt(value)
        } catch { throw clientError(error) }
    }
}
