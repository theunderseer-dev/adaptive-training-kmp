# Adaptive Training KMP — 14-Day MVP Implementation Plan

## 1. Project Overview & Goal

Build a production-grade **3-screen Vertical Slice MVP** of an AI-native adaptive training application (Ladder-style) using **Kotlin Multiplatform (KMP)**, **Compose Multiplatform (CMP)**, **Ktor + JetBrains Koog 1.0**, and **native iOS On-Device AI**.

* **Core Value Proposition:** Users follow a weekly strength/mobility program. When an injury or constraint arises (e.g., *"right elbow hurts, remove elbow flexion load but keep shoulders"*), the app dynamically adapts the workout schedule via **deterministic Tool Calling + Structured Outputs** over a curated biomechanical catalog—eliminating unsafe hallucinations. Post-workout check-ins run **fully offline on-device** on iPhone.
* **Target Deadline:** 14 days (Target completion: **December 14, 2026**).
* **Development Environment:** macOS + Xcode + physical iPhone. No physical Android device is available locally; Android compilation, static analysis, and unit tests are continuously verified via **GitHub Actions CI**.
* **UI Aesthetic:** Minimalist, clean, Apple-inspired design (high contrast, generous whitespace, crisp typography, zero clutter).

---

## 2. Synchronized Architecture & Tech Stack

### Shared Core (`:shared` — Pure KMP Library)
* **Targets & Plugins:** `com.android.kotlin.multiplatform.library` (`android {}`), `jvm()`, `iosArm64()`, `iosSimulatorArm64()`. Zero Compose dependencies so `:server` can depend directly on `:shared` for `@Serializable` contracts and catalog validation.
* **Architecture:** Clean Architecture (`domain`, `data`, `presentation`) + MVI Unidirectional Data Flow using official Jetpack KMP `androidx.lifecycle:lifecycle-viewmodel`.
* **DI:** **Koin (standard Kotlin DSL only — no KSP/Annotations)** for fast builds and clean injection of platform dependencies (`LocalAssessmentEngine`).
* **Local Persistence (behind `WorkoutRepository`):**
  * Read-only exercise catalog: `data/exercise_catalog.json` parsed via `kotlinx.serialization`.
  * Read/write active `WeeklyPlan` and check-in history: serialized JSON via **`multiplatform-settings`**. *(No SQLDelight or Room KMP in this MVP.)*
* **Async & Networking:** `kotlinx.coroutines`, `kotlinx.serialization`, `kotlinx-datetime`, Ktor Client.
* **Testing & Quality:** `ktlint`, `Detekt`, `kotlin.test`, `kotlinx-coroutines-test`, `Turbine`, and `MapSettings` (`multiplatform-settings-test`).

### Shared UI & Native Shells (`:composeApp`, `:androidApp`, `iosApp/`)
* **`:composeApp`:** Compose Multiplatform library (`com.android.kotlin.multiplatform.library`, `iosArm64`, `iosSimulatorArm64`) containing the 3 MVP screens, `composeResources`, and **SKIE** enabled on the exported iOS framework for Swift-ergonomic `async`/`await` and `Flow` bridging.
* **`:androidApp`:** Thin Android application wrapper (`com.android.application`) following official Android Developers 2026 KMP modularization standards.
* **`iosApp/`:** Xcode project using **Swift Package Manager (SPM)** exclusively (no CocoaPods). Hosts the SwiftUI entry point and native Swift `LocalAssessmentEngine` wrapper (**Apple Foundation Models** or **LiteRT-LM** via SPM) injected into Koin at startup.

### Cloud AI Proxy (`:server` — JVM)
* **Stack:** Thin **Ktor** proxy + JetBrains **Koog 1.0** + **Google Gemini API** (`GEMINI_API_KEY` from environment variables).
* **AI Strategy:** **Deterministic Tool Calling + Structured Outputs** instead of vector RAG (see `docs/adr/001-deterministic-tool-calling-over-rag.md`).
* **Resilience & Observability:** Request timeouts, deterministic post-generation validation against `exercise_catalog.json` with max 1 automatic self-correction retry, safe error fallback, and a built-in `AiTelemetryLogger` capturing `ttftMs`, `totalLatencyMs`, token counts, estimated USD cost, and `validationRetries`.

---

## 3. Strict Scope Guardrails (Non-Goals)

