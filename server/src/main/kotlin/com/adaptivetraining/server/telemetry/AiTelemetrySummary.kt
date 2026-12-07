package com.adaptivetraining.server.telemetry

import com.adaptivetraining.domain.model.AiTelemetryRecord
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToLong

data class AiTelemetrySummary(
    val totalRequests: Int,
    val avgTtftMs: Long,
    val p95TtftMs: Long,
    val avgTotalLatencyMs: Long,
    val p95TotalLatencyMs: Long,
    val avgPromptTokens: Int,
    val avgCompletionTokens: Int,
    val avgEstimatedCostUsd: Double,
    val totalEstimatedCostUsd: Double,
    val retriedRequests: Int,
    val retryRatePercent: Double,
) {
    companion object {
        private const val P95_QUANTILE = 0.95
        private const val PERCENT_SCALE = 100.0
        private const val ONE_DECIMAL_SCALE = 10.0
        private const val USD_PRECISION_SCALE = 1_000_000.0

        fun fromRecords(records: List<AiTelemetryRecord>): AiTelemetrySummary {
            if (records.isEmpty()) {
                return AiTelemetrySummary(
                    totalRequests = 0,
                    avgTtftMs = 0L,
                    p95TtftMs = 0L,
                    avgTotalLatencyMs = 0L,
                    p95TotalLatencyMs = 0L,
                    avgPromptTokens = 0,
                    avgCompletionTokens = 0,
                    avgEstimatedCostUsd = 0.0,
                    totalEstimatedCostUsd = 0.0,
                    retriedRequests = 0,
                    retryRatePercent = 0.0,
                )
            }

            val ttfts = records.map(AiTelemetryRecord::ttftMs).sorted()
            val latencies = records.map(AiTelemetryRecord::totalLatencyMs).sorted()
            val totalCost = records.sumOf(AiTelemetryRecord::estimatedCostUsd)
            val retriedCount = records.count { it.validationRetries > 0 }
            val rawRetryRate = (retriedCount.toDouble() / records.size) * PERCENT_SCALE

            return AiTelemetrySummary(
                totalRequests = records.size,
                avgTtftMs = ttfts.average().roundToLong(),
                p95TtftMs = percentileNearestRank(ttfts, P95_QUANTILE),
                avgTotalLatencyMs = latencies.average().roundToLong(),
                p95TotalLatencyMs = percentileNearestRank(latencies, P95_QUANTILE),
                avgPromptTokens = records.map(AiTelemetryRecord::promptTokens).average().toInt(),
                avgCompletionTokens = records.map(AiTelemetryRecord::completionTokens).average().toInt(),
                avgEstimatedCostUsd = roundScale(totalCost / records.size, USD_PRECISION_SCALE),
                totalEstimatedCostUsd = roundScale(totalCost, USD_PRECISION_SCALE),
                retriedRequests = retriedCount,
                retryRatePercent = roundScale(rawRetryRate, ONE_DECIMAL_SCALE),
            )
        }

        private fun percentileNearestRank(
            sortedValues: List<Long>,
            quantile: Double,
        ): Long {
            val rankIndex = (ceil(quantile * sortedValues.size).toInt() - 1).coerceIn(0, sortedValues.lastIndex)
            return sortedValues[rankIndex]
        }

        private fun roundScale(
            value: Double,
            scale: Double,
        ): Double = kotlin.math.round(value * scale) / scale
    }

    fun formatSummaryLines(
        passedCases: Int,
        totalCases: Int,
    ): String =
        buildString {
            appendLine("=== Aggregate Cloud AI Telemetry Summary ===")
            appendLine("Prompt Eval Pass Rate      : $passedCases / $totalCases")
            appendLine("Cloud TTFT (avg / p95)     : ${avgTtftMs}ms / ${p95TtftMs}ms")
            appendLine("Total Latency (avg / p95)  : ${avgTotalLatencyMs}ms / ${p95TotalLatencyMs}ms")
            appendLine("Avg Tokens (in / out)      : $avgPromptTokens / $avgCompletionTokens")
            appendLine(
                String.format(
                    Locale.US,
                    "Est. Cost (avg / total)    : $%.6f / $%.6f",
                    avgEstimatedCostUsd,
                    totalEstimatedCostUsd,
                ),
            )
            appendLine(
                String.format(
                    Locale.US,
                    "Validation Self-Correction : %.1f%% (%d / %d requests retried)",
                    retryRatePercent,
                    retriedRequests,
                    totalRequests,
                ),
            )
        }
}
