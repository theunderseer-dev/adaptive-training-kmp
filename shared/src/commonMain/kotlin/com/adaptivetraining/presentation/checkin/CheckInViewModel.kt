package com.adaptivetraining.presentation.checkin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.adaptivetraining.domain.ai.LocalAssessmentEngine
import com.adaptivetraining.domain.model.CheckInEntry
import com.adaptivetraining.domain.model.LocalAssessmentResult
import com.adaptivetraining.domain.repository.WorkoutRepository
import com.adaptivetraining.util.EntryIdGenerator
import com.adaptivetraining.util.RandomEntryIdGenerator
import com.adaptivetraining.util.SystemTimeProvider
import com.adaptivetraining.util.TimeProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.io.IOException
import kotlinx.serialization.SerializationException

data class CheckInUiState(
    val painScore: Int = DEFAULT_PAIN_SCORE,
    val fatigueScore: Int = DEFAULT_FATIGUE_SCORE,
    val note: String = "",
    val isAssessing: Boolean = false,
    val latestAssessment: LocalAssessmentResult? = null,
    val suggestedAdaptationPrompt: String? = null,
    val recentHistory: List<CheckInEntry> = emptyList(),
    val errorMessage: String? = null,
) {
    companion object {
        const val MIN_SCORE = 0
        const val MAX_SCORE = 10
        const val DEFAULT_PAIN_SCORE = 2
        const val DEFAULT_FATIGUE_SCORE = 4
    }
}

sealed interface CheckInIntent {
    data class UpdatePainScore(
        val score: Int,
    ) : CheckInIntent

    data class UpdateFatigueScore(
        val score: Int,
    ) : CheckInIntent

    data class UpdateNote(
        val note: String,
    ) : CheckInIntent

    data object SubmitCheckIn : CheckInIntent

    data object ClearCurrentResult : CheckInIntent
}

class CheckInViewModel(
    private val repository: WorkoutRepository,
    private val localAssessmentEngine: LocalAssessmentEngine,
    private val timeProvider: TimeProvider = SystemTimeProvider(),
    private val idGenerator: EntryIdGenerator = RandomEntryIdGenerator(),
) : ViewModel() {
    private val _uiState = MutableStateFlow(CheckInUiState())
    val uiState: StateFlow<CheckInUiState> = _uiState.asStateFlow()

    private var historyLoadJob: Job? = null

    init {
        loadHistory()
    }

    fun onIntent(intent: CheckInIntent) {
        when (intent) {
            is CheckInIntent.UpdatePainScore ->
                _uiState.update { current ->
                    current.copy(
                        painScore = intent.score.coerceIn(CheckInUiState.MIN_SCORE, CheckInUiState.MAX_SCORE),
                        errorMessage = null,
                    )
                }

            is CheckInIntent.UpdateFatigueScore ->
                _uiState.update { current ->
                    current.copy(
                        fatigueScore = intent.score.coerceIn(CheckInUiState.MIN_SCORE, CheckInUiState.MAX_SCORE),
                        errorMessage = null,
                    )
                }

            is CheckInIntent.UpdateNote ->
                _uiState.update { current ->
                    current.copy(note = intent.note, errorMessage = null)
                }

            CheckInIntent.SubmitCheckIn -> submitAssessment()

            CheckInIntent.ClearCurrentResult ->
                _uiState.update { current ->
                    current.copy(
                        latestAssessment = null,
                        suggestedAdaptationPrompt = null,
                        errorMessage = null,
                    )
                }
        }
    }

    private fun loadHistory() {
        historyLoadJob?.cancel()
        historyLoadJob =
            viewModelScope.launch {
                try {
                    val history = repository.getCheckInHistory().asReversed()
                    _uiState.update { current -> current.copy(recentHistory = history) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (ioError: IOException) {
                    _uiState.update { it.copy(errorMessage = ioError.message) }
                } catch (serializationError: SerializationException) {
                    _uiState.update { it.copy(errorMessage = serializationError.message) }
                }
            }
    }

    private fun submitAssessment() {
        if (_uiState.value.isAssessing) {
            return
        }
        historyLoadJob?.cancel()
        val snapshot = _uiState.value
        val trimmedNote = snapshot.note.trim()

        viewModelScope.launch {
            _uiState.update { it.copy(isAssessing = true, errorMessage = null) }
            try {
                val result =
                    localAssessmentEngine.assess(
                        painScore = snapshot.painScore,
                        fatigueScore = snapshot.fatigueScore,
                        note = trimmedNote,
                    )
                val entry =
                    CheckInEntry(
                        id = idGenerator.nextId(),
                        recordedAtEpochMs = timeProvider.nowEpochMillis(),
                        painScore = snapshot.painScore,
                        fatigueScore = snapshot.fatigueScore,
                        note = trimmedNote,
                        assessment = result,
                    )
                repository.recordCheckIn(entry)
                val updatedHistory = repository.getCheckInHistory().asReversed()
                val suggestedPrompt =
                    if (result.recommendCloudAdaptation) {
                        buildAdaptationHandoffPrompt(
                            painScore = snapshot.painScore,
                            fatigueScore = snapshot.fatigueScore,
                            note = trimmedNote,
                        )
                    } else {
                        null
                    }
                _uiState.update { current ->
                    current.copy(
                        isAssessing = false,
                        latestAssessment = result,
                        suggestedAdaptationPrompt = suggestedPrompt,
                        recentHistory = updatedHistory,
                        errorMessage = null,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ioError: IOException) {
                recordCheckInError(ioError)
            } catch (serializationError: SerializationException) {
                recordCheckInError(serializationError)
            } catch (stateError: IllegalStateException) {
                recordCheckInError(stateError)
            } catch (argError: IllegalArgumentException) {
                recordCheckInError(argError)
            }
        }
    }

    private fun buildAdaptationHandoffPrompt(
        painScore: Int,
        fatigueScore: Int,
        note: String,
    ): String =
        if (note.isNotEmpty()) {
            "$note (reported pain $painScore/10, fatigue $fatigueScore/10)"
        } else {
            "Post-workout check-in reported pain $painScore/10 and fatigue $fatigueScore/10 — reduce joint stress this week."
        }

    private fun recordCheckInError(cause: Throwable) {
        _uiState.update { current ->
            current.copy(
                isAssessing = false,
                errorMessage = cause.message ?: "Unable to complete readiness check-in.",
            )
        }
    }
}
