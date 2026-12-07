package com.adaptivetraining.server.service

import ai.koog.agents.core.agent.exception.AIAgentException
import ai.koog.prompt.executor.clients.LLMClientException
import com.adaptivetraining.data.catalog.CatalogDataSource
import com.adaptivetraining.domain.fixture.DefaultWeeklyPlanFixture
import com.adaptivetraining.domain.model.AdaptationErrorCode
import com.adaptivetraining.domain.model.AdaptationErrorPayload
import com.adaptivetraining.domain.model.AdaptationStreamEvent
import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.domain.model.PlanAdaptationRequest
import com.adaptivetraining.domain.model.WeeklyPlan
import com.adaptivetraining.domain.validation.PlanValidationResult
import com.adaptivetraining.domain.validation.PlanValidationViolation
import com.adaptivetraining.domain.validation.PlanValidator
import com.adaptivetraining.server.ai.AdaptationGenerationInput
import com.adaptivetraining.server.ai.AdaptationModelRunner
import com.adaptivetraining.server.ai.FindSafeAlternativesTool
import com.adaptivetraining.server.ai.MissingGeminiApiKeyException
import com.adaptivetraining.server.ai.ModelGenerationOutput
import com.adaptivetraining.server.telemetry.AiTelemetryLogger
import com.adaptivetraining.server.telemetry.AiTelemetrySample
import com.adaptivetraining.util.DispatcherProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

data class AdaptationOrchestratorConfig(
    val requestTimeoutMs: Long = AdaptationOrchestrator.DEFAULT_REQUEST_TIMEOUT_MS,
    val maxConcurrentAdaptations: Int = AdaptationOrchestrator.DEFAULT_MAX_CONCURRENT_ADAPTATIONS,
)

