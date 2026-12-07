package com.adaptivetraining.data.remote

import app.cash.turbine.test
import com.adaptivetraining.domain.ai.ServerEndpointConfig
import com.adaptivetraining.domain.fixture.DefaultWeeklyPlanFixture
import com.adaptivetraining.domain.model.AdaptationErrorCode
import com.adaptivetraining.domain.model.AdaptationErrorPayload
import com.adaptivetraining.domain.model.AdaptationStreamEvent
import com.adaptivetraining.domain.model.AiTelemetryRecord
import com.adaptivetraining.domain.model.PlanAdaptationDiff
import com.adaptivetraining.domain.model.PlanAdaptationRequest
import com.adaptivetraining.testutil.TestDispatcherProvider
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class KtorCloudAdaptationServiceTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    @Test
    fun streamAdaptationParsesIncrementalSseFramesIntoDomainEvents() =
        runTest {
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val statusEvent = AdaptationStreamEvent.Status("tool_call", "Filtering exercises...")
            val chunkEvent = AdaptationStreamEvent.RationaleChunk("Replacing elbow-loaded presses...")
            val completedEvent =
                AdaptationStreamEvent.Completed(
                    diff =
                        PlanAdaptationDiff(
                            summary = "Elbow-safe update.",
                            detectedConstraints = listOf("elbow_pain"),
                            substitutions = emptyList(),
                            updatedPlan = DefaultWeeklyPlanFixture.create(),
                        ),
                    telemetry = AiTelemetryRecord("req_1", 150L, 900L, 420, 180, 0.0006, 0),
                )
            val ssePayload =
                buildString {
                    appendLine("event: status")
                    appendLine("data: ${json.encodeToString(AdaptationStreamEvent.serializer(), statusEvent)}")
                    appendLine()
                    appendLine("event: rationale_chunk")
                    appendLine("data: ${json.encodeToString(AdaptationStreamEvent.serializer(), chunkEvent)}")
                    appendLine()
                    appendLine("event: completed")
                    appendLine("data: ${json.encodeToString(AdaptationStreamEvent.serializer(), completedEvent)}")
                    appendLine()
                }

            val mockEngine =
                MockEngine {
                    respond(
                        content = ssePayload,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString()),
                    )
                }
            val service =
                KtorCloudAdaptationService(
                    httpClient = createAdaptationHttpClient(mockEngine, json),
                    endpointConfig = ServerEndpointConfig("http://localhost:8080/"),
                    dispatchers = dispatchers,
                    json = json,
                )

            service.streamAdaptation(PlanAdaptationRequest("right elbow pain")).test {
                assertEquals(statusEvent, awaitItem())
                assertEquals(chunkEvent, awaitItem())
                assertEquals(completedEvent, awaitItem())
                awaitComplete()
            }
        }

    @Test
    fun streamAdaptationMapsHttpErrorAndIoFailuresToTypedFailedEvents() =
        runTest {
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val expectedError =
                AdaptationErrorPayload(
                    code = AdaptationErrorCode.MISSING_API_KEY,
                    message = "GEMINI_API_KEY is missing.",
                    retryable = false,
                )
            val errorEngine =
                MockEngine {
                    respond(
                        content = json.encodeToString(AdaptationErrorPayload.serializer(), expectedError),
                        status = HttpStatusCode.ServiceUnavailable,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            val errorService =
                KtorCloudAdaptationService(
                    httpClient = createAdaptationHttpClient(errorEngine, json),
                    endpointConfig = ServerEndpointConfig("http://localhost:8080"),
                    dispatchers = dispatchers,
                    json = json,
                )

            errorService.streamAdaptation(PlanAdaptationRequest("wrist pain")).test {
                val failed = assertIs<AdaptationStreamEvent.Failed>(awaitItem())
                assertEquals(expectedError, failed.error)
                awaitComplete()
            }

            val offlineEngine = MockEngine { throw IOException("Connection refused") }
            val offlineService =
                KtorCloudAdaptationService(
                    httpClient = createAdaptationHttpClient(offlineEngine, json),
                    endpointConfig = ServerEndpointConfig("http://192.168.1.10:8080"),
                    dispatchers = dispatchers,
                    json = json,
                )

            offlineService.streamAdaptation(PlanAdaptationRequest("knee pain")).test {
                val failed = assertIs<AdaptationStreamEvent.Failed>(awaitItem())
                assertEquals(AdaptationErrorCode.UPSTREAM_UNAVAILABLE, failed.error.code)
                assertTrue(failed.error.retryable)
                assertTrue(!failed.error.message.contains("192.168.1.10"))
                assertTrue(!failed.error.message.contains("Connection refused"))
                awaitComplete()
            }
        }

    @Test
    fun streamAdaptationHandlesHtmlProxyErrorsWithoutCrashing() =
        runTest {
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val htmlProxyEngine =
                MockEngine {
                    respond(
                        content = "<html><body>502 Bad Gateway</body></html>",
                        status = HttpStatusCode.BadGateway,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Text.Html.toString()),
                    )
                }
            val htmlProxyService =
                KtorCloudAdaptationService(
                    httpClient = createAdaptationHttpClient(htmlProxyEngine, json),
                    endpointConfig = ServerEndpointConfig("http://10.0.2.2:8080"),
                    dispatchers = dispatchers,
                    json = json,
                )

            htmlProxyService.streamAdaptation(PlanAdaptationRequest("wrist pain")).test {
                val failed = assertIs<AdaptationStreamEvent.Failed>(awaitItem())
                assertEquals(AdaptationErrorCode.UPSTREAM_UNAVAILABLE, failed.error.code)
                assertTrue(failed.error.message.contains("HTTP 502"))
                awaitComplete()
            }
        }

    @Test
    fun streamAdaptationSupportsMultilineSseDataAndCompletesImmediatelyAfterTerminalEvent() =
        runTest {
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val completedEvent =
                AdaptationStreamEvent.Completed(
                    diff =
                        PlanAdaptationDiff(
                            summary = "Multiline SSE update.",
                            detectedConstraints = listOf("elbow_pain"),
                            substitutions = emptyList(),
                            updatedPlan = DefaultWeeklyPlanFixture.create(),
                        ),
                    telemetry = AiTelemetryRecord("req_multi", 120L, 600L, 300, 100, 0.0004, 0),
                )
            val encodedCompleted = json.encodeToString(AdaptationStreamEvent.serializer(), completedEvent)
            val splitIndex = encodedCompleted.length / 2
            val openChannel = ByteChannel(autoFlush = true)
            openChannel.writeStringUtf8(
                "event: completed\n" +
                    "data: ${encodedCompleted.substring(0, splitIndex)}\n" +
                    "data: ${encodedCompleted.substring(splitIndex)}\n\n",
            )

            val keepAliveEngine =
                MockEngine {
                    respond(
                        content = openChannel,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString()),
                    )
                }
            val service =
                KtorCloudAdaptationService(
                    httpClient = createAdaptationHttpClient(keepAliveEngine, json),
                    endpointConfig = ServerEndpointConfig("http://localhost:8080"),
                    dispatchers = dispatchers,
                    json = json,
                )

            service.streamAdaptation(PlanAdaptationRequest("elbow pain")).test {
                assertEquals(completedEvent, awaitItem())
                awaitComplete()
            }
            openChannel.close()
        }

    @Test
    fun streamAdaptationRejectsOversizedSingleSseLineWithoutUnboundedBuffering() =
        runTest {
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val oversizedLine = "data: ${"a".repeat(600_000)}\n\n"
            val engine =
                MockEngine {
                    respond(
                        content = oversizedLine,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString()),
                    )
                }
            val service =
                KtorCloudAdaptationService(
                    httpClient = createAdaptationHttpClient(engine, json),
                    endpointConfig = ServerEndpointConfig("http://localhost:8080"),
                    dispatchers = dispatchers,
                    json = json,
                )

            service.streamAdaptation(PlanAdaptationRequest("elbow pain")).test {
                val failed = assertIs<AdaptationStreamEvent.Failed>(awaitItem())
                assertEquals(AdaptationErrorCode.UPSTREAM_UNAVAILABLE, failed.error.code)
                awaitComplete()
            }
        }

    @Test
    fun streamAdaptationCapsOversizedErrorResponseBody() =
        runTest {
            val dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))
            val hugeHtmlError = "<html>${"x".repeat(32_768)}</html>"
            val engine =
                MockEngine {
                    respond(
                        content = hugeHtmlError,
                        status = HttpStatusCode.BadGateway,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Text.Html.toString()),
                    )
                }
            val service =
                KtorCloudAdaptationService(
                    httpClient = createAdaptationHttpClient(engine, json),
                    endpointConfig = ServerEndpointConfig("http://localhost:8080"),
                    dispatchers = dispatchers,
                    json = json,
                )

            service.streamAdaptation(PlanAdaptationRequest("wrist pain")).test {
                val failed = assertIs<AdaptationStreamEvent.Failed>(awaitItem())
                assertEquals(AdaptationErrorCode.UPSTREAM_UNAVAILABLE, failed.error.code)
                assertTrue(failed.error.message.contains("HTTP 502"))
                awaitComplete()
            }
        }
}
