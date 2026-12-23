package com.medicine.takip

import android.content.Context
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal fun LocalDate.localizedDate(context: Context, pattern: Int? = null): String {
    val locale = context.resources.configuration.locales[0]
    return format(DateTimeFormatter.ofPattern(pattern?.let(context::getString) ?: "d MMMM yyyy", locale))
}

internal fun stockUnitLabel(context: Context, unit: String): String {
    val label = when (unit) {
        "tablet" -> R.string.unit_tablet
        "draje" -> R.string.unit_coated_tablet
        "poşet" -> R.string.unit_sachet
        "Fıss" -> R.string.unit_spray
        "Krem" -> R.string.unit_cream
        "Şurup/Sıvı" -> R.string.unit_liquid
        "Bant" -> R.string.unit_patch
        "Damla" -> R.string.unit_drop
        "Inhaler" -> R.string.unit_inhaler
        else -> return unit
    }
    return context.getString(label)
}
