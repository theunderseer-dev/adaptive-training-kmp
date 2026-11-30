package com.adaptivetraining.server

import com.adaptivetraining.domain.fixture.DefaultWeeklyPlanFixture
import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.domain.validation.PlanValidationResult
import com.adaptivetraining.domain.validation.PlanValidator
import com.adaptivetraining.util.DefaultDispatcherProvider
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ServerHealthTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `health endpoint responds ok with single-source catalog count`() =
        testApplication {
            application {
                configureServerModule()
            }

            val response = client.get("/health")
            assertEquals(HttpStatusCode.OK, response.status)

            val payload = json.decodeFromString(ServerHealthResponse.serializer(), response.bodyAsText())
            assertEquals("ok", payload.status)
            assertEquals(EXPECTED_CATALOG_SIZE, payload.catalogExerciseCount)
        }

    @Test
    fun `server classpath catalog validates shared default weekly plan fixture`() =
        runTest {
            val dispatchers = DefaultDispatcherProvider()
            val rawJson = ClasspathCatalogDataSource(dispatchers).loadRawCatalogJson()
            val catalog = json.decodeFromString(ListSerializer(Exercise.serializer()), rawJson)
            val validator = PlanValidator(dispatchers)

            val result =
                validator.validatePlan(
                    plan = DefaultWeeklyPlanFixture.create(),
                    catalog = catalog,
                )

            assertIs<PlanValidationResult.Valid>(result)
        }

    private companion object {
        const val EXPECTED_CATALOG_SIZE = 36
    }
}
