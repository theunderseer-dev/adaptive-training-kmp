package com.adaptivetraining.ui.resources

import com.adaptivetraining.composeapp.resources.Res
import com.adaptivetraining.data.catalog.CatalogDataSource
import com.adaptivetraining.util.DispatcherProvider
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.ExperimentalResourceApi

class ComposeCatalogDataSource(
    private val dispatchers: DispatcherProvider,
) : CatalogDataSource {
    @OptIn(ExperimentalResourceApi::class)
    override suspend fun loadRawCatalogJson(): String =
        withContext(dispatchers.io) {
            Res.readBytes(CATALOG_RESOURCE_PATH).decodeToString()
        }

    private companion object {
        const val CATALOG_RESOURCE_PATH = "files/exercise_catalog.json"
    }
}
