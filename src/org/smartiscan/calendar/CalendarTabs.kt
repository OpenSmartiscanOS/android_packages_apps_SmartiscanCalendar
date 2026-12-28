package org.smartiscan.calendar

import java.time.LocalDate

internal enum class CalendarMode { MONTH, WEEK, DAY, LIST, SETTINGS, ACCOUNTS }

/** AllInOneActivity compares against the displayed mode, not the queued mode. */
internal class CalendarTabs(
    private val post: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val switch: (CalendarMode, LocalDate) -> Unit
) {
    private var pending: Runnable? = null

    fun tap(current: CalendarMode, target: CalendarMode, date: LocalDate) {
        if (target == current) return
        cancel()
        val change = Runnable {
            pending = null
            switch(target, date)
        }
        pending = change
        post(change, 100L)
    }

    fun cancel() {
        pending?.let(remove)
        pending = null
    }
}
