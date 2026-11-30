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
2. **On-Device Edge AI (`iosApp/` — Swift wrapper behind `LocalAssessmentEngine`):**
   * Handles **Quick Check-in** (`Screen 3`) completely offline on the user's iPhone using native Swift (**Apple Foundation Models** or **LiteRT-LM** via SPM).
   * Returns a typed `LocalAssessmentResult` (`readinessLevel`, `shortAdvice`, `recommendCloudAdaptation`). When `recommendCloudAdaptation == true`, the UI offers a 1-tap handoff to Screen 2's cloud adaptation flow.
3. **Graceful Degradation & Platform Parity:**
   * If a device is ineligible for on-device LLM inference (e.g., unsupported iOS hardware, memory pressure, or the Android target where no local hardware is attached during this sprint), `LocalAssessmentEngine` degrades cleanly to a deterministic local rule engine—preserving offline functionality and green CI builds without crashing.

## Consequences

### Positive
* **Offline-first privacy:** Sensitive post-workout pain/fatigue notes stay on the device and work in Airplane Mode.
* **Unit-economics discipline:** High-frequency daily check-ins incur **$0** in cloud LLM API costs; cloud tokens are spent only on high-value plan adaptations.
* **Clean security boundary:** Zero API credentials inside Android APKs or iOS IPAs.

### Trade-offs
* **Platform maintenance surface:** Maintaining a native Swift edge runtime wrapper requires explicit Xcode capability management (e.g., *Increased Memory Limit* for LiteRT-LM) and real-device profiling rather than relying solely on simulators.