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
                awaitComplete()
            }
        }
}
