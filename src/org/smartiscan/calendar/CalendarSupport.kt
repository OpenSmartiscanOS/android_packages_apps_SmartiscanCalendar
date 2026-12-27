package org.smartiscan.calendar

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.CalendarContract
import android.provider.Settings
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

internal fun Context.canRead() = checkSelfPermission(Manifest.permission.READ_CALENDAR)==PackageManager.PERMISSION_GRANTED
internal fun Context.canWrite() = canRead() && checkSelfPermission(Manifest.permission.WRITE_CALENDAR)==PackageManager.PERMISSION_GRANTED
internal fun Context.displayZone()=getSharedPreferences("calendar",Context.MODE_PRIVATE).getString("timezone",null).zoneOrDefault()

/** Only DEFAULT rows on this app's local events are scheduled here. CalendarProvider handles ALERT rows. */
object CalendarReminderScheduler {
    const val FIRE="org.smartiscan.calendar.FIRE"
    const val SNOOZE="org.smartiscan.calendar.SNOOZE"
    const val DISMISS="org.smartiscan.calendar.DISMISS"
    const val ID=4303
    private const val CHANNEL="calendar_events"
    private const val REFRESH="refresh"
    private fun pending(ctx:Context,key:String,action:String=FIRE): PendingIntent {
        val intent=Intent(ctx,CalendarReminderReceiver::class.java).setAction(action).setData(Uri.parse("smartiscan://alarm/"+key))
        return PendingIntent.getBroadcast(ctx,0,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
    private fun set(ctx:Context,key:String,at:Long){
        val alarm=ctx.getSystemService(AlarmManager::class.java)
        val op=pending(ctx,key)
        if(alarm.canScheduleExactAlarms()) try {
            alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,op)
            return
        } catch (_:SecurityException) { /* permission changed between check and call */ }
        alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,op)
    }
    private fun Context.store()=getSharedPreferences("calendar_alarms",Context.MODE_PRIVATE)
    private fun Context.notifications()=getSystemService(NotificationManager::class.java)
    private fun Context.forget(key:String){
        getSystemService(AlarmManager::class.java).cancel(pending(this,key))
        notifications().cancel(key,ID)
        store().edit().remove(key).apply()
    }
    @Synchronized fun rebuild(ctx:Context){
        val now=System.currentTimeMillis()
        val old=ctx.store().all
        val targets=linkedMapOf<String,Long>()
        if(ctx.canRead()) {
            val repo=CalendarRepository(ctx)
            val local=repo.listCalendars().filter { it.local }.map { it.id }.toSet()
            val minutes=mutableMapOf<Long,List<Int>>()
            val zone=ZoneId.systemDefault()
            val triggers=mutableMapOf<String,Long>()
            val end=now+46*DAY_MS
            for(e in repo.queryInstances(now-2*DAY_MS,end,true)) {
                if(e.calendarId !in local) continue
                val start=if(e.allDay) e.date(zone).atStartOfDay(zone).toInstant().toEpochMilli() else e.beginMillis
                for(m in minutes.getOrPut(e.id) { repo.localMinutes(e.id) }) {
                    val key=""+e.id+"/"+e.beginMillis+"/"+m
                    val trigger=start-m*60000L
                    val saved=old[key] as? Long
                    if(saved!=null && saved<0) {
                        if(-saved>=now-6*3600000) triggers[key]=saved
                    } else if(trigger>now || (saved==trigger && trigger>=now-3600000)) triggers[key]=trigger
                }
            }
            val sorted=triggers.entries.sortedBy { kotlin.math.abs(it.value) }
            for(entry in sorted.take(160)) targets[entry.key]=entry.value
            val next=sorted.getOrNull(160)?.value?.let { kotlin.math.abs(it) } ?: Long.MAX_VALUE
            targets[REFRESH]=minOf(now+DAY_MS,maxOf(now+60000,next-60000))
        }
        val edit=ctx.store().edit()
        for(key in old.keys-targets.keys) {
            ctx.getSystemService(AlarmManager::class.java).cancel(pending(ctx,key));edit.remove(key)
        }
        for((key,at) in targets){
            set(ctx,key,kotlin.math.abs(at)); edit.putLong(key,at)
        }
        edit.apply()
        for(active in ctx.notifications().activeNotifications) {
            val key=active.tag ?: continue
            if(active.id==ID && (!ctx.canRead() || resolve(ctx,key)==null)) ctx.notifications().cancel(key,ID)
        }
    }
    private fun resolve(ctx:Context,key:String):EventRecord? {
        val fields=key.split('/')
        if(fields.size!=3 || !ctx.canRead()) return null
        val id=fields[0].toLongOrNull() ?: return null
        val begin=fields[1].toLongOrNull() ?: return null
        val minutes=fields[2].toIntOrNull() ?: return null
        val repo=CalendarRepository(ctx)
        if(minutes !in repo.localMinutes(id)) return null
        return repo.queryInstances(begin-1,begin+1,true).firstOrNull { it.id==id && it.beginMillis==begin }
    }
    @Synchronized fun receive(ctx:Context,intent:Intent) {
        val key=intent.data?.path?.trimStart('/') ?: return
        if(key==REFRESH){rebuild(ctx);return}
        if(intent.action==DISMISS){ctx.forget(key);return}
        val e=resolve(ctx,key) ?: return ctx.forget(key)
        if(intent.action==SNOOZE) {
            ctx.notifications().cancel(key,ID)
            val later=System.currentTimeMillis()+10*60000L
            ctx.store().edit().putLong(key,-later).apply()
            set(ctx,key,later)
            return
        }
        if(!ctx.store().contains(key)) return
        ctx.store().edit().remove(key).apply()
        val manager=ctx.notifications()
        val mode=ctx.getSharedPreferences("calendar",Context.MODE_PRIVATE).getInt("alertMode",0)
        if(mode==2 || !manager.areNotificationsEnabled()) return
        val channel=NotificationChannel(CHANNEL,"日历提醒",NotificationManager.IMPORTANCE_HIGH)
        val sound=Settings.System.getString(ctx.contentResolver,"smartiscan_ringtone_calendar")?.takeIf { it.isNotBlank() }
        if(sound!=null) channel.setSound(Uri.parse(sound),android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION_EVENT).build())
        manager.createNotificationChannel(channel)
        val alert=Intent(ctx,AlertActivity::class.java).setData(intent.data).putExtra("title",e.title).putExtra("begin",e.beginMillis).putExtra("event",e.id)
        val open=PendingIntent.getActivity(ctx,0,alert,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder=Notification.Builder(ctx,CHANNEL).setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setCategory(Notification.CATEGORY_REMINDER).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentTitle(e.title).setContentText(e.location.ifBlank { "日程提醒" }).setContentIntent(open).setAutoCancel(true)
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?,"稍后 10 分钟",pending(ctx,key,SNOOZE)).build())
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?,"忽略",pending(ctx,key,DISMISS)).build())
        if (runCatching { QuickResponse.load(ctx,e.id) }.getOrNull() != null) {
            val reply=Intent(ctx,QuickResponseActivity::class.java).setData(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI,e.id))
            builder.addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?,"快速回复",
                PendingIntent.getActivity(ctx,0,reply,PendingIntent.FLAG_IMMUTABLE)).setAuthenticationRequired(true).build())
        }
        if(mode==0 && manager.canUseFullScreenIntent()) builder.setFullScreenIntent(open,true)
        manager.notify(key,ID,builder.build())
    }
}
class CalendarReminderReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent) {
        val result=goAsync()
        CalendarApp.worker.execute {
            try {
                if(intent.action in setOf(CalendarReminderScheduler.FIRE,CalendarReminderScheduler.SNOOZE,CalendarReminderScheduler.DISMISS))
                    CalendarReminderScheduler.receive(context,intent)
                else {
                    CalendarReminderScheduler.rebuild(context)
                    if(context.getSharedPreferences("calendar",Context.MODE_PRIVATE).getBoolean("birthdays",false)) BirthdaySync.watch(context,true)
                }
            } catch (_:Exception) { android.util.Log.w("CalendarReminder","Calendar unavailable") } finally { result.finish() }
        }
    }
}
class AlertActivity:Activity() {
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        setShowWhenLocked(true);setTurnScreenOn(true)
        if(intent.data==null) return finish()
        fun send(action:String){
            sendBroadcast(Intent(this,CalendarReminderReceiver::class.java).setAction(action).setData(intent.data));finish()
        }
        val locked=getSystemService(KeyguardManager::class.java).isDeviceLocked
        AlertDialog.Builder(this).setTitle("日历提醒").setMessage(if(locked) "有一条日程提醒" else intent.getStringExtra("title"))
            .setPositiveButton("稍后 10 分钟"){_,_->send(CalendarReminderScheduler.SNOOZE)}
            .setNegativeButton("忽略"){_,_->send(CalendarReminderScheduler.DISMISS)}
            .setNeutralButton("查看"){_,_->
                startActivity(Intent(this,CalendarActivity::class.java).setAction(Intent.ACTION_VIEW).setData(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI,intent.getLongExtra("event",0))).putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME,intent.getLongExtra("begin",0)))
                send(CalendarReminderScheduler.DISMISS)
            }.setOnCancelListener { finish() }.show()
    }
}
