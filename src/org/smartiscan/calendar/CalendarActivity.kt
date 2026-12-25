package org.smartiscan.calendar

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.app.AlertDialog
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ScrollView
import android.widget.Toast
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.TextView
import android.util.TypedValue
import java.time.LocalDate
import java.util.Calendar
import java.util.concurrent.Executors
import org.smartiscan.sdk.theme.ThemeManager
import org.smartiscan.ui.Design
import org.smartiscan.ui.PageBackground
import org.smartiscan.ui.widget.LunarDate
import org.smartiscan.ui.widget.TitleBar

class CalendarActivity : Activity() {
    private val themes by lazy { ThemeManager.from(this) }
    private val listener = ThemeManager.ThemeListener { render() }
    private val repository by lazy { CalendarRepository(this) }
    private val calendarExecutor = Executors.newSingleThreadExecutor()
    private var selected = LocalDate.now()
    private var events: List<EventRecord> = emptyList()
    private var loadGeneration = 0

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
        refreshCalendarData()
    }

    override fun onStop() {
        loadGeneration++
        themes.removeListener(listener)
        super.onStop()
    }

    override fun onDestroy() {
        calendarExecutor.shutdownNow()
        super.onDestroy()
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
            selectDate(date)
        })
        val dayHeader = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Design.px(context, 30f), 0, Design.px(context, 30f), 0)
            addView(label(selected.monthValue.toString() + "月" + selected.dayOfMonth + "日", 30f), LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(label("＋", 48f).apply { contentDescription = "新建日程"; setOnClickListener { showEditor(null) } }, Design.px(context, 120f), MATCH_PARENT)
        }
        root.addView(dayHeader, MATCH_PARENT, Design.px(this, 120f))
        if (events.isEmpty()) root.addView(label("没有日程", 28f).apply { setTextColor(0xffa0a0a0.toInt()) }, MATCH_PARENT, Design.px(this, 110f))
        else events.forEach { root.addView(eventRow(it), MATCH_PARENT, Design.px(this, 112f)) }
        val lunar = lunarDate(selected)
        val summary = listOfNotNull(lunar?.yearName?.plus("年"), lunar?.monthName, lunar?.dayName).joinToString(" ")
        root.addView(label(summary, 30f), MATCH_PARENT, Design.px(this, 100f))
        root.addView(label("今天", 36f).apply {
            setOnClickListener { selectDate(LocalDate.now()) }
        }, MATCH_PARENT, Design.px(this, 120f))
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(root, MATCH_PARENT, MATCH_PARENT) })
    }

    private fun eventRow(event: EventRecord): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Design.px(context, 45f), 0, Design.px(context, 30f), 0)
        setBackgroundColor(event.color ?: 0xff527beb.toInt())
        val time = if (event.allDay) "全天" else Instant.ofEpochMilli(event.beginMillis).atZone(ZoneId.of(event.timeZone ?: ZoneId.systemDefault().id)).format(DateTimeFormatter.ofPattern("HH:mm"))
        addView(TextView(context).apply { text = time; setTextColor(0xffffffff.toInt()); gravity = Gravity.CENTER; setTextSize(TypedValue.COMPLEX_UNIT_PX, Design.textPx(context, 25f)) }, Design.px(context, 150f), MATCH_PARENT)
        addView(TextView(context).apply { text = event.title; setTextColor(0xffffffff.toInt()); gravity = Gravity.CENTER_VERTICAL; setTextSize(TypedValue.COMPLEX_UNIT_PX, Design.textPx(context, 30f)); maxLines = 1 }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        contentDescription = event.title
        setOnClickListener { showEditor(event) }
        setOnLongClickListener { deleteEvent(event); true }
    }

    private fun showEditor(existing: EventRecord?) {
        val title = EditText(this).apply { hint = "标题"; setSingleLine(true); setText(existing?.title.orEmpty()) }
        val location = EditText(this).apply { hint = "地点"; setSingleLine(true); setText(existing?.location.orEmpty()) }
        val allDay = CheckBox(this).apply { text = "全天"; isChecked = existing?.allDay ?: false }
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(Design.px(context, 45f), 0, Design.px(context, 45f), 0); addView(title, MATCH_PARENT, Design.px(context, 100f)); addView(location, MATCH_PARENT, Design.px(context, 100f)); addView(allDay, MATCH_PARENT, Design.px(context, 90f)) }
        val dialog = AlertDialog.Builder(this).setTitle(if (existing == null) "新建日程" else "编辑日程").setView(form).setNegativeButton("取消", null).setPositiveButton("完成", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val cleanTitle = title.text.toString().trim()
                if (cleanTitle.isEmpty()) { title.error = "请输入标题"; return@setOnClickListener }
                val base = existing?.beginMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDateTime() } ?: selected.atTime(9, 0)
                val end = existing?.endMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDateTime() } ?: base.plusHours(1)
                val draft = EventDraft(existing?.calendarId ?: 0L, cleanTitle, if (allDay.isChecked) selected.atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli() else base.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), if (allDay.isChecked) selected.plusDays(1).atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli() else end.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), allDay.isChecked, location = location.text.toString().trim())
                dialog.dismiss(); saveEvent(existing, draft)
            }
        }
        dialog.show()
    }

    private fun saveEvent(existing: EventRecord?, draft: EventDraft) {
        val generation = ++loadGeneration
        calendarExecutor.execute {
            runCatching { val id = existing?.calendarId ?: repository.ensureDefaultCalendar(); if (existing == null) repository.insertEvent(draft.copy(calendarId = id)) else repository.updateEvent(existing.id, draft.copy(calendarId = id)) }
                .onFailure { failure -> mainExecutor.execute { Toast.makeText(this, failure.message ?: "保存失败", Toast.LENGTH_LONG).show() } }
            mainExecutor.execute { if (generation == loadGeneration) refreshCalendarData() }
        }
    }
    private fun deleteEvent(event: EventRecord) {
        AlertDialog.Builder(this).setTitle("删除日程").setMessage(event.title).setNegativeButton("取消", null).setPositiveButton("删除") { _, _ ->
            val generation = ++loadGeneration
            calendarExecutor.execute { runCatching { repository.deleteEvent(event.id) }; mainExecutor.execute { if (generation == loadGeneration) refreshCalendarData() } }
        }.show()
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
            selectDate(next)
        }
    }

    private fun selectDate(date: LocalDate) {
        if (selected == date) return
        selected = date
        events = emptyList()
        render()
        refreshCalendarData()
    }

    private fun refreshCalendarData() {
        val date = selected
        val generation = ++loadGeneration
        calendarExecutor.execute {
            val count = runCatching {
                repository.ensureDefaultCalendar()
                repository.eventsForDay(date)
            }.getOrDefault(emptyList<EventRecord>())
            mainExecutor.execute {
                if (generation == loadGeneration && date == selected && !isFinishing && !isDestroyed) {
                    events = count
                    render()
                }
            }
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
