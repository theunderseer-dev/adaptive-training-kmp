package com.adaptivetraining.server

import com.adaptivetraining.domain.model.AdaptationErrorCode
import com.adaptivetraining.domain.model.AdaptationErrorPayload
import com.adaptivetraining.domain.model.AdaptationStreamEvent
import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.domain.model.PlanAdaptationRequest
import com.adaptivetraining.domain.model.PlanAdaptationResponse
import com.adaptivetraining.domain.validation.PlanValidator
import com.adaptivetraining.server.ai.AdaptationModelRunner
import com.adaptivetraining.server.ai.KoogGeminiModelRunner
import com.adaptivetraining.server.service.AdaptationOrchestrator
import com.adaptivetraining.server.telemetry.AiTelemetryLogger
import com.adaptivetraining.util.DefaultDispatcherProvider
import com.adaptivetraining.util.DispatcherProvider
import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.CannotTransformContentToTypeException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receive
import io.ktor.server.response.cacheControl
import io.ktor.server.response.respond
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private const val DEFAULT_PORT = 8080
private const val PORT_ENV_KEY = "PORT"

@Serializable
data class ServerHealthResponse(
    val status: String,
    val catalogExerciseCount: Int,
    val geminiApiKeyConfigured: Boolean,
)

fun main() {
    val port = System.getenv(PORT_ENV_KEY)?.toIntOrNull() ?: DEFAULT_PORT
    embeddedServer(
        factory = Netty,
        port = port,
        module = Application::configureServerModule,
    ).start(wait = true)
}

fun Application.configureServerModule(
    dispatchers: DispatcherProvider = DefaultDispatcherProvider(),
    apiKeyProvider: () -> String? = { System.getenv(KoogGeminiModelRunner.GEMINI_API_KEY_ENV) },
    telemetryLogger: AiTelemetryLogger = AiTelemetryLogger(),
    requestTimeoutMs: Long = AdaptationOrchestrator.DEFAULT_REQUEST_TIMEOUT_MS,
    modelRunnerOverride: AdaptationModelRunner? = null,
) {
    val jsonCodec =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    val catalogSource = ClasspathCatalogDataSource(dispatchers = dispatchers)
    val planValidator = PlanValidator(dispatchers = dispatchers)
    val modelRunner =
        modelRunnerOverride
            ?: KoogGeminiModelRunner(
                dispatchers = dispatchers,
                json = jsonCodec,
                apiKeyProvider = apiKeyProvider,
            )
    monitor.subscribe(ApplicationStopped) {
        (modelRunner as? AutoCloseable)?.close()
    }
    val orchestrator =
        AdaptationOrchestrator(
            catalogDataSource = catalogSource,
            planValidator = planValidator,
            modelRunner = modelRunner,
            telemetryLogger = telemetryLogger,
            dispatchers = dispatchers,
            requestTimeoutMs = requestTimeoutMs,
        )

    install(ContentNegotiation) {
        json(jsonCodec)
    }

    routing {
        get("/health") {
            val rawCatalog = catalogSource.loadRawCatalogJson()
            val exercises =
                withContext(dispatchers.default) {
                    jsonCodec.decodeFromString(ListSerializer(Exercise.serializer()), rawCatalog)
                }
            call.respond(
                ServerHealthResponse(
                    status = "ok",
                    catalogExerciseCount = exercises.size,
                    geminiApiKeyConfigured = !apiKeyProvider().isNullOrBlank(),
                ),
            )
        }

        post("/api/adapt") {
            call.handleSyncAdaptation(orchestrator = orchestrator)
        }

        post("/api/adapt/stream") {
            call.handleSseAdaptation(orchestrator = orchestrator, jsonCodec = jsonCodec)
        }
    }
}

private suspend fun ApplicationCall.handleSyncAdaptation(orchestrator: AdaptationOrchestrator) {
    val request = receiveAdaptationRequestOrNull() ?: return
    var terminalEvent: AdaptationStreamEvent? = null

    orchestrator.adaptPlanStream(request).collect { event ->
        if (event is AdaptationStreamEvent.Completed || event is AdaptationStreamEvent.Failed) {
            terminalEvent = event
        }
    }

    when (val finalEvent = terminalEvent) {
        is AdaptationStreamEvent.Completed ->
            respond(
                status = HttpStatusCode.OK,
                message = PlanAdaptationResponse(diff = finalEvent.diff, telemetry = finalEvent.telemetry),
            )

        is AdaptationStreamEvent.Failed ->
            respond(
                status = finalEvent.error.code.toHttpStatusCode(),
                message = finalEvent.error,
            )

        else ->
            respond(
                status = HttpStatusCode.InternalServerError,
                message =
                    AdaptationErrorPayload(
                        code = AdaptationErrorCode.UPSTREAM_UNAVAILABLE,
                        message = "Adaptation stream ended without a terminal result.",
                        retryable = true,
                    ),
            )
    }
}

private suspend fun ApplicationCall.handleSseAdaptation(
    orchestrator: AdaptationOrchestrator,
    jsonCodec: Json,
) {
    val request = receiveAdaptationRequestOrNull() ?: return
    response.cacheControl(CacheControl.NoCache(null))

    respondTextWriter(
        contentType = ContentType.Text.EventStream,
        status = HttpStatusCode.OK,
    ) {
        orchestrator.adaptPlanStream(request).collect { event ->
            val eventType = event.sseEventName()
            val payload = jsonCodec.encodeToString(AdaptationStreamEvent.serializer(), event)
            write("event: $eventType\n")
            write("data: $payload\n\n")
            flush()
        }
    }
}

private suspend fun ApplicationCall.receiveAdaptationRequestOrNull(): PlanAdaptationRequest? =
    try {
        receive<PlanAdaptationRequest>()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: BadRequestException) {
        respondMalformedRequest()
        null
    } catch (_: CannotTransformContentToTypeException) {
        respondMalformedRequest()
        null
    } catch (_: SerializationException) {
        respondMalformedRequest()
        null
    }

private suspend fun ApplicationCall.respondMalformedRequest() {
    respond(
        status = HttpStatusCode.BadRequest,
        message =
            AdaptationErrorPayload(
                code = AdaptationErrorCode.INVALID_REQUEST,
                message = "Malformed JSON request body; expected PlanAdaptationRequest.",
                retryable = false,
            ),
    )
}

private fun AdaptationStreamEvent.sseEventName(): String =
    when (this) {
        is AdaptationStreamEvent.Status -> "status"
        is AdaptationStreamEvent.RationaleChunk -> "rationale_chunk"
        is AdaptationStreamEvent.Completed -> "completed"
        is AdaptationStreamEvent.Failed -> "error"
    }

private fun AdaptationErrorCode.toHttpStatusCode(): HttpStatusCode =
    when (this) {
        AdaptationErrorCode.INVALID_REQUEST -> HttpStatusCode.BadRequest
        AdaptationErrorCode.MISSING_API_KEY -> HttpStatusCode.ServiceUnavailable
        AdaptationErrorCode.UPSTREAM_TIMEOUT -> HttpStatusCode.GatewayTimeout
        AdaptationErrorCode.VALIDATION_EXHAUSTED -> HttpStatusCode.UnprocessableEntity
        AdaptationErrorCode.UPSTREAM_UNAVAILABLE -> HttpStatusCode.ServiceUnavailable
    }
