package org.smartiscan.calendar

import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarAgendaLayoutTest {
    @Test fun firstCardMatchesTheObservedDecemberViewport() {
        assertEquals(1116, 1088 + agendaTopMargin(true))
    }
    @Test fun followingCardKeepsTheA11Gap() {
        assertEquals(1249, 1088 + agendaTopMargin(true) + 120 + agendaTopMargin(false))
    }
    @Test fun weatherAndEventRowsUseTheSameSpacing() {
        val top = 1088 + agendaTopMargin(true)
        val afterWeather = top + 120 + agendaTopMargin(false)
        val afterEvent = afterWeather + 120 + agendaTopMargin(false)
        assertEquals(133, afterWeather - top)
        assertEquals(133, afterEvent - afterWeather)
    }
    @Test fun weekViewportUsesTheSameDesignOffsets() {
        assertEquals(528, 500 + agendaTopMargin(true))
        assertEquals(661, 500 + agendaTopMargin(true) + 120 + agendaTopMargin(false))
    }
}
