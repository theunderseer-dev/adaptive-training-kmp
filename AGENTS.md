# AGENTS.md

Persistent engineering rules for AI coding agents working in this repository.
For MVP scope, domain contracts, and the 5-task sprint roadmap, read `docs/PLAN.md`.
For architectural rationale, consult `docs/adr/`.

## 1. Tech Stack & Module Architecture

Follow official 2026 Android Developers & JetBrains KMP conventions:

* **`:shared` (Pure KMP Library — zero Compose dependencies):**
  * Plugins/Targets: `com.android.kotlin.multiplatform.library` (`android {}`), `jvm()`, `iosArm64()`, `iosSimulatorArm64()`.
  * Why `jvm()`: enables `:server` to directly reuse `@Serializable` domain contracts and validation logic with zero DTO duplication.
  * Layers: Clean Architecture (`domain`, `data`, `presentation`) with MVI Unidirectional Data Flow using official Jetpack KMP `androidx.lifecycle:lifecycle-viewmodel`.
* **`:composeApp` (Compose Multiplatform UI Library):**
  * Plugins/Targets: `com.android.kotlin.multiplatform.library`, `iosArm64()`, `iosSimulatorArm64()`, plus **SKIE** (Swift/Kotlin Interface Enhancer) on the exported iOS framework.
  * Hosts the 3 shared MVP screens and `composeResources` (`exercise_catalog.json`).
* **`:androidApp` (Thin Android Application Shell):**
  * Plugin: `com.android.application` (kept separate from KMP library modules per AGP 9/10 standards).
* **`iosApp/` (Xcode SwiftUI Host & Edge AI):**
  * **Swift Package Manager (SPM) only — never use CocoaPods.**
  * Native Swift wrapper (`Apple Foundation Models` or `LiteRT-LM` via SPM) implementing `LocalAssessmentEngine` and injected into Koin at iOS startup.
* **`:server` (Cloud AI Proxy — JVM):**
  * Thin **Ktor** proxy + JetBrains **Koog 1.0** backed by **Google Gemini API** (Deterministic Tool Calling + Structured Outputs + SSE/Flow streaming + AI Telemetry Logger + bounded validation retry).
* **DI & Persistence:**
  * **Koin (standard Kotlin DSL only — no KSP/Annotations)** for fast builds and clean Swift `LocalAssessmentEngine` injection.
  * **Persistence** strictly behind `WorkoutRepository`: read-only `data/exercise_catalog.json` parsed with `kotlinx.serialization`; read/write active `WeeklyPlan` and check-in history stored as serialized JSON via **`multiplatform-settings`**. Do not introduce SQLDelight or Room KMP in this MVP.
* **Quality & Verification Stack:** `ktlint`, `Detekt`, `kotlin.test`, `kotlinx-coroutines-test`, `Turbine`, and `multiplatform-settings-test` (`MapSettings`).

## 2. Environment Constraints

* Local development runs on **macOS + Xcode + physical iPhone**.
* **No physical Android device is available locally.** Android compilation and shared unit tests must always stay green locally via Gradle and remotely via GitHub Actions CI.

## 3. Build & Verification Commands

Run the relevant checks after every meaningful change before finishing a task:

* Code style & static analysis: `./gradlew ktlintCheck detekt`
* Shared unit & MVI tests (fast JVM): `./gradlew :shared:jvmTest`
* Shared iOS simulator tests (macOS): `./gradlew :shared:iosSimulatorArm64Test`
* Android app compilation: `./gradlew :androidApp:assembleDebug`
* iOS framework compilation: `./gradlew :composeApp:linkDebugFrameworkIosSimulatorArm64`
* Server unit tests (offline-safe): `./gradlew :server:test`
* Live Gemini Prompt Evals (requires `GEMINI_API_KEY`): `./gradlew :server:test -PrunPromptEvals=true`

## 4. Concurrency, Threading & Main-Safety Rules

Follow official Android Developers Coroutines and Apple Swift Concurrency best practices to eliminate UI jank and thread-pool starvation:

1. **Main-Safety by Design (Android & KMP):**
   * `@Composable` functions and `ViewModel` (`viewModelScope` running on `Dispatchers.Main.immediate`) must remain 100% non-blocking: never perform disk I/O, `multiplatform-settings` access, JSON serialization/parsing, network calls, or `PlanValidator` checks on the UI thread.
   * Every `suspend` function in `WorkoutRepository`, network clients, and domain services must be **main-safe**, switching internally via `withContext(dispatchers.io)` (disk/network) or `withContext(dispatchers.default)` (CPU-bound JSON parsing, catalog filtering, validation).
   * In Compose UI, keep composables pure and collect state lifecycle-safely via `collectAsStateWithLifecycle()`.
