package org.smartiscan.calendar

import java.time.LocalDate

internal object HolidayData {
    private val days = buildMap<LocalDate, Int> {
        fun schedule(year: Int, breaks: List<IntRange>, work: List<Int>) {
            fun date(value: Int) = LocalDate.of(year, value / 100, value % 100)
            for (period in breaks) {
                var current = date(period.first)
                val last = date(period.last)
                while (current <= last) {
                    check(put(current, 1) == null)
                    current = current.plusDays(1)
                }
            }
            for (value in work) check(put(date(value), 2) == null)
        }
        schedule(2026, listOf(101..103, 215..223, 404..406, 501..505, 619..621, 925..927, 1001..1007),
            listOf(104, 214, 228, 509, 920, 1010))
        schedule(2027, listOf(101..103, 205..213, 403..405, 501..505, 609..609, 915..915, 1001..1007),
            listOf(131, 214, 508, 926, 1009))
    }

    fun type(date: LocalDate): Int = days[date] ?: if (date.year in 2026..2027) 0 else -1
}
