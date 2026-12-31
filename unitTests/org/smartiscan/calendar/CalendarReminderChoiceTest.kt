package org.smartiscan.calendar

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarReminderChoiceTest {
    @Test fun absentReminderStartsDisabledAtNine() {
        val choice = CalendarReminderChoice(null)
        assertEquals(0, choice.selected)
        assertFalse(choice.canSetTime)
        assertNull(choice.minutes)
        assertEquals("上午9:00", choice.formattedTime(false))
        assertEquals("09:00", choice.formattedTime(true))
        choice.select(1)
        assertTrue(choice.canSetTime)
        assertEquals(-540, choice.minutes)
    }

    @Test fun timeCarriesAcrossChoicesWithoutCommittingNone() {
        val choice = CalendarReminderChoice(null)
        choice.select(2)
        choice.setTime(13, 15)
        assertEquals(645, choice.minutes)
        assertEquals("下午1:15", choice.formattedTime(false))
        assertEquals("13:15", choice.formattedTime(true))
        choice.select(0)
        assertFalse(choice.canSetTime)
        assertNull(choice.minutes)
        choice.select(4)
        assertEquals(9285, choice.minutes)
        assertEquals("1 周前", CalendarReminderChoice.caption(choice.minutes))
    }

    @Test fun existingReminderRestoresExactOffsetAndCustomIntervals() {
        for (minutes in listOf(-1439, -721, -1, 0, 1, 1439, 1440, 1640, 2880, 2881, 8640, 8641, 10080, 20160)) {
            val choice = CalendarReminderChoice(minutes)
            assertEquals(minutes, choice.minutes)
            assertEquals(choice.choices[choice.selected], CalendarReminderChoice.caption(minutes))
        }
    }

    @Test fun allDayReminderRetainsWallClockTimeAcrossDstTransitions() {
        val zone = ZoneId.of("America/Los_Angeles")
        val spring = LocalDate.of(2027, 3, 14)
        val fall = LocalDate.of(2027, 11, 7)
        val cases = listOf(
            Triple(spring, -540, "2027-03-14T16:00:00Z"),
            Triple(spring.plusDays(1), 900, "2027-03-14T16:00:00Z"),
            Triple(fall, -540, "2027-11-07T17:00:00Z"),
            Triple(fall.plusDays(1), 900, "2027-11-07T17:00:00Z")
        )
        for ((date, minutes, expected) in cases) {
            assertEquals(Instant.parse(expected).toEpochMilli(), CalendarReminderChoice.triggerAt(date, minutes, zone))
        }
    }
}
