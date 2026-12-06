package com.medicine.takip

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource

@Composable
internal fun MedicineTheme(content: @Composable () -> Unit) {
    val primary = colorResource(R.color.medicine_primary)
    val background = colorResource(R.color.medicine_background)
    val scheme = if (isSystemInDarkTheme()) {
        darkColorScheme(
            primary = primary, onPrimary = Color(0xFF00382C),
            primaryContainer = Color(0xFF104D40), onPrimaryContainer = Color(0xFFA0F2DB),
            secondary = Color(0xFFAACCC0), secondaryContainer = Color(0xFF224D41),
            onSecondaryContainer = Color(0xFFC0EBDD),
            background = background, onBackground = Color(0xFFE1EBE5),
            surface = Color(0xFF18231F), onSurface = Color(0xFFE1EBE5),
            surfaceVariant = Color(0xFF31443D), onSurfaceVariant = Color(0xFFB9CEC4),
            outline = Color(0xFF82998F), outlineVariant = Color(0xFF3E554B),
            surfaceTint = primary
        )
    } else {
        lightColorScheme(
            primary = primary, background = background, surface = Color.White,
            secondaryContainer = Color(0xFFD9EEE5), onSecondaryContainer = Color(0xFF12493D),
            surfaceTint = primary
        )
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
