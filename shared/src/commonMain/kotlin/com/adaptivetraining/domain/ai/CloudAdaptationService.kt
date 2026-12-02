package com.adaptivetraining.domain.ai

import com.adaptivetraining.domain.model.AdaptationStreamEvent
import com.adaptivetraining.domain.model.PlanAdaptationRequest
import kotlinx.coroutines.flow.Flow

data class ServerEndpointConfig(
    val baseUrl: String,
)

fun interface CloudAdaptationService {
    fun streamAdaptation(request: PlanAdaptationRequest): Flow<AdaptationStreamEvent>
}