To protect the 14-day deadline, **DO NOT** implement:
* User authentication, login flows, or cloud user profiles.
* Subscriptions, paywalls, or payment processing.
* Video players, workout timers, or custom workout builders from scratch.
* Vector databases or RAG pipelines.
* Multi-device offline conflict resolution or Firestore sync.
* CocoaPods integration, SQLDelight, or Room KMP.

---

## 4. Repository Structure

```text
adaptive-training-kmp/
├── .github/
│   └── workflows/
│       └── ci.yml                 # ktlint, Detekt, shared tests, Android & iOS builds, server tests
├── AGENTS.md                      # Persistent coding-agent rules & verification commands
├── README.md                      # Portfolio showcase: architecture, ADRs, telemetry, demo video
├── docs/
│   ├── PLAN.md                    # This 14-day sprint specification (single source of truth)
│   └── adr/
│       ├── 001-deterministic-tool-calling-over-rag.md
│       ├── 002-hybrid-edge-cloud-inference.md
│       └── 003-kmp-shared-domain-and-swift-boundary.md
├── data/
│   └── exercise_catalog.json      # Curated 36 exercises with biomechanics & contraindication tags
├── shared/                        # Pure KMP library (android, jvm, iosArm64, iosSimulatorArm64)
│   └── src/
│       ├── commonMain/kotlin/
│       │   ├── domain/            # @Serializable models, CatalogValidator, WorkoutRepository, LocalAssessmentEngine
│       │   ├── data/              # multiplatform-settings repo, Ktor proxy client
│       │   ├── di/                # Koin DSL modules
│       │   └── presentation/      # Jetpack KMP MVI ViewModels, States, Intents, Effects
│       ├── androidMain/kotlin/    # Android LocalAssessmentEngine fallback & Settings factory
│       ├── iosMain/kotlin/        # Swift-friendly Koin helper & Settings factory
│       └── commonTest/kotlin/     # Serialization, catalog integrity, MVI Turbine tests
├── composeApp/                    # Compose Multiplatform UI library (3 screens + SKIE framework export)
├── androidApp/                    # Thin com.android.application shell
├── iosApp/                        # Xcode project (SPM only) + Swift On-Device AI Wrapper
└── server/                        # Thin Ktor Proxy + Koog 1.0 (Gemini) + Telemetry + Prompt Evals
    └── src/
        ├── main/kotlin/           # Ktor routes, Koog tools, Structured Output, AiTelemetryLogger
        └── test/kotlin/           # Deterministic validator tests + 5–10 live Gemini Prompt Evals
```

---

## 5. Core Domain Models & Contracts

Place these `@Serializable` models in `shared/src/commonMain/kotlin/domain/model/` so `:shared`, `:composeApp`, `iosApp/`, and `:server` share a single source of truth:

```kotlin
@Serializable
data class Exercise(
    val id: String,
    val name: String,
    val targetMuscles: List<String>,      // e.g., ["deltoids", "triceps"]
    val movementPattern: String,          // e.g., "vertical_push", "hinge", "horizontal_pull"
    val jointStress: List<String>,        // e.g., ["elbow_flexion", "shoulder_abduction"]
    val contraindications: List<String>   // e.g., ["elbow_pain", "lower_back_strain"]
)

@Serializable
data class WorkoutItem(
    val exerciseId: String,
    val sets: Int,
    val reps: String,
    val notes: String? = null
)

@Serializable
data class WorkoutDay(
    val dayOfWeek: String,
    val title: String,
    val items: List<WorkoutItem>
)

@Serializable
data class WeeklyPlan(
    val id: String,
    val weekLabel: String,
    val days: List<WorkoutDay>
)

@Serializable
data class ExerciseSubstitution(
    val dayOfWeek: String,
    val originalExerciseId: String,
    val replacementExerciseId: String,
    val reason: String
)

@Serializable
data class PlanAdaptationDiff(
    val summary: String,
    val detectedConstraints: List<String>,
    val substitutions: List<ExerciseSubstitution>,
    val updatedPlan: WeeklyPlan
)

@Serializable
enum class ReadinessLevel { HIGH, MODERATE, LOW }

@Serializable
data class LocalAssessmentResult(
    val readinessLevel: ReadinessLevel,
    val shortAdvice: String,
    val recommendCloudAdaptation: Boolean
)

@Serializable
data class AiTelemetryRecord(
    val requestId: String,
    val ttftMs: Long,
    val totalLatencyMs: Long,
    val promptTokens: Int,
    val completionTokens: Int,
    val estimatedCostUsd: Double,
    val validationRetries: Int
)
```

