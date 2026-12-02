import SwiftUI

@main
struct MobiDeckCameraApp: App {
    @StateObject private var manager = ExtensionManager()

    var body: some Scene {
        WindowGroup("MobiDeck Camera") {
            ContentView(manager: manager)
                .frame(minWidth: 460, minHeight: 360)
        }
        .windowResizability(.contentSize)
    }
}
