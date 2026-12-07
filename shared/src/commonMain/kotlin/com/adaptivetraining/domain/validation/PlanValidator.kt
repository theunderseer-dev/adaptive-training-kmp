package com.adaptivetraining.domain.validation

import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.domain.model.ExerciseSubstitution
import com.adaptivetraining.domain.model.PlanAdaptationDiff
import com.adaptivetraining.domain.model.WeeklyPlan
import com.adaptivetraining.domain.model.WorkoutDay
import com.adaptivetraining.util.DispatcherProvider
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
sealed interface PlanValidationViolation {
    val detailMessage: String

    @Serializable
    data class UnknownExerciseId(
        val location: String,
        val exerciseId: String,
    ) : PlanValidationViolation {
        override val detailMessage: String
            get() = "Unknown exerciseId '$exerciseId' at $location (not present in exercise_catalog.json)."
    }

    @Serializable
    data class ContraindicationLeak(
        val location: String,
        val exerciseId: String,
        val violatedTags: List<String>,
    ) : PlanValidationViolation {
        override val detailMessage: String
            get() =
                "Exercise '$exerciseId' at $location violates excluded contraindications: " +
                    violatedTags.joinToString(", ")
    }

    @Serializable
    data class EmptyScheduleStructure(
        val location: String,
        val reason: String,
    ) : PlanValidationViolation {
        override val detailMessage: String
            get() = "Invalid schedule structure at $location: $reason"
    }
}

sealed interface PlanValidationResult {
    val isValid: Boolean

    data object Valid : PlanValidationResult {
        override val isValid: Boolean = true
    }

    data class Invalid(
        val violations: List<PlanValidationViolation>,
    ) : PlanValidationResult {
        override val isValid: Boolean = false

        fun formatErrorReport(): String =
            violations.joinToString(separator = "\n") { violation -> "- ${violation.detailMessage}" }
    }
}

