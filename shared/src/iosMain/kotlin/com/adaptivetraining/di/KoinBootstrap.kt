package com.adaptivetraining.di

import com.adaptivetraining.data.catalog.CatalogDataSource
import com.adaptivetraining.domain.ai.LocalAssessmentEngine
import com.adaptivetraining.util.DispatcherProvider
import org.koin.core.context.startKoin
import org.koin.mp.KoinPlatformTools

object KoinBootstrap {
    fun start(localAssessmentEngine: LocalAssessmentEngine) {
        initializeIfNeeded(
            localAssessmentEngine = localAssessmentEngine,
            catalogDataSource = null,
        )
    }

    fun startWithDefaultEngine() {
        initializeIfNeeded(
            localAssessmentEngine = null,
            catalogDataSource = null,
        )
    }

    fun initializeIfNeeded(
        localAssessmentEngine: LocalAssessmentEngine? = null,
        catalogDataSource: CatalogDataSource? = null,
        catalogDataSourceFactory: ((DispatcherProvider) -> CatalogDataSource)? = null,
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) {
            return
        }
        startKoin {
            modules(
                platformModule(),
                sharedCoreModule(
                    overrides =
                        SharedModuleOverrides(
                            catalogDataSource = catalogDataSource,
                            catalogDataSourceFactory = catalogDataSourceFactory,
                            localAssessmentEngine = localAssessmentEngine,
                        ),
                ),
            )
        }
    }
}
