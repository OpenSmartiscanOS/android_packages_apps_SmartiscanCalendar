package org.smartiscan.calendar.tests

import org.smartiscan.calendar.*
import android.content.Intent
import android.content.ContentValues
import android.content.ContentUris
import android.provider.ContactsContract as Contacts
import android.provider.CalendarContract as Contract
import java.time.*
import java.util.UUID
import android.app.NotificationManager
import android.os.SystemClock

class CalendarDataTest:android.test.InstrumentationTestCase() {
    private val ctx get()=instrumentation.targetContext
    private val resolver get()=ctx.contentResolver
    private val repo get()=CalendarRepository(ctx)
    private fun fixture(test:(Long)->Unit) {
        val id=repo.ensureSpecialCalendar("org.smartiscan.calendar.smoke."+UUID.randomUUID(),"LOCAL","P43 test",0xff4578ba.toInt())
        try { test(id) } finally { repo.removeLocalCalendar(repo.listCalendars(true).single { it.id==id }) }
    }
    fun testWeekly()=fixture { cal ->
        val start=Instant.parse("2027-02-10T01:00:00Z").toEpochMilli()
        val week=7*86400000L
        val draft=EventDraft(cal,"P43 weekly",start,start+3600000,false,"Asia/Tokyo",recurrenceRule="FREQ=WEEKLY;COUNT=4",remindersMinutes=listOf(15))
        val id=repo.insertEvent(draft)
        fun instances()=repo.queryInstances(start-10,start+4*week).filter { it.calendarId==cal }
        val items=instances();assertEquals(4,items.size)
        val single=items[1]
        val changed=repo.replaceRecurringInstance(single,single.draft(listOf(30)).copy(title="P43 changed",beginMillis=single.beginMillis+60000))
        assertEquals(listOf(30),repo.remindersForEvent(changed))
        assertEquals(listOf(15),repo.remindersForEvent(id))
        repo.deleteRecurringInstance(items[2])
        val left=instances();assertEquals(listOf(start,start+week+60000,start+3*week),left.map { it.beginMillis })
        assertEquals("P43 changed",left[1].title)
        assertEquals(2,repo.exceptions(id).size)
        assertEquals(1,repo.searchEvents("P43 changed").count { it.calendarId==cal })
        repo.deleteEvent(changed)
        assertEquals(listOf(start,start+3*week),instances().map { it.beginMillis })
        repo.deleteEvent(id)
        assertEquals(0,instances().size)
        assertEquals(0,repo.exceptions(id).size)
    }
    fun testTransfer()=fixture { cal -> fixture { dest ->
        val start=Instant.parse("2027-03-01T01:00:00Z").toEpochMilli()
        val title="多字节，换行".repeat(9)+",;\\end"
        val draft=EventDraft(cal,title,start,start+3600000,false,"Asia/Tokyo",description="甲\n乙",
            recurrenceRule="FREQ=DAILY;COUNT=4",remindersMinutes=listOf(15))
        repo.insertEvent(draft)
        fun events(id:Long)=repo.queryInstances(start-1,start+5*DAY_MS).filter { it.calendarId==id }
        val original=events(cal)
        repo.replaceRecurringInstance(original[1],original[1].draft(listOf(30)).copy(title="例外"))
        repo.deleteRecurringInstance(original[2])
        repo.insertEvent(EventDraft(cal,"全天",start-3600000,start-3600000+2*DAY_MS,true,"UTC"))
        val bytes=CalendarTransfer.export(repo,cal)
        assertTrue(String(bytes).split("\r\n").all { it.toByteArray().size<=75 })
        val drafts=IcsParser.parse(bytes.inputStream()).map { it.toDraft(dest) }
        assertEquals(3,drafts.size)
        repo.insertAll(drafts)
        fun snapshot(id:Long)=events(id).map { listOf(it.title,it.description,it.allDay,it.beginMillis,it.endMillis,it.timeZone,repo.remindersForEvent(it.id)) }.sortedBy { it.toString() }
        assertEquals(4,events(cal).size)
        assertEquals(snapshot(cal),snapshot(dest))
    } }
    fun testLocalMigration()=fixture { cal ->
        val old=repo.listCalendars().single { it.id==cal }
        assertTrue(old.expandsInstances)
        val uri=ContentUris.withAppendedId(Contract.Calendars.CONTENT_URI,cal).buildUpon()
            .appendQueryParameter("caller_is_syncadapter","true").appendQueryParameter("account_name",old.accountName)
            .appendQueryParameter("account_type","LOCAL").build()
        resolver.update(uri,ContentValues().apply { put("sync_events",0) },null,null)
        val date=LocalDate.of(2018,8,3)
        val id=repo.insertEvent(EventDraft(cal,"P43 yearly",date.utcMillis(),date.utcMillis()+DAY_MS,true,"UTC",recurrenceRule="FREQ=YEARLY"))
        repo.ensureSpecialCalendar(old.accountName,"LOCAL",old.displayName,old.color)
        assertTrue(repo.listCalendars().single { it.id==cal }.expandsInstances)
        for(year in listOf(2027,2033,2049)) assertEquals("year=$year",1,repo.eventsForDay(date.withYear(year)).count { it.id==id })
    }
    fun testImport()=fixture { cal ->
        val raw="BEGIN:VCALENDAR\nBEGIN:VEVENT\nUID:a\nSUMMARY:P43 travel\nDTSTART;TZID=Asia/Tokyo:20270102T090000\nDTEND;TZID=Asia/Tokyo:20270102T100000\nEND:VEVENT\nBEGIN:VEVENT\nSUMMARY:P43 two\nDTSTART;VALUE=DATE:20270103\nDTEND;VALUE=DATE:20270105\nEND:VEVENT\nEND:VCALENDAR"
        val events=IcsParser.parse(raw.byteInputStream(),ZoneId.of("UTC"))
        val ids=repo.insertAll(events.map { it.toDraft(cal) })
        val zone=ZoneId.of("America/Los_Angeles")
        fun titles(day:Int)=repo.eventsForDay(LocalDate.of(2027,1,day),zone).filter { it.calendarId==cal }.map { it.title }
        assertEquals(listOf("P43 travel"),titles(1));assertTrue(titles(2).isEmpty())
        assertEquals(listOf("P43 two"),titles(3));assertEquals(titles(3),titles(4));assertTrue(titles(5).isEmpty())
        repo.updateEvent(ids[0],repo.event(ids[0])!!.draft().copy(title="P43 updated"))
        assertEquals(listOf("P43 updated"),titles(1))
        assertEquals("Asia/Tokyo",repo.event(ids[0])!!.timeZone)
        try { repo.insertAll(listOf(events[0].toDraft(cal),events[1].toDraft(cal).copy(title="")));fail() } catch (_:IllegalArgumentException) {}
        assertEquals(2,repo.byCalendar(cal).size)
    }
    // Only the fixture writer needs WRITE_CONTACTS. The actual sync runs as the app.
    private fun <T> contactWrite(block:()->T): T {
        val ui=instrumentation.uiAutomation
        ui.adoptShellPermissionIdentity(android.Manifest.permission.WRITE_CONTACTS)
        try { return block() } finally { ui.dropShellPermissionIdentity() }
    }
    fun testContactSync(){
        val kind=Contacts.CommonDataKinds.Event.CONTENT_ITEM_TYPE
        val raw=contactWrite { resolver.insert(Contacts.RawContacts.CONTENT_URI,ContentValues().apply { putNull("account_name");putNull("account_type") })!! }
        val rawId=ContentUris.parseId(raw)
        val target=repo.ensureSpecialCalendar("org.smartiscan.calendar.smoke."+UUID.randomUUID(),"LOCAL","P43 contacts",0xff5397ad.toInt())
        fun row(mime:String,value:String,type:Int)=contactWrite { resolver.insert(Contacts.Data.CONTENT_URI,ContentValues().apply {
            put("raw_contact_id",rawId);put("mimetype",mime);put("data1",value);put("data2",type)
        })!! }
        try {
            contactWrite { resolver.insert(Contacts.Data.CONTENT_URI,ContentValues().apply {put("raw_contact_id",rawId);put("mimetype",Contacts.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE);put("data1","P43 Sample")}) }
            val birth=row(kind,"--02-29",3);val other=row(kind,"2018-08-03",1);row(kind,"01-01",4)
            val sync=BirthdaySync(ctx,repo)
            fun load()=sync.syncSelected(rawId,target)
            assertEquals(3,load());val ids=repo.byCalendar(target).map { it.id }.toSet();assertEquals(3,ids.size)
            assertEquals(3,load());assertEquals(ids,repo.byCalendar(target).map {it.id}.toSet())
            fun count(day:String)=repo.eventsForDay(LocalDate.parse(day),ZoneId.of("UTC")).count { it.calendarId==target }
            val dates = listOf("2027-02-06", "2027-08-03", "2028-02-29", "2048-02-29", "2049-08-03")
            assertEquals(dates.toString(), List(dates.size) { 1 }, dates.map { count(it) })
            contactWrite { resolver.update(other,ContentValues().apply { put("data1","2018-08-04") },null,null)
            resolver.delete(birth,null,null) };assertEquals(2,load());assertEquals(2,repo.byCalendar(target).size)
            assertEquals(0,count("2027-08-03"));assertEquals(1,count("2027-08-04"))
        } finally {
            contactWrite { resolver.delete(raw,null,null) }
            repo.removeLocalCalendar(repo.listCalendars(true).single { it.id==target })
        }
    }
    fun testReplyDraft()=fixture { cal ->
        val start=Instant.parse("2027-02-10T01:00:00Z").toEpochMilli()
        val id=repo.insertEvent(EventDraft(cal,"P43 reply",start,start+3600000))
        assertNull(QuickResponse.load(ctx,id))
        fun guest(email:String,status:Int) {
            assertNotNull(resolver.insert(Contract.Attendees.CONTENT_URI,ContentValues().apply {
                put(Contract.Attendees.EVENT_ID,id)
                put(Contract.Attendees.ATTENDEE_EMAIL,email)
                put(Contract.Attendees.ATTENDEE_STATUS,status)
                put(Contract.Attendees.ATTENDEE_RELATIONSHIP,Contract.Attendees.RELATIONSHIP_ATTENDEE)
            }))
        }
        guest("declined@example.org",Contract.Attendees.ATTENDEE_STATUS_DECLINED)
        guest("guest@example.org",Contract.Attendees.ATTENDEE_STATUS_ACCEPTED)
        guest("GUEST@example.org",Contract.Attendees.ATTENDEE_STATUS_DECLINED)
        guest("bad address",Contract.Attendees.ATTENDEE_STATUS_ACCEPTED)
        val response=checkNotNull(QuickResponse.load(ctx,id))
        val draft=response.draft("P43 response")
        assertEquals(Intent.ACTION_SENDTO,draft.action)
        assertEquals("mailto",draft.scheme)
        assertEquals(listOf("guest@example.org"),draft.getStringArrayExtra(Intent.EXTRA_EMAIL)?.toList())
        assertEquals(listOf("declined@example.org"),draft.getStringArrayExtra(Intent.EXTRA_CC)?.toList())
        assertEquals("P43 reply",draft.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals("P43 response",draft.getStringExtra(Intent.EXTRA_TEXT))
        assertFalse(response.draft(null).hasExtra(Intent.EXTRA_TEXT))
        repo.deleteEvent(id)
        assertNull(QuickResponse.load(ctx,id))
    }
    fun testAlarm()=fixture { cal ->
        val nm=ctx.getSystemService(NotificationManager::class.java)
        assertTrue(nm.areNotificationsEnabled())
        val now=System.currentTimeMillis()
        val start=(now/1000+10)*1000
        val id=repo.insertEvent(EventDraft(cal,"P43 Alarm",start,start+3600000,remindersMinutes=listOf(0)))
        val key=""+id+"/"+start+"/0"
        fun active()=nm.activeNotifications.singleOrNull { it.tag==key }
        fun waitFor(timeout:Long,condition:()->Boolean){
            val deadline=SystemClock.elapsedRealtime()+timeout
            while(!condition() && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(200)
            assertTrue(condition())
        }
        waitFor(30000) { active()!=null }
        assertTrue(System.currentTimeMillis()>=start)
        val note=active()!!.notification
        assertEquals(2,note.actions.size)
        note.actions[0].actionIntent.send()
        val store=ctx.getSharedPreferences("calendar_alarms",0)
        waitFor(5000){active()==null && -store.getLong(key,0)-System.currentTimeMillis() in 590000L..600000L}
        CalendarReminderScheduler.rebuild(ctx)
        assertTrue(store.getLong(key,0)<0)
        note.actions[1].actionIntent.send()
        waitFor(5000){ !store.contains(key) }
        repo.deleteEvent(id)
        assertNull(active())
    }
}
