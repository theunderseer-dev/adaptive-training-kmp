package com.adaptivetraining.di

import android.content.Context
import com.adaptivetraining.domain.ai.ServerEndpointConfig
import com.russhwolf.settings.Settings
import com.russhwolf.settings.SharedPreferencesSettings
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.dsl.onClose

private const val PREFERENCES_NAME = "adaptive_training_preferences"
private const val DEFAULT_ANDROID_SERVER_URL = "http://10.0.2.2:8080"

actual fun platformModule(): Module =
    module {
        single<Settings> {
            val sharedPreferences =
                androidContext()
                    .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            SharedPreferencesSettings(sharedPreferences)
        }

        single<HttpClientEngine> {
            CIO.create()
        } onClose { engine ->
            engine?.close()
        }

        single<ServerEndpointConfig> {
            ServerEndpointConfig(baseUrl = DEFAULT_ANDROID_SERVER_URL)
        }
    }
