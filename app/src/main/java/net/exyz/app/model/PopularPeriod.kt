package net.exyz.app.model

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

internal enum class PopularScale { DAY, WEEK, MONTH }

internal data class PopularPeriod(
    val date: LocalDate = siteToday(),
    val scale: PopularScale = PopularScale.DAY,
) {
    val start: LocalDate get() = when (scale) {
        PopularScale.DAY -> date
        PopularScale.WEEK -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        PopularScale.MONTH -> date.withDayOfMonth(1)
    }

    fun shift(amount: Long): PopularPeriod = copy(date = when (scale) {
        PopularScale.DAY -> date.plusDays(amount)
        PopularScale.WEEK -> date.plusWeeks(amount)
        PopularScale.MONTH -> date.plusMonths(amount)
    })

    companion object {
        fun siteToday(): LocalDate = LocalDate.now(ZoneId.of("America/New_York"))
    }
}
