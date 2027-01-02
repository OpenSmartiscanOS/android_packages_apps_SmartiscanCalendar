package org.smartiscan.calendar.tests

import android.app.Instrumentation
import android.content.*
import android.os.*
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CalendarFixtureClient(private val instrumentation:Instrumentation):AutoCloseable {
    val token=UUID.randomUUID().toString().replace("-","")
    val batch=checkNotNull((instrumentation as android.test.InstrumentationTestRunner).arguments.getString("p43_batch_token")).also { require(it.matches(Regex("[0-9a-f]{32}"))) }
    private val ctx get()=instrumentation.targetContext
    private lateinit var binder:IBinder
    private val connected=CountDownLatch(1)
    private val connection=object:ServiceConnection {
        override fun onServiceConnected(name:ComponentName?,service:IBinder?) { binder=checkNotNull(service);connected.countDown() }
        override fun onServiceDisconnected(name:ComponentName?) {}
    }
    init {
        instrumentation.uiAutomation.adoptShellPermissionIdentity(android.Manifest.permission.DUMP)
        try {
            check(ctx.bindService(Intent().setComponent(ComponentName("org.smartiscan.calendar.tests","org.smartiscan.calendar.tests.CalendarAccountFixture")),connection,Context.BIND_AUTO_CREATE))
            check(connected.await(15,TimeUnit.SECONDS))
        } finally { instrumentation.uiAutomation.dropShellPermissionIdentity() }
    }
    private fun call(code:Int,id:Long?=null,controlToken:String=token):LongArray? {
        val data=Parcel.obtain();val reply=Parcel.obtain()
        instrumentation.uiAutomation.adoptShellPermissionIdentity(android.Manifest.permission.DUMP)
        try {
            data.writeInterfaceToken(CalendarAccountFixture.DESCRIPTOR);data.writeString(controlToken)
            if(code==CalendarAccountFixture.CREATE)data.writeString(batch)
            if(id!=null)data.writeLong(id)
            check(binder.transact(code,data,reply,0));reply.readException()
            return if(code==CalendarAccountFixture.CREATE)reply.createLongArray() else null
        } finally { instrumentation.uiAutomation.dropShellPermissionIdentity();data.recycle();reply.recycle() }
    }
    fun controlWithoutDumpIsRejected():Boolean {
        val data=Parcel.obtain();val reply=Parcel.obtain()
        try {
            data.writeInterfaceToken(CalendarAccountFixture.DESCRIPTOR);data.writeString(token)
            check(binder.transact(CalendarAccountFixture.CLEANUP,data,reply,0));reply.readException()
            return false
        } catch(_:SecurityException) { return true } finally { data.recycle();reply.recycle() }
    }
    fun create()=checkNotNull(call(CalendarAccountFixture.CREATE))
    fun seed(id:Long) { call(CalendarAccountFixture.SEED,id) }
    fun cleanupBatch() { call(CalendarAccountFixture.CLEANUP_BATCH,controlToken=batch) }
    override fun close() { try { call(CalendarAccountFixture.CLEANUP) } finally { ctx.unbindService(connection) } }
}
class CalendarMoveCleanupTest:android.test.InstrumentationTestCase() {
    fun testCleanupThisBatchOnly() {
        CalendarFixtureClient(instrumentation).use { client ->
            client.cleanupBatch()
            val ctx=instrumentation.targetContext;val repo=org.smartiscan.calendar.CalendarRepository(ctx)
            val state=ctx.getSharedPreferences("p43-local-fixtures",0);val edit=state.edit()
            for((key,value) in state.all) {
                if(!key.startsWith(client.batch+"/") || value !is Long) continue
                repo.listCalendars(true).singleOrNull { it.id==value }?.let {
                    require(it.owned && (it.accountName.startsWith("org.smartiscan.calendar.move."+client.batch+".") || it.accountName.startsWith("org.smartiscan.calendar.ui."+client.batch+".")))
                    repo.removeLocalCalendar(it)
                }
                edit.remove(key)
            }
            check(edit.commit());check(state.all.keys.none { it.startsWith(client.batch+"/") })
            org.smartiscan.calendar.CalendarReminderScheduler.rebuild(ctx)
        }
    }
}
