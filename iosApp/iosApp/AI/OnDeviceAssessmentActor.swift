import ComposeApp
import Foundation
#if canImport(FoundationModels)
import FoundationModels
#endif

struct AssessmentDecision: Sendable {
    let readinessLevel: ReadinessLevel
    let shortAdvice: String
    let recommendCloudAdaptation: Bool
}

#if canImport(FoundationModels)
@available(iOS 26.0, *)
@Generable(description: "Structured post-workout readiness assessment for an athlete.")
struct OnDeviceReadinessSchema {
    @Guide(description: "Overall training readiness tier: strictly 'HIGH', 'MODERATE', or 'LOW'.")
    let readinessTier: String

    @Guide(description: "Concise 1-2 sentence biomechanical coaching guidance tailored to the reported pain, fatigue, and note.")
    let shortAdvice: String

    @Guide(description: "True when joint pain >= 4/10 or an acute injury/pain symptom warrants adapting this week's workout plan.")
    let recommendCloudAdaptation: Bool
}
#endif

/// Dedicated Swift actor isolating on-device Apple Foundation Models inference and
/// biomechanical fallback evaluation strictly off `@MainActor` per AGENTS.md rules.
actor OnDeviceAssessmentActor {
    private static let acuteSymptomKeywords: [String] = [
        "sharp", "hurt", "pain", "pinch", "strain", "impingement", "flare", "ache", "swelling",
        "болит", "боль", "резк", "ноет", "тянет", "прострел", "воспал"
    ]

    func evaluate(
        painScore: Int32,
        fatigueScore: Int32,
        note: String
    ) async throws -> AssessmentDecision {
        try Task.checkCancellation()

        let clampedPain = min(max(Int(painScore), 0), 10)
        let clampedFatigue = min(max(Int(fatigueScore), 0), 10)
        let trimmedNote = note.trimmingCharacters(in: .whitespacesAndNewlines)

        #if canImport(FoundationModels)
        if #available(iOS 26.0, *) {
            if let modelDecision = try await evaluateWithFoundationModels(
                pain: clampedPain,
                fatigue: clampedFatigue,
                note: trimmedNote
            ) {
                return enforceSafetyInvariants(
                    decision: modelDecision,
                    pain: clampedPain,
                    fatigue: clampedFatigue,
                    note: trimmedNote
                )
            }
        }
        #endif

        return evaluateDeterministicFallback(
            pain: clampedPain,
            fatigue: clampedFatigue,
            note: trimmedNote
        )
    }

    #if canImport(FoundationModels)
    @available(iOS 26.0, *)
    private func evaluateWithFoundationModels(
        pain: Int,
        fatigue: Int,
        note: String
    ) async throws -> AssessmentDecision? {
        guard case .available = SystemLanguageModel.default.availability else {
            return nil
        }

        try Task.checkCancellation()

        let instructions = """
        You are a sports biomechanics and recovery coach running offline on the athlete's iPhone.
        Evaluate readiness strictly from pain (0-10), fatigue (0-10), and the athlete's note:
        - Pain >= 6, or Pain >= 4 with joint/tendon pain in the note -> LOW readiness and recommendCloudAdaptation = true.
        - Pain 3-5 or Fatigue >= 7 -> MODERATE readiness (recommendCloudAdaptation = true if pain >= 4).
        - Pain <= 2 and Fatigue <= 6 with no acute symptoms -> HIGH readiness and recommendCloudAdaptation = false.
        Keep shortAdvice clear, actionable, and 1-2 sentences long.
        """

        let promptText = """
        Pain score: \(pain)/10
        Fatigue score: \(fatigue)/10
        Athlete note: \(note.isEmpty ? "None provided" : note)
        """

        do {
            let session = LanguageModelSession(instructions: instructions)
            let response = try await session.respond(
                to: Prompt(promptText),
                generating: OnDeviceReadinessSchema.self
            )
            try Task.checkCancellation()

            let generated = response.content
            let mappedLevel = Self.parseReadinessLevel(generated.readinessTier)
            let cleanedAdvice = generated.shortAdvice.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !cleanedAdvice.isEmpty else {
                return nil
            }

            return AssessmentDecision(
                readinessLevel: mappedLevel,
                shortAdvice: cleanedAdvice,
                recommendCloudAdaptation: generated.recommendCloudAdaptation
            )
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            // Gracefully degrade to deterministic offline rules on guardrail/context/memory errors.
            return nil
        }
    }
    #endif

    private func enforceSafetyInvariants(
        decision: AssessmentDecision,
        pain: Int,
        fatigue: Int,
        note: String
    ) -> AssessmentDecision {
        let hasAcuteNote = Self.containsAcuteSymptom(note)

        if pain >= 6 || (pain >= 4 && hasAcuteNote) {
            return AssessmentDecision(
                readinessLevel: .low,
                shortAdvice: decision.shortAdvice,
                recommendCloudAdaptation: true
            )
        }

        if pain >= 4 && !decision.recommendCloudAdaptation {
            let upgradedLevel: ReadinessLevel = decision.readinessLevel == .high ? .moderate : decision.readinessLevel
            return AssessmentDecision(
                readinessLevel: upgradedLevel,
                shortAdvice: decision.shortAdvice,
                recommendCloudAdaptation: true
            )
        }

        if fatigue >= 8 && decision.readinessLevel == .high {
            return AssessmentDecision(
                readinessLevel: .moderate,
                shortAdvice: decision.shortAdvice,
                recommendCloudAdaptation: decision.recommendCloudAdaptation
            )
        }

        return decision
    }

    private func evaluateDeterministicFallback(
        pain: Int,
        fatigue: Int,
        note: String
    ) -> AssessmentDecision {
        let hasAcuteNote = Self.containsAcuteSymptom(note)

        if pain >= 6 || (pain >= 4 && hasAcuteNote) {
            return AssessmentDecision(
                readinessLevel: .low,
                shortAdvice: "Elevated joint or tissue stress detected offline. Adapt this week's plan to swap out aggravating movements before loading.",
                recommendCloudAdaptation: true
            )
        }

        if pain >= 3 || fatigue >= 7 || hasAcuteNote {
            let shouldAdapt = pain >= 4 || hasAcuteNote
            let advice = shouldAdapt
                ? "Moderate discomfort noted. Consider adapting aggravating exercises to joint-friendly alternatives."
                : "Noticeable systemic fatigue. Keep effort at 2-3 reps in reserve and prioritize crisp technique."
            return AssessmentDecision(
                readinessLevel: .moderate,
                shortAdvice: advice,
                recommendCloudAdaptation: shouldAdapt
            )
        }

        return AssessmentDecision(
            readinessLevel: .high,
            shortAdvice: "Readiness looks strong offline. Proceed with your scheduled training session.",
            recommendCloudAdaptation: false
        )
    }

    private static func containsAcuteSymptom(_ note: String) -> Bool {
        guard !note.isEmpty else { return false }
        let lowered = note.lowercased()
        return acuteSymptomKeywords.contains { keyword in
            lowered.contains(keyword)
        }
    }

    private static func parseReadinessLevel(_ rawTier: String) -> ReadinessLevel {
        switch rawTier.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() {
        case "LOW":
            return .low
        case "MODERATE", "MEDIUM":
            return .moderate
        default:
            return .high
        }
    }
}
