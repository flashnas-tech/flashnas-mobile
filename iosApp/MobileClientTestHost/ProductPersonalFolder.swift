import Foundation

/// Cold background launch and every scene join the same in-flight preparation.
/// A cancelled observer can stop waiting for state without cancelling this work.
@MainActor
final class ProductStartupPreparation {
    private var task: Task<Void, Never>?

    func run(ready: Bool, failed: Bool, retry: Bool = false,
             _ prepare: @escaping @MainActor () async -> Void) async {
        if let task { await task.value; return }
        guard !Task.isCancelled, !ready, !failed || retry else { return }
        let work = Task {
            defer { self.task = nil }
            await prepare()
        }
        task = work
        await work.value
    }
}

/// Account selection and form lifetime are separate. A new login to the same
/// account also starts a different session.
struct ProductConnectionRequest: Equatable {
    let owner: UUID
    let generation: UUID
    let session: UUID?

    static func matchesDevice(_ actual: String?, expected: String?, candidate: String?) -> Bool {
        guard let actual, !actual.isEmpty else { return false }
        return (expected == nil || expected == actual) && (candidate == nil || candidate == actual)
    }
}

/// Transient presentation state of the first-account form. Only bootstrap can
/// settle an unknown result. A successful creation never offers another write.
enum ProductRegistrationRecovery: Equatable {
    case idle, checkingRegistration, checkingLogin, loginOnly

    var needsRefresh: Bool { self == .checkingRegistration || self == .checkingLogin }

    mutating func accept(step: String) -> Bool {
        guard ["REGISTER", "LOGIN", "SETUP_UNAVAILABLE"].contains(step) else { return false }
        if self == .checkingLogin || self == .loginOnly {
            guard step == "LOGIN" else { self = .checkingLogin; return false }
            self = .loginOnly
        } else if self == .checkingRegistration {
            self = step == "LOGIN" ? .loginOnly : .idle
        }
        return true
    }

    /// One explicit submission may create and then sign in once. A lost reply
    /// or failed sign-in can only be followed by a read on the same target.
    @MainActor
    func submit<Session>(check: () throws -> Void, update: (Self) -> Void,
                         register: () async throws -> Void, login: () async throws -> Session,
                         refresh: () async throws -> Void) async throws -> Session? {
        try check()
        if needsRefresh {
            try await refresh()
            return nil
        }
        guard self == .idle else { return nil }
        update(.checkingRegistration)
        do {
            try await register()
            try check()
            update(.checkingLogin)
            let session = try await login()
            try check()
            return session
        } catch {
            try check()
            try await refresh()
            throw error
        }
    }
}

/// A server path is opaque on iOS. The selected directory has a different
/// meaning in each mode, so switching always requires an explicit selection.
struct ProductPersonalFolder {
    enum Mode { case create, existing }
    enum Destination: Equatable {
        case create(parent: String, name: String)
        case existing(root: String)
    }

    var mode: Mode = .create {
        didSet { if mode != oldValue { selectedPath = nil } }
    }
    var name: String
    private(set) var selectedPath: String?

    init(name: String) { self.name = name }

    mutating func select(_ path: String) {
        selectedPath = path.isEmpty ? nil : path
    }

    var destination: Destination? {
        guard let path = selectedPath else { return nil }
        switch mode {
        case .create:
            guard !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
            return .create(parent: path, name: name)
        case .existing:
            return .existing(root: path)
        }
    }
}
