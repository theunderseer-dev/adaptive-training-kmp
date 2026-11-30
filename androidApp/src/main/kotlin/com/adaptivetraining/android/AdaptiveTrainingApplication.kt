package com.adaptivetraining.android

import android.app.Application
import com.adaptivetraining.di.platformModule
import com.adaptivetraining.di.sharedCoreModule
import com.adaptivetraining.ui.resources.ComposeCatalogDataSource
import com.adaptivetraining.util.DefaultDispatcherProvider
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class AdaptiveTrainingApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@AdaptiveTrainingApplication)
            modules(
                platformModule(),
                sharedCoreModule(
                    catalogDataSourceOverride = ComposeCatalogDataSource(DefaultDispatcherProvider()),
                ),
            )
        }
    }
}
