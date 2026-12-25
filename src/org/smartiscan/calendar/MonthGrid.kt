package org.smartiscan.calendar

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import org.smartiscan.sdk.theme.ThemeManager
import org.smartiscan.ui.Design
import org.smartiscan.ui.Fonts
import org.smartiscan.ui.SolarCalendar

internal class MonthGrid(context: Context, selected: LocalDate, choose: (LocalDate) -> Unit) : LinearLayout(context) {
    private val theme = ThemeManager.from(context)
    private fun px(value: Int) = Design.px(context, value.toFloat())
    private fun color(name: String, fallback: Int) = theme.getColor("app.calendar." + name, fallback)
    private fun label(value: String, size: Float, tint: Int) = TextView(context).apply {
        text = value
        gravity = Gravity.CENTER
        setTextColor(tint)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, Design.textPx(context, size))
        typeface = Fonts.typeface(context, Fonts.WEIGHT_MEDIUM)
        includeFontPadding = false
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(0xfffbfbfb.toInt())
        setPadding(px(30), 0, px(30), px(31))
        val first = selected.withDayOfMonth(1)
        val offset = first.dayOfWeek.value % 7
        val start = first.minusDays(offset.toLong())
        val ink = 0xff666666.toInt()
        val faded = color("month_day_number_other", 0xffc4c4c4.toInt())
        val lunarInk = color("month_lunar_color", 0xffb1b4ba.toInt())
        val rest = color("holiday_icon_green", 0xff79ad31.toInt())
        val work = color("holiday_icon_red", 0xffd44d44.toInt())
        for (row in -1 until (offset + first.lengthOfMonth() + 6) / 7) {
            val strip = LinearLayout(context)
            addView(strip, LayoutParams.MATCH_PARENT, px(if (row < 0) 80 else 147))
            for (column in 0..6) {
                val slot = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
                if (row < 0) {
                    strip.addView(label("周" + "日一二三四五六"[column], 30f, ink), slot)
                    continue
                }
                val date = start.plusDays((row * 7 + column).toLong())
                val active = date == selected
                val current = date.month == selected.month
                val lunar = lunarDate(date)
                val subtitle = SolarCalendar.getSolarTerm(date) ?: lunar?.let {
                    if (it.day == 1) it.monthName else it.dayName
                }.orEmpty()
                val marker = when (HolidayData.type(date)) { 1 -> "休"; 2 -> "班"; else -> "" }
                val cell = LinearLayout(context).apply {
                    orientation = VERTICAL
                    background = if (active) theme.getDrawable("app.calendar.calendar_month_view_day_focused") else null
                    if (background == null) background = GradientDrawable().apply {
                        setColor(if (active) 0xff527beb.toInt() else if (current) Color.WHITE else 0xfffafafa.toInt())
                        setStroke(px(1), 0xffe7e8ea.toInt())
                    }
                    setPadding(0, 0, 0, 0)
                    contentDescription = date.toString() + " " + subtitle + marker
                    isSelected = active
                    addView(label(marker, 18f, if (active) Color.WHITE else if (marker == "休") rest else work).apply {
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        setPadding(px(14), 0, 0, 0)
                    }, LayoutParams.MATCH_PARENT, px(41))
                    addView(label(date.dayOfMonth.toString(), 48f, if (active) Color.WHITE else if (current) ink else faded), LayoutParams.MATCH_PARENT, px(63))
                    addView(label(subtitle, 20f, if (active) Color.WHITE else if (current) lunarInk else faded), LayoutParams.MATCH_PARENT, px(34))
                    if (date.year in 1900..2050) setOnClickListener { choose(date) }
                }
                strip.addView(cell, slot)
            }
        }
    }
}
