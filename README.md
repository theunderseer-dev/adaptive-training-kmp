# Adaptive Training KMP — Hybrid AI-Native Mobile Architecture Showcase

![CI Status](https://img.shields.io/badge/CI-GitHub%20Actions-blue)
![Kotlin Multiplatform](https://img.shields.io/badge/Kotlin%20Multiplatform-Android%20%7C%20iOS%20%7C%20JVM-7F52FF)
![Compose Multiplatform](https://img.shields.io/badge/Compose%20Multiplatform-Shared%20UI-4285F4)
![Koog AI](https://img.shields.io/badge/JetBrains%20Koog-1.0%20%2B%20Gemini-000000)

A **3-screen Vertical Slice MVP** demonstrating production **Kotlin Multiplatform (KMP)**, **Compose Multiplatform (CMP)**, idiomatic **Swift interop (SKIE + SPM)**, and **verified Hybrid Edge + Cloud AI** (on-device iOS readiness check-ins + Ktor/Koog deterministic workout adaptation).

> **Note:** This repository is an independent 0-to-1 open-source architecture showcase built to demonstrate cross-platform system design, Swift interop ergonomics, and automated AI verification workflows.

---

## 90-Second Hardware Demo

> **[TBD — Task 5]** *Link / embed 60–90s screen recording captured on a physical iPhone:*
> 1. Weekly Plan overview -> 2. Natural-language injury constraint (*"right elbow hurts, keep shoulders"*) -> 3. Streaming Before/After diff & Apply -> 4. Offline Quick Check-in running in Airplane Mode.

---

## System Architecture

```mermaid
flowchart LR
    subgraph MobileClient["Mobile Apps (iOS & Android)"]
        direction TB
        IOS["iosApp (SwiftUI Host + SPM)<br/>Swift LocalAssessmentEngine<br/>(Apple Foundation Models / LiteRT-LM)"]
        CMP[":composeApp (Compose Multiplatform)<br/>3 Screens + SKIE Framework Export"]
        AND[":androidApp (Thin Android Shell)"]
        SHARED[":shared (Pure KMP: Android, iOS, JVM)<br/>MVI ViewModels · WorkoutRepository<br/>PlanValidator · @Serializable Contracts"]

        AND --> CMP
        CMP --> SHARED
        IOS -- "Koin DSL Injection (Offline)" --> SHARED
        IOS --> CMP
    end

    subgraph CloudProxy["Cloud AI Proxy (:server — JVM)"]
        KTOR["Thin Ktor Proxy<br/>SSE/Flow Streaming · Timeouts"]
        KOOG["JetBrains Koog 1.0 Agent<br/>Deterministic Tool Calling<br/>Structured Output + 1x Retry"]
        TEL["AiTelemetryLogger<br/>TTFT · Tokens · Cost · Retries"]
        CAT[("exercise_catalog.json<br/>36 Biomechanics-Tagged<br/>Exercises")]

        KTOR --> KOOG
        KOOG --> CAT
        KOOG --> TEL
    end

    GEMINI["Google Gemini API<br/>(GEMINI_API_KEY env only)"]

    SHARED -- "HTTPS / SSE Flow" --> KTOR
    SHARED -. "Shared JVM Domain Contracts & PlanValidator" .-> KTOR
    KOOG <--> GEMINI
```

**Why MVI over standard MVVM:** The AI adaptation flow (`Idle -> Streaming -> DiffReady -> Applied / Error`) behaves as a strict finite state machine. Modeling it with a single immutable `UiState` prevents impossible UI states (such as an active *Apply* action during an interrupted stream or a stale diff rendered alongside a fresh error) and makes state transitions deterministically testable with `Turbine`.

### Key Architectural Decisions (ADRs)

| ADR | Decision | Engineering Rationale |
| :--- | :--- | :--- |
| **[ADR-001](docs/adr/001-deterministic-tool-calling-over-rag.md)** | Deterministic Tool Calling + Structured Outputs over Vector RAG | Prevents hallucinated exercise IDs and contraindication leaks during injury adaptation; 100% auditable via shared `PlanValidator`. |
| **[ADR-002](docs/adr/002-hybrid-edge-cloud-inference.md)** | Hybrid Edge (iOS On-Device) + Cloud (Ktor/Koog) | Keeps daily health check-ins private, offline-capable, and $0 API cost while reserving frontier cloud reasoning for multi-constraint plan diffs. |
| **[ADR-003](docs/adr/003-kmp-shared-domain-and-swift-boundary.md)** | Pure KMP `:shared` (`jvm` + Mobile) + SKIE/SPM | Reuses exact `@Serializable` contracts across Android, iOS, and Ktor server; follows 2026 `com.android.kotlin.multiplatform.library` and Swift-ergonomic interop standards. |

---

## Verification, Testing & AI Evals

AI features are treated as production software—verified continuously rather than checked manually:

* **Static Analysis & Formatting:** `ktlint` + `Detekt` enforced on every commit in GitHub Actions CI.
* **Cross-Platform CI Matrix:** Every push compiles `:androidApp:assembleDebug`, links `:composeApp:linkDebugFrameworkIosSimulatorArm64`, and runs `:shared:jvmTest` + `:server:test`.
* **MVI State & Persistence Tests:** Shared `ViewModel` state transitions (`Idle -> Streaming -> DiffReady -> Applied`, error recovery) tested deterministically with `kotlinx-coroutines-test`, `Turbine`, and `MapSettings`.
* **Automated Prompt Evals (`server/src/test`):** 5–10 injury test cases (`elbow_pain`, `lower_back_strain`, `knee_pain`, `shoulder_impingement`, `wrist_pain`, and multi-constraint prompts) asserting:
  1. Valid `PlanAdaptationDiff` JSON schema parsing.
  2. **100%** of returned `exerciseId`s exist in `data/exercise_catalog.json`.
  3. **0** contraindicated exercises remain in `updatedPlan`.

---

## Measured Performance & Telemetry

All cloud adaptation requests pass through `AiTelemetryLogger`; on-device memory is profiled via Xcode Instruments on physical iPhone hardware.

| Metric | Measured Value | Notes |
| :--- | :--- | :--- |
| **Cloud Time-to-First-Token (TTFT)** | `[TBD — Task 5]` ms | Avg / p95 across Prompt Eval suite via Ktor SSE |
| **Total Adaptation Latency** | `[TBD — Task 5]` ms | Includes Koog tool calls + `PlanValidator` gate |
| **Est. Cost per Adaptation** | `$[TBD — Task 5]` | Google Gemini API (prompt + completion tokens) |
| **Validation Self-Correction Rate** | `[TBD — Task 5]` % | Bounded max-1 retry triggers across eval suite |
| **Prompt Eval Pass Rate** | `[TBD — Task 5]` / `[TBD]` | 0 hallucinated IDs, 0 contraindication violations |
| **iOS On-Device Inference RAM** | `[TBD — Task 5]` MB | Peak footprint on physical iPhone in Airplane Mode |

---

## Local Setup & Verification Commands

### Prerequisites
* JDK 17+, Android Studio / IntelliJ IDEA (KMP plugin)
* macOS + Xcode (for iOS builds and physical iPhone deployment)
* Google AI Studio API key (`GEMINI_API_KEY`) for live `:server` runs

### 1. Run Quality Checks & Tests
```bash
# Formatting & static analysis
./gradlew ktlintCheck detekt

# Fast shared domain, persistence & MVI Turbine tests
./gradlew :shared:jvmTest

# Offline-safe server unit tests
./gradlew :server:test

# Verify Android APK & iOS Framework compilation
./gradlew :androidApp:assembleDebug
./gradlew :composeApp:linkDebugFrameworkIosSimulatorArm64
```

### 2. Run the Cloud AI Proxy & Live Prompt Evals
```bash
export GEMINI_API_KEY="your-api-key-here"

# Start Ktor + Koog 1.0 proxy locally
./gradlew :server:run

# Run automated Gemini Prompt Evals & print telemetry summary
./gradlew :server:test -PrunPromptEvals=true
```

### 3. Run on Physical iPhone
1. Open `iosApp/iosApp.xcodeproj` in Xcode.
2. Select your Apple Developer signing team and physical iPhone target.
3. Press `Cmd + R` to deploy and test both Cloud Adaptation and Airplane Mode Quick Check-in.

---

## Documentation
* [`AGENTS.md`](AGENTS.md) — Engineering standards & verification protocol for AI-assisted workflows
* [`docs/PLAN.md`](docs/PLAN.md) — 14-day Vertical Slice MVP specification & Definition of Done
* [`docs/adr/`](docs/adr/) — Architecture Decision Records