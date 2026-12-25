package org.smartiscan.calendar

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.smartiscan.ui.Design

internal class CalendarWeekGrid(context: Context, start: LocalDate, events: List<EventRecord>, onSelect: (LocalDate) -> Unit) : LinearLayout(context) {
    init {
        orientation = HORIZONTAL
        val counts = events.groupingBy { Instant.ofEpochMilli(it.beginMillis).atZone(ZoneId.systemDefault()).toLocalDate() }.eachCount()
        repeat(7) { offset ->
            val date = start.plusDays(offset.toLong())
            addView(TextView(context).apply {
                gravity = Gravity.CENTER
                setTextColor(Color.DKGRAY)
                text = date.dayOfMonth.toString() + if ((counts[date] ?: 0) > 0) "\n·" + counts.getValue(date) else ""
                setOnClickListener { onSelect(date) }
            }, LayoutParams(0, Design.px(context, 180f), 1f))
        }
    }
}
