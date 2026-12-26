package org.smartiscan.calendar.tests

import java.time.LocalDate
import java.time.ZoneId
import org.smartiscan.calendar.EventRecord
import org.smartiscan.calendar.daySlots

class DayLayoutTest : android.test.InstrumentationTestCase() {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val date = LocalDate.of(2027, 2, 10)
    private val midnight = date.atStartOfDay(zone).toInstant().toEpochMilli()
    private fun event(start: Int, end: Int) = EventRecord(start.toLong(), 1, "test", midnight + start * 60000L,
        midnight + end * 60000L, false, null, "", "", zone.id, null)

    fun testOverlapAndReuse() {
        val slots = daySlots(listOf(event(600,620), event(540,660), event(570,600), event(585,645), event(660,690)), date, zone)
        assertEquals(listOf(0,1,2,1,0), slots.map { it.column })
        assertEquals(listOf(3,3,3,3,1), slots.map { it.columns })
    }

    fun testMidnightAndShortEvents() {
        val slots = daySlots(listOf(event(-60,0), event(-45,1), event(1,2), event(1439,1480),
            event(1440,1500), event(50,60).copy(allDay = true)), date, zone)
        assertEquals(listOf(0,1,1439), slots.map { it.start })
        assertEquals(listOf(1,2,1440), slots.map { it.end })
        assertTrue(slots.all { it.columns == 1 })
    }
}
