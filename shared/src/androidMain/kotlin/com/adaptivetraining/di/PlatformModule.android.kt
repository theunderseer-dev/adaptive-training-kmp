package com.adaptivetraining.di

import android.content.Context
import com.russhwolf.settings.Settings
import com.russhwolf.settings.SharedPreferencesSettings
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module

private const val PREFERENCES_NAME = "adaptive_training_preferences"

actual fun platformModule(): Module =
    module {
        single<Settings> {
            val sharedPreferences =
                androidContext()
                    .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            SharedPreferencesSettings(sharedPreferences)
        }
    }
