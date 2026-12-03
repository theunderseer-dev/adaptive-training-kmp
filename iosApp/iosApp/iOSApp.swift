import ComposeApp
import SwiftUI

@main
struct iOSApp: App {
    init() {
        ComposeIosBootstrap.shared.start(
            localAssessmentEngine: SwiftLocalAssessmentEngine()
        )
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}
