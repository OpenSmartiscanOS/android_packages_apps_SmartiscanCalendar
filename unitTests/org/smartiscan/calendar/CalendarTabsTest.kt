package org.smartiscan.calendar

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarTabsTest {
    private val december = LocalDate.of(2026, 12, 31)
    private val january = december.plusDays(1)
    private val scheduled = mutableMapOf<Runnable, Long>()
    private val shown = mutableListOf<Pair<CalendarMode, LocalDate>>()
    private var now = 0L
    private val tabs = CalendarTabs({ task, delay -> scheduled[task] = now + delay },
        { scheduled.remove(it) }, { mode, date -> shown.add(mode to date) })

    private fun advance(ms: Long) {
        now += ms
        for (task in scheduled.filterValues { it <= now }.keys) {
            scheduled.remove(task)
            task.run()
        }
    }

    @Test fun ignoresDisplayedMonthWithoutDroppingPendingWeek() {
        tabs.tap(CalendarMode.MONTH, CalendarMode.MONTH, december)
        assertTrue(scheduled.isEmpty())
        tabs.tap(CalendarMode.MONTH, CalendarMode.WEEK, december)
        advance(99)
        tabs.tap(CalendarMode.MONTH, CalendarMode.MONTH, january)
        assertTrue(shown.isEmpty())
        advance(1)
        assertEquals(listOf(CalendarMode.WEEK to december), shown)
    }

    @Test fun lastDifferentTabRestartsDelayAndCapturesDate() {
        tabs.tap(CalendarMode.WEEK, CalendarMode.DAY, december)
        advance(60)
        tabs.tap(CalendarMode.WEEK, CalendarMode.MONTH, january)
        advance(99)
        assertTrue(shown.isEmpty())
        advance(1)
        assertEquals(listOf(CalendarMode.MONTH to january), shown)
    }

    @Test fun doubleTapPendingTabAndLeave() {
        tabs.tap(CalendarMode.DAY, CalendarMode.WEEK, december)
        advance(70)
        tabs.tap(CalendarMode.DAY, CalendarMode.WEEK, december)
        advance(50)
        tabs.cancel()
        advance(100)
        assertTrue(shown.isEmpty())
    }
}
