package com.adaptivetraining.server.telemetry

import com.adaptivetraining.domain.model.AiTelemetryRecord
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.math.round

data class AiTelemetrySample(
    val requestId: String,
    val ttftMs: Long,
    val totalLatencyMs: Long,
    val promptTokens: Int,
    val completionTokens: Int,
    val validationRetries: Int,
    val modelId: String = AiTelemetryLogger.DEFAULT_MODEL_ID,
)

class AiTelemetryLogger(
    private val json: Json = DefaultTelemetryJson,
    private val maxRetainedRecords: Int = DEFAULT_MAX_RETAINED_RECORDS,
) {
    private val logger = LoggerFactory.getLogger(AiTelemetryLogger::class.java)
    private val retainedRecords = ConcurrentLinkedDeque<AiTelemetryRecord>()

    fun record(sample: AiTelemetrySample): AiTelemetryRecord {
        val estimatedCostUsd =
            estimateModelCostUsd(
                modelId = sample.modelId,
                promptTokens = sample.promptTokens,
                completionTokens = sample.completionTokens,
            )
        val record =
            AiTelemetryRecord(
                requestId = sample.requestId,
                ttftMs = sample.ttftMs.coerceAtLeast(0L),
                totalLatencyMs = sample.totalLatencyMs.coerceAtLeast(0L),
                promptTokens = sample.promptTokens.coerceAtLeast(0),
                completionTokens = sample.completionTokens.coerceAtLeast(0),
                estimatedCostUsd = estimatedCostUsd,
                validationRetries = sample.validationRetries.coerceAtLeast(0),
            )

        retainedRecords.addLast(record)
        while (retainedRecords.size > maxRetainedRecords) {
            retainedRecords.pollFirst()
        }

        val serialized = json.encodeToString(AiTelemetryRecord.serializer(), record)
        logger.info("ai_telemetry_model={} ai_telemetry={}", sample.modelId, serialized)
        return record
    }

    fun recentRecords(): List<AiTelemetryRecord> = retainedRecords.toList()

    companion object {
        const val DEFAULT_MODEL_ID = "gemini-3.8-flash"
        private const val DEFAULT_MAX_RETAINED_RECORDS = 200
        private const val TOKENS_PER_MILLION = 1_000_000.0
        private const val GEMINI_FLASH_INPUT_USD_PER_MILLION = 0.30
        private const val GEMINI_FLASH_OUTPUT_USD_PER_MILLION = 2.50
        private const val GEMINI_LITE_INPUT_USD_PER_MILLION = 0.10
        private const val GEMINI_LITE_OUTPUT_USD_PER_MILLION = 0.40
        private const val COST_PRECISION_SCALE = 1_000_000.0

        val DefaultTelemetryJson: Json =
            Json {
                encodeDefaults = true
                ignoreUnknownKeys = true
            }

        fun estimateModelCostUsd(
            modelId: String,
            promptTokens: Int,
            completionTokens: Int,
        ): Double {
            val isLiteModel = modelId.contains("lite", ignoreCase = true)
            val inputRate =
                if (isLiteModel) GEMINI_LITE_INPUT_USD_PER_MILLION else GEMINI_FLASH_INPUT_USD_PER_MILLION
            val outputRate =
                if (isLiteModel) GEMINI_LITE_OUTPUT_USD_PER_MILLION else GEMINI_FLASH_OUTPUT_USD_PER_MILLION
            val safePrompt = promptTokens.coerceAtLeast(0)
            val safeCompletion = completionTokens.coerceAtLeast(0)
            val rawUsd =
                (safePrompt / TOKENS_PER_MILLION) * inputRate +
                    (safeCompletion / TOKENS_PER_MILLION) * outputRate
            return round(rawUsd * COST_PRECISION_SCALE) / COST_PRECISION_SCALE
        }

        fun estimateGeminiFlashCostUsd(
            promptTokens: Int,
            completionTokens: Int,
        ): Double =
            estimateModelCostUsd(
                modelId = DEFAULT_MODEL_ID,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
            )
    }
}