class PlanValidator(
    private val dispatchers: DispatcherProvider,
) {
    suspend fun validatePlan(
        plan: WeeklyPlan,
        catalog: List<Exercise>,
        excludedContraindications: Set<String> = emptySet(),
    ): PlanValidationResult =
        withContext(dispatchers.default) {
            val catalogById = catalog.associateBy(Exercise::id)
            val normalizedExcluded = normalizeTags(excludedContraindications)
            collectPlanViolations(
                plan = plan,
                catalogById = catalogById,
                normalizedExcluded = normalizedExcluded,
            ).toValidationResult()
        }

    suspend fun validateAdaptationDiff(
        diff: PlanAdaptationDiff,
        catalog: List<Exercise>,
        additionalExcludedContraindications: Set<String> = emptySet(),
        expectedDayNames: List<String>? = null,
    ): PlanValidationResult =
        withContext(dispatchers.default) {
            val catalogById = catalog.associateBy(Exercise::id)
            val combinedExcluded =
                normalizeTags(
                    diff.detectedConstraints + additionalExcludedContraindications,
                )

            val dayOrderViolations = validateDayOrder(diff.updatedPlan, expectedDayNames)
            val substitutionViolations =
                validateSubstitutions(
                    substitutions = diff.substitutions,
                    updatedPlan = diff.updatedPlan,
                    catalogById = catalogById,
                    normalizedExcluded = combinedExcluded,
                )
            val planViolations =
                collectPlanViolations(
                    plan = diff.updatedPlan,
                    catalogById = catalogById,
                    normalizedExcluded = combinedExcluded,
                )

            (dayOrderViolations + substitutionViolations + planViolations).toValidationResult()
        }

    private fun collectPlanViolations(
        plan: WeeklyPlan,
        catalogById: Map<String, Exercise>,
        normalizedExcluded: Set<String>,
    ): List<PlanValidationViolation> =
        buildList {
            if (plan.days.isEmpty()) {
                add(
                    PlanValidationViolation.EmptyScheduleStructure(
                        location = "updatedPlan.days",
                        reason = "WeeklyPlan must contain at least one scheduled WorkoutDay.",
                    ),
                )
            }
            plan.days.forEach { day ->
                if (day.items.isEmpty()) {
                    add(
                        PlanValidationViolation.EmptyScheduleStructure(
                            location = "updatedPlan[${day.dayOfWeek}].items",
                            reason = "WorkoutDay '${day.dayOfWeek}' must contain at least one WorkoutItem.",
                        ),
                    )
                }
                day.items.forEachIndexed { itemIndex, item ->
                    val location = "updatedPlan[${day.dayOfWeek}].items[$itemIndex]"
                    if (item.sets <= 0 || item.reps.isBlank()) {
                        add(
                            PlanValidationViolation.EmptyScheduleStructure(
                                location = location,
                                reason =
                                    "WorkoutItem '${item.exerciseId}' must have positive sets and non-blank reps.",
                            ),
                        )
                    }
                    validateExerciseReference(
                        location = "updatedPlan[${day.dayOfWeek}]",
                        exerciseId = item.exerciseId,
                        catalogById = catalogById,
                        normalizedExcluded = normalizedExcluded,
                    )?.let(::add)
                }
            }
        }

    private fun validateDayOrder(
        updatedPlan: WeeklyPlan,
        expectedDayNames: List<String>?,
    ): List<PlanValidationViolation> {
        if (expectedDayNames == null) {
            return emptyList()
        }
        val actualDays = updatedPlan.days.map(WorkoutDay::dayOfWeek)
        return if (actualDays == expectedDayNames) {
            emptyList()
        } else {
            listOf(
                PlanValidationViolation.EmptyScheduleStructure(
                    location = "updatedPlan.days",
                    reason = "Expected scheduled days $expectedDayNames in exact order, but got $actualDays.",
                ),
            )
        }
    }

    private fun validateSubstitutions(
        substitutions: List<ExerciseSubstitution>,
        updatedPlan: WeeklyPlan,
        catalogById: Map<String, Exercise>,
        normalizedExcluded: Set<String>,
    ): List<PlanValidationViolation> =
        buildList {
            val daysByName = updatedPlan.days.associateBy { it.dayOfWeek.trim().lowercase() }
            substitutions.forEachIndexed { index, sub ->
                val location = "substitutions[$index:${sub.dayOfWeek}]"
                if (sub.originalExerciseId !in catalogById) {
                    add(
                        PlanValidationViolation.UnknownExerciseId(
                            location = "$location.originalExerciseId",
                            exerciseId = sub.originalExerciseId,
                        ),
                    )
                }
                validateExerciseReference(
                    location = "$location.replacementExerciseId",
                    exerciseId = sub.replacementExerciseId,
                    catalogById = catalogById,
                    normalizedExcluded = normalizedExcluded,
                )?.let(::add)

                val targetDay = daysByName[sub.dayOfWeek.trim().lowercase()]
                if (targetDay == null) {
                    add(
                        PlanValidationViolation.EmptyScheduleStructure(
                            location = location,
                            reason = "Substitution references day '${sub.dayOfWeek}' missing from updatedPlan.",
                        ),
                    )
                } else {
                    val scheduledIds = targetDay.items.mapTo(mutableSetOf()) { it.exerciseId }
                    if (sub.replacementExerciseId !in scheduledIds) {
                        add(
                            PlanValidationViolation.EmptyScheduleStructure(
                                location = location,
                                reason =
                                    "Replacement '${sub.replacementExerciseId}' is missing from " +
                                        "updatedPlan[${targetDay.dayOfWeek}].",
                            ),
                        )
                    }
                    if (sub.originalExerciseId != sub.replacementExerciseId &&
                        sub.originalExerciseId in scheduledIds
                    ) {
                        add(
                            PlanValidationViolation.EmptyScheduleStructure(
                                location = location,
                                reason =
                                    "Original exercise '${sub.originalExerciseId}' still remains in " +
                                        "updatedPlan[${targetDay.dayOfWeek}].",
                            ),
                        )
                    }
                }
            }
        }

    private fun validateExerciseReference(
        location: String,
        exerciseId: String,
        catalogById: Map<String, Exercise>,
        normalizedExcluded: Set<String>,
    ): PlanValidationViolation? {
        val exercise = catalogById[exerciseId]
        val leakedTags =
            exercise
                ?.contraindications
                ?.filter { tag ->
                    tag.trim().lowercase() in normalizedExcluded
                }.orEmpty()

        return when {
            exercise == null ->
                PlanValidationViolation.UnknownExerciseId(
                    location = location,
                    exerciseId = exerciseId,
                )

            normalizedExcluded.isNotEmpty() && leakedTags.isNotEmpty() ->
                PlanValidationViolation.ContraindicationLeak(
                    location = location,
                    exerciseId = exerciseId,
                    violatedTags = leakedTags,
                )

            else -> null
        }
    }

    private fun normalizeTags(tags: Iterable<String>): Set<String> =
        tags
            .map { it.trim().lowercase() }
            .filter(String::isNotEmpty)
            .toSet()

    private fun List<PlanValidationViolation>.toValidationResult(): PlanValidationResult =
        if (isEmpty()) PlanValidationResult.Valid else PlanValidationResult.Invalid(this)
}
