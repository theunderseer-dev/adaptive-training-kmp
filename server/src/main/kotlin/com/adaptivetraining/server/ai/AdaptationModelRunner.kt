package com.adaptivetraining.server.ai

import ai.koog.agents.core.agent.AIAgent
import ai.koog.agents.core.tools.ToolRegistry
import ai.koog.agents.ext.agent.structuredOutputWithToolsStrategy
import ai.koog.agents.features.eventHandler.feature.handleEvents
import ai.koog.prompt.executor.clients.ConnectionTimeoutConfig
import ai.koog.prompt.executor.clients.google.GoogleClientSettings
import ai.koog.prompt.executor.clients.google.GoogleLLMClient
import ai.koog.prompt.executor.clients.google.GoogleModels
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.executor.model.StructureFixingParser
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.streaming.StreamFrame
import ai.koog.prompt.structure.StructuredRequest
import ai.koog.prompt.structure.StructuredRequestConfig
import ai.koog.prompt.structure.json.JsonStructure
import com.adaptivetraining.domain.model.AdaptationStreamEvent
import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.domain.model.PlanAdaptationDiff
import com.adaptivetraining.domain.model.WeeklyPlan
import com.adaptivetraining.util.DispatcherProvider
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class MissingGeminiApiKeyException(
    message: String = "GEMINI_API_KEY environment variable is not configured on the server.",
) : IllegalStateException(message)

data class AdaptationGenerationInput(
    val userConstraint: String,
    val activePlan: WeeklyPlan,
    val catalog: List<Exercise>,
    val validationFeedback: String? = null,
)

data class ModelGenerationOutput(
    val diff: PlanAdaptationDiff,
    val promptTokens: Int,
    val completionTokens: Int,
    val firstActivityLatencyMs: Long?,
)

fun interface AdaptationModelRunner {
    suspend fun generateAdaptation(
        input: AdaptationGenerationInput,
        onProgress: suspend (AdaptationStreamEvent) -> Unit,
    ): ModelGenerationOutput
}

