package com.adaptivetraining.presentation.weeklyplan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.adaptivetraining.domain.model.ActiveAdaptationContext
import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.domain.model.WeeklyPlan
import com.adaptivetraining.domain.model.WorkoutDay
import com.adaptivetraining.domain.model.WorkoutItem
import com.adaptivetraining.domain.repository.WorkoutRepository
import com.adaptivetraining.presentation.LabelFormatter
import com.adaptivetraining.util.DispatcherProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.serialization.SerializationException

data class ScheduledExerciseUiModel(
    val exerciseId: String,
    val name: String,
    val sets: Int,
    val reps: String,
    val movementPatternLabel: String,
    val targetMusclesLabel: String,
    val notes: String? = null,
)

data class WorkoutDayUiModel(
    val dayOfWeek: String,
    val title: String,
    val exercises: List<ScheduledExerciseUiModel>,
)

data class WeeklyPlanUiState(
    val isLoading: Boolean = true,
    val weekLabel: String = "",
    val days: List<WorkoutDayUiModel> = emptyList(),
    val isAdapted: Boolean = false,
    val adaptationSummary: String? = null,
    val constraintBadges: List<String> = emptyList(),
    val errorMessage: String? = null,
)

sealed interface WeeklyPlanIntent {
    data object Refresh : WeeklyPlanIntent

    data object ResetToDefaultPlan : WeeklyPlanIntent
}

class WeeklyPlanViewModel(
    private val repository: WorkoutRepository,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {
    private val _uiState = MutableStateFlow(WeeklyPlanUiState())
    val uiState: StateFlow<WeeklyPlanUiState> = _uiState.asStateFlow()

    private var observationJob: Job? = null
    private var resetJob: Job? = null

    init {
        startObservingPlan()
    }

    fun onIntent(intent: WeeklyPlanIntent) {
        when (intent) {
            WeeklyPlanIntent.Refresh -> startObservingPlan()
            WeeklyPlanIntent.ResetToDefaultPlan -> resetPlan()
        }
    }

    private fun startObservingPlan() {
        observationJob?.cancel()
        observationJob =
            viewModelScope.launch {
                _uiState.update { it.copy(isLoading = true, errorMessage = null) }
                try {
                    val catalogById = loadCatalogMap()
                    combine(
                        repository.observeActivePlan(),
                        repository.observeAdaptationContext(),
                    ) { plan, adaptationContext ->
                        buildPlanUiState(
                            plan = plan,
                            adaptationContext = adaptationContext,
                            catalogById = catalogById,
                        )
                    }.collect { mappedState ->
                        _uiState.update { mappedState }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    recordLoadError("Unable to load weekly workout plan.")
                } catch (_: SerializationException) {
                    recordLoadError("Unable to load weekly workout plan.")
                } catch (_: IllegalStateException) {
                    recordLoadError("Unable to load weekly workout plan.")
                }
            }
    }

    private fun resetPlan() {
        if (resetJob?.isActive == true) {
            return
        }
        resetJob =
            viewModelScope.launch {
                try {
                    repository.resetToDefaultPlan()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    recordLoadError("Unable to reset workout plan.")
                } catch (_: IllegalStateException) {
                    recordLoadError("Unable to reset workout plan.")
                }
            }
    }

    private suspend fun loadCatalogMap(): Map<String, Exercise> {
        val catalog = repository.getExerciseCatalog()
        return withContext(dispatchers.default) {
            catalog.associateBy(Exercise::id)
        }
    }

    private suspend fun buildPlanUiState(
        plan: WeeklyPlan,
        adaptationContext: ActiveAdaptationContext?,
        catalogById: Map<String, Exercise>,
    ): WeeklyPlanUiState =
        withContext(dispatchers.default) {
            val mappedDays = plan.days.map { day -> mapDay(day, catalogById) }
            val badges =
                adaptationContext
                    ?.detectedConstraints
                    ?.map(LabelFormatter::formatTag)
                    ?.filter(String::isNotEmpty)
                    ?.distinct()
                    .orEmpty()

            WeeklyPlanUiState(
                isLoading = false,
                weekLabel = plan.weekLabel,
                days = mappedDays,
                isAdapted = adaptationContext != null,
                adaptationSummary =
                    adaptationContext?.summary?.let { summary ->
                        LabelFormatter.humanizeExerciseIds(summary, catalogById)
                    },
                constraintBadges = badges,
                errorMessage = null,
            )
        }

    private fun mapDay(
        day: WorkoutDay,
        catalogById: Map<String, Exercise>,
    ): WorkoutDayUiModel =
        WorkoutDayUiModel(
            dayOfWeek = day.dayOfWeek,
            title = day.title,
            exercises = day.items.map { item -> mapWorkoutItem(item, catalogById) },
        )

    private fun mapWorkoutItem(
        item: WorkoutItem,
        catalogById: Map<String, Exercise>,
    ): ScheduledExerciseUiModel {
        val exercise = catalogById[item.exerciseId]
        return ScheduledExerciseUiModel(
            exerciseId = item.exerciseId,
            name = exercise?.name ?: LabelFormatter.formatTag(item.exerciseId),
            sets = item.sets,
            reps = item.reps,
            movementPatternLabel =
                exercise?.movementPattern?.let(LabelFormatter::formatTag).orEmpty(),
            targetMusclesLabel =
                exercise?.targetMuscles?.let(LabelFormatter::formatMuscleList).orEmpty(),
            notes = item.notes,
        )
    }

    private fun recordLoadError(userMessage: String) {
        _uiState.update { current ->
            current.copy(
                isLoading = false,
                errorMessage = userMessage,
            )
        }
    }
}
