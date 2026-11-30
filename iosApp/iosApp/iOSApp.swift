import ComposeApp
import SwiftUI

@main
struct iOSApp: App {
    init() {
        ComposeIosBootstrap.shared.startWithDefaultEngine()
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}
