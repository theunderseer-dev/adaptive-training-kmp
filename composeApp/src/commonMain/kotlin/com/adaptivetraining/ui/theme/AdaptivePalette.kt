package com.adaptivetraining.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

object AdaptivePalette {
    val InkPrimary = Color(0xFF111111)
    val InkSecondary = Color(0xFF636366)
    val CanvasBackground = Color(0xFFF5F5F7)
    val CardSurface = Color(0xFFFFFFFF)
    val SubtleFill = Color(0xFFEFEFF4)
    val HairlineBorder = Color(0xFFE5E5EA)

    val AccentSafeBg = Color(0xFFE8F5E9)
    val AccentSafeText = Color(0xFF1B5E20)

    val AccentCautionBg = Color(0xFFFFF4E5)
    val AccentCautionText = Color(0xFF8D4E00)

    val AccentAlertBg = Color(0xFFFDECEA)
    val AccentAlertText = Color(0xFFB3261E)
}

private val AppleInspiredLightColorScheme =
    lightColorScheme(
        primary = AdaptivePalette.InkPrimary,
        onPrimary = Color.White,
        secondary = AdaptivePalette.InkSecondary,
        onSecondary = Color.White,
        background = AdaptivePalette.CanvasBackground,
        onBackground = AdaptivePalette.InkPrimary,
        surface = AdaptivePalette.CardSurface,
        onSurface = AdaptivePalette.InkPrimary,
        surfaceVariant = AdaptivePalette.SubtleFill,
        onSurfaceVariant = AdaptivePalette.InkSecondary,
        outline = AdaptivePalette.HairlineBorder,
        error = AdaptivePalette.AccentAlertText,
        onError = Color.White,
    )

private val AdaptiveShapes =
    Shapes(
        small = RoundedCornerShape(10.dp),
        medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(20.dp),
    )

@Composable
fun AdaptiveTrainingTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AppleInspiredLightColorScheme,
        shapes = AdaptiveShapes,
        content = content,
    )
}
