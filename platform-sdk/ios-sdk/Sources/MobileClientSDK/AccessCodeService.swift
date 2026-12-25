import Foundation
import MobileShared

public struct AccessCodeFields {
    public let imported: NasConnectionImport?
    public let accessName: String
    public let accessCode: String
    public let directURL: String
    public let userName: String
    public let password: String
}

/// Flutter-compatible login/invite parsing. Decoding only fills the form; it never logs in automatically.
public enum AccessCodeService {
    public static func parse(_ raw: String, connectionCardOnly: Bool = false) throws -> AccessCodeFields {
        do {
            let value = connectionCardOnly
                ? try NasConnectionLinks.shared.parse(text: raw)
                : try IosClientAddresses.shared.parseAccess(raw: raw)
            return AccessCodeFields(imported: value.imported, accessName: value.accessName, accessCode: value.accessCode, directURL: value.directURL,
                                    userName: value.userName, password: value.password)
        } catch { throw clientError(error) }
    }
    public static func recognize(_ url: URL) async throws -> String {
        do { return try await IosMediaPresentation.shared.recognizeQR(url: url) }
        catch { throw clientError(error) }
    }
}
