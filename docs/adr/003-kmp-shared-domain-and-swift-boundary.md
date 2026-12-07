# ADR-003: KMP Modularization, Shared JVM Contracts & Swift Interop Ergonomics

* **Status:** Accepted
* **Date:** 2026-11-30
* **Context:** Adaptive Training KMP MVP (`:shared`, `:composeApp`, `:androidApp`, `iosApp/`, `:server`)

## Context

In production KMP teams (2026), adoption rarely fails because of Kotlin itself—it fails due to two recurring bottlenecks:
1. **Tight coupling between UI, Android application plugins, and shared logic**, which breaks clean server-side reuse and violates modern Android Gradle Plugin (AGP 9/10) requirements (`com.android.kotlin.multiplatform.library`).
2. **Poor iOS developer ergonomics**, where raw Objective-C headers expose awkward Kotlin `suspend` functions, un-ergonomic `Flow` collectors, and CocoaPods build friction.

We also need to balance speed for a 14-day Vertical Slice MVP against demonstrating pragmatic, production-ready architecture across Android, iOS, and JVM backend.

## Decision

1. **Four-Module Separation (2026 Android Developers Best Practice):**
   * **`:shared` (Pure KMP Library):** Applies `com.android.kotlin.multiplatform.library` alongside `jvm()`, `iosArm64()`, and `iosSimulatorArm64()`. Contains zero Compose dependencies. This lets `:server` depend directly on `project(":shared")` to reuse `@Serializable` models and `PlanValidator` with zero contract drift.
   * **`:composeApp` (Compose Multiplatform UI Library):** Shares the 3 minimalist MVP screens across Android and iOS for fast, consistent iteration, while keeping UI strictly decoupled from `:shared` domain/MVI logic.
   * **`:androidApp` (Thin `com.android.application` Shell):** Isolated from KMP library modules per official AGP 9/10 guidelines.
   * **`iosApp/` (SwiftUI Host & Edge AI):** Consumes the exported iOS framework and owns native Swift integrations.
2. **Pragmatic Shared Logic vs. Shared UI Posture:**
   * All business logic, MVI ViewModels (official Jetpack KMP `lifecycle-viewmodel`), repository contracts, and validation live in `:shared`.
   * For this 3-screen MVP, Compose Multiplatform shares the UI to maximize delivery speed; because `:shared` exposes clean ViewModels and states, any high-touch iOS screen can be swapped to native SwiftUI incrementally without rewriting domain logic.
3. **Swift Interop Ergonomics (No CocoaPods):**
   * Use **Swift Package Manager (SPM)** and Apple system frameworks exclusively for iOS dependencies (zero CocoaPods).
   * Enable **SKIE (Swift/Kotlin Interface Enhancer)** on the exported framework so Kotlin `StateFlow` and `enum`/`sealed` types (`ReadinessLevel`) map cleanly to Swift `AsyncSequence` and exhaustive `switch` statements. Scope `SuspendInterop.Enabled(false)` to `LocalAssessmentEngine` in `composeApp/build.gradle.kts` so Swift 6 implements Clang's native `assess(painScore:fatigueScore:note:) async throws` protocol witness cleanly without exposing `__assess` double-underscore stubs.
   * Inject `SwiftLocalAssessmentEngine` into **Koin (Kotlin DSL, no KSP)** via `ComposeIosBootstrap.shared.start(localAssessmentEngine:)` at `iosApp` startup.

## Consequences

### Positive
* **Single source of truth end-to-end:** Android, iOS, and the Ktor JVM server compile against the exact same `@Serializable` domain contracts.
* **Future-proof Gradle setup:** Fully aligned with official Android Developers KMP library plugin guidance.
* **Fast, reliable CI & testing:** Pure Kotlin MVI ViewModels run in milliseconds on `:shared:jvmTest` using `kotlinx-coroutines-test`, `Turbine`, and `MapSettings`, while CI continuously verifies Android APK assembly and iOS framework linking.

### Trade-offs
* **Slight initial Gradle boilerplate:** Separating `:androidApp`, `:composeApp`, and `:shared` adds one extra module compared to a single-module template, paid back immediately through clean server model sharing and zero Compose leakage into `:server`.