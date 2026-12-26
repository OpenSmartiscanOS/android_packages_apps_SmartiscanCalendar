package org.smartiscan.calendar.tests

import org.smartiscan.ui.SolarCalendar
import java.time.LocalDate

class SolarTest : android.test.InstrumentationTestCase() {
    fun testTerms() {
        val date = LocalDate.of(2026,12,24)
        assertEquals("庚子", SolarCalendar.getMonthName(date))
        assertEquals("壬申", SolarCalendar.getDayName(date))
        assertEquals("寒露", SolarCalendar.getSolarTerm(LocalDate.of(2026,10,8)))
        assertEquals("霜降", SolarCalendar.getSolarTerm(LocalDate.of(2026,10,23)))
        for (year in 1901..2050) {
            val day = LocalDate.of(year,1,1)
            assertEquals(24,(1..day.lengthOfYear()).count { SolarCalendar.getSolarTerm(day.withDayOfYear(it))!=null })
        }
        assertNull(SolarCalendar.getSolarTerm(LocalDate.of(2051,1,1)))
    }
}
