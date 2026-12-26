package org.smartiscan.calendar

import android.app.Application

class CalendarApp : Application() {
    companion object { val worker = java.util.concurrent.Executors.newSingleThreadExecutor() }
    override fun onCreate() {
        super.onCreate()
        IcsParser.apkPath = applicationInfo.sourceDir
    }
}
