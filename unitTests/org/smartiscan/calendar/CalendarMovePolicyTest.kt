package org.smartiscan.calendar

import org.junit.Assert.*
import org.junit.Test

class CalendarMovePolicyTest {
    @Test fun localCalendarsKeepTheirIds() {
        assertTrue(CalendarMovePolicy.preservesEventId("local-a","LOCAL","local-b","LOCAL"))
    }
    @Test fun sameSyncAccountKeepsItsIds() {
        assertTrue(CalendarMovePolicy.preservesEventId("one@fixture.invalid","fixture","one@fixture.invalid","fixture"))
    }
    @Test fun otherAccountsCreateIndependentRecords() {
        assertFalse(CalendarMovePolicy.preservesEventId("one@fixture.invalid","fixture","two@fixture.invalid","fixture"))
        assertFalse(CalendarMovePolicy.preservesEventId("one","first","one","second"))
        assertFalse(CalendarMovePolicy.preservesEventId("local","LOCAL","one","fixture"))
        assertFalse(CalendarMovePolicy.preservesEventId("one","fixture","local","LOCAL"))
    }
    @Test fun reminderOwnershipFollowsTheTarget() {
        assertEquals(0,CalendarMovePolicy.reminderMethod(1,true))
        assertEquals(0,CalendarMovePolicy.reminderMethod(0,true))
        assertEquals(1,CalendarMovePolicy.reminderMethod(0,false))
        assertEquals(1,CalendarMovePolicy.reminderMethod(1,false))
        assertEquals(2,CalendarMovePolicy.reminderMethod(2,false))
        assertEquals(3,CalendarMovePolicy.reminderMethod(3,true))
    }
    @Test fun bothMarksFollowCalendarAndEventIds() {
        val source=mapOf("star/7/20" to true,"done/7/20" to true,"star/7/21/1234" to true)
        val changes=CalendarMovePolicy.markChanges(source,7,9,mapOf(20L to 40L,21L to 41L))
        assertEquals(mapOf("star/7/20" to null,"star/9/40" to true,"done/7/20" to null,"done/9/40" to true,"star/7/21/1234" to null,"star/9/41/1234" to true),changes)
    }
    @Test fun sameIdsStillMoveTheirCalendarPrefix() {
        assertEquals(mapOf("done/7/20/1234" to null,"done/8/20/1234" to true),CalendarMovePolicy.markChanges(mapOf("done/7/20/1234" to true),7,8,mapOf(20L to 20L)))
    }
    @Test fun unchangedIdentityDoesNotRewriteMarks() {
        assertTrue(CalendarMovePolicy.markChanges(mapOf("star/7/20" to true),7,7,mapOf(20L to 20L)).isEmpty())
    }
    @Test fun detachedOccurrenceBecomesAStandaloneMark() {
        val marks=mapOf("star/7/20/1000" to true,"done/7/20/1000" to true,"star/7/20/2000" to true,"star/7/20" to true)
        val changes=CalendarMovePolicy.markChanges(marks,7,8,mapOf(20L to 40L),1000)
        assertEquals(mapOf("star/7/20/1000" to null,"star/8/40" to true,"done/7/20/1000" to null,"done/8/40" to true),changes)
    }
    @Test fun unrelatedAndMalformedKeysStayUntouched() {
        val state=mapOf("star/8/20" to true,"star/7/22" to true,"other/7/20" to true,"star/7/20/nan" to true,"done/7/20/1/2" to true,"done/7/20" to "private","defaultCalendar" to 7L)
        assertTrue(CalendarMovePolicy.markChanges(state,7,9,mapOf(20L to 40L)).isEmpty())
    }
    @Test fun storedFalseValuesRemainFalse() {
        assertEquals(mapOf("star/7/20" to null,"star/9/40" to false),CalendarMovePolicy.markChanges(mapOf("star/7/20" to false),7,9,mapOf(20L to 40L)))
    }
    @Test fun removedExceptionsLoseOnlyTheirOwnMarks() {
        val values=mapOf("star/7/20" to true,"done/7/20/1000" to true,"star/8/20" to true,"star/7/21" to true)
        assertEquals(setOf("star/7/20","done/7/20/1000"),CalendarMovePolicy.removedMarkKeys(values,7,setOf(20)))
    }
    @Test fun removalDoesNotTouchOtherSettingsOrMalformedKeys() {
        assertTrue(CalendarMovePolicy.removedMarkKeys(mapOf("defaultCalendar" to 20L,"star/7/20/oops" to true,"other/7/20" to true),7,setOf(20)).isEmpty())
    }

}
