package org.smartiscan.calendar

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.CommonDataKinds.Event
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Calendar
import org.smartiscan.contacts.common.EventText
import org.smartiscan.ui.widget.LunarDate

// Public LunarDate.toSolar rolls invalid days over. Only accept an exact round trip.
object LunarYears {
    fun occurrences(seed:LunarDate, from:LocalDate):List<LocalDate> {
        require(seed.month in 1..12 && seed.day in 1..30)
        return (maxOf(1900,from.year-1)..2050).mapNotNull { year ->
            val expected=LunarDate(year,seed.month,seed.isLeapMonth,seed.day)
            val solar=expected.toSolar() ?: return@mapNotNull null
            if(LunarDate(solar)!=expected) return@mapNotNull null
            LocalDate.of(solar.get(Calendar.YEAR),solar.get(Calendar.MONTH)+1,solar.get(Calendar.DAY_OF_MONTH)).takeIf { it>=from }
        }
    }
    fun expand(draft:EventDraft, seed:LunarDate, until:LocalDate?=null):EventDraft {
        val zone=if(draft.allDay) ZoneOffset.UTC else draft.timeZone.zoneOrDefault()
        val start=draft.beginMillis.inZone(zone)
        val dates=occurrences(seed,start.toLocalDate()).filter { until==null || it<=until }
        require(dates.isNotEmpty() && dates.first()==start.toLocalDate())
        val extra=dates.drop(1).joinToString(",") { utcStamp.format(it.atTime(start.toLocalTime()).atZone(zone).toInstant()) }
        // Provider's exception URI requires an RRULE. Its first occurrence plus RDATE encodes the exact set.
        return draft.copy(recurrenceRule="FREQ=YEARLY;UNTIL=${utcStamp.format(start.toInstant())}",rdate=extra.ifEmpty { null },
            source="smartiscan://lunar/"+seed.month+"/"+seed.day+"/"+seed.isLeapMonth+"/"+(until?.toString() ?: ""))
    }
}

class BirthdaySync(private val context:Context,private val repository:CalendarRepository) {
    fun sync():Int = syncSelected(null,null)
    fun syncSelected(rawId:Long?,target:Long?):Int = synchronized(lock) {
        check(context.checkSelfPermission(Manifest.permission.READ_CONTACTS)==PackageManager.PERMISSION_GRANTED)
        val desired=linkedMapOf<String,EventDraft>()
        val seen=hashSetOf<String>()
        val rows=checkNotNull(context.contentResolver.query(Data.CONTENT_URI,arrayOf(Data._ID,Data.DISPLAY_NAME,Event.START_DATE,Event.TYPE),
            (if(rawId==null) "" else "raw_contact_id=$rawId AND ")+Data.MIMETYPE+"=? AND "+Event.TYPE+" IN (?,?,?)", arrayOf(Event.CONTENT_ITEM_TYPE,Event.TYPE_BIRTHDAY.toString(),Event.TYPE_ANNIVERSARY.toString(),EventText.TYPE_LUNAR.toString()),null))
        rows.use { c ->
            while(c.moveToNext()) {
                require(seen.size<5000)
                val key="contact-data:"+c.getLong(0)
                seen.add(key)
                val type=c.getInt(3)
                val raw=c.getString(2) ?: continue
                if(!raw.matches(Regex("(?:[0-9]{4}-|--)?[0-9]{1,2}-[0-9]{1,2}"))) continue
                val date=EventText.parse(raw) ?: continue
                val name=c.getString(1).orEmpty().ifBlank { "联系人" }.take(150)
                val title=name+if(type==Event.TYPE_ANNIVERSARY) "的纪念日" else "的生日"
                val draft=runCatching {
                    val lunar=if(type==EventText.TYPE_LUNAR) {
                        if(date.year!=0){ require(date.year in 1900..2050); LocalDate.of(date.year,date.month,date.day) }
                        EventText.lunarOf(date)
                    } else null
                    val first=if(lunar!=null) LunarYears.occurrences(lunar,LocalDate.of(maxOf(2000,date.year),1,1)).first()
                        else if(date.year>0) LocalDate.of(date.year,date.month,date.day) else LocalDate.of(2000,date.month,date.day)
                    require(first.year in 1..2199)
                    val item=EventDraft(0,title,first.utcMillis(),first.plusDays(1).utcMillis(),true,"UTC",recurrenceRule="FREQ=YEARLY;BYMONTH=${first.monthValue};BYMONTHDAY=${first.dayOfMonth}",syncId=key)
                    if(lunar!=null) LunarYears.expand(item,lunar) else item
                }.getOrNull() ?: continue
                desired[key]=draft
            }
        }
        // Never treat a failed/partial query or permission withdrawal as an empty phone book.
        check(context.checkSelfPermission(Manifest.permission.READ_CONTACTS)==PackageManager.PERMISSION_GRANTED)
        val id=target ?: repository.ensureSpecialCalendar(BIRTHDAYS,"LOCAL","生日和纪念日",0xffe66b6b.toInt())
        val current=repository.byCalendar(id)
        check(current.size<=5000)
        val existing=current.filter { it.syncId?.startsWith("contact-data:")==true }.associateBy { it.syncId }
        val inserts=mutableListOf<EventDraft>()
        for((key,value) in desired){
            val draft=value.copy(calendarId=id)
            val old=existing[key]
            if(old==null) inserts.add(draft)
            else if(old.title!=draft.title || old.beginMillis!=draft.beginMillis || old.rdate!=draft.rdate || old.recurrenceRule!=draft.recurrenceRule) repository.updateEvent(old.id,draft)
        }
        inserts.chunked(80).forEach { repository.insertAll(it) }
        for((key,value) in existing) if(key !in seen) repository.deleteEvent(value.id)
        desired.size
    }
    companion object {
        private val lock=Any()
        private const val JOB=43003
        fun watch(ctx:Context,enabled:Boolean){
            val scheduler=ctx.getSystemService(JobScheduler::class.java)
            if(!enabled) {scheduler.cancel(JOB);return}
            val uri=JobInfo.TriggerContentUri(Data.CONTENT_URI,JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS)
            scheduler.schedule(JobInfo.Builder(JOB,ComponentName(ctx,BirthdayJob::class.java)).addTriggerContentUri(uri)
                .addTriggerContentUri(JobInfo.TriggerContentUri(android.net.Uri.parse("content://com.android.contacts"),1))
                .setTriggerContentUpdateDelay(2000).setTriggerContentMaxDelay(30000).build())
        }
    }
}
class BirthdayJob: JobService(){
    override fun onStartJob(params:JobParameters):Boolean {
        CalendarApp.worker.execute {
            if(getSharedPreferences("calendar",MODE_PRIVATE).getBoolean("birthdays",false)) {
                BirthdaySync.watch(this,true)
                runCatching { BirthdaySync(this,CalendarRepository(this)).sync() }
            }
            jobFinished(params,false)
        }
        return true
    }
    override fun onStopJob(params:JobParameters)=true
}