**Swift-Friendly Edge AI Contract (`shared/src/commonMain/kotlin/domain/ai/`):**

```kotlin
interface LocalAssessmentEngine {
    suspend fun assess(
        painScore: Int,        // 0..10
        fatigueScore: Int,     // 0..10
        note: String
    ): LocalAssessmentResult
}
```

---

## 6. 5-Task Implementation Breakdown (14-Day Sprint)

### Task 1: Project Scaffold, Domain Contracts, Persistence & CI (Days 1–3)
**Objective:** Stand up a clean, 2026-compliant KMP monorepo with static analysis, verified domain data, and green CI across Android, iOS, and JVM.
* **Subtasks:**
  1. Initialize Gradle project with `:shared` (`com.android.kotlin.multiplatform.library` + `jvm()` + iOS targets), `:composeApp` (CMP + SKIE), `:androidApp` (`com.android.application`), `iosApp/` (SPM), and `:server` (Ktor depending on `:shared`).
  2. Integrate `data/exercise_catalog.json` (36 exercises) and a default 4-day `WeeklyPlan` fixture.
  3. Implement `WorkoutRepository` backed by `multiplatform-settings` (JSON serialization) and wire Koin DSL modules.
  4. Implement `PlanValidator` in `:shared` (`commonMain`) to verify that every `exerciseId` exists in the catalog and violates zero excluded contraindications.
  5. Configure **`ktlint`** and **`Detekt`** at root Gradle level.
  6. Configure `.github/workflows/ci.yml` running `ktlintCheck`, `detekt`, `:shared:jvmTest`, `:server:test`, `:androidApp:assembleDebug`, and `:composeApp:linkDebugFrameworkIosSimulatorArm64` (macOS runner).
* **Definition of Done (DoD):**
  * Green GitHub Actions CI covering style checks, static analysis, Android build, iOS framework link, and shared/server tests.
  * Unit tests (`commonTest` with `MapSettings`) prove catalog parsing, `PlanValidator` rules, and `WorkoutRepository` persistence round-trips.

### Task 2: Cloud AI Core — Ktor Proxy, Koog 1.0 (Gemini), Resilience & Telemetry (Days 4–6)
**Objective:** Build and verify a production-hardened cloud AI adaptation engine locally on JVM before touching UI.
* **Subtasks:**
  1. Set up the thin Ktor server in `:server` reading `GEMINI_API_KEY` strictly via `System.getenv("GEMINI_API_KEY")` (include `Dockerfile` for local run or Render/Fly.io deployment).
  2. Integrate **JetBrains Koog 1.0** backed by **Google Gemini API** with two deterministic Kotlin tools:
     * `getCurrentPlan()`: returns the user's active `WeeklyPlan`.
     * `findSafeAlternatives(excludedContraindications: List<String>, targetPattern: String)`: deterministically filters `exercise_catalog.json`.
  3. Configure **Structured Output** returning `PlanAdaptationDiff` plus SSE/Flow streaming of progress and rationale chunks.
  4. Implement **Resilience**: HTTP/model timeouts, deterministic post-generation validation using shared `PlanValidator`, max 1 automatic self-correction retry passing validation errors back to Koog, and a clean typed error payload if Gemini is unavailable.
  5. Implement **`AiTelemetryLogger`**: records and logs `AiTelemetryRecord` (`ttftMs`, `totalLatencyMs`, prompt/completion tokens, estimated USD cost, `validationRetries`) per request.
* **Definition of Done (DoD):**
  * Sending a natural-language constraint via `curl`/HTTP to Ktor streams status updates and returns a validated `PlanAdaptationDiff` with 100% verified catalog IDs plus a logged `AiTelemetryRecord`.
  * Offline server unit tests cover `PlanValidator` rejection, retry logic, and timeout fallback without requiring live API keys.

