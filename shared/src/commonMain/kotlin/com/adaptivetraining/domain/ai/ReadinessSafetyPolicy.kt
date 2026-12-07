package com.adaptivetraining.domain.ai

import com.adaptivetraining.domain.model.LocalAssessmentResult
import com.adaptivetraining.domain.model.ReadinessLevel

/**
 * Single source of truth for offline biomechanical readiness rules and deterministic safety clamping
 * shared across Android, JVM, and iOS (`OnDeviceAssessmentActor` via SKIE).
 */
object ReadinessSafetyPolicy {
    private const val MIN_SCORE = 0
    private const val MAX_SCORE = 10
    private const val HIGH_PAIN_THRESHOLD = 6
    private const val MODERATE_PAIN_ADAPT_THRESHOLD = 4
    private const val MODERATE_PAIN_THRESHOLD = 3
    private const val HIGH_FATIGUE_THRESHOLD = 7
    private const val SEVERE_FATIGUE_THRESHOLD = 8

    private val ACUTE_KEYWORDS =
        listOf(
            "sharp",
            "hurt",
            "pain",
            "pinch",
            "strain",
            "impingement",
            "flare",
            "ache",
            "swelling",
            "болит",
            "боль",
            "резк",
            "ноет",
            "тянет",
            "прострел",
            "воспал",
        )

    private const val LOW_READINESS_ADVICE =
        "Elevated joint or tissue stress detected. Adapt this week's plan before loading."
    private const val MODERATE_PAIN_ADVICE =
        "Moderate discomfort noted. Consider swapping aggravating movements for joint-safe options."
    private const val MODERATE_FATIGUE_ADVICE =
        "Noticeable systemic fatigue. Keep RPE conservative and prioritize clean movement quality."
    private const val HIGH_READINESS_ADVICE =
        "Readiness looks strong. Proceed with your scheduled training session."

    fun containsAcuteSymptom(note: String): Boolean {
        val normalized = note.trim().lowercase()
        if (normalized.isEmpty()) {
            return false
        }
        return ACUTE_KEYWORDS.any { keyword -> normalized.contains(keyword) }
    }

    fun evaluateDeterministic(
        painScore: Int,
        fatigueScore: Int,
        note: String,
    ): LocalAssessmentResult {
        val boundedPain = painScore.coerceIn(MIN_SCORE, MAX_SCORE)
        val boundedFatigue = fatigueScore.coerceIn(MIN_SCORE, MAX_SCORE)
        val hasAcuteSymptom = containsAcuteSymptom(note)

        return when {
            boundedPain >= HIGH_PAIN_THRESHOLD ||
                (boundedPain >= MODERATE_PAIN_ADAPT_THRESHOLD && hasAcuteSymptom) ->
                LocalAssessmentResult(
                    readinessLevel = ReadinessLevel.LOW,
                    shortAdvice = LOW_READINESS_ADVICE,
                    recommendCloudAdaptation = true,
                )

            boundedPain >= MODERATE_PAIN_THRESHOLD ||
                boundedFatigue >= HIGH_FATIGUE_THRESHOLD ||
                hasAcuteSymptom -> {
                val shouldAdapt = boundedPain >= MODERATE_PAIN_ADAPT_THRESHOLD || hasAcuteSymptom
                LocalAssessmentResult(
                    readinessLevel = ReadinessLevel.MODERATE,
                    shortAdvice = if (shouldAdapt) MODERATE_PAIN_ADVICE else MODERATE_FATIGUE_ADVICE,
                    recommendCloudAdaptation = shouldAdapt,
                )
            }

            else ->
                LocalAssessmentResult(
                    readinessLevel = ReadinessLevel.HIGH,
                    shortAdvice = HIGH_READINESS_ADVICE,
                    recommendCloudAdaptation = false,
                )
        }
    }

    fun enforceSafetyInvariants(
        modelResult: LocalAssessmentResult,
        painScore: Int,
        fatigueScore: Int,
        note: String,
    ): LocalAssessmentResult {
        val boundedPain = painScore.coerceIn(MIN_SCORE, MAX_SCORE)
        val boundedFatigue = fatigueScore.coerceIn(MIN_SCORE, MAX_SCORE)
        val hasAcuteSymptom = containsAcuteSymptom(note)
        val cleanedAdvice = modelResult.shortAdvice.trim()

        return when {
            boundedPain >= HIGH_PAIN_THRESHOLD ||
                (boundedPain >= MODERATE_PAIN_ADAPT_THRESHOLD && hasAcuteSymptom) -> {
                // Avoid pairing a safety-downgraded LOW tier with contradictory optimistic LLM prose.
                val safeAdvice =
                    if (modelResult.readinessLevel == ReadinessLevel.LOW && cleanedAdvice.isNotEmpty()) {
                        cleanedAdvice
                    } else {
                        LOW_READINESS_ADVICE
                    }
                LocalAssessmentResult(
                    readinessLevel = ReadinessLevel.LOW,
                    shortAdvice = safeAdvice,
                    recommendCloudAdaptation = true,
                )
            }

            boundedPain >= MODERATE_PAIN_ADAPT_THRESHOLD && !modelResult.recommendCloudAdaptation -> {
                val downgradedFromHigh = modelResult.readinessLevel == ReadinessLevel.HIGH
                LocalAssessmentResult(
                    readinessLevel = if (downgradedFromHigh) ReadinessLevel.MODERATE else modelResult.readinessLevel,
                    shortAdvice =
                        if (downgradedFromHigh || cleanedAdvice.isEmpty()) {
                            MODERATE_PAIN_ADVICE
                        } else {
                            cleanedAdvice
                        },
                    recommendCloudAdaptation = true,
                )
            }

            boundedFatigue >= SEVERE_FATIGUE_THRESHOLD && modelResult.readinessLevel == ReadinessLevel.HIGH ->
                LocalAssessmentResult(
                    readinessLevel = ReadinessLevel.MODERATE,
                    shortAdvice = MODERATE_FATIGUE_ADVICE,
                    recommendCloudAdaptation = modelResult.recommendCloudAdaptation,
                )

            else ->
                LocalAssessmentResult(
                    readinessLevel = modelResult.readinessLevel,
                    shortAdvice = cleanedAdvice.ifEmpty { HIGH_READINESS_ADVICE },
                    recommendCloudAdaptation = modelResult.recommendCloudAdaptation,
                )
        }
    }
}
