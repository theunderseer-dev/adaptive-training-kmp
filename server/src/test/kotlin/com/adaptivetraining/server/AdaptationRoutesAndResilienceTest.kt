package com.adaptivetraining.server

import com.adaptivetraining.domain.fixture.DefaultWeeklyPlanFixture
import com.adaptivetraining.domain.model.AdaptationErrorCode
import com.adaptivetraining.domain.model.AdaptationErrorPayload
import com.adaptivetraining.domain.model.AdaptationStreamEvent
import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.domain.model.ExerciseSubstitution
import com.adaptivetraining.domain.model.PlanAdaptationDiff
import com.adaptivetraining.domain.model.PlanAdaptationRequest
import com.adaptivetraining.domain.model.PlanAdaptationResponse
import com.adaptivetraining.domain.model.WeeklyPlan
import com.adaptivetraining.domain.model.WorkoutDay
import com.adaptivetraining.domain.model.WorkoutItem
import com.adaptivetraining.domain.validation.PlanValidator
import com.adaptivetraining.server.ai.AdaptationModelRunner
import com.adaptivetraining.server.ai.FindSafeAlternativesArgs
import com.adaptivetraining.server.ai.FindSafeAlternativesTool
import com.adaptivetraining.server.ai.GetCurrentPlanArgs
import com.adaptivetraining.server.ai.GetCurrentPlanTool
import com.adaptivetraining.server.ai.KoogGeminiModelRunner
import com.adaptivetraining.server.ai.ModelGenerationOutput
import com.adaptivetraining.server.service.AdaptationOrchestrator
import com.adaptivetraining.server.service.AdaptationOrchestratorConfig
import com.adaptivetraining.server.telemetry.AiTelemetryLogger
import com.adaptivetraining.server.telemetry.AiTelemetrySample
import com.adaptivetraining.util.DefaultDispatcherProvider
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AdaptationRoutesAndResilienceTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    @Test
    fun `koog deterministic tools return active plan and contraindication-free alternatives`() =
        runTest {
            val dispatchers = DefaultDispatcherProvider()
            val rawCatalog = ClasspathCatalogDataSource(dispatchers).loadRawCatalogJson()
            val catalog = json.decodeFromString(ListSerializer(Exercise.serializer()), rawCatalog)
            val fixturePlan = DefaultWeeklyPlanFixture.create()

            val planJson = GetCurrentPlanTool(fixturePlan, json).execute(GetCurrentPlanArgs())
            assertEquals(fixturePlan, json.decodeFromString(WeeklyPlan.serializer(), planJson))

            val safeJson =
                FindSafeAlternativesTool(catalog, dispatchers, json).execute(
                    FindSafeAlternativesArgs(
                        excludedContraindications = listOf("elbow_pain", "wrist_pain"),
                        targetPattern = "horizontal_push",
                    ),
                )
            val safeExercises = json.decodeFromString(ListSerializer(Exercise.serializer()), safeJson)

            assertTrue(safeExercises.isNotEmpty())
            assertTrue(safeExercises.all { it.movementPattern == "horizontal_push" })
            assertTrue(
                safeExercises.all { ex ->
                    ex.contraindications.none { it in setOf("elbow_pain", "wrist_pain") }
                },
            )
            assertTrue(safeExercises.any { it.id == "pec_deck_machine_fly" })
        }

    @Test
    fun `sse stream endpoint emits status rationale and validated diff with logged telemetry`() =
        testApplication {
            val telemetryLogger = AiTelemetryLogger()
            val validDiff = buildValidElbowSafeDiff()
            val stubRunner =
                AdaptationModelRunner { _, onProgress ->
                    onProgress(
                        AdaptationStreamEvent.Status(
                            stage = "tool_call",
                            message = "Invoking deterministic tool 'findSafeAlternatives'...",
                        ),
                    )
                    ModelGenerationOutput(
                        diff = validDiff,
                        promptTokens = 800,
                        completionTokens = 300,
                        firstActivityLatencyMs = 120L,
                    )
                }

            application {
                configureServerModule(
                    telemetryLogger = telemetryLogger,
                    modelRunnerOverride = stubRunner,
                )
            }

            val response =
                client.post("/api/adapt/stream") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        json.encodeToString(
                            PlanAdaptationRequest.serializer(),
                            PlanAdaptationRequest(userConstraint = "right elbow hurts, keep shoulders"),
                        ),
                    )
                }

            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("event: status"))
            assertTrue(body.contains("event: rationale_chunk"))
            assertTrue(body.contains("event: completed"))

            val events = parseSseDataEvents(body)
            val completed = events.filterIsInstance<AdaptationStreamEvent.Completed>().single()
            assertEquals(validDiff, completed.diff)
            assertEquals(0, completed.telemetry.validationRetries)
            assertEquals(800, completed.telemetry.promptTokens)
            assertEquals(300, completed.telemetry.completionTokens)
            assertEquals(1, telemetryLogger.recentRecords().size)
        }

    @Test
    fun `orchestrator triggers 1x self-correction retry when first response fails PlanValidator`() =
        testApplication {
            val telemetryLogger = AiTelemetryLogger()
            val callCounter = AtomicInteger(0)
            val capturedFeedback = AtomicReference<String?>(null)
            val validDiff = buildValidElbowSafeDiff()
            val retryRunner =
                createRetryCapturingRunner(
                    callCounter = callCounter,
                    capturedFeedback = capturedFeedback,
                    validDiff = validDiff,
                )

            application {
                configureServerModule(
                    telemetryLogger = telemetryLogger,
                    modelRunnerOverride = retryRunner,
                )
            }

            val response =
                client.post("/api/adapt") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        json.encodeToString(
                            PlanAdaptationRequest.serializer(),
                            PlanAdaptationRequest(userConstraint = "right elbow pain"),
                        ),
                    )
                }

            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(2, callCounter.get())

            val feedback = assertNotNull(capturedFeedback.get())
            assertTrue(feedback.contains("invented_bicep_press"))
            assertTrue(feedback.contains("barbell_bench_press"))

            val parsed = json.decodeFromString(PlanAdaptationResponse.serializer(), response.bodyAsText())
            assertEquals(validDiff, parsed.diff)
            assertEquals(1, parsed.telemetry.validationRetries)
            assertEquals(1150, parsed.telemetry.promptTokens)
            assertEquals(440, parsed.telemetry.completionTokens)
        }

    @Test
    fun `orchestrator rejects response with 422 when validation still fails after bounded 1x retry`() =
        testApplication {
            val callCounter = AtomicInteger(0)
            val alwaysInvalidRunner =
                AdaptationModelRunner { _, _ ->
                    callCounter.incrementAndGet()
                    ModelGenerationOutput(
                        diff = buildHallucinatedAndUnsafeDiff(),
                        promptTokens = 400,
                        completionTokens = 150,
                        firstActivityLatencyMs = 80L,
                    )
                }

            application {
                configureServerModule(modelRunnerOverride = alwaysInvalidRunner)
            }

            val response =
                client.post("/api/adapt") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        json.encodeToString(
                            PlanAdaptationRequest.serializer(),
                            PlanAdaptationRequest(userConstraint = "right elbow pain"),
                        ),
                    )
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertEquals(2, callCounter.get())

            val error = json.decodeFromString(AdaptationErrorPayload.serializer(), response.bodyAsText())
            assertEquals(AdaptationErrorCode.VALIDATION_EXHAUSTED, error.code)
            assertTrue(error.retryable)
        }

    @Test
    fun `timeout returns clean typed 504 fallback payload`() =
        testApplication {
            val slowRunner =
                AdaptationModelRunner { _, _ ->
                    delay(SLOW_SIMULATED_MODEL_MS)
                    ModelGenerationOutput(buildValidElbowSafeDiff(), 100, 50, 50L)
                }

            application {
                configureServerModule(
                    requestTimeoutMs = SHORT_TIMEOUT_MS,
                    modelRunnerOverride = slowRunner,
                )
            }

            val timeoutResponse =
                client.post("/api/adapt") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        json.encodeToString(
                            PlanAdaptationRequest.serializer(),
                            PlanAdaptationRequest(userConstraint = "knee pain on squats"),
                        ),
                    )
                }
            assertEquals(HttpStatusCode.GatewayTimeout, timeoutResponse.status)
            val timeoutPayload =
                json.decodeFromString(AdaptationErrorPayload.serializer(), timeoutResponse.bodyAsText())
            assertEquals(AdaptationErrorCode.UPSTREAM_TIMEOUT, timeoutPayload.code)
            assertTrue(timeoutPayload.retryable)
        }

    @Test
    fun `missing gemini api key fails fast with typed 503 error without network call`() =
        testApplication {
            application {
                configureServerModule(apiKeyProvider = { null })
            }

            val response =
                client.post("/api/adapt") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        json.encodeToString(
                            PlanAdaptationRequest.serializer(),
                            PlanAdaptationRequest(userConstraint = "wrist pain"),
                        ),
                    )
                }

            assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
            val error = json.decodeFromString(AdaptationErrorPayload.serializer(), response.bodyAsText())
            assertEquals(AdaptationErrorCode.MISSING_API_KEY, error.code)
            assertEquals("gemini-3.8-flash", KoogGeminiModelRunner.resolveGeminiModel(null).id)
            assertEquals("gemini-4-hydrogen", KoogGeminiModelRunner.resolveGeminiModel("gemini-4-hydrogen").id)
        }

    @Test
    fun `upstream errors redact api key urls`() =
        testApplication {
            val leakyRunner =
                AdaptationModelRunner { _, _ ->
                    throw IllegalStateException(
                        "Request timeout [url=https://generativelanguage.googleapis.com/v1beta?key=AIzaSecret123]",
                    )
                }

            application {
                configureServerModule(modelRunnerOverride = leakyRunner)
            }

            val upstreamResponse =
                client.post("/api/adapt") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        json.encodeToString(
                            PlanAdaptationRequest.serializer(),
                            PlanAdaptationRequest(userConstraint = "elbow pain"),
                        ),
                    )
                }
            assertEquals(HttpStatusCode.ServiceUnavailable, upstreamResponse.status)
            val upstreamError =
                json.decodeFromString(AdaptationErrorPayload.serializer(), upstreamResponse.bodyAsText())
            assertEquals(AdaptationErrorCode.UPSTREAM_UNAVAILABLE, upstreamError.code)
            assertTrue(!upstreamError.message.contains("AIzaSecret123"))
            assertEquals(
                "url=https://example.com?key=<REDACTED>&alt=json Bearer <REDACTED> x-goog-api-key: <REDACTED>",
                AdaptationOrchestrator.redactSecrets(
                    "url=https://example.com?key=AIzaSecret123&alt=json " +
                        "Bearer ya29.secretToken x-goog-api-key: AIzaHeader",
                ),
            )
        }

    @Test
    fun `oversized constraint and oversized plan return 400 invalid request`() =
        testApplication {
            application {
                configureServerModule(apiKeyProvider = { null })
            }

            val oversizedConstraint = "a".repeat(AdaptationOrchestrator.MAX_CONSTRAINT_LENGTH + 1)
            val badRequestResponse =
                client.post("/api/adapt") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        json.encodeToString(
                            PlanAdaptationRequest.serializer(),
                            PlanAdaptationRequest(userConstraint = oversizedConstraint),
                        ),
                    )
                }
            assertEquals(HttpStatusCode.BadRequest, badRequestResponse.status)
            val badError =
                json.decodeFromString(AdaptationErrorPayload.serializer(), badRequestResponse.bodyAsText())
            assertEquals(AdaptationErrorCode.INVALID_REQUEST, badError.code)

            val oversizedPlan =
                WeeklyPlan(
                    id = "too_many_days",
                    weekLabel = "Week",
                    days =
                        List(AdaptationOrchestrator.MAX_PLAN_DAYS + 1) { index ->
                            WorkoutDay("Day$index", "Title", listOf(WorkoutItem("dead_bug", 3, "10")))
                        },
                )
            val badPlanResponse =
                client.post("/api/adapt") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        json.encodeToString(
                            PlanAdaptationRequest.serializer(),
                            PlanAdaptationRequest(userConstraint = "elbow pain", currentPlan = oversizedPlan),
                        ),
                    )
                }
            assertEquals(HttpStatusCode.BadRequest, badPlanResponse.status)

            val hugeBody = "{\"userConstraint\":\"${"x".repeat(70_000)}\"}"
            val tooLargeResponse =
                client.post("/api/adapt") {
                    contentType(ContentType.Application.Json)
                    setBody(hugeBody)
                }
            assertEquals(HttpStatusCode.PayloadTooLarge, tooLargeResponse.status)

            val streamBadResponse =
                client.post("/api/adapt/stream") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        json.encodeToString(
                            PlanAdaptationRequest.serializer(),
                            PlanAdaptationRequest(userConstraint = "   "),
                        ),
                    )
                }
            assertEquals(HttpStatusCode.BadRequest, streamBadResponse.status)
        }

    @Test
    fun `orchestrator bulkhead rejects overlapping adaptation and releases permit on completion`() =
        runBlocking {
            withTimeout(BULKHEAD_TEST_TIMEOUT_MS) {
                val dispatchers = DefaultDispatcherProvider()
                val started = CompletableDeferred<Unit>()
                val gate = CompletableDeferred<Unit>()
                val orchestrator =
                    AdaptationOrchestrator(
                        catalogDataSource = ClasspathCatalogDataSource(dispatchers),
                        planValidator = PlanValidator(dispatchers),
                        modelRunner = { _, _ ->
                            started.complete(Unit)
                            gate.await()
                            ModelGenerationOutput(buildValidElbowSafeDiff(), 500, 200, 100L)
                        },
                        telemetryLogger = AiTelemetryLogger(),
                        dispatchers = dispatchers,
                        config = AdaptationOrchestratorConfig(maxConcurrentAdaptations = 1),
                    )
                val request = PlanAdaptationRequest(userConstraint = "right elbow pain")

                val firstJob = async { orchestrator.adaptPlanStream(request).toList() }
                started.await()

                val secondEvents = orchestrator.adaptPlanStream(request).toList()
                val rejected = secondEvents.filterIsInstance<AdaptationStreamEvent.Failed>().single()
                assertEquals(AdaptationErrorCode.UPSTREAM_UNAVAILABLE, rejected.error.code)

                gate.complete(Unit)
                val firstEvents = firstJob.await()
                assertTrue(
                    firstEvents.any { it is AdaptationStreamEvent.Completed },
                    "Expected Completed event, got: $firstEvents",
                )

                val afterRelease = orchestrator.adaptPlanStream(request).toList()
                assertTrue(
                    afterRelease.any { it is AdaptationStreamEvent.Completed },
                    "Expected Completed after permit release, got: $afterRelease",
                )
            }
        }

    @Test
    fun `uncollected adaptPlanStream flow does not leak bulkhead permits`() =
        runBlocking {
            withTimeout(BULKHEAD_TEST_TIMEOUT_MS) {
                val dispatchers = DefaultDispatcherProvider()
                val orchestrator =
                    AdaptationOrchestrator(
                        catalogDataSource = ClasspathCatalogDataSource(dispatchers),
                        planValidator = PlanValidator(dispatchers),
                        modelRunner = { _, _ ->
                            ModelGenerationOutput(buildValidElbowSafeDiff(), 500, 200, 100L)
                        },
                        telemetryLogger = AiTelemetryLogger(),
                        dispatchers = dispatchers,
                        config = AdaptationOrchestratorConfig(maxConcurrentAdaptations = 1),
                    )
                val request = PlanAdaptationRequest(userConstraint = "right elbow pain")

                val uncollectedFlows = List(3) { orchestrator.adaptPlanStream(request) }
                assertEquals(3, uncollectedFlows.size)

                val collected = orchestrator.adaptPlanStream(request).toList()
                assertTrue(
                    collected.any { it is AdaptationStreamEvent.Completed },
                    "Expected Completed when previous flows were never collected, got: $collected",
                )
            }
        }

    @Test
    fun `telemetry logger uses lite pricing rates for fallback lite models`() {
        val logger = AiTelemetryLogger()
        val flashRecord =
            logger.record(
                AiTelemetrySample(
                    requestId = "flash_1",
                    ttftMs = 200L,
                    totalLatencyMs = 800L,
                    promptTokens = 1_000_000,
                    completionTokens = 1_000_000,
                    validationRetries = 0,
                    modelId = "gemini-3.8-flash",
                ),
            )
        val liteRecord =
            logger.record(
                AiTelemetrySample(
                    requestId = "lite_1",
                    ttftMs = 150L,
                    totalLatencyMs = 500L,
                    promptTokens = 1_000_000,
                    completionTokens = 1_000_000,
                    validationRetries = 0,
                    modelId = "gemini-3.5-flash-lite",
                ),
            )

        assertEquals(2.80, flashRecord.estimatedCostUsd)
        assertEquals(0.50, liteRecord.estimatedCostUsd)
    }

    private fun createRetryCapturingRunner(
        callCounter: AtomicInteger,
        capturedFeedback: AtomicReference<String?>,
        validDiff: PlanAdaptationDiff,
    ): AdaptationModelRunner =
        AdaptationModelRunner { input, _ ->
            val attempt = callCounter.getAndIncrement()
            if (attempt == 0) {
                ModelGenerationOutput(
                    diff = buildHallucinatedAndUnsafeDiff(),
                    promptTokens = 500,
                    completionTokens = 200,
                    firstActivityLatencyMs = 95L,
                )
            } else {
                capturedFeedback.set(input.validationFeedback)
                ModelGenerationOutput(
                    diff = validDiff,
                    promptTokens = 650,
                    completionTokens = 240,
                    firstActivityLatencyMs = 110L,
                )
            }
        }

    private fun parseSseDataEvents(rawSse: String): List<AdaptationStreamEvent> =
        rawSse
            .lineSequence()
            .filter { it.startsWith("data: ") }
            .map { line ->
                json.decodeFromString(AdaptationStreamEvent.serializer(), line.removePrefix("data: "))
            }.toList()

    private fun buildHallucinatedAndUnsafeDiff(): PlanAdaptationDiff =
        PlanAdaptationDiff(
            summary = "Unsafe hallucinated attempt",
            detectedConstraints = listOf("elbow_pain"),
            substitutions =
                listOf(
                    ExerciseSubstitution(
                        dayOfWeek = "Monday",
                        originalExerciseId = "barbell_bench_press",
                        replacementExerciseId = "invented_bicep_press",
                        reason = "Invented movement",
                    ),
                ),
            updatedPlan =
                WeeklyPlan(
                    id = "invalid_plan",
                    weekLabel = "Week 1",
                    days =
                        listOf(
                            WorkoutDay(
                                dayOfWeek = "Monday",
                                title = "Upper",
                                items =
                                    listOf(
                                        WorkoutItem("barbell_bench_press", 3, "8"),
                                        WorkoutItem("invented_bicep_press", 3, "10"),
                                    ),
                            ),
                        ),
                ),
        )

    private fun buildValidElbowSafeDiff(): PlanAdaptationDiff =
        PlanAdaptationDiff(
            summary = "Swapped elbow-loaded presses and pulls for cuff/fly/straight-arm movements.",
            detectedConstraints = listOf("elbow_pain"),
            substitutions =
                listOf(
                    ExerciseSubstitution(
                        dayOfWeek = "Monday",
                        originalExerciseId = "barbell_bench_press",
                        replacementExerciseId = "pec_deck_machine_fly",
                        reason = "Eliminates elbow extension load while keeping chest volume.",
                    ),
                    ExerciseSubstitution(
                        dayOfWeek = "Thursday",
                        originalExerciseId = "pull_up",
                        replacementExerciseId = "straight_arm_cable_pulldown",
                        reason = "Eliminates elbow flexion stress while targeting lats.",
                    ),
                ),
            updatedPlan = buildValidElbowSafePlan(),
        )

    private fun buildValidElbowSafePlan(): WeeklyPlan =
        WeeklyPlan(
            id = "elbow_safe_plan",
            weekLabel = "Week 1 · Elbow-Safe Adaptation",
            days =
                listOf(
                    WorkoutDay(
                        dayOfWeek = "Monday",
                        title = "Upper Push & Core",
                        items =
                            listOf(
                                WorkoutItem("pec_deck_machine_fly", 3, "12-15"),
                                WorkoutItem("cable_lateral_raise_cuff", 3, "12-15"),
                                WorkoutItem("forearm_plank", 3, "45s"),
                            ),
                    ),
                    WorkoutDay(
                        dayOfWeek = "Tuesday",
                        title = "Lower Strength & Hinge",
                        items =
                            listOf(
                                WorkoutItem("barbell_back_squat", 4, "6-8"),
                                WorkoutItem("romanian_deadlift_dumbbell", 3, "8-10"),
                                WorkoutItem("dead_bug", 3, "10/side"),
                            ),
                    ),
                    WorkoutDay(
                        dayOfWeek = "Thursday",
                        title = "Upper Pull",
                        items =
                            listOf(
                                WorkoutItem("straight_arm_cable_pulldown", 4, "10-12"),
                                WorkoutItem("band_pull_apart", 3, "15-20"),
                            ),
                    ),
                    WorkoutDay(
                        dayOfWeek = "Saturday",
                        title = "Full-Body Conditioning & Mobility",
                        items =
                            listOf(
                                WorkoutItem("glute_bridge_floor", 3, "12"),
                                WorkoutItem("step_up_low_box", 3, "10/leg"),
                                WorkoutItem("thoracic_open_book", 2, "8/side"),
                            ),
                    ),
                ),
        )

    private companion object {
        const val SHORT_TIMEOUT_MS = 60L
        const val SLOW_SIMULATED_MODEL_MS = 500L
        const val BULKHEAD_TEST_TIMEOUT_MS = 10_000L
    }
}
