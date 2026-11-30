package com.adaptivetraining.domain.ai

import com.adaptivetraining.domain.model.LocalAssessmentResult
import com.adaptivetraining.domain.model.ReadinessLevel
import com.adaptivetraining.util.DispatcherProvider
import kotlinx.coroutines.withContext

interface LocalAssessmentEngine {
    suspend fun assess(
        painScore: Int,
        fatigueScore: Int,
        note: String,
    ): LocalAssessmentResult
}

class RuleBasedLocalAssessmentEngine(
    private val dispatchers: DispatcherProvider,
) : LocalAssessmentEngine {
    override suspend fun assess(
        painScore: Int,
        fatigueScore: Int,
        note: String,
    ): LocalAssessmentResult =
        withContext(dispatchers.default) {
            val boundedPain = painScore.coerceIn(MIN_SCORE, MAX_SCORE)
            val boundedFatigue = fatigueScore.coerceIn(MIN_SCORE, MAX_SCORE)
            val normalizedNote = note.trim().lowercase()
            val mentionsAcuteSymptom = ACUTE_KEYWORDS.any { keyword -> normalizedNote.contains(keyword) }

            when {
                boundedPain >= HIGH_PAIN_THRESHOLD ||
                    (boundedPain >= MODERATE_PAIN_ADAPT_THRESHOLD && mentionsAcuteSymptom) -> {
                    LocalAssessmentResult(
                        readinessLevel = ReadinessLevel.LOW,
                        shortAdvice = "Elevated joint/tissue stress detected. Adapt this week's plan before loading.",
                        recommendCloudAdaptation = true,
                    )
                }

                boundedPain >= MODERATE_PAIN_THRESHOLD || boundedFatigue >= HIGH_FATIGUE_THRESHOLD -> {
                    val shouldAdapt = boundedPain >= MODERATE_PAIN_ADAPT_THRESHOLD
                    LocalAssessmentResult(
                        readinessLevel = ReadinessLevel.MODERATE,
                        shortAdvice =
                            if (shouldAdapt) {
                                "Moderate discomfort noted. Consider swapping aggravating movements for joint-safe options."
                            } else {
                                "Manageable fatigue. Keep RPE conservative and prioritize clean movement quality."
                            },
                        recommendCloudAdaptation = shouldAdapt,
                    )
                }

                else -> {
                    LocalAssessmentResult(
                        readinessLevel = ReadinessLevel.HIGH,
                        shortAdvice = "Readiness looks strong. Proceed with your scheduled training session.",
                        recommendCloudAdaptation = false,
                    )
                }
            }
        }

    private companion object {
        const val MIN_SCORE = 0
        const val MAX_SCORE = 10
        const val HIGH_PAIN_THRESHOLD = 6
        const val MODERATE_PAIN_ADAPT_THRESHOLD = 4
        const val MODERATE_PAIN_THRESHOLD = 3
        const val HIGH_FATIGUE_THRESHOLD = 7
        val ACUTE_KEYWORDS = listOf("sharp", "hurt", "pain", "strain", "impingement", "flare")
    }
}
