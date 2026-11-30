package com.adaptivetraining.domain.fixture

import com.adaptivetraining.domain.model.WeeklyPlan
import com.adaptivetraining.domain.model.WorkoutDay
import com.adaptivetraining.domain.model.WorkoutItem

object DefaultWeeklyPlanFixture {
    const val DEFAULT_PLAN_ID = "default_4_day_foundation"
    private const val FOUR_SETS = 4
    private const val THREE_SETS = 3
    private const val TWO_SETS = 2

    fun create(): WeeklyPlan =
        WeeklyPlan(
            id = DEFAULT_PLAN_ID,
            weekLabel = "Week 1 · Strength & Mobility Foundation",
            days =
                listOf(
                    mondaySession(),
                    tuesdaySession(),
                    thursdaySession(),
                    saturdaySession(),
                ),
        )

    private fun mondaySession(): WorkoutDay =
        WorkoutDay(
            dayOfWeek = "Monday",
            title = "Upper Push & Core Stability",
            items =
                listOf(
                    WorkoutItem(
                        exerciseId = "barbell_bench_press",
                        sets = FOUR_SETS,
                        reps = "6-8",
                        notes = "Controlled eccentric, 2 reps in reserve",
                    ),
                    WorkoutItem(
                        exerciseId = "standing_barbell_overhead_press",
                        sets = THREE_SETS,
                        reps = "8-10",
                        notes = "Brace ribs down, full lockout",
                    ),
                    WorkoutItem(
                        exerciseId = "dumbbell_lateral_raise",
                        sets = THREE_SETS,
                        reps = "12-15",
                    ),
                    WorkoutItem(
                        exerciseId = "forearm_plank",
                        sets = THREE_SETS,
                        reps = "45s",
                    ),
                ),
        )

    private fun tuesdaySession(): WorkoutDay =
        WorkoutDay(
            dayOfWeek = "Tuesday",
            title = "Lower Strength & Hinge",
            items =
                listOf(
                    WorkoutItem(
                        exerciseId = "barbell_back_squat",
                        sets = FOUR_SETS,
                        reps = "6-8",
                        notes = "Full controlled depth",
                    ),
                    WorkoutItem(
                        exerciseId = "romanian_deadlift_dumbbell",
                        sets = THREE_SETS,
                        reps = "8-10",
                    ),
                    WorkoutItem(
                        exerciseId = "bulgarian_split_squat",
                        sets = THREE_SETS,
                        reps = "10/leg",
                    ),
                    WorkoutItem(
                        exerciseId = "dead_bug",
                        sets = THREE_SETS,
                        reps = "10/side",
                    ),
                ),
        )

    private fun thursdaySession(): WorkoutDay =
        WorkoutDay(
            dayOfWeek = "Thursday",
            title = "Upper Pull & Scapular Control",
            items =
                listOf(
                    WorkoutItem(
                        exerciseId = "pull_up",
                        sets = FOUR_SETS,
                        reps = "6-8",
                    ),
                    WorkoutItem(
                        exerciseId = "bent_over_barbell_row",
                        sets = FOUR_SETS,
                        reps = "8-10",
                    ),
                    WorkoutItem(
                        exerciseId = "band_pull_apart",
                        sets = THREE_SETS,
                        reps = "15-20",
                    ),
                    WorkoutItem(
                        exerciseId = "pallof_press_band",
                        sets = THREE_SETS,
                        reps = "12/side",
                    ),
                ),
        )

    private fun saturdaySession(): WorkoutDay =
        WorkoutDay(
            dayOfWeek = "Saturday",
            title = "Full-Body Conditioning & Mobility",
            items =
                listOf(
                    WorkoutItem(
                        exerciseId = "conventional_deadlift",
                        sets = THREE_SETS,
                        reps = "5",
                        notes = "Crisp bar speed, reset each rep",
                    ),
                    WorkoutItem(
                        exerciseId = "goblet_squat",
                        sets = THREE_SETS,
                        reps = "10-12",
                    ),
                    WorkoutItem(
                        exerciseId = "standard_pushup",
                        sets = THREE_SETS,
                        reps = "12-15",
                    ),
                    WorkoutItem(
                        exerciseId = "thoracic_open_book",
                        sets = TWO_SETS,
                        reps = "8/side",
                    ),
                ),
        )
}
