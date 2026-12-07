package com.adaptivetraining.di

import com.adaptivetraining.domain.ai.ServerEndpointConfig
import com.russhwolf.settings.NSUserDefaultsSettings
import com.russhwolf.settings.Settings
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.darwin.Darwin
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.dsl.onClose
import platform.Foundation.NSBundle
import platform.Foundation.NSUserDefaults

private const val INFO_PLIST_SERVER_URL_KEY = "ServerBaseUrl"
private const val DEFAULT_IOS_SERVER_URL = "http://localhost:8080"

actual fun platformModule(): Module =
    module {
        single<Settings> {
            NSUserDefaultsSettings(NSUserDefaults.standardUserDefaults)
        }

        single<HttpClientEngine> {
            Darwin.create()
        } onClose { engine ->
            engine?.close()
        }

        single<ServerEndpointConfig> {
            ServerEndpointConfig(baseUrl = resolveIosServerBaseUrl())
        }
    }

private fun resolveIosServerBaseUrl(): String {
    val configured =
        (NSBundle.mainBundle.objectForInfoDictionaryKey(INFO_PLIST_SERVER_URL_KEY) as? String)
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.contains("$(") }
    return configured ?: DEFAULT_IOS_SERVER_URL
}
