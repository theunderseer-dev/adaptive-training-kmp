package com.adaptivetraining.presentation

import app.cash.turbine.test
import com.adaptivetraining.data.catalog.BundledCatalogDataSource
import com.adaptivetraining.data.repository.SettingsWorkoutRepository
import com.adaptivetraining.domain.ai.CloudAdaptationService
import com.adaptivetraining.domain.ai.ReadinessSafetyPolicy
import com.adaptivetraining.domain.ai.RuleBasedLocalAssessmentEngine
import com.adaptivetraining.domain.model.AdaptationErrorCode
import com.adaptivetraining.domain.model.AdaptationErrorPayload
import com.adaptivetraining.domain.model.AdaptationStreamEvent
import com.adaptivetraining.domain.model.AiTelemetryRecord
import com.adaptivetraining.domain.model.ExerciseSubstitution
import com.adaptivetraining.domain.model.LocalAssessmentResult
import com.adaptivetraining.domain.model.PlanAdaptationDiff
import com.adaptivetraining.domain.model.ReadinessLevel
import com.adaptivetraining.domain.model.WeeklyPlan
import com.adaptivetraining.domain.model.WorkoutDay
import com.adaptivetraining.domain.model.WorkoutItem
import com.adaptivetraining.domain.repository.WorkoutRepository
import com.adaptivetraining.domain.validation.PlanValidator
import com.adaptivetraining.presentation.adapt.AdaptPlanIntent
import com.adaptivetraining.presentation.adapt.AdaptPlanViewModel
import com.adaptivetraining.presentation.adapt.AdaptStep
import com.adaptivetraining.presentation.checkin.CheckInIntent
import com.adaptivetraining.presentation.checkin.CheckInViewModel
import com.adaptivetraining.presentation.weeklyplan.WeeklyPlanIntent
import com.adaptivetraining.presentation.weeklyplan.WeeklyPlanViewModel
import com.adaptivetraining.testutil.TestDispatcherProvider
import com.russhwolf.settings.MapSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MviViewModelsTest {
    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun adaptViewModelTransitionsIdleStreamingDiffReadyAppliedAndUpdatesWeeklyPlan() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            val dispatchers = TestDispatcherProvider(testDispatcher)
            val repository = createTestRepository(dispatchers)
            val streamChannel = MutableSharedFlow<AdaptationStreamEvent>()
            val weeklyViewModel = WeeklyPlanViewModel(repository = repository, dispatchers = dispatchers)
            val adaptViewModel = createAdaptViewModel(repository, dispatchers) { streamChannel }

            assertEquals(AdaptStep.IDLE, adaptViewModel.uiState.value.step)
            assertFalse(weeklyViewModel.uiState.value.isAdapted)

            adaptViewModel.onIntent(AdaptPlanIntent.UpdateConstraintInput("Right elbow hurts on pressing"))
            adaptViewModel.onIntent(AdaptPlanIntent.SubmitAdaptation)
            assertEquals(AdaptStep.STREAMING, adaptViewModel.uiState.value.step)

            streamChannel.emit(AdaptationStreamEvent.Status("tool_call", "Filtering safe catalog options..."))
            assertEquals("Filtering safe catalog options...", adaptViewModel.uiState.value.streamStageMessage)

            streamChannel.emit(AdaptationStreamEvent.RationaleChunk("Avoiding elbow extension load..."))
            assertEquals("Avoiding elbow extension load...", adaptViewModel.uiState.value.streamedRationale)

            streamChannel.emit(
                AdaptationStreamEvent.Completed(
                    diff = buildElbowSafeDiff(),
                    telemetry = AiTelemetryRecord("req_mvi", 140L, 980L, 510, 210, 0.0007, 0),
                ),
            )
            assertEquals(AdaptStep.DIFF_READY, adaptViewModel.uiState.value.step)
            val card =
                adaptViewModel.uiState.value.substitutionCards
                    .single()
            assertEquals("Barbell Bench Press", card.originalExerciseName)
            assertEquals("Pec Deck Machine Fly", card.replacementExerciseName)

            adaptViewModel.onIntent(AdaptPlanIntent.ApplyAdaptedPlan)
            assertEquals(AdaptStep.APPLIED, adaptViewModel.uiState.value.step)
            assertTrue(weeklyViewModel.uiState.value.isAdapted)
            assertEquals(listOf("Elbow Pain"), weeklyViewModel.uiState.value.constraintBadges)
            val updatedFirstExercise =
                weeklyViewModel.uiState.value.days
                    .first()
                    .exercises
                    .first()
            assertEquals("Pec Deck Machine Fly", updatedFirstExercise.name)

            weeklyViewModel.onIntent(WeeklyPlanIntent.ResetToDefaultPlan)
            assertFalse(weeklyViewModel.uiState.value.isAdapted)
            assertTrue(
                weeklyViewModel.uiState.value.constraintBadges
                    .isEmpty(),
            )
        }

    @Test
    fun adaptViewModelHandlesRetryableErrorAndRejectsHallucinatedDiffViaValidator() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            val dispatchers = TestDispatcherProvider(testDispatcher)
            val repository =
                SettingsWorkoutRepository(
                    settings = MapSettings(),
                    catalogDataSource = BundledCatalogDataSource(dispatchers),
                    dispatchers = dispatchers,
                )
            var attempt = 0
            val service =
                CloudAdaptationService {
                    attempt += 1
                    flowOf(if (attempt == 1) timeoutFailedEvent() else hallucinatedCompletedEvent())
                }
            val adaptViewModel =
                AdaptPlanViewModel(
                    repository = repository,
                    cloudAdaptationService = service,
                    planValidator = PlanValidator(dispatchers),
                    dispatchers = dispatchers,
                )

            adaptViewModel.uiState.test {
                assertEquals(AdaptStep.IDLE, awaitItem().step)

                adaptViewModel.onIntent(AdaptPlanIntent.UpdateConstraintInput("Knee pain"))
                assertEquals("Knee pain", awaitItem().constraintInput)

                adaptViewModel.onIntent(AdaptPlanIntent.SubmitAdaptation)
                val firstError = expectMostRecentItem()
                assertEquals(AdaptStep.ERROR, firstError.step)
                assertTrue(firstError.isRetryableError)
                assertEquals("Knee pain", firstError.constraintInput)

                adaptViewModel.onIntent(AdaptPlanIntent.RetryAdaptation)
                val validatorError = expectMostRecentItem()
                assertEquals(AdaptStep.ERROR, validatorError.step)
                assertTrue(validatorError.errorMessage.orEmpty().contains("invented_exercise_id"))

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun checkInViewModelAssessesPersistsDeterministicallyAndHandsOffToAdaptFlow() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            val dispatchers = TestDispatcherProvider(testDispatcher)
            val repository =
                SettingsWorkoutRepository(
                    settings = MapSettings(),
                    catalogDataSource = BundledCatalogDataSource(dispatchers),
                    dispatchers = dispatchers,
                )
            val checkInViewModel =
                CheckInViewModel(
                    repository = repository,
                    localAssessmentEngine = RuleBasedLocalAssessmentEngine(dispatchers),
                    timeProvider = { 1_764_700_000_000L },
                    idGenerator = { "checkin_det_001" },
                )
            val adaptViewModel =
                AdaptPlanViewModel(
                    repository = repository,
                    cloudAdaptationService = CloudAdaptationService { flowOf() },
                    planValidator = PlanValidator(dispatchers),
                    dispatchers = dispatchers,
                )

            checkInViewModel.onIntent(CheckInIntent.UpdatePainScore(7))
            checkInViewModel.onIntent(CheckInIntent.UpdateFatigueScore(5))
            checkInViewModel.onIntent(CheckInIntent.UpdateNote("Sharp right elbow pain on bench"))
            checkInViewModel.onIntent(CheckInIntent.SubmitCheckIn)

            val lowState = checkInViewModel.uiState.value
            val assessment = assertNotNull(lowState.latestAssessment)
            assertEquals(ReadinessLevel.LOW, assessment.readinessLevel)
            assertTrue(assessment.recommendCloudAdaptation)
            assertEquals("checkin_det_001", lowState.recentHistory.single().id)
            assertEquals(1_764_700_000_000L, lowState.recentHistory.single().recordedAtEpochMs)

            val handoffPrompt = assertNotNull(lowState.suggestedAdaptationPrompt)
            adaptViewModel.onIntent(AdaptPlanIntent.PrefillFromCheckIn(handoffPrompt))
            assertEquals(handoffPrompt, adaptViewModel.uiState.value.constraintInput)
            assertEquals(AdaptStep.IDLE, adaptViewModel.uiState.value.step)

            checkInViewModel.onIntent(CheckInIntent.UpdatePainScore(1))
            checkInViewModel.onIntent(CheckInIntent.UpdateFatigueScore(2))
            checkInViewModel.onIntent(CheckInIntent.UpdateNote("Feeling great today"))
            checkInViewModel.onIntent(CheckInIntent.SubmitCheckIn)

            val highState = checkInViewModel.uiState.value
            assertEquals(ReadinessLevel.HIGH, highState.latestAssessment?.readinessLevel)
            assertFalse(highState.latestAssessment?.recommendCloudAdaptation ?: true)
            assertNull(highState.suggestedAdaptationPrompt)
        }

    @Test
    fun adaptViewModelTransitionsToErrorWhenStreamClosesAtEofWithoutTerminalEvent() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            val dispatchers = TestDispatcherProvider(testDispatcher)
            val repository = createTestRepository(dispatchers)
            val incompleteStreamService =
                CloudAdaptationService {
                    flowOf(
                        AdaptationStreamEvent.Status("analyzing", "Starting..."),
                        AdaptationStreamEvent.RationaleChunk("Partial rationale"),
                    )
                }
            val adaptViewModel = createAdaptViewModel(repository, dispatchers, incompleteStreamService)

            adaptViewModel.onIntent(AdaptPlanIntent.UpdateConstraintInput("Right elbow hurts"))
            adaptViewModel.onIntent(AdaptPlanIntent.SubmitAdaptation)

            val state = adaptViewModel.uiState.value
            assertEquals(AdaptStep.ERROR, state.step)
            assertTrue(state.isRetryableError)
            assertTrue(state.errorMessage.orEmpty().contains("ended unexpectedly"))
        }

    private fun buildElbowSafeDiff(): PlanAdaptationDiff =
        PlanAdaptationDiff(
            summary = "Replaced elbow-loaded horizontal press with Pec Deck Machine Fly.",
            detectedConstraints = listOf("elbow_pain"),
            substitutions =
                listOf(
                    ExerciseSubstitution(
                        dayOfWeek = "Monday",
                        originalExerciseId = "barbell_bench_press",
                        replacementExerciseId = "pec_deck_machine_fly",
                        reason = "Eliminates elbow extension torque.",
                    ),
                ),
            updatedPlan =
                WeeklyPlan(
                    id = "elbow_safe_mvi_plan",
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
                ),
        )

    private fun createTestRepository(dispatchers: TestDispatcherProvider): SettingsWorkoutRepository =
        SettingsWorkoutRepository(
            settings = MapSettings(),
            catalogDataSource = BundledCatalogDataSource(dispatchers),
            dispatchers = dispatchers,
        )

    private fun createAdaptViewModel(
        repository: SettingsWorkoutRepository,
        dispatchers: TestDispatcherProvider,
        service: CloudAdaptationService,
    ): AdaptPlanViewModel =
        AdaptPlanViewModel(
            repository = repository,
            cloudAdaptationService = service,
            planValidator = PlanValidator(dispatchers),
            dispatchers = dispatchers,
        )

    private fun timeoutFailedEvent(): AdaptationStreamEvent.Failed =
        AdaptationStreamEvent.Failed(
            AdaptationErrorPayload(
                code = AdaptationErrorCode.UPSTREAM_TIMEOUT,
                message = "Timed out",
                retryable = true,
            ),
        )

    private fun hallucinatedCompletedEvent(): AdaptationStreamEvent.Completed =
        AdaptationStreamEvent.Completed(
            diff = buildHallucinatedDiff(),
            telemetry = AiTelemetryRecord("req_bad", 90L, 300L, 200, 80, 0.0003, 0),
        )

    private fun buildHallucinatedDiff(): PlanAdaptationDiff =
        PlanAdaptationDiff(
            summary = "Invalid diff",
            detectedConstraints = listOf("knee_pain"),
            substitutions = emptyList(),
            updatedPlan =
                WeeklyPlan(
                    id = "bad_plan",
                    weekLabel = "Week 1",
                    days =
                        listOf(
                            WorkoutDay(
                                dayOfWeek = "Tuesday",
                                title = "Lower",
                                items = listOf(WorkoutItem("invented_exercise_id", 3, "10")),
                            ),
                        ),
                ),
        )

    @Test
    fun humanizesSnakeCaseExerciseIdsInSummaryAndSubstitutionReasons() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            val dispatchers = TestDispatcherProvider(testDispatcher)
            val repository = createTestRepository(dispatchers)
            val rawDiff =
                buildElbowSafeDiff().let { base ->
                    base.copy(
                        summary = "Replaced barbell_bench_press with pec_deck_machine_fly for elbow safety.",
                        substitutions =
                            base.substitutions.map { sub ->
                                sub.copy(reason = "Swap barbell_bench_press -> pec_deck_machine_fly.")
                            },
                    )
                }
            val weeklyViewModel = WeeklyPlanViewModel(repository = repository, dispatchers = dispatchers)
            val adaptViewModel =
                createAdaptViewModel(repository, dispatchers) {
                    flowOf(
                        AdaptationStreamEvent.Completed(
                            diff = rawDiff,
                            telemetry = AiTelemetryRecord("req_human", 100L, 400L, 300, 120, 0.0005, 0),
                        ),
                    )
                }

            adaptViewModel.onIntent(AdaptPlanIntent.UpdateConstraintInput("Elbow hurts"))
            adaptViewModel.onIntent(AdaptPlanIntent.SubmitAdaptation)

            val adaptState = adaptViewModel.uiState.value
            assertEquals(
                "Replaced Barbell Bench Press with Pec Deck Machine Fly for elbow safety.",
                adaptState.pendingDiff?.summary,
            )
            assertEquals(
                "Swap Barbell Bench Press -> Pec Deck Machine Fly.",
                adaptState.substitutionCards.single().reason,
            )

            adaptViewModel.onIntent(AdaptPlanIntent.ApplyAdaptedPlan)
            assertEquals(
                "Replaced Barbell Bench Press with Pec Deck Machine Fly for elbow safety.",
                weeklyViewModel.uiState.value.adaptationSummary,
            )
        }

    @Test
    fun readinessSafetyPolicyEnforcesInvariantAndReplacesContradictoryAdvice() {
        val overridden =
            ReadinessSafetyPolicy.enforceSafetyInvariants(
                modelResult =
                    LocalAssessmentResult(
                        readinessLevel = ReadinessLevel.HIGH,
                        shortAdvice = "All good, push heavy squats today!",
                        recommendCloudAdaptation = false,
                    ),
                painScore = 7,
                fatigueScore = 4,
                note = "sharp pinch",
            )
        assertEquals(ReadinessLevel.LOW, overridden.readinessLevel)
        assertTrue(overridden.recommendCloudAdaptation)
        assertFalse(overridden.shortAdvice.contains("push heavy"))

        val bilingual =
            ReadinessSafetyPolicy.evaluateDeterministic(
                painScore = 4,
                fatigueScore = 3,
                note = "Резко болит колено",
            )
        assertEquals(ReadinessLevel.LOW, bilingual.readinessLevel)
        assertTrue(bilingual.recommendCloudAdaptation)
    }

    @Test
    fun applyAdaptedPlanIgnoresDoubleTapWhileSaveIsInFlight() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            val dispatchers = TestDispatcherProvider(testDispatcher)
            val baseRepository = createTestRepository(dispatchers)
            val applyGate = CompletableDeferred<Unit>()
            var applyCount = 0
            val gatedRepository =
                object : WorkoutRepository by baseRepository {
                    override suspend fun applyAdaptation(diff: PlanAdaptationDiff) {
                        applyCount += 1
                        applyGate.await()
                        baseRepository.applyAdaptation(diff)
                    }
                }
            val adaptViewModel =
                AdaptPlanViewModel(
                    repository = gatedRepository,
                    cloudAdaptationService = {
                        flowOf(
                            AdaptationStreamEvent.Completed(
                                diff = buildElbowSafeDiff(),
                                telemetry = AiTelemetryRecord("req_dup", 100L, 400L, 300, 120, 0.0005, 0),
                            ),
                        )
                    },
                    planValidator = PlanValidator(dispatchers),
                    dispatchers = dispatchers,
                )

            adaptViewModel.onIntent(AdaptPlanIntent.UpdateConstraintInput("Elbow hurts"))
            adaptViewModel.onIntent(AdaptPlanIntent.SubmitAdaptation)
            assertEquals(AdaptStep.DIFF_READY, adaptViewModel.uiState.value.step)

            adaptViewModel.onIntent(AdaptPlanIntent.ApplyAdaptedPlan)
            adaptViewModel.onIntent(AdaptPlanIntent.ApplyAdaptedPlan)
            assertEquals(1, applyCount)

            applyGate.complete(Unit)
            assertEquals(AdaptStep.APPLIED, adaptViewModel.uiState.value.step)
        }
}
