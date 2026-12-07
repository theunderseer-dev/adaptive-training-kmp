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
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.io.readString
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
                send(networkFailureEvent(ioError))
            } catch (serializationError: SerializationException) {
                send(protocolFailureEvent(serializationError))
            } catch (argumentError: IllegalArgumentException) {
                send(networkFailureEvent(argumentError))
            } catch (stateError: IllegalStateException) {
                send(networkFailureEvent(stateError))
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
        val dataLines = mutableListOf<String>()
        var bufferedChars = 0

        suspend fun flushBufferedEvent(): Boolean {
            val rawPayload = dataLines.joinToString("\n").trim()
            dataLines.clear()
            bufferedChars = 0
            return if (rawPayload.isEmpty()) {
                false
            } else {
                val event =
                    withContext(dispatchers.default) {
                        json.decodeFromString(AdaptationStreamEvent.serializer(), rawPayload)
                    }
                send(event)
                event is AdaptationStreamEvent.Completed || event is AdaptationStreamEvent.Failed
            }
        }

        var done = false
        forEachBoundedSseLine(channel, maxLineBytes = MAX_SSE_EVENT_CHARS) { line ->
            when {
                line.isEmpty() -> {
                    done = flushBufferedEvent()
                    done
                }

                line.startsWith(SSE_DATA_PREFIX) -> {
                    // W3C SSE spec: strip at most one leading single space after "data:".
                    val dataSegment = line.removePrefix(SSE_DATA_PREFIX).removePrefix(" ")
                    bufferedChars += dataSegment.length
                    check(bufferedChars <= MAX_SSE_EVENT_CHARS && dataLines.size < MAX_SSE_EVENT_LINES) {
                        "SSE frame exceeded maximum permitted buffer size."
                    }
                    dataLines += dataSegment
                    false
                }

                else -> false
            }
        }
        if (!done) {
            flushBufferedEvent()
        }
    }

    private suspend fun decodeErrorResponse(response: HttpResponse): AdaptationStreamEvent.Failed {
        val rawBody = response.bodyAsChannel().readBuffer(MAX_ERROR_BODY_BYTES.toLong()).readString()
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

    private fun networkFailureEvent(cause: Throwable): AdaptationStreamEvent.Failed {
        val reasonTag = cause::class.simpleName ?: "NetworkError"
        return AdaptationStreamEvent.Failed(
            AdaptationErrorPayload(
                code = AdaptationErrorCode.UPSTREAM_UNAVAILABLE,
                message =
                    "Unable to reach Cloud AI coach ($reasonTag). " +
                        "Check your Wi-Fi or server connection and try again.",
                retryable = true,
            ),
        )
    }

    private fun protocolFailureEvent(cause: SerializationException): AdaptationStreamEvent.Failed {
        val reasonTag = cause::class.simpleName ?: "SerializationError"
        return AdaptationStreamEvent.Failed(
            AdaptationErrorPayload(
                code = AdaptationErrorCode.UPSTREAM_UNAVAILABLE,
                message = "Received an invalid stream response ($reasonTag) from Cloud AI coach. Please try again.",
                retryable = true,
            ),
        )
    }

    companion object {
        const val STREAM_PATH = "/api/adapt/stream"
        private const val SSE_DATA_PREFIX = "data:"
        private const val MAX_SSE_EVENT_CHARS = 512 * 1024
        private const val MAX_SSE_EVENT_LINES = 256
        private const val MAX_ERROR_BODY_BYTES = 16 * 1024
    }
}

private const val SSE_READ_CHUNK_BYTES = 8 * 1024
private const val SSE_INITIAL_LINE_BUFFER_BYTES = 256
private val NEWLINE_BYTE = '\n'.code.toByte()
private val CARRIAGE_RETURN_BYTE = '\r'.code.toByte()

private suspend fun forEachBoundedSseLine(
    channel: ByteReadChannel,
    maxLineBytes: Int,
    onLine: suspend (String) -> Boolean,
) {
    val chunk = ByteArray(SSE_READ_CHUNK_BYTES)
    var lineBuffer = ByteArray(SSE_INITIAL_LINE_BUFFER_BYTES)
    var lineLength = 0
    var shouldStop = false

    while (!shouldStop && !channel.isClosedForRead) {
        val readCount = channel.readAvailable(chunk, 0, chunk.size)
        if (readCount <= 0) {
            break
        }
        var index = 0
        while (!shouldStop && index < readCount) {
            val byte = chunk[index++]
            if (byte == NEWLINE_BYTE) {
                val line = decodeBoundedLine(lineBuffer, lineLength)
                lineLength = 0
                shouldStop = onLine(line)
            } else {
                lineBuffer = ensureLineCapacity(lineBuffer, lineLength, maxLineBytes)
                lineBuffer[lineLength++] = byte
            }
        }
    }
    if (!shouldStop && lineLength > 0) {
        onLine(decodeBoundedLine(lineBuffer, lineLength))
    }
}

private fun decodeBoundedLine(
    buffer: ByteArray,
    length: Int,
): String {
    val effectiveLength =
        if (length > 0 && buffer[length - 1] == CARRIAGE_RETURN_BYTE) {
            length - 1
        } else {
            length
        }
    return buffer.decodeToString(0, effectiveLength)
}

private fun ensureLineCapacity(
    buffer: ByteArray,
    currentLength: Int,
    maxLineBytes: Int,
): ByteArray {
    check(currentLength < maxLineBytes) {
        "SSE line exceeded maximum permitted byte length."
    }
    if (currentLength < buffer.size) {
        return buffer
    }
    val nextSize = (buffer.size * 2).coerceAtMost(maxLineBytes)
    return buffer.copyOf(nextSize)
}
