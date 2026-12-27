package org.smartiscan.calendar

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields

internal object CalendarWeekLabel {
    fun format(date: LocalDate, firstDay: DayOfWeek, byYear: Boolean): String {
        val week = WeekFields.of(firstDay, 1)
        val midpoint = date.with(TemporalAdjusters.previousOrSame(firstDay)).plusDays(3)
        val weekOfYear = midpoint.get(week.weekOfWeekBasedYear())
        val weekOfMonth = (midpoint.dayOfMonth - 1) / 7 + 1
        // A11 labels the fifth December week as January week 1.
        val rollsIntoJanuary = midpoint.monthValue == 12 && weekOfMonth == 5
        val month = if (rollsIntoJanuary) 1 else midpoint.monthValue
        val year = if (rollsIntoJanuary) midpoint.year + 1 else midpoint.year
        val number = when {
            rollsIntoJanuary -> 1
            month == 1 -> weekOfYear
            else -> weekOfMonth
        }
        return if (byYear) {
            val labelYear = if (number > weekOfYear) year + 1 else year
            "${labelYear}年第${weekOfYear}周"
        } else {
            "${year}年${month}月第${number}周"
        }
    }
}
