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

internal class CalendarDayTimeline(context: Context, date: LocalDate, events: List<EventRecord>, onEvent: (EventRecord) -> Unit) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        val dayEvents = events.filter { Instant.ofEpochMilli(it.beginMillis).atZone(ZoneId.systemDefault()).toLocalDate() == date }
        for (hour in 0 until 24) {
            val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(TextView(context).apply {
                text = String.format("%02d:00", hour)
                setTextColor(Color.GRAY)
                gravity = Gravity.CENTER
            }, LayoutParams(Design.px(context, 130f), Design.px(context, 72f)))
            dayEvents.filter { Instant.ofEpochMilli(it.beginMillis).atZone(ZoneId.systemDefault()).hour == hour }.forEach { event ->
                row.addView(TextView(context).apply {
                    text = event.title
                    setTextColor(Color.DKGRAY)
                    setOnClickListener { onEvent(event) }
                }, LayoutParams(0, Design.px(context, 72f), 1f))
            }
            addView(row, LayoutParams(LayoutParams.MATCH_PARENT, Design.px(context, 72f)))
        }
    }
}
