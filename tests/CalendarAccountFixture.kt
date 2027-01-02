package org.smartiscan.calendar.tests

import android.accounts.*
import android.app.Service
import android.content.*
import android.os.*
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars as C
import android.provider.CalendarContract.Events as E

/** This test APK has no INTERNET permission. These accounts never authenticate or contact a host. */
class CalendarFixtureAuthenticator:Service() {
    private val auth by lazy { object:AbstractAccountAuthenticator(this) {
        override fun editProperties(r:AccountAuthenticatorResponse?,type:String?)=Bundle()
        override fun addAccount(r:AccountAuthenticatorResponse?,type:String?,tokenType:String?,features:Array<out String>?,options:Bundle?)=Bundle().apply { putInt(AccountManager.KEY_ERROR_CODE,AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION) }
        override fun confirmCredentials(r:AccountAuthenticatorResponse?,a:Account?,options:Bundle?)=Bundle().apply { putBoolean(AccountManager.KEY_BOOLEAN_RESULT,false) }
        override fun getAuthToken(r:AccountAuthenticatorResponse?,a:Account?,type:String?,options:Bundle?)=Bundle().apply { putInt(AccountManager.KEY_ERROR_CODE,AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION) }
        override fun getAuthTokenLabel(type:String?)="Offline calendar fixture"
        override fun updateCredentials(r:AccountAuthenticatorResponse?,a:Account?,type:String?,options:Bundle?)=Bundle().apply { putInt(AccountManager.KEY_ERROR_CODE,AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION) }
        override fun hasFeatures(r:AccountAuthenticatorResponse?,a:Account?,features:Array<out String>?)=Bundle().apply { putBoolean(AccountManager.KEY_BOOLEAN_RESULT,false) }
    } }
    override fun onBind(intent:Intent?)=auth.iBinder
}
class CalendarFixtureSync:Service() {
    private val adapter by lazy { object:AbstractThreadedSyncAdapter(this,true) {
        override fun onPerformSync(account:Account?,extras:Bundle?,authority:String?,provider:ContentProviderClient?,result:SyncResult?) {
            // Deliberately no transport, credentials, mutation or external communication.
        }
    } }
    override fun onBind(intent:Intent?)=adapter.syncAdapterBinder
}
class CalendarAccountFixture:Service() {
    private val state by lazy { getSharedPreferences("p43-account-fixtures",0) }
    private fun validate(token:String) { require(token.matches(Regex("[0-9a-f]{32}"))) }
    private fun account(token:String,n:Int)=Account("p43-"+token+"-"+n+"@fixture.invalid",TYPE)
    private fun sync(uri:android.net.Uri,account:Account)=uri.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER,"true")
        .appendQueryParameter(C.ACCOUNT_NAME,account.name).appendQueryParameter(C.ACCOUNT_TYPE,account.type).build()
    private fun owns(token:String,id:Long):Boolean=(0..2).any { state.getLong("$token/calendar/$it",-1)==id }
    private fun create(token:String,batch:String):LongArray {
        validate(batch)
        check(!state.contains("$token/active"));check(state.edit().putBoolean("$token/active",true).putString("$token/batch",batch).commit())
        val manager=AccountManager.get(this)
        try {
            for(n in 0..1) {
                val account=account(token,n)
                check(manager.addAccountExplicitly(account,null,null))
                ContentResolver.setIsSyncable(account,CalendarContract.AUTHORITY,0)
                ContentResolver.setSyncAutomatically(account,CalendarContract.AUTHORITY,false)
            }
            return LongArray(3) { n ->
                val account=account(token,if(n==2)1 else 0)
                val id=ContentUris.parseId(checkNotNull(contentResolver.insert(sync(C.CONTENT_URI,account),ContentValues().apply {
                    put(C.ACCOUNT_NAME,account.name);put(C.ACCOUNT_TYPE,account.type);put(C.NAME,"P43Move"+token+"-"+n)
                    put(C.CALENDAR_DISPLAY_NAME,"P43 Move "+n);put(C.OWNER_ACCOUNT,account.name)
                    put(C.CALENDAR_COLOR,0xff417be0.toInt()+n*0x00101010);put(C.VISIBLE,1);put(C.SYNC_EVENTS,1)
                    put(C.CALENDAR_ACCESS_LEVEL,C.CAL_ACCESS_OWNER);put(C.CALENDAR_TIME_ZONE,"UTC")
                    put(C.MAX_REMINDERS,8);put(C.ALLOWED_REMINDERS,"0,1,2,3")
                })))
                check(state.edit().putLong("$token/calendar/$n",id).commit());id
            }
        } catch(e:Exception) { cleanup(token);throw e }
    }
    private fun seed(token:String,id:Long) {
        val cal=checkNotNull(contentResolver.query(E.CONTENT_URI,arrayOf(E.CALENDAR_ID),"_id=?",arrayOf(id.toString()),null)).use { check(it.moveToFirst());it.getLong(0) }
        check(owns(token,cal))
        val owner=if(cal==state.getLong("$token/calendar/2",-1))1 else 0
        check(contentResolver.update(sync(E.CONTENT_URI,account(token,owner)),ContentValues().apply {
            put(E._SYNC_ID,"remote-"+token+"-"+id);put(E.DIRTY,0)
        },"_id=? AND calendar_id=?",arrayOf(id.toString(),cal.toString()))==1)
    }
    private fun cleanup(token:String) {
        if(!state.getBoolean("$token/active",false)) return
        val manager=AccountManager.get(this)
        for(n in 0..2) {
            val id=state.getLong("$token/calendar/$n",-1)
            if(id<0) continue
            val account=account(token,if(n==2)1 else 0)
            val uri=sync(C.CONTENT_URI,account)
            contentResolver.delete(uri,"_id=? AND account_name=? AND account_type=?",arrayOf(id.toString(),account.name,account.type))
            check(checkNotNull(contentResolver.query(C.CONTENT_URI,arrayOf(C._ID),"_id=?",arrayOf(id.toString()),null)).use { it.count==0 })
        }
        for(n in 0..1) {
            val account=account(token,n)
            if(manager.getAccountsByType(TYPE).any { it==account }) check(manager.removeAccountExplicitly(account))
            check(manager.getAccountsByType(TYPE).none { it==account })
        }
        val edit=state.edit();state.all.keys.filter { it.startsWith("$token/") }.forEach { edit.remove(it) };check(edit.commit())
    }
    private val binder=object:Binder() {
        override fun onTransact(code:Int,data:Parcel,reply:Parcel?,flags:Int):Boolean {
            if(code==INTERFACE_TRANSACTION) { reply?.writeString(DESCRIPTOR);return true }
            if(code !in CREATE..CLEANUP_BATCH) return super.onTransact(code,data,reply,flags)
            enforceCallingPermission(android.Manifest.permission.DUMP,"Calendar fixture control")
            data.enforceInterface(DESCRIPTOR)
            val token=checkNotNull(data.readString());validate(token)
            when(code) {
                CREATE -> { val ids=create(token,checkNotNull(data.readString()));reply!!.writeNoException();reply.writeLongArray(ids) }
                SEED -> { seed(token,data.readLong());reply!!.writeNoException() }
                CLEANUP -> { cleanup(token);reply!!.writeNoException() }
                CLEANUP_BATCH -> {
                    val tokens=state.all.filter { it.key.endsWith("/batch") && it.value==token }.keys.map { it.substringBefore('/') }
                    tokens.forEach { cleanup(it) };reply!!.writeNoException()
                }
            }
            return true
        }
    }
    override fun onBind(intent:Intent?)=binder
    companion object {
        const val TYPE="org.smartiscan.calendar.tests.fixture"
        const val DESCRIPTOR="org.smartiscan.calendar.tests.CalendarAccountFixture"
        const val CREATE=1;const val SEED=2;const val CLEANUP=3;const val CLEANUP_BATCH=4
    }
}
