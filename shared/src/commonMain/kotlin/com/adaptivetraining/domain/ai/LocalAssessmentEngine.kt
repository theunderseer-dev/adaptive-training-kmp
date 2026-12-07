package com.adaptivetraining.domain.ai

import com.adaptivetraining.domain.model.LocalAssessmentResult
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
            ReadinessSafetyPolicy.evaluateDeterministic(
                painScore = painScore,
                fatigueScore = fatigueScore,
                note = note,
            )
        }
}
