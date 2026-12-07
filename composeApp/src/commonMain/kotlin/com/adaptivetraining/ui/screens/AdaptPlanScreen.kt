package com.adaptivetraining.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.adaptivetraining.presentation.adapt.AdaptPlanIntent
import com.adaptivetraining.presentation.adapt.AdaptPlanUiState
import com.adaptivetraining.presentation.adapt.AdaptStep
import com.adaptivetraining.presentation.adapt.SubstitutionDiffUiModel
import com.adaptivetraining.ui.rememberKeyboardDismisser
import com.adaptivetraining.ui.theme.AdaptivePalette

private val QuickConstraintPresets =
    listOf(
        "Right elbow hurts after pressing — keep shoulder stimulus",
        "Lower back feels tight — avoid axial hinge load this week",
        "Anterior knee pain on deep squats — keep quad volume",
    )

@Composable
fun AdaptPlanScreen(
    uiState: AdaptPlanUiState,
    onIntent: (AdaptPlanIntent) -> Unit,
    onNavigateToPlan: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val dismissKeyboard = rememberKeyboardDismisser()
    var pendingScrollToOutput by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.step, pendingScrollToOutput) {
        if (!pendingScrollToOutput) {
            return@LaunchedEffect
        }
        when (uiState.step) {
            AdaptStep.STREAMING -> listState.animateScrollToItem(1)
            AdaptStep.DIFF_READY, AdaptStep.ERROR, AdaptStep.APPLIED -> {
                listState.animateScrollToItem(1)
                pendingScrollToOutput = false
            }

            AdaptStep.IDLE -> pendingScrollToOutput = false
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "adapt_header") {
            AdaptInputCard(
                constraintInput = uiState.constraintInput,
                isStreaming = uiState.step == AdaptStep.STREAMING,
                onInputChanged = { onIntent(AdaptPlanIntent.UpdateConstraintInput(it)) },
                onSubmit = {
                    dismissKeyboard()
                    pendingScrollToOutput = true
                    onIntent(AdaptPlanIntent.SubmitAdaptation)
                },
                onDismissKeyboard = dismissKeyboard,
            )
        }
        adaptStepItems(
            uiState = uiState,
            onIntent = onIntent,
            onRetry = {
                dismissKeyboard()
                pendingScrollToOutput = true
                onIntent(AdaptPlanIntent.RetryAdaptation)
            },
            onNavigateToPlan = onNavigateToPlan,
        )
    }
}

private fun LazyListScope.adaptStepItems(
    uiState: AdaptPlanUiState,
    onIntent: (AdaptPlanIntent) -> Unit,
    onRetry: () -> Unit,
    onNavigateToPlan: () -> Unit,
) {
    when (uiState.step) {
        AdaptStep.IDLE -> Unit

        AdaptStep.STREAMING ->
            item(key = "adapt_streaming") {
                StreamingProgressCard(
                    stageMessage = uiState.streamStageMessage,
                    streamedRationale = uiState.streamedRationale,
                    onCancel = { onIntent(AdaptPlanIntent.CancelStreaming) },
                )
            }

        AdaptStep.ERROR ->
            item(key = "adapt_error") {
                AdaptErrorCard(
                    message = uiState.errorMessage.orEmpty(),
                    isRetryable = uiState.isRetryableError,
                    onRetry = onRetry,
                )
            }

        AdaptStep.DIFF_READY -> {
            item(key = "diff_summary") { DiffOverviewCard(uiState = uiState) }
            itemsIndexed(
                items = uiState.substitutionCards,
                key = { index, sub ->
                    "${sub.dayOfWeek}_${sub.originalExerciseId}_${sub.replacementExerciseId}_$index"
                },
            ) { _, substitution ->
                SubstitutionDiffCard(substitution = substitution)
            }
            item(key = "diff_actions") {
                DiffActionFooter(
                    onApply = { onIntent(AdaptPlanIntent.ApplyAdaptedPlan) },
                    onDiscard = { onIntent(AdaptPlanIntent.StartNewAdaptation) },
                )
            }
        }

        AdaptStep.APPLIED ->
            item(key = "adapt_applied") {
                AppliedConfirmationCard(
                    summary = uiState.pendingDiff?.summary.orEmpty(),
                    onViewPlan = onNavigateToPlan,
                    onAdaptAgain = { onIntent(AdaptPlanIntent.StartNewAdaptation) },
                )
            }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdaptInputCard(
    constraintInput: String,
    isStreaming: Boolean,
    onInputChanged: (String) -> Unit,
    onSubmit: () -> Unit,
    onDismissKeyboard: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = "Adapt Plan",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = "Describe pain, joint soreness, or equipment limits (dictation supported).",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = constraintInput,
            onValueChange = onInputChanged,
            enabled = !isStreaming,
            minLines = 3,
            maxLines = 5,
            shape = MaterialTheme.shapes.small,
            keyboardOptions =
                KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done,
                ),
            keyboardActions = KeyboardActions(onDone = { onDismissKeyboard() }),
            placeholder = {
                Text("e.g., Right elbow hurts after yesterday's bench — keep shoulder work")
            },
            modifier = Modifier.fillMaxWidth(),
        )
        if (constraintInput.isBlank() && !isStreaming) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                QuickConstraintPresets.forEach { preset ->
                    SuggestionChip(
                        onClick = {
                            onDismissKeyboard()
                            onInputChanged(preset)
                        },
                        label = {
                            Text(
                                text = preset.substringBefore(" —"),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                    )
                }
            }
        }
        Button(
            onClick = onSubmit,
            enabled = !isStreaming && constraintInput.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(text = if (isStreaming) "Adapting..." else "Generate Safe Adaptation")
        }
    }
}

