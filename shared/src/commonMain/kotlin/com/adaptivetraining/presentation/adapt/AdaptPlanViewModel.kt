package com.adaptivetraining.presentation.adapt

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.adaptivetraining.domain.ai.CloudAdaptationService
import com.adaptivetraining.domain.model.AdaptationStreamEvent
import com.adaptivetraining.domain.model.AiTelemetryRecord
import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.domain.model.ExerciseSubstitution
import com.adaptivetraining.domain.model.PlanAdaptationDiff
import com.adaptivetraining.domain.model.PlanAdaptationRequest
import com.adaptivetraining.domain.repository.WorkoutRepository
import com.adaptivetraining.domain.validation.PlanValidationResult
import com.adaptivetraining.domain.validation.PlanValidator
import com.adaptivetraining.presentation.LabelFormatter
import com.adaptivetraining.util.DispatcherProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.serialization.SerializationException

enum class AdaptStep {
    IDLE,
    STREAMING,
    DIFF_READY,
    APPLIED,
    ERROR,
}

data class SubstitutionDiffUiModel(
    val dayOfWeek: String,
    val originalExerciseId: String,
    val originalExerciseName: String,
    val replacementExerciseId: String,
    val replacementExerciseName: String,
    val reason: String,
)

data class AdaptPlanUiState(
    val step: AdaptStep = AdaptStep.IDLE,
    val constraintInput: String = "",
    val streamStageMessage: String? = null,
    val streamedRationale: String = "",
    val pendingDiff: PlanAdaptationDiff? = null,
    val substitutionCards: List<SubstitutionDiffUiModel> = emptyList(),
    val detectedConstraintBadges: List<String> = emptyList(),
    val telemetry: AiTelemetryRecord? = null,
    val errorMessage: String? = null,
    val isRetryableError: Boolean = false,
)

sealed interface AdaptPlanIntent {
    data class UpdateConstraintInput(
        val text: String,
    ) : AdaptPlanIntent

    data class PrefillFromCheckIn(
        val suggestedConstraint: String,
    ) : AdaptPlanIntent

    data object SubmitAdaptation : AdaptPlanIntent

    data object RetryAdaptation : AdaptPlanIntent

    data object CancelStreaming : AdaptPlanIntent

    data object ApplyAdaptedPlan : AdaptPlanIntent

    data object StartNewAdaptation : AdaptPlanIntent
}

