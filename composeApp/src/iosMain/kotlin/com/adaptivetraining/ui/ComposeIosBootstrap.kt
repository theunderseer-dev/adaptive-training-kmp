package com.adaptivetraining.ui

import androidx.compose.ui.window.ComposeUIViewController
import com.adaptivetraining.di.KoinBootstrap
import com.adaptivetraining.domain.ai.LocalAssessmentEngine
import com.adaptivetraining.ui.resources.ComposeCatalogDataSource
import com.adaptivetraining.util.DefaultDispatcherProvider
import platform.UIKit.UIViewController

object ComposeIosBootstrap {
    fun makeViewController(): UIViewController = ComposeUIViewController { App() }

    fun start(localAssessmentEngine: LocalAssessmentEngine) {
        KoinBootstrap.initializeIfNeeded(
            localAssessmentEngine = localAssessmentEngine,
            catalogDataSource = ComposeCatalogDataSource(DefaultDispatcherProvider()),
        )
    }

    fun startWithDefaultEngine() {
        KoinBootstrap.initializeIfNeeded(
            localAssessmentEngine = null,
            catalogDataSource = ComposeCatalogDataSource(DefaultDispatcherProvider()),
        )
    }
}
