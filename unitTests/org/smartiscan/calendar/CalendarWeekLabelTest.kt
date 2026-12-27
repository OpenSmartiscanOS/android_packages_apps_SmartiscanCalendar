package org.smartiscan.calendar

import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarWeekLabelTest {
    @Test fun turnOfYearWithSundayStart() {
        checkLabel("2026-12-27", DayOfWeek.SUNDAY, "2027年1月第1周", "2027年第1周")
        checkLabel("2027-01-02", DayOfWeek.SUNDAY, "2027年1月第1周", "2027年第1周")
    }

    @Test fun changingFirstDayChangesWhichWeekContainsTheDate() {
        checkLabel("2026-12-27", DayOfWeek.MONDAY, "2026年12月第4周", "2026年第52周")
        checkLabel("2026-12-28", DayOfWeek.MONDAY, "2027年1月第1周", "2027年第1周")
    }

    @Test fun midpointDeterminesMonthAtOrdinaryBoundary() {
        checkLabel("2026-10-31", DayOfWeek.MONDAY, "2026年10月第5周", "2026年第44周")
        checkLabel("2026-11-01", DayOfWeek.MONDAY, "2026年10月第5周", "2026年第44周")
        checkLabel("2026-11-01", DayOfWeek.SUNDAY, "2026年11月第1周", "2026年第45周")
    }

    private fun checkLabel(date: String, firstDay: DayOfWeek, month: String, year: String) {
        assertEquals(month, CalendarWeekLabel.format(LocalDate.parse(date), firstDay, false))
        assertEquals(year, CalendarWeekLabel.format(LocalDate.parse(date), firstDay, true))
    }
}
