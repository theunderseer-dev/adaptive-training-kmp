package com.adaptivetraining.data.remote

import com.adaptivetraining.domain.ai.CloudAdaptationService
import com.adaptivetraining.domain.ai.ServerEndpointConfig
import com.adaptivetraining.domain.model.AdaptationErrorCode
import com.adaptivetraining.domain.model.AdaptationErrorPayload
import com.adaptivetraining.domain.model.AdaptationStreamEvent
import com.adaptivetraining.domain.model.PlanAdaptationRequest
import com.adaptivetraining.util.DispatcherProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

fun createAdaptationHttpClient(
    engine: HttpClientEngine,
    jsonCodec: Json,
): HttpClient =
    HttpClient(engine) {
        install(ContentNegotiation) {
            json(jsonCodec)
        }
        install(HttpTimeout) {
            connectTimeoutMillis = CONNECT_TIMEOUT_MS
            requestTimeoutMillis = STREAM_REQUEST_TIMEOUT_MS
            socketTimeoutMillis = STREAM_SOCKET_TIMEOUT_MS
        }
    }

private const val CONNECT_TIMEOUT_MS = 10_000L
private const val STREAM_REQUEST_TIMEOUT_MS = 95_000L
private const val STREAM_SOCKET_TIMEOUT_MS = 45_000L

class KtorCloudAdaptationService(
    private val httpClient: HttpClient,
    private val endpointConfig: ServerEndpointConfig,
    private val dispatchers: DispatcherProvider,
    private val json: Json,
) : CloudAdaptationService {
    override fun streamAdaptation(request: PlanAdaptationRequest): Flow<AdaptationStreamEvent> =
        channelFlow {
            val baseUrl = endpointConfig.baseUrl.trim().trimEnd('/')
            try {
                executeSseStream(baseUrl = baseUrl, request = request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: HttpRequestTimeoutException) {
                send(
                    AdaptationStreamEvent.Failed(
                        AdaptationErrorPayload(
                            code = AdaptationErrorCode.UPSTREAM_TIMEOUT,
                            message = "Cloud adaptation request timed out. Please try again.",
                            retryable = true,
                        ),
                    ),
                )
            } catch (ioError: IOException) {
                send(networkFailureEvent(baseUrl = baseUrl, cause = ioError))
            } catch (serializationError: SerializationException) {
                send(protocolFailureEvent(serializationError))
            } catch (argumentError: IllegalArgumentException) {
                send(networkFailureEvent(baseUrl = baseUrl, cause = argumentError))
            } catch (stateError: IllegalStateException) {
                send(networkFailureEvent(baseUrl = baseUrl, cause = stateError))
            }
        }.flowOn(dispatchers.io)

    private suspend fun ProducerScope<AdaptationStreamEvent>.executeSseStream(
        baseUrl: String,
        request: PlanAdaptationRequest,
    ) {
        val encodedBody =
            withContext(dispatchers.default) {
                json.encodeToString(PlanAdaptationRequest.serializer(), request)
            }

        httpClient
            .preparePost("$baseUrl$STREAM_PATH") {
                contentType(ContentType.Application.Json)
                accept(ContentType.Text.EventStream)
                setBody(encodedBody)
            }.execute { response ->
                if (!response.status.isSuccess()) {
                    send(decodeErrorResponse(response))
                    return@execute
                }
                readSseFrames(response.bodyAsChannel())
            }
    }

    private suspend fun ProducerScope<AdaptationStreamEvent>.readSseFrames(channel: ByteReadChannel) {
        while (!channel.isClosedForRead) {
            val line = channel.readLine() ?: break
            if (line.startsWith(SSE_DATA_PREFIX)) {
                val rawPayload = line.removePrefix(SSE_DATA_PREFIX).trim()
                if (rawPayload.isNotEmpty()) {
                    val event =
                        withContext(dispatchers.default) {
                            json.decodeFromString(AdaptationStreamEvent.serializer(), rawPayload)
                        }
                    send(event)
                }
            }
        }
    }

    private suspend fun decodeErrorResponse(response: HttpResponse): AdaptationStreamEvent.Failed {
        val rawBody = response.bodyAsText()
        val parsedPayload =
            withContext(dispatchers.default) {
                runCatchingPayload(rawBody)
            }
        return AdaptationStreamEvent.Failed(
            error =
                parsedPayload
                    ?: AdaptationErrorPayload(
                        code = AdaptationErrorCode.UPSTREAM_UNAVAILABLE,
                        message = "Adaptation server returned HTTP ${response.status.value}.",
                        retryable = true,
                    ),
        )
    }

    private fun runCatchingPayload(rawBody: String): AdaptationErrorPayload? {
        if (rawBody.isBlank()) {
            return null
        }
        return try {
            json.decodeFromString(AdaptationErrorPayload.serializer(), rawBody)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun networkFailureEvent(
        baseUrl: String,
        cause: Throwable,
    ): AdaptationStreamEvent.Failed =
        AdaptationStreamEvent.Failed(
            AdaptationErrorPayload(
                code = AdaptationErrorCode.UPSTREAM_UNAVAILABLE,
                message =
                    "Cannot reach adaptation proxy ($baseUrl). Check Wi-Fi or server status: " +
                        (cause.message ?: cause::class.simpleName.orEmpty()),
                retryable = true,
            ),
        )

    private fun protocolFailureEvent(cause: SerializationException): AdaptationStreamEvent.Failed =
        AdaptationStreamEvent.Failed(
            AdaptationErrorPayload(
                code = AdaptationErrorCode.UPSTREAM_UNAVAILABLE,
                message = "Received malformed stream payload: ${cause.message.orEmpty()}",
                retryable = true,
            ),
        )

    companion object {
        const val STREAM_PATH = "/api/adapt/stream"
        private const val SSE_DATA_PREFIX = "data:"
    }
}
