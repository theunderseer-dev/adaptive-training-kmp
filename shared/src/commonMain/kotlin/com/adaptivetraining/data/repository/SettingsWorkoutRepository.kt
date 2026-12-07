package com.adaptivetraining.data.repository

import com.adaptivetraining.data.catalog.CatalogDataSource
import com.adaptivetraining.domain.fixture.DefaultWeeklyPlanFixture
import com.adaptivetraining.domain.model.ActiveAdaptationContext
import com.adaptivetraining.domain.model.CheckInEntry
import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.domain.model.PlanAdaptationDiff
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
import kotlin.concurrent.Volatile

class SettingsWorkoutRepository(
    private val settings: Settings,
    private val catalogDataSource: CatalogDataSource,
    private val dispatchers: DispatcherProvider,
    private val json: Json = DefaultRepositoryJson,
) : WorkoutRepository {
    private val catalogMutex = Mutex()
    private val planMutex = Mutex()
    private val checkInMutex = Mutex()

    @Volatile
    private var cachedCatalog: List<Exercise>? = null

    @Volatile
    private var adaptationContextLoaded = false
    private val activePlanState = MutableStateFlow<WeeklyPlan?>(null)
    private val adaptationContextState = MutableStateFlow<ActiveAdaptationContext?>(null)

    override fun observeActivePlan(): Flow<WeeklyPlan> =
        flow {
            getActivePlan()
            emitAll(activePlanState.filterNotNull())
        }.distinctUntilChanged()

    override fun observeAdaptationContext(): Flow<ActiveAdaptationContext?> =
        flow {
            getAdaptationContext()
            emitAll(adaptationContextState)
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

    override suspend fun getAdaptationContext(): ActiveAdaptationContext? {
        if (adaptationContextLoaded) {
            return adaptationContextState.value
        }
        return planMutex.withLock {
            if (adaptationContextLoaded) {
                return@withLock adaptationContextState.value
            }
            val rawContext =
                withContext(dispatchers.io) {
                    settings.getStringOrNull(KEY_ACTIVE_ADAPTATION_CONTEXT)
                }
            val loadedContext =
                if (rawContext.isNullOrBlank()) {
                    null
                } else {
                    withContext(dispatchers.default) {
                        json.decodeFromString(ActiveAdaptationContext.serializer(), rawContext)
                    }
                }
            adaptationContextState.update { loadedContext }
            adaptationContextLoaded = true
            loadedContext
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

    override suspend fun applyAdaptation(diff: PlanAdaptationDiff) {
        val context =
            ActiveAdaptationContext(
                summary = diff.summary,
                detectedConstraints = diff.detectedConstraints,
                substitutionCount = diff.substitutions.size,
            )
        planMutex.withLock {
            val (encodedPlan, encodedContext) =
                withContext(dispatchers.default) {
                    json.encodeToString(WeeklyPlan.serializer(), diff.updatedPlan) to
                        json.encodeToString(ActiveAdaptationContext.serializer(), context)
                }
            withContext(dispatchers.io) {
                settings.putString(KEY_ACTIVE_WEEKLY_PLAN, encodedPlan)
                settings.putString(KEY_ACTIVE_ADAPTATION_CONTEXT, encodedContext)
            }
            adaptationContextLoaded = true
            activePlanState.update { diff.updatedPlan }
            adaptationContextState.update { context }
        }
    }

    override suspend fun resetToDefaultPlan(): WeeklyPlan {
        val defaultPlan = DefaultWeeklyPlanFixture.create()
        planMutex.withLock {
            withContext(dispatchers.io) {
                settings.remove(KEY_ACTIVE_WEEKLY_PLAN)
                settings.remove(KEY_ACTIVE_ADAPTATION_CONTEXT)
            }
            adaptationContextLoaded = true
            activePlanState.update { defaultPlan }
            adaptationContextState.update { null }
        }
        return defaultPlan
    }

    override suspend fun getCheckInHistory(): List<CheckInEntry> =
        checkInMutex.withLock {
            readCheckInsFromSettings(settings = settings, dispatchers = dispatchers, json = json)
        }

    override suspend fun recordCheckIn(entry: CheckInEntry) {
        checkInMutex.withLock {
            val updated =
                (readCheckInsFromSettings(settings = settings, dispatchers = dispatchers, json = json) + entry)
                    .takeLast(MAX_CHECK_IN_HISTORY)
            val encoded =
                withContext(dispatchers.default) {
                    json.encodeToString(ListSerializer(CheckInEntry.serializer()), updated)
                }
            withContext(dispatchers.io) {
                settings.putString(KEY_CHECK_IN_HISTORY, encoded)
            }
        }
    }

    companion object {
        const val KEY_ACTIVE_WEEKLY_PLAN = "active_weekly_plan_v1"
        const val KEY_ACTIVE_ADAPTATION_CONTEXT = "active_adaptation_context_v1"
        const val KEY_CHECK_IN_HISTORY = "check_in_history_v1"
        const val MAX_CHECK_IN_HISTORY = 50

        val DefaultRepositoryJson: Json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
    }
}

private suspend fun readCheckInsFromSettings(
    settings: Settings,
    dispatchers: DispatcherProvider,
    json: Json,
): List<CheckInEntry> {
    val rawHistory =
        withContext(dispatchers.io) {
            settings.getStringOrNull(SettingsWorkoutRepository.KEY_CHECK_IN_HISTORY)
        }
    if (rawHistory.isNullOrBlank()) {
        return emptyList()
    }
    return withContext(dispatchers.default) {
        json.decodeFromString(ListSerializer(CheckInEntry.serializer()), rawHistory)
    }
}
