package com.adaptivetraining.presentation

import com.adaptivetraining.domain.model.Exercise

internal object LabelFormatter {
    private val SNAKE_ID_REGEX = Regex("\\b[a-z][a-z0-9_]*\\b")

    fun formatTag(rawTag: String): String =
        rawTag
            .trim()
            .split('_', '-', ' ')
            .filter(String::isNotEmpty)
            .joinToString(" ") { word ->
                word.lowercase().replaceFirstChar(Char::titlecase)
            }

    fun formatMuscleList(muscles: List<String>): String =
        muscles
            .map(::formatTag)
            .filter(String::isNotEmpty)
            .joinToString(" · ")

    fun humanizeExerciseIds(
        rawText: String,
        catalogById: Map<String, Exercise>,
    ): String {
        if (rawText.isBlank() || catalogById.isEmpty()) {
            return rawText
        }
        return SNAKE_ID_REGEX.replace(rawText) { match ->
            catalogById[match.value]?.name ?: match.value
        }
    }
}
