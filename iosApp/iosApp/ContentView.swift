import SwiftUI
import UIKit
import MobiDeckShared

/// Hosts the shared Compose UI. The Deck screens handle insets themselves (edge-to-edge, like Android),
/// so the controller fills the whole window, keyboard area included.
struct ContentView: View {
    var body: some View {
        ComposeView()
            .ignoresSafeArea(.all)
            .preferredColorScheme(.dark)
    }
}

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
