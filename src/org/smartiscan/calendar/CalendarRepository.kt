package org.smartiscan.calendar

import android.content.ContentProviderOperation as Op
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars as C
import android.provider.CalendarContract.Events as E
import android.provider.CalendarContract.Instances as I
import android.provider.CalendarContract.Reminders as R
import android.provider.CalendarContract.Attendees as A
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

const val DAY_MS = 86400000L
const val BIRTHDAYS = "org.smartiscan.calendar.birthdays"
const val OWNER = "org.smartiscan.calendar"
val utcStamp: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'", java.util.Locale.ROOT).withZone(ZoneOffset.UTC)
fun Long.inZone(zone: ZoneId) = Instant.ofEpochMilli(this).atZone(zone)
fun LocalDate.utcMillis() = toEpochDay() * DAY_MS
fun String?.zoneOrDefault() = runCatching { ZoneId.of(this) }.getOrDefault(ZoneId.systemDefault())

data class CalendarInfo(val id: Long, val accountName: String, val accountType: String,
    val displayName: String, val color: Int, val visible: Boolean, val writable: Boolean, val expandsInstances: Boolean) {
    val local get() = accountType == CalendarContract.ACCOUNT_TYPE_LOCAL
    val managed get() = local && accountName == BIRTHDAYS
    val owned get() = local && (accountName == "local" || accountName.startsWith("$OWNER."))
}

data class EventRecord(
    val id: Long, val calendarId: Long, val title: String, val beginMillis: Long, val endMillis: Long,
    val allDay: Boolean, val color: Int?, val location: String, val description: String,
    val timeZone: String?, val recurrenceRule: String?, val rdate: String? = null, val exdate: String? = null,
    val originalId: Long? = null, val originalTime: Long? = null, val seriesStart: Long = beginMillis,
    val uid: String? = null, val syncId: String? = null, val canceled: Boolean = false,
    val source: String? = null, val hasAlarm: Boolean = false, val invited: Boolean = false,
) {
    val repeats get() = !recurrenceRule.isNullOrEmpty() || !rdate.isNullOrEmpty()
    val lunar get() = source?.startsWith("smartiscan://lunar/") == true
    fun date(zone: ZoneId) = beginMillis.inZone(if (allDay) ZoneOffset.UTC else zone).toLocalDate()
    fun occursOn(date: LocalDate, zone: ZoneId): Boolean {
        val at = if (allDay) ZoneOffset.UTC else zone
        val low = date.atStartOfDay(at).toInstant().toEpochMilli()
        val high = date.plusDays(1).atStartOfDay(at).toInstant().toEpochMilli()
        return beginMillis < high && maxOf(beginMillis+1, endMillis) > low
    }
    fun draft(minutes: List<Int> = emptyList()) = EventDraft(calendarId,title,beginMillis,endMillis,allDay,
        timeZone ?: ZoneId.systemDefault().id,location,description,recurrenceRule,minutes,uid=uid,
        rdate=rdate,exdate=exdate,source=source)
}

data class EventDraft(val calendarId: Long, val title: String, val beginMillis: Long, val endMillis: Long,
    val allDay: Boolean = false, val timeZone: String = ZoneId.systemDefault().id,
    val location: String = "", val description: String = "", val recurrenceRule: String? = null,
    val remindersMinutes: List<Int> = emptyList(), val syncId: String? = null, val uid: String? = null,
    val rdate: String? = null, val exdate: String? = null, val source: String? = null,
    val attendees: List<String>? = null) {
    val repeats get() = !recurrenceRule.isNullOrEmpty() || !rdate.isNullOrEmpty()
    fun duration(): String = if (allDay) "P" + (endMillis-beginMillis)/DAY_MS + "D" else "P" + (endMillis-beginMillis)/1000 + "S"
}

