package com.adaptivetraining.server

import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.util.DefaultDispatcherProvider
import com.adaptivetraining.util.DispatcherProvider
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private const val DEFAULT_PORT = 8080
private const val PORT_ENV_KEY = "PORT"
private const val GEMINI_API_KEY_ENV = "GEMINI_API_KEY"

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

fun Application.configureServerModule(dispatchers: DispatcherProvider = DefaultDispatcherProvider()) {
    val jsonCodec =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    val catalogSource = ClasspathCatalogDataSource(dispatchers = dispatchers)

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
            val apiKeyPresent = !System.getenv(GEMINI_API_KEY_ENV).isNullOrBlank()
            call.respond(
                ServerHealthResponse(
                    status = "ok",
                    catalogExerciseCount = exercises.size,
                    geminiApiKeyConfigured = apiKeyPresent,
                ),
            )
        }
    }
}
