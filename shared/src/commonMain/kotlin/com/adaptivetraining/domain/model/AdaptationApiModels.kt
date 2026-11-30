package com.adaptivetraining.domain.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class PlanAdaptationRequest(
    val userConstraint: String,
    val currentPlan: WeeklyPlan? = null,
)

@Serializable
data class PlanAdaptationResponse(
    val diff: PlanAdaptationDiff,
    val telemetry: AiTelemetryRecord,
)

@Serializable
enum class AdaptationErrorCode {
    INVALID_REQUEST,
    MISSING_API_KEY,
    UPSTREAM_TIMEOUT,
    VALIDATION_EXHAUSTED,
    UPSTREAM_UNAVAILABLE,
}

@Serializable
data class AdaptationErrorPayload(
    val code: AdaptationErrorCode,
    val message: String,
    val retryable: Boolean,
)

@Serializable
sealed interface AdaptationStreamEvent {
    @Serializable
    @SerialName("status")
    data class Status(
        val stage: String,
        val message: String,
    ) : AdaptationStreamEvent

    @Serializable
    @SerialName("rationale_chunk")
    data class RationaleChunk(
        val text: String,
    ) : AdaptationStreamEvent

    @Serializable
    @SerialName("completed")
    data class Completed(
        val diff: PlanAdaptationDiff,
        val telemetry: AiTelemetryRecord,
    ) : AdaptationStreamEvent

    @Serializable
    @SerialName("error")
    data class Failed(
        val error: AdaptationErrorPayload,
    ) : AdaptationStreamEvent
}
