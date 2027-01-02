package org.smartiscan.calendar

import android.content.ContentResolver
import android.content.ContentProviderOperation as Op
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Parcel
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars as C
import android.provider.CalendarContract.Events as E
import android.provider.CalendarContract.Reminders as R
import android.provider.CalendarContract.Attendees as A

/** A result may have new IDs when a different sync account must create its own records. */
data class CalendarMoveResult(val eventId:Long,val ids:Map<Long,Long>,val instanceBegin:Long?=null,val removedIds:Set<Long> = emptySet())

/** CalendarContract transactions preserve source sync tombstones and never copy sync-only fields. */
class CalendarEventMove(private val resolver:ContentResolver,
    private val transaction:((ArrayList<Op>)->Array<android.content.ContentProviderResult>)?=null) {
    private data class Row(val values:ContentValues,val reminders:List<ContentValues>,val attendees:List<ContentValues>) {
        val id get()=values.getAsLong(E._ID)
        val calendar get()=values.getAsLong(E.CALENDAR_ID)
        val parent get()=values.getAsLong(E.ORIGINAL_ID)
    }
    private fun Uri.withId(id:Long)=ContentUris.withAppendedId(this,id)
    private fun Uri.localUri(calendar:CalendarInfo)=buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER,"true")
        .appendQueryParameter(C.ACCOUNT_NAME,calendar.accountName)
        .appendQueryParameter(C.ACCOUNT_TYPE,CalendarContract.ACCOUNT_TYPE_LOCAL).build()
    private fun Cursor.values():ContentValues=ContentValues().also { values ->
        for(i in 0 until columnCount) when(getType(i)) {
            Cursor.FIELD_TYPE_NULL -> values.putNull(getColumnName(i))
            Cursor.FIELD_TYPE_INTEGER -> values.put(getColumnName(i),getLong(i))
            Cursor.FIELD_TYPE_FLOAT -> values.put(getColumnName(i),getDouble(i))
            Cursor.FIELD_TYPE_BLOB -> values.put(getColumnName(i),getBlob(i))
            else -> values.put(getColumnName(i),getString(i))
        }
    }
    private fun children(uri:Uri,columns:Array<String>,id:Long,limit:Int)=checkNotNull(resolver.query(uri,columns,
        "event_id=?",arrayOf(id.toString()),"_id ASC")).use { rows -> buildList {
        while(rows.moveToNext()) { require(size<limit) { "日程子项过多" };add(rows.values()) }
    } }
    private fun row(id:Long):Row {
        val values=checkNotNull(resolver.query(E.CONTENT_URI,eventColumns,"_id=? AND deleted=0",arrayOf(id.toString()),null)).use {
            check(it.moveToFirst()) { "日程已不存在" };it.values()
        }
        return Row(values,children(R.CONTENT_URI,reminderColumns,id,100),children(A.CONTENT_URI,attendeeColumns,id,100))
    }
    private fun series(root:Row):List<Row> {
        if(root.parent!=null) return listOf(root)
        val ids=checkNotNull(resolver.query(E.CONTENT_URI,arrayOf(E._ID),"original_id=? AND deleted=0",arrayOf(root.id.toString()),"_id ASC")).use {
            buildList { while(it.moveToNext()) { require(size<500) { "日程例外过多" };add(it.getLong(0)) } }
        }
        return listOf(root)+ids.map(::row).onEach { require(it.calendar==root.calendar) { "日程例外账户不一致" } }
    }
    private fun assertCalendar(ops:ArrayList<Op>,calendar:CalendarInfo,target:Boolean,visible:Boolean=target) {
        val assertion=Op.newAssertQuery(C.CONTENT_URI).withSelection("_id=? AND account_name=? AND account_type=? AND calendar_access_level>=?"+if(visible) " AND visible=1" else "",
            arrayOf(calendar.id.toString(),calendar.accountName,calendar.accountType,C.CAL_ACCESS_CONTRIBUTOR.toString()))
        if(target) checkNotNull(resolver.query(C.CONTENT_URI,arrayOf(C.MAX_REMINDERS,C.ALLOWED_REMINDERS),"_id=?",arrayOf(calendar.id.toString()),null)).use {
            check(it.moveToFirst());assertion.withValues(it.values())
        }
        ops.add(assertion.withExpectedCount(1).build())
    }
    private fun assertRow(ops:ArrayList<Op>,row:Row) {
        ops.add(Op.newAssertQuery(E.CONTENT_URI).withSelection("_id=? AND deleted=0",arrayOf(row.id.toString()))
            .withValues(row.values).withExpectedCount(1).build())
        // Assert the related rows too, so an arriving reply cannot be overwritten by a stale copy.
        for((uri,rows) in listOf(R.CONTENT_URI to row.reminders,A.CONTENT_URI to row.attendees)) {
            ops.add(Op.newAssertQuery(uri).withSelection("event_id=?",arrayOf(row.id.toString())).withExpectedCount(rows.size).build())
            for(child in rows) ops.add(Op.newAssertQuery(uri.withId(child.getAsLong("_id"))).withSelection("event_id=?",arrayOf(row.id.toString()))
                .withValues(child).withExpectedCount(1).build())
        }
    }
    private fun assertSeries(ops:ArrayList<Op>,root:Row,rows:List<Row>) {
        ops.add(Op.newAssertQuery(E.CONTENT_URI).withSelection("original_id=? AND deleted=0",arrayOf(root.id.toString())).withExpectedCount(rows.size-1).build())
    }
    private fun editedReminders(row:Row,draft:EventDraft,target:CalendarInfo)=
        row.reminders.filter { it.getAsInteger(R.METHOD) !in listOf(0,1) } + draft.remindersMinutes.distinct().map {
            ContentValues().apply { put(R.METHOD,if(target.local)0 else 1);put(R.MINUTES,it) }
        }
    private fun editable(row:Row)=ContentValues(row.values).apply {
        remove(E._ID);remove(E._SYNC_ID);remove(E.ORIGINAL_SYNC_ID)
        if(row.parent==null) { remove(E.ORIGINAL_ID);remove(E.ORIGINAL_INSTANCE_TIME);remove(E.ORIGINAL_ALL_DAY) }
    }
    private fun checkReminders(calendar:CalendarInfo,rows:List<ContentValues>) {
        val limits=checkNotNull(resolver.query(C.CONTENT_URI,arrayOf(C.MAX_REMINDERS,C.ALLOWED_REMINDERS),"_id=?",arrayOf(calendar.id.toString()),null)).use {
            check(it.moveToFirst());(if(it.isNull(0)) 8 else it.getInt(0)) to it.getString(1)
        }
        require(limits.first<0 || rows.size<=limits.first) { "目标日历不支持这些提醒" }
        val allowed=limits.second?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.toSet()
        require(allowed==null || rows.all { CalendarMovePolicy.reminderMethod(it.getAsInteger(R.METHOD),calendar.local) in allowed }) { "目标日历不支持这些提醒" }
    }
    private fun copyChildren(ops:ArrayList<Op>,row:Row,target:CalendarInfo,index:Int) {
        checkReminders(target,row.reminders)
        for(reminder in row.reminders) ops.add(Op.newInsert(R.CONTENT_URI).withValues(ContentValues(reminder).apply {
            remove(R._ID);remove(R.EVENT_ID);put(R.METHOD,CalendarMovePolicy.reminderMethod(getAsInteger(R.METHOD),target.local))
        }).withValueBackReference(R.EVENT_ID,index).build())
        for(attendee in row.attendees) ops.add(Op.newInsert(A.CONTENT_URI).withValues(ContentValues(attendee).apply {
            remove(A._ID);remove(A.EVENT_ID)
        }).withValueBackReference(A.EVENT_ID,index).build())
    }
    private fun deleteSource(ops:ArrayList<Op>,rows:List<Row>,source:CalendarInfo) {
        // Delete exceptions first. Server-owned rows retain their sync-adapter deletion records.
        for(row in rows.asReversed()) ops.add(Op.newDelete(if(source.owned) E.CONTENT_URI.withId(row.id).localUri(source) else E.CONTENT_URI.withId(row.id))
            .withExpectedCount(1).build())
    }
    private fun apply(ops:ArrayList<Op>)=run {
        val parcel=Parcel.obtain()
        try { parcel.writeTypedList(ops);require(ops.size<=1000 && parcel.dataSize()<700000) { "日程批次过大" } } finally { parcel.recycle() }
        transaction?.invoke(ops) ?: resolver.applyBatch(CalendarContract.AUTHORITY,ops)
    }
    fun move(id:Long,draft:EventDraft,values:ContentValues,source:CalendarInfo,target:CalendarInfo):CalendarMoveResult {
        require(source.writable && target.writable && !source.managed && !target.managed)
        val root=row(id);require(root.calendar==source.id)
        require(root.parent!=null || root.values.getAsString(E.ORIGINAL_SYNC_ID).isNullOrEmpty()) { "重复日程正在同步" }
        val endsRecurrence=(!root.values.getAsString(E.RRULE).isNullOrEmpty() || !root.values.getAsString(E.RDATE).isNullOrEmpty()) && !draft.repeats
        require(source.id!=target.id || endsRecurrence)
        if(root.parent!=null) return detach(root,draft,values,source,target)
        val rows=series(root)
        val ops=arrayListOf<Op>();assertCalendar(ops,source,false);assertCalendar(ops,target,true,source.id!=target.id);assertSeries(ops,root,rows);rows.forEach { assertRow(ops,it) }
        if(!endsRecurrence && CalendarMovePolicy.preservesEventId(source.accountName,source.accountType,target.accountName,target.accountType)) {
            // CalendarProvider only refreshes expanded instances when DTSTART is present.
            // Move every exception first, then update the parent with the complete draft.
            // Its final expansion must see the whole chain in the destination calendar.
            for(row in rows.drop(1)+root) {
                val update=if(row.id==id) ContentValues(values) else ContentValues().apply { put(E.CALENDAR_ID,target.id) }
                ops.add(Op.newUpdate(E.CONTENT_URI.withId(row.id)).withValues(update).withExpectedCount(1).build())
            }
            // The editor changes DEFAULT/ALERT reminders on the main record only.
            replaceReminders(ops,id,draft.remindersMinutes,target,root.reminders)
            updateGuests(ops,id,draft.attendees,target.local,root.attendees)
            apply(ops)
            return CalendarMoveResult(id,rows.associate { it.id to it.id })
        }
        val indices=linkedMapOf<Long,Int>()
        for(row in if(endsRecurrence) listOf(root) else rows) {
            val copy=editable(row).apply { put(E.CALENDAR_ID,target.id);if(row.id==id) putAll(values) }
            val op=Op.newInsert(E.CONTENT_URI).withValues(copy)
            if(row.parent!=null) op.withValueBackReference(E.ORIGINAL_ID,checkNotNull(indices[row.parent]))
            val index=ops.size;indices[row.id]=index;ops.add(op.build())
            val children=if(row.id==id) row.copy(reminders=editedReminders(row,draft,target),attendees=updatedGuests(root.attendees,draft.attendees,target.local)) else row
            copyChildren(ops,children,target,index)
        }
        deleteSource(ops,rows,source)
        val results=apply(ops)
        val ids=indices.mapValues { (_,index)->ContentUris.parseId(checkNotNull(results[index].uri)) }
        return CalendarMoveResult(checkNotNull(ids[id]),ids,instanceBegin=if(endsRecurrence) root.values.getAsLong(E.DTSTART) else null,
            removedIds=if(endsRecurrence) rows.map { it.id }.toSet() else emptySet())
    }
    private fun replaceReminders(ops:ArrayList<Op>,id:Long,minutes:List<Int>,target:CalendarInfo,existing:List<ContentValues>) {
        val rows=minutes.distinct().map { ContentValues().apply { put(R.METHOD,if(target.local)0 else 1);put(R.MINUTES,it) } }
        checkReminders(target,existing.filter { it.getAsInteger(R.METHOD) !in listOf(0,1) }+rows)
        ops.add(Op.newDelete(R.CONTENT_URI).withSelection("event_id=? AND method IN (0,1)",arrayOf(id.toString())).build())
        for(row in rows) ops.add(Op.newInsert(R.CONTENT_URI).withValues(row).withValue(R.EVENT_ID,id).build())
    }
    private fun updatedGuests(rows:List<ContentValues>,guests:List<String>?,local:Boolean):List<ContentValues> {
        if(guests==null || local) return rows
        require(guests.size<=100 && guests.all { android.util.Patterns.EMAIL_ADDRESS.matcher(it).matches() })
        val existing=rows.filter { it.getAsInteger(A.ATTENDEE_RELATIONSHIP)==A.RELATIONSHIP_ATTENDEE }
        val keep=rows.filter { it !in existing || it.getAsString(A.ATTENDEE_EMAIL) in guests }
        return keep+guests.distinct().filter { mail->existing.none { it.getAsString(A.ATTENDEE_EMAIL)==mail } }.map { mail -> ContentValues().apply {
            put(A.ATTENDEE_EMAIL,mail);put(A.ATTENDEE_TYPE,A.TYPE_REQUIRED);put(A.ATTENDEE_RELATIONSHIP,A.RELATIONSHIP_ATTENDEE);put(A.ATTENDEE_STATUS,A.ATTENDEE_STATUS_INVITED)
        } }
    }
    private fun updateGuests(ops:ArrayList<Op>,id:Long,guests:List<String>?,local:Boolean,rows:List<ContentValues>) {
        val updated=updatedGuests(rows,guests,local)
        val retained=updated.mapNotNull { it.getAsLong(A._ID) }.toSet()
        for(row in rows) if(row.getAsLong(A._ID) !in retained) ops.add(Op.newDelete(A.CONTENT_URI.withId(row.getAsLong(A._ID))).withExpectedCount(1).build())
        for(row in updated) if(!row.containsKey(A._ID)) ops.add(Op.newInsert(A.CONTENT_URI).withValues(row).withValue(A.EVENT_ID,id).build())
    }
    private fun detach(root:Row,draft:EventDraft,values:ContentValues,source:CalendarInfo,target:CalendarInfo):CalendarMoveResult {
        val parent=row(checkNotNull(root.parent));require(parent.calendar==source.id)
        val ops=arrayListOf<Op>();assertCalendar(ops,source,false);assertCalendar(ops,target,true);assertRow(ops,parent);assertRow(ops,root)
        val copy=editable(root).apply { putAll(values);remove(E.ORIGINAL_ID);remove(E.ORIGINAL_INSTANCE_TIME);remove(E.ORIGINAL_ALL_DAY) }
        val index=ops.size;ops.add(Op.newInsert(E.CONTENT_URI).withValues(copy).build())
        copyChildren(ops,root.copy(reminders=editedReminders(root,draft,target),attendees=updatedGuests(root.attendees,draft.attendees,target.local)),target,index)
        ops.add(Op.newUpdate(E.CONTENT_URI.withId(root.id)).withValue(E.STATUS,E.STATUS_CANCELED).withExpectedCount(1).build())
        ops.add(Op.newDelete(R.CONTENT_URI).withSelection("event_id=?",arrayOf(root.id.toString())).build())
        val newId=ContentUris.parseId(checkNotNull(apply(ops)[index].uri))
        return CalendarMoveResult(newId,mapOf(root.id to newId))
    }
    fun moveInstance(instance:EventRecord,draft:EventDraft,values:ContentValues,source:CalendarInfo,target:CalendarInfo):CalendarMoveResult {
        require(instance.repeats && source.id!=target.id && source.writable && target.writable && !source.managed && !target.managed)
        val root=row(instance.id);require(root.calendar==source.id && root.parent==null)
        val rows=series(root)
        val previous=rows.singleOrNull { it.values.getAsLong(E.ORIGINAL_INSTANCE_TIME)==instance.beginMillis }
        val copyFrom=previous ?: root
        val ops=arrayListOf<Op>();assertCalendar(ops,source,false);assertCalendar(ops,target,true,source.id!=target.id);assertSeries(ops,root,rows);rows.forEach { assertRow(ops,it) }
        val copy=editable(copyFrom).apply {
            putAll(values);remove(E.ORIGINAL_ID);remove(E.ORIGINAL_INSTANCE_TIME);remove(E.ORIGINAL_ALL_DAY)
            remove(E.RRULE);remove(E.RDATE);remove(E.EXRULE);remove(E.EXDATE);put(E.DTEND,draft.endMillis);putNull(E.DURATION)
        }
        val index=ops.size;ops.add(Op.newInsert(E.CONTENT_URI).withValues(copy).build())
        copyChildren(ops,copyFrom.copy(reminders=editedReminders(copyFrom,draft,target),attendees=updatedGuests(copyFrom.attendees,draft.attendees,target.local)),target,index)
        val cancelIndex=if(previous==null) {
            val at=ops.size
            ops.add(Op.newInsert(E.CONTENT_EXCEPTION_URI.withId(root.id)).withValue(E.ORIGINAL_INSTANCE_TIME,instance.beginMillis)
                .withValue(E.DTSTART,instance.beginMillis).withValue(E.DURATION,if(instance.allDay) "P"+(instance.endMillis-instance.beginMillis)/DAY_MS+"D" else "P"+(instance.endMillis-instance.beginMillis)/1000+"S")
                .withValue(E.STATUS,E.STATUS_CANCELED).build())
            at
        } else {
            ops.add(Op.newUpdate(E.CONTENT_URI.withId(previous.id)).withValue(E.STATUS,E.STATUS_CANCELED).withExpectedCount(1).build());null
        }
        val remove=Op.newDelete(R.CONTENT_URI).withSelection("event_id=?",arrayOf(previous?.id?.toString() ?: "0"))
        if(cancelIndex!=null) remove.withSelectionBackReference(0,cancelIndex)
        ops.add(remove.build())
        val newId=ContentUris.parseId(checkNotNull(apply(ops)[index].uri))
        return CalendarMoveResult(newId,mapOf(root.id to newId),instance.beginMillis)
    }
    companion object {
        private val eventColumns=arrayOf(E._ID,E.CALENDAR_ID,E._SYNC_ID,E.TITLE,E.EVENT_LOCATION,E.DESCRIPTION,E.EVENT_COLOR,E.STATUS,E.DTSTART,E.DTEND,E.DURATION,
            E.EVENT_TIMEZONE,E.EVENT_END_TIMEZONE,E.ALL_DAY,E.ACCESS_LEVEL,E.AVAILABILITY,E.HAS_ATTENDEE_DATA,E.ORGANIZER,E.GUESTS_CAN_MODIFY,E.GUESTS_CAN_INVITE_OTHERS,
            E.GUESTS_CAN_SEE_GUESTS,E.CUSTOM_APP_PACKAGE,E.CUSTOM_APP_URI,E.UID_2445,E.RRULE,E.RDATE,E.EXRULE,E.EXDATE,E.ORIGINAL_ID,E.ORIGINAL_SYNC_ID,E.ORIGINAL_INSTANCE_TIME,E.ORIGINAL_ALL_DAY)
        private val reminderColumns=arrayOf(R._ID,R.EVENT_ID,R.MINUTES,R.METHOD)
        private val attendeeColumns=arrayOf(A._ID,A.EVENT_ID,A.ATTENDEE_NAME,A.ATTENDEE_EMAIL,A.ATTENDEE_RELATIONSHIP,A.ATTENDEE_TYPE,A.ATTENDEE_STATUS,A.ATTENDEE_IDENTITY,A.ATTENDEE_ID_NAMESPACE)
    }
}
