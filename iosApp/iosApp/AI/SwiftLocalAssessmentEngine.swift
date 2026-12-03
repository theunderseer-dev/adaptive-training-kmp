import ComposeApp
import Foundation

/// Swift implementation of the shared KMP `LocalAssessmentEngine` contract injected into Koin at startup.
/// Delegates all model availability checks, Apple Foundation Models inference, and fallback evaluation
/// to `OnDeviceAssessmentActor` so zero ML work runs on `@MainActor`.
final class SwiftLocalAssessmentEngine: LocalAssessmentEngine, Sendable {
    private let assessmentActor = OnDeviceAssessmentActor()

    func assess(
        painScore: Int32,
        fatigueScore: Int32,
        note: String
    ) async throws -> LocalAssessmentResult {
        let decision = try await assessmentActor.evaluate(
            painScore: painScore,
            fatigueScore: fatigueScore,
            note: note
        )
        return LocalAssessmentResult(
            readinessLevel: decision.readinessLevel,
            shortAdvice: decision.shortAdvice,
            recommendCloudAdaptation: decision.recommendCloudAdaptation
        )
    }
}