2. **Injectable Dispatchers (No Hardcoded Dispatchers):**
   * Never hardcode `Dispatchers.IO` or `Dispatchers.Default` directly inside repositories or domain classes. Inject a `DispatcherProvider` (`main`, `io`, `default`) via Koin DSL so `commonTest` can deterministically inject `TestDispatcher`s.
3. **Structured Concurrency & Cancellation Hygiene:**
   * Never use `GlobalScope`. Tie coroutines strictly to `viewModelScope` or `coroutineScope`; cancel any active streaming adaptation `Job` before starting a new request.
   * Never swallow `CancellationException` inside broad `catch (e: Exception)` blocks—always rethrow it.
   * Update MVI `MutableStateFlow` atomically via `.update { ... }`.
4. **iOS Swift Concurrency (`@MainActor` Protection):**
   * In `iosApp/`, isolate model loading, tokenization, and on-device inference (`Apple Foundation Models` / `LiteRT-LM`) inside a dedicated Swift `actor` (never on `@MainActor`) so heavy ML work stays off the UI thread across Swift 6 / 6.2+ isolation semantics before returning via SKIE `async throws` bridging.
   * Never block Swift's cooperative thread pool with `DispatchSemaphore.wait()`, synchronous locks held across `await`, or `Thread.sleep`. Respect cooperative cancellation via `Task.checkCancellation()`.
5. **Server Non-Blocking I/O (`:server`):**
   * Never block Ktor event-loop threads; keep Koog/Gemini calls suspending and offload any blocking local file/catalog reads to `Dispatchers.IO`.

## 5. Non-Negotiable Rules

1. **Zero Hardcoded Secrets:** Never store LLM API keys in `:shared`, `:composeApp`, `:androidApp`, or `iosApp/`. Read `GEMINI_API_KEY` exclusively via `System.getenv("GEMINI_API_KEY")` inside `:server`. Keep `.env` in `.gitignore`.
2. **No Hallucinated Exercises:** Every `exerciseId` in `PlanAdaptationDiff` must exist in `data/exercise_catalog.json` and respect excluded `contraindications`. Enforce deterministic server-side validation with max 1 bounded retry and a safe fallback. Do not add vector DBs or RAG pipelines.
3. **Swift Interop Ergonomics:** Keep Swift-facing KMP interfaces (`LocalAssessmentEngine`, `LocalAssessmentResult`, Koin startup helper) flat and idiomatic. Rely on SKIE for Swift-friendly `async`/`await`, `AsyncSequence`, and enums—never leak raw Obj-C boilerplate into `iosApp/`.
4. **Strict Scope Guardrails:** Do not add authentication, user accounts, subscriptions/paywalls, video players, workout timers, or multi-device cloud sync.
5. **Minimalist UI:** Keep Compose Multiplatform UI clean, high-contrast, and Apple-inspired with generous whitespace. Stick strictly to the 3 MVP screens.
6. **Verify Before Finishing:** Never leave failing tests, `ktlint`/`Detekt` violations, broken imports, or unused boilerplate.

## 6. Working Protocol

* Before editing, inspect the target module and verify the active task's Definition of Done (DoD) in `docs/PLAN.md`.
* Keep platform-specific code isolated in `androidMain`, `iosMain`, `:androidApp`, or `iosApp/`; business logic, domain validation, and MVI ViewModels belong in `:shared` (`commonMain`).
* Every new or modified `@Serializable` domain model or MVI state transition must include unit tests in `:shared` (`commonTest`).

## 7. Git & PR Workflow

* **Branch Naming:** Name branches strictly by feature or intent (`feat/<feature-slug>`, `fix/<issue-slug>`, `chore/<slug>`). Never include task numbers (`task-1-...`).
* **Post-Push PR Description:** Immediately after pushing a branch to `origin` ahead of opening a PR, output a copy-pasteable PR title (Conventional Commits) and description in chat using **`Summary` -> `Changes` -> `Verification`** (plus **`Screenshots / Demo`** only when UI changes visually):
  * **`Summary`:** 2–3 sentences explaining *why* the change exists and the architectural context/ADRs involved.
  * **`Changes`:** Group by capability/module and highlight non-obvious engineering decisions or trade-offs rather than restating file diffs line-by-line.
  * **`Verification`:** List concrete automated test scenarios, invariants, and local/device targets verified—never write tautological filler (e.g., "0 issues", "passes cleanly") and never include an `Out of Scope` section.
