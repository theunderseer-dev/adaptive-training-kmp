package com.adaptivetraining.server.ai

import ai.koog.agents.core.tools.SimpleTool
import ai.koog.agents.core.tools.annotations.LLMDescription
import ai.koog.serialization.typeToken
import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.domain.model.WeeklyPlan
import com.adaptivetraining.util.DispatcherProvider
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
@LLMDescription("Empty arguments payload to retrieve the user's active WeeklyPlan.")
class GetCurrentPlanArgs

class GetCurrentPlanTool(
    private val activePlan: WeeklyPlan,
    private val json: Json,
) : SimpleTool<GetCurrentPlanArgs>(
        argsType = typeToken<GetCurrentPlanArgs>(),
        name = TOOL_NAME,
        description =
            "Returns the user's current active WeeklyPlan as JSON, including all scheduled days, " +
                "exerciseIds, sets, and reps.",
    ) {
    override suspend fun execute(args: GetCurrentPlanArgs): String =
        json.encodeToString(WeeklyPlan.serializer(), activePlan)

    companion object {
        const val TOOL_NAME = "getCurrentPlan"
    }
}

@Serializable
@LLMDescription("Parameters for deterministically filtering safe catalog exercises.")
data class FindSafeAlternativesArgs(
    @property:LLMDescription(
        "Standardized contraindication tags to exclude, such as 'elbow_pain', 'lower_back_strain', " +
            "'knee_pain', 'shoulder_impingement', or 'wrist_pain'.",
    )
    val excludedContraindications: List<String>,
    @property:LLMDescription(
        "Target biomechanical movementPattern to match: 'horizontal_push', 'vertical_push', " +
            "'horizontal_pull', 'vertical_pull', 'lower_push', 'hinge', 'core', or 'mobility'. " +
            "Pass empty string to search across all patterns.",
    )
    val targetPattern: String = "",
)

class FindSafeAlternativesTool(
    private val catalog: List<Exercise>,
    private val dispatchers: DispatcherProvider,
    private val json: Json,
) : SimpleTool<FindSafeAlternativesArgs>(
        argsType = typeToken<FindSafeAlternativesArgs>(),
        name = TOOL_NAME,
        description =
            "Deterministically filters exercise_catalog.json to return only verified exercises that " +
                "match targetPattern and contain zero of the excludedContraindications.",
    ) {
    override suspend fun execute(args: FindSafeAlternativesArgs): String {
        val safeMatches =
            withContext(dispatchers.default) {
                filterCatalogDeterministically(
                    catalog = catalog,
                    excludedContraindications = args.excludedContraindications,
                    targetPattern = args.targetPattern,
                )
            }
        return json.encodeToString(ListSerializer(Exercise.serializer()), safeMatches)
    }

    companion object {
        const val TOOL_NAME = "findSafeAlternatives"

        fun filterCatalogDeterministically(
            catalog: List<Exercise>,
            excludedContraindications: List<String>,
            targetPattern: String,
        ): List<Exercise> {
            val normalizedExcluded =
                excludedContraindications
                    .map { it.trim().lowercase() }
                    .filter(String::isNotEmpty)
                    .toSet()
            val normalizedPattern = targetPattern.trim().lowercase().takeIf(String::isNotEmpty)

            return catalog.filter { exercise ->
                val matchesPattern =
                    normalizedPattern == null ||
                        exercise.movementPattern.trim().lowercase() == normalizedPattern
                val hasZeroExcludedContraindications =
                    exercise.contraindications.none { tag ->
                        tag.trim().lowercase() in normalizedExcluded
                    }
                matchesPattern && hasZeroExcludedContraindications
            }
        }
    }
}
