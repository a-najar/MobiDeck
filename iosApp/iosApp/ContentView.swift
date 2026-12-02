import SwiftUI
import UIKit
import MobiDeckShared

/// Hosts the shared Compose UI. The Deck screens handle insets themselves (edge-to-edge, like Android),
/// so the controller fills the whole window, keyboard area included.
///
/// Full-screen deck: SwiftUI's hosting controller is the window's root, so only its
/// `prefersStatusBarHidden` / `prefersHomeIndicatorAutoHidden` count (the Compose controller is a
/// child and is never asked). `.statusBarHidden` and `.persistentSystemOverlays(.hidden)` set exactly
/// those and trigger `setNeedsStatusBarAppearanceUpdate` / `setNeedsUpdateOfHomeIndicatorAutoHidden`.
struct ContentView: View {
    @StateObject private var systemBars = SystemBarsModel()

    var body: some View {
        ComposeView()
            .ignoresSafeArea(.all)
            .preferredColorScheme(.dark)
            .statusBarHidden(systemBars.hidden)
            .persistentSystemOverlays(systemBars.hidden ? .hidden : .automatic)
    }
}

/// Mirrors `IosDisplayControl.ImmersiveMode` (Kotlin) for the SwiftUI host.
final class SystemBarsModel: ObservableObject {
    @Published private(set) var hidden = false
    private var observation: SystemBarsRequests.Observation?

    init() {
        observation = SystemBarsKt.observeSystemBars { [weak self] hidden in
            self?.hidden = hidden.boolValue
        }
    }

    deinit {
        observation?.cancel()
    }
}

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
