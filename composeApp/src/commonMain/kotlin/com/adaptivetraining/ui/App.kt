package com.adaptivetraining.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
fun App() {
    val weeklyPlanViewModel: WeeklyPlanViewModel = koinViewModel()
    val adaptPlanViewModel: AdaptPlanViewModel = koinViewModel()
    val checkInViewModel: CheckInViewModel = koinViewModel()

    val weeklyPlanState by weeklyPlanViewModel.uiState.collectAsStateWithLifecycle()
    val adaptState by adaptPlanViewModel.uiState.collectAsStateWithLifecycle()
    val checkInState by checkInViewModel.uiState.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableStateOf(AppTab.PLAN) }

    AdaptiveTrainingTheme {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                AdaptiveBottomBar(
                    selectedTab = selectedTab,
                    onSelectTab = { selectedTab = it },
                )
            },
        ) { innerPadding ->
            Surface(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                color = MaterialTheme.colorScheme.background,
            ) {
                when (selectedTab) {
                    AppTab.PLAN ->
                        WeeklyPlanScreen(
                            uiState = weeklyPlanState,
                            onIntent = weeklyPlanViewModel::onIntent,
                            onNavigateToAdapt = { selectedTab = AppTab.ADAPT },
                            onNavigateToCheckIn = { selectedTab = AppTab.CHECK_IN },
                        )

                    AppTab.ADAPT ->
                        AdaptPlanScreen(
                            uiState = adaptState,
                            onIntent = adaptPlanViewModel::onIntent,
                            onNavigateToPlan = { selectedTab = AppTab.PLAN },
                        )

                    AppTab.CHECK_IN ->
                        CheckInScreen(
                            uiState = checkInState,
                            onIntent = checkInViewModel::onIntent,
                            onHandoffToAdapt = { suggestedConstraint ->
                                adaptPlanViewModel.onIntent(
                                    AdaptPlanIntent.PrefillFromCheckIn(suggestedConstraint),
                                )
                                selectedTab = AppTab.ADAPT
                            },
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
