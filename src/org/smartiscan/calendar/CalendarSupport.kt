package org.smartiscan.calendar

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.ContactsContract
import java.io.InputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class ParsedIcsEvent(val uid: String?, val title: String, val beginMillis: Long, val endMillis: Long, val allDay: Boolean, val timeZone: String, val location: String, val description: String, val recurrenceRule: String?)

internal object IcsParser {
    private const val MAX_BYTES = 4 * 1024 * 1024
    private const val MAX_EVENTS = 500
    private const val MAX_LINE = 16 * 1024
    private val date = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.US)
    private val dateTime = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.US)
    fun parse(input: InputStream): List<ParsedIcsEvent> {
        val bytes = input.readNBytes(MAX_BYTES + 1)
        require(bytes.size <= MAX_BYTES) { "ICS 文件过大" }
        val lines = ArrayList<String>()
        for (line in bytes.toString(Charsets.UTF_8).replace("\r\n", "\n").split("\n")) {
            if (line.startsWith(" ") || line.startsWith("\t")) { require(lines.isNotEmpty()); lines[lines.lastIndex] += line.substring(1) } else if (line.isNotEmpty()) lines += line
        }
        val result = ArrayList<ParsedIcsEvent>()
        var event: MutableMap<String, String>? = null
        for (line in lines) {
            if (line == "BEGIN:VEVENT") { require(event == null); event = LinkedHashMap(); continue }
            if (line == "END:VEVENT") { val values = event ?: error("ICS 缺少 VEVENT"); result += decode(values); require(result.size <= MAX_EVENTS); event = null; continue }
            if (event == null || line.startsWith("BEGIN:") || line.startsWith("END:")) continue
            val colon = line.indexOf(':'); if (colon <= 0) continue
            val rawKey = line.substring(0, colon); val key = rawKey.substringBefore(';').uppercase(Locale.US); val value = line.substring(colon + 1)
            require(value.length <= MAX_LINE) { "ICS 字段过长" }
            if (key in setOf("UID", "SUMMARY", "DTSTART", "DTEND", "RRULE", "LOCATION", "DESCRIPTION")) event[key] = value
        }
        require(event == null) { "ICS 未闭合 VEVENT" }
        return result
    }
    private fun decode(v: Map<String, String>): ParsedIcsEvent {
        val beginRaw = v["DTSTART"] ?: error("ICS 缺少 DTSTART"); val endRaw = v["DTEND"]; val allDay = beginRaw.length == 8; val tz = ZoneId.systemDefault().id
        val begin = if (allDay) LocalDate.parse(beginRaw, date).atStartOfDay() else LocalDateTime.parse(beginRaw.removeSuffix("Z"), dateTime)
        val end = endRaw?.let { if (it.length == 8) LocalDate.parse(it, date).atStartOfDay() else LocalDateTime.parse(it.removeSuffix("Z"), dateTime) }
        val startMs = if (allDay) begin.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() else begin.atZone(if (beginRaw.endsWith('Z')) ZoneOffset.UTC else ZoneId.of(tz)).toInstant().toEpochMilli()
        val endMs = if (end == null) startMs + 3600000 else if (allDay || endRaw!!.length == 8) end.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() else end.atZone(ZoneId.of(tz)).toInstant().toEpochMilli()
        require(endMs > startMs) { "ICS 日程结束时间无效" }
        return ParsedIcsEvent(v["UID"], v["SUMMARY"].orEmpty().ifBlank { "无标题日程" }, startMs, endMs, allDay, if (allDay) "UTC" else tz, v["LOCATION"].orEmpty(), v["DESCRIPTION"].orEmpty(), v["RRULE"])
    }
}

internal class BirthdaySync(private val context: Context, private val repository: CalendarRepository) {
    fun sync(): Int {
        val calendarId = repository.ensureSpecialCalendar("birthday", "SMARTISCAN_BIRTHDAY", "生日和纪念日", 0xffe66b6b.toInt())
        val rows = context.contentResolver.query(ContactsContract.Data.CONTENT_URI, arrayOf(ContactsContract.Data.CONTACT_ID, ContactsContract.Data.DISPLAY_NAME, ContactsContract.CommonDataKinds.Event.START_DATE), ContactsContract.Data.MIMETYPE + " = ? AND " + ContactsContract.CommonDataKinds.Event.TYPE + " = ?", arrayOf(ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY.toString()), null) ?: return 0
        var count = 0
        rows.use { cursor -> while (cursor.moveToNext()) {
            val id = cursor.getString(0) ?: continue; val name = cursor.getString(1).orEmpty().ifBlank { "生日" }; val parts = cursor.getString(2).orEmpty().trim('-').split('-').mapNotNull { it.toIntOrNull() }; if (parts.size < 2) continue
            val day = runCatching { LocalDate.of(LocalDate.now().year, parts[parts.size - 2], parts.last()) }.getOrNull() ?: continue; val start = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(); val end = day.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            repository.upsertEvent(EventDraft(calendarId, name + "的生日", start, end, true, syncId = "contact:" + id, recurrenceRule = "FREQ=YEARLY")); count++
        }}
        return count
    }
}

internal object CalendarReminderScheduler {
    fun schedule(context: Context, eventId: Long, beginMillis: Long, title: String, minutes: List<Int>) { val alarm = context.getSystemService(AlarmManager::class.java); minutes.forEach { minute -> val trigger = beginMillis - minute * 60000L; if (trigger <= System.currentTimeMillis()) return@forEach; val intent = Intent(context, CalendarReminderReceiver::class.java).apply { putExtra("event_id", eventId); putExtra("title", title) }; val pending = PendingIntent.getBroadcast(context, (eventId * 31 + minute).toInt(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE); if (alarm.canScheduleExactAlarms()) alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pending) else alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pending) } }
}

class CalendarReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { val manager = context.getSystemService(NotificationManager::class.java); manager.createNotificationChannel(NotificationChannel("calendar_events", "日历提醒", NotificationManager.IMPORTANCE_HIGH)); val title = intent.getStringExtra("title").orEmpty().ifBlank { "日历提醒" }; manager.notify(intent.getLongExtra("event_id", 0L).toInt(), android.app.Notification.Builder(context, "calendar_events").setSmallIcon(android.R.drawable.ic_popup_reminder).setContentTitle(title).setContentText("日程提醒").setAutoCancel(true).build()) }
}
