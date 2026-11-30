import ComposeApp
import Foundation

/// Dedicated actor isolating future on-device ML inference (Apple Foundation Models / LiteRT-LM)
/// strictly off `@MainActor` per AGENTS.md concurrency rules.
actor OnDeviceAssessmentActor {
    func evaluate(
        painScore: Int32,
        fatigueScore: Int32,
        note: String
    ) throws -> LocalAssessmentResult {
        try Task.checkCancellation()

        let clampedPain = min(max(painScore, 0), 10)
        let clampedFatigue = min(max(fatigueScore, 0), 10)

        if clampedPain >= 6 {
            return LocalAssessmentResult(
                readinessLevel: .low,
                shortAdvice: "Elevated pain noted offline. Adapt this week's plan before heavy loading.",
                recommendCloudAdaptation: true
            )
        } else if clampedPain >= 3 || clampedFatigue >= 7 {
            return LocalAssessmentResult(
                readinessLevel: .moderate,
                shortAdvice: "Moderate fatigue or discomfort. Keep effort controlled today.",
                recommendCloudAdaptation: clampedPain >= 4
            )
        } else {
            return LocalAssessmentResult(
                readinessLevel: .high,
                shortAdvice: "Readiness looks strong. Proceed with your planned session.",
                recommendCloudAdaptation: false
            )
        }
    }
}
