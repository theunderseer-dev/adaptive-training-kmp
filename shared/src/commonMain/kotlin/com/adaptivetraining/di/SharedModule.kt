package com.adaptivetraining.di

import com.adaptivetraining.data.catalog.BundledCatalogDataSource
import com.adaptivetraining.data.catalog.CatalogDataSource
import com.adaptivetraining.data.remote.KtorCloudAdaptationService
import com.adaptivetraining.data.remote.createAdaptationHttpClient
import com.adaptivetraining.data.repository.SettingsWorkoutRepository
import com.adaptivetraining.domain.ai.CloudAdaptationService
import com.adaptivetraining.domain.ai.LocalAssessmentEngine
import com.adaptivetraining.domain.ai.RuleBasedLocalAssessmentEngine
import com.adaptivetraining.domain.ai.ServerEndpointConfig
import com.adaptivetraining.domain.repository.WorkoutRepository
import com.adaptivetraining.domain.validation.PlanValidator
import com.adaptivetraining.presentation.adapt.AdaptPlanViewModel
import com.adaptivetraining.presentation.checkin.CheckInViewModel
import com.adaptivetraining.presentation.weeklyplan.WeeklyPlanViewModel
import com.adaptivetraining.util.DefaultDispatcherProvider
import com.adaptivetraining.util.DispatcherProvider
import com.adaptivetraining.util.EntryIdGenerator
import com.adaptivetraining.util.RandomEntryIdGenerator
import com.adaptivetraining.util.SystemTimeProvider
import com.adaptivetraining.util.TimeProvider
import io.ktor.client.HttpClient
import kotlinx.serialization.json.Json
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.koin.dsl.onClose

expect fun platformModule(): Module

data class SharedModuleOverrides(
    val catalogDataSource: CatalogDataSource? = null,
    val catalogDataSourceFactory: ((DispatcherProvider) -> CatalogDataSource)? = null,
    val localAssessmentEngine: LocalAssessmentEngine? = null,
    val cloudAdaptationService: CloudAdaptationService? = null,
    val serverBaseUrl: String? = null,
    val dispatcherProvider: DispatcherProvider? = null,
)

fun sharedCoreModule(
    catalogDataSourceOverride: CatalogDataSource? = null,
    localAssessmentEngineOverride: LocalAssessmentEngine? = null,
    overrides: SharedModuleOverrides = SharedModuleOverrides(),
): Module =
    module {
        registerCoreAndDataBindings(
            catalogDataSourceOverride = catalogDataSourceOverride,
            localAssessmentEngineOverride = localAssessmentEngineOverride,
            overrides = overrides,
        )
        registerPresentationBindings()
    }

private fun Module.registerCoreAndDataBindings(
    catalogDataSourceOverride: CatalogDataSource?,
    localAssessmentEngineOverride: LocalAssessmentEngine?,
    overrides: SharedModuleOverrides,
) {
    single<DispatcherProvider> { overrides.dispatcherProvider ?: DefaultDispatcherProvider() }
    single<TimeProvider> { SystemTimeProvider() }
    single<EntryIdGenerator> { RandomEntryIdGenerator() }
    single<Json> {
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
    single<CatalogDataSource> {
        overrides.catalogDataSourceFactory?.invoke(get())
            ?: overrides.catalogDataSource
            ?: catalogDataSourceOverride
            ?: BundledCatalogDataSource(dispatchers = get())
    }
    single<PlanValidator> { PlanValidator(dispatchers = get()) }
    single<WorkoutRepository> {
        SettingsWorkoutRepository(
            settings = get(),
            catalogDataSource = get(),
            dispatchers = get(),
            json = get(),
        )
    }
    single<LocalAssessmentEngine> {
        overrides.localAssessmentEngine
            ?: localAssessmentEngineOverride
            ?: RuleBasedLocalAssessmentEngine(dispatchers = get())
    }
    single<HttpClient> { createAdaptationHttpClient(engine = get(), jsonCodec = get()) } onClose { client ->
        client?.close()
    }
    single<CloudAdaptationService> {
        overrides.cloudAdaptationService
            ?: KtorCloudAdaptationService(
                httpClient = get(),
                endpointConfig = overrides.serverBaseUrl?.let(::ServerEndpointConfig) ?: get(),
                dispatchers = get(),
                json = get(),
            )
    }
}

private fun Module.registerPresentationBindings() {
    viewModel { WeeklyPlanViewModel(repository = get(), dispatchers = get()) }
    viewModel {
        AdaptPlanViewModel(
            repository = get(),
            cloudAdaptationService = get(),
            planValidator = get(),
            dispatchers = get(),
        )
    }
    viewModel {
        CheckInViewModel(
            repository = get(),
            localAssessmentEngine = get(),
            timeProvider = get(),
            idGenerator = get(),
        )
    }
}