class AdaptationOrchestrator(
    private val catalogDataSource: CatalogDataSource,
    private val planValidator: PlanValidator,
    private val modelRunner: AdaptationModelRunner,
    private val telemetryLogger: AiTelemetryLogger,
    private val dispatchers: DispatcherProvider,
    config: AdaptationOrchestratorConfig = AdaptationOrchestratorConfig(),
) {
    private val requestTimeoutMs: Long = config.requestTimeoutMs
    private val logger = LoggerFactory.getLogger(AdaptationOrchestrator::class.java)
    private val catalogMutex = Mutex()
    private val adaptationBulkhead = Semaphore(permits = config.maxConcurrentAdaptations.coerceAtLeast(1))

    @Volatile
    private var cachedCatalog: List<Exercise>? = null

    suspend fun getCatalogExerciseCount(): Int = loadCatalog().size

    /**
     * Validates request bounds and acquires a concurrency permit *before* HTTP streaming headers are committed,
     * allowing both `/api/adapt` and `/api/adapt/stream` to return proper 400/503 status codes on rejection.
     */
    fun admitAdaptation(request: PlanAdaptationRequest): AdaptationAdmission {
        val normalizedConstraint = request.userConstraint.trim()
        val validationError = validateRequestBounds(normalizedConstraint, request.currentPlan)
        return when {
            validationError != null ->
                AdaptationAdmission.Rejected(
                    AdaptationErrorPayload(
                        code = AdaptationErrorCode.INVALID_REQUEST,
                        message = validationError,
                        retryable = false,
                    ),
                )

            !adaptationBulkhead.tryAcquire() ->
                AdaptationAdmission.Rejected(
                    AdaptationErrorPayload(
                        code = AdaptationErrorCode.UPSTREAM_UNAVAILABLE,
                        message = "Cloud AI coach is busy handling other requests. Please retry shortly.",
                        retryable = true,
                    ),
                )

            else -> {
                val released = AtomicBoolean(false)
                val releaseOnce = {
                    if (released.compareAndSet(false, true)) {
                        adaptationBulkhead.release()
                    }
                }
                AdaptationAdmission.Admitted(
                    events =
                        channelFlow {
                            try {
                                runGuardedAdaptation(
                                    normalizedConstraint = normalizedConstraint,
                                    requestedPlan = request.currentPlan,
                                    emitEvent = { event -> send(event) },
                                )
                            } finally {
                                releaseOnce()
                            }
                        },
                    releasePermit = releaseOnce,
                )
            }
        }
    }

    fun adaptPlanStream(request: PlanAdaptationRequest): Flow<AdaptationStreamEvent> =
        channelFlow {
            when (val admission = admitAdaptation(request)) {
                is AdaptationAdmission.Rejected -> send(AdaptationStreamEvent.Failed(admission.error))
                is AdaptationAdmission.Admitted ->
                    admission.use {
                        admission.events.collect { event -> send(event) }
                    }
            }
        }

    private suspend fun runGuardedAdaptation(
        normalizedConstraint: String,
        requestedPlan: WeeklyPlan?,
        emitEvent: suspend (AdaptationStreamEvent) -> Unit,
    ) {
        val requestId = "adapt_${UUID.randomUUID()}"
        val startedAtNanos = System.nanoTime()

        try {
            val catalog = loadCatalog()
            val basePlan = requestedPlan ?: DefaultWeeklyPlanFixture.create()
            emitEvent(
                AdaptationStreamEvent.Status(
                    stage = "analyzing",
                    message = "Analyzing biomechanical constraints against 36-exercise catalog...",
                ),
            )

            val generationInput =
                AdaptationGenerationInput(
                    userConstraint = normalizedConstraint,
                    activePlan = basePlan,
                    catalog = catalog,
                )

            val outcome =
                withTimeout(requestTimeoutMs) {
                    executeWithBoundedValidationRetry(
                        baseInput = generationInput,
                        emitEvent = emitEvent,
                    )
                }

            emitFinalOutcome(
                requestId = requestId,
                startedAtNanos = startedAtNanos,
                outcome = outcome,
                emitEvent = emitEvent,
            )
        } catch (missingKey: MissingGeminiApiKeyException) {
            emitEvent(missingKey.toFailedEvent())
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            emitEvent(timeoutFailedEvent())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (upstream: LLMClientException) {
            emitEvent(upstreamFailedEvent(upstream))
        } catch (agentError: AIAgentException) {
            emitEvent(upstreamFailedEvent(agentError))
        } catch (ioError: IOException) {
            emitEvent(upstreamFailedEvent(ioError))
        } catch (serializationError: SerializationException) {
            emitEvent(upstreamFailedEvent(serializationError))
        } catch (argError: IllegalArgumentException) {
            emitEvent(upstreamFailedEvent(argError))
        } catch (stateError: IllegalStateException) {
            emitEvent(upstreamFailedEvent(stateError))
        }
    }

    private suspend fun executeWithBoundedValidationRetry(
        baseInput: AdaptationGenerationInput,
        emitEvent: suspend (AdaptationStreamEvent) -> Unit,
    ): ValidatedAttemptOutcome {
        val initialOutput =
            modelRunner.generateAdaptation(
                input = baseInput,
                onProgress = emitEvent,
            )

        emitEvent(
            AdaptationStreamEvent.Status(
                stage = "validating",
                message = "Verifying generated exerciseIds and contraindications...",
            ),
        )

        val expectedDays = baseInput.activePlan.days.map { it.dayOfWeek }
        return when (
            val initialValidation =
                planValidator.validateAdaptationDiff(
                    diff = initialOutput.diff,
                    catalog = baseInput.catalog,
                    expectedDayNames = expectedDays,
                )
        ) {
            PlanValidationResult.Valid ->
                ValidatedAttemptOutcome.Success(
                    output = initialOutput,
                    validationRetries = 0,
                )

            is PlanValidationResult.Invalid ->
                executeRetryAttempt(
                    baseInput = baseInput,
                    initialOutput = initialOutput,
                    errorReport =
                        buildCorrectionFeedback(
                            invalid = initialValidation,
                            detectedConstraints = initialOutput.diff.detectedConstraints,
                            catalog = baseInput.catalog,
                            dispatchers = dispatchers,
                        ),
                    emitEvent = emitEvent,
                )
        }
    }

    private suspend fun executeRetryAttempt(
        baseInput: AdaptationGenerationInput,
        initialOutput: ModelGenerationOutput,
        errorReport: String,
        emitEvent: suspend (AdaptationStreamEvent) -> Unit,
    ): ValidatedAttemptOutcome {
        emitEvent(
            AdaptationStreamEvent.Status(
                stage = "retrying",
                message = "Validation caught unsafe/unknown IDs; running self-correction retry (1/$MAX_RETRIES)...",
            ),
        )

        val retryOutput =
            modelRunner.generateAdaptation(
                input = baseInput.copy(validationFeedback = errorReport),
                onProgress = emitEvent,
            )

        val retryValidation =
            planValidator.validateAdaptationDiff(
                diff = retryOutput.diff,
                catalog = baseInput.catalog,
                expectedDayNames = baseInput.activePlan.days.map { it.dayOfWeek },
            )
        val combinedPromptTokens = initialOutput.promptTokens + retryOutput.promptTokens
        val combinedCompletionTokens = initialOutput.completionTokens + retryOutput.completionTokens
        val earliestTtft = initialOutput.firstActivityLatencyMs ?: retryOutput.firstActivityLatencyMs

        return when (retryValidation) {
            PlanValidationResult.Valid ->
                ValidatedAttemptOutcome.Success(
                    output =
                        ModelGenerationOutput(
                            diff = retryOutput.diff,
                            promptTokens = combinedPromptTokens,
                            completionTokens = combinedCompletionTokens,
                            firstActivityLatencyMs = earliestTtft,
                            modelId = retryOutput.modelId,
                        ),
                    validationRetries = MAX_RETRIES,
                )

            is PlanValidationResult.Invalid ->
                ValidatedAttemptOutcome.ValidationExhausted(
                    finalErrorReport = retryValidation.formatErrorReport(),
                    promptTokens = combinedPromptTokens,
                    completionTokens = combinedCompletionTokens,
                    firstActivityLatencyMs = earliestTtft,
                    modelId = retryOutput.modelId,
                )
        }
    }

    private suspend fun emitFinalOutcome(
        requestId: String,
        startedAtNanos: Long,
        outcome: ValidatedAttemptOutcome,
        emitEvent: suspend (AdaptationStreamEvent) -> Unit,
    ) {
        val totalLatencyMs = ((System.nanoTime() - startedAtNanos) / NANOS_PER_MILLI).coerceAtLeast(1L)
        when (outcome) {
            is ValidatedAttemptOutcome.Success -> {
                val ttftMs = outcome.output.firstActivityLatencyMs ?: totalLatencyMs
                val telemetry =
                    telemetryLogger.record(
                        AiTelemetrySample(
                            requestId = requestId,
                            ttftMs = ttftMs,
                            totalLatencyMs = totalLatencyMs,
                            promptTokens = outcome.output.promptTokens,
                            completionTokens = outcome.output.completionTokens,
                            validationRetries = outcome.validationRetries,
                            modelId = outcome.output.modelId,
                        ),
                    )
                emitEvent(AdaptationStreamEvent.RationaleChunk(text = outcome.output.diff.summary))
                emitEvent(
                    AdaptationStreamEvent.Completed(
                        diff = outcome.output.diff,
                        telemetry = telemetry,
                    ),
                )
            }

            is ValidatedAttemptOutcome.ValidationExhausted -> {
                val ttftMs = outcome.firstActivityLatencyMs ?: totalLatencyMs
                telemetryLogger.record(
                    AiTelemetrySample(
                        requestId = requestId,
                        ttftMs = ttftMs,
                        totalLatencyMs = totalLatencyMs,
                        promptTokens = outcome.promptTokens,
                        completionTokens = outcome.completionTokens,
                        validationRetries = MAX_RETRIES,
                        modelId = outcome.modelId,
                    ),
                )
                emitEvent(
                    AdaptationStreamEvent.Failed(
                        AdaptationErrorPayload(
                            code = AdaptationErrorCode.VALIDATION_EXHAUSTED,
                            message =
                                "Generated plan failed safety validation after bounded retry:\n" +
                                    outcome.finalErrorReport,
                            retryable = true,
                        ),
                    ),
                )
            }
        }
    }

    private fun upstreamFailedEvent(cause: Throwable): AdaptationStreamEvent.Failed {
        val safeSummary = summarizeThrowableSafely(cause)
        logger.warn("Upstream Cloud AI failure ({}): {}", cause::class.simpleName, safeSummary)
        return AdaptationStreamEvent.Failed(
            AdaptationErrorPayload(
                code = AdaptationErrorCode.UPSTREAM_UNAVAILABLE,
                message = "Cloud AI service is temporarily unavailable. Please try again shortly.",
                retryable = true,
            ),
        )
    }

    private suspend fun loadCatalog(): List<Exercise> {
        cachedCatalog?.let { return it }
        return catalogMutex.withLock {
            cachedCatalog?.let { return@withLock it }
            val rawJson = catalogDataSource.loadRawCatalogJson()
            val parsed =
                withContext(dispatchers.default) {
                    OrchestratorJson.decodeFromString(ListSerializer(Exercise.serializer()), rawJson)
                }
            cachedCatalog = parsed
            parsed
        }
    }

    private fun MissingGeminiApiKeyException.toFailedEvent(): AdaptationStreamEvent.Failed =
        AdaptationStreamEvent.Failed(
            AdaptationErrorPayload(
                code = AdaptationErrorCode.MISSING_API_KEY,
                message = "Server AI credentials are not configured.",
                retryable = false,
            ),
        )

    private fun timeoutFailedEvent(): AdaptationStreamEvent.Failed =
        AdaptationStreamEvent.Failed(
            AdaptationErrorPayload(
                code = AdaptationErrorCode.UPSTREAM_TIMEOUT,
                message = "Cloud AI adaptation timed out after ${requestTimeoutMs}ms.",
                retryable = true,
            ),
        )

    sealed interface AdaptationAdmission {
        data class Rejected(
            val error: AdaptationErrorPayload,
        ) : AdaptationAdmission

        class Admitted(
            val events: Flow<AdaptationStreamEvent>,
            private val releasePermit: () -> Unit,
        ) : AdaptationAdmission,
            AutoCloseable {
            override fun close() {
                releasePermit()
            }
        }
    }

    private sealed interface ValidatedAttemptOutcome {
        data class Success(
            val output: ModelGenerationOutput,
            val validationRetries: Int,
        ) : ValidatedAttemptOutcome

        data class ValidationExhausted(
            val finalErrorReport: String,
            val promptTokens: Int,
            val completionTokens: Int,
            val firstActivityLatencyMs: Long?,
            val modelId: String,
        ) : ValidatedAttemptOutcome
    }

    companion object {
        const val DEFAULT_REQUEST_TIMEOUT_MS = 90_000L
        const val DEFAULT_MAX_CONCURRENT_ADAPTATIONS = 8
        const val MAX_CONSTRAINT_LENGTH = 1_000
        const val MAX_PLAN_DAYS = 14
        const val MAX_PLAN_ITEMS = 100
        const val MAX_RETRIES = 1
        private const val NANOS_PER_MILLI = 1_000_000L
        private val SECRET_QUERY_REGEX =
            Regex("([?&](?:key|api_key)=)[^&\\s\\]]+", RegexOption.IGNORE_CASE)
        private val SECRET_HEADER_REGEX =
            Regex("((?:bearer\\s+|x-goog-api-key[:=]\\s*))[^\\s,;\\]]+", RegexOption.IGNORE_CASE)
        private val OrchestratorJson =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }

        internal fun redactSecrets(rawText: String): String =
            SECRET_HEADER_REGEX.replace(
                SECRET_QUERY_REGEX.replace(rawText, "\$1<REDACTED>"),
                "\$1<REDACTED>",
            )
    }
}

