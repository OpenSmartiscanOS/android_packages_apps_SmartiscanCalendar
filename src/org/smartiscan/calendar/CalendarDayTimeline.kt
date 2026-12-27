package org.smartiscan.calendar

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.*
import java.time.*
import org.smartiscan.sdk.theme.ThemeManager
import org.smartiscan.ui.Design

internal class CalendarDayTimeline(context: Context, private val date: LocalDate, events: List<EventRecord>,
    private val zone: ZoneId, weather: String?, private val onEvent: (EventRecord) -> Unit) : LinearLayout(context) {
    private val theme = ThemeManager.from(context)
    private fun px(n: Int) = Design.px(context, n.toFloat())
    private fun title(value: String, color: Int) = TextView(context).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_PX, Design.textPx(context, 30f))
        setTextColor(color)
        gravity = Gravity.CENTER_VERTICAL
        includeFontPadding = false
        paint.isFakeBoldText = true
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }
    private fun card(item: EventRecord) = title(item.title, CalendarInk.forColor(item.color).text).apply {
        setOnClickListener { onEvent(item) }
    }
    private fun header(all: List<EventRecord>, weather: String?): View {
        val rows = LinearLayout(context).apply { orientation = VERTICAL }
        weather?.let { rows.addView(title(it, Color.GRAY).apply { setPadding(px(18),0,0,0) }, MATCH_PARENT, px(91)) }
        for (item in all) {
            rows.addView(card(item).apply {
                background = CalendarInk.forColor(item.color).card(context, true)
                setPadding(px(18), 0, px(12), 0)
            }, LayoutParams(MATCH_PARENT, px(86)).apply { bottomMargin = px(5) })
        }
        return FrameLayout(context).apply {
            setBackgroundColor(0xfffcfcfc.toInt())
            addView(title("全天", 0xffababab.toInt()).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(px(150),px(96)).apply { leftMargin = px(24) })
            addView(ScrollView(context).apply { addView(rows) }, FrameLayout.LayoutParams(MATCH_PARENT,px(91)).apply {
                setMargins(px(172), px(5), px(5), 0)
            })
            addView(View(context).apply {
                background = theme.getDrawable("app.calendar.day_view_allday_header") ?: GradientDrawable().apply {
                    colors = intArrayOf(0xffeeeeee.toInt(),0xfffdfdfd.toInt(),0xffdddddd.toInt())
                }
            }, FrameLayout.LayoutParams(MATCH_PARENT,px(32),Gravity.BOTTOM))
            for (y in listOf(109,116)) addView(View(context).apply { setBackgroundColor(0xffdddddd.toInt()) },
                FrameLayout.LayoutParams(px(44),px(2),Gravity.CENTER_HORIZONTAL).apply { topMargin = px(y) })
        }
    }

    private fun yAt(minute: Int) = px(36 + minute * 160 / 60)
    private inner class Grid(context: Context, slots: List<DaySlot>) : FrameLayout(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.RIGHT }
        private val use24HourTime = DateFormat.is24HourFormat(context)
        private val dashed = DashPathEffect(floatArrayOf(px(6).toFloat(),px(8).toFloat()),0f)
        private val line = theme.getDrawable("app.calendar.day_view_timeline")
        private val red = theme.getColor("app.calendar.day_view_timeline_color",0xffda5c5c.toInt())
        private val fills = slots.map { CalendarInk.forColor(it.event.color).card(context, true) }
        init {
            setWillNotDraw(false)
            for (slot in slots) {
                val left = 172 + 849 * slot.column / slot.columns
                val right = 172 + 849 * (slot.column + 1) / slot.columns
                val top = yAt(slot.start) + px(2)
                val height = maxOf(px(36), yAt(slot.end) - px(3) - top)
                addView(card(slot.event).apply {
                    gravity = Gravity.TOP
                    setPadding(px(18), minOf(px(15), maxOf(0, (height - px(36)) / 2)), px(8), 0)
                }, FrameLayout.LayoutParams(maxOf(1,px(right - left - 6)), height).apply {
                    leftMargin = px(left)
                    topMargin = minOf(top, yAt(1440) - height)
                })
            }
        }
        override fun onMeasure(w: Int, h: Int) {
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(yAt(1440) + px(117), MeasureSpec.EXACTLY))
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            for (i in 0..47) {
                val y = yAt(i * 30).toFloat()
                paint.color = 0xffdedede.toInt()
                paint.pathEffect = if (i % 2 == 1) dashed else null
                canvas.drawLine(px(201).toFloat(),y,width.toFloat(),y,paint)
                if (i % 2 == 0) {
                    val hour = i / 2
                    paint.color = 0xffababab.toInt()
                    paint.typeface = Typeface.DEFAULT_BOLD
                    paint.textSize = px(30).toFloat()
                    val baseline = y + px(5)
                    val time = if (use24HourTime) hour else (hour + 11) % 12 + 1
                    val right = if (use24HourTime) 131 else 99
                    canvas.drawText("$time:00", px(right).toFloat(), baseline, paint)
                    if (!use24HourTime) {
                        paint.textSize = px(15).toFloat()
                        canvas.drawText(if (hour < 12) "上午" else "下午", px(131).toFloat(), baseline - px(8), paint)
                    }
                }
            }
            // A11 extends the fill to the right edge but lays titles out in separate columns.
            fills.forEachIndexed { i, fill ->
                val child = getChildAt(i)
                fill.setBounds(child.left, child.top, width - px(5), child.bottom)
                fill.draw(canvas)
            }
        }
        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            val now = ZonedDateTime.now(zone)
            if (date != now.toLocalDate()) return
            val y = yAt(now.hour * 60 + now.minute)
            if (line != null) {
                line.setBounds(px(151), y - px(9), width, y + px(9))
                line.draw(canvas)
            } else {
                paint.color = red
                paint.pathEffect = null
                canvas.drawCircle(px(159).toFloat(),y.toFloat(),px(7).toFloat(),paint)
                canvas.drawRect(px(159).toFloat(),y.toFloat(),width.toFloat(),(y + px(2)).toFloat(),paint)
            }
            postInvalidateDelayed(60000L - System.currentTimeMillis() % 60000L)
        }
    }
    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(0xfff5f5f5.toInt())
            setStroke(px(2),0xffdddddd.toInt())
        }
        setPadding(px(1),px(2),px(1),px(2))
        val allDay = events.filter { it.allDay }
        if (allDay.isNotEmpty() || !weather.isNullOrBlank()) {
            addView(header(allDay, weather), MATCH_PARENT, px(128))
        }
        val scroll = ScrollView(context).apply {
            addView(Grid(context, daySlots(events,date,zone)))
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = false
        }
        addView(scroll, LayoutParams(MATCH_PARENT,0,1f))
        scroll.post {
            val first = (LocalTime.now(zone).hour - 1).coerceIn(0,14)
            scroll.scrollTo(0, if (first == 0) 0 else yAt(first * 60) + px(33))
        }
    }
}
