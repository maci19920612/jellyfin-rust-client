import UIKit
import SwiftUI
import Shared

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

struct ContentView: View {
    @State private var fullscreen = false

    var body: some View {
        ComposeView()
            .ignoresSafeArea()
            .statusBarHidden(fullscreen)
            .persistentSystemOverlays(fullscreen ? .hidden : .automatic)
            .onAppear {
                IosFullscreenKt.observeFullscreen {
                    fullscreen = $0.boolValue
                    AppDelegate.setFullscreen($0.boolValue)
                }
            }
    }
}
