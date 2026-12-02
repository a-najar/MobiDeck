import SwiftUI
import MobiDeckShared

@main
struct iOSApp: App {
    var body: some Scene {
        WindowGroup {
            ContentView()
                // mobideck://pair?... from the camera app, Safari or another app. Kotlin validates it
                // with the same strict parser as Android and only shows the confirmation screen.
                .onOpenURL { url in
                    DeepLinkKt.handleDeepLink(url: url.absoluteString)
                }
        }
    }
}
