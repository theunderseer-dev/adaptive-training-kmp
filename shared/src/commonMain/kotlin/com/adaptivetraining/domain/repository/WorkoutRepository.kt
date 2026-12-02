package com.adaptivetraining.domain.repository

import com.adaptivetraining.domain.model.ActiveAdaptationContext
import com.adaptivetraining.domain.model.CheckInEntry
import com.adaptivetraining.domain.model.Exercise
import com.adaptivetraining.domain.model.PlanAdaptationDiff
import com.adaptivetraining.domain.model.WeeklyPlan
import kotlinx.coroutines.flow.Flow

interface WorkoutRepository {
    fun observeActivePlan(): Flow<WeeklyPlan>

    fun observeAdaptationContext(): Flow<ActiveAdaptationContext?>

    suspend fun getExerciseCatalog(): List<Exercise>

    suspend fun findSafeAlternatives(
        excludedContraindications: Set<String>,
        targetPattern: String? = null,
    ): List<Exercise>

    suspend fun getActivePlan(): WeeklyPlan

    suspend fun getAdaptationContext(): ActiveAdaptationContext?

    suspend fun saveActivePlan(plan: WeeklyPlan)

    suspend fun applyAdaptation(diff: PlanAdaptationDiff)

    suspend fun resetToDefaultPlan(): WeeklyPlan

    suspend fun getCheckInHistory(): List<CheckInEntry>

    suspend fun recordCheckIn(entry: CheckInEntry)
}
