package com.adaptivetraining.di

import com.adaptivetraining.domain.ai.LocalAssessmentEngine
import com.adaptivetraining.domain.ai.RuleBasedLocalAssessmentEngine
import com.adaptivetraining.domain.ai.ServerEndpointConfig
import com.adaptivetraining.domain.model.LocalAssessmentResult
import com.adaptivetraining.domain.model.ReadinessLevel
import com.adaptivetraining.presentation.checkin.CheckInIntent
import com.adaptivetraining.presentation.checkin.CheckInViewModel
import com.adaptivetraining.testutil.TestDispatcherProvider
import com.russhwolf.settings.MapSettings
import com.russhwolf.settings.Settings
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.io.IOException
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class KoinCustomEngineInjectionTest {
    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun injectedEdgeAssessmentEngineDrivesOfflineCheckInWithZeroNetworkCalls() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            val airplaneModeEngine =
                MockEngine {
                    throw IOException("Airplane Mode active: network unreachable")
                }
            val injectedSwiftStyleEngine =
                object : LocalAssessmentEngine {
                    override suspend fun assess(
                        painScore: Int,
                        fatigueScore: Int,
                        note: String,
                    ): LocalAssessmentResult =
                        LocalAssessmentResult(
                            readinessLevel = ReadinessLevel.LOW,
                            shortAdvice = "On-device NPU ($painScore/$fatigueScore): rest tendon — $note",
                            recommendCloudAdaptation = true,
                        )
                }

            val koinApp =
                koinApplication {
                    modules(
                        testPlatformBindings(airplaneModeEngine),
                        sharedCoreModule(
                            localAssessmentEngineOverride = injectedSwiftStyleEngine,
                            overrides =
                                SharedModuleOverrides(
                                    dispatcherProvider = TestDispatcherProvider(testDispatcher),
                                ),
                        ),
                    )
                }
            val checkInViewModel = koinApp.koin.get<CheckInViewModel>()

            checkInViewModel.onIntent(CheckInIntent.UpdatePainScore(6))
            checkInViewModel.onIntent(CheckInIntent.UpdateFatigueScore(5))
            checkInViewModel.onIntent(CheckInIntent.UpdateNote("Right shoulder pinch"))
            checkInViewModel.onIntent(CheckInIntent.SubmitCheckIn)

            val state = checkInViewModel.uiState.value
            val result = assertNotNull(state.latestAssessment)
            assertEquals(ReadinessLevel.LOW, result.readinessLevel)
            assertTrue(result.shortAdvice.contains("Right shoulder pinch"))
            assertTrue(result.recommendCloudAdaptation)
            assertNotNull(state.suggestedAdaptationPrompt)
            assertEquals(1, state.recentHistory.size)
            koinApp.close()
        }

    @Test
    fun defaultSharedModuleFallsBackToRuleBasedAssessmentEngineOnAndroidAndJvm() {
        val offlineEngine = MockEngine { throw IOException("Unused") }
        val koinApp =
            koinApplication {
                modules(
                    testPlatformBindings(offlineEngine),
                    sharedCoreModule(),
                )
            }

        val resolvedEngine = koinApp.koin.get<LocalAssessmentEngine>()
        assertIs<RuleBasedLocalAssessmentEngine>(resolvedEngine)
        koinApp.close()
    }

    private fun testPlatformBindings(httpEngine: HttpClientEngine) =
        module {
            single<Settings> { MapSettings() }
            single<HttpClientEngine> { httpEngine }
            single<ServerEndpointConfig> { ServerEndpointConfig("http://localhost:8080") }
        }
}
