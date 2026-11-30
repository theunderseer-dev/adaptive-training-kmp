package com.adaptivetraining.data.repository

import com.adaptivetraining.data.catalog.CatalogDataSource
import com.adaptivetraining.domain.fixture.DefaultWeeklyPlanFixture
import com.adaptivetraining.domain.model.CheckInEntry
import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.domain.model.WeeklyPlan
import com.adaptivetraining.domain.repository.WorkoutRepository
import com.adaptivetraining.util.DispatcherProvider
import com.russhwolf.settings.Settings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

class SettingsWorkoutRepository(
    private val settings: Settings,
    private val catalogDataSource: CatalogDataSource,
    private val dispatchers: DispatcherProvider,
    private val json: Json = DefaultRepositoryJson,
) : WorkoutRepository {
    private val catalogMutex = Mutex()
    private val planMutex = Mutex()
    private val checkInMutex = Mutex()

    private var cachedCatalog: List<Exercise>? = null
    private val activePlanState = MutableStateFlow<WeeklyPlan?>(null)

    override fun observeActivePlan(): Flow<WeeklyPlan> =
        flow {
            getActivePlan()
            emitAll(activePlanState.filterNotNull())
        }.distinctUntilChanged()

    override suspend fun getExerciseCatalog(): List<Exercise> {
        cachedCatalog?.let { return it }
        return catalogMutex.withLock {
            cachedCatalog?.let { return@withLock it }
            val rawJson = catalogDataSource.loadRawCatalogJson()
            val parsed =
                withContext(dispatchers.default) {
                    json.decodeFromString(ListSerializer(Exercise.serializer()), rawJson)
                }
            cachedCatalog = parsed
            parsed
        }
    }

    override suspend fun findSafeAlternatives(
        excludedContraindications: Set<String>,
        targetPattern: String?,
    ): List<Exercise> {
        val catalog = getExerciseCatalog()
        return withContext(dispatchers.default) {
            val normalizedExcluded =
                excludedContraindications
                    .map { it.trim().lowercase() }
                    .filter(String::isNotEmpty)
                    .toSet()
            val normalizedPattern = targetPattern?.trim()?.lowercase()?.takeIf(String::isNotEmpty)

            catalog.filter { exercise ->
                val matchesPattern =
                    normalizedPattern == null ||
                        exercise.movementPattern.trim().lowercase() == normalizedPattern
                val isSafe =
                    exercise.contraindications.none { tag ->
                        tag.trim().lowercase() in normalizedExcluded
                    }
                matchesPattern && isSafe
            }
        }
    }

    override suspend fun getActivePlan(): WeeklyPlan {
        activePlanState.value?.let { return it }
        return planMutex.withLock {
            activePlanState.value?.let { return@withLock it }
            val rawPlan =
                withContext(dispatchers.io) {
                    settings.getStringOrNull(KEY_ACTIVE_WEEKLY_PLAN)
                }
            val loadedPlan =
                if (rawPlan.isNullOrBlank()) {
                    DefaultWeeklyPlanFixture.create()
                } else {
                    withContext(dispatchers.default) {
                        json.decodeFromString(WeeklyPlan.serializer(), rawPlan)
                    }
                }
            activePlanState.update { loadedPlan }
            loadedPlan
        }
    }

    override suspend fun saveActivePlan(plan: WeeklyPlan) {
        planMutex.withLock {
            val encoded =
                withContext(dispatchers.default) {
                    json.encodeToString(WeeklyPlan.serializer(), plan)
                }
            withContext(dispatchers.io) {
                settings.putString(KEY_ACTIVE_WEEKLY_PLAN, encoded)
            }
            activePlanState.update { plan }
        }
    }

    override suspend fun resetToDefaultPlan(): WeeklyPlan {
        val defaultPlan = DefaultWeeklyPlanFixture.create()
        planMutex.withLock {
            withContext(dispatchers.io) {
                settings.remove(KEY_ACTIVE_WEEKLY_PLAN)
            }
            activePlanState.update { defaultPlan }
        }
        return defaultPlan
    }

    override suspend fun getCheckInHistory(): List<CheckInEntry> =
        checkInMutex.withLock {
            readCheckInsLocked()
        }

    override suspend fun recordCheckIn(entry: CheckInEntry) {
        checkInMutex.withLock {
            val updated = readCheckInsLocked() + entry
            val encoded =
                withContext(dispatchers.default) {
                    json.encodeToString(ListSerializer(CheckInEntry.serializer()), updated)
                }
            withContext(dispatchers.io) {
                settings.putString(KEY_CHECK_IN_HISTORY, encoded)
            }
        }
    }

    private suspend fun readCheckInsLocked(): List<CheckInEntry> {
        val rawHistory =
            withContext(dispatchers.io) {
                settings.getStringOrNull(KEY_CHECK_IN_HISTORY)
            }
        if (rawHistory.isNullOrBlank()) {
            return emptyList()
        }
        return withContext(dispatchers.default) {
            json.decodeFromString(ListSerializer(CheckInEntry.serializer()), rawHistory)
        }
    }

    companion object {
        const val KEY_ACTIVE_WEEKLY_PLAN = "active_weekly_plan_v1"
        const val KEY_CHECK_IN_HISTORY = "check_in_history_v1"

        val DefaultRepositoryJson: Json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
    }
}
