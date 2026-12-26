package org.smartiscan.calendar.clocktests

import android.net.Uri
import java.time.LocalDate
import java.util.Calendar


class HolidayTest : android.test.InstrumentationTestCase() {
    fun testClockProvider() {
        val ctx = instrumentation.targetContext
        assertEquals("org.smartiscan.clock", ctx.packageName)
        val api = Class.forName("org.smartiscan.clock.data.HolidayCalendar")
        val clock = api.getField("INSTANCE").get(null)
        val read = api.methods.single { it.name == "getDayType" }
        val fires = api.methods.single { it.name == "shouldFireOnDay" }
        for ((day, type) in listOf("2008-02-02" to 2, "2015-09-03" to 1, "2019-05-04" to 1, "2020-02-02" to 1, "2027-02-06" to 1, "2027-01-31" to 2, "2026-01-01" to 1, "2026-01-04" to 2, "2026-01-05" to 0, "2033-12-22" to -1)) {
            val date = LocalDate.parse(day)
            val uri = Uri.parse("content://org.smartiscan.calendar.holidays/julianday/" + (2440588 + date.toEpochDay()))
            ctx.contentResolver.query(uri, arrayOf("holidayType", "isHoliday"), null, null, null)!!.use {
                assertTrue(it.moveToFirst())
                assertEquals(type.coerceAtLeast(0), it.getInt(0))
                assertEquals(type.compareTo(0), it.getInt(1))
            }
            val cal = Calendar.getInstance().apply { set(date.year, date.monthValue-1, date.dayOfMonth) }
            assertEquals(listOf("NORMAL", "HOLIDAY", "MAKEUP_WORKDAY")[type.coerceAtLeast(0)], read.invoke(clock, ctx, cal).toString())
            if (type > 0) assertEquals(type == 2, fires.invoke(clock, ctx, cal, 31, true))
        }
    }
}
