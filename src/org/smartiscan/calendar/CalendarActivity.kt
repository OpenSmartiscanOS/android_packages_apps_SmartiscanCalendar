package org.smartiscan.calendar

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.TextView
import android.util.TypedValue
import java.time.LocalDate
import java.util.Calendar
import org.smartiscan.sdk.theme.ThemeManager
import org.smartiscan.ui.Design
import org.smartiscan.ui.PageBackground
import org.smartiscan.ui.widget.LunarDate
import org.smartiscan.ui.widget.TitleBar

class CalendarActivity : Activity() {
    private val themes by lazy { ThemeManager.from(this) }
    private val listener = ThemeManager.ThemeListener { render() }
    private val repository by lazy { CalendarRepository(this) }
    private var selected = LocalDate.now()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        state?.let { selected = LocalDate.ofEpochDay(it.getLong("date")) }
        window.decorView.windowInsetsController?.setSystemBarsAppearance(
            android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
            android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
        )
    }

    override fun onStart() {
        super.onStart()
        themes.addListener(mainExecutor, listener)
        render()
    }

    override fun onStop() {
        themes.removeListener(listener)
        super.onStop()
    }

    override fun onSaveInstanceState(state: Bundle) {
        state.putLong("date", selected.toEpochDay())
        super.onSaveInstanceState(state)
    }

    private fun render() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = PageBackground.create(context)
            setPadding(0, 0, 0, 0)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        val bar = TitleBar(this).apply {
            setTitle(selected.year.toString() + "年" + selected.monthValue + "月")
            addLeftView(label("‹", 58f).apply { setOnClickListener { move(-1) } })
            addRightView(label("›", 58f).apply { setOnClickListener { move(1) } })
        }
        root.addView(bar, MATCH_PARENT, Design.px(this, 120f))
        root.addView(MonthGrid(this, selected) { date ->
            selected = date
            render()
        })
        val lunar = lunarDate(selected)
        val eventCount = runCatching { repository.eventsForDay(selected).size }.getOrDefault(0)
        val summary = listOfNotNull(lunar?.yearName?.plus("年"), lunar?.monthName, lunar?.dayName)
            .plus(if (eventCount == 0) null else "$eventCount 个日程")
            .joinToString(" ")
        root.addView(label(summary, 30f), MATCH_PARENT, Design.px(this, 120f))
        root.addView(label("今天", 36f).apply {
            setOnClickListener { selected = LocalDate.now(); render() }
        }, MATCH_PARENT, Design.px(this, 120f))
        setContentView(root)
    }

    private fun label(value: String, size: Float) = TextView(this).apply {
        text = value
        gravity = Gravity.CENTER
        minWidth = Design.px(context, 90f)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, Design.textPx(context, size))
    }

    private fun move(months: Long) {
        val next = selected.plusMonths(months)
        if (next.year in 1900..2050) {
            selected = next
            render()
        }
    }
}

internal fun lunarDate(date: LocalDate): LunarDate? {
    if (date < LocalDate.of(1900, 1, 31) || date.year > 2050) return null
    return LunarDate(Calendar.getInstance().apply {
        clear()
        set(date.year, date.monthValue - 1, date.dayOfMonth, 12, 0)
    })
}
