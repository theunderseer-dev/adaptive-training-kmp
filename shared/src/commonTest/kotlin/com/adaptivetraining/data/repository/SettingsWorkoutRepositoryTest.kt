package com.adaptivetraining.data.repository

import app.cash.turbine.test
import com.adaptivetraining.data.catalog.BundledCatalogDataSource
import com.adaptivetraining.domain.ai.RuleBasedLocalAssessmentEngine
import com.adaptivetraining.domain.fixture.DefaultWeeklyPlanFixture
import com.adaptivetraining.domain.model.ActiveAdaptationContext
import com.adaptivetraining.domain.model.CheckInEntry
import com.adaptivetraining.domain.model.ExerciseSubstitution
import com.adaptivetraining.domain.model.LocalAssessmentResult
import com.adaptivetraining.domain.model.PlanAdaptationDiff
import com.adaptivetraining.domain.model.ReadinessLevel
import com.adaptivetraining.domain.model.WeeklyPlan
import com.adaptivetraining.domain.model.WorkoutDay
import com.adaptivetraining.domain.model.WorkoutItem
import com.adaptivetraining.testutil.TestDispatcherProvider
import com.russhwolf.settings.MapSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsWorkoutRepositoryTest {
    @Test
    fun activePlanRoundTripsAcrossRepositoryInstancesBackedByMapSettings() =
        runTest {
            val sharedSettings = MapSettings()
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val catalogSource = BundledCatalogDataSource(dispatchers)

            val firstRepo =
                SettingsWorkoutRepository(
                    settings = sharedSettings,
                    catalogDataSource = catalogSource,
                    dispatchers = dispatchers,
                )

            assertEquals(DefaultWeeklyPlanFixture.create(), firstRepo.getActivePlan())

            val adaptedPlan =
                WeeklyPlan(
                    id = "adapted_week_1",
                    weekLabel = "Week 1 · Knee-Safe Lower Body",
                    days =
                        listOf(
                            WorkoutDay(
                                dayOfWeek = "Tuesday",
                                title = "Lower Hinge & Isometric",
                                items =
                                    listOf(
                                        WorkoutItem(exerciseId = "wall_sit_isometric", sets = 3, reps = "45s"),
                                        WorkoutItem(exerciseId = "glute_bridge_floor", sets = 3, reps = "12"),
                                    ),
                            ),
                        ),
                )

            firstRepo.saveActivePlan(adaptedPlan)

            val restartedRepo =
                SettingsWorkoutRepository(
                    settings = sharedSettings,
                    catalogDataSource = catalogSource,
                    dispatchers = dispatchers,
                )
            assertEquals(adaptedPlan, restartedRepo.getActivePlan())
        }

    @Test
    fun observeActivePlanStreamsInitialAdaptedAndResetPlansDeterministically() =
        runTest {
            val settings = MapSettings()
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val repository =
                SettingsWorkoutRepository(
                    settings = settings,
                    catalogDataSource = BundledCatalogDataSource(dispatchers),
                    dispatchers = dispatchers,
                )

            val adaptedPlan =
                DefaultWeeklyPlanFixture.create().copy(
                    id = "adapted_wrist_safe",
                    weekLabel = "Week 1 · Wrist-Safe Adaptation",
                )

            repository.observeActivePlan().test {
                assertEquals(DefaultWeeklyPlanFixture.DEFAULT_PLAN_ID, awaitItem().id)

                repository.saveActivePlan(adaptedPlan)
                assertEquals("adapted_wrist_safe", awaitItem().id)

                repository.resetToDefaultPlan()
                assertEquals(DefaultWeeklyPlanFixture.DEFAULT_PLAN_ID, awaitItem().id)

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun checkInHistoryAndLocalAssessmentRoundTripThroughMapSettings() =
        runTest {
            val sharedSettings = MapSettings()
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val engine = RuleBasedLocalAssessmentEngine(dispatchers)

            val assessment =
                engine.assess(
                    painScore = 7,
                    fatigueScore = 5,
                    note = "Sharp right elbow pain during pull-ups",
                )
            assertEquals(ReadinessLevel.LOW, assessment.readinessLevel)
            assertTrue(assessment.recommendCloudAdaptation)

            val firstRepo =
                SettingsWorkoutRepository(
                    settings = sharedSettings,
                    catalogDataSource = BundledCatalogDataSource(dispatchers),
                    dispatchers = dispatchers,
                )
            val entry =
                CheckInEntry(
                    id = "checkin_1",
                    recordedAtEpochMs = 1_764_510_000_000L,
                    painScore = 7,
                    fatigueScore = 5,
                    note = "Sharp right elbow pain during pull-ups",
                    assessment = assessment,
                )
            firstRepo.recordCheckIn(entry)

            val restartedRepo =
                SettingsWorkoutRepository(
                    settings = sharedSettings,
                    catalogDataSource = BundledCatalogDataSource(dispatchers),
                    dispatchers = dispatchers,
                )
            val history = restartedRepo.getCheckInHistory()
            assertEquals(listOf(entry), history)
        }

    @Test
    fun findSafeAlternativesFiltersByMovementPatternAndExcludedContraindications() =
        runTest {
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val repository =
                SettingsWorkoutRepository(
                    settings = MapSettings(),
                    catalogDataSource = BundledCatalogDataSource(dispatchers),
                    dispatchers = dispatchers,
                )

            val alternatives =
                repository.findSafeAlternatives(
                    excludedContraindications = setOf("elbow_pain", "wrist_pain"),
                    targetPattern = "horizontal_push",
                )

            assertTrue(alternatives.isNotEmpty())
            assertTrue(alternatives.all { it.movementPattern == "horizontal_push" })
            assertTrue(
                alternatives.all { exercise ->
                    exercise.contraindications.none { it in setOf("elbow_pain", "wrist_pain") }
                },
            )
            assertTrue(alternatives.any { it.id == "pec_deck_machine_fly" })
        }

    @Test
    fun applyAdaptationPersistsContextAcrossRestartAndClearsOnReset() =
        runTest {
            val sharedSettings = MapSettings()
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val catalogSource = BundledCatalogDataSource(dispatchers)
            val firstRepo = SettingsWorkoutRepository(sharedSettings, catalogSource, dispatchers)

            val adaptedPlan = DefaultWeeklyPlanFixture.create().copy(id = "elbow_adapted_plan")
            val diff =
                PlanAdaptationDiff(
                    summary = "Swapped bench press for pec deck.",
                    detectedConstraints = listOf("elbow_pain"),
                    substitutions =
                        listOf(
                            ExerciseSubstitution(
                                dayOfWeek = "Monday",
                                originalExerciseId = "barbell_bench_press",
                                replacementExerciseId = "pec_deck_machine_fly",
                                reason = "Avoids elbow extension stress.",
                            ),
                        ),
                    updatedPlan = adaptedPlan,
                )

            assertNull(firstRepo.getAdaptationContext())
            firstRepo.applyAdaptation(diff)

            val restartedRepo = SettingsWorkoutRepository(sharedSettings, catalogSource, dispatchers)
            assertEquals("elbow_adapted_plan", restartedRepo.getActivePlan().id)
            assertEquals(
                ActiveAdaptationContext(
                    summary = "Swapped bench press for pec deck.",
                    detectedConstraints = listOf("elbow_pain"),
                    substitutionCount = 1,
                ),
                restartedRepo.getAdaptationContext(),
            )

            restartedRepo.resetToDefaultPlan()
            assertNull(restartedRepo.getAdaptationContext())
            assertEquals(DefaultWeeklyPlanFixture.DEFAULT_PLAN_ID, restartedRepo.getActivePlan().id)
        }

    @Test
    fun recordCheckInCapsPersistedHistoryAtMaxEntries() =
        runTest {
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val repository =
                SettingsWorkoutRepository(
                    settings = MapSettings(),
                    catalogDataSource = BundledCatalogDataSource(dispatchers),
                    dispatchers = dispatchers,
                )
            val totalEntries = SettingsWorkoutRepository.MAX_CHECK_IN_HISTORY + 5

            repeat(totalEntries) { index ->
                repository.recordCheckIn(
                    CheckInEntry(
                        id = "entry_$index",
                        recordedAtEpochMs = 1_764_500_000_000L + index,
                        painScore = 2,
                        fatigueScore = 3,
                        note = "Session $index",
                        assessment =
                            LocalAssessmentResult(
                                readinessLevel = ReadinessLevel.HIGH,
                                shortAdvice = "Ready",
                                recommendCloudAdaptation = false,
                            ),
                    ),
                )
            }

            val history = repository.getCheckInHistory()
            assertEquals(SettingsWorkoutRepository.MAX_CHECK_IN_HISTORY, history.size)
            assertEquals("entry_5", history.first().id)
            assertEquals("entry_${totalEntries - 1}", history.last().id)
        }

    @Test
    fun recoversGracefullyFromCorruptPersistedJsonAcrossPlanContextAndHistory() =
        runTest {
            val corruptSettings =
                MapSettings().apply {
                    putString(SettingsWorkoutRepository.KEY_ACTIVE_WEEKLY_PLAN, "{corrupt_json")
                    putString(SettingsWorkoutRepository.KEY_ACTIVE_ADAPTATION_CONTEXT, "not_json")
                    putString(SettingsWorkoutRepository.KEY_CHECK_IN_HISTORY, "[broken")
                }
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val repository =
                SettingsWorkoutRepository(
                    settings = corruptSettings,
                    catalogDataSource = BundledCatalogDataSource(dispatchers),
                    dispatchers = dispatchers,
                )

            assertEquals(DefaultWeeklyPlanFixture.DEFAULT_PLAN_ID, repository.getActivePlan().id)
            assertNull(repository.getAdaptationContext())
            assertTrue(repository.getCheckInHistory().isEmpty())
            assertNull(corruptSettings.getStringOrNull(SettingsWorkoutRepository.KEY_ACTIVE_WEEKLY_PLAN))
            assertNull(corruptSettings.getStringOrNull(SettingsWorkoutRepository.KEY_ACTIVE_ADAPTATION_CONTEXT))
            assertNull(corruptSettings.getStringOrNull(SettingsWorkoutRepository.KEY_CHECK_IN_HISTORY))
        }
}
