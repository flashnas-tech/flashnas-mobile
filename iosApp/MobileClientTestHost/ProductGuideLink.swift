import Foundation

/// Both help entries resolve the current language at presentation time.
enum ProductGuideLink {
    static func resolve(brand: [String: Any]?, language: String) -> URL? {
        guard let raw = brand?["userGuideUrl"] as? String, !raw.isEmpty,
              var parts = URLComponents(string: raw) else { return nil }
        if let available = brand?["userGuideLanguages"] as? [String], available.contains(language) {
            return parts.url?.appendingPathComponent(language, isDirectory: true)
        }
        parts.queryItems = [URLQueryItem(name: "lang", value: language)]
        return parts.url
    }
}