@Composable
private fun StreamingProgressCard(
    stageMessage: String?,
    streamedRationale: String,
    onCancel: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stageMessage ?: "Streaming biomechanical adaptation...",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            if (streamedRationale.isNotBlank()) {
                Text(
                    text = streamedRationale,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = onCancel) {
                Text(text = "Cancel")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiffOverviewCard(uiState: AdaptPlanUiState) {
    Card(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Proposed Adaptation (${uiState.substitutionCards.size} swaps)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            if (uiState.detectedConstraintBadges.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    uiState.detectedConstraintBadges.forEach { badge ->
                        ConstraintChip(label = badge)
                    }
                }
            }
            Text(
                text = uiState.pendingDiff?.summary ?: uiState.streamedRationale,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            uiState.telemetry?.let { metrics ->
                Text(
                    text = "Verified · TTFT ${metrics.ttftMs}ms · Total ${metrics.totalLatencyMs}ms",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SubstitutionDiffCard(substitution: SubstitutionDiffUiModel) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = substitution.dayOfWeek.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold,
            )
            DiffSwapRow(
                tag = "BEFORE",
                tagBg = AdaptivePalette.AccentAlertBg,
                tagText = AdaptivePalette.AccentAlertText,
                exerciseName = substitution.originalExerciseName,
                isRemoved = true,
            )
            DiffSwapRow(
                tag = "AFTER",
                tagBg = AdaptivePalette.AccentSafeBg,
                tagText = AdaptivePalette.AccentSafeText,
                exerciseName = substitution.replacementExerciseName,
                isRemoved = false,
            )
            Text(
                text = substitution.reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DiffSwapRow(
    tag: String,
    tagBg: Color,
    tagText: Color,
    exerciseName: String,
    isRemoved: Boolean,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(color = tagBg, shape = MaterialTheme.shapes.small) {
            Text(
                text = tag,
                style = MaterialTheme.typography.labelSmall,
                color = tagText,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        Text(
            text = "  $exerciseName",
            style = if (isRemoved) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
            color = if (isRemoved) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            fontWeight = if (isRemoved) FontWeight.Normal else FontWeight.SemiBold,
            textDecoration = if (isRemoved) TextDecoration.LineThrough else TextDecoration.None,
        )
    }
}

@Composable
private fun DiffActionFooter(
    onApply: () -> Unit,
    onDiscard: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedButton(
            onClick = onDiscard,
            modifier = Modifier.weight(1f),
        ) {
            Text(text = "Discard")
        }
        Button(
            onClick = onApply,
            modifier = Modifier.weight(2f),
        ) {
            Text(text = "Apply Adapted Plan")
        }
    }
}

@Composable
private fun AdaptErrorCard(
    message: String,
    isRetryable: Boolean,
    onRetry: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        colors = CardDefaults.cardColors(containerColor = AdaptivePalette.AccentAlertBg),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Adaptation Unavailable",
                style = MaterialTheme.typography.titleSmall,
                color = AdaptivePalette.AccentAlertText,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = AdaptivePalette.AccentAlertText,
            )
            if (isRetryable) {
                Button(onClick = onRetry) {
                    Text(text = "Retry Adaptation")
                }
            }
        }
    }
}

@Composable
private fun AppliedConfirmationCard(
    summary: String,
    onViewPlan: () -> Unit,
    onAdaptAgain: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = AdaptivePalette.AccentSafeBg),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Weekly Plan Updated",
                style = MaterialTheme.typography.titleMedium,
                color = AdaptivePalette.AccentSafeText,
                fontWeight = FontWeight.Bold,
            )
            if (summary.isNotBlank()) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = AdaptivePalette.AccentSafeText,
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onViewPlan) {
                    Text(text = "View Updated Plan")
                }
                OutlinedButton(onClick = onAdaptAgain) {
                    Text(text = "New Adaptation")
                }
            }
        }
    }
}
