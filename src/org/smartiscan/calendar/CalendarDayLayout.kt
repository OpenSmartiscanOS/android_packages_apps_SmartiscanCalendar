package org.smartiscan.calendar

import java.time.LocalDate
import java.time.ZoneId

/** Wall minutes on the displayed date, with an exclusive end. */
data class DaySlot(val event: EventRecord, val start: Int, val end: Int, val column: Int, val columns: Int)

fun daySlots(events: List<EventRecord>, date: LocalDate, zone: ZoneId): List<DaySlot> {
    fun minute(time: Long): Int {
        val local = time.inZone(zone)
        return when {
            local.toLocalDate() < date -> 0
            local.toLocalDate() > date -> 1440
            else -> local.hour * 60 + local.minute
        }
    }
    val slots = events.filter { !it.allDay && it.occursOn(date, zone) }.map {
        val start = minute(it.beginMillis)
        DaySlot(it, start, maxOf(start + 1, minute(it.endMillis)), 0, 1)
    }.sortedWith(compareBy<DaySlot> { it.start }.thenByDescending { it.end }).toMutableList()
    var next = 0
    while (next < slots.size) {
        val first = next
        var limit = slots[first].end
        val ends = mutableListOf<Int>()
        // Keep a common width through a chain of overlaps, reusing the leftmost free column.
        while (next < slots.size && slots[next].start < limit) {
            val slot = slots[next]
            limit = maxOf(limit, slot.end)
            val free = ends.indexOfFirst { it <= slot.start }
            val column = if (free == -1) ends.size else free
            if (free == -1) ends.add(slot.end) else ends[column] = slot.end
            slots[next++] = slot.copy(column = column)
        }
        for (i in first until next) slots[i] = slots[i].copy(columns = ends.size)
    }
    return slots
}
