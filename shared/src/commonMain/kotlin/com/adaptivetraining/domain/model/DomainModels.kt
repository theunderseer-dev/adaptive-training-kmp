package com.adaptivetraining.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class Exercise(
    val id: String,
    val name: String,
    val targetMuscles: List<String>,
    val movementPattern: String,
    val jointStress: List<String>,
    val contraindications: List<String>,
)

@Serializable
data class WorkoutItem(
    val exerciseId: String,
    val sets: Int,
    val reps: String,
    val notes: String? = null,
)

@Serializable
data class WorkoutDay(
    val dayOfWeek: String,
    val title: String,
    val items: List<WorkoutItem>,
)

@Serializable
data class WeeklyPlan(
    val id: String,
    val weekLabel: String,
    val days: List<WorkoutDay>,
)

@Serializable
data class ExerciseSubstitution(
    val dayOfWeek: String,
    val originalExerciseId: String,
    val replacementExerciseId: String,
    val reason: String,
)

@Serializable
data class PlanAdaptationDiff(
    val summary: String,
    val detectedConstraints: List<String>,
    val substitutions: List<ExerciseSubstitution>,
    val updatedPlan: WeeklyPlan,
)

@Serializable
data class ActiveAdaptationContext(
    val summary: String,
    val detectedConstraints: List<String>,
    val substitutionCount: Int,
)

@Serializable
enum class ReadinessLevel {
    HIGH,
    MODERATE,
    LOW,
}

@Serializable
data class LocalAssessmentResult(
    val readinessLevel: ReadinessLevel,
    val shortAdvice: String,
    val recommendCloudAdaptation: Boolean,
)

@Serializable
data class AiTelemetryRecord(
    val requestId: String,
    val ttftMs: Long,
    val totalLatencyMs: Long,
    val promptTokens: Int,
    val completionTokens: Int,
    val estimatedCostUsd: Double,
    val validationRetries: Int,
)

@Serializable
data class CheckInEntry(
    val id: String,
    val recordedAtEpochMs: Long,
    val painScore: Int,
    val fatigueScore: Int,
    val note: String,
    val assessment: LocalAssessmentResult,
)
