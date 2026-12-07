package com.adaptivetraining.ui

import androidx.compose.ui.uikit.OnFocusBehavior
import androidx.compose.ui.window.ComposeUIViewController
import com.adaptivetraining.di.KoinBootstrap
import com.adaptivetraining.domain.ai.LocalAssessmentEngine
import com.adaptivetraining.ui.resources.ComposeCatalogDataSource
import platform.UIKit.UIViewController

object ComposeIosBootstrap {
    fun makeViewController(): UIViewController =
        ComposeUIViewController(
            configure = {
                onFocusBehavior = OnFocusBehavior.DoNothing
            },
        ) {
            App()
        }

    fun start(localAssessmentEngine: LocalAssessmentEngine) {
        KoinBootstrap.initializeIfNeeded(
            localAssessmentEngine = localAssessmentEngine,
            catalogDataSourceFactory = { dispatchers -> ComposeCatalogDataSource(dispatchers) },
        )
    }

    fun startWithDefaultEngine() {
        KoinBootstrap.initializeIfNeeded(
            localAssessmentEngine = null,
            catalogDataSourceFactory = { dispatchers -> ComposeCatalogDataSource(dispatchers) },
        )
    }
}
