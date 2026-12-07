package com.adaptivetraining.di

import com.adaptivetraining.domain.ai.ServerEndpointConfig
import com.russhwolf.settings.PreferencesSettings
import com.russhwolf.settings.Settings
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.dsl.onClose
import java.util.prefs.Preferences

private const val PREFERENCES_NODE = "com/adaptivetraining/kmp"
private const val DEFAULT_JVM_SERVER_URL = "http://localhost:8080"

actual fun platformModule(): Module =
    module {
        single<Settings> {
            PreferencesSettings(Preferences.userRoot().node(PREFERENCES_NODE))
        }

        single<HttpClientEngine> {
            CIO.create()
        } onClose { engine ->
            engine?.close()
        }

        single<ServerEndpointConfig> {
            ServerEndpointConfig(baseUrl = DEFAULT_JVM_SERVER_URL)
        }
    }
