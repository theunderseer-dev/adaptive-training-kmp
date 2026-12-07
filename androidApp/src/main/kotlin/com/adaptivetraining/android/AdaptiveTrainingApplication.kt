package com.adaptivetraining.android

import android.app.Application
import com.adaptivetraining.di.SharedModuleOverrides
import com.adaptivetraining.di.platformModule
import com.adaptivetraining.di.sharedCoreModule
import com.adaptivetraining.ui.resources.ComposeCatalogDataSource
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.koin.mp.KoinPlatformTools

class AdaptiveTrainingApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        if (KoinPlatformTools.defaultContext().getOrNull() != null) {
            return
        }
        startKoin {
            androidContext(this@AdaptiveTrainingApplication)
            modules(
                platformModule(),
                sharedCoreModule(
                    overrides =
                        SharedModuleOverrides(
                            catalogDataSourceFactory = { dispatchers ->
                                ComposeCatalogDataSource(dispatchers)
                            },
                        ),
                ),
            )
        }
    }
}