class KoogGeminiModelRunner(
    private val dispatchers: DispatcherProvider,
    private val json: Json,
    private val apiKeyProvider: () -> String? = { System.getenv(GEMINI_API_KEY_ENV) },
    private val modelIdOverride: String? = System.getenv(GEMINI_MODEL_ENV),
    private val requestTimeoutMs: Long = DEFAULT_MODEL_TIMEOUT_MS,
) : AdaptationModelRunner {
    override suspend fun generateAdaptation(
        input: AdaptationGenerationInput,
        onProgress: suspend (AdaptationStreamEvent) -> Unit,
    ): ModelGenerationOutput {
        val apiKey =
            apiKeyProvider()?.trim()?.takeIf(String::isNotEmpty)
                ?: throw MissingGeminiApiKeyException()

        val clientSettings =
            GoogleClientSettings(
                timeoutConfig =
                    ConnectionTimeoutConfig(
                        requestTimeoutMillis = requestTimeoutMs,
                        connectTimeoutMillis = CONNECT_TIMEOUT_MS,
                        socketTimeoutMillis = requestTimeoutMs,
                    ),
            )

        return GoogleLLMClient(apiKey = apiKey, settings = clientSettings).use { googleClient ->
            runKoogAgent(
                googleClient = googleClient,
                input = input,
                onProgress = onProgress,
            )
        }
    }

    private suspend fun runKoogAgent(
        googleClient: GoogleLLMClient,
        input: AdaptationGenerationInput,
        onProgress: suspend (AdaptationStreamEvent) -> Unit,
    ): ModelGenerationOutput {
        val selectedModel = resolveGeminiModel(modelIdOverride)
        val executor = PromptExecutor.builder().addClient(googleClient).build()
        val toolRegistry = buildToolRegistry(input.activePlan, input.catalog)
        val structuredConfig = buildStructuredConfig(googleClient)
        val fixingParser = StructureFixingParser(model = selectedModel, retries = STRUCTURE_FIX_RETRIES)

        val startedAtNanos = System.nanoTime()
        val firstEventMillis = AtomicLong(UNSET_LATENCY)
        val promptTokens = AtomicInteger(0)
        val completionTokens = AtomicInteger(0)

        val agent =
            AIAgent(
                promptExecutor = executor,
                llmModel = selectedModel,
                strategy =
                    structuredOutputWithToolsStrategy(
                        config = structuredConfig,
                        fixingParser = fixingParser,
                    ),
                toolRegistry = toolRegistry,
                systemPrompt = buildSystemPrompt(input.catalog),
                maxIterations = MAX_AGENT_ITERATIONS,
            ) {
                installTelemetryAndStreamHooks(
                    startedAtNanos = startedAtNanos,
                    firstEventMillis = firstEventMillis,
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    onProgress = onProgress,
                )
            }

        val diff = agent.run(buildUserPrompt(input.userConstraint, input.validationFeedback))
        val recordedTtft = firstEventMillis.get().takeIf { it >= 0L }

        return ModelGenerationOutput(
            diff = diff,
            promptTokens = promptTokens.get(),
            completionTokens = completionTokens.get(),
            firstActivityLatencyMs = recordedTtft,
        )
    }

    private fun buildToolRegistry(
        activePlan: WeeklyPlan,
        catalog: List<Exercise>,
    ): ToolRegistry =
        ToolRegistry
            .builder()
            .apply {
                tool(GetCurrentPlanTool(activePlan = activePlan, json = json))
                tool(
                    FindSafeAlternativesTool(
                        catalog = catalog,
                        dispatchers = dispatchers,
                        json = json,
                    ),
                )
            }.build()

    private fun buildStructuredConfig(googleClient: GoogleLLMClient): StructuredRequestConfig<PlanAdaptationDiff> {
        val structure =
            JsonStructure.create(
                id = "PlanAdaptationDiff",
                serializer = PlanAdaptationDiff.serializer(),
                json = json,
                schemaGenerator = googleClient.getStandardJsonSchemaGenerator(),
            )
        return StructuredRequestConfig(default = StructuredRequest.Native(structure))
    }

    private fun ai.koog.agents.core.agent.GraphAIAgent.FeatureContext.installTelemetryAndStreamHooks(
        startedAtNanos: Long,
        firstEventMillis: AtomicLong,
        promptTokens: AtomicInteger,
        completionTokens: AtomicInteger,
        onProgress: suspend (AdaptationStreamEvent) -> Unit,
    ) {
        fun markFirstTokenIfNeeded() {
            val elapsedMs = (System.nanoTime() - startedAtNanos) / NANOS_PER_MILLI
            firstEventMillis.compareAndSet(UNSET_LATENCY, elapsedMs)
        }

        handleEvents {
            onToolCallStarting { context ->
                markFirstTokenIfNeeded()
                onProgress(
                    AdaptationStreamEvent.Status(
                        stage = "tool_call",
                        message = "Invoking deterministic tool '${context.toolName}'...",
                    ),
                )
            }

            onLLMStreamingFrameReceived { context ->
                markFirstTokenIfNeeded()
                val chunk =
                    when (val frame = context.streamFrame) {
                        is StreamFrame.ReasoningDelta -> frame.text
                        is StreamFrame.TextDelta -> frame.text
                        else -> null
                    }
                if (!chunk.isNullOrBlank()) {
                    onProgress(AdaptationStreamEvent.RationaleChunk(text = chunk))
                }
            }

            onLLMCallCompleted { context ->
                markFirstTokenIfNeeded()
                val meta = context.response?.metaInfo
                meta?.inputTokensCount?.let(promptTokens::addAndGet)
                meta?.outputTokensCount?.let(completionTokens::addAndGet)
            }
        }
    }

    companion object {
        const val GEMINI_API_KEY_ENV = "GEMINI_API_KEY"
        const val GEMINI_MODEL_ENV = "GEMINI_MODEL"
        private const val DEFAULT_MODEL_TIMEOUT_MS = 35_000L
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val UNSET_LATENCY = -1L
        private const val MAX_AGENT_ITERATIONS = 12
        private const val STRUCTURE_FIX_RETRIES = 1

        fun resolveGeminiModel(modelIdOverride: String?): LLModel {
            val requested = modelIdOverride?.trim()?.takeIf(String::isNotEmpty)
            if (requested != null) {
                GoogleModels.models.firstOrNull { it.id.equals(requested, ignoreCase = true) }?.let { return it }
            }
            return GoogleModels.Gemini2_5Flash
        }

        fun buildSystemPrompt(catalog: List<Exercise>): String {
            val knownContraindications =
                catalog
                    .flatMap(Exercise::contraindications)
                    .distinct()
                    .sorted()
                    .joinToString(", ")

            return """
                You are an expert sports biomechanics and strength-programming assistant.
                Your job is to safely adapt a user's WeeklyPlan based on their reported injury or physical constraint.

                MANDATORY PROTOCOL:
                1. Call `getCurrentPlan` first to inspect every scheduled day and exerciseId.
                2. Map the user's complaint to standardized contraindication tags from: [$knownContraindications].
                3. For each aggravated exercise, call `findSafeAlternatives` with `excludedContraindications` and the exercise's movementPattern to retrieve verified replacements.
                4. NEVER invent or hallucinate an exerciseId. Every exerciseId in `substitutions` and `updatedPlan` MUST come strictly from `getCurrentPlan` or `findSafeAlternatives`.
                5. Ensure ZERO exercises in `updatedPlan` carry any tag listed in `detectedConstraints`.
                6. Keep unaffected days and safe exercises intact to preserve training stimulus.
                """.trimIndent()
        }

        fun buildUserPrompt(
            userConstraint: String,
            validationFeedback: String?,
        ): String =
            if (validationFeedback.isNullOrBlank()) {
                "User constraint: ${userConstraint.trim()}"
            } else {
                """
                User constraint: ${userConstraint.trim()}

                CRITICAL SELF-CORRECTION REQUIRED:
                Your previous PlanAdaptationDiff failed deterministic catalog/biomechanics validation with:
                $validationFeedback

                Call `findSafeAlternatives` and return a corrected PlanAdaptationDiff where 100% of exerciseIds exist in exercise_catalog.json and 0 exercises violate the excluded contraindications.
                """.trimIndent()
            }
    }
}
