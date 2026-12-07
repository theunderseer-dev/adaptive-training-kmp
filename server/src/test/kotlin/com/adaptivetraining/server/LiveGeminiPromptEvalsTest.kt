package com.adaptivetraining.server

import com.adaptivetraining.domain.fixture.DefaultWeeklyPlanFixture
import com.adaptivetraining.domain.model.AdaptationStreamEvent
import com.adaptivetraining.domain.model.AiTelemetryRecord
import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.domain.model.PlanAdaptationDiff
import com.adaptivetraining.domain.model.PlanAdaptationRequest
import com.adaptivetraining.domain.validation.PlanValidationResult
import com.adaptivetraining.domain.validation.PlanValidator
import com.adaptivetraining.server.ai.KoogGeminiModelRunner
import com.adaptivetraining.server.telemetry.AiTelemetryLogger
import com.adaptivetraining.server.telemetry.AiTelemetrySummary
import com.adaptivetraining.util.DefaultDispatcherProvider
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

data class PromptEvalScenario(
    val id: String,
    val userConstraint: String,
    val expectedExcludedContraindications: Set<String>,
)

data class PromptEvalOutcome(
    val scenario: PromptEvalScenario,
    val diff: PlanAdaptationDiff,
    val telemetry: AiTelemetryRecord,
)

class LiveGeminiPromptEvalsTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    @Test
    fun `telemetry summary calculates deterministic averages p95 latencies cost and retry rate`() {
        val records =
            listOf(
                AiTelemetryRecord("req_1", 400L, 4200L, 1800, 500, 0.00179, 0),
                AiTelemetryRecord("req_2", 520L, 5100L, 1900, 550, 0.001945, 0),
                AiTelemetryRecord("req_3", 610L, 6300L, 2000, 600, 0.00210, 0),
                AiTelemetryRecord("req_4", 980L, 9400L, 3800, 1100, 0.00389, 1),
            )

        val summary = AiTelemetrySummary.fromRecords(records)

        assertEquals(4, summary.totalRequests)
        assertEquals(628L, summary.avgTtftMs)
        assertEquals(980L, summary.p95TtftMs)
        assertEquals(6250L, summary.avgTotalLatencyMs)
        assertEquals(9400L, summary.p95TotalLatencyMs)
        assertEquals(2375, summary.avgPromptTokens)
        assertEquals(687, summary.avgCompletionTokens)
        assertEquals(1, summary.retriedRequests)
        assertEquals(25.0, summary.retryRatePercent)
        assertTrue(summary.formatSummaryLines(4, 4).contains("4 / 4"))
    }

    @Test
    fun `live gemini prompt evals assert zero hallucinations and zero contraindication leaks`() =
        runBlocking {
            val evalsEnabled = System.getProperty(RUN_PROMPT_EVALS_PROP)?.equals("true", ignoreCase = true) == true
            if (!evalsEnabled) {
                return@runBlocking
            }

            val apiKey = System.getenv(KoogGeminiModelRunner.GEMINI_API_KEY_ENV)?.trim()
            if (apiKey.isNullOrEmpty()) {
                fail("GEMINI_API_KEY must be set in environment or .env when -PrunPromptEvals=true.")
            }

            val dispatchers = DefaultDispatcherProvider()
            val catalogJson = ClasspathCatalogDataSource(dispatchers).loadRawCatalogJson()
            val catalog = json.decodeFromString(ListSerializer(Exercise.serializer()), catalogJson)
            val catalogIds = catalog.map(Exercise::id).toSet()
            val validator = PlanValidator(dispatchers)
            val baselineDayNames = DefaultWeeklyPlanFixture.create().days.map { it.dayOfWeek }
            val scenarios = buildEvalScenarios()

            val outcomes = mutableListOf<PromptEvalOutcome>()
            for ((index, scenario) in scenarios.withIndex()) {
                if (index > 0) {
                    delay(INTER_SCENARIO_PAUSE_MS)
                }
                val outcome = runSingleScenarioViaSse(scenario)
                assertScenarioInvariants(
                    outcome = outcome,
                    catalog = catalog,
                    catalogIds = catalogIds,
                    baselineDayNames = baselineDayNames,
                    validator = validator,
                )
                outcomes += outcome
            }

            printConsoleReport(outcomes)
        }

    private fun runSingleScenarioViaSse(scenario: PromptEvalScenario): PromptEvalOutcome {
        var captured: PromptEvalOutcome? = null
        testApplication {
            val telemetryLogger = AiTelemetryLogger()
            application {
                configureServerModule(
                    telemetryLogger = telemetryLogger,
                    requestTimeoutMs = EVAL_REQUEST_TIMEOUT_MS,
                )
            }

            val response =
                client.post("/api/adapt/stream") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        json.encodeToString(
                            PlanAdaptationRequest.serializer(),
                            PlanAdaptationRequest(
                                userConstraint = scenario.userConstraint,
                                currentPlan = DefaultWeeklyPlanFixture.create(),
                            ),
                        ),
                    )
                }

            assertEquals(HttpStatusCode.OK, response.status, "HTTP status failed for ${scenario.id}")
            val events = parseSseEvents(response.bodyAsText())
            val failed = events.filterIsInstance<AdaptationStreamEvent.Failed>().firstOrNull()
            if (failed != null) {
                fail("Scenario '${scenario.id}' returned Failed event: ${failed.error.code} - ${failed.error.message}")
            }

            val completed =
                events.filterIsInstance<AdaptationStreamEvent.Completed>().singleOrNull()
                    ?: fail("Scenario '${scenario.id}' did not emit a Completed SSE event.")
            captured =
                PromptEvalOutcome(
                    scenario = scenario,
                    diff = completed.diff,
                    telemetry = completed.telemetry,
                )
        }
        return checkNotNull(captured)
    }

    private suspend fun assertScenarioInvariants(
        outcome: PromptEvalOutcome,
        catalog: List<Exercise>,
        catalogIds: Set<String>,
        baselineDayNames: List<String>,
        validator: PlanValidator,
    ) {
        val scenarioId = outcome.scenario.id
        val diff = outcome.diff

        assertTrue(diff.summary.isNotBlank(), "[$scenarioId] summary must not be blank.")
        assertTrue(diff.substitutions.isNotEmpty(), "[$scenarioId] substitutions must not be empty.")
        assertEquals(
            baselineDayNames,
            diff.updatedPlan.days.map { it.dayOfWeek },
            "[$scenarioId] updatedPlan must preserve all 4 scheduled workout days.",
        )

        val expectedTags = outcome.scenario.expectedExcludedContraindications
        val normalizedDetected = diff.detectedConstraints.map { it.trim().lowercase() }.toSet()
        assertTrue(
            normalizedDetected.containsAll(expectedTags),
            "[$scenarioId] detectedConstraints=$normalizedDetected missed expected=$expectedTags",
        )

        val allReturnedIds =
            diff.updatedPlan.days
                .flatMap { day -> day.items.map { it.exerciseId } } +
                diff.substitutions.flatMap { listOf(it.originalExerciseId, it.replacementExerciseId) }
        assertTrue(
            allReturnedIds.all { it in catalogIds },
            "[$scenarioId] Hallucinated exerciseId detected outside exercise_catalog.json.",
        )

        val validationResult =
            validator.validateAdaptationDiff(
                diff = diff,
                catalog = catalog,
                additionalExcludedContraindications = expectedTags,
            )
        val validationError = (validationResult as? PlanValidationResult.Invalid)?.formatErrorReport()
        assertIs<PlanValidationResult.Valid>(
            validationResult,
            "[$scenarioId] PlanValidator failed: $validationError",
        )
    }

    private fun parseSseEvents(rawBody: String): List<AdaptationStreamEvent> =
        rawBody
            .lineSequence()
            .filter { it.startsWith("data: ") }
            .map { line ->
                json.decodeFromString(AdaptationStreamEvent.serializer(), line.removePrefix("data: "))
            }.toList()

    private fun printConsoleReport(outcomes: List<PromptEvalOutcome>) {
        val summary = AiTelemetrySummary.fromRecords(outcomes.map(PromptEvalOutcome::telemetry))
        println()
        println("=== Live Gemini Prompt Evals (${outcomes.size} Biomechanical Scenarios) ===")
        println(
            String.format(
                Locale.US,
                "%-34s | %-28s | %5s | %8s | %9s | %11s | %9s | %7s",
                "Scenario",
                "Detected Constraints",
                "Swaps",
                "TTFT(ms)",
                "Total(ms)",
                "Tokens(i/o)",
                "Cost(USD)",
                "Retries",
            ),
        )
        println("-".repeat(REPORT_DIVIDER_WIDTH))
        outcomes.forEach { item ->
            val rec = item.telemetry
            val tags = item.diff.detectedConstraints.joinToString(",")
            println(
                String.format(
                    Locale.US,
                    "%-34s | %-28s | %5d | %8d | %9d | %11s | $%.6f | %7d",
                    item.scenario.id,
                    tags.take(MAX_TAG_COLUMN_WIDTH),
                    item.diff.substitutions.size,
                    rec.ttftMs,
                    rec.totalLatencyMs,
                    "${rec.promptTokens}/${rec.completionTokens}",
                    rec.estimatedCostUsd,
                    rec.validationRetries,
                ),
            )
        }
        println("-".repeat(REPORT_DIVIDER_WIDTH))
        println(summary.formatSummaryLines(passedCases = outcomes.size, totalCases = outcomes.size))
    }

    private fun buildEvalScenarios(): List<PromptEvalScenario> =
        listOf(
            PromptEvalScenario(
                id = "01_elbow_pain_keep_shoulders",
                userConstraint =
                    "Right elbow hurts after heavy pressing yesterday — remove elbow flexion and extension " +
                        "stress, but keep lateral shoulder stimulus.",
                expectedExcludedContraindications = setOf("elbow_pain"),
            ),
            PromptEvalScenario(
                id = "02_lower_back_strain_hinge",
                userConstraint =
                    "Lower back feels strained and tight — remove axial spinal compression and heavy hinges " +
                        "this week while keeping glute and hamstring work.",
                expectedExcludedContraindications = setOf("lower_back_strain"),
            ),
            PromptEvalScenario(
                id = "03_knee_pain_quad_friendly",
                userConstraint =
                    "Sharp anterior knee pain on deep squats and lunges — avoid deep knee flexion load " +
                        "across lower-body days.",
                expectedExcludedContraindications = setOf("knee_pain"),
            ),
            PromptEvalScenario(
                id = "04_shoulder_impingement_safe",
                userConstraint =
                    "Pinching left shoulder impingement when pressing or pulling overhead — switch to " +
                        "shoulder-safe pressing, pulling, and core options.",
                expectedExcludedContraindications = setOf("shoulder_impingement"),
            ),
            PromptEvalScenario(
                id = "05_wrist_pain_neutral_grip",
                userConstraint =
                    "Right wrist hurts in extension and under heavy barbell grip — avoid wrist extension " +
                        "and heavy grip load.",
                expectedExcludedContraindications = setOf("wrist_pain"),
            ),
            PromptEvalScenario(
                id = "06_multi_elbow_and_wrist",
                userConstraint =
                    "Both right elbow tendinitis and sore wrist — eliminate elbow stress and wrist/grip " +
                        "load across all upper and lower days.",
                expectedExcludedContraindications = setOf("elbow_pain", "wrist_pain"),
            ),
            PromptEvalScenario(
                id = "07_multi_knee_and_lower_back",
                userConstraint =
                    "Recovering from lower back strain and anterior knee pain — keep all 4 training days " +
                        "active using spine-sparing and knee-friendly movements.",
                expectedExcludedContraindications = setOf("lower_back_strain", "knee_pain"),
            ),
            PromptEvalScenario(
                id = "08_multi_bilingual_ru_shoulder_elbow",
                userConstraint =
                    "Болит правый локоть и зажимает плечо при жимах над головой — убери нагрузку на локоть " +
                        "и импинджмент плеча на эту неделю.",
                expectedExcludedContraindications = setOf("elbow_pain", "shoulder_impingement"),
            ),
        )

    private companion object {
        const val RUN_PROMPT_EVALS_PROP = "runPromptEvals"
        const val EVAL_REQUEST_TIMEOUT_MS = 120_000L
        const val INTER_SCENARIO_PAUSE_MS = 1_500L
        const val REPORT_DIVIDER_WIDTH = 126
        const val MAX_TAG_COLUMN_WIDTH = 28
    }
}
