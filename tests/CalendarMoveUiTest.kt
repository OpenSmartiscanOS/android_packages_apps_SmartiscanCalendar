package org.smartiscan.calendar.tests

import org.smartiscan.calendar.*
import android.content.*
import android.graphics.Rect
import android.os.*
import android.provider.CalendarContract
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import android.widget.TextView
import java.io.File
import java.time.Instant
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

class CalendarMoveUiTest:android.test.InstrumentationTestCase() {
    private val ctx get()=instrumentation.targetContext
    private val repo get()=CalendarRepository(ctx)
    private var activity:android.app.Activity?=null
    private lateinit var evidence:File
    private fun waitFor(check:()->Boolean) {
        val end=SystemClock.elapsedRealtime()+15000
        while(SystemClock.elapsedRealtime()<end) { if(check())return;SystemClock.sleep(100) }
        assertTrue("UI condition did not become ready",check())
    }
    private fun <T> onMain(block:()->T):T {
        if(Looper.myLooper()==Looper.getMainLooper()) return block()
        var result:Result<T>?=null
        instrumentation.runOnMainSync { result=runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }
    private fun views(view:View):List<View> = listOf(view)+if(view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun find(value:String):View?=onMain {
        WindowInspector.getGlobalWindowViews().asReversed().flatMap(::views).firstOrNull {
            it.isShown && (it.contentDescription?.toString()==value || (it is TextView && it.text.toString()==value))
        }
    }
    private data class TouchTarget(val view:View,val bounds:Rect)
    private data class TouchSample(val target:TouchTarget?,val diagnostic:JSONObject)
    private var clickSequence=0
    private fun rectJson(rect:Rect)=JSONArray(listOf(rect.left,rect.top,rect.right,rect.bottom))
    private fun pointJson(point:IntArray)=JSONArray(point.toList())
    private fun identity(view:View)=view.javaClass.name+"@"+Integer.toHexString(System.identityHashCode(view))
    private fun matches(view:View,value:String)=view.contentDescription?.toString()==value || (view is TextView && view.text.toString()==value)
    private fun touchSample(value:String):TouchSample=onMain {
        val candidates=JSONArray()
        val roots=JSONArray()
        var selected=false
        var target:TouchTarget?=null
        for((rootIndex,root) in WindowInspector.getGlobalWindowViews().asReversed().withIndex()) {
            val rootLocal=Rect();val rootLocalVisible=root.getLocalVisibleRect(rootLocal)
            val rootScreen=IntArray(2);root.getLocationOnScreen(rootScreen)
            val rootWindow=IntArray(2);root.getLocationInWindow(rootWindow)
            val rootClip=Rect(rootLocal).apply { offset(rootScreen[0],rootScreen[1]) }
            val insets=root.rootWindowInsets
            roots.put(JSONObject().put("root_index",rootIndex).put("root",identity(root))
                .put("attached",root.isAttachedToWindow).put("focused",root.hasWindowFocus())
                .put("shown",root.isShown).put("alpha",root.alpha.toDouble())
                .put("local_visible",rootLocalVisible).put("local_bounds",rectJson(rootLocal))
                .put("screen_location",pointJson(rootScreen)).put("window_location",pointJson(rootWindow))
                .put("screen_clip",rectJson(rootClip))
                .put("ime_visible",insets?.isVisible(WindowInsets.Type.ime())?:JSONObject.NULL)
                .put("ime_insets",insets?.getInsets(WindowInsets.Type.ime())?.toString()?:JSONObject.NULL)
                .put("system_bar_insets",insets?.getInsets(WindowInsets.Type.systemBars())?.toString()?:JSONObject.NULL))
            for(view in views(root).filter { matches(it,value) }) {
                val chosen=!selected && view.isShown
                if(chosen) selected=true
                val local=Rect();val localVisible=view.getLocalVisibleRect(local)
                val screen=IntArray(2);view.getLocationOnScreen(screen)
                val window=IntArray(2);view.getLocationInWindow(window)
                val global=Rect();val globalVisible=view.getGlobalVisibleRect(global)
                val screenBounds=Rect(global).apply { offset(rootScreen[0],rootScreen[1]) }
                val displayFrame=Rect();view.getWindowVisibleDisplayFrame(displayFrame)
                val oldClip=Rect(screenBounds);val oldIntersects=oldClip.intersect(displayFrame)
                val sameRootClip=Rect(screenBounds);val rootIntersects=rootLocalVisible && sameRootClip.intersect(rootClip)
                val rejected=when {
                    !chosen -> if(!view.isShown) "hidden" else "later-match"
                    !view.isAttachedToWindow -> "detached"
                    !view.hasWindowFocus() -> "window-unfocused"
                    !view.isEnabled -> "disabled"
                    view.alpha<=0f -> "transparent"
                    !globalVisible -> "global-invisible"
                    global.isEmpty -> "global-empty"
                    !oldIntersects -> "display-frame-disjoint"
                    oldClip.isEmpty -> "display-frame-empty"
                    else -> "accepted"
                }
                candidates.put(JSONObject().put("root_index",rootIndex).put("root",identity(root)).put("view",identity(view))
                    .put("chosen",chosen).put("shown",view.isShown).put("attached",view.isAttachedToWindow)
                    .put("focused",view.hasWindowFocus()).put("enabled",view.isEnabled).put("alpha",view.alpha.toDouble())
                    .put("clickable",view.isClickable).put("visibility",view.visibility)
                    .put("local_visible",localVisible).put("local_bounds",rectJson(local))
                    .put("global_visible",globalVisible).put("global_bounds",rectJson(global))
                    .put("screen_location",pointJson(screen)).put("window_location",pointJson(window))
                    .put("screen_bounds",rectJson(screenBounds)).put("visible_display_frame",rectJson(displayFrame))
                    .put("old_intersects",oldIntersects).put("old_intersection",rectJson(oldClip))
                    .put("root_intersects",rootIntersects).put("root_intersection",rectJson(sameRootClip))
                    .put("rejection",rejected))
                // Keep the previous selection and clip policy while collecting proof.
                if(chosen && rejected=="accepted") target=TouchTarget(view,oldClip)
            }
        }
        TouchSample(target,JSONObject().put("roots",roots).put("candidates",candidates)
            .put("selection",if(!selected) "no-shown-match" else if(target==null) "rejected" else "accepted"))
    }
    private fun recordTouch(sequence:Int,value:String,phase:String,sample:Int,stable:Int,diagnostic:JSONObject) {
        diagnostic.put("click",sequence).put("value",value).put("phase",phase).put("sample",sample)
            .put("stable",stable).put("uptime_ms",SystemClock.uptimeMillis())
        File(evidence,"touch-targets.jsonl").appendText(diagnostic.toString()+"\n")
    }
    private fun click(value:String) {
        val sequence=++clickSequence
        instrumentation.waitForIdleSync()
        var previous:TouchTarget?=null
        var stable=0
        var sampleCount=0
        waitFor {
            val sample=touchSample(value)
            val current=sample.target
            stable=if(current!=null && current.view===previous?.view && current.bounds==previous?.bounds) stable+1 else 0
            previous=current
            recordTouch(sequence,value,"wait",++sampleCount,stable,sample.diagnostic)
            stable>=2
        }
        val target=checkNotNull(previous)
        val beforeDown=touchSample(value)
        recordTouch(sequence,value,"before-down",++sampleCount,stable,beforeDown.diagnostic)
        assertEquals("Touch target moved before DOWN: "+value,target,beforeDown.target)
        val downTime=SystemClock.uptimeMillis()
        fun inject(action:Int) {
            val event=MotionEvent.obtain(downTime,SystemClock.uptimeMillis(),action,target.bounds.exactCenterX(),target.bounds.exactCenterY(),0)
            event.source=InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue("Touch injection failed: "+value+" action="+action,instrumentation.uiAutomation.injectInputEvent(event,true)) } finally { event.recycle() }
            File(evidence,"touch-targets.jsonl").appendText(JSONObject().put("click",sequence).put("value",value)
                .put("phase","injected").put("action",action).put("screen_bounds",rectJson(target.bounds))
                .put("uptime_ms",SystemClock.uptimeMillis()).toString()+"\n")
        }
        // AdapterView rows dispatch item selection from real pointer events.
        var pointerDown=false
        try {
            inject(MotionEvent.ACTION_DOWN);pointerDown=true
            SystemClock.sleep(60);inject(MotionEvent.ACTION_UP);pointerDown=false
        } finally {
            if(pointerDown) runCatching { inject(MotionEvent.ACTION_CANCEL) }
        }
        instrumentation.waitForIdleSync();SystemClock.sleep(150)
    }
    private fun captureFailure(failure:Throwable) {
        File(evidence,"failure.txt").writeText(failure.stackTraceToString())
        runCatching {
            val bitmap=checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            try { File(evidence,"failure.png").outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)) } } finally { bitmap.recycle() }
        }.onFailure { File(evidence,"failure-screenshot.txt").writeText(it.stackTraceToString()) }
        runCatching {
            File(evidence,"failure-tree.txt").writeText(onMain {
                WindowInspector.getGlobalWindowViews().asReversed().joinToString("\n") { root ->
                    views(root).joinToString("\n") { view ->
                        val bounds=Rect();val visible=view.getGlobalVisibleRect(bounds)
                        view.javaClass.name+" shown="+view.isShown+" focused="+view.hasWindowFocus()+" enabled="+view.isEnabled+" clickable="+view.isClickable+" visible="+visible+" bounds="+bounds.toShortString()+" text="+(view as? TextView)?.text+" description="+view.contentDescription
                    }
                }
            })
        }.onFailure { File(evidence,"failure-tree-error.txt").writeText(it.stackTraceToString()) }
    }
    private fun capture(name:String,caption:String) {
        val bitmap=checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(evidence,name+".png").outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)) };bitmap.recycle()
        val geometry=onMain {
            val view=checkNotNull(find(caption))
            val rect=Rect();check(view.getGlobalVisibleRect(rect))
            "caption="+caption+"\nbounds="+rect.toShortString()+"\nclickable="+view.isClickable+"\narrow="+((view as? TextView)?.compoundDrawables?.get(2)!=null)+"\n"
        }
        File(evidence,name+".txt").writeText(geometry)
    }
    private fun fixture(repeat:Boolean=false,test:(Long,Long,Long)->Unit) {
        val token=UUID.randomUUID().toString().replace("-","")
        val batch=checkNotNull((instrumentation as android.test.InstrumentationTestRunner).arguments.getString("p43_batch_token")).also { require(it.matches(Regex("[0-9a-f]{32}"))) }
        evidence=File(ctx.filesDir,"p43-account-ui-"+token);check(!evidence.exists() && evidence.mkdir())
        val ids=mutableListOf<Long>()
        try {
            for(n in 0..1) {
                val id=repo.ensureSpecialCalendar("org.smartiscan.calendar.ui."+batch+"."+token+"."+n,"LOCAL","P43 UI "+n,0xff4678ba.toInt())
                ids.add(id);check(ctx.getSharedPreferences("p43-local-fixtures",0).edit().putLong(batch+"/"+token+"/"+n,id).commit())
            }
            val at=Instant.parse("2027-06-01T01:00:00Z").toEpochMilli()
            val id=repo.insertEvent(EventDraft(ids[0],"P43 UI content",at,at+3600000,false,"Asia/Tokyo",location="Fixture room",description="Synthetic UI body",
                recurrenceRule=if(repeat)"FREQ=WEEKLY;COUNT=4" else null,remindersMinutes=listOf(15)))
            activity=instrumentation.startActivitySync(Intent(Intent.ACTION_VIEW,ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI,id),ctx,CalendarActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            click("编辑")
            if(repeat) click("整个重复日程")
            waitFor { find("P43 UI content") is android.widget.EditText }
            test(id,ids[0],ids[1])
        } catch(failure:Throwable) {
            runCatching { captureFailure(failure) }.onFailure { failure.addSuppressed(it) }
            throw failure
        } finally {
            activity?.let { onMain { it.finish() } };instrumentation.waitForIdleSync()
            for(id in ids) repo.listCalendars(true).singleOrNull { it.id==id }?.let { repo.removeLocalCalendar(it) }
            val ledger=ctx.getSharedPreferences("p43-local-fixtures",0);val journal=ledger.edit()
            ledger.all.keys.filter { it.startsWith(batch+"/"+token+"/") }.forEach { journal.remove(it) };journal.commit()
            instrumentation.sendStatus(0,Bundle().apply { putString("p43_ui_evidence",evidence.absolutePath) })
        }
    }
    fun testOrdinaryEditorArrowCancelAndSave()=fixture { id,source,target ->
        val before=checkNotNull(repo.event(id))
        val label=checkNotNull(find("P43 UI 0")) as TextView
        assertTrue(onMain { label.isClickable && label.compoundDrawables[2]!=null })
        capture("editor-before","P43 UI 0")
        click("P43 UI 0");capture("account-menu","P43 UI 1");click("Cancel")
        assertEquals(before,repo.event(id))
        click("P43 UI 0");click("P43 UI 1")
        capture("editor-selected","P43 UI 1")
        assertEquals(source,repo.event(id)!!.calendarId);assertEquals("P43 UI content",onMain { (find("P43 UI content") as TextView).text.toString() })
        click("完成");waitFor { repo.event(id)?.calendarId==target }
        assertEquals(before.title,repo.event(id)!!.title);assertEquals(before.description,repo.event(id)!!.description)
    }
    fun testSelectingCurrentAccountAndCancelDoesNotWrite()=fixture { id,source,_ ->
        val before=checkNotNull(repo.event(id));val reminders=repo.remindersForEvent(id)
        click("P43 UI 0");click("P43 UI 0")
        capture("same-account","P43 UI 0")
        click("取消");assertEquals(source,repo.event(id)!!.calendarId);assertEquals(before,repo.event(id));assertEquals(reminders,repo.remindersForEvent(id))
    }
    fun testWholeSeriesEditorHasWorkingAccountChoice()=fixture(test={ id,_,target ->
        capture("series-before","P43 UI 0")
        click("P43 UI 0");click("P43 UI 1");capture("series-selected","P43 UI 1")
        click("完成");waitFor { repo.event(id)?.calendarId==target }
        val at=repo.event(id)!!.beginMillis
        assertEquals(4,repo.queryInstances(at-1,at+5*7*DAY_MS).count { it.calendarId==target && it.id==id })
    },repeat=true)
}
