package com.adaptivetraining.domain.validation

import com.adaptivetraining.data.catalog.BundledCatalogDataSource
import com.adaptivetraining.domain.fixture.DefaultWeeklyPlanFixture
import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.domain.model.ExerciseSubstitution
import com.adaptivetraining.domain.model.PlanAdaptationDiff
import com.adaptivetraining.domain.model.WeeklyPlan
import com.adaptivetraining.domain.model.WorkoutDay
import com.adaptivetraining.domain.model.WorkoutItem
import com.adaptivetraining.testutil.TestDispatcherProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlanValidatorTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun validatorRejectsHallucinatedExerciseIdsInPlanAndSubstitutions() =
        runTest {
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val catalog = loadCatalog(dispatchers)
            val validator = PlanValidator(dispatchers)

            val hallucinatedPlan =
                WeeklyPlan(
                    id = "plan_hallucinated",
                    weekLabel = "Week 1",
                    days =
                        listOf(
                            WorkoutDay(
                                dayOfWeek = "Monday",
                                title = "Upper",
                                items =
                                    listOf(
                                        WorkoutItem(
                                            exerciseId = "kettlebell_windmill_press_invented",
                                            sets = 3,
                                            reps = "10",
                                        ),
                                    ),
                            ),
                        ),
                )

            val diff =
                PlanAdaptationDiff(
                    summary = "Invalid adaptation",
                    detectedConstraints = listOf("elbow_pain"),
                    substitutions =
                        listOf(
                            ExerciseSubstitution(
                                dayOfWeek = "Monday",
                                originalExerciseId = "barbell_bench_press",
                                replacementExerciseId = "kettlebell_windmill_press_invented",
                                reason = "Hallucinated ID",
                            ),
                        ),
                    updatedPlan = hallucinatedPlan,
                )

            val result = validator.validateAdaptationDiff(diff = diff, catalog = catalog)
            val invalid = assertIs<PlanValidationResult.Invalid>(result)
            val unknownViolations = invalid.violations.filterIsInstance<PlanValidationViolation.UnknownExerciseId>()

            assertEquals(2, unknownViolations.size)
            assertTrue(invalid.formatErrorReport().contains("kettlebell_windmill_press_invented"))
        }

    @Test
    fun validatorCatchesContraindicationLeaksInUpdatedPlan() =
        runTest {
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val catalog = loadCatalog(dispatchers)
            val validator = PlanValidator(dispatchers)

            val baselinePlan = DefaultWeeklyPlanFixture.create()
            val result =
                validator.validatePlan(
                    plan = baselinePlan,
                    catalog = catalog,
                    excludedContraindications = setOf("elbow_pain", "lower_back_strain"),
                )

            val invalid = assertIs<PlanValidationResult.Invalid>(result)
            val leaks = invalid.violations.filterIsInstance<PlanValidationViolation.ContraindicationLeak>()

            assertTrue(leaks.isNotEmpty())
            assertTrue(leaks.any { it.exerciseId == "barbell_bench_press" && "elbow_pain" in it.violatedTags })
            assertTrue(
                leaks.any {
                    it.exerciseId == "conventional_deadlift" && "lower_back_strain" in it.violatedTags
                },
            )
        }

    @Test
    fun validatorAcceptsCleanAdaptationDiffWithZeroContraindicationLeaks() =
        runTest {
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val catalog = loadCatalog(dispatchers)
            val validator = PlanValidator(dispatchers)

            val result =
                validator.validateAdaptationDiff(
                    diff = createElbowSafeAdaptationDiff(),
                    catalog = catalog,
                )
            assertIs<PlanValidationResult.Valid>(result)
        }

    @Test
    fun validatorRejectsEmptyScheduleAndCatchesOmittedConstraintTags() =
        runTest {
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val catalog = loadCatalog(dispatchers)
            val validator = PlanValidator(dispatchers)

            val emptyDayPlan =
                WeeklyPlan(
                    id = "empty_day_plan",
                    weekLabel = "Week 1",
                    days = listOf(WorkoutDay(dayOfWeek = "Monday", title = "Empty", items = emptyList())),
                )
            val emptyResult = validator.validatePlan(plan = emptyDayPlan, catalog = catalog)
            val emptyInvalid = assertIs<PlanValidationResult.Invalid>(emptyResult)
            assertTrue(
                emptyInvalid.violations.any { it is PlanValidationViolation.EmptyScheduleStructure },
            )

            val diffMissingLowerBackTag =
                createElbowSafeAdaptationDiff().copy(
                    updatedPlan = DefaultWeeklyPlanFixture.create(),
                )
            val multiConstraintResult =
                validator.validateAdaptationDiff(
                    diff = diffMissingLowerBackTag,
                    catalog = catalog,
                    additionalExcludedContraindications = setOf("lower_back_strain"),
                )
            val multiInvalid = assertIs<PlanValidationResult.Invalid>(multiConstraintResult)
            assertTrue(
                multiInvalid.violations.any {
                    it is PlanValidationViolation.ContraindicationLeak &&
                        "lower_back_strain" in it.violatedTags
                },
            )

            val invalidSetsPlan =
                WeeklyPlan(
                    id = "zero_sets",
                    weekLabel = "Week 1",
                    days =
                        listOf(
                            WorkoutDay(
                                dayOfWeek = "Monday",
                                title = "Push",
                                items = listOf(WorkoutItem("pec_deck_machine_fly", sets = 0, reps = " ")),
                            ),
                        ),
                )
            val invalidSetsResult =
                assertIs<PlanValidationResult.Invalid>(validator.validatePlan(invalidSetsPlan, catalog))
            assertTrue(
                invalidSetsResult.violations.any { it is PlanValidationViolation.EmptyScheduleStructure },
            )
        }

    @Test
    fun validatorRejectsInconsistentSubstitutionNotAppliedToUpdatedPlan() =
        runTest {
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val catalog = loadCatalog(dispatchers)
            val validator = PlanValidator(dispatchers)

            val mismatchedDiff =
                createElbowSafeAdaptationDiff().copy(
                    substitutions =
                        listOf(
                            ExerciseSubstitution(
                                dayOfWeek = "Monday",
                                originalExerciseId = "barbell_bench_press",
                                replacementExerciseId = "band_pull_apart",
                                reason = "Claimed band pull apart, omitted from Monday.",
                            ),
                        ),
                )
            val mismatchedResult =
                assertIs<PlanValidationResult.Invalid>(
                    validator.validateAdaptationDiff(diff = mismatchedDiff, catalog = catalog),
                )
            assertTrue(
                mismatchedResult.violations.any {
                    it is PlanValidationViolation.EmptyScheduleStructure &&
                        it.detailMessage.contains("band_pull_apart")
                },
            )
        }

    private fun createElbowSafeAdaptationDiff(): PlanAdaptationDiff =
        PlanAdaptationDiff(
            summary = "Removed elbow flexion/extension load while preserving shoulder & torso work.",
            detectedConstraints = listOf("elbow_pain"),
            substitutions =
                listOf(
                    ExerciseSubstitution(
                        dayOfWeek = "Monday",
                        originalExerciseId = "barbell_bench_press",
                        replacementExerciseId = "pec_deck_machine_fly",
                        reason = "Targets pectorals without elbow extension stress.",
                    ),
                    ExerciseSubstitution(
                        dayOfWeek = "Monday",
                        originalExerciseId = "dumbbell_lateral_raise",
                        replacementExerciseId = "cable_lateral_raise_cuff",
                        reason = "Forearm cuff bypasses grip and elbow load.",
                    ),
                    ExerciseSubstitution(
                        dayOfWeek = "Thursday",
                        originalExerciseId = "pull_up",
                        replacementExerciseId = "straight_arm_cable_pulldown",
                        reason = "Trains lats without elbow flexion.",
                    ),
                ),
            updatedPlan = createElbowSafePlan(),
        )

    private fun createElbowSafePlan(): WeeklyPlan =
        WeeklyPlan(
            id = "adapted_elbow_safe",
            weekLabel = "Week 1 · Elbow-Safe Adaptation",
            days =
                listOf(
                    WorkoutDay(
                        dayOfWeek = "Monday",
                        title = "Upper Push & Core",
                        items =
                            listOf(
                                WorkoutItem(exerciseId = "pec_deck_machine_fly", sets = 3, reps = "12-15"),
                                WorkoutItem(exerciseId = "cable_lateral_raise_cuff", sets = 3, reps = "12-15"),
                                WorkoutItem(exerciseId = "forearm_plank", sets = 3, reps = "45s"),
                            ),
                    ),
                    WorkoutDay(
                        dayOfWeek = "Thursday",
                        title = "Upper Pull",
                        items =
                            listOf(
                                WorkoutItem(
                                    exerciseId = "straight_arm_cable_pulldown",
                                    sets = 4,
                                    reps = "10-12",
                                ),
                                WorkoutItem(exerciseId = "band_pull_apart", sets = 3, reps = "15-20"),
                            ),
                    ),
                ),
        )

    private suspend fun loadCatalog(dispatchers: TestDispatcherProvider): List<Exercise> {
        val raw = BundledCatalogDataSource(dispatchers).loadRawCatalogJson()
        return json.decodeFromString(ListSerializer(Exercise.serializer()), raw)
    }
}
