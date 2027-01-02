package org.smartiscan.calendar

import android.Manifest
import android.app.*
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.CalendarContract as Contract
import android.view.*
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.*
import android.util.TypedValue
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields
import java.util.Calendar
import org.smartiscan.sdk.theme.ThemeManager
import org.smartiscan.ui.Design
import org.smartiscan.ui.Fonts
import org.smartiscan.ui.PageBackground
import org.smartiscan.ui.SolarCalendar
import org.smartiscan.ui.app.MenuDialog
import org.smartiscan.ui.app.TimePickerDialog as ReminderTimeDialog
import org.smartiscan.ui.widget.NumberPicker as RepeatWheel
import org.smartiscan.ui.widget.ListItem
import org.smartiscan.ui.widget.ListItem.GroupPosition
import org.smartiscan.ui.widget.ListItemCheck
import org.smartiscan.ui.widget.ListItemSwitch
import org.smartiscan.ui.widget.ListItemText
import org.smartiscan.ui.widget.TextField
import org.smartiscan.ui.widget.LunarDate

class CalendarActivity : Activity() {
    private val themes by lazy { ThemeManager.from(this) }
    private val listener = ThemeManager.ThemeListener {
        if (searching && currentFocus is EditText) focusQuery=true
        render()
    }
    private val repository by lazy { CalendarRepository(this) }
    private val prefs by lazy { getSharedPreferences("calendar", MODE_PRIVATE) }
    private val executor = CalendarApp.worker
    private var selected = LocalDate.now()
    private var mode = CalendarMode.MONTH
    private val mainHandler = Handler(Looper.getMainLooper())
    private val tabs = CalendarTabs({ task, delay -> mainHandler.postDelayed(task, delay) },
        mainHandler::removeCallbacks) { next, date ->
        selected = date
        show(next)
    }
    private var previous = CalendarMode.MONTH
    private var events = emptyList<EventRecord>()
    private var calendars = emptyList<CalendarInfo>()
    private var forecast = emptyMap<LocalDate, String>()
    private val weather get() = forecast[selected]
    private val weatherObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { if (mainMode) refreshData() }
    }
    @Volatile private var generation = 0
    private var searchText = ""
    private var searching = false
    private var listTab = 1
    private var focusQuery = false
    private var searchResults: LinearLayout? = null
    private var searchShade: View? = null
    private fun tag(item:EventRecord,kind:String) = "$kind/"+item.calendarId+"/"+item.id+if(item.repeats) "/"+item.beginMillis else ""
    private fun marked(item:EventRecord,kind:String)=prefs.getBoolean(tag(item,kind),false)
    private fun toggleMark(item:EventRecord,kind:String) {
        val key=tag(item,kind)
        val edit=prefs.edit()
        if(marked(item,kind)) edit.remove(key) else edit.putBoolean(key,true)
        edit.apply(); render()
    }
    private var exportId=-1L
    private var pending: Intent? = null
    private val zone get() = displayZone()
    private val firstDay get() = DayOfWeek.of(prefs.getInt("firstDay", 7))
    private val week get() = WeekFields.of(firstDay, 1)
    private val weekStart get() = selected.minusDays(selected.get(week.dayOfWeek()).toLong()-1)
    private val mainMode get() = mode in listOf(CalendarMode.MONTH, CalendarMode.WEEK, CalendarMode.DAY)
    private val showLunar get() = prefs.getBoolean("show_lunar", true)
    private fun px(n: Int) = Design.px(this,n.toFloat())
    private fun message(text: String) = Toast.makeText(this,text,Toast.LENGTH_SHORT).show()
    private fun label(value: String, size: Int = 38, tint: Int = 0xff666666.toInt()) = TextView(this).apply {
        text=value; gravity=Gravity.CENTER; includeFontPadding=false; setTextColor(tint)
        setTextSize(TypedValue.COMPLEX_UNIT_PX,Design.textPx(context,size.toFloat()))
    }
    private fun panel(fill: Int = Color.WHITE, radius: Int = 20) = GradientDrawable().apply {
        setColor(fill); cornerRadius=px(radius).toFloat(); setStroke(px(1),0xffdddddd.toInt())
    }
    private fun column() = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    private fun LinearLayout.box(view: View, height: Int, top: Int=0) = addView(view,LinearLayout.LayoutParams(MATCH_PARENT,px(height)).apply {
        setMargins(px(30),px(top),px(30),0)
    })
    private fun FrameLayout.place(view:View,x:Int,y:Int,w:Int,h:Int) = addView(view,FrameLayout.LayoutParams(px(w),px(h)).apply {
        leftMargin=px(x); topMargin=px(y)
    })
    private fun <T> runTask(work:()->T, result:(T)->Unit) {
        executor.execute {
            val value = runCatching(work)
            mainExecutor.execute {
                if(!isDestroyed && !isFinishing) value.fold(result) { message(if(it is CalendarTransfer.UnsupportedDates) "日历包含农历重复或附加日期，无法无损导出或复制" else "操作失败，请检查权限和日历数据") }
            }
        }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.decorView.windowInsetsController?.setSystemBarsAppearance(WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
        if(state!=null) {
            listTab=state.getInt("tab",1); searching=state.getBoolean("searching")
            searchText=state.getString("query","")
            exportId=state.getLong("exportId",-1L)
            selected=LocalDate.ofEpochDay(state.getLong("date")); mode=CalendarMode.valueOf(state.getString("mode","MONTH"))
            previous=CalendarMode.valueOf(state.getString("previous","MONTH"))
        } else pending=intent
        onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
        if(!canWrite()) requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR,Manifest.permission.WRITE_CALENDAR),70)
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); pending=intent; dispatch() }
    override fun onStart() {
        super.onStart()
        themes.addListener(mainExecutor,listener)
        executor.execute {
            // The weather package can be omitted by the product configuration.
            runCatching {
                contentResolver.registerContentObserver(CalendarWeather.uri, false, weatherObserver)
                contentResolver.registerContentObserver(Settings.Secure.getUriFor(CalendarWeather.UNIT), false, weatherObserver)
            }
        }
        render(); refreshData()
    }
    override fun onResume() { super.onResume(); dispatch() }
    override fun onStop() {
        tabs.cancel()
        generation++; themes.removeListener(listener)
        executor.execute { contentResolver.unregisterContentObserver(weatherObserver) }
        super.onStop()
    }
    override fun onSaveInstanceState(state: Bundle) {
        state.putInt("tab",listTab); state.putBoolean("searching",searching); state.putString("query",searchText)
        state.putLong("exportId",exportId)
        state.putLong("date",selected.toEpochDay()); state.putString("mode",mode.name); state.putString("previous",previous.name)
        super.onSaveInstanceState(state)
    }
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,results:IntArray) {
        super.onRequestPermissionsResult(code,permissions,results)
        if(code==70 && canWrite()) { refreshData(); dispatch() }
        if(code==72) {
            if(results.firstOrNull()==PackageManager.PERMISSION_GRANTED) birthdays(true)
            else render()
        }
    }
    private fun dispatch() {
        if(!canWrite()) return
        val request=pending ?: return
        pending=null
        if(request.action==Intent.ACTION_INSERT && request.data==null && request.type=="vnd.android.cursor.dir/event") {
            editor(null,request); return
        }
        val uri=request.data ?: return
        when {
            request.action==Intent.ACTION_INSERT && uri==Contract.Events.CONTENT_URI -> editor(null, request)
            request.action==Intent.ACTION_VIEW && uri.authority==Contract.AUTHORITY && uri.pathSegments.firstOrNull()=="events" -> {
                val id=uri.lastPathSegment?.toLongOrNull() ?: return
                runTask({ repository.event(id) }) { item -> if(item!=null) {
                    val at=request.getLongExtra(Contract.EXTRA_EVENT_BEGIN_TIME,item.beginMillis)
                    if(at.inZone(zone).year !in 1900..2199) return@runTask
                    selected=at.inZone(if(item.allDay) ZoneOffset.UTC else zone).toLocalDate(); show(CalendarMode.MONTH)
                    details(item.copy(beginMillis=at,endMillis=at+(item.endMillis-item.beginMillis)))
                } }
            }
            request.action==Intent.ACTION_VIEW && request.type=="text/calendar" -> importIcs(uri)
            request.action==Intent.ACTION_VIEW && request.type==null && uri.scheme=="content" -> {
                runTask({ contentResolver.getType(uri) }) { type -> if(type=="text/calendar") importIcs(uri) }
            }
        }
    }
    override fun onActivityResult(code:Int,result:Int,data:Intent?) {
        super.onActivityResult(code,result,data)
        if(code==74 && result==RESULT_OK && exportId>0) data?.data?.let { uri ->
            val id=exportId
            runTask({
                val bytes=CalendarTransfer.export(repository,id)
                checkNotNull(contentResolver.openOutputStream(uri,"wt")).use { it.write(bytes) }
            }) { message("导出完成") }
        }
        if(code==71 && result==RESULT_OK) data?.data?.let { importIcs(it) }
    }
    private fun back() {
        if(mode==CalendarMode.LIST && searching) {
            searching=false; focusQuery=false; searchText=""; show(mode); return
        }
        if(mainMode) finish() else show(if(mode==CalendarMode.ACCOUNTS) CalendarMode.SETTINGS else previous)
    }
    private fun show(next:CalendarMode) {
        tabs.cancel()
        if (next != CalendarMode.LIST) {
            searching=false
            focusQuery=false
            searchText=""
        }
        if(mainMode) previous=mode
        mode=next; events=emptyList(); render(); refreshData()
    }
    private var pager: CalendarPager? = null
    private var calendarTitle: TextView? = null
    private var calendarBody: FrameLayout? = null

    private fun monthTitle(): String = if (mode == CalendarMode.WEEK) weekLabel()
        else selected.year.toString()+"年"+selected.monthValue+"月"

    // A queued click belongs to the toolbar, even while the previous month finishes
    // loading. Replace only the agenda, never the view handling the next tap.
    private fun updateAgenda() {
        val body=calendarBody ?: return render()
        if (pager?.isTurning == true) return // the last animation will request fresh data
        calendarTitle?.text=monthTitle()
        body.removeAllViews()
        body.addView(agenda(),MATCH_PARENT,MATCH_PARENT)
    }

    private fun finishTurn(date:LocalDate) {
        selected=date
        events=emptyList()
        updateAgenda()
        refreshData()
    }
    private fun move(n:Long) {
        pager?.let { it.turn(n); return }
        val next=when(mode) { CalendarMode.MONTH->selected.plusMonths(n); CalendarMode.WEEK->selected.plusWeeks(n); else->selected.plusDays(n) }
        if(next.year in 1900..2050) { selected=next; show(mode) }
    }
    private fun refreshData() {
        if(!canRead()) return
        val ticket=++generation
        val date=selected; val start=weekStart; val current=mode; val query=searchText; val tz=zone
        val first=date.withDayOfMonth(1)
        val filterOnly=current==CalendarMode.LIST && searching && calendars.isNotEmpty()
        executor.execute {
            if (ticket != generation) return@execute
            val loaded=runCatching {
                if(!filterOnly && canWrite()) repository.ensureDefaultCalendar()
                val accounts=if(filterOnly) null else repository.listCalendars(true)
                val items=when(current) {
                    CalendarMode.MONTH -> repository.eventsBetween(first.minusDays(6),first.plusMonths(1).plusDays(6),tz)
                    CalendarMode.WEEK -> repository.eventsBetween(start,start.plusDays(7),tz)
                    CalendarMode.DAY -> repository.eventsForDay(date,tz)
                    CalendarMode.LIST -> if(query.isBlank()) repository.eventsBetween(date.minusDays(365),date.plusDays(366),tz) else repository.searchEvents(query)
                    else -> emptyList()
                }
                val forecast = when {
                    filterOnly -> null
                    prefs.getBoolean("weather", true) -> CalendarWeather.read(contentResolver)
                    else -> emptyMap()
                }
                Triple(accounts,items,forecast)
            }
            mainExecutor.execute {
                if(ticket==generation && !isDestroyed && !isFinishing) loaded.onSuccess {
                    calendars=it.first ?: calendars
                    events=it.second
                    forecast=it.third ?: forecast
                    when {
                        calendarBody != null -> updateAgenda()
                        searching && searchResults != null -> updateSearchRows()
                        else -> render()
                    }
                }.onFailure { message("无法读取日历") }
            }
        }
    }
    private fun weekLabel(yearWeek: Boolean = prefs.getBoolean("yearWeek", false)) =
        CalendarWeekLabel.format(selected, firstDay, yearWeek)
    private fun render() {
        searchResults = null
        searchShade = null
        pager = null
        calendarBody = null
        calendarTitle = null
        val root=column().apply {
            background=PageBackground.create(context)
            setOnApplyWindowInsetsListener { view,insets ->
                val bars=insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(bars.left,maxOf(px(120),bars.top),bars.right,if(bars.bottom>px(60)) bars.bottom else 0); insets
            }
        }
        val bar=FrameLayout(this).apply { setBackgroundColor(Color.WHITE); elevation=px(2).toFloat() }
        fun icon(name:String,alt:String,desc:String,enabled:Boolean=true,action:()->Unit): View {
            val image=themes.getDrawable(when(name) {
                "setting" -> "widget.titlebar.settings"
                "today" -> "app.calendar.icon_today_"+(if(enabled) "normal" else "disabled")
                else -> "app.calendar.icon_"+name+"_normal"
            })
            return (if(image!=null) ImageView(this).apply { setImageDrawable(image) } else label(alt,52)).apply {
                contentDescription=desc; isEnabled=enabled; setOnClickListener { action() }
            }
        }
        val title=when(mode) {
            CalendarMode.MONTH,CalendarMode.WEEK -> monthTitle()
            CalendarMode.DAY -> selected.monthValue.toString()+"月"+selected.dayOfMonth+"日"
            CalendarMode.LIST -> "任务列表"
            CalendarMode.SETTINGS -> "设置"
            CalendarMode.ACCOUNTS -> "账户设置"
        }
        val listItems=if(mode==CalendarMode.LIST) listRows() else emptyList()
        val taskList=if(mode==CalendarMode.LIST) listPage(listItems) else null
        if(mode==CalendarMode.LIST) {
            val segments=FrameLayout(this).apply {
                background=panel(Color.WHITE,16)
                listOf("邀请","未完成","已完成").forEachIndexed { i,text ->
                    val selectedSegment = i == listTab
                    val segment=label(text,34,if(selectedSegment) Color.WHITE else 0xff666666.toInt()).apply {
                        typeface=Fonts.typeface(context,Fonts.WEIGHT_BOLD)
                        setPadding(0,px(2),0,0)
                        if(selectedSegment) {
                            background=GradientDrawable().apply {
                                setColor(0xffb1b1b1.toInt())
                                val r=px(16).toFloat()
                                cornerRadii=when(i) {
                                    0 -> floatArrayOf(r,r,0f,0f,0f,0f,r,r)
                                    2 -> floatArrayOf(0f,0f,r,r,r,r,0f,0f)
                                    else -> floatArrayOf(0f,0f,0f,0f,0f,0f,0f,0f)
                                }
                            }
                        }
                        setOnClickListener { listTab=i; render() }
                    }
                    addView(segment,FrameLayout.LayoutParams(px(152),MATCH_PARENT).apply { leftMargin=px(152*i) })
                }
                for(i in 1..2) addView(View(context).apply { setBackgroundColor(0xffdddddd.toInt()) },FrameLayout.LayoutParams(px(1),MATCH_PARENT).apply { leftMargin=px(152*i) })
            }
            bar.place(segments,312,22,456,76)
            bar.place(icon("today","今","今天",enabled=listItems.isNotEmpty()) {
                val tz=zone
                val now=LocalDate.now(tz)
                // Starred rows precede the rest, so the first future row may be months away.
                val dates=listItems.map { it.date(tz) }
                val target=dates.filter { it>=now }.minOrNull() ?: dates.maxOrNull() ?: return@icon
                val item=taskList?.getChildAt(1+dates.indexOf(target))
                if(item!=null) (taskList.parent as? ScrollView)?.smoothScrollTo(0,item.top)
            },975,15,90,90)
        } else bar.place(label(title,45).apply {
            if (mainMode && mode != CalendarMode.DAY) calendarTitle=this
            translationX = px(1).toFloat()
            translationY = px(1).toFloat()
            typeface=Fonts.typeface(context,if (mainMode) Fonts.WEIGHT_MEDIUM else Fonts.WEIGHT_BOLD)
        },if(mainMode)350 else 150,0,if(mainMode)380 else 780,120)
        if(mainMode) {
            bar.place(icon("setting","⚙","设置") { show(CalendarMode.SETTINGS) },15,15,90,90)
            bar.place(icon("menu","☰","任务列表") { show(CalendarMode.LIST) },975,15,90,90)
            val unit = when(mode) { CalendarMode.MONTH -> "月"; CalendarMode.WEEK -> "周"; else -> "日" }
            for (step in listOf(-1L,1L)) {
                val next = step > 0
                val button=object : View(this) {
                    private val stroke=Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color=0xff999999.toInt(); style=Paint.Style.STROKE
                        strokeWidth=5f; strokeJoin=Paint.Join.ROUND; strokeCap=Paint.Cap.ROUND
                    }
                    private val chevron=Path().apply { moveTo(20f,43.5f); lineTo(30f,53.5f); lineTo(20f,63.5f) }
                    override fun onDraw(canvas:Canvas) {
                        canvas.scale(width/50f,height/107f)
                        canvas.translate(if(next) 5.5f else -4.5f,0f)
                        if(!next) canvas.scale(-1f,1f,25f,53.5f)
                        canvas.drawPath(chevron,stroke)
                    }
                }
                button.contentDescription = (if(next) "往后一" else "往前一") + unit
                button.setOnClickListener { move(step) }
                // Track this press independently. A queued release from the last tap must
                // not clear the next tap before its UP arrives during a grid relayout.
                val slop=ViewConfiguration.get(this).scaledTouchSlop
                var tracking=false
                button.setOnTouchListener { view,event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> tracking=true
                        MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> tracking=false
                        MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                            if (event.x < -slop || event.x >= view.width + slop ||
                                event.y < -slop || event.y >= view.height + slop) tracking=false
                            if (event.actionMasked==MotionEvent.ACTION_UP) {
                                if (tracking) view.performClick()
                                tracking=false
                            }
                        }
                    }
                    view.isPressed=tracking
                    true
                }
                bar.place(button,if(next)730 else 300,6,50,107)
            }
        } else bar.place(if(mode==CalendarMode.SETTINGS) toolbarButton("complete","完成",::back) else toolbarButton("back","返回",::back),if(mode==CalendarMode.SETTINGS) 975 else 15,15,90,90)
        if(mode!=CalendarMode.LIST || !searching) root.addView(bar,MATCH_PARENT,px(120))
        val content=when(mode) {
            CalendarMode.SETTINGS -> settings()
            CalendarMode.ACCOUNTS -> accounts()
            CalendarMode.LIST -> checkNotNull(taskList)
            else -> agenda()
        }
        val body=if(pager!=null) FrameLayout(this).apply {
            calendarBody=this
            addView(content,MATCH_PARENT,MATCH_PARENT)
        } else if (mode == CalendarMode.LIST && searching) {

            content
        } else ScrollView(this).apply {
            addView(content,MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        root.addView(body,LinearLayout.LayoutParams(MATCH_PARENT,0,1f))
        if(mainMode) {
            val bottom=FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
            bottom.place(FrameLayout(this).apply {
                contentDescription="添加"
                for (vertical in listOf(false,true)) {
                    val w=if(vertical) 6 else 36
                    val h=if(vertical) 36 else 6
                    place(View(context).apply { setBackgroundColor(0xff999999.toInt()) },(90-w)/2,(90-h)/2,w,h)
                }
                setOnClickListener { editor(null) }
            },69,15,90,90)
            bottom.place(icon("today","今","今天") { selected=LocalDate.now(zone); show(mode) },921,15,90,90)
            val segments=FrameLayout(this).apply {
                background=panel(Color.WHITE,16)
                listOf(CalendarMode.DAY,CalendarMode.WEEK,CalendarMode.MONTH).forEachIndexed { i,item ->
                    val selectedSegment = item == mode
                    val segment=label("日周月"[i].toString(),34,if(selectedSegment) Color.WHITE else 0xff666666.toInt()).apply {
                        typeface=Fonts.typeface(context,Fonts.WEIGHT_BOLD)
                        setPadding(0,px(2),0,0)
                        if(selectedSegment) {
                            background=GradientDrawable().apply {
                                setColor(0xffb1b1b1.toInt())
                                val r=px(16).toFloat()
                                cornerRadii=when(i) {
                                    0 -> floatArrayOf(r,r,0f,0f,0f,0f,r,r)
                                    2 -> floatArrayOf(0f,0f,r,r,r,r,0f,0f)
                                    else -> floatArrayOf(0f,0f,0f,0f,0f,0f,0f,0f)
                                }
                            }
                        }
                        setOnClickListener { tabs.tap(mode, item, selected) }
                    }
                    addView(segment,FrameLayout.LayoutParams(px(152),MATCH_PARENT).apply { leftMargin=px(152*i) })
                }
                for(i in 1..2) addView(View(context).apply { setBackgroundColor(0xffdddddd.toInt()) },FrameLayout.LayoutParams(px(1),MATCH_PARENT).apply { leftMargin=px(152*i) })
            }
            bottom.place(segments,312,22,456,76)
            root.addView(bottom,MATCH_PARENT,px(120))
        }
        setContentView(root)
    }
    private fun agenda()=column().apply {
        val visible=events.filter { prefs.getBoolean("showDone",false) || !marked(it,"done") }
        val today=visible.filter { it.occursOn(selected,zone) }.sortedByDescending { marked(it,"star") }
        if(mode==CalendarMode.DAY) {
            addView(label(weekLabel()+" 周"+"一二三四五六日"[selected.dayOfWeek.value-1]+if(showLunar) lunarDate(selected)?.let { "      农历："+it.yearName+"年 "+it.monthName+it.dayName+" "+festival(selected,it).orEmpty() }.orEmpty() else "",26).apply { translationY=px(5).toFloat(); typeface=Fonts.typeface(context,Fonts.WEIGHT_REGULAR) },MATCH_PARENT,px(74))
            box(CalendarDayTimeline(context,selected,today,zone,weather,::details),1816)
        } else {
            val weekly = mode == CalendarMode.WEEK
            val startDay = firstDay
            val showHolidays = prefs.getBoolean("show_holidays",true)
            val pages = CalendarPager(context, selected, weekly, { date ->
                val start = date.minusDays(date.get(week.dayOfWeek()).toLong()-1)
                MonthGrid(context,date,start,startDay,weekly,showLunar,showHolidays,visible,zone,::move,{ selected=it; show(mode) }) { selected=it; show(mode); editor(null) }
            }, ::finishTurn)
            pager = pages
            addView(pages, MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            // full_month_by_week keeps the grid and shadow fixed above the agenda.
            val cards=column().apply {
                weather?.let { box(label(it,32).apply { background=panel() },120,agendaTopMargin(true)) }
                today.forEachIndexed { i,item -> box(eventRow(item),120,agendaTopMargin(i==0 && weather==null)) }
                val lunar=lunarDate(selected)
                if(showLunar && lunar!=null) {
                    val animal="鼠牛虎兔龙蛇马羊猴鸡狗猪"[Math.floorMod(lunar.year-4,12)]
                    val cycle=listOfNotNull(lunar.yearName+"年",animal+"年",SolarCalendar.getMonthName(selected)?.plus("月"),SolarCalendar.getDayName(selected)+"日").joinToString(",")
                    val text=listOfNotNull(festival(selected,lunar),cycle).joinToString("  |  ")
                    box(FrameLayout(context).apply {
                        background=panel(0xfffafafa.toInt())
                        place(ImageView(context).apply { setImageDrawable(themes.getDrawable("app.calendar.lunar")) },40,40,40,40)
                        place(label(lunar.monthName+lunar.dayName,30).apply { gravity=Gravity.CENTER_VERTICAL },120,24,870,41)
                        place(label(text,20,0xff999999.toInt()).apply { gravity=Gravity.CENTER_VERTICAL },120,68,870,28)
                    },120,agendaTopMargin(weather==null && today.isEmpty()))
                }
            }
            addView(FrameLayout(context).apply {
                addView(AgendaScrollView(context).apply {
                    addView(cards,MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT)
                },MATCH_PARENT,MATCH_PARENT)
                addView(View(context).apply {
                    background=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(0x1a000000,0x08000000,Color.TRANSPARENT))
                },MATCH_PARENT,px(40))
            },LinearLayout.LayoutParams(MATCH_PARENT,0,1f))
        }
    }
    private fun listRows()=events.filter {
        searching && searchText.isNotBlank() || when(listTab) {
            0 -> it.invited
            1 -> !marked(it,"done")
            else -> marked(it,"done")
        }
    }.sortedByDescending { marked(it,"star") }

    private fun searchIcon()=object : View(this) {
        private val stroke=Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style=Paint.Style.STROKE; strokeWidth=5f; strokeCap=Paint.Cap.ROUND
            color=0xffaaaaaa.toInt()
        }
        override fun onDraw(canvas:Canvas) {
            canvas.scale(width/60f,height/78f)
            canvas.drawCircle(26f,36f,13.5f,stroke)
            canvas.drawLine(36f,46f,45f,55f,stroke)
        }
    }

    // Keep the editor, its composing spans and the IME attached while queries complete.
    private fun updateSearchRows() {
        val content = searchResults ?: return
        content.removeAllViews()
        val rows = listRows()
        if (rows.isEmpty()) content.box(label("没有相关任务",48,0xffcccccc.toInt()),160,925)
        rows.forEach { content.box(eventRow(it),135,12) }
        (content.parent as? ScrollView)?.scrollTo(0,0)
    }

    private fun listPage(rows:List<EventRecord>)=column().apply {
        val header=FrameLayout(context).apply { setBackgroundColor(Color.WHITE) }
        val clear = ImageView(context).apply {
            contentDescription="清除"
            setImageDrawable(themes.getDrawable("widget.menu.cancel") ?: getDrawable(android.R.drawable.ic_menu_close_clear_cancel))
        }
        val query=EditText(context).apply {
            contentDescription="搜索框"
            setSingleLine()
            filters=arrayOf(android.text.InputFilter.LengthFilter(200))
            setText(searchText)
            setTextSize(TypedValue.COMPLEX_UNIT_PX,Design.textPx(context,38f))
            setTextColor(0xff333333.toInt())
            background=null
            textCursorDrawable=calendarCursor()
            setPadding(0,0,0,0)
            imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            if(!searching) {
                isFocusable=false
                setOnClickListener { searching=true; focusQuery=true; render() }
            } else {
                setSelection(text.length)
                setOnEditorActionListener { _,_,_ ->
                    windowInsetsController?.hide(WindowInsets.Type.ime())
                    true
                }
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
                    override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) {}
                    override fun afterTextChanged(s:android.text.Editable?) {
                        if (!isAttachedToWindow || !searching) return
                        searchText=s.toString()
                        clear.visibility=if(searchText.isEmpty()) View.GONE else View.VISIBLE
                        searchShade?.visibility=if(searchText.isBlank()) View.VISIBLE else View.GONE
                        searchResults?.removeAllViews()
                        refreshData()
                    }
                })
                if(focusQuery) post { if(isAttachedToWindow) { focusQuery=false; requestFocus(); windowInsetsController?.show(WindowInsets.Type.ime()) } }
            }
        }
        val field=FrameLayout(context).apply {
            background=android.graphics.drawable.InsetDrawable(panel(0xfff5f5f5.toInt(),40).apply {
                setStroke(px(2),0xffe9e9e9.toInt())
            },0,px(1),0,px(1))
            setPadding(0,0,0,0)
            place(searchIcon(),15,0,60,78)
            place(query,90,13,if(searching)765 else 945,52)
            if(searching) {
                clear.visibility=if(searchText.isEmpty()) View.GONE else View.VISIBLE
                clear.setOnClickListener { query.text.clear(); query.requestFocus() }
                place(clear,855,0,78,78)
                setOnClickListener { query.requestFocus(); query.windowInsetsController?.show(WindowInsets.Type.ime()) }
            } else setOnClickListener { query.performClick() }
        }
        header.place(field,15,if(searching)19 else 21,if(searching)945 else 1050,78)
        if(searching) header.place(ImageView(context).apply {
            setImageDrawable(themes.getDrawable("widget.menu.cancel") ?: getDrawable(android.R.drawable.ic_menu_close_clear_cancel))
            contentDescription="取消"; setOnClickListener { back() }
        },975,13,90,90)
        addView(header,MATCH_PARENT,px(if(searching)118 else 120))
        if(searching) {
            val results = column()
            searchResults = results
            addView(FrameLayout(context).apply {
                addView(ScrollView(context).apply { addView(results,MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT) },MATCH_PARENT,MATCH_PARENT)
                val shade = View(context).apply {
                    setBackgroundColor(0x99000000.toInt())
                    visibility=if(searchText.isBlank()) View.VISIBLE else View.GONE
                    setOnClickListener { back() }
                }
                searchShade=shade
                addView(shade,MATCH_PARENT,MATCH_PARENT)
            },MATCH_PARENT,MATCH_PARENT)
            updateSearchRows()
        } else {
            if(rows.isEmpty()) box(label("没有相关任务",48,0xffcccccc.toInt()),160,863)
            rows.forEach { box(eventRow(it),135,12) }
        }
    }

    private fun calendarCursor() = GradientDrawable().apply {
        setColor(themes.getColor("widget.edittext.cursor",0xff5e80d0.toInt()))
        setSize(px(5),px(52))
    }

    private fun time(event:EventRecord):String = if(event.allDay) "全天" else event.beginMillis.inZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
    private fun share(item:EventRecord) {
        val body=if(prefs.getInt("shareMode",0)==0) item.title else listOf(item.title,item.date(zone).toString()+" "+time(item),item.location,item.description).filter { it.isNotBlank() }.joinToString("\n")
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,body),"分享"))
    }
    private fun eventRow(item:EventRecord)=LinearLayout(this).apply {
        gravity=Gravity.CENTER_VERTICAL
        val list=mode==CalendarMode.LIST
        val palette=CalendarInk.forColor(item.color)
        val ink=if(!list) palette.text else if(item.color==Color.WHITE) Color.DKGRAY else Color.WHITE
        if(list) {
            background=panel(item.color ?: 0xff527beb.toInt())
            addView(label(item.date(zone).toString()+"\n"+time(item),28,ink),px(240),MATCH_PARENT)
        } else {
            background=palette.card(context,false)
            setPadding(0,0,px(30),0)
            addView(FrameLayout(context).apply { place(View(context).apply { background=dot(item.color ?: palette.color) },50,50,20,20) },px(120),MATCH_PARENT)
        }
        addView(label(item.title,if(list)36 else 34,ink).apply {
            gravity=Gravity.CENTER_VERTICAL; maxLines=2; paint.isStrikeThruText=marked(item,"done")
            ellipsize=android.text.TextUtils.TruncateAt.END
        },LinearLayout.LayoutParams(0,MATCH_PARENT,1f))
        if(marked(item,"star")) addView(label("★",38,ink),px(80),MATCH_PARENT)
        if(!list) {
            val begin=item.beginMillis.inZone(zone)
            val stamp=if(item.allDay) "全天" else begin.format(DateTimeFormatter.ofPattern("h:mm",java.util.Locale.CHINA))
            addView(label(stamp,30,ink),ViewGroup.LayoutParams.WRAP_CONTENT,MATCH_PARENT)
            if(!item.allDay) addView(label(if(begin.hour<12) "上午" else "下午",16,ink).apply {
                gravity=Gravity.TOP; setPadding(0,px(43),0,0)
            },ViewGroup.LayoutParams.WRAP_CONTENT,MATCH_PARENT)
        }
        setOnClickListener { details(item) }; setOnLongClickListener { deleteEvent(item); true }
        var x=0f
        setOnTouchListener { v,e ->
            if(e.actionMasked==MotionEvent.ACTION_DOWN) x=e.x
            if(e.actionMasked==MotionEvent.ACTION_UP && kotlin.math.abs(e.x-x)>px(90)) {
                v.isPressed=false; v.cancelLongPress()
                val actions=mutableListOf("分享",if(marked(item,"star")) "取消星标" else "星标",if(marked(item,"done")) "标记未完成" else "标记完成")
                if(calendars.any { it.id==item.calendarId && it.writable && !it.managed }) actions.add("删除")
                AlertDialog.Builder(context).setItems(actions.toTypedArray()) { _,i -> when(i) {
                    0 -> share(item); 1 -> toggleMark(item,"star"); 2 -> toggleMark(item,"done"); else -> deleteEvent(item)
                } }.show(); true
            } else false
        }
    }
    private fun pageRoot()=column().apply {
        background=PageBackground.create(context)
        setOnApplyWindowInsetsListener { v,i ->
            val bars=i.getInsets(WindowInsets.Type.systemBars())
            v.setPadding(bars.left,maxOf(px(120),bars.top),bars.right,maxOf(bars.bottom,i.getInsets(WindowInsets.Type.ime()).bottom)); i
        }
    }
    private fun starButton(color: () -> Int, marked: () -> Boolean, toggle: () -> Unit) = FrameLayout(this).apply {
        contentDescription="星标"
        fun refresh() {
            val active=marked()
            isSelected=active
            val key=if (active) "active_"+CalendarInk.forColor(color()).key else "normal"
            val icon=themes.getDrawable("app.calendar.detail_emg_"+key)
            removeAllViews()
            if (icon!=null) background=icon else {
                background=null
                addView(label("★",58,if(active) color() else Color.LTGRAY).apply {
                    translationY=-px(11).toFloat()
                },MATCH_PARENT,MATCH_PARENT)
            }
        }
        refresh()
        setOnClickListener { toggle(); refresh() }
    }

    private fun details(item:EventRecord) {
        val info=calendars.find { it.id==item.calendarId } ?: return
        val writable=info.writable && !info.managed
        val dialog=Dialog(this,android.R.style.Theme_Material_Light_NoActionBar)
        val root=pageRoot()
        val top=FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        top.place(ImageView(this).apply {
            setImageDrawable(themes.getDrawable("widget.menu.cancel") ?: getDrawable(android.R.drawable.ic_menu_close_clear_cancel))
            contentDescription="取消"; setOnClickListener { dialog.dismiss() }
        },15,15,90,90)
        top.place(label(info.caption,45).apply {
            paint.isFakeBoldText=true; isSingleLine=true; ellipsize=android.text.TextUtils.TruncateAt.END
            setCompoundDrawablesWithIntrinsicBounds(dot(info.color),null,null,null); compoundDrawablePadding=px(15)
        }.let { text -> FrameLayout(this).apply {
            addView(text,FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,MATCH_PARENT,Gravity.CENTER))
        } },145,0,760,120)
        val editButton=ImageView(this).apply {
            setImageDrawable(themes.getDrawable("app.calendar.icon_edit_normal") ?: getDrawable(android.R.drawable.ic_menu_edit))
            contentDescription="编辑"; setOnClickListener {
                dialog.dismiss()
                if(item.repeats) AlertDialog.Builder(context).setTitle("编辑重复日程").setItems(arrayOf("仅此日程","整个重复日程")) { _,index ->
                    if(index==0) editor(item,single=true) else runTask({ repository.event(item.id) }) { if(it!=null) editor(it) }
                }.show() else editor(item)
            }
        }
        if(writable) top.place(editButton,975,15,90,90)
        root.addView(top,MATCH_PARENT,px(120))
        val form=column().apply {
            val head=FrameLayout(context)
            head.place(label(item.title,40).apply {
                gravity=Gravity.CENTER_VERTICAL; maxLines=2; setPadding(px(8),px(4),0,0)
                typeface=Fonts.typeface(context,Fonts.WEIGHT_REGULAR)
            },68,0,876,112)
            head.place(starButton({ info.color },{ marked(item,"star") }) { toggleMark(item,"star") },957,23,93,65)
            addView(head,LinearLayout.LayoutParams(MATCH_PARENT,px(112)).apply { topMargin=px(10) })
            val tz=if(item.allDay) ZoneOffset.UTC else zone
            val fmt=DateTimeFormatter.ofPattern(if(item.allDay) "yyyy年M月d日 E" else "yyyy年M月d日 E ah:mm",java.util.Locale.CHINA)
            val start=item.beginMillis.inZone(tz)
            val finish=(item.endMillis-if(item.allDay) DAY_MS else 0L).inZone(tz)
            for((name,value) in listOf("起始时间" to start,"终止时间" to finish)) {
                box(ListItemText(context).apply {
                    setTitle(name); getTitleView().setTextSize(TypedValue.COMPLEX_UNIT_PX,Design.textPx(context,45f))
                    val forecast=forecast[value.toLocalDate()]
                    setSubtitle(value.format(fmt)+if(forecast==null) "" else "\n$forecast")
                    getSubtitleView().apply {
                        maxLines=2; gravity=Gravity.END; setPadding(0,0,px(5),0); setTextColor(0xff5079d9.toInt())
                    }
                    if(!writable) setArrowVisible(false)
                    if(writable) setOnClickListener { editButton.performClick() }
                },150)
            }
            box(ListItemSwitch(context).apply {
                setTitle("全天"); setChecked(item.allDay); getSwitch().isClickable=false
                if(writable) setOnClickListener { editButton.performClick() }
            },150)
            groupRows()
            for((name,value) in listOf("地点" to item.location,"备注" to item.description)) {
                if(value.isBlank()) continue
                box(LinearLayout(context).apply {
                    background=panel(); setPadding(px(45),0,px(45),0)
                    addView(label(name,42).apply { gravity=Gravity.CENTER_VERTICAL },px(205),MATCH_PARENT)
                    addView(label(value,34,0xff527beb.toInt()).apply { gravity=Gravity.END or Gravity.CENTER_VERTICAL },LinearLayout.LayoutParams(0,MATCH_PARENT,1f))
                },150)
            }
            fun action(text:String,gap:Int,color:Int=Color.WHITE,click:()->Unit)=label(text,42,if(color==Color.WHITE) 0xff666666.toInt() else Color.WHITE).also {
                val style=if(color==Color.WHITE) "white" else "red"
                it.background=themes.getDrawable("widget.button.long.$style") ?: panel(color)
                it.setPadding(0,0,0,0); it.paint.isFakeBoldText=true
                it.setOnClickListener { click() }; box(it,150,gap)
            }
            val today=LocalDate.now(zone)
            if(writable) action("移动到今天",35) {
                val begin=today.atTime(start.toLocalTime()).atZone(tz).toInstant().toEpochMilli()
                runTask({
                    val draft=item.draft(repository.remindersForEvent(item.id)).copy(beginMillis=begin,endMillis=begin+item.endMillis-item.beginMillis)
                    if(item.repeats) repository.replaceRecurringInstance(item,draft) else repository.updateEvent(item.id,draft)
                }) { dialog.dismiss(); selected=today; show(CalendarMode.MONTH) }
            }.apply { isEnabled=start.toLocalDate()!=today; if(!isEnabled) alpha=.35f }
            action(if(marked(item,"done")) "标记未完成" else "标记完成",123) { dialog.dismiss(); toggleMark(item,"done") }
            action("分享",50) { share(item) }
            if (!info.local) runTask({ QuickResponse.load(context,item.id) != null }) { available ->
                if (available && dialog.isShowing) action("快速回复",50) {
                    startActivity(Intent(context,QuickResponseActivity::class.java)
                        .setData(android.content.ContentUris.withAppendedId(Contract.Events.CONTENT_URI,item.id)))
                }
            }
            if(writable) action("删除",50,0xffe95f56.toInt()) { deleteEvent(item) { dialog.dismiss() } }
        }
        root.addView(ScrollView(this).apply { addView(form) })
        dialog.setContentView(root); showPage(dialog)
    }
    private fun deleteEvent(item:EventRecord,after:()->Unit={}) {
        if(calendars.none { it.id==item.calendarId && it.writable && !it.managed }) return
        fun confirm(single:Boolean) {
            MenuDialog(this).apply {
                setTitle("确认删除此任务？")
                setPositiveButton("确认删除") {
                    runTask({ if(single) repository.deleteRecurringInstance(item) else repository.deleteEvent(item.id) }) { after(); refreshData() }
                }
            }.show()
        }
        if(item.repeats) AlertDialog.Builder(this).setTitle("删除重复日程").setItems(arrayOf("仅此日程","整个重复日程")) {_,i->confirm(i==0)}.show() else confirm(false)
    }
    private fun birthdays(enable:Boolean) {
        if(enable && checkSelfPermission(Manifest.permission.READ_CONTACTS)!=PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS),72); return
        }
        runTask({
            if(enable) BirthdaySync(this,repository).sync() else {
                repository.listCalendars(true).firstOrNull { it.managed }?.let { repository.configure(it,false) }; 0
            }
        }) { count ->
            prefs.edit().putBoolean("birthdays",enable).apply(); BirthdaySync.watch(this,enable)
            if(enable) message("已同步 "+count+" 个生日和纪念日")
            refreshData()
        }
    }
    private fun importIcs(uri:Uri) {
        if(uri.scheme!="content") return message("请选择日历文件")
        val tz=zone
        runTask({ contentResolver.openInputStream(uri)?.use { IcsParser.parse(it,tz) } ?: error("ICS") }) { items ->
            pickAccount("导入 "+items.size+" 项日程到") { id ->
                AlertDialog.Builder(this).setTitle("导入日程").setMessage("确认导入 "+items.size+" 项日程？").setNegativeButton("取消",null)
                    .setPositiveButton("导入") {_,_-> runTask({repository.insertAll(items.map { it.toDraft(id) })}) {
                        selected=items.first().beginMillis.inZone(if(items.first().allDay)ZoneOffset.UTC else zone).toLocalDate()
                        message("已导入 "+it.size+" 项日程"); show(CalendarMode.MONTH)
                    } }.show()
            }
        }
    }
    private val CalendarInfo.caption get() =
        if (local && accountName == "local" && displayName == "本地日历") "本地账户" else displayName

    private fun toolbarButton(key: String, name: String, action: () -> Unit): View {
        val drawable = themes.getDrawable("widget.titlebar.$key")
        return (if (drawable == null) label(if (key == "back") "←" else "✓", 50)
            else ImageView(this).apply { setImageDrawable(drawable) }).apply {
            contentDescription = name
            setOnClickListener { action() }
        }
    }

    private fun accountMenu(title: String, options: List<CalendarInfo>, onCancel: () -> Unit = {},
                            done: (CalendarInfo) -> Unit) {
        if (options.isEmpty()) return message("没有可选的日历")
        val names = options.map { it.caption }
        MenuDialog(this).apply {
            setTitle(title)
            setItems(Array<CharSequence>(options.size) { i ->
                val cal = options[i]
                if (names.count { it == cal.caption } == 1) cal.caption
                else cal.caption + "（" + (if (cal.local) cal.id.toString() else cal.accountName) + "）"
            }) { _, i -> done(options[i]) }
            setNegativeButton { cancel() }
            setOnCancelListener { onCancel() }
        }.show()
    }

    private fun pickAccount(title: String, done: (Long) -> Unit) {
        runTask({ repository.ensureDefaultCalendar(); repository.listCalendars().filter { it.writable && !it.managed } }) { options ->
            accountMenu(title, options) { done(it.id) }
        }
    }

    private fun LinearLayout.option(name:String, value:String="", gap:Int=0, action:()->Unit) {
        box(ListItemText(context).apply {
            setTitle(name)
            setSubtitle(value)
            getSubtitleView().setTextColor(0xff5079d9.toInt())
            setOnClickListener { action() }
        },150,gap)
    }

    private fun LinearLayout.groupRows() {
        clipChildren = false
        fun grouped(i: Int) = getChildAt(i) is ListItem &&
            (getChildAt(i).layoutParams as LinearLayout.LayoutParams).topMargin == 0
        for (i in 0 until childCount) {
            val row = getChildAt(i) as? ListItem ?: continue
            val first = i == 0 || !grouped(i) || getChildAt(i-1) !is ListItem
            val last = !grouped(i+1)
            row.groupPosition = when {
                first && last -> GroupPosition.SINGLE
                first -> GroupPosition.TOP
                last -> GroupPosition.BOTTOM
                else -> GroupPosition.MIDDLE
            }
        }
    }
    private fun LinearLayout.toggle(name:String,key:String,default:Boolean) {
        box(ListItemSwitch(context).apply {
            setTitle(name)
            setChecked(prefs.getBoolean(key,default))
            setOnCheckedChangeListener { _,on -> prefs.edit().putBoolean(key,on).apply() }
            setOnClickListener { getSwitch().performClick() }
        },150,if(key=="showDone")35 else 0)
    }
    private fun subpage(name:String,body:View,done:(()->Unit)?=null):Dialog {
        val dialog=Dialog(this,android.R.style.Theme_Material_Light_NoActionBar)
        val root=pageRoot()
        val top=FrameLayout(this).apply { setBackgroundColor(Color.WHITE); elevation=px(2).toFloat() }
        top.place(toolbarButton("back","返回") { dialog.dismiss() },15,15,90,90)
        top.place(label(name,45).apply {
            typeface=Fonts.typeface(context,Fonts.WEIGHT_BOLD)
            translationY=px(1).toFloat()
            translationX=px(1).toFloat()
        },150,0,780,120)
        if(done!=null) top.place(toolbarButton("complete","完成") { done(); dialog.dismiss() },975,15,90,90)
        root.addView(top,MATCH_PARENT,px(120)); root.addView(body,MATCH_PARENT,MATCH_PARENT)
        dialog.setContentView(root); showPage(dialog); return dialog
    }
    private fun showPage(dialog:Dialog) {
        dialog.show()
        dialog.window?.decorView?.windowInsetsController?.setSystemBarsAppearance(WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
    }
    private fun choicePage(name:String,items:List<String>,index:Int,left:Boolean=false,extra:View?=null,
                           onChoice:(Int,Dialog)->Unit) {
        val body=column()
        lateinit var dialog:Dialog
        items.forEachIndexed { i,text ->
            val row = if (!left) ListItemCheck(this).apply {
                setTitle(text)
                isChecked=i==index
            } else FrameLayout(this).apply {
                val position=when(i) { 0->"top"; items.lastIndex->"bottom"; else->"mid" }
                background=themes.getDrawable("widget.list.bg.$position") ?: panel()
                setPadding(0,0,0,0)
                place(label(text,45,0xff333333.toInt()).apply {
                    gravity=Gravity.CENTER_VERTICAL
                    includeFontPadding=true
                    typeface=Fonts.typeface(context,Fonts.WEIGHT_REGULAR)
                },108,44,837,61)
                if(i==index) {
                    val check = themes.getDrawable("app.calendar.calendar_select")
                    val mark = if (check == null) object : View(context) {
                        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color=0xff5c89f2.toInt(); style=Paint.Style.STROKE; strokeWidth=6f
                            strokeJoin=Paint.Join.ROUND; strokeCap=Paint.Cap.ROUND
                        }
                        private val tick = Path().apply { moveTo(44f,44f); lineTo(55f,55f); lineTo(75f,34f) }
                        override fun onDraw(canvas:Canvas) {
                            canvas.scale(width/108f,height/90f)
                            canvas.drawPath(tick,stroke)
                        }
                    } else ImageView(context).apply {
                        isDuplicateParentStateEnabled=true
                        scaleType=ImageView.ScaleType.FIT_XY
                        setImageDrawable(check)
                    }
                    mark.contentDescription="已选中"
                    place(mark,0,30,108,90)
                }
                if (i == items.lastIndex) {
                    place(ImageView(context).apply {
                        setImageDrawable(themes.getDrawable("widget.list.arrow"))
                    },950,29,55,90)
                }
            }
            row.setOnClickListener { onChoice(i,dialog) }
            body.box(row,150,if(i==0)35 else 0)
        }
        body.groupRows()
        extra?.let { body.addView(it) }
        dialog=subpage(name,ScrollView(this).apply { addView(body) })
    }

    private fun timedReminderCaption(minutes: Int?): String = when {
        minutes == null -> "无"
        minutes == 0 -> "任务发生时"
        minutes < 0 -> "${-minutes} 分钟后"
        minutes % 10080 == 0 -> "${minutes / 10080} 周前"
        minutes % 1440 == 0 -> "${minutes / 1440} 天前"
        minutes % 60 == 0 -> "${minutes / 60} 小时前"
        else -> "$minutes 分钟前"
    }

    private fun allDayReminderPage(initial: Int?, onReturn: (Int?) -> Unit) {
        val choice = CalendarReminderChoice(initial)
        val use24Hours = android.text.format.DateFormat.is24HourFormat(this)
        val row = ListItemText(this).apply {
            setTitle("提醒时间")
            groupPosition = GroupPosition.SINGLE
            getSubtitleView().setTextColor(android.content.res.ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled),
                    intArrayOf(android.R.attr.state_pressed), intArrayOf()),
                intArrayOf(0x7f6c8cd5, Color.WHITE, 0xff5079d9.toInt())
            ))
        }
        val options = choice.choices.map { name -> ListItemCheck(this).apply { setTitle(name) } }
        fun renderChoice() {
            options.forEachIndexed { i, view -> view.isChecked = i == choice.selected }
            row.isEnabled = choice.canSetTime
            row.setSubtitle(choice.formattedTime(use24Hours))
        }
        val body = column().apply {
            options.forEachIndexed { i, option ->
                option.setOnClickListener { choice.select(i); renderChoice() }
                box(option, 150, if (i == 0) 35 else 0)
            }
            box(row, 150, 35)
            groupRows()
        }
        row.setOnClickListener {
            ReminderTimeDialog(this, object : ReminderTimeDialog.OnTimeSetListener {
                override fun onTimeSet(view: org.smartiscan.ui.widget.TimePicker, hourOfDay: Int, minute: Int) {
                    choice.setTime(hourOfDay, minute)
                    renderChoice()
                }
            }, choice.time.hour, choice.time.minute, use24Hours).apply { setTitle("提醒时间") }.show()
        }
        renderChoice()
        subpage("提醒", ScrollView(this).apply { addView(body) }).setOnDismissListener {
            if (!isFinishing && !isDestroyed && choice.minutes != initial) onReturn(choice.minutes)
        }
    }

    private fun offsetLabel(zone:ZoneId,at:LocalDateTime):String {
        val minutes=zone.rules.getOffset(at).totalSeconds/60
        val magnitude=kotlin.math.abs(minutes)
        return "GMT"+(if(minutes<0) "-" else "+")+(magnitude/60)+":"+(magnitude%60).toString().padStart(2,'0')
    }

    private fun selectZone(current: ZoneId, at: LocalDateTime, choose: (ZoneId)->Unit) {
        val filter=EditText(this).apply {
            setSingleLine(); contentDescription="搜索框"; setPadding(px(90),0,px(15),0)
            background=panel(0xfff5f5f5.toInt(),40)
        }
        val list=ListView(this).apply {
            isVerticalScrollBarEnabled=false
            setBackgroundColor(0xfffafafa.toInt())
            divider=android.graphics.drawable.ColorDrawable(0xffeeeeee.toInt()); dividerHeight=px(2)
        }
        val body=column().apply {
            addView(FrameLayout(context).apply {
                setBackgroundColor(Color.WHITE); place(filter,15,21,1050,78)
                place(searchIcon(),30,21,60,78)
            },MATCH_PARENT,px(120))
            addView(list,MATCH_PARENT,MATCH_PARENT)
        }
        val dialog=subpage("选择时区",body)
        runTask({
            // Use the phone's featured cities first. Other Android zones remain selectable by ID.
            val cities=linkedMapOf(
                "Asia/Shanghai" to "中国标准时间 (北京)", "Asia/Hong_Kong" to "香港时间 (香港)",
                "Asia/Irkutsk" to "伊尔库茨克时间 (伊尔库茨克)", "Asia/Kuala_Lumpur" to "吉隆坡",
                "Australia/Perth" to "佩思", "Asia/Taipei" to "台北时间 (台北)", "Asia/Seoul" to "首尔",
                "Asia/Tokyo" to "日本时间 (东京)", "Asia/Yakutsk" to "雅库茨克时间 (雅库茨克)",
                "Australia/Adelaide" to "阿德莱德", "Australia/Darwin" to "达尔文", "Australia/Brisbane" to "布里斯班",
                "Australia/Hobart" to "霍巴特", "Australia/Sydney" to "悉尼",
                "Asia/Vladivostok" to "海参崴时间 (符拉迪沃斯托克)", "Pacific/Guam" to "关岛",
                "Pacific/Auckland" to "奥克兰", "Pacific/Fiji" to "斐济", "Pacific/Tongatapu" to "东加塔布")
            val ids=ZoneId.getAvailableZoneIds()
            val zones=(cities.keys.filter { it in ids }+(ids-cities.keys).sorted()).map { ZoneId.of(it) }
            val sorted=zones.sortedWith(compareBy<ZoneId> { it.id !in cities }.thenBy { it.rules.getOffset(at).totalSeconds })
            val names=android.icu.text.TimeZoneNames.getInstance(java.util.Locale.CHINA)
            (listOf(current)+(sorted-current)).map { zone ->
                val city=cities[zone.id] ?: names.getExemplarLocationName(zone.id)?.let { "$it ($zone)" } ?: zone.id
                Triple(zone, city, offsetLabel(zone,at))
            }
        }) { rows ->
            if (!dialog.isShowing) return@runTask
            fun refresh(query:String) {
                val matches=rows.filter { (zone,city,offset) ->
                    city.contains(query,true) || zone.id.contains(query,true) || offset.contains(query,true)
                }
                list.adapter=object:BaseAdapter() {
                    override fun getCount()=matches.size
                    override fun getItem(position:Int)=matches[position]
                    override fun getItemId(position:Int)=position.toLong()
                    override fun getView(position:Int,convert:View?,parent:ViewGroup):View {
                        val (zone,city,offset)=getItem(position)
                        val row=convert as? FrameLayout ?: FrameLayout(parent.context).apply {
                            layoutParams=AbsListView.LayoutParams(MATCH_PARENT,px(150))
                            place(label("",45,0xff333333.toInt()).apply {
                                typeface=Fonts.typeface(context,Fonts.WEIGHT_REGULAR)
                                includeFontPadding=true
                                gravity=Gravity.CENTER_VERTICAL; isSingleLine=true; ellipsize=android.text.TextUtils.TruncateAt.END
                            },45,21,882,61)
                            place(label("",34,0xff969696.toInt()).apply {
                                typeface=Fonts.typeface(context,Fonts.WEIGHT_REGULAR)
                                includeFontPadding=true; gravity=Gravity.CENTER_VERTICAL
                            },45,82,882,46)
                            place(ImageView(context).apply { setImageDrawable(themes.getDrawable("widget.list.check")) },927,30,108,90)
                        }
                        (row.getChildAt(0) as TextView).text=city
                        (row.getChildAt(1) as TextView).text=offset
                        row.getChildAt(2).visibility=if(zone==current) View.VISIBLE else View.GONE
                        return row
                    }
                }
                list.setOnItemClickListener { _,_,i,_ -> choose(matches[i].first); dialog.dismiss() }
            }
            filter.addTextChangedListener(object:android.text.TextWatcher {
                override fun beforeTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) {}
                override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) {}
                override fun afterTextChanged(s:android.text.Editable?) { refresh(s.toString().trim()) }
            })
            refresh(filter.text.toString().trim())
        }
    }

    private fun customRepeat(rule:String?, done:(String)->Unit) {
        val freq=listOf("DAILY","WEEKLY","MONTHLY","YEARLY")
        val fields=rule.orEmpty().split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
        val sheet=Dialog(this,android.R.style.Theme_DeviceDefault_Light_Dialog_NoActionBar)
        val root=FrameLayout(this)
        val bar=FrameLayout(this).apply {
            background=themes.getDrawable("widget.menu.titlebar.bg") ?: panel()
            setPadding(0,0,0,0)
            place(label("设定重复周期",34).apply { paint.isFakeBoldText=true },120,0,840,120)
        }
        root.place(bar,0,0,1080,120)
        root.place(View(this).apply {
            background=themes.getDrawable("widget.picker.bg") ?: panel()
        },0,120,1080,555)
        fun wheel(max:Int,min:Int,initial:Int) = RepeatWheel(this).apply {
            maxValue=max; minValue=min
            setTextSize(px(40),px(45))
            setTextColor(0xffb3b3b5.toInt(),0xff55585c.toInt())
            setValue(initial)
        }
        val count=wheel(100,1,fields["INTERVAL"]?.toIntOrNull()?.coerceIn(1,100) ?: 2)
        val unit=wheel(3,0,freq.indexOf(fields["FREQ"]).coerceAtLeast(0)).apply {
            displayedValues=arrayOf("天","周","月","年")
        }
        root.place(count,0,120,538,550)
        root.place(View(this).apply { setBackgroundColor(themes.getColor("widget.picker.divider",0x0c000000)) },538,120,3,550)
        root.place(unit,541,120,539,550)
        root.place(View(this).apply { background=themes.getDrawable("widget.titlebar.shadow") },0,120,1080,38)
        fun button(key:String,title:String,x:Int,action:()->Unit) {
            val icon=themes.getDrawable("widget.menu.$key")
            val view=if(icon==null) label(title,32) else ImageView(this).apply { setImageDrawable(icon) }
            view.contentDescription=title
            view.setOnClickListener { sheet.dismiss(); action() }
            bar.place(view,x,15,90,90)
        }
        button("cancel","取消",15) {}
        button("complete","完成",975) {
            done("FREQ="+freq[unit.getValue()]+";INTERVAL="+count.getValue())
        }
        sheet.setContentView(root)
        sheet.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setWindowAnimations(android.R.style.Animation_InputMethod)
            setGravity(Gravity.BOTTOM)
            setDecorFitsSystemWindows(false)
            attributes=attributes.apply { fitInsetsTypes=WindowInsets.Type.statusBars() or WindowInsets.Type.tappableElement() }
            setLayout(MATCH_PARENT,px(675))
        }
        sheet.show()
    }

    private fun settings()=column().apply {
        fun choices(name:String,values:List<String>,key:String,initial:Int,gap:Int=0) {
            val index=prefs.getInt(key,initial).coerceIn(values.indices)
            option(name,values[index],gap) {
                AlertDialog.Builder(context).setTitle(name).setSingleChoiceItems(values.toTypedArray(),index) {d,i->
                    prefs.edit().putInt(key,i).apply(); d.dismiss(); render()
                }.show()
            }
        }
        option("日历账户管理","所有日历",35) { show(CalendarMode.ACCOUNTS) }
        choices("通知方式",listOf("弹窗","通知","无"),"alertMode",0,35)
        choices("日历分享方式",listOf("仅分享标题","分享详情"),"shareMode",0)
        choices("默认起始时间",listOf("全天","上午 9 时"),"start",0,35)
        choices("默认提醒时间",listOf("无","提前 5 分钟","提前 15 分钟","提前 30 分钟"),"default_reminder",0)
        option("默认日历",calendars.firstOrNull { it.id==prefs.getLong("defaultCalendar",-1) && it.visible && it.writable }?.caption ?: "本地账户") {
            pickAccount("默认日历") { prefs.edit().putLong("defaultCalendar",it).putBoolean("accountChosen",true).apply(); render() }
        }
        val yearWeek = prefs.getBoolean("yearWeek",false)
        val sample = weekLabel(yearWeek)
        option("周数显示方式",(if(yearWeek) "本年" else "本月")+"("+sample+")",35) {
            AlertDialog.Builder(context).setItems(arrayOf("本月","本年")) {_,i->prefs.edit().putBoolean("yearWeek",i==1).apply(); render()}.show()
        }
        option("每周起始日","周"+"一二三四五六日"[firstDay.value-1]) {
            AlertDialog.Builder(context).setItems("一二三四五六日".map { "周"+it }.toTypedArray()) {_,i->prefs.edit().putInt("firstDay",i+1).apply(); render(); refreshData()}.show()
        }
        toggle("显示已完成的任务","showDone",false)
        toggle("新建时选择账户或日历","askAccount",false)
        toggle("显示农历","show_lunar",true); toggle("法定节假日","show_holidays",true); toggle("未来五天天气预报","weather",true)
        option("固定时区",prefs.getString("timezone",null) ?: "系统时区",35) {
            val zones=listOf("系统时区")+ZoneId.getAvailableZoneIds().sorted()
            AlertDialog.Builder(context).setItems(zones.toTypedArray()) {_,i->prefs.edit().putString("timezone",zones[i].takeIf { i>0 }).apply(); render(); refreshData()}.show()
        }
        option("导入 ICS 文件") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type="text/calendar"; addCategory(Intent.CATEGORY_OPENABLE) },71) }
        groupRows()
    }

    private fun accounts() = column().apply {
        fun sectionTitle(text: String) = box(label(text,34,Color.GRAY).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(45),0,0,0)
        },46,35)
        fun action(title: String, gap: Int = 0, enabled: Boolean = true, run: () -> Unit) {
            box(ListItemText(context).apply {
                setTitle(title)
                setArrowVisible(false)
                getTitleView().gravity = Gravity.CENTER
                getTitleView().layoutParams.width = px(930)
                isEnabled = enabled
                if (enabled) setOnClickListener { run() }
            },150,gap)
        }
        fun account(cal: CalendarInfo, gap: Int) {
            val row = ListItemText(context).apply {
                setTitle(cal.caption)
                setSubtitle(if (cal.visible) "" else "隐藏")
                setIcon(dot(cal.color))
                setOnClickListener { manageCalendar(cal) }
            }
            box(row,150,gap)
        }
        val sources = calendars.filterNot { it.managed }
        sectionTitle("本地")
        val local = sources.filter { it.owned }
        local.forEachIndexed { i,cal -> account(cal,if (i==0) 15 else 0) }
        action("新建日历",if (local.isEmpty()) 15 else 0) { calendarForm(null) }
        sectionTitle("其它")
        val enabled = prefs.getBoolean("birthdays",false)
        box(ListItemSwitch(context).apply {
            setTitle("生日和纪念日")
            setChecked(enabled)
            setOnCheckedChangeListener { _,on -> birthdays(on) }
            setOnClickListener { getSwitch().performClick() }
        },150,15)
        sources.filterNot { it.owned }.forEach { account(it,0) }
        action("立即同步所有日历",35,enabled || sources.any { !it.local }) {
            if (enabled) birthdays(true)
            if (sources.any { !it.local }) {
                android.content.ContentResolver.requestSync(null,Contract.AUTHORITY,Bundle.EMPTY)
            }
        }
        action("添加日历账户") {
            val intent=Intent(android.provider.Settings.ACTION_ADD_ACCOUNT).putExtra(android.provider.Settings.EXTRA_AUTHORITIES,arrayOf(Contract.AUTHORITY))
            runCatching { startActivity(intent) }.onFailure { message("无法打开账户设置") }
        }
        action("将其他日历任务导入本地日历") {
            accountMenu("选择来源日历", sources.filterNot { it.owned }) { source ->
                accountMenu("选择本地日历", local.filter { it.writable && it.visible }) { copyCalendar(source,it.id) }
            }
        }
        groupRows()
    }

    private fun copyCalendar(source: CalendarInfo, target: Long) {
        if (source.id == target) return message("请选择其他日历")
        runTask({
            val data = CalendarTransfer.export(repository,source.id)
            repository.insertAll(IcsParser.parse(data.inputStream()).map { it.toDraft(target).copy(uid=null) })
        }) { message("已复制 "+it.size+" 项日程"); refreshData() }
    }

    private fun manageCalendar(cal: CalendarInfo) {
        val options = mutableListOf<CharSequence>(if(cal.visible) "隐藏" else "显示","导出 ICS 文件","复制到其他日历")
        if (cal.owned && cal.writable) options.add("编辑日历")
        MenuDialog(this).apply {
            setTitle(cal.caption)
            setItems(options.toTypedArray()) { _,i ->
                when(i) {
                    0 -> runTask({repository.configure(cal,!cal.visible)}) { refreshData() }
                    1 -> {
                        exportId=cal.id
                        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            type="text/calendar"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_TITLE,"calendar.ics")
                        },74)
                    }
                    2 -> pickAccount("复制到其他日历") { copyCalendar(cal,it) }
                    else -> calendarForm(cal)
                }
            }
        }.show()
    }

    private fun dot(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setSize(px(20),px(20))
        setColor(color)
    }

    private fun calendarForm(cal: CalendarInfo?) {
        val palette = CalendarInk.entries
        var color = cal?.color ?: CalendarInk.BLUE.color
        val dialog = Dialog(this,android.R.style.Theme_Material_Light_NoActionBar)
        val root = pageRoot()
        val name = TextField(this).apply {
            hint = "日历名称"
            setSingleLine()
            setText(cal?.displayName)
            setPadding(px(45),0,px(45),0)
        }
        val top = FrameLayout(this).apply { setBackgroundColor(Color.WHITE); elevation=px(2).toFloat() }
        top.place(toolbarButton("back","返回") { dialog.dismiss() },15,15,90,90)
        top.place(label(if(cal==null) "新建日历" else "编辑日历",45).apply { paint.isFakeBoldText=true },150,0,780,120)
        lateinit var save: View
        fun validate() {
            save.isEnabled = name.text.isNotBlank()
            save.alpha = if (save.isEnabled) 1f else 0.15f
        }
        save = toolbarButton("complete","完成") {
            val text = name.text.toString().trim()
            save.isEnabled = false
            runTask({ runCatching {
                if (cal == null) repository.ensureSpecialCalendar(OWNER+"."+java.util.UUID.randomUUID(),"LOCAL",text,color)
                else repository.configure(cal,cal.visible,text,color)
            } }) { result ->
                result.onSuccess { dialog.dismiss(); refreshData() }
                    .onFailure { validate(); message("无法保存日历") }
            }
        }
        validate()
        name.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) {}
            override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) {}
            override fun afterTextChanged(s:android.text.Editable?) = validate()
        })
        top.place(save,975,15,90,90)
        root.addView(top,MATCH_PARENT,px(120))
        val body = column()
        body.box(name,114,35)
        body.box(label("颜色",34,Color.GRAY).apply {
            gravity=Gravity.CENTER_VERTICAL
            setPadding(px(45),0,0,0)
        },46,35)
        val rows = mutableListOf<ListItemCheck>()
        for ((i,ink) in palette.withIndex()) {
            val row = ListItemCheck(this).apply {
                setTitle(ink.label)
                setIcon(dot(ink.color))
                isChecked = CalendarInk.forColor(color) == ink
                setOnClickListener {
                    color = ink.color
                    rows.forEachIndexed { j,view -> view.isChecked = i==j }
                }
            }
            rows.add(row)
            body.box(row,150,if(i==0) 15 else 0)
        }
        body.groupRows()
        root.addView(ScrollView(this).apply { addView(body) })
        dialog.setContentView(root)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        showPage(dialog)
        name.requestFocus()
    }
    private fun editor(item:EventRecord?, request:Intent?=null, single:Boolean=false) {
        if(!canWrite()) { requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR,Manifest.permission.WRITE_CALENDAR),70); return }
        fun open(initialAccount: CalendarInfo,minutes:List<Int>,options:List<CalendarInfo> = emptyList(), ask:Boolean=false) {
            var id = initialAccount.id
            val fixed=item?.timeZone?.takeUnless { item.allDay }?.zoneOrDefault() ?: zone
            val initial=item?.allDay ?: request?.getBooleanExtra(Contract.EXTRA_EVENT_ALL_DAY,false) ?: (prefs.getInt("start",0)==0)
            val at=if(initial) ZoneOffset.UTC else fixed
            val begin=item?.beginMillis ?: request?.getLongExtra(Contract.EXTRA_EVENT_BEGIN_TIME,Long.MIN_VALUE) ?: Long.MIN_VALUE
            val finish=item?.endMillis ?: request?.getLongExtra(Contract.EXTRA_EVENT_END_TIME,Long.MIN_VALUE) ?: Long.MIN_VALUE
            var start=if(begin!=Long.MIN_VALUE) begin.inZone(at).toLocalDateTime() else selected.atTime(9,0)
            if(start.year !in 1900..2199) return message("日期超出范围")
            var end=if(finish>begin && finish.inZone(at).year in 1900..2200) finish.inZone(at).toLocalDateTime().let { if(initial) it.minusDays(1) else it } else if(initial) start else start.plusHours(1)
            var tz=fixed
            fun input(name:String,text:String?)=EditText(this).apply {
                hint=name; setText(text.orEmpty()); setSingleLine()
                setTextSize(TypedValue.COMPLEX_UNIT_PX,Design.textPx(context,38f))
                setTextColor(themes.getColor("widget.edittext.text",0xff333333.toInt()))
                typeface=Fonts.typeface(context,Fonts.WEIGHT_REGULAR)
                textCursorDrawable=calendarCursor()
                background=panel(); setPadding(px(45),0,px(30),0)
            }
            val title=input("标题",item?.title ?: request?.getStringExtra(Contract.Events.TITLE))
            val location=input("地点",item?.location ?: request?.getStringExtra(Contract.Events.EVENT_LOCATION))
            val description=input("备注",item?.description ?: request?.getStringExtra(Contract.Events.DESCRIPTION)).apply { setSingleLine(false); gravity=Gravity.START or Gravity.TOP }
            val guests=if((!initialAccount.local || options.any { !it.local }) && !single)
                input("邀请人邮箱，以逗号分隔",null) else null
            if(guests!=null && item!=null) {
                guests.isEnabled=false
                runTask({ repository.guests(item.id) }) { guests.setText(it.joinToString(", ")); guests.isEnabled=true }
            }
            val allDayRow=ListItemSwitch(this).apply {
                setTitle("全天")
                setChecked(initial)
                setOnClickListener { getSwitch().performClick() }
            }
            val allDay=allDayRow.getSwitch()
            fun valueLabel()=ListItemText(this).apply {
                getSubtitleView().apply {
                    setTextColor(0xff5079d9.toInt())
                    gravity=Gravity.END or Gravity.CENTER_VERTICAL
                    maxLines=2
                }
            }
            val startButton=valueLabel(); val endButton=valueLabel(); val zoneButton=valueLabel(); val repeat=valueLabel(); val reminder=valueLabel()
            val place=valueLabel()
            val rules=listOf(null,"FREQ=DAILY","FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR","FREQ=WEEKLY","FREQ=MONTHLY","FREQ=YEARLY")
            val names=listOf("从不","每天","每天（仅限工作日）","每周","每月","每年","每农历年","自定义重复周期")
            var rule=if(single) null else item?.recurrenceRule
            var lunar=!single && item?.lunar==true
            var changed=false
            var reminders=minutes
            var until:LocalDate?=item?.source?.substringAfterLast('/')?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            fun stopLabel()=until?.toString() ?: if(rule?.contains("UNTIL=")==true || rule?.contains("COUNT=")==true) "原有规则" else "无"
            fun redraw() {
                val fmt=DateTimeFormatter.ofPattern(if(allDay.isChecked) "yyyy年M月d日 E" else "yyyy年M月d日 E ah:mm",java.util.Locale.CHINA)
                fun dateValue(value: LocalDateTime): String {
                    val current = forecast[value.toLocalDate()]
                    return value.format(fmt) + if (current==null) "" else "\n$current"
                }
                startButton.setSubtitle(dateValue(start))
                endButton.setSubtitle(dateValue(end))
                place.setSubtitle(location.text.toString().ifBlank { "无" })
                zoneButton.setSubtitle(offsetLabel(tz,start)); zoneButton.visibility=if(allDay.isChecked)View.GONE else View.VISIBLE
                val cadence=rule?.substringBefore(";UNTIL=")?.substringBefore(";COUNT=")
                repeat.setSubtitle(if(lunar) "每农历年" else names.getOrNull(rules.indexOf(cadence)) ?: "自定义重复周期")
                val first = reminders.firstOrNull()
                reminder.setSubtitle(if (allDay.isChecked) CalendarReminderChoice.caption(first)
                    else if (first == 0) "发生时" else timedReminderCaption(first))
            }
            fun pick(value:LocalDateTime,onlyDate:Boolean=allDay.isChecked,done:(LocalDateTime)->Unit) {
                DatePickerDialog(this,{_,y,m,d->
                    val date=LocalDate.of(y,m+1,d)
                    if(onlyDate) done(date.atTime(value.toLocalTime())) else TimePickerDialog(this,{_,hr,min->done(date.atTime(hr,min))},value.hour,value.minute,true).show()
                },value.year,value.monthValue-1,value.dayOfMonth).show()
            }
            startButton.setOnClickListener { pick(start) { val duration=Duration.between(start,end); start=it; end=start.plus(duration); redraw() } }
            endButton.setOnClickListener { pick(end) { end=it; redraw() } }
            place.setOnClickListener {
                val edit=input("",location.text.toString()).apply {
                    background=null; setPadding(0,0,0,0); setSelection(text.length)
                    filters=arrayOf(android.text.InputFilter.LengthFilter(256))
                    imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                }
                val page=FrameLayout(this).apply {
                    place(label("地点:",38,0xffbbbbbb.toInt()).apply { gravity=Gravity.CENTER_VERTICAL or Gravity.END },0,34,127,52)
                    place(edit,150,36,900,52)
                }
                val locationPage=subpage("地点",column().apply {
                    addView(page,MATCH_PARENT,px(125))
                    addView(View(context).apply { setBackgroundColor(0xffe5e5e5.toInt()) },MATCH_PARENT,px(3))
                }) { location.setText(edit.text); redraw() }
                edit.requestFocus()
                edit.post { locationPage.window?.insetsController?.show(WindowInsets.Type.ime()) }
            }
            zoneButton.setOnClickListener { selectZone(tz,start) { tz=it; redraw() } }
            reminder.setOnClickListener {
                val current = reminders.firstOrNull()
                if (allDay.isChecked) {
                    allDayReminderPage(current) { minutes ->
                        reminders = listOfNotNull(minutes)
                        redraw()
                    }
                } else {
                    val presets = listOf(null, 0, 5, 15, 30, 60, 120, 1440, 2880, 10080)
                    val values = if (current in presets) presets else presets + current
                    val labels = values.map(::timedReminderCaption)
                    choicePage("提醒", labels, values.indexOf(current)) { i, dialog ->
                        dialog.dismiss()
                        if (values[i] != current) reminders = listOfNotNull(values[i])
                        redraw()
                    }
                }
            }
            repeat.setOnClickListener {
                val lunarText=lunarDate(start.toLocalDate())?.let { "（"+it.monthName+it.dayName+"）" }.orEmpty()
                val options=names.toMutableList().apply { this[6]+=lunarText }
                val current=if(lunar)6 else rules.indexOf(rule?.substringBefore(";UNTIL=")?.substringBefore(";COUNT=")).let { if(it<0)7 else it }
                val extra=column().apply {
                    val stop=valueLabel().apply {
                        setTitle("停止重复"); setSubtitle(stopLabel()); isEnabled=current!=0
                        if (!isEnabled) {
                            getSubtitleView().setTextColor(0x7f6c8cd5)
                            getSubtitleView().alpha=.5f
                        }
                    }
                    val reset=ListItemText(context).apply {
                        setTitle("重置停止时间")
                        setArrowVisible(false)
                        getTitleView().apply {
                            gravity=Gravity.CENTER
                            layoutParams.width=px(930)
                            typeface=Fonts.typeface(context,Fonts.WEIGHT_REGULAR)
                            translationX=px(1).toFloat()
                            setTextSize(TypedValue.COMPLEX_UNIT_PX,Design.textPx(context,45f))
                        }
                    }
                    fun updateReset() {
                        reset.isEnabled=current!=0 && (until!=null || rule?.contains("UNTIL=")==true || rule?.contains("COUNT=")==true)
                    }
                    updateReset()
                    fun setCutoff(date:LocalDate?) {
                        until=date; changed=true
                        rule=rule?.split(';')?.filterNot { it.startsWith("COUNT=") || it.startsWith("UNTIL=") }?.joinToString(";")
                        stop.setSubtitle(stopLabel()); updateReset(); redraw()
                    }
                    stop.setOnClickListener {
                        AlertDialog.Builder(context).setItems(arrayOf("无","设置停止时间")) { _,i ->
                            if(i==0) setCutoff(null) else pick(start,true) { setCutoff(it.toLocalDate()) }
                        }.show()
                    }
                    reset.setOnClickListener { setCutoff(null) }
                    box(stop,150,35)
                    box(reset,150)
                    groupRows()
                }
                choicePage("重复",options,current,true,extra) { i,dialog ->
                    if(i==7) customRepeat(rule) {
                        lunar=false; rule=it; changed=true; redraw(); dialog.dismiss()
                    } else {
                        lunar=i==6; rule=rules.getOrNull(i); if(i==0) until=null; changed=true; redraw(); dialog.dismiss()
                    }
                }
            }
            redraw()
            val root=pageRoot()
            val top=FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
            val cancel=ImageView(this).apply {
                setImageDrawable(themes.getDrawable("widget.menu.cancel") ?: getDrawable(android.R.drawable.ic_menu_close_clear_cancel))
                contentDescription="取消"
            }
            val save=toolbarButton("complete","完成") {}
            var saving=false
            fun validateTitle() {
                save.isEnabled=!saving && title.text.isNotBlank()
                save.alpha=if(save.isEnabled) 1f else 0.15f
            }
            validateTitle()
            title.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) {}
                override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) {}
                override fun afterTextChanged(s:android.text.Editable?) = validateTitle()
            })
            top.place(cancel,15,15,90,90); top.place(save,975,15,90,90)
            var account = initialAccount
            val accountLabel = label(account.caption,45).apply {
                paint.isFakeBoldText=true; maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END
                translationY = -px(1).toFloat()
                translationX=px(7).toFloat()
            }
            top.place(FrameLayout(this).apply {
                addView(accountLabel,FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,MATCH_PARENT,Gravity.CENTER))
            },160,0,760,120)
            root.addView(top,MATCH_PARENT,px(120))
            val markKey=item?.let { tag(it,"star") }
            var starred=markKey!=null && prefs.getBoolean(markKey,false)
            var refreshAccountStar:()->Unit = {}
            val form=column().apply {
                val field=FrameLayout(context).apply {
                    background=themes.getDrawable("widget.edittext.bg") ?: panel()

                    setPadding(0,0,0,0)
                }
                val badge=label("餐",34,Color.GRAY).apply { contentDescription="任务图标" }
                val symbols="music card_play car credit_card gift hair_making meal market teeth run birthday milk plane ring meeting coffee shopping trip beer umbrella pill money menstruation train injection book ticket dog appointment".split(' ')
                val descriptions="音乐 扑克 汽车 信用 礼物 美发 吃饭 超市 牙齿 跑步 生日 牛奶 飞机 戒指 会议 咖啡 购物 旅行 啤酒 伞 药片 钞票 生理期 火车 打针 书本 票据 遛狗 会面".split(' ')
                fun badgeAt(index:Int) {
                    val image=if(index<0) themes.getDrawable("app.calendar.badge_selector")
                        ?: themes.getDrawable("app.calendar.ic_event_meal_gray")
                    else themes.getDrawable("app.calendar.ic_event_"+symbols[index])
                    badge.background=image ?: panel(0xffeeeeee.toInt(),34)
                    badge.text=if(image==null) descriptions.getOrNull(index)?.take(1) ?: "＋" else ""
                }
                badgeAt(descriptions.indexOfFirst { title.text.startsWith("【"+it+"】") })
                badge.setOnClickListener {
                    val picker=Dialog(this@CalendarActivity,android.R.style.Theme_Material_Light_Dialog_NoActionBar)
                    val grid=GridLayout(context).apply { columnCount=6; setBackgroundColor(Color.WHITE); setPadding(px(30),px(20),px(30),px(40)) }
                    for(i in symbols.indices) {
                        val icon=themes.getDrawable("app.calendar.ic_event_"+symbols[i])
                        val tile=label(descriptions[i],30).apply {
                            icon?.setBounds(0,0,px(65),px(65)); setCompoundDrawables(null,icon,null,null)
                            setOnClickListener {
                                val original=title.text.toString()
                                val body=if(descriptions.any { original.startsWith("【"+it+"】") }) original.substringAfter('】') else original
                                title.setText("【"+descriptions[i]+"】"+body); title.setSelection(title.length()); badgeAt(i); picker.dismiss()
                            }
                        }
                        grid.addView(tile,px(170),px(145))
                    }
                    picker.setContentView(grid); picker.show()
                    picker.window?.apply { setBackgroundDrawableResource(android.R.color.transparent); setGravity(Gravity.BOTTOM); setLayout(MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT) }
                }
                field.place(View(context).apply { setBackgroundColor(0x08000000) },0,2,100,110)
                field.place(badge,16,24,65,65)
                title.hint=""; title.background=null; title.setPadding(0,0,0,0)
                title.imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
                field.place(title,130,31,765,52)
                field.place(View(context).apply { setBackgroundColor(0xffeeeeee.toInt()) },925,7,2,100)
                val starHost=FrameLayout(context)
                refreshAccountStar = {
                    starHost.removeAllViews()
                    starHost.addView(starButton({ account.color },{ starred }) { starred=!starred },MATCH_PARENT,MATCH_PARENT)
                }
                refreshAccountStar()
                field.place(starHost,927,24,93,65)
                box(field,114,30)
                val tip=LinearLayout(context).apply {
                    gravity=Gravity.CENTER
                    run {
                        addView(label("也可以点击",34,0xff787878.toInt()))
                        val image=themes.getDrawable("app.calendar.badge_small") ?: themes.getDrawable("app.calendar.ic_event_meal_gray")
                        if (image==null) addView(label("左侧图标",34,Color.GRAY))
                        else addView(ImageView(context).apply {
                            setImageDrawable(image); contentDescription="任务图标示例"
                        },LinearLayout.LayoutParams(px(38),px(38)).apply { setMargins(px(10),0,px(10),0) })
                        addView(label("用图形来新建任务",34,0xff787878.toInt()))
                    }
                    setPadding(0,0,0,px(20))
                }
                tip.translationY=px(4).toFloat()
                addView(tip,MATCH_PARENT,px(100))
                clipChildren=false
                fun row(name:String,v:ListItemText,gap:Int=0) {
                    v.setTitle(name)
                    if (gap > 0) v.groupPosition = GroupPosition.SINGLE
                    if (v === startButton || v === endButton) {
                        v.getTitleView().setTextSize(TypedValue.COMPLEX_UNIT_PX, Design.textPx(context,45f))
                        v.getSubtitleView().setPadding(0,0,px(5),0)
                    }
                    box(v,150,gap)
                }
                row("起始时间",startButton); row("终止时间",endButton); box(allDayRow,150)
                row("时区",zoneButton)
                startButton.groupPosition=GroupPosition.TOP
                endButton.groupPosition=GroupPosition.MIDDLE
                zoneButton.groupPosition=GroupPosition.BOTTOM
                fun updateGroup() {
                    allDayRow.groupPosition=if (allDay.isChecked) GroupPosition.BOTTOM else GroupPosition.MIDDLE
                }
                updateGroup()
                allDayRow.setOnCheckedChangeListener { _,on ->
                    if(!on && end<=start) end=start.plusHours(1)
                    redraw(); updateGroup()
                }
                row("提醒",reminder,35); if(!single && item?.originalId==null) row("重复",repeat,35)
                guests?.let { box(it,150,35) }
                row("地点",place,35)
                description.background=themes.getDrawable("widget.edittext.bg") ?: panel()
                description.setTextSize(TypedValue.COMPLEX_UNIT_PX, Design.textPx(context,38f))
                description.setHintTextColor(0xffd9d9d9.toInt())
                description.setPadding(px(45),px(31),px(45),0)
                box(description,250,35)
            }
            root.addView(ScrollView(this).apply { addView(form) })
            val dialog=Dialog(this,android.R.style.Theme_Material_Light_NoActionBar).apply { setContentView(root) }
            fun selectAccount(cal: CalendarInfo) {
                account = cal
                id = cal.id
                accountLabel.text = cal.caption
                val arrow=object : android.graphics.drawable.ShapeDrawable() {
                    override fun draw(canvas:android.graphics.Canvas) {
                        paint.color=0xff999999.toInt()
                        paint.strokeWidth=px(5).toFloat()
                        val x=bounds.exactCenterX(); val y=bounds.exactCenterY()
                        canvas.drawLine(x-px(11),y-px(5),x,y+px(5),paint)
                        canvas.drawLine(x,y+px(5),x+px(11),y-px(5),paint)
                    }
                }.apply { intrinsicWidth=px(35); intrinsicHeight=px(20) }
                accountLabel.setCompoundDrawablesWithIntrinsicBounds(dot(cal.color),null,arrow,null)
                accountLabel.compoundDrawablePadding = px(15)
                refreshAccountStar()
                guests?.visibility = if(cal.local) View.GONE else View.VISIBLE
            }
            selectAccount(initialAccount)
            if (item == null) dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)


            showPage(dialog)
            title.requestFocus(); title.setSelection(title.length())
            if (item != null) {
                title.post { dialog.window?.insetsController?.show(WindowInsets.Type.ime()) }
            }
            fun choose(first: Boolean) {
                accountMenu("请选择将任务保存至", options) { picked ->
                    selectAccount(picked)
                    if (first && !prefs.getBoolean("accountChosen",false)) {
                        prefs.edit().putLong("defaultCalendar",picked.id).putBoolean("accountChosen",true).apply()
                    }
                }
            }
            accountLabel.setOnClickListener { if(!saving) choose(false) }
            if (ask) choose(true)
            cancel.setOnClickListener { dialog.dismiss() }
            save.setOnClickListener {
                val text=title.text.toString().trim()
                if(text.isEmpty()) { title.error="请输入标题"; return@setOnClickListener }
                val day=allDay.isChecked
                val from=if(day) start.toLocalDate().utcMillis() else start.atZone(tz).toInstant().toEpochMilli()
                val to=if(day) end.toLocalDate().plusDays(1).utcMillis() else end.atZone(tz).toInstant().toEpochMilli()
                if(to<=from || (until?.isBefore(start.toLocalDate())==true && (lunar || rule!=null))) { message("请检查起止时间"); return@setOnClickListener }
                if(lunar && !account.local) { message("农历重复仅支持本地日历"); return@setOnClickListener }
                val cutoff=until
                val r=if(changed && cutoff!=null && rule!=null) rule+";UNTIL="+if(day) cutoff.format(DateTimeFormatter.BASIC_ISO_DATE) else utcStamp.format(cutoff.atTime(23,59,59).atZone(tz)) else rule
                if(guests?.isEnabled==false) return@setOnClickListener
                val invitees=guests?.takeIf { it.visibility==View.VISIBLE }?.text?.toString()?.split(',', '，')?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct()
                if(invitees!=null && (invitees.size>100 || invitees.any { !android.util.Patterns.EMAIL_ADDRESS.matcher(it).matches() })) {
                    guests.error="请检查邀请人邮箱"; return@setOnClickListener
                }
                val base=EventDraft(id,text,from,to,day,if(day) "UTC" else tz.id,location.text.toString(),description.text.toString(),r,reminders,
                    attendees=invitees,uid=item?.uid,rdate=item?.rdate.takeUnless { changed || single },exdate=item?.exdate.takeUnless { changed || single },source=item?.source.takeUnless { changed || single })
                val draft=if(lunar) runCatching { LunarYears.expand(base,checkNotNull(lunarDate(start.toLocalDate())),cutoff) }.getOrNull() else base
                if(draft==null) { message("该日期无法按农历重复"); return@setOnClickListener }
                saving=true; validateTitle(); accountLabel.isEnabled=false; cancel.isEnabled=false
                executor.execute {
                    val saved=runCatching {
                        when {
                            item==null -> repository.insertEvent(draft)
                            single -> repository.replaceRecurringInstance(item,draft)
                            else -> repository.saveEvent(item.id,draft)
                        }
                    }
                    mainExecutor.execute {
                        if(isDestroyed || isFinishing) return@execute
                        saving=false; validateTitle(); accountLabel.isEnabled=true; cancel.isEnabled=true
                        if(saved.isSuccess) {
                            val key="star/"+draft.calendarId+"/"+saved.getOrThrow()+if(draft.repeats) "/"+from else ""
                            val edit=prefs.edit()
                            if(markKey!=null && markKey!=key) edit.remove(markKey)
                            if(starred) edit.putBoolean(key,true) else edit.remove(key)
                            edit.apply()
                            dialog.dismiss(); selected=from.inZone(if(day)ZoneOffset.UTC else zone).toLocalDate(); refreshData()
                            if(reminders.isNotEmpty() && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
                                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),73)
                        } else message("保存失败，请检查日历权限和日期")
                    }
                }
            }
        }
        if (item != null) runTask({
            val available=repository.listCalendars(true).filter { it.writable && !it.managed }
            val account=available.first { it.id==item.calendarId }
            Triple(account,repository.remindersForEvent(item.id),available.filter { it.visible || it.id==account.id })
        }) { (account,minutes,options) -> open(account,minutes,options) }
        else {
            val defaults=listOfNotNull(listOf(null,5,15,30).getOrNull(prefs.getInt("default_reminder",0)))
            runTask({
                val id = repository.ensureDefaultCalendar()
                val options = repository.listCalendars().filter { it.writable && !it.managed }
                options.first { it.id==id } to options
            }) { (account,options) ->
                val ask = prefs.getBoolean("askAccount",false) ||
                    (request == null && !prefs.getBoolean("accountChosen",prefs.contains("defaultCalendar")))
                open(account,defaults,options,ask)
            }
        }
    }
}
internal fun lunarDate(date: LocalDate): LunarDate? { if (date < LocalDate.of(1900, 1, 31) || date.year > 2050) return null; return LunarDate(Calendar.getInstance().apply { clear(); set(date.year, date.monthValue - 1, date.dayOfMonth, 12, 0) }) }
