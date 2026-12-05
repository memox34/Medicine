package com.medicine.takip

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal val stockUnits = listOf("tablet", "draje", "poşet", "mL","mg","Fıss","Krem","Şurup/Sıvı","Bant","Damla","Inhaler",)

// Store all amounts as thousandths of the selected unit.
internal fun parseQuantity(text: String, unit: String): Long? {
    val input = text.trim().replace(',', '.')
    if (!input.matches(Regex("[0-9]{1,6}(\\.[0-9]{1,3})?"))) return null
    val quantity = input.toBigDecimal().movePointRight(3).longValueExact()
    return quantity.takeIf { unit == "mL" || it % 1000L == 0L }
}

internal fun quantityLabel(quantity: Long): String =
    BigDecimal.valueOf(quantity, 3).stripTrailingZeros().toPlainString().replace('.', ',')

internal data class PlannedUse(val day: Long, val minute: Int)
internal data class StockForecast(val lastCovered: PlannedUse?, val firstShort: PlannedUse?)

internal fun forecastStock(
    plan: Plan, balance: Long, pending: List<Dose>, today: Long, zone: ZoneId
): StockForecast? {
    val doseQuantity = plan.doseQuantity ?: return null
    var remaining = balance.coerceAtLeast(0)
    var lastCovered: PlannedUse? = null
    for (dose in pending.filter { it.planId == plan.id && it.stockQuantity != null }
        .sortedWith(compareBy({ it.reminder(zone) }, { -it.minute }))) {
        val use = dose.snooze?.let {
            val time = Instant.ofEpochMilli(it).atZone(zone)
            PlannedUse(time.toLocalDate().toEpochDay(), time.hour * 60 + time.minute)
        } ?: PlannedUse(dose.day, dose.minute)
        val quantity = checkNotNull(dose.stockQuantity)
        if (remaining < quantity) return StockForecast(lastCovered, use)
        remaining -= quantity
        lastCovered = use
    }

    if (!plan.active) return lastCovered?.let { StockForecast(it, null) }
    val stockDay = plan.stockCheckedAt?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toEpochDay() }
    val firstDay = maxOf(if (plan.manualTracking) (stockDay ?: today) + 1 else today + 2, plan.start)
    val minutes = plan.doseSlots()
    val week = buildList {
        for (day in firstDay until firstDay + 7) {
            val weekday = LocalDate.ofEpochDay(day).dayOfWeek.value - 1
            if (plan.days and (1 shl weekday) != 0) {
                minutes.forEach { add(PlannedUse(day, it)) }
            }
        }
    }
    if (week.isEmpty()) return lastCovered?.let { StockForecast(it, null) }

    fun useAt(index: Long): PlannedUse {
        val use = week[(index % week.size).toInt()]
        return use.copy(day = use.day + index / week.size * 7)
    }

    val fullDoses = remaining / doseQuantity
    val firstShort = useAt(fullDoses)
    val end = plan.end
    if (end != null && firstShort.day > end) {
        val lastFull = if (fullDoses == 0L) lastCovered else useAt(fullDoses - 1)
        if (remaining % doseQuantity == 0L && lastFull != null && lastFull.day <= end) {
            return StockForecast(lastFull, null)
        }
        return if (lastCovered != null || week.first().day <= end) StockForecast(null, null) else null
    }
    if (fullDoses > 0) lastCovered = useAt(fullDoses - 1)
    return StockForecast(lastCovered, firstShort)
}
