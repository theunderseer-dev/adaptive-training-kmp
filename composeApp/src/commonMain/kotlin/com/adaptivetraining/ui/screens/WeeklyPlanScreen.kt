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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.adaptivetraining.presentation.weeklyplan.ScheduledExerciseUiModel
import com.adaptivetraining.presentation.weeklyplan.WeeklyPlanIntent
import com.adaptivetraining.presentation.weeklyplan.WeeklyPlanUiState
import com.adaptivetraining.presentation.weeklyplan.WorkoutDayUiModel
import com.adaptivetraining.ui.theme.AdaptivePalette

@Composable
fun WeeklyPlanScreen(
    uiState: WeeklyPlanUiState,
    onIntent: (WeeklyPlanIntent) -> Unit,
    onNavigateToAdapt: () -> Unit,
    onNavigateToCheckIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "plan_header") {
            WeeklyPlanHeader(
                weekLabel = uiState.weekLabel,
                onNavigateToAdapt = onNavigateToAdapt,
                onNavigateToCheckIn = onNavigateToCheckIn,
            )
        }

        if (uiState.isAdapted) {
            item(key = "adaptation_banner") {
                ActiveAdaptationBanner(
                    summary = uiState.adaptationSummary,
                    badges = uiState.constraintBadges,
                    onReset = { onIntent(WeeklyPlanIntent.ResetToDefaultPlan) },
                )
            }
        }

        uiState.errorMessage?.let { error ->
            item(key = "plan_error") {
                PlanErrorCard(
                    message = error,
                    onRetry = { onIntent(WeeklyPlanIntent.Refresh) },
                )
            }
        }

        items(
            items = uiState.days,
            key = WorkoutDayUiModel::dayOfWeek,
        ) { day ->
            WorkoutDayScheduleCard(day = day)
        }
    }
}

@Composable
private fun WeeklyPlanHeader(
    weekLabel: String,
    onNavigateToAdapt: () -> Unit,
    onNavigateToCheckIn: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = "Weekly Plan",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
        if (weekLabel.isNotBlank()) {
            Text(
                text = weekLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onNavigateToAdapt,
                modifier = Modifier.weight(1f),
            ) {
                Text(text = "Adapt Plan")
            }
            OutlinedButton(
                onClick = onNavigateToCheckIn,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Text(text = "Quick Check-in")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveAdaptationBanner(
    summary: String?,
    badges: List<String>,
    onReset: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Adapted Schedule Active",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                TextButton(onClick = onReset) {
                    Text(text = "Reset")
                }
            }
            if (badges.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    badges.forEach { badge ->
                        ConstraintChip(label = "Avoiding: $badge")
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
            if (!summary.isNullOrBlank()) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun ConstraintChip(label: String) {
    Surface(
        color = AdaptivePalette.AccentCautionBg,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = AdaptivePalette.AccentCautionText,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun WorkoutDayScheduleCard(day: WorkoutDayUiModel) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = day.dayOfWeek.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = day.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(12.dp))
            day.exercises.forEachIndexed { index, exercise ->
                if (index > 0) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 10.dp),
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
                ScheduledExerciseRow(exercise = exercise)
            }
        }
    }
}

@Composable
private fun ScheduledExerciseRow(exercise: ScheduledExerciseUiModel) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = exercise.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            val subtitle =
                listOf(exercise.movementPatternLabel, exercise.targetMusclesLabel)
                    .filter(String::isNotEmpty)
                    .joinToString(" · ")
            if (subtitle.isNotEmpty()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            exercise.notes?.takeIf(String::isNotBlank)?.let { coachingCue ->
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = coachingCue,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.small,
        ) {
            Text(
                text = "${exercise.sets} × ${exercise.reps}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun PlanErrorCard(
    message: String,
    onRetry: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = AdaptivePalette.AccentAlertBg),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = AdaptivePalette.AccentAlertText,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRetry) {
                Text(text = "Retry")
            }
        }
    }
}
