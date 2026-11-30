package com.adaptivetraining.data.catalog

import com.adaptivetraining.util.DispatcherProvider
import kotlinx.coroutines.withContext

fun interface CatalogDataSource {
    suspend fun loadRawCatalogJson(): String
}

class BundledCatalogDataSource(
    private val dispatchers: DispatcherProvider,
) : CatalogDataSource {
    override suspend fun loadRawCatalogJson(): String =
        withContext(dispatchers.io) {
            BundledCatalogResource.EXERCISE_CATALOG_JSON
        }
}
