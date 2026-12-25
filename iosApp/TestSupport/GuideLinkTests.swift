import Foundation

/// IOS-FN-02. Compile with ProductGuideLink.swift and pass the built .app path.
@main
struct GuideLinkTests {
    static func main() throws {
        let app = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
        let info = try plist(app.appendingPathComponent("Info.plist"))
        let brand = info["MobileClientBrand"] as! [String: Any]
        let base = brand["userGuideUrl"] as! String
        let locales = ["zh-Hans", "zh-Hant", "en", "de", "fr", "es", "pt-BR", "it",
                       "ru", "ja", "ko", "nl", "pl", "sv", "tr", "uk"]
        for locale in locales {
            let strings = try plist(app.appendingPathComponent("\(locale).lproj/Localizable.strings"))
            let language = strings["product.mini_locale"] as! String
            let expected = locale == "zh-Hans" ? "zh" : locale
            let link = ProductGuideLink.resolve(brand: brand, language: language)
            precondition(link?.absoluteString == base + expected + "/", locale)
            precondition(link?.query == nil && link?.fragment == nil)
        }
        let legacy = ["userGuideUrl": base]
        for language in ["nl", "pl", "sv", "tr", "uk"] {
            let link = ProductGuideLink.resolve(brand: legacy, language: language)
            precondition(link?.absoluteString == base + "?lang=" + language)
        }
        precondition(ProductGuideLink.resolve(brand: nil, language: "en") == nil)
        precondition(ProductGuideLink.resolve(brand: ["userGuideUrl": ""], language: "en") == nil)
        print("IOS-FN-02 PASS 16 direct links, 5 legacy links, 2 missing configurations")
    }

    static func plist(_ file: URL) throws -> [String: Any] {
        try PropertyListSerialization.propertyList(from: Data(contentsOf: file), format: nil) as! [String: Any]
    }
}
