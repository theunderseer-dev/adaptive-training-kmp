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

            val violations =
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
                        day.items.forEach { item ->
                            validateExerciseReference(
                                location = "updatedPlan[${day.dayOfWeek}]",
                                exerciseId = item.exerciseId,
                                catalogById = catalogById,
                                normalizedExcluded = normalizedExcluded,
                            )?.let(::add)
                        }
                    }
                }

            violations.toValidationResult()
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
                    catalogById = catalogById,
                    normalizedExcluded = combinedExcluded,
                )
            val planResult =
                validatePlan(
                    plan = diff.updatedPlan,
                    catalog = catalog,
                    excludedContraindications = combinedExcluded,
                )
            val planViolations =
                when (planResult) {
                    PlanValidationResult.Valid -> emptyList()
                    is PlanValidationResult.Invalid -> planResult.violations
                }

            (dayOrderViolations + substitutionViolations + planViolations).toValidationResult()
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
        catalogById: Map<String, Exercise>,
        normalizedExcluded: Set<String>,
    ): List<PlanValidationViolation> =
        buildList {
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
