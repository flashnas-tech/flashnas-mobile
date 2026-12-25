import MobileClientSDK
import SwiftUI

@main
struct MobileClientTestHostApp: App {
    @UIApplicationDelegateAdaptor(ProductAppDelegate.self) private var delegate
    @StateObject private var model = HostModel()
    var body: some Scene {
        let displayLocale = model.displayLocale
        WindowGroup {
            ProductAppView(host: model, model: model.remote)
                .transformEnvironment(\.locale) { locale in
                    if ProductPalette.isFlashNAS { locale = displayLocale }
                }
                .onReceive(NotificationCenter.default.publisher(for: NSLocale.currentLocaleDidChangeNotification)) { _ in
                    model.refreshSystemLanguage()
                }
#if DEBUG && targetEnvironment(simulator)
                .task { await IosAuthorizationIntegrationCase.runIfRequested(host: model) }
                .task { await IosPlaybackAuthorizationCase.runIfRequested(model: model.remote) }
                .task { await IosRestrictedSessionCase.runIfRequested(model: model.remote) }
#endif
        }
    }
}