class CalendarRepository(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val prefs = app.getSharedPreferences("calendar",Context.MODE_PRIVATE)
    private fun Uri.withId(id:Long) = ContentUris.withAppendedId(this,id)
    private fun Uri.localUri(name:String):Uri = buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER,"true")
        .appendQueryParameter(C.ACCOUNT_TYPE,CalendarContract.ACCOUNT_TYPE_LOCAL)
        .appendQueryParameter(C.ACCOUNT_NAME,name).build()

    fun listCalendars(includeHidden:Boolean=false): List<CalendarInfo> = checkNotNull(resolver.query(C.CONTENT_URI,
        arrayOf(C._ID,C.ACCOUNT_NAME,C.ACCOUNT_TYPE,C.CALENDAR_DISPLAY_NAME,C.CALENDAR_COLOR,C.VISIBLE,C.CALENDAR_ACCESS_LEVEL,C.SYNC_EVENTS),
        "account_type IS NOT NULL AND account_name IS NOT NULL" + if(includeHidden) "" else " AND visible=1",null,"_id ASC")).use { c ->
        buildList { while(c.moveToNext()) add(CalendarInfo(c.getLong(0),c.getString(1),c.getString(2),c.getString(3).orEmpty(),c.getInt(4),c.getInt(5)!=0,c.getInt(6)>=C.CAL_ACCESS_CONTRIBUTOR,c.getInt(7)!=0)) }
    }
    private fun writable(id:Long):CalendarInfo = listCalendars(true).first { it.id==id && it.writable }

    // A16 CalendarInstancesHelper skips unsubscribed calendars when expanding a new
    // time window. LOCAL has no network adapter. Refresh already cached windows too.
    private fun enableInstances(cal: CalendarInfo) = synchronized(calendarLock) {
        if (!cal.owned || !cal.writable || (cal.expandsInstances && !prefs.getBoolean("pendingCalendar/"+cal.id,false))) return@synchronized
        val uri = C.CONTENT_URI.localUri(cal.accountName)
        val eventUri = E.CONTENT_URI.localUri(cal.accountName)
        // handleUpdateEvents forwards only modified columns to updateInstancesLocked.
        // Re-send the time fields as a unit, without altering simultaneous edits.
        val timing = arrayOf(E.DTSTART, E.DTEND, E.DURATION, E.ALL_DAY, E.EVENT_TIMEZONE, E.RRULE, E.RDATE, E.EXDATE)
        val pending = "pendingCalendar/"+cal.id
        check(prefs.edit().putBoolean(pending,true).commit())
        check(resolver.update(uri, ContentValues().apply { put(C.SYNC_EVENTS, 1) },
            "account_type=? AND account_name=? AND _id=?", arrayOf("LOCAL",cal.accountName,cal.id.toString()))==1)
        checkNotNull(resolver.query(E.CONTENT_URI, arrayOf(E._ID, *timing),
            "calendar_id=? AND deleted=0 AND dtstart IS NOT NULL AND original_id IS NULL",
            arrayOf(cal.id.toString()), "_id ASC")).use { rows ->
            val ops = arrayListOf<Op>()
            while (rows.moveToNext()) {
                val args = mutableListOf(rows.getLong(0).toString(),cal.id.toString())
                val where = StringBuilder("_id=? AND calendar_id=? AND deleted=0")
                val op = Op.newUpdate(eventUri)
                timing.forEachIndexed { i,key ->
                    if (rows.isNull(i+1)) where.append(" AND $key IS NULL")
                    else {
                        where.append(" AND $key=?")
                        args.add(rows.getString(i+1))
                        op.withValue(key,if(i==0 || i==1 || i==3) rows.getLong(i+1) else rows.getString(i+1))
                    }
                }
                ops.add(op.withSelection(where.toString(),args.toTypedArray()).build())
                if (ops.size == 40) { apply(ops); ops.clear() }
            }
            if (ops.isNotEmpty()) apply(ops)
        }
        prefs.edit().remove(pending).apply()
    }
    fun ensureDefaultCalendar():Long {
        val options=listCalendars().filter { it.writable && !it.managed }
        options.forEach { enableInstances(it) }
        val id=prefs.getLong("defaultCalendar",-1)
        return (options.firstOrNull { it.id==id } ?: options.firstOrNull { it.owned } ?: options.firstOrNull())?.id ?: ensureLocalCalendar()
    }
    fun ensureLocalCalendar() = ensureSpecialCalendar("local","LOCAL","本地日历",0xff527beb.toInt())
    fun ensureSpecialCalendar(name:String,type:String,displayName:String,color:Int):Long = synchronized(calendarLock) {
        require(type=="LOCAL" && name.isNotBlank() && displayName.isNotBlank())
        val existing=listCalendars(true).firstOrNull { it.local && it.accountName==name }
        val uri=C.CONTENT_URI.localUri(name)
        val values=ContentValues().apply {
            put(C.VISIBLE,1); put(C.CALENDAR_ACCESS_LEVEL,C.CAL_ACCESS_OWNER)
            put(C.CALENDAR_TIME_ZONE,ZoneId.systemDefault().id)
        }
        if(existing!=null){
            if(!existing.visible || !existing.writable) check(resolver.update(uri.withId(existing.id),values,null,null)==1)
            enableInstances(existing.copy(writable=true))
            return@synchronized existing.id
        }
        values.apply {
            put(C.ACCOUNT_NAME,name); put(C.ACCOUNT_TYPE,type); put(C.NAME,displayName); put(C.CALENDAR_DISPLAY_NAME,displayName)
            put(C.CALENDAR_COLOR,color); put(C.OWNER_ACCOUNT,name); put(C.SYNC_EVENTS,1)
        }
        ContentUris.parseId(checkNotNull(resolver.insert(uri,values)))
    }
    fun configure(calendar:CalendarInfo, visible:Boolean, name:String=calendar.displayName, color:Int=calendar.color){
        if(visible) enableInstances(calendar)
        val uri=C.CONTENT_URI.withId(calendar.id)
        val values=ContentValues().apply {
            put(C.VISIBLE, if(visible) 1 else 0)
            if(calendar.owned){ require(name.isNotBlank());put(C.CALENDAR_DISPLAY_NAME,name.trim());put(C.CALENDAR_COLOR,color) }
        }
        check(resolver.update(if(calendar.owned) uri.localUri(calendar.accountName) else uri, values,null,null)==1)
        remindersChanged()
    }
    fun removeLocalCalendar(calendar:CalendarInfo){
        require(calendar.owned && calendar.accountName!="local" && !calendar.managed)
        check(resolver.delete(C.CONTENT_URI.withId(calendar.id).localUri(calendar.accountName),null,null)==1)
        remindersChanged()
    }
    private fun projection(instances:Boolean) = arrayOf(if(instances) I.EVENT_ID else E._ID,E.CALENDAR_ID,E.TITLE,
        if(instances) I.BEGIN else E.DTSTART, if(instances) I.END else E.DTEND,E.ALL_DAY,E.DISPLAY_COLOR,E.EVENT_LOCATION,
        E.DESCRIPTION,E.EVENT_TIMEZONE,E.RRULE,E.RDATE,E.EXDATE,E.ORIGINAL_ID,E.ORIGINAL_INSTANCE_TIME,E.DTSTART,
        E.UID_2445,E._SYNC_ID,E.STATUS,E.CUSTOM_APP_URI,E.HAS_ALARM,E.SELF_ATTENDEE_STATUS,E.DURATION)
    private fun Cursor.longOrNull(index:Int) = if(isNull(index)) null else getLong(index)
    private fun Cursor.record():EventRecord {
        val start=getLong(3)
        val end=longOrNull(4) ?: start + parseDuration(getString(22))
        return EventRecord(getLong(0),getLong(1),getString(2).orEmpty(),start,end,getInt(5)!=0,getInt(6),
            getString(7).orEmpty(),getString(8).orEmpty(),getString(9),getString(10),getString(11),getString(12),
            longOrNull(13),longOrNull(14),getLong(15),getString(16),getString(17),getInt(18)==E.STATUS_CANCELED,
            getString(19),getInt(20)!=0,getInt(21)==A.ATTENDEE_STATUS_INVITED)
    }
    fun eventsForDay(date: LocalDate, zone:ZoneId=ZoneId.systemDefault())=eventsBetween(date,date.plusDays(1),zone)
    fun eventsBetween(from:LocalDate,to:LocalDate,zone:ZoneId):List<EventRecord> {
        val low=from.atStartOfDay(zone).toInstant().toEpochMilli()
        val high=to.atStartOfDay(zone).toInstant().toEpochMilli()
        return queryInstances(minOf(low,from.utcMillis()),maxOf(high,to.utcMillis())).filter {
            val begin=if(it.allDay) from.utcMillis() else low
            val end=if(it.allDay) to.utcMillis() else high
            it.beginMillis<end && maxOf(it.beginMillis+1,it.endMillis)>begin
        }
    }
    fun queryInstances(beginMillis:Long,endMillis:Long,alarmsOnly:Boolean=false):List<EventRecord> {
        require(endMillis>beginMillis && endMillis-beginMillis<=740*DAY_MS)
        val uri=I.CONTENT_URI.withId(beginMillis).withId(endMillis)
        val selection="visible=1 AND deleted=0 AND (eventStatus IS NULL OR eventStatus!=2)" +
            if(alarmsOnly) " AND hasAlarm=1 AND customAppPackage=?" else ""
        return checkNotNull(resolver.query(uri,projection(true),selection,if(alarmsOnly) arrayOf(OWNER) else null,"begin ASC")).use { c ->
            buildList { while(c.moveToNext() && size<5000) add(c.record()) }
        }
    }
    private fun records(selection:String,args:Array<String>,limit:Int=5000)=checkNotNull(resolver.query(E.CONTENT_URI,projection(false),
        "deleted=0 AND ($selection)",args,"dtstart ASC")).use { c -> buildList { while(c.moveToNext() && size<limit) add(c.record()) } }
    fun event(id:Long)=records("_id=?",arrayOf(id.toString()),1).firstOrNull()
    fun exceptions(id:Long)=records("original_id=?",arrayOf(id.toString()))
    fun byCalendar(id:Long)=records("calendar_id=?",arrayOf(id.toString()),5001)
    fun searchEvents(query:String,limit:Int=200):List<EventRecord> {
        val q=query.trim().take(200)
        if(q.isBlank()) return emptyList()
        val pattern="%" + q.replace("\\","\\\\").replace("%","\\%").replace("_","\\_") + "%"
        return records("visible=1 AND (eventStatus IS NULL OR eventStatus!=2) AND (title LIKE ? ESCAPE '\\' OR description LIKE ? ESCAPE '\\' OR eventLocation LIKE ? ESCAPE '\\')",arrayOf(pattern,pattern,pattern),limit.coerceIn(1,500))
    }
    fun remindersForEvent(id:Long):List<Int> = checkNotNull(resolver.query(R.CONTENT_URI,arrayOf(R.MINUTES),
        "event_id=? AND method IN (0,1)",arrayOf(id.toString()),"minutes ASC")).use { c -> buildList { while(c.moveToNext()) add(c.getInt(0)) } }
    fun localMinutes(id:Long):List<Int> = checkNotNull(resolver.query(R.CONTENT_URI,arrayOf(R.MINUTES),
        "event_id=? AND method=0",arrayOf(id.toString()),"minutes ASC")).use { c -> buildList { while(c.moveToNext()) add(c.getInt(0)) } }
    fun guests(id:Long):List<String> = checkNotNull(resolver.query(A.CONTENT_URI,arrayOf(A.ATTENDEE_EMAIL),
        "event_id=? AND attendeeRelationship=?",arrayOf(id.toString(),A.RELATIONSHIP_ATTENDEE.toString()),null)).use { c -> buildList { while(c.moveToNext()) c.getString(0)?.let { add(it) } } }

    private fun EventDraft.values():ContentValues {
        require(calendarId>0 && title.isNotBlank() && endMillis>=beginMillis)
        require(!allDay || (endMillis>beginMillis && beginMillis%DAY_MS==0L && endMillis%DAY_MS==0L))
        require(remindersMinutes.size<=8 && remindersMinutes.all { it in -1439..20160 })
        require((recurrenceRule?.length ?: 0)<=512)
        require(!repeats || endMillis>=beginMillis)
        val zone=if(allDay) "UTC" else ZoneId.of(timeZone).id
        return ContentValues().apply {
            put(E.CALENDAR_ID,calendarId);put(E.TITLE,title.trim());put(E.DTSTART,beginMillis)
            if(repeats){ putNull(E.DTEND);put(E.DURATION,duration()) } else { put(E.DTEND,endMillis);putNull(E.DURATION) }
            put(E.ALL_DAY,if(allDay) 1 else 0);put(E.EVENT_TIMEZONE,zone);put(E.EVENT_END_TIMEZONE,zone)
            put(E.EVENT_LOCATION,location);put(E.DESCRIPTION,description);put(E.RRULE,recurrenceRule);put(E.RDATE,rdate);put(E.EXDATE,exdate)
            put(E.HAS_ALARM,if(remindersMinutes.isEmpty()) 0 else 1)
            put(E.CUSTOM_APP_PACKAGE,OWNER);put(E.CUSTOM_APP_URI,source)
            uid?.let { put(E.UID_2445,it) }
        }
    }
    private fun MutableList<Op>.children(draft:EventDraft, local:Boolean, id:Long?=null, back:Int=0, replace:Boolean=false){
        fun Op.Builder.reference(column:String)=if(id==null) withValueBackReference(column,back) else withValue(column,id)
        fun remove(uri:Uri,filter:String) {
            val op=Op.newDelete(uri).withSelection("event_id=? AND $filter",arrayOf(id?.toString() ?: "0"))
            if(id==null) op.withSelectionBackReference(0,back)
            add(op.build())
        }
        if(replace) remove(R.CONTENT_URI,"method IN (0,1)")
        for(m in draft.remindersMinutes.distinct()) add(Op.newInsert(R.CONTENT_URI).reference(R.EVENT_ID)
            .withValue(R.METHOD,if(local) R.METHOD_DEFAULT else R.METHOD_ALERT).withValue(R.MINUTES,m).build())
        draft.attendees?.let { guests ->
            require(!local && guests.size<=100)
            // Leave unchanged rows intact, including replies already received from guests.
            val existing=if(replace && id!=null) guests(id).toSet() else emptySet()
            for(mail in existing-guests.toSet()) add(Op.newDelete(A.CONTENT_URI)
                .withSelection("event_id=? AND attendeeRelationship=? AND attendeeEmail=?",
                    arrayOf(id.toString(),A.RELATIONSHIP_ATTENDEE.toString(),mail)).build())
            for(mail in guests.distinct()-existing) {
                require(android.util.Patterns.EMAIL_ADDRESS.matcher(mail).matches())
                add(Op.newInsert(A.CONTENT_URI).reference(A.EVENT_ID).withValue(A.ATTENDEE_EMAIL,mail)
                    .withValue(A.ATTENDEE_TYPE,A.TYPE_REQUIRED).withValue(A.ATTENDEE_RELATIONSHIP,A.RELATIONSHIP_ATTENDEE)
                    .withValue(A.ATTENDEE_STATUS,A.ATTENDEE_STATUS_INVITED).build())
            }
        }
    }
    private fun apply(ops:ArrayList<Op>)=resolver.applyBatch(CalendarContract.AUTHORITY,ops)
    fun insertEvent(draft:EventDraft):Long = insertAll(listOf(draft)).single()
    fun insertAll(drafts:List<EventDraft>):List<Long> {
        require(drafts.size in 1..500)
        val calendar=writable(drafts.first().calendarId)
        val ops=arrayListOf<Op>()
        val indices=drafts.map { draft ->
            require(draft.calendarId==calendar.id)
            val values=draft.values()
            val adapter=calendar.owned && (draft.repeats || draft.syncId!=null)
            val uri=if(adapter) E.CONTENT_URI.localUri(calendar.accountName) else E.CONTENT_URI
            if(adapter) values.put(E._SYNC_ID,draft.syncId ?: "series:"+UUID.randomUUID())
            val index=ops.size
            ops.add(Op.newInsert(uri).withValues(values).build())
            ops.children(draft,calendar.local,back=index)
            index
        }
        // Keep a single atomic provider transaction within Binder's shared buffer.
        val parcel=android.os.Parcel.obtain()
        try { parcel.writeTypedList(ops); require(parcel.dataSize()<700000 && ops.size<=1000) { "日程批次过大" } } finally { parcel.recycle() }
        val result=apply(ops)
        val ids=indices.map { ContentUris.parseId(checkNotNull(result[it].uri)) }
        if(drafts.any { it.remindersMinutes.isNotEmpty() }) remindersChanged()
        return ids
    }
    fun updateEvent(id:Long,draft:EventDraft):Int { saveEvent(id,draft);return 1 }
    fun saveEvent(id:Long,draft:EventDraft):Long = synchronized(calendarLock) {
        val old=checkNotNull(event(id));val cal=writable(old.calendarId)
        if(old.calendarId!=draft.calendarId || (old.repeats && !draft.repeats)) {
            val target=writable(draft.calendarId)
            val result=CalendarEventMove(resolver).move(id,draft,draft.values(),cal,target)
            moveMarks(cal.id,target.id,result)
            remindersChanged()
            return@synchronized result.eventId
        }
        val values=draft.values().apply { remove(E.CALENDAR_ID) }
        val assign=cal.owned && draft.repeats && old.syncId==null
        if(assign) values.put(E._SYNC_ID,"series:"+UUID.randomUUID())
        val uri=E.CONTENT_URI.withId(id)
        val ops=arrayListOf(Op.newUpdate(if(assign) uri.localUri(cal.accountName) else uri).withValues(values).withExpectedCount(1).build())
        ops.children(draft,cal.local,id,replace=true)
        apply(ops)
        if(old.hasAlarm || draft.remindersMinutes.isNotEmpty()) remindersChanged()
        id
    }
    private fun moveMarks(source:Long,target:Long,result:CalendarMoveResult) {
        val changes=CalendarMovePolicy.markChanges(prefs.all,source,target,result.ids,result.instanceBegin)
        val removed=CalendarMovePolicy.removedMarkKeys(prefs.all,source,result.removedIds)
        if(changes.isEmpty() && removed.isEmpty()) return
        val edit=prefs.edit()
        for(key in removed) edit.remove(key)
        for((key,value) in changes) if(value==null) edit.remove(key) else edit.putBoolean(key,value)
        edit.apply()
    }
    fun replaceRecurringInstance(instance:EventRecord,draft:EventDraft):Long = exception(instance,draft,false)
    fun deleteRecurringInstance(instance:EventRecord):Long = exception(instance,instance.draft(),true)
    private fun exception(instance:EventRecord,draft:EventDraft,cancel:Boolean):Long {
        require(instance.repeats)
        val cal=writable(instance.calendarId)
        if(draft.calendarId!=instance.calendarId) {
            require(!cancel)
            val target=writable(draft.calendarId)
            val single=draft.copy(recurrenceRule=null,rdate=null,exdate=null,source=null)
            val result=CalendarEventMove(resolver).moveInstance(instance,single,single.values(),cal,target)
            moveMarks(cal.id,target.id,result)
            remindersChanged()
            return result.eventId
        }
        val parent=checkNotNull(event(instance.id))
        val single=draft.copy(recurrenceRule=null,rdate=null,exdate=null,source=null,remindersMinutes=if(cancel) emptyList() else draft.remindersMinutes)
        val values=single.values().apply {
            remove(E.CALENDAR_ID);remove(E.DTEND);remove(E.RRULE);remove(E.RDATE);remove(E.EXDATE)
            put(E.DURATION,single.duration());put(E.ORIGINAL_INSTANCE_TIME,instance.beginMillis)
            put(E.STATUS,if(cancel) E.STATUS_CANCELED else E.STATUS_CONFIRMED)
        }
        val ops=arrayListOf<Op>()
        if(parent.syncId==null && cal.owned) ops.add(Op.newUpdate(E.CONTENT_URI.withId(parent.id).localUri(cal.accountName))
            .withValue(E._SYNC_ID,"series:"+UUID.randomUUID()).withExpectedCount(1).build())
        val index=ops.size
        ops.add(Op.newInsert(E.CONTENT_EXCEPTION_URI.withId(parent.id)).withValues(values).build())
        ops.children(single,cal.local,back=index,replace=true)
        val result=apply(ops)
        remindersChanged()
        return ContentUris.parseId(checkNotNull(result[index].uri))
    }
    fun deleteEvent(id:Long):Int {
        val record=checkNotNull(event(id));val cal=writable(record.calendarId)
        val uri=E.CONTENT_URI.withId(id)
        val ops=arrayListOf<Op>()
        if(record.originalId!=null) {
            // Retain the cancellation so re-expanding the parent cannot resurrect this date.
            ops.add(Op.newUpdate(uri).withValue(E.STATUS,E.STATUS_CANCELED).withValue(E.HAS_ALARM,0)
                .withExpectedCount(1).build())
            ops.add(Op.newDelete(R.CONTENT_URI).withSelection("event_id=?",arrayOf(id.toString())).build())
        } else {
            if(cal.owned && record.repeats) {
                // CalendarProvider delegates exception deletion to the adapter for a nonempty _sync_id.
                ops.add(Op.newDelete(E.CONTENT_URI.localUri(cal.accountName))
                    .withSelection("original_id=? AND calendar_id=?",arrayOf(id.toString(),cal.id.toString())).build())
            }
            ops.add(Op.newDelete(if(cal.owned) uri.localUri(cal.accountName) else uri).withExpectedCount(1).build())
        }
        apply(ops)
        remindersChanged()
        return 1
    }
    private fun remindersChanged() {
        try { CalendarReminderScheduler.rebuild(app) } catch (_:Exception) {
            android.util.Log.w("CalendarReminder","Reschedule pending")
        }
    }
    companion object {
        private val calendarLock=Any()
        fun parseDuration(value:String?):Long {
            if(value==null) return 0
            val normalized=if(value.matches(Regex("P[0-9]+S"))) "PT"+value.drop(1) else value
            return runCatching { java.time.Duration.parse(normalized).toMillis() }.getOrDefault(0)
        }
    }
}
