import Foundation

/// Isolated first-run presentation tests. No account, service, device or network.
@main
struct FirstContactTests {
    @MainActor static func main() async {
        let startup = ProductStartupPreparation()
        var calls = 0
        var release: CheckedContinuation<Void, Never>?
        let observer = Task {
            await startup.run(ready: false, failed: false) {
                calls += 1
                await withCheckedContinuation { release = $0 }
                precondition(!Task.isCancelled)
            }
        }
        while release == nil { await Task.yield() }
        observer.cancel()
        // A foreground observer joins before the background/launch work ends.
        Task { @MainActor in release?.resume() }
        await startup.run(ready: false, failed: false) { preconditionFailure("duplicate preparation") }
        await observer.value
        precondition(calls == 1)
        // A completed attempt must release the slot for explicit retry after a failure.
        await startup.run(ready: false, failed: true) { preconditionFailure("implicit retry") }
        await startup.run(ready: false, failed: true, retry: true) { calls += 1 }
        await startup.run(ready: true, failed: false, retry: true) { preconditionFailure("already ready") }
        precondition(calls == 2)

        let form = UUID(), generation = UUID(), session = UUID()
        let original = ProductConnectionRequest(owner: form, generation: generation, session: session)
        precondition(original == ProductConnectionRequest(owner: form, generation: generation, session: session))
        precondition(original != ProductConnectionRequest(owner: UUID(), generation: generation, session: session))
        precondition(original != ProductConnectionRequest(owner: form, generation: UUID(), session: session))
        precondition(original != ProductConnectionRequest(owner: form, generation: generation, session: UUID()))
        precondition(original != ProductConnectionRequest(owner: form, generation: generation, session: nil))
        precondition(ProductConnectionRequest.matchesDevice("A", expected: nil, candidate: nil))
        precondition(ProductConnectionRequest.matchesDevice("A", expected: "A", candidate: "A"))
        precondition(!ProductConnectionRequest.matchesDevice(nil, expected: nil, candidate: nil))
        precondition(!ProductConnectionRequest.matchesDevice("", expected: nil, candidate: nil))
        precondition(!ProductConnectionRequest.matchesDevice("B", expected: "A", candidate: "B"))
        precondition(!ProductConnectionRequest.matchesDevice("B", expected: nil, candidate: "A"))

        var lostReply = ProductRegistrationRecovery.checkingRegistration
        precondition(lostReply.needsRefresh)
        precondition(!lostReply.accept(step: "UNKNOWN") && lostReply.needsRefresh)
        precondition(lostReply.accept(step: "REGISTER") && lostReply == .idle)
        lostReply = .checkingRegistration
        precondition(lostReply.accept(step: "LOGIN") && lostReply == .loginOnly)
        precondition(!lostReply.accept(step: "REGISTER") && lostReply.needsRefresh)
        precondition(lostReply.accept(step: "LOGIN") && !lostReply.needsRefresh)
        var failedLogin = ProductRegistrationRecovery.checkingLogin
        precondition(failedLogin.needsRefresh)
        for step in ["REGISTER", "SETUP_UNAVAILABLE", "REGISTER"] {
            precondition(!failedLogin.accept(step: step) && failedLogin.needsRefresh)
        }
        precondition(failedLogin.accept(step: "LOGIN") && failedLogin == .loginOnly)
        precondition(failedLogin.accept(step: "LOGIN") && !failedLogin.needsRefresh)
        await checkSubmission()
        print("First launch, connection ownership, identity and registration recovery checks passed")
    }

    private enum Failure: Error { case lostReply, signIn, read, stale }

    @MainActor private static func checkSubmission() async {
        var state = ProductRegistrationRecovery.idle
        var events = [String]()
        var current = true
        func submit(failure: Failure? = nil, step: String? = nil, leaveAfter: String? = nil) async throws -> Int? {
            try await state.submit(check: {
                guard current else { throw Failure.stale }
            }, update: { state = $0 }, register: {
                precondition(state == .checkingRegistration)
                events.append("register")
                if leaveAfter == "register" { current = false }
                if failure == .lostReply { throw Failure.lostReply }
            }, login: {
                precondition(state == .checkingLogin)
                events.append("login")
                if leaveAfter == "login" { current = false }
                if failure == .signIn { throw Failure.signIn }
                return 1
            }, refresh: {
                events.append("bootstrap")
                guard let step, state.accept(step: step) else { throw Failure.read }
            })
        }

        do {
            _ = try await submit(failure: .lostReply)
            preconditionFailure("unconfirmed write")
        } catch { precondition(error as? Failure == .read) }
        precondition(state == .checkingRegistration && events == ["register", "bootstrap"])
        for _ in 0..<2 {
            do { _ = try await submit(); preconditionFailure("read failed") }
            catch { precondition(error as? Failure == .read) }
        }
        let refreshed = try! await submit(step: "LOGIN")
        precondition(refreshed == nil && state == .loginOnly)
        precondition(events == ["register", "bootstrap", "bootstrap", "bootstrap", "bootstrap"])
        _ = try! await submit()
        precondition(events.count == 5)

        state = .idle; events = []
        do { _ = try await submit(failure: .signIn, step: "REGISTER"); preconditionFailure("already created") }
        catch { precondition(error as? Failure == .read) }
        precondition(state == .checkingLogin && events == ["register", "login", "bootstrap"])
        _ = try! await submit(step: "LOGIN")
        precondition(state == .loginOnly && events == ["register", "login", "bootstrap", "bootstrap"])

        state = .idle; events = []
        do { _ = try await submit(failure: .signIn, step: "LOGIN"); preconditionFailure("automatic sign-in failed") }
        catch { precondition(error as? Failure == .signIn) }
        precondition(state == .loginOnly && events == ["register", "login", "bootstrap"])
        for stage in ["register", "login"] {
            state = .idle; events = []; current = true
            do { _ = try await submit(leaveAfter: stage); preconditionFailure("late session") }
            catch { precondition(error as? Failure == .stale) }
            precondition(events == (stage == "register" ? ["register"] : ["register", "login"]))
        }
        state = .idle; events = []; current = true
        let session = try! await submit()
        precondition(session == 1 && events == ["register", "login"])
    }
}