private fun validateRequestBounds(
    normalizedConstraint: String,
    currentPlan: WeeklyPlan?,
): String? =
    when {
        normalizedConstraint.isEmpty() -> "userConstraint must not be blank."
        normalizedConstraint.length > AdaptationOrchestrator.MAX_CONSTRAINT_LENGTH ->
            "userConstraint exceeds maximum length of ${AdaptationOrchestrator.MAX_CONSTRAINT_LENGTH} characters."
        currentPlan != null && currentPlan.days.size > AdaptationOrchestrator.MAX_PLAN_DAYS ->
            "currentPlan exceeds maximum of ${AdaptationOrchestrator.MAX_PLAN_DAYS} days."
        currentPlan != null && currentPlan.days.sumOf { it.items.size } > AdaptationOrchestrator.MAX_PLAN_ITEMS ->
            "currentPlan exceeds maximum of ${AdaptationOrchestrator.MAX_PLAN_ITEMS} scheduled items."
        else -> null
    }

private suspend fun buildCorrectionFeedback(
    invalid: PlanValidationResult.Invalid,
    detectedConstraints: List<String>,
    catalog: List<Exercise>,
    dispatchers: DispatcherProvider,
): String =
    withContext(dispatchers.default) {
        val catalogById = catalog.associateBy(Exercise::id)
        val leaks = invalid.violations.filterIsInstance<PlanValidationViolation.ContraindicationLeak>()
        val excludedTags = (detectedConstraints + leaks.flatMap { it.violatedTags }).distinct()
        val replacementHints =
            leaks
                .map { it.exerciseId }
                .distinct()
                .mapNotNull { leakedId ->
                    val pattern = catalogById[leakedId]?.movementPattern ?: return@mapNotNull null
                    val safeIds =
                        FindSafeAlternativesTool
                            .filterCatalogDeterministically(
                                catalog = catalog,
                                excludedContraindications = excludedTags,
                                targetPattern = pattern,
                            ).map(Exercise::id)
                    "- Replace '$leakedId' ($pattern) with one of: ${safeIds.joinToString(", ")}"
                }

        buildString {
            append(invalid.formatErrorReport())
            if (replacementHints.isNotEmpty()) {
                appendLine()
                appendLine()
                appendLine("VERIFIED SAFE REPLACEMENTS (same movement pattern, zero excluded tags):")
                append(replacementHints.joinToString("\n"))
            }
        }
    }

private fun summarizeThrowableSafely(cause: Throwable): String =
    generateSequence(cause) { it.cause }
        .take(MAX_THROWABLE_CAUSE_DEPTH)
        .mapNotNull { throwable ->
            throwable.message?.trim()?.takeIf(String::isNotEmpty)
                ?: throwable::class.simpleName
        }.distinct()
        .joinToString(" <- ")
        .let(AdaptationOrchestrator::redactSecrets)

private const val MAX_THROWABLE_CAUSE_DEPTH = 4
