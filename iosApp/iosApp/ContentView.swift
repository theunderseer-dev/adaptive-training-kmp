import ComposeApp
import SwiftUI
import UIKit

struct ComposeHostView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        ComposeIosBootstrap.shared.makeViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

struct ContentView: View {
    var body: some View {
        ComposeHostView()
            .ignoresSafeArea(.keyboard)
    }
}
