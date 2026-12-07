package com.adaptivetraining.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.adaptivetraining.domain.model.CheckInEntry
import com.adaptivetraining.domain.model.LocalAssessmentResult
import com.adaptivetraining.domain.model.ReadinessLevel
import com.adaptivetraining.presentation.checkin.CheckInIntent
import com.adaptivetraining.presentation.checkin.CheckInUiState
import com.adaptivetraining.ui.rememberKeyboardDismisser
import com.adaptivetraining.ui.theme.AdaptivePalette
import kotlin.math.roundToInt

private const val RESULT_BASE_ITEM_INDEX = 2
private const val MAX_VISIBLE_CHECK_INS = 5

@Composable
fun CheckInScreen(
    uiState: CheckInUiState,
    onIntent: (CheckInIntent) -> Unit,
    onHandoffToAdapt: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val dismissKeyboard = rememberKeyboardDismisser()
    var pendingScrollToResult by remember { mutableStateOf(false) }

    CheckInResultAutoScroll(
        listState = listState,
        pendingScrollToResult = pendingScrollToResult,
        uiState = uiState,
        onScrolled = { pendingScrollToResult = false },
    )

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "checkin_header") {
            CheckInHeader()
        }

        item(key = "checkin_form") {
            CheckInFormCard(
                uiState = uiState,
                onIntent = onIntent,
                onSubmit = {
                    dismissKeyboard()
                    pendingScrollToResult = true
                    onIntent(CheckInIntent.SubmitCheckIn)
                },
                onDismissKeyboard = dismissKeyboard,
            )
        }

        uiState.errorMessage?.let { error ->
            item(key = "checkin_error") {
                CheckInErrorCard(error = error)
            }
        }

        uiState.latestAssessment?.let { assessment ->
            item(key = "checkin_result") {
                AssessmentResultCard(
                    assessment = assessment,
                    suggestedPrompt = uiState.suggestedAdaptationPrompt,
                    onAdaptPlan = onHandoffToAdapt,
                )
            }
        }

        checkInHistoryItems(uiState.recentHistory)
    }
}

@Composable
private fun CheckInResultAutoScroll(
    listState: androidx.compose.foundation.lazy.LazyListState,
    pendingScrollToResult: Boolean,
    uiState: CheckInUiState,
    onScrolled: () -> Unit,
) {
    LaunchedEffect(
        pendingScrollToResult,
        uiState.isAssessing,
        uiState.latestAssessment,
        uiState.errorMessage,
    ) {
        if (!pendingScrollToResult || uiState.isAssessing) {
            return@LaunchedEffect
        }
        if (uiState.errorMessage != null || uiState.latestAssessment != null) {
            listState.animateScrollToItem(RESULT_BASE_ITEM_INDEX)
            onScrolled()
        }
    }
}

@Composable
private fun CheckInHeader() {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "Quick Check-in",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = "Offline on-device readiness check before or after training.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun LazyListScope.checkInHistoryItems(recentHistory: List<CheckInEntry>) {
    if (recentHistory.isEmpty()) {
        return
    }
    item(key = "history_title") {
        Text(
            text = "Recent Check-ins",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
    items(
        items = recentHistory.take(MAX_VISIBLE_CHECK_INS),
        key = CheckInEntry::id,
    ) { entry ->
        CheckInHistoryRow(entry = entry)
    }
}

@Composable
private fun CheckInErrorCard(error: String) {
    Card(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        colors = CardDefaults.cardColors(containerColor = AdaptivePalette.AccentAlertBg),
    ) {
        Text(
            text = error,
            style = MaterialTheme.typography.bodySmall,
            color = AdaptivePalette.AccentAlertText,
            modifier = Modifier.padding(14.dp),
        )
    }
}

@Composable
private fun CheckInFormCard(
    uiState: CheckInUiState,
    onIntent: (CheckInIntent) -> Unit,
    onSubmit: () -> Unit,
    onDismissKeyboard: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ScoreSliderSection(
                label = "Joint / Muscle Pain",
                score = uiState.painScore,
                caption = "0 = Pain-free · 10 = Acute pain",
                onScoreChanged = { onIntent(CheckInIntent.UpdatePainScore(it)) },
            )
            ScoreSliderSection(
                label = "Overall Fatigue",
                score = uiState.fatigueScore,
                caption = "0 = Fresh · 10 = Exhausted",
                onScoreChanged = { onIntent(CheckInIntent.UpdateFatigueScore(it)) },
            )
            OutlinedTextField(
                value = uiState.note,
                onValueChange = { onIntent(CheckInIntent.UpdateNote(it)) },
                minLines = 2,
                maxLines = 4,
                shape = MaterialTheme.shapes.small,
                keyboardOptions =
                    KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Done,
                    ),
                keyboardActions = KeyboardActions(onDone = { onDismissKeyboard() }),
                placeholder = {
                    Text("Optional note (e.g., sharp pinch in right elbow on bench)")
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = onSubmit,
                enabled = !uiState.isAssessing,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(text = if (uiState.isAssessing) "Assessing..." else "Assess Readiness")
            }
        }
    }
}

@Composable
private fun ScoreSliderSection(
    label: String,
    score: Int,
    caption: String,
    onScoreChanged: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "$score / 10",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
        }
        Text(
            text = caption,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = score.toFloat(),
            onValueChange = { onScoreChanged(it.roundToInt()) },
            valueRange = 0f..10f,
            steps = 9,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

@Composable
private fun AssessmentResultCard(
    assessment: LocalAssessmentResult,
    suggestedPrompt: String?,
    onAdaptPlan: (String) -> Unit,
) {
    val (bgColor, textColor, badgeText) = readinessVisuals(assessment.readinessLevel)
    Card(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        colors = CardDefaults.cardColors(containerColor = bgColor),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = badgeText,
                style = MaterialTheme.typography.titleMedium,
                color = textColor,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = assessment.shortAdvice,
                style = MaterialTheme.typography.bodyMedium,
                color = textColor,
            )
            if (assessment.recommendCloudAdaptation && !suggestedPrompt.isNullOrBlank()) {
                Button(
                    onClick = { onAdaptPlan(suggestedPrompt) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = "Adapt Weekly Plan ->")
                }
            }
        }
    }
}

@Composable
private fun CheckInHistoryRow(entry: CheckInEntry) {
    val (bgColor, textColor, _) = readinessVisuals(entry.assessment.readinessLevel)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    text = "Pain ${entry.painScore}/10 · Fatigue ${entry.fatigueScore}/10",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                if (entry.note.isNotBlank()) {
                    Text(
                        text = entry.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Surface(color = bgColor, shape = MaterialTheme.shapes.small) {
                Text(
                    text = entry.assessment.readinessLevel.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = textColor,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}

private fun readinessVisuals(level: ReadinessLevel): Triple<Color, Color, String> =
    when (level) {
        ReadinessLevel.HIGH ->
            Triple(
                AdaptivePalette.AccentSafeBg,
                AdaptivePalette.AccentSafeText,
                "HIGH READINESS · Ready to Train",
            )

        ReadinessLevel.MODERATE ->
            Triple(
                AdaptivePalette.AccentCautionBg,
                AdaptivePalette.AccentCautionText,
                "MODERATE READINESS · Monitor Load",
            )

        ReadinessLevel.LOW ->
            Triple(
                AdaptivePalette.AccentAlertBg,
                AdaptivePalette.AccentAlertText,
                "LOW READINESS · Plan Adaptation Advised",
            )
    }
