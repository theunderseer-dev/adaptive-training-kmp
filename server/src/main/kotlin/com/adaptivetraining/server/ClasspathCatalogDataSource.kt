package com.adaptivetraining.server

import com.adaptivetraining.data.catalog.CatalogDataSource
import com.adaptivetraining.util.DispatcherProvider
import kotlinx.coroutines.withContext

class ClasspathCatalogDataSource(
    private val dispatchers: DispatcherProvider,
    private val resourceName: String = DEFAULT_RESOURCE_NAME,
) : CatalogDataSource {
    override suspend fun loadRawCatalogJson(): String =
        withContext(dispatchers.io) {
            val stream =
                checkNotNull(
                    ClasspathCatalogDataSource::class.java.classLoader.getResourceAsStream(resourceName),
                ) {
                    "Missing '$resourceName' on server classpath."
                }
            stream.bufferedReader(Charsets.UTF_8).use { reader -> reader.readText() }
        }

    companion object {
        const val DEFAULT_RESOURCE_NAME = "exercise_catalog.json"
    }
}
