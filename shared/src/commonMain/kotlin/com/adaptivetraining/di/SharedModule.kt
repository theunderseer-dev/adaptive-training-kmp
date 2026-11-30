package com.adaptivetraining.di

import com.adaptivetraining.data.catalog.BundledCatalogDataSource
import com.adaptivetraining.data.catalog.CatalogDataSource
import com.adaptivetraining.data.repository.SettingsWorkoutRepository
import com.adaptivetraining.domain.ai.LocalAssessmentEngine
import com.adaptivetraining.domain.ai.RuleBasedLocalAssessmentEngine
import com.adaptivetraining.domain.repository.WorkoutRepository
import com.adaptivetraining.domain.validation.PlanValidator
import com.adaptivetraining.util.DefaultDispatcherProvider
import com.adaptivetraining.util.DispatcherProvider
import kotlinx.serialization.json.Json
import org.koin.core.module.Module
import org.koin.dsl.module

expect fun platformModule(): Module

fun sharedCoreModule(
    catalogDataSourceOverride: CatalogDataSource? = null,
    localAssessmentEngineOverride: LocalAssessmentEngine? = null,
): Module =
    module {
        single<DispatcherProvider> { DefaultDispatcherProvider() }

        single<Json> {
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
        }

        single<CatalogDataSource> {
            catalogDataSourceOverride ?: BundledCatalogDataSource(dispatchers = get())
        }

        single<PlanValidator> {
            PlanValidator(dispatchers = get())
        }

        single<WorkoutRepository> {
            SettingsWorkoutRepository(
                settings = get(),
                catalogDataSource = get(),
                dispatchers = get(),
                json = get(),
            )
        }

        single<LocalAssessmentEngine> {
            localAssessmentEngineOverride ?: RuleBasedLocalAssessmentEngine(dispatchers = get())
        }
    }
