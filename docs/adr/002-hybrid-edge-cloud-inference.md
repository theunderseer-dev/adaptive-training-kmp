# ADR-002: Hybrid On-Device (Edge) and Cloud AI Inference

* **Status:** Accepted
* **Date:** 2026-11-30
* **Context:** Adaptive Training KMP MVP (`iosApp/` + `:shared` + `:server`)

## Context

The application serves two distinct AI user workflows with very different latency, privacy, connectivity, and reasoning profiles:
1. **Plan Adaptation (Screen 2):** Requires multi-step reasoning over a full 4-day `WeeklyPlan`, tool calling over the exercise catalog, biomechanical trade-off explanations, and strict JSON diff generation (`PlanAdaptationDiff`).
2. **Post-Workout Quick Check-in (Screen 3):** A lightweight daily readiness assessment based on pain/fatigue scores (0–10) and a brief personal note (often entered inside a gym with poor reception).

Routing everything to a cloud LLM creates unnecessary API costs, exposes sensitive daily health notes over the network, and breaks completely offline. Conversely, attempting full multi-tool weekly plan restructuring on-device risks exceeding mobile RAM limits, hitting weak tool-calling accuracy on small quantized models, and degrading time-to-first-token on older hardware.

## Decision

Adopt a **Hybrid Edge + Cloud AI Architecture** unified behind shared KMP domain contracts:

1. **Cloud AI (`:server` — Ktor Proxy + Koog 1.0 + Google Gemini API):**
   * Handles complex **Plan Adaptation** (`Screen 2`) where frontier reasoning, reliable tool calling, and structured diff generation add clear user value.
   * All cloud calls traverse a thin Ktor proxy so `GEMINI_API_KEY` never ships in mobile binaries, while enabling server-side validation retries and `AiTelemetryLogger` metrics (TTFT, tokens, USD cost).
2. **On-Device Edge AI (`iosApp/` — Swift `SwiftLocalAssessmentEngine` + `OnDeviceAssessmentActor`):**
   * Handles **Quick Check-in** (`Screen 3`) completely offline on the user's iPhone using **Apple `FoundationModels`** (`SystemLanguageModel.default`, `LanguageModelSession`, and `@Generable` structured output `OnDeviceReadinessSchema`), weak-linked via `@available(iOS 26.0, *)` over `IPHONEOS_DEPLOYMENT_TARGET = 18.0`.
   * Isolates all model availability checks and inference inside Swift `actor OnDeviceAssessmentActor` (strictly off `@MainActor`) with cooperative `Task.checkCancellation()` checks and a `Sendable` `AssessmentDecision` value bridge for Swift 6 strict concurrency.
   * Delegates deterministic post-inference safety clamping (`ReadinessSafetyPolicy.enforceSafetyInvariants`: `pain >= 6` or `pain >= 4` with EN/RU acute symptom keywords forces `.low` readiness, replaces any contradictory optimistic advice, and sets `recommendCloudAdaptation = true`), returning a typed `LocalAssessmentResult` with a 1-tap handoff to Screen 2's cloud adaptation flow.
3. **Graceful Degradation & Platform Parity:**
   * When Apple Intelligence is unavailable (e.g., CI iOS Simulator, iOS < 26, or ineligible hardware), `OnDeviceAssessmentActor` delegates to the shared `ReadinessSafetyPolicy.evaluateDeterministic(...)` from `:shared`—guaranteeing identical safety thresholds across Android, JVM, and iOS while keeping Airplane Mode operational and CI builds green.

## Consequences

### Positive
* **Offline-first privacy:** Sensitive post-workout pain/fatigue notes stay on the device and work in Airplane Mode.
* **Unit-economics discipline:** High-frequency daily check-ins incur **$0** in cloud LLM API costs; cloud tokens are spent only on high-value plan adaptations.
* **Clean security boundary:** Zero API credentials inside Android APKs or iOS IPAs.

### Trade-offs
* **Platform maintenance surface:** Maintaining a native Swift edge runtime wrapper requires explicit `@available(iOS 26.0, *)` weak-linking, Swift 6 actor isolation, and real-device profiling rather than relying solely on simulators.