class AdaptPlanViewModel(
    private val repository: WorkoutRepository,
    private val cloudAdaptationService: CloudAdaptationService,
    private val planValidator: PlanValidator,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {
    private val _uiState = MutableStateFlow(AdaptPlanUiState())
    val uiState: StateFlow<AdaptPlanUiState> = _uiState.asStateFlow()

    private var streamingJob: Job? = null
    private var applyJob: Job? = null

    fun onIntent(intent: AdaptPlanIntent) {
        when (intent) {
            is AdaptPlanIntent.UpdateConstraintInput -> updateConstraint(intent.text)
            is AdaptPlanIntent.PrefillFromCheckIn -> prefillConstraint(intent.suggestedConstraint)
            AdaptPlanIntent.SubmitAdaptation -> launchAdaptationStream()
            AdaptPlanIntent.RetryAdaptation -> launchAdaptationStream()
            AdaptPlanIntent.CancelStreaming -> cancelActiveStream()
            AdaptPlanIntent.ApplyAdaptedPlan -> applyPendingDiff()
            AdaptPlanIntent.StartNewAdaptation -> resetToIdle()
        }
    }

    private fun updateConstraint(text: String) {
        _uiState.update { current ->
            val nextStep =
                if (current.step == AdaptStep.ERROR || current.step == AdaptStep.APPLIED) {
                    AdaptStep.IDLE
                } else {
                    current.step
                }
            current.copy(
                step = nextStep,
                constraintInput = text,
                errorMessage = if (nextStep == AdaptStep.IDLE) null else current.errorMessage,
            )
        }
    }

    private fun prefillConstraint(suggestedConstraint: String) {
        val trimmed = suggestedConstraint.trim()
        if (trimmed.isEmpty()) {
            return
        }
        streamingJob?.cancel()
        streamingJob = null
        applyJob?.cancel()
        applyJob = null
        _uiState.update {
            AdaptPlanUiState(
                step = AdaptStep.IDLE,
                constraintInput = trimmed,
            )
        }
    }

    private fun cancelActiveStream() {
        streamingJob?.cancel()
        streamingJob = null
        _uiState.update { current ->
            current.copy(
                step = AdaptStep.IDLE,
                streamStageMessage = null,
            )
        }
    }

    private fun resetToIdle() {
        streamingJob?.cancel()
        streamingJob = null
        applyJob?.cancel()
        applyJob = null
        _uiState.update { AdaptPlanUiState() }
    }

    private fun launchAdaptationStream() {
        val normalizedConstraint = _uiState.value.constraintInput.trim()
        if (normalizedConstraint.isEmpty()) {
            _uiState.update { current ->
                current.copy(
                    step = AdaptStep.ERROR,
                    errorMessage = "Describe your injury, pain, or training constraint first.",
                    isRetryableError = false,
                )
            }
            return
        }

        streamingJob?.cancel()
        streamingJob =
            viewModelScope.launch {
                _uiState.update(AdaptPlanUiState::toStreamingStart)
                try {
                    val activePlan = repository.getActivePlan()
                    val catalog = repository.getExerciseCatalog()
                    val request =
                        PlanAdaptationRequest(
                            userConstraint = normalizedConstraint,
                            currentPlan = activePlan,
                        )
                    val expectedDayNames = activePlan.days.map { it.dayOfWeek }
                    cloudAdaptationService.streamAdaptation(request).collect { event ->
                        handleStreamEvent(
                            event = event,
                            catalog = catalog,
                            expectedDayNames = expectedDayNames,
                        )
                    }
                    if (_uiState.value.step == AdaptStep.STREAMING) {
                        transitionToError(
                            message = "Adaptation stream ended unexpectedly before completion.",
                            retryable = true,
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    transitionToError(
                        message = "Network stream interrupted. Check your connection and try again.",
                        retryable = true,
                    )
                } catch (_: SerializationException) {
                    transitionToError(
                        message = "Received an invalid response from Cloud AI coach. Please try again.",
                        retryable = true,
                    )
                } catch (_: IllegalStateException) {
                    transitionToError(message = "Cloud AI adaptation failed. Please try again.", retryable = true)
                }
            }
    }

    private suspend fun handleStreamEvent(
        event: AdaptationStreamEvent,
        catalog: List<Exercise>,
        expectedDayNames: List<String>,
    ) {
        when (event) {
            is AdaptationStreamEvent.Status ->
                _uiState.update { current ->
                    current.copy(streamStageMessage = event.message)
                }

            is AdaptationStreamEvent.RationaleChunk ->
                _uiState.update { current ->
                    current.copy(streamedRationale = appendChunkCleanly(current.streamedRationale, event.text))
                }

            is AdaptationStreamEvent.Completed ->
                finalizeCompletedDiff(
                    diff = event.diff,
                    telemetry = event.telemetry,
                    catalog = catalog,
                    expectedDayNames = expectedDayNames,
                )

            is AdaptationStreamEvent.Failed ->
                transitionToError(message = event.error.message, retryable = event.error.retryable)
        }
    }

    private suspend fun finalizeCompletedDiff(
        diff: PlanAdaptationDiff,
        telemetry: AiTelemetryRecord,
        catalog: List<Exercise>,
        expectedDayNames: List<String>,
    ) {
        val validation =
            planValidator.validateAdaptationDiff(
                diff = diff,
                catalog = catalog,
                expectedDayNames = expectedDayNames,
            )
        when (validation) {
            PlanValidationResult.Valid -> {
                val (humanizedDiff, cards, badges) =
                    withContext(dispatchers.default) {
                        val catalogById = catalog.associateBy(Exercise::id)
                        val mappedDiff =
                            diff.copy(
                                summary = LabelFormatter.humanizeExerciseIds(diff.summary, catalogById),
                            )
                        val mappedCards =
                            diff.substitutions
                                .distinctBy { Triple(it.dayOfWeek, it.originalExerciseId, it.replacementExerciseId) }
                                .map { sub -> mapSubstitution(sub, catalogById) }
                        val mappedBadges =
                            diff.detectedConstraints
                                .map(LabelFormatter::formatTag)
                                .filter(String::isNotEmpty)
                                .distinct()
                        Triple(mappedDiff, mappedCards, mappedBadges)
                    }
                _uiState.update { current ->
                    current.copy(
                        step = AdaptStep.DIFF_READY,
                        streamStageMessage = null,
                        streamedRationale = humanizedDiff.summary.ifBlank { current.streamedRationale },
                        pendingDiff = humanizedDiff,
                        substitutionCards = cards,
                        detectedConstraintBadges = badges,
                        telemetry = telemetry,
                        errorMessage = null,
                        isRetryableError = false,
                    )
                }
            }

            is PlanValidationResult.Invalid ->
                transitionToError(
                    message = "Safety validation rejected plan:\n${validation.formatErrorReport()}",
                    retryable = true,
                )
        }
    }

    private fun applyPendingDiff() {
        val diff = _uiState.value.pendingDiff ?: return
        if (_uiState.value.step != AdaptStep.DIFF_READY || applyJob?.isActive == true) {
            return
        }
        applyJob =
            viewModelScope.launch {
                try {
                    repository.applyAdaptation(diff)
                    _uiState.update { current ->
                        current.copy(
                            step = AdaptStep.APPLIED,
                            errorMessage = null,
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    transitionToError(message = "Failed to save adapted plan locally.", retryable = true)
                } catch (_: IllegalStateException) {
                    transitionToError(message = "Failed to save adapted plan locally.", retryable = true)
                }
            }
    }

    private fun transitionToError(
        message: String,
        retryable: Boolean,
    ) {
        _uiState.update { current ->
            current.copy(
                step = AdaptStep.ERROR,
                streamStageMessage = null,
                errorMessage = message,
                isRetryableError = retryable,
            )
        }
    }
}

private fun AdaptPlanUiState.toStreamingStart(): AdaptPlanUiState =
    copy(
        step = AdaptStep.STREAMING,
        streamStageMessage = "Connecting to Cloud AI coach...",
        streamedRationale = "",
        pendingDiff = null,
        substitutionCards = emptyList(),
        detectedConstraintBadges = emptyList(),
        telemetry = null,
        errorMessage = null,
        isRetryableError = false,
    )

private fun mapSubstitution(
    substitution: ExerciseSubstitution,
    catalogById: Map<String, Exercise>,
): SubstitutionDiffUiModel =
    SubstitutionDiffUiModel(
        dayOfWeek = substitution.dayOfWeek,
        originalExerciseId = substitution.originalExerciseId,
        originalExerciseName =
            catalogById[substitution.originalExerciseId]?.name
                ?: LabelFormatter.formatTag(substitution.originalExerciseId),
        replacementExerciseId = substitution.replacementExerciseId,
        replacementExerciseName =
            catalogById[substitution.replacementExerciseId]?.name
                ?: LabelFormatter.formatTag(substitution.replacementExerciseId),
        reason = LabelFormatter.humanizeExerciseIds(substitution.reason, catalogById),
    )

private fun appendChunkCleanly(
    existing: String,
    incoming: String,
): String {
    val trimmedIncoming = incoming.trim()
    return when {
        trimmedIncoming.isEmpty() || existing.endsWith(trimmedIncoming) -> existing
        existing.isEmpty() -> incoming
        else -> "$existing$incoming"
    }
}
