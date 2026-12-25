package org.smartiscan.calendar

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.util.TypedValue
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.concurrent.Executors
import org.smartiscan.sdk.theme.ThemeManager
import org.smartiscan.ui.Design
import org.smartiscan.ui.PageBackground
import org.smartiscan.ui.widget.LunarDate
import org.smartiscan.ui.widget.TitleBar

private enum class CalendarMode { MONTH, WEEK, DAY, LIST, SETTINGS, ACCOUNTS }

class CalendarActivity : Activity() {
    private val themes by lazy { ThemeManager.from(this) }
    private val listener = ThemeManager.ThemeListener { render() }
    private val repository by lazy { CalendarRepository(this) }
    private val executor = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("calendar", MODE_PRIVATE) }
    private var selected = LocalDate.now()
    private var mode = CalendarMode.MONTH
    private var events: List<EventRecord> = emptyList()
    private var rangeEvents: List<EventRecord> = emptyList()
    private var loadGeneration = 0
    private var searchText = ""
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        state?.let { selected = LocalDate.ofEpochDay(it.getLong("date", selected.toEpochDay())); mode = runCatching { CalendarMode.valueOf(it.getString("mode", "MONTH")) }.getOrDefault(CalendarMode.MONTH) }
        window.decorView.windowInsetsController?.setSystemBarsAppearance(android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS, android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS", "android.permission.READ_CONTACTS", "android.permission.READ_CALENDAR", "android.permission.WRITE_CALENDAR"), 70)
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); intent?.data?.let { importIcs(it) } }
    override fun onStart() { super.onStart(); themes.addListener(mainExecutor, listener); render(); refreshData() }
    override fun onStop() { loadGeneration++; themes.removeListener(listener); super.onStop() }
    override fun onDestroy() { executor.shutdownNow(); super.onDestroy() }
    override fun onSaveInstanceState(state: Bundle) { state.putLong("date", selected.toEpochDay()); state.putString("mode", mode.name); super.onSaveInstanceState(state) }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) { super.onActivityResult(requestCode, resultCode, data); if (requestCode == 71 && resultCode == RESULT_OK) data?.data?.let { importIcs(it) } }

    private fun render() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = PageBackground.create(context); setOnApplyWindowInsetsListener { view, insets -> val bars = insets.getInsets(WindowInsets.Type.systemBars()); view.setPadding(bars.left, bars.top, bars.right, bars.bottom); insets } }
        val bar = TitleBar(this).apply {
            setTitle(titleForMode())
            if (mode == CalendarMode.MONTH || mode == CalendarMode.WEEK || mode == CalendarMode.DAY) {
                addLeftView(label("‹", 58f).apply { setOnClickListener { move(-1) } })
                addRightView(label("›", 58f).apply { setOnClickListener { move(1) } })
            }
        }
        root.addView(bar, MATCH_PARENT, Design.px(this, 120f))
        val content = ScrollView(this).apply { isFillViewport = true; addView(contentForMode(), MATCH_PARENT, MATCH_PARENT) }
        root.addView(content, 0, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(bottomBar(), MATCH_PARENT, Design.px(this, 150f))
        setContentView(root)
    }

    private fun titleForMode(): String = when (mode) {
        CalendarMode.MONTH -> selected.year.toString() + "年" + selected.monthValue + "月"
        CalendarMode.WEEK -> "第" + selected.get(java.time.temporal.WeekFields.SUNDAY_START.weekOfYear()) + "周"
        CalendarMode.DAY -> selected.monthValue.toString() + "月" + selected.dayOfMonth + "日"
        CalendarMode.LIST -> "日程列表"
        CalendarMode.SETTINGS -> "日历设置"
        CalendarMode.ACCOUNTS -> "日历账户"
    }

    private fun contentForMode(): View = when (mode) {
        CalendarMode.MONTH -> monthContent()
        CalendarMode.WEEK -> weekContent()
        CalendarMode.DAY -> dayContent()
        CalendarMode.LIST -> listContent()
        CalendarMode.SETTINGS -> settingsContent()
        CalendarMode.ACCOUNTS -> accountsContent()
    }

    private fun monthContent(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(MonthGrid(this@CalendarActivity, selected) { selectDate(it) })
        addView(dayHeader(), MATCH_PARENT, Design.px(context, 120f))
        addEventRows(this)
        addView(lunarLabel(), MATCH_PARENT, Design.px(context, 100f))
        addView(label("今天", 36f).apply { setOnClickListener { selectDate(LocalDate.now()) } }, MATCH_PARENT, Design.px(context, 120f))
    }

    private fun weekContent(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val start = selected.minusDays((selected.dayOfWeek.value % 7).toLong())
        addView(CalendarWeekGrid(this@CalendarActivity, start, rangeEvents) { selectDate(it) })
        addView(label("选择日期查看当日日程", 28f), MATCH_PARENT, Design.px(context, 100f))
        addEventRows(this)
    }

    private fun dayContent(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(CalendarDayTimeline(this@CalendarActivity, selected, rangeEvents) { showEditor(it) })
        addEventRows(this)
    }

    private fun listContent(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val query = EditText(this@CalendarActivity).apply { hint = "搜索日程"; setSingleLine(true); setText(searchText) }
        val search = Button(this@CalendarActivity).apply { text = "搜索"; setOnClickListener { searchText = query.text.toString(); refreshData() } }
        addView(LinearLayout(this@CalendarActivity).apply { addView(query, 0, LinearLayout.LayoutParams(0, Design.px(context, 100f), 1f)); addView(search, Design.px(context, 180f), Design.px(context, 100f)) }, MATCH_PARENT, Design.px(context, 110f))
        if (events.isEmpty()) addView(label("没有相关日程", 28f), MATCH_PARENT, Design.px(context, 150f)) else events.forEach { addView(eventRow(it), MATCH_PARENT, Design.px(context, 112f)) }
    }

    private fun settingsContent(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(settingRow("显示农历", prefs.getBoolean("show_lunar", true)) { prefs.edit().putBoolean("show_lunar", it).apply(); render() })
        addView(settingRow("显示法定节假日", prefs.getBoolean("show_holidays", true)) { prefs.edit().putBoolean("show_holidays", it).apply(); render() })
        addView(settingButton("日历账户管理") { mode = CalendarMode.ACCOUNTS; render(); refreshData() })
        addView(settingButton("同步联系人生日和纪念日") { syncBirthdays() })
        addView(settingButton("导入 ICS 文件") { openIcsPicker() })
        addView(settingButton("固定时区：" + (prefs.getString("timezone", ZoneId.systemDefault().id) ?: ZoneId.systemDefault().id)) { chooseTimeZone() })
        addView(settingButton("默认提醒") { chooseDefaultReminder() })
        addView(settingButton("清除本地测试日程") { clearLocalEvents() })
    }

    private fun accountsContent(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(settingButton("新建日历") { createCalendar() })
        if (events.isEmpty()) addView(label("没有可见日历", 28f), MATCH_PARENT, Design.px(context, 150f))
        else events.forEach { info -> addView(calendarRow(info), MATCH_PARENT, Design.px(context, 120f)) }
    }

    private fun calendarRow(info: EventRecord): View = label(info.title, 30f)
    private fun dayHeader(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(Design.px(context, 30f), 0, Design.px(context, 30f), 0)
        addView(label(selected.monthValue.toString() + "月" + selected.dayOfMonth + "日", 30f), LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        addView(label("＋", 48f).apply { contentDescription = "新建日程"; setOnClickListener { showEditor(null) } }, Design.px(context, 120f), MATCH_PARENT)
    }
    private fun addEventRows(parent: LinearLayout) { if (events.isEmpty()) parent.addView(label("没有日程", 28f).apply { setTextColor(0xffa0a0a0.toInt()) }, MATCH_PARENT, Design.px(this, 110f)) else events.forEach { parent.addView(eventRow(it), MATCH_PARENT, Design.px(this, 112f)) } }
    private fun lunarLabel(): TextView { val lunar = lunarDate(selected); val text = if (prefs.getBoolean("show_lunar", true)) listOfNotNull(lunar?.yearName?.plus("年"), lunar?.monthName, lunar?.dayName).joinToString(" ") else ""; return label(text, 30f) }
    private fun bottomBar(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER; setBackgroundColor(0xffffffff.toInt())
        listOf("月", "周", "日", "列表", "设置").forEachIndexed { index, text -> addView(label(text, 27f).apply { setOnClickListener { mode = CalendarMode.values()[index]; render(); refreshData() } }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)) }
    }
    private fun settingRow(text: String, checked: Boolean, change: (Boolean) -> Unit): View = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(Design.px(context, 45f), 0, Design.px(context, 45f), 0); addView(label(text, 30f), LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)); addView(Switch(context).apply { isChecked = checked; setOnCheckedChangeListener { _, value -> change(value) } }, Design.px(context, 160f), MATCH_PARENT) }
    private fun settingButton(text: String, click: () -> Unit): View = Button(this).apply { this.text = text; setOnClickListener { click() } }

    private fun eventRow(event: EventRecord): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(Design.px(context, 45f), 0, Design.px(context, 30f), 0); setBackgroundColor(event.color ?: 0xff527beb.toInt())
        val time = if (event.allDay) "全天" else Instant.ofEpochMilli(event.beginMillis).atZone(ZoneId.of(event.timeZone ?: ZoneId.systemDefault().id)).format(timeFormatter)
        addView(label(time, 25f).apply { setTextColor(0xffffffff.toInt()) }, Design.px(context, 150f), MATCH_PARENT)
        addView(label(event.title, 30f).apply { gravity = Gravity.CENTER_VERTICAL; setTextColor(0xffffffff.toInt()); maxLines = 1 }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        contentDescription = event.title; setOnClickListener { showEditor(event) }; setOnLongClickListener { deleteEvent(event); true }
    }

    private fun showEditor(existing: EventRecord?) {
        var start = existing?.let { Instant.ofEpochMilli(it.beginMillis).atZone(ZoneId.systemDefault()).toLocalDateTime() } ?: selected.atTime(9, 0)
        var end = existing?.let { Instant.ofEpochMilli(it.endMillis).atZone(ZoneId.systemDefault()).toLocalDateTime() } ?: start.plusHours(1)
        val title = EditText(this).apply { hint = "标题"; setSingleLine(true); setText(existing?.title.orEmpty()) }
        val location = EditText(this).apply { hint = "地点"; setSingleLine(true); setText(existing?.location.orEmpty()) }
        val description = EditText(this).apply { hint = "备注"; setMinLines(2); setText(existing?.description.orEmpty()) }
        val allDay = CheckBox(this).apply { text = "全天"; isChecked = existing?.allDay ?: false }
        val startButton = Button(this).apply { text = "开始：" + start.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) }
        val endButton = Button(this).apply { text = "结束：" + end.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) }
        val repeat = Spinner(this).apply { adapter = ArrayAdapter(this@CalendarActivity, android.R.layout.simple_spinner_dropdown_item, arrayOf("不重复", "每天", "工作日", "每周", "每月", "每年")); setSelection(repeatIndex(existing?.recurrenceRule)) }
        val reminder = Spinner(this).apply { adapter = ArrayAdapter(this@CalendarActivity, android.R.layout.simple_spinner_dropdown_item, arrayOf("不提醒", "发生时", "提前 5 分钟", "提前 15 分钟", "提前 30 分钟", "提前 1 小时")); setSelection(reminderIndex(existing)) }
        startButton.setOnClickListener { chooseDateTime(start) { start = it; startButton.text = "开始：" + start.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) } }
        endButton.setOnClickListener { chooseDateTime(end) { end = it; endButton.text = "结束：" + end.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) } }
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(Design.px(context, 30f), 0, Design.px(context, 30f), 0); addView(title, MATCH_PARENT, Design.px(context, 90f)); addView(startButton, MATCH_PARENT, Design.px(context, 80f)); addView(endButton, MATCH_PARENT, Design.px(context, 80f)); addView(allDay, MATCH_PARENT, Design.px(context, 80f)); addView(reminder, MATCH_PARENT, Design.px(context, 80f)); addView(repeat, MATCH_PARENT, Design.px(context, 80f)); addView(location, MATCH_PARENT, Design.px(context, 90f)); addView(description, MATCH_PARENT, Design.px(context, 120f)) }
        val dialog = AlertDialog.Builder(this).setTitle(if (existing == null) "新建日程" else "编辑日程").setView(form).setNegativeButton("取消", null).setPositiveButton("完成", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { val clean = title.text.toString().trim(); if (clean.isEmpty()) { title.error = "请输入标题"; return@setOnClickListener }; if (!end.isAfter(start)) { endButton.error = "结束时间必须晚于开始时间"; return@setOnClickListener }; val recurrence = arrayOf(null, "FREQ=DAILY", "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR", "FREQ=WEEKLY", "FREQ=MONTHLY", "FREQ=YEARLY")[repeat.selectedItemPosition]; val minutes = when (reminder.selectedItemPosition) { 1 -> listOf(0); 2 -> listOf(5); 3 -> listOf(15); 4 -> listOf(30); 5 -> listOf(60); else -> emptyList() }; val draft = EventDraft(existing?.calendarId ?: 0L, clean, if (allDay.isChecked) start.toLocalDate().atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli() else start.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), if (allDay.isChecked) end.toLocalDate().plusDays(1).atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli() else end.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), allDay.isChecked, location = location.text.toString().trim(), description = description.text.toString(), recurrenceRule = recurrence, remindersMinutes = minutes); dialog.dismiss(); saveEvent(existing, draft) } }
        dialog.show()
    }

    private fun chooseDateTime(initial: LocalDateTime, done: (LocalDateTime) -> Unit) { DatePickerDialog(this, { _, y, m, d -> TimePickerDialog(this, { _, h, min -> done(LocalDateTime.of(y, m + 1, d, h, min)) }, initial.hour, initial.minute, true).show() }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show() }
    private fun repeatIndex(rrule: String?): Int = when { rrule == null -> 0; rrule.startsWith("FREQ=DAILY") -> 1; rrule.contains("BYDAY") -> 2; rrule.startsWith("FREQ=WEEKLY") -> 3; rrule.startsWith("FREQ=MONTHLY") -> 4; rrule.startsWith("FREQ=YEARLY") -> 5; else -> 0 }
    private fun reminderIndex(event: EventRecord?): Int = 0
    private fun saveEvent(existing: EventRecord?, draft: EventDraft) { val generation = ++loadGeneration; executor.execute { runCatching { val id = existing?.calendarId ?: repository.ensureDefaultCalendar(); if (existing == null) repository.insertEvent(draft.copy(calendarId = id)) else repository.updateEvent(existing.id, draft.copy(calendarId = id)) }.onFailure { failure -> mainExecutor.execute { Toast.makeText(this, failure.message ?: "保存失败", Toast.LENGTH_LONG).show() } }; mainExecutor.execute { if (generation == loadGeneration) refreshData() } } }
    private fun deleteEvent(event: EventRecord) { AlertDialog.Builder(this).setTitle("删除日程").setMessage(event.title).setNegativeButton("取消", null).setPositiveButton("删除") { _, _ -> executor.execute { runCatching { repository.deleteEvent(event.id) }; mainExecutor.execute { refreshData() } } }.show() }

    private fun move(amount: Long) { selected = when (mode) { CalendarMode.MONTH -> selected.plusMonths(amount); CalendarMode.WEEK -> selected.plusWeeks(amount); else -> selected.plusDays(amount) }; render(); refreshData() }
    private fun selectDate(date: LocalDate) { selected = date; mode = if (mode == CalendarMode.WEEK || mode == CalendarMode.DAY) mode else CalendarMode.MONTH; render(); refreshData() }
    private fun refreshData() { val date = selected; val currentMode = mode; val generation = ++loadGeneration; executor.execute { val loaded = runCatching { repository.ensureDefaultCalendar(); when (currentMode) { CalendarMode.MONTH, CalendarMode.DAY -> repository.eventsForDay(date); CalendarMode.WEEK -> repository.queryInstances(date.minusDays((date.dayOfWeek.value % 7).toLong()).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(), date.minusDays((date.dayOfWeek.value % 7).toLong()).plusDays(7).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()); CalendarMode.LIST -> if (searchText.isBlank()) repository.queryInstances(System.currentTimeMillis() - 366L * 86400000L, System.currentTimeMillis() + 366L * 86400000L) else repository.searchEvents(searchText); CalendarMode.ACCOUNTS -> repository.listCalendars().map { EventRecord(it.id, it.id, it.displayName, 0L, 1L, true, it.color, it.accountName, it.accountType, null, null) }; else -> emptyList() } }.getOrDefault(emptyList()); mainExecutor.execute { if (generation == loadGeneration && date == selected && currentMode == mode && !isFinishing && !isDestroyed) { events = if (currentMode == CalendarMode.WEEK) emptyList() else loaded; rangeEvents = if (currentMode == CalendarMode.WEEK || currentMode == CalendarMode.DAY) loaded else emptyList(); render() } } } }

    private fun syncBirthdays() { executor.execute { val count = runCatching { BirthdaySync(this, repository).sync() }.getOrDefault(0); mainExecutor.execute { Toast.makeText(this, "已同步 " + count + " 个生日", Toast.LENGTH_LONG).show(); refreshData() } } }
    private fun openIcsPicker() { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "text/calendar"; addCategory(Intent.CATEGORY_OPENABLE) }, 71) }
    private fun importIcs(uri: Uri) { executor.execute { val result = runCatching { contentResolver.openInputStream(uri)?.use { IcsParser.parse(it) } ?: error("无法读取 ICS") }; result.onSuccess { parsed -> val calendar = repository.ensureDefaultCalendar(); parsed.forEach { e -> repository.insertEvent(EventDraft(calendar, e.title, e.beginMillis, e.endMillis, e.allDay, e.timeZone, e.location, e.description, e.recurrenceRule, syncId = e.uid?.let { "ics:" + it })) }; mainExecutor.execute { Toast.makeText(this, "已导入 " + parsed.size + " 个日程", Toast.LENGTH_LONG).show(); refreshData() } }.onFailure { failure -> mainExecutor.execute { Toast.makeText(this, failure.message ?: "ICS 导入失败", Toast.LENGTH_LONG).show() } } } }
    private fun chooseTimeZone() { val zones = arrayOf("系统时区", "Asia/Shanghai", "UTC", "America/Los_Angeles"); AlertDialog.Builder(this).setTitle("固定时区").setSingleChoiceItems(zones, zones.indexOf(prefs.getString("timezone", ZoneId.systemDefault().id)).coerceAtLeast(0)) { dialog, which -> prefs.edit().putString("timezone", if (which == 0) ZoneId.systemDefault().id else zones[which]).apply(); dialog.dismiss(); render() }.show() }
    private fun chooseDefaultReminder() { AlertDialog.Builder(this).setTitle("默认提醒").setItems(arrayOf("不提醒", "提前 5 分钟", "提前 15 分钟", "提前 30 分钟")) { _, which -> prefs.edit().putInt("default_reminder", which).apply() }.show() }
    private fun createCalendar() { val input = EditText(this).apply { hint = "日历名称" }; AlertDialog.Builder(this).setTitle("新建日历").setView(input).setNegativeButton("取消", null).setPositiveButton("完成") { _, _ -> executor.execute { runCatching { repository.ensureSpecialCalendar("user_" + System.currentTimeMillis(), "LOCAL_USER", input.text.toString().trim().ifBlank { "新日历" }, 0xff527beb.toInt()) }; mainExecutor.execute { refreshData() } } }.show() }
    private fun clearLocalEvents() { executor.execute { val list = repository.eventsForDay(LocalDate.now()); list.forEach { repository.deleteEvent(it.id) }; mainExecutor.execute { Toast.makeText(this, "已清除当天本地日程", Toast.LENGTH_SHORT).show(); refreshData() } } }
    private fun label(value: String, size: Float) = TextView(this).apply { text = value; gravity = Gravity.CENTER; minWidth = Design.px(context, 90f); setTextSize(TypedValue.COMPLEX_UNIT_PX, Design.textPx(context, size)) }
}

internal fun lunarDate(date: LocalDate): LunarDate? { if (date < LocalDate.of(1900, 1, 31) || date.year > 2050) return null; return LunarDate(Calendar.getInstance().apply { clear(); set(date.year, date.monthValue - 1, date.dayOfMonth, 12, 0) }) }