### Task 3: Compose Multiplatform UI & MVI Verification — 3-Screen Vertical Slice (Days 7–9)
**Objective:** Deliver a clean, Apple-inspired 3-screen UI backed by tested Jetpack KMP MVI ViewModels running end-to-end on the physical iPhone.
* **Subtasks:**
  1. Build MVI ViewModels in `:shared` (`commonMain`) using Jetpack KMP `ViewModel` + `StateFlow` for the 3 flows.
  2. **Screen 1 — Weekly Plan:** Displays the active 4-day schedule, exercise names, sets/reps, contraindication badges if adapted, and a primary CTA to adapt the plan.
  3. **Screen 2 — Adapt Flow:** Minimalist constraint input (supports native iOS keyboard dictation) -> streams chunks via Ktor Client `Flow` -> renders clear **Before / After diff cards** -> **Apply** persists `updatedPlan` via `WorkoutRepository` and updates Screen 1.
  4. **Screen 3 — Quick Check-in:** Post-workout form (pain & fatigue sliders 0–10 + short note) wired to `LocalAssessmentEngine` (using deterministic mock/stub until Task 4).
  5. Write **MVI ViewModel unit tests** in `:shared` (`commonTest`) using `kotlinx-coroutines-test`, `Turbine`, and `MapSettings` verifying `Idle -> Streaming -> DiffReady -> Applied`, retry/error states, and check-in assessment transitions.
* **Definition of Done (DoD):**
  * App builds in Xcode and runs smoothly on the physical iPhone; adapted plans survive app restarts.
  * MVI ViewModel test suite passes in `:shared:jvmTest` and CI.

### Task 4: On-Device AI on iOS via Swift + SKIE + KMP Interop (Days 10–11)
**Objective:** Ship true hybrid Cloud + Edge AI with idiomatic Swift interop and zero CocoaPods friction.
* **Subtasks:**
  1. Verify SKIE exports `LocalAssessmentEngine` and `LocalAssessmentResult` cleanly to Swift (confirm idiomatic `async throws` and Swift enum bridging).
  2. Implement `SwiftLocalAssessmentEngine` in `iosApp/` using **Apple Foundation Models** (`SystemLanguageModel`) or **LiteRT-LM** via **SPM** (with Xcode *Increased Memory Limit* capability enabled if using LiteRT-LM).
  3. Inject `SwiftLocalAssessmentEngine` into Koin during `iosApp` initialization via a clean Swift-friendly helper in `iosMain`.
  4. Connect Screen 3 (*Quick Check-in*) to run fully offline, returning `LocalAssessmentResult` with a 1-tap handoff to Screen 2 (*Adapt Flow*) when `recommendCloudAdaptation == true`.
  5. Keep Android's `LocalAssessmentEngine` as a clean deterministic rule-based fallback so Android builds and CI stay green.
* **Definition of Done (DoD):**
  * Screen 3 (*Quick Check-in*) runs successfully on the physical iPhone in **Airplane Mode (offline)** and returns structured readiness guidance.
* **PM Safety Net (Risk Mitigation):** If iOS on-device runtime/memory limits block progress past Day 11, preserve the Swift-to-KMP Koin injection boundary using a clean Swift rule-based/deterministic fallback engine, document the fallback in `ADR-002`, and move immediately to Task 5 to protect the **December 14** deadline.

### Task 5: Automated Prompt Evals, Telemetry Benchmarking & Portfolio Packaging (Days 12–14)
**Objective:** Turn the working MVP into a verified Staff/Senior-grade portfolio asset ready for applications and founder outreach.
* **Subtasks:**
  1. Write **5–10 Automated Prompt Evals** in `server/src/test/kotlin/` (gated by `-PrunPromptEvals=true` so standard PR CI stays fast and secret-free) covering: `elbow_pain`, `lower_back_strain`, `knee_pain`, `shoulder_impingement`, `wrist_pain`, and multi-constraint queries. Assert:
     * 100% valid `PlanAdaptationDiff` schema parsing.
     * 100% of returned `exerciseId`s exist in `data/exercise_catalog.json`.
     * 0 contraindicated exercises remain in `updatedPlan`.
     * Output a console summary table of aggregate `AiTelemetryRecord` metrics (avg/p95 TTFT, tokens, USD cost, retry rate).
  2. Measure iPhone RAM footprint during offline inference using Xcode Instruments / Memory Gauge.
  3. Finalize `docs/adr/001`, `002`, `003` if any implementation details shifted during the sprint, and populate the real measured metrics in `README.md`.
  4. Record a crisp **60–90 second demo video** directly from the physical iPhone: Weekly Plan -> Injury input -> Streaming Before/After diff -> Apply -> Offline Quick Check-in in Airplane Mode.
* **Definition of Done (DoD):**
  * Public GitHub repo with green CI badge, passing MVI tests and Prompt Evals, real telemetry numbers in `README.md`, 3 finalized ADRs, and embedded 90-second hardware demo video.