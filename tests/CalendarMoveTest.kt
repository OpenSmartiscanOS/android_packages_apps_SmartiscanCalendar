package org.smartiscan.calendar.tests

import org.smartiscan.calendar.*
import android.content.*
import android.os.*
import android.provider.CalendarContract as Contract
import android.provider.CalendarContract.Events as E
import android.provider.CalendarContract.Calendars as C
import android.provider.CalendarContract.Attendees as A
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CalendarMoveTest:android.test.InstrumentationTestCase() {
    private val ctx get()=instrumentation.targetContext
    private val resolver get()=ctx.contentResolver
    private val repo get()=CalendarRepository(ctx)
    private val start=Instant.parse("2027-06-01T01:00:00Z").toEpochMilli()
    private val week=7*DAY_MS
    private fun fixture(test:(List<Long>,CalendarFixtureClient)->Unit) {
        val client=CalendarFixtureClient(instrumentation);val local=mutableListOf<Long>();var ids=emptyList<Long>()
        try {
            repeat(2) { n ->
                val id=repo.ensureSpecialCalendar("org.smartiscan.calendar.move."+client.batch+"."+client.token+"."+n,"LOCAL","P43 Local "+n,0xff4578ba.toInt())
                local.add(id);check(ctx.getSharedPreferences("p43-local-fixtures",0).edit().putLong(client.batch+"/"+client.token+"/"+n,id).commit())
            }
            ids=local+client.create().toList();test(ids,client)
        } finally {
            val prefs=ctx.getSharedPreferences("calendar",0);val edit=prefs.edit()
            for(key in prefs.all.keys) if(key.split('/').let { it.size>=3 && it[0] in listOf("star","done") && it[1].toLongOrNull() in ids }) edit.remove(key)
            edit.commit()
            for(id in local) repo.listCalendars(true).singleOrNull { it.id==id }?.let { repo.removeLocalCalendar(it) }
            val ledger=ctx.getSharedPreferences("p43-local-fixtures",0);val journal=ledger.edit()
            ledger.all.keys.filter { it.startsWith(client.batch+"/"+client.token+"/") }.forEach { journal.remove(it) };journal.commit()
            client.close()
        }
    }
    private fun event(cal:Long,title:String="P43 Move",repeat:Boolean=false,allDay:Boolean=false):Long {
        val at=if(allDay)start-start%DAY_MS else start
        return repo.insertEvent(EventDraft(cal,title,at,at+if(allDay)DAY_MS else 3600000,allDay,if(allDay)"UTC" else "Asia/Tokyo",
            location="Fixture room",description="Synthetic body",recurrenceRule=if(repeat)"FREQ=WEEKLY;COUNT=4" else null,remindersMinutes=listOf(15)))
    }
    private fun value(id:Long,column:String)=checkNotNull(resolver.query(E.CONTENT_URI,arrayOf(column),"_id=?",arrayOf(id.toString()),null)).use { if(it.moveToFirst()) it.getString(0) else null }
    private fun guests(id:Long)=checkNotNull(resolver.query(A.CONTENT_URI,arrayOf(A.ATTENDEE_EMAIL,A.ATTENDEE_STATUS,A.ATTENDEE_RELATIONSHIP),"event_id=?",arrayOf(id.toString()),"attendeeEmail ASC")).use { c -> buildList { while(c.moveToNext())add(listOf(c.getString(0),c.getString(1),c.getString(2))) } }
    private fun guest(id:Long,mail:String,status:Int) { checkNotNull(resolver.insert(A.CONTENT_URI,ContentValues().apply {
        put(A.EVENT_ID,id);put(A.ATTENDEE_EMAIL,mail);put(A.ATTENDEE_RELATIONSHIP,A.RELATIONSHIP_ATTENDEE);put(A.ATTENDEE_TYPE,A.TYPE_REQUIRED);put(A.ATTENDEE_STATUS,status)
    })) }
    private fun snapshot(cal:Long)=repo.queryInstances(start-1,start+5*week).filter { it.calendarId==cal }.map {
        listOf(it.title,it.beginMillis,it.endMillis,it.allDay,it.timeZone,it.location,it.description,repo.remindersForEvent(it.id))
    }
    private fun draft(id:Long,target:Long)=checkNotNull(repo.event(id)).draft(repo.remindersForEvent(id)).copy(calendarId=target)
    private fun key(kind:String,cal:Long,id:Long,begin:Long?=null)=kind+"/"+cal+"/"+id+if(begin==null)"" else "/"+begin
    private fun localUri(id:Long)=ContentUris.withAppendedId(C.CONTENT_URI,id).buildUpon().appendQueryParameter("caller_is_syncadapter","true")
        .appendQueryParameter("account_type","LOCAL").appendQueryParameter("account_name",repo.listCalendars(true).single { it.id==id }.accountName).build()
    fun testLocalMoveRetainsIdRepliesAndMarks()=fixture { c,_ ->
        val id=event(c[0]);guest(id,"accepted@fixture.invalid",A.ATTENDEE_STATUS_ACCEPTED)
        val before=checkNotNull(repo.event(id));val attendees=guests(id)
        val prefs=ctx.getSharedPreferences("calendar",0);prefs.edit().putBoolean(key("star",c[0],id),true).putBoolean(key("done",c[0],id),true).commit()
        assertEquals(id,repo.saveEvent(id,draft(id,c[1])))
        assertEquals(before.copy(calendarId=c[1],color=repo.event(id)!!.color),repo.event(id))
        assertEquals(attendees,guests(id));assertEquals(listOf(15),repo.remindersForEvent(id))
        assertFalse(prefs.contains(key("star",c[0],id)));assertTrue(prefs.getBoolean(key("star",c[1],id),false));assertTrue(prefs.getBoolean(key("done",c[1],id),false))
        assertEquals(id,repo.saveEvent(id,draft(id,c[0])));assertEquals(attendees,guests(id))
    }
    fun testAllDayMoveKeepsUtcAndReminder()=fixture { c,_ ->
        val id=event(c[0],allDay=true);val before=repo.event(id)!!
        assertEquals(id,repo.saveEvent(id,draft(id,c[1])))
        val after=repo.event(id)!!;assertEquals(before.beginMillis,after.beginMillis);assertEquals(before.endMillis,after.endMillis)
        assertEquals("UTC",after.timeZone);assertTrue(after.allDay);assertEquals(listOf(15),repo.localMinutes(id))
    }
    fun testLocalSeriesMovesModifiedAndCanceledExceptions()=fixture { c,_ ->
        val id=event(c[0],repeat=true);val items=repo.queryInstances(start-1,start+5*week).filter { it.id==id }
        val changed=repo.replaceRecurringInstance(items[1],items[1].draft(listOf(30)).copy(title="P43 changed",beginMillis=items[1].beginMillis+60000))
        repo.deleteRecurringInstance(items[2]);guest(changed,"declined@fixture.invalid",A.ATTENDEE_STATUS_DECLINED)
        val before=snapshot(c[0]);assertEquals(3,before.size);val exceptionIds=repo.exceptions(id).map { it.id };val attendeeRows=guests(changed)
        assertEquals(id,repo.saveEvent(id,draft(id,c[1])))
        assertEquals(before,snapshot(c[1]));assertTrue(snapshot(c[0]).isEmpty());assertEquals(exceptionIds,repo.exceptions(id).map { it.id })
        assertTrue(repo.exceptions(id).all { it.calendarId==c[1] && it.originalId==id });assertEquals(attendeeRows,guests(changed))
    }
    fun testSingleOccurrenceMoveKeepsSourceCancellation()=fixture { c,_ ->
        val id=event(c[0],repeat=true);val item=repo.queryInstances(start-1,start+5*week).filter { it.id==id }[1]
        val prefs=ctx.getSharedPreferences("calendar",0);prefs.edit().putBoolean(key("star",c[0],id,item.beginMillis),true).putBoolean(key("done",c[0],id,item.beginMillis),true).commit()
        val moved=repo.replaceRecurringInstance(item,item.draft(listOf(30)).copy(calendarId=c[1],recurrenceRule=null))
        assertTrue(moved!=id);assertFalse(repo.event(moved)!!.repeats);assertNull(repo.event(moved)!!.originalId)
        assertEquals(3,snapshot(c[0]).size);assertEquals(1,snapshot(c[1]).size)
        assertTrue(repo.exceptions(id).single().canceled);assertEquals(item.beginMillis,repo.exceptions(id).single().originalTime)
        assertTrue(prefs.getBoolean(key("star",c[1],moved),false));assertTrue(prefs.getBoolean(key("done",c[1],moved),false));assertFalse(prefs.contains(key("star",c[0],id,item.beginMillis)))
    }
    fun testMovingExistingExceptionDetachesAndCancelsIt()=fixture { c,_ ->
        val id=event(c[0],repeat=true);val item=repo.queryInstances(start-1,start+5*week).filter { it.id==id }[1]
        val ex=repo.replaceRecurringInstance(item,item.draft(listOf(30)).copy(title="P43 exception"))
        val moved=repo.saveEvent(ex,draft(ex,c[1]));assertTrue(moved!=ex)
        assertTrue(repo.event(ex)!!.canceled);assertEquals(id,repo.event(ex)!!.originalId);assertNull(repo.event(moved)!!.originalId)
        assertEquals(3,snapshot(c[0]).size);assertEquals(1,snapshot(c[1]).size)
    }
    fun testUnknownAndReadOnlyTargetsKeepTheSource()=fixture { c,_ ->
        val id=event(c[0]);val before=snapshot(c[0])
        try { repo.saveEvent(id,draft(id,Long.MAX_VALUE));fail("Unknown target accepted") } catch(_:NoSuchElementException) {}
        check(resolver.update(localUri(c[1]),ContentValues().apply { put(C.CALENDAR_ACCESS_LEVEL,C.CAL_ACCESS_READ) },null,null)==1)
        try { repo.saveEvent(id,draft(id,c[1]));fail("Read-only target accepted") } catch(_:NoSuchElementException) {}
        finally { resolver.update(localUri(c[1]),ContentValues().apply { put(C.CALENDAR_ACCESS_LEVEL,C.CAL_ACCESS_OWNER) },null,null) }
        assertEquals(before,snapshot(c[0]));assertTrue(snapshot(c[1]).isEmpty())
    }
    fun testSameSyncAccountKeepsItsRemoteId()=fixture { c,client ->
        val id=event(c[2]);client.seed(id);val sync=value(id,E._SYNC_ID)
        assertEquals(id,repo.saveEvent(id,draft(id,c[3])));assertEquals(sync,value(id,E._SYNC_ID));assertEquals(c[3],repo.event(id)!!.calendarId)
    }
    fun testCrossSyncAccountUsesNewIdAndSourceTombstone()=fixture { c,client ->
        val id=event(c[2]);guest(id,"yes@fixture.invalid",A.ATTENDEE_STATUS_ACCEPTED);guest(id,"no@fixture.invalid",A.ATTENDEE_STATUS_DECLINED)
        client.seed(id);val sync=value(id,E._SYNC_ID);val attendees=guests(id);val organizer=value(id,E.ORGANIZER)
        val moved=repo.saveEvent(id,draft(id,c[4]));assertTrue(moved!=id)
        assertEquals("1",value(id,E.DELETED));assertEquals(sync,value(id,E._SYNC_ID));assertNull(value(moved,E._SYNC_ID))
        assertEquals(attendees,guests(moved));assertEquals(organizer,value(moved,E.ORGANIZER));assertEquals(c[4],repo.event(moved)!!.calendarId)
    }
    fun testCrossSyncSeriesPreservesExceptionChainAndReplies()=fixture { c,client ->
        val id=event(c[2],repeat=true)
        // Model a server-owned recurrence before creating its edited/cancelled instances.
        // The receiver must never derive an expected result from an empty source snapshot.
        client.seed(id)
        val items=repo.queryInstances(start-1,start+5*week).filter { it.id==id };assertEquals(4,items.size)
        val ex=repo.replaceRecurringInstance(items[1],items[1].draft(listOf(30)).copy(title="P43 cross exception",beginMillis=items[1].beginMillis+60000))
        repo.deleteRecurringInstance(items[2]);guest(ex,"reply@fixture.invalid",A.ATTENDEE_STATUS_ACCEPTED)
        val oldExceptions=repo.exceptions(id);oldExceptions.forEach { client.seed(it.id) }
        val before=snapshot(c[2]);assertEquals(3,before.size);val replies=guests(ex)
        val moved=repo.saveEvent(id,draft(id,c[4]));assertTrue(moved!=id);assertEquals(before,snapshot(c[4]));assertTrue(snapshot(c[2]).isEmpty())
        val exceptions=repo.exceptions(moved);assertEquals(2,exceptions.size);assertTrue(exceptions.all { it.calendarId==c[4] && it.originalId==moved && it.syncId==null })
        assertEquals(oldExceptions.map { it.originalTime }.sortedBy { it },exceptions.map { it.originalTime }.sortedBy { it })
        assertEquals(replies,guests(exceptions.single { !it.canceled }.id));assertEquals("1",value(id,E.DELETED))
    }
    fun testLocalAndSyncReminderOwnershipChanges()=fixture { c,_ ->
        val id=event(c[0]);val moved=repo.saveEvent(id,draft(id,c[2]));assertNull(repo.event(id));assertTrue(repo.localMinutes(moved).isEmpty());assertEquals(listOf(15),repo.remindersForEvent(moved))
        val back=repo.saveEvent(moved,draft(moved,c[1]));assertEquals(listOf(15),repo.localMinutes(back));assertEquals(c[1],repo.event(back)!!.calendarId)
    }
    fun testFailedLastOperationRollsBackTheWholeMove()=fixture { c,_ ->
        val id=event(c[0]);val before=snapshot(c[0]);val source=repo.listCalendars(true).single { it.id==c[0] };val target=repo.listCalendars(true).single { it.id==c[2] }
        val draft=draft(id,target.id);val values=ContentValues().apply {
            put(E.CALENDAR_ID,target.id);put(E.TITLE,draft.title);put(E.DTSTART,draft.beginMillis);put(E.DTEND,draft.endMillis);put(E.EVENT_TIMEZONE,draft.timeZone)
        }
        val mover=CalendarEventMove(resolver) { ops ->
            ops.add(ContentProviderOperation.newAssertQuery(C.CONTENT_URI).withSelection("_id=?",arrayOf(Long.MAX_VALUE.toString())).withExpectedCount(1).build())
            resolver.applyBatch(Contract.AUTHORITY,ops)
        }
        try { mover.move(id,draft,values,source,target);fail("Expected atomic failure") } catch(_:OperationApplicationException) {}
        assertEquals(before,snapshot(c[0]));assertTrue(snapshot(c[2]).isEmpty());assertNotNull(repo.event(id))
    }
    fun testConcurrentTargetPermissionChangeRefusesMove()=fixture { c,_ ->
        val id=event(c[0]);val before=snapshot(c[0]);val source=repo.listCalendars(true).single { it.id==c[0] };val target=repo.listCalendars(true).single { it.id==c[1] }
        val draft=draft(id,target.id);val values=ContentValues().apply { put(E.CALENDAR_ID,target.id);put(E.TITLE,draft.title) }
        val mover=CalendarEventMove(resolver) { ops ->
            resolver.update(localUri(target.id),ContentValues().apply { put(C.CALENDAR_ACCESS_LEVEL,C.CAL_ACCESS_READ) },null,null)
            resolver.applyBatch(Contract.AUTHORITY,ops)
        }
        try { mover.move(id,draft,values,source,target);fail("Changed target permission accepted") } catch(_:OperationApplicationException) {}
        finally { resolver.update(localUri(target.id),ContentValues().apply { put(C.CALENDAR_ACCESS_LEVEL,C.CAL_ACCESS_OWNER) },null,null) }
        assertEquals(before,snapshot(c[0]));assertTrue(snapshot(c[1]).isEmpty())
    }
    fun testOtherReminderMethodsAreRetainedAcrossSyncAccounts()=fixture { c,_ ->
        val id=event(c[2])
        checkNotNull(resolver.insert(Contract.Reminders.CONTENT_URI,ContentValues().apply { put(Contract.Reminders.EVENT_ID,id);put(Contract.Reminders.METHOD,2);put(Contract.Reminders.MINUTES,60) }))
        val moved=repo.saveEvent(id,draft(id,c[4]))
        assertEquals("2",checkNotNull(resolver.query(Contract.Reminders.CONTENT_URI,arrayOf(Contract.Reminders.METHOD),"event_id=? AND minutes=60",arrayOf(moved.toString()),null)).use { check(it.moveToFirst());it.getString(0) })
    }
    fun testUnsupportedReminderTargetLeavesSourceUntouched()=fixture { c,_ ->
        val id=event(c[2]);val before=snapshot(c[2])
        checkNotNull(resolver.insert(Contract.Reminders.CONTENT_URI,ContentValues().apply { put(Contract.Reminders.EVENT_ID,id);put(Contract.Reminders.METHOD,2);put(Contract.Reminders.MINUTES,60) }))
        try { repo.saveEvent(id,draft(id,c[0]));fail("Unsupported reminder was discarded") } catch(_:IllegalArgumentException) {}
        assertEquals(before,snapshot(c[2]));assertTrue(snapshot(c[0]).isEmpty())
        assertEquals(1,checkNotNull(resolver.query(Contract.Reminders.CONTENT_URI,arrayOf(Contract.Reminders._ID),"event_id=? AND method=2",arrayOf(id.toString()),null)).use { it.count })
    }
    fun testConcurrentReplyChangeRefusesTheStaleCopy()=fixture { c,_ ->
        val id=event(c[0]);guest(id,"reply@fixture.invalid",A.ATTENDEE_STATUS_INVITED)
        val source=repo.listCalendars(true).single { it.id==c[0] };val target=repo.listCalendars(true).single { it.id==c[2] }
        val draft=draft(id,target.id);val values=ContentValues().apply {
            put(E.CALENDAR_ID,target.id);put(E.TITLE,draft.title);put(E.DTSTART,draft.beginMillis);put(E.DTEND,draft.endMillis);put(E.EVENT_TIMEZONE,draft.timeZone)
        }
        val mover=CalendarEventMove(resolver) { ops ->
            resolver.update(A.CONTENT_URI,ContentValues().apply { put(A.ATTENDEE_STATUS,A.ATTENDEE_STATUS_ACCEPTED) },"event_id=? AND attendeeEmail=?",arrayOf(id.toString(),"reply@fixture.invalid"))
            resolver.applyBatch(Contract.AUTHORITY,ops)
        }
        try { mover.move(id,draft,values,source,target);fail("Stale reply copy accepted") } catch(_:OperationApplicationException) {}
        assertEquals(source.id,repo.event(id)!!.calendarId);assertTrue(snapshot(target.id).isEmpty())
        assertEquals(A.ATTENDEE_STATUS_ACCEPTED.toString(),guests(id).single()[1])
    }

    fun testEndingRecurrenceUsesAStandaloneRecord()=fixture { c,_ ->
        val id=event(c[0],repeat=true);val item=repo.queryInstances(start-1,start+5*week).filter { it.id==id }[1]
        val ex=repo.replaceRecurringInstance(item,item.draft(listOf(30)).copy(title="P43 removed exception"))
        val prefs=ctx.getSharedPreferences("calendar",0);prefs.edit().putBoolean(key("star",c[0],ex),true).commit()
        val moved=repo.saveEvent(id,draft(id,c[1]).copy(recurrenceRule=null,rdate=null,exdate=null))
        assertTrue(moved!=id);assertNull(repo.event(id));assertNull(repo.event(ex));assertFalse(repo.event(moved)!!.repeats)
        assertTrue(snapshot(c[0]).isEmpty());assertEquals(1,snapshot(c[1]).size);assertFalse(prefs.contains(key("star",c[0],ex)))
    }
    fun testFixtureControlRequiresActualDumpPermission() {
        assertEquals(android.content.pm.PackageManager.PERMISSION_DENIED,ctx.checkSelfPermission(android.Manifest.permission.DUMP))
        CalendarFixtureClient(instrumentation).use { assertTrue(it.controlWithoutDumpIsRejected()) }
    }

}
