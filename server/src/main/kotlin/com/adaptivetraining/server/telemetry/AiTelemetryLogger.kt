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
)

class AiTelemetryLogger(
    private val json: Json = DefaultTelemetryJson,
    private val maxRetainedRecords: Int = DEFAULT_MAX_RETAINED_RECORDS,
) {
    private val logger = LoggerFactory.getLogger(AiTelemetryLogger::class.java)
    private val retainedRecords = ConcurrentLinkedDeque<AiTelemetryRecord>()

    fun record(sample: AiTelemetrySample): AiTelemetryRecord {
        val estimatedCostUsd =
            estimateGeminiFlashCostUsd(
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
        logger.info("ai_telemetry={}", serialized)
        return record
    }

    fun recentRecords(): List<AiTelemetryRecord> = retainedRecords.toList()

    companion object {
        private const val DEFAULT_MAX_RETAINED_RECORDS = 200
        private const val TOKENS_PER_MILLION = 1_000_000.0
        private const val GEMINI_FLASH_INPUT_USD_PER_MILLION = 0.30
        private const val GEMINI_FLASH_OUTPUT_USD_PER_MILLION = 2.50
        private const val COST_PRECISION_SCALE = 1_000_000.0

        val DefaultTelemetryJson: Json =
            Json {
                encodeDefaults = true
                ignoreUnknownKeys = true
            }

        fun estimateGeminiFlashCostUsd(
            promptTokens: Int,
            completionTokens: Int,
        ): Double {
            val safePrompt = promptTokens.coerceAtLeast(0)
            val safeCompletion = completionTokens.coerceAtLeast(0)
            val rawUsd =
                (safePrompt / TOKENS_PER_MILLION) * GEMINI_FLASH_INPUT_USD_PER_MILLION +
                    (safeCompletion / TOKENS_PER_MILLION) * GEMINI_FLASH_OUTPUT_USD_PER_MILLION
            return round(rawUsd * COST_PRECISION_SCALE) / COST_PRECISION_SCALE
        }
    }
}
