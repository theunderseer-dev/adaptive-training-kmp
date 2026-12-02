package com.adaptivetraining.domain

import com.adaptivetraining.data.catalog.BundledCatalogDataSource
import com.adaptivetraining.domain.fixture.DefaultWeeklyPlanFixture
import com.adaptivetraining.domain.model.ActiveAdaptationContext
import com.adaptivetraining.domain.model.AdaptationErrorCode
import com.adaptivetraining.domain.model.AdaptationErrorPayload
import com.adaptivetraining.domain.model.AdaptationStreamEvent
import com.adaptivetraining.domain.model.AiTelemetryRecord
import com.adaptivetraining.domain.model.CheckInEntry
import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.domain.model.ExerciseSubstitution
import com.adaptivetraining.domain.model.LocalAssessmentResult
import com.adaptivetraining.domain.model.PlanAdaptationDiff
import com.adaptivetraining.domain.model.PlanAdaptationRequest
import com.adaptivetraining.domain.model.PlanAdaptationResponse
import com.adaptivetraining.domain.model.ReadinessLevel
import com.adaptivetraining.domain.validation.PlanValidationResult
import com.adaptivetraining.domain.validation.PlanValidator
import com.adaptivetraining.testutil.TestDispatcherProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogAndDomainSerializationTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    @Test
    fun catalogParsesAllExercisesWithUniqueNonBlankFields() =
        runTest {
            val dispatchers =
                TestDispatcherProvider(
                    testDispatcher = kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler),
                )
            val rawCatalog = BundledCatalogDataSource(dispatchers).loadRawCatalogJson()
            val exercises = json.decodeFromString(ListSerializer(Exercise.serializer()), rawCatalog)

            assertEquals(EXPECTED_CATALOG_COUNT, exercises.size)
            assertEquals(exercises.size, exercises.map(Exercise::id).distinct().size)
            assertTrue(exercises.all { it.id.isNotBlank() && it.name.isNotBlank() })
            assertTrue(exercises.all { it.movementPattern.isNotBlank() && it.targetMuscles.isNotEmpty() })
        }

    @Test
    fun defaultWeeklyPlanFixtureHasFullReferentialIntegrityAgainstCatalog() =
        runTest {
            val dispatchers =
                TestDispatcherProvider(
                    testDispatcher = kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler),
                )
            val rawCatalog = BundledCatalogDataSource(dispatchers).loadRawCatalogJson()
            val catalog = json.decodeFromString(ListSerializer(Exercise.serializer()), rawCatalog)
            val fixturePlan = DefaultWeeklyPlanFixture.create()
            val validator = PlanValidator(dispatchers)

            assertEquals(EXPECTED_FIXTURE_DAYS, fixturePlan.days.size)
            assertTrue(fixturePlan.days.all { it.items.isNotEmpty() })

            val validation = validator.validatePlan(plan = fixturePlan, catalog = catalog)
            assertIs<PlanValidationResult.Valid>(validation)
        }

    @Test
    fun domainModelsRoundTripThroughJsonSerialization() {
        val basePlan = DefaultWeeklyPlanFixture.create()
        val diff =
            PlanAdaptationDiff(
                summary = "Replaced elbow-loaded horizontal press with Pec Deck Machine Fly.",
                detectedConstraints = listOf("elbow_pain"),
                substitutions =
                    listOf(
                        ExerciseSubstitution(
                            dayOfWeek = "Monday",
                            originalExerciseId = "barbell_bench_press",
                            replacementExerciseId = "pec_deck_machine_fly",
                            reason = "Eliminates elbow extension load while keeping pectoral stimulus.",
                        ),
                    ),
                updatedPlan = basePlan,
            )
        val encodedDiff = json.encodeToString(PlanAdaptationDiff.serializer(), diff)
        assertEquals(diff, json.decodeFromString(PlanAdaptationDiff.serializer(), encodedDiff))

        val telemetry =
            AiTelemetryRecord(
                requestId = "req_001",
                ttftMs = 410L,
                totalLatencyMs = 1820L,
                promptTokens = 620,
                completionTokens = 290,
                estimatedCostUsd = 0.0014,
                validationRetries = 0,
            )
        val encodedTelemetry = json.encodeToString(AiTelemetryRecord.serializer(), telemetry)
        assertEquals(telemetry, json.decodeFromString(AiTelemetryRecord.serializer(), encodedTelemetry))

        val checkIn =
            CheckInEntry(
                id = "checkin_001",
                recordedAtEpochMs = 1_764_500_000_000L,
                painScore = 6,
                fatigueScore = 4,
                note = "Right elbow hurts on pressing",
                assessment =
                    LocalAssessmentResult(
                        readinessLevel = ReadinessLevel.LOW,
                        shortAdvice = "Adapt upper push movements before training.",
                        recommendCloudAdaptation = true,
                    ),
            )
        val encodedCheckIn = json.encodeToString(CheckInEntry.serializer(), checkIn)
        assertEquals(checkIn, json.decodeFromString(CheckInEntry.serializer(), encodedCheckIn))

        val context =
            ActiveAdaptationContext(
                summary = "Swapped bench press for pec deck fly.",
                detectedConstraints = listOf("elbow_pain"),
                substitutionCount = 1,
            )
        val encodedContext = json.encodeToString(ActiveAdaptationContext.serializer(), context)
        assertEquals(context, json.decodeFromString(ActiveAdaptationContext.serializer(), encodedContext))
    }

    @Test
    fun adaptationApiAndStreamEventsRoundTripThroughJsonSerialization() {
        val basePlan = DefaultWeeklyPlanFixture.create()
        val request = PlanAdaptationRequest(userConstraint = "right elbow hurts", currentPlan = basePlan)
        assertEquals(
            request,
            json.decodeFromString(
                PlanAdaptationRequest.serializer(),
                json.encodeToString(PlanAdaptationRequest.serializer(), request),
            ),
        )

        val telemetry = AiTelemetryRecord("req_2", 320L, 1450L, 500, 210, 0.0011, 1)
        val diff =
            PlanAdaptationDiff(
                summary = "Swapped pull-ups for straight-arm pulldown.",
                detectedConstraints = listOf("elbow_pain"),
                substitutions = emptyList(),
                updatedPlan = basePlan,
            )
        val response = PlanAdaptationResponse(diff = diff, telemetry = telemetry)
        assertEquals(
            response,
            json.decodeFromString(
                PlanAdaptationResponse.serializer(),
                json.encodeToString(PlanAdaptationResponse.serializer(), response),
            ),
        )

        val streamEvents: List<AdaptationStreamEvent> =
            listOf(
                AdaptationStreamEvent.Status(stage = "tool_call", message = "Filtering exercise catalog"),
                AdaptationStreamEvent.RationaleChunk(text = "Avoiding elbow flexion stress..."),
                AdaptationStreamEvent.Completed(diff = diff, telemetry = telemetry),
                AdaptationStreamEvent.Failed(
                    error =
                        AdaptationErrorPayload(
                            code = AdaptationErrorCode.UPSTREAM_TIMEOUT,
                            message = "Model timed out after 30s",
                            retryable = true,
                        ),
                ),
            )
        streamEvents.forEach { event ->
            val encoded = json.encodeToString(AdaptationStreamEvent.serializer(), event)
            assertEquals(event, json.decodeFromString(AdaptationStreamEvent.serializer(), encoded))
        }
    }

    private companion object {
        const val EXPECTED_CATALOG_COUNT = 36
        const val EXPECTED_FIXTURE_DAYS = 4
    }
}
