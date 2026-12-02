package com.adaptivetraining.presentation

internal object LabelFormatter {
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
}
