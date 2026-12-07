package com.adaptivetraining.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.adaptivetraining.presentation.adapt.AdaptPlanIntent
import com.adaptivetraining.presentation.adapt.AdaptPlanViewModel
import com.adaptivetraining.presentation.checkin.CheckInViewModel
import com.adaptivetraining.presentation.weeklyplan.WeeklyPlanViewModel
import com.adaptivetraining.ui.navigation.AppTab
import com.adaptivetraining.ui.screens.AdaptPlanScreen
import com.adaptivetraining.ui.screens.CheckInScreen
import com.adaptivetraining.ui.screens.WeeklyPlanScreen
import com.adaptivetraining.ui.theme.AdaptiveTrainingTheme
import org.koin.compose.viewmodel.koinViewModel

@Composable
internal fun rememberKeyboardDismisser(): () -> Unit {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    return remember(focusManager, keyboardController) {
        {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }
}

@Composable
fun App() {
    val weeklyPlanViewModel: WeeklyPlanViewModel = koinViewModel()
    val adaptPlanViewModel: AdaptPlanViewModel = koinViewModel()
    val checkInViewModel: CheckInViewModel = koinViewModel()

    var selectedTab by rememberSaveable { mutableStateOf(AppTab.PLAN) }
    val dismissKeyboard = rememberKeyboardDismisser()
    val selectTab: (AppTab) -> Unit = { tab ->
        dismissKeyboard()
        selectedTab = tab
    }

    AdaptiveTrainingTheme {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                AdaptiveBottomBar(
                    selectedTab = selectedTab,
                    onSelectTab = selectTab,
                )
            },
        ) { innerPadding ->
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
                        .imePadding()
                        .pointerInput(Unit) {
                            detectTapGestures(onTap = { dismissKeyboard() })
                        },
            ) {
                Surface(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    AppTabContent(
                        selectedTab = selectedTab,
                        weeklyPlanViewModel = weeklyPlanViewModel,
                        adaptPlanViewModel = adaptPlanViewModel,
                        checkInViewModel = checkInViewModel,
                        onSelectTab = selectTab,
                    )
                }
                KeyboardDismissBarSlot(onDone = dismissKeyboard)
            }
        }
    }
}

@Composable
private fun AppTabContent(
    selectedTab: AppTab,
    weeklyPlanViewModel: WeeklyPlanViewModel,
    adaptPlanViewModel: AdaptPlanViewModel,
    checkInViewModel: CheckInViewModel,
    onSelectTab: (AppTab) -> Unit,
) {
    val stateHolder = rememberSaveableStateHolder()
    stateHolder.SaveableStateProvider(key = selectedTab.name) {
        when (selectedTab) {
            AppTab.PLAN -> {
                val weeklyPlanState by weeklyPlanViewModel.uiState.collectAsStateWithLifecycle()
                WeeklyPlanScreen(
                    uiState = weeklyPlanState,
                    onIntent = weeklyPlanViewModel::onIntent,
                    onNavigateToAdapt = { onSelectTab(AppTab.ADAPT) },
                    onNavigateToCheckIn = { onSelectTab(AppTab.CHECK_IN) },
                )
            }

            AppTab.ADAPT -> {
                val adaptState by adaptPlanViewModel.uiState.collectAsStateWithLifecycle()
                AdaptPlanScreen(
                    uiState = adaptState,
                    onIntent = adaptPlanViewModel::onIntent,
                    onNavigateToPlan = { onSelectTab(AppTab.PLAN) },
                )
            }

            AppTab.CHECK_IN -> {
                val checkInState by checkInViewModel.uiState.collectAsStateWithLifecycle()
                CheckInScreen(
                    uiState = checkInState,
                    onIntent = checkInViewModel::onIntent,
                    onHandoffToAdapt = { suggestedConstraint ->
                        adaptPlanViewModel.onIntent(
                            AdaptPlanIntent.PrefillFromCheckIn(suggestedConstraint),
                        )
                        onSelectTab(AppTab.ADAPT)
                    },
                )
            }
        }
    }
}

@Composable
private fun KeyboardDismissBarSlot(onDone: () -> Unit) {
    val isKeyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    AnimatedVisibility(
        visible = isKeyboardOpen,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        KeyboardDismissBar(onDone = onDone)
    }
}

@Composable
private fun KeyboardDismissBar(onDone: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDone) {
                    Text(
                        text = "Done",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun AdaptiveBottomBar(
    selectedTab: AppTab,
    onSelectTab: (AppTab) -> Unit,
) {
    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
    ) {
        AppTab.entries.forEach { tab ->
            val selected = tab == selectedTab
            NavigationBarItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                icon = {
                    Text(
                        text = tab.badgeSymbol,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                },
                label = {
                    Text(
                        text = tab.title,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                },
            )
        }
    }
}
