package org.smartiscan.calendar

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.provider.CalendarContract
import java.time.LocalDate
import java.time.ZoneId

internal data class CalendarInfo(
    val id: Long,
    val accountName: String,
    val accountType: String,
    val displayName: String,
    val color: Int,
    val visible: Boolean,
    val writable: Boolean,
)

internal data class EventRecord(
    val id: Long,
    val calendarId: Long,
    val title: String,
    val beginMillis: Long,
    val endMillis: Long,
    val allDay: Boolean,
    val color: Int?,
    val location: String,
    val description: String,
    val timeZone: String?,
    val recurrenceRule: String?,
)

internal data class EventDraft(
    val calendarId: Long,
    val title: String,
    val beginMillis: Long,
    val endMillis: Long,
    val allDay: Boolean = false,
    val timeZone: String = ZoneId.systemDefault().id,
    val location: String = "",
    val description: String = "",
    val recurrenceRule: String? = null,
    val remindersMinutes: List<Int> = emptyList(),
    val syncId: String? = null,
)

internal class CalendarRepository(context: Context) {
    private val appContext = context.applicationContext
    private val resolver: ContentResolver = appContext.contentResolver

    fun listCalendars(): List<CalendarInfo> = resolver.query(
        CalendarContract.Calendars.CONTENT_URI,
        arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.CALENDAR_COLOR,
            CalendarContract.Calendars.VISIBLE,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
        ),
        CalendarContract.Calendars.VISIBLE + " != 0",
        null,
        CalendarContract.Calendars._ID + " ASC",
    )?.use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.toCalendarInfo()) }
    } ?: emptyList()

    fun ensureDefaultCalendar(): Long {
        listCalendars().firstOrNull { it.writable }?.let { return it.id }
        return ensureLocalCalendar()
    }

    fun ensureLocalCalendar(): Long {
        val existing = resolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.VISIBLE),
            CalendarContract.Calendars.ACCOUNT_TYPE + " = ? AND " +
                CalendarContract.Calendars.ACCOUNT_NAME + " = ?",
            arrayOf(LOCAL_ACCOUNT_TYPE, LOCAL_ACCOUNT_NAME),
            null,
        )?.use { if (it.moveToFirst()) it.getLong(0) to (it.getInt(1) != 0) else null }
        if (existing != null) {
            if (!existing.second) {
                val restored = ContentValues().apply {
                    put(CalendarContract.Calendars.VISIBLE, 1)
                    put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
                    put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, ZoneId.systemDefault().id)
                }
                resolver.update(
                    ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, existing.first),
                    restored, null, null,
                )
            }
            return existing.first
        }
        val values = ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, LOCAL_ACCOUNT_TYPE)
            put(CalendarContract.Calendars.NAME, LOCAL_CALENDAR_NAME)
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, LOCAL_CALENDAR_NAME)
            put(CalendarContract.Calendars.CALENDAR_COLOR, 0xff527beb.toInt())
            put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
            put(CalendarContract.Calendars.OWNER_ACCOUNT, LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.VISIBLE, 1)
            put(CalendarContract.Calendars.SYNC_EVENTS, 0)
            put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, ZoneId.systemDefault().id)
        }
        val uri = CalendarContract.Calendars.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, LOCAL_ACCOUNT_NAME)
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, LOCAL_ACCOUNT_TYPE)
            .build()
        val inserted = resolver.insert(uri, values)
            ?: error("CalendarProvider refused local calendar creation")
        return ContentUris.parseId(inserted)
    }

    fun eventsForDay(date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<EventRecord> {
        val begin = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return queryInstances(begin, end)
    }

    fun queryInstances(beginMillis: Long, endMillis: Long): List<EventRecord> {
        require(endMillis > beginMillis)
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(beginMillis.toString())
            .appendPath(endMillis.toString())
            .build()
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.EVENT_COLOR,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.EVENT_TIMEZONE,
            CalendarContract.Instances.RRULE,
        )
        return resolver.query(uri, projection, null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.toEventRecord()) }
        } ?: emptyList()
    }

    fun insertEvent(draft: EventDraft): Long {
        validate(draft)
        val eventUri = resolver.insert(CalendarContract.Events.CONTENT_URI, draft.toContentValues())
            ?: error("CalendarProvider refused event insertion")
        val eventId = ContentUris.parseId(eventUri)
        try {
            insertReminders(eventId, draft.remindersMinutes)
            CalendarReminderScheduler.schedule(appContext, eventId, draft.beginMillis, draft.title, draft.remindersMinutes)
        } catch (failure: Throwable) {
            deleteEvent(eventId)
            throw failure
        }
        return eventId
    }

    fun updateEvent(eventId: Long, draft: EventDraft): Int {
        validate(draft)
        val changed = resolver.update(
            ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId),
            draft.toContentValues(), null, null,
        )
        resolver.delete(CalendarContract.Reminders.CONTENT_URI,
            CalendarContract.Reminders.EVENT_ID + " = ?", arrayOf(eventId.toString()))
        insertReminders(eventId, draft.remindersMinutes)
        CalendarReminderScheduler.schedule(appContext, eventId, draft.beginMillis, draft.title, draft.remindersMinutes)
        return changed
    }

    fun deleteEvent(eventId: Long): Int = resolver.delete(
        ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId), null, null,
    )

    fun remindersForEvent(eventId: Long): List<Int> = resolver.query(
        CalendarContract.Reminders.CONTENT_URI,
        arrayOf(CalendarContract.Reminders.MINUTES),
        CalendarContract.Reminders.EVENT_ID + " = ?", arrayOf(eventId.toString()), null,
    )?.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) } } ?: emptyList()

    fun searchEvents(query: String, limit: Int = 200): List<EventRecord> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val projection = arrayOf(CalendarContract.Events._ID, CalendarContract.Events.CALENDAR_ID,
            CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND,
            CalendarContract.Events.ALL_DAY, CalendarContract.Events.EVENT_COLOR, CalendarContract.Events.EVENT_LOCATION,
            CalendarContract.Events.DESCRIPTION, CalendarContract.Events.EVENT_TIMEZONE, CalendarContract.Events.RRULE)
        return resolver.query(CalendarContract.Events.CONTENT_URI, projection,
            CalendarContract.Events.TITLE + " LIKE ? OR " + CalendarContract.Events.DESCRIPTION + " LIKE ?",
            arrayOf("%$needle%", "%$needle%"), CalendarContract.Events.DTSTART + " ASC")?.use { c ->
            buildList { while (c.moveToNext() && size < limit) add(c.toEventRecord()) }
        } ?: emptyList()
    }

    fun ensureSpecialCalendar(name: String, type: String, displayName: String, color: Int): Long {
        resolver.query(CalendarContract.Calendars.CONTENT_URI, arrayOf(CalendarContract.Calendars._ID),
            CalendarContract.Calendars.ACCOUNT_TYPE + " = ? AND " + CalendarContract.Calendars.ACCOUNT_NAME + " = ?",
            arrayOf(type, name), null)?.use { if (it.moveToFirst()) return it.getLong(0) }
        val values = ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, name)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, type)
            put(CalendarContract.Calendars.NAME, displayName)
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, displayName)
            put(CalendarContract.Calendars.CALENDAR_COLOR, color)
            put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
            put(CalendarContract.Calendars.OWNER_ACCOUNT, name)
            put(CalendarContract.Calendars.VISIBLE, 1)
            put(CalendarContract.Calendars.SYNC_EVENTS, 0)
            put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, ZoneId.systemDefault().id)
        }
        val uri = CalendarContract.Calendars.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, name)
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, type).build()
        return ContentUris.parseId(resolver.insert(uri, values) ?: error("CalendarProvider refused special calendar"))
    }

    fun upsertEvent(draft: EventDraft): Long {
        val sync = draft.syncId ?: return insertEvent(draft)
        val existing = resolver.query(CalendarContract.Events.CONTENT_URI, arrayOf(CalendarContract.Events._ID),
            CalendarContract.Events._SYNC_ID + " = ?", arrayOf(sync), null)?.use { if (it.moveToFirst()) it.getLong(0) else null }
        return if (existing == null) insertEvent(draft) else { updateEvent(existing, draft); existing }
    }

    private fun insertReminders(eventId: Long, minutes: List<Int>) {
        minutes.forEach { value ->
            val reminder = ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, eventId)
                put(CalendarContract.Reminders.MINUTES, value)
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            }
            check(resolver.insert(CalendarContract.Reminders.CONTENT_URI, reminder) != null)
        }
    }

    private fun validate(draft: EventDraft) {
        require(draft.calendarId > 0)
        require(draft.title.trim().isNotEmpty())
        require(draft.endMillis > draft.beginMillis)
        require(draft.recurrenceRule == null || draft.recurrenceRule.length <= MAX_RECURRENCE_LENGTH)
        require(draft.remindersMinutes.size <= MAX_REMINDERS)
        require(draft.remindersMinutes.all { it in 0..MAX_REMINDER_MINUTES })
    }

    private fun EventDraft.toContentValues() = ContentValues().apply {
        put(CalendarContract.Events.CALENDAR_ID, calendarId)
        put(CalendarContract.Events.TITLE, title.trim())
        put(CalendarContract.Events.DTSTART, beginMillis)
        put(CalendarContract.Events.DTEND, endMillis)
        put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
        put(CalendarContract.Events.EVENT_TIMEZONE, if (allDay) "UTC" else timeZone)
        put(CalendarContract.Events.EVENT_END_TIMEZONE, if (allDay) "UTC" else timeZone)
        put(CalendarContract.Events.EVENT_LOCATION, location.trim())
        put(CalendarContract.Events.DESCRIPTION, description)
        put(CalendarContract.Events.RRULE, recurrenceRule)
        put(CalendarContract.Events.HAS_ALARM, if (remindersMinutes.isEmpty()) 0 else 1)
        syncId?.let { put(CalendarContract.Events._SYNC_ID, it) }
    }

    private fun Cursor.toCalendarInfo() = CalendarInfo(
        id = getLong(0), accountName = getString(1).orEmpty(), accountType = getString(2).orEmpty(),
        displayName = getString(3).orEmpty(), color = getInt(4), visible = getInt(5) != 0,
        writable = getInt(6) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR,
    )

    private fun Cursor.toEventRecord() = EventRecord(
        id = getLong(0), calendarId = getLong(1), title = getString(2).orEmpty(),
        beginMillis = getLong(3), endMillis = getLong(4), allDay = getInt(5) != 0,
        color = if (isNull(6)) null else getInt(6), location = getString(7).orEmpty(),
        description = getString(8).orEmpty(), timeZone = getString(9), recurrenceRule = getString(10),
    )

    private companion object {
        const val LOCAL_ACCOUNT_NAME = "local"
        const val LOCAL_ACCOUNT_TYPE = "LOCAL"
        const val LOCAL_CALENDAR_NAME = "本地日历"
        const val MAX_RECURRENCE_LENGTH = 512
        const val MAX_REMINDERS = 8
        const val MAX_REMINDER_MINUTES = 14 * 24 * 60
    }
}
