package org.smartiscan.calendar

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.*
import android.widget.*
import java.time.*
import org.smartiscan.sdk.theme.ThemeManager
import org.smartiscan.ui.Design
import org.smartiscan.ui.Fonts
import org.smartiscan.ui.SolarCalendar
import org.smartiscan.ui.widget.LunarDate

internal fun festival(date:LocalDate,lunar:LunarDate?):String? {
    val solar=when(date.monthValue*100+date.dayOfMonth) {
        101->"元旦"; 214->"情人节"; 308->"妇女节"; 501->"劳动节"; 601->"儿童节"; 910->"教师节"; 1001->"国庆节"; 1224->"平安夜"; 1225->"圣诞节"; else->null
    }
    val traditional=if(lunar==null || lunar.isLeapMonth) null else when(lunar.month*100+lunar.day) {
        101->"春节"; 115->"元宵节"; 505->"端午节"; 707->"七夕"; 815->"中秋节"; 909->"重阳节"; 1208->"腊八节"
        1229,1230->if(lunarDate(date.plusDays(1))?.month==1) "除夕" else null
        else->null
    }
    return traditional ?: SolarCalendar.getSolarTerm(date) ?: solar
}

internal class MonthGrid(context: Context, selected: LocalDate, weekStart: LocalDate, firstDay:DayOfWeek,
    compact:Boolean, showLunar:Boolean, holidays:Boolean, events:List<EventRecord>, zone:ZoneId,
    private val move:(Long)->Unit, choose: (LocalDate) -> Unit, create: (LocalDate) -> Unit) : LinearLayout(context) {
    private val theme = ThemeManager.from(context)
    private fun px(value: Int) = Design.px(context, value.toFloat())
    private fun color(name: String, fallback: Int) = theme.getColor("app.calendar." + name, fallback)
    private fun label(value: String, size: Float, tint: Int) = TextView(context).apply {
        text=value; gravity=Gravity.CENTER; setTextColor(tint)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, Design.textPx(context, size))
        typeface=Fonts.typeface(context, Fonts.WEIGHT_MEDIUM); includeFontPadding=false
    }
    fun offsetRows(dx: Float) {
        for (i in 1 until childCount) getChildAt(i).translationX = dx
    }
    private var downX=0f
    private var downY=0f
    override fun onInterceptTouchEvent(e:MotionEvent):Boolean {
        if (!isEnabled) return true
        if(e.actionMasked==MotionEvent.ACTION_DOWN) { downX=e.x; downY=e.y; parent.requestDisallowInterceptTouchEvent(true) }
        return e.actionMasked==MotionEvent.ACTION_MOVE && maxOf(kotlin.math.abs(e.x-downX),kotlin.math.abs(e.y-downY))>px(18)
    }
    override fun onTouchEvent(e:MotionEvent):Boolean {
        if (!isEnabled) return true
        if(e.actionMasked==MotionEvent.ACTION_UP) {
            val x=e.x-downX; val y=e.y-downY
            if(kotlin.math.abs(x)>maxOf(px(90).toFloat(),kotlin.math.abs(y))) {
                move(if(x>0) -1 else 1)
            }
        }
        return true
    }
    init {
        orientation=VERTICAL; setPadding(px(30),0,px(30),px(32))
        val now=LocalDate.now(zone)
        val first=selected.withDayOfMonth(1)
        val offset=(first.dayOfWeek.value-firstDay.value+7)%7
        val start=if(compact) weekStart else first.minusDays(offset.toLong())
        val ink=0xff666666.toInt(); val faded=color("month_day_number_other",0xffc4c4c4.toInt())
        // C0855f selects the other lunar ink for the small phone labels.
        val lunarInk=color("month_lunar_other_color",0xffc7cad1.toInt()) or 0xff000000.toInt()
        val rest=color("holiday_icon_green",0xff79ad31.toInt()); val work=color("holiday_icon_red",0xffd44d44.toInt())
        val rows=if(compact) 1 else (offset+first.lengthOfMonth()+6)/7
        val marked=mutableSetOf<LocalDate>()
        val last=start.plusDays(rows*7L)
        for(event in events) {
            var day=maxOf(start,event.date(zone))
            while(day<last && event.occursOn(day,zone)) { marked+=day; day=day.plusDays(1) }
        }
        for(row in -1 until rows) {
            if(row==0) addView(View(context),LayoutParams.MATCH_PARENT,px(1))
            val strip=LinearLayout(context)
            addView(strip,LayoutParams.MATCH_PARENT,px(if(row<0)80 else 147))
            for(col in 0..6) {
                val slot=if(row<0 || col==6) LayoutParams(0,LayoutParams.MATCH_PARENT,1f) else LayoutParams(px(146),LayoutParams.MATCH_PARENT)
                if(row<0) { strip.addView(label("周"+"日一二三四五六"[(firstDay.value+col)%7],30f,ink).apply {
                    typeface=Fonts.typeface(context,Fonts.WEIGHT_BOLD)
                    translationY=px(1).toFloat()
                },slot); continue }
                val date=start.plusDays((row*7+col).toLong()); val active=date==selected; val current=compact || date.month==selected.month
                val lunar=if(showLunar) lunarDate(date) else null
                val subtitle=if(showLunar) festival(date,lunar) ?: lunar?.let { if(it.day==1) it.monthName else it.dayName }.orEmpty() else ""
                val marker=if(holidays) when(HolidayData.type(date)) { 1->"休"; 2->"班"; else->"" } else ""
                val cell=FrameLayout(context).apply {
                    background=when {
                        active && date==now -> theme.getDrawable("app.calendar.calendar_month_view_today_focused")
                        active -> theme.getDrawable("app.calendar.calendar_month_view_day_focused")
                        date == now -> theme.getDrawable("app.calendar.calendar_month_view_day_unfocused")
                        else -> null
                    }
                    val highlighted = active || (date == now && background != null)
                    // A11 monthbyweek_h/v extend the nine-patch past the cell's clip bounds.
                    background=background?.let { android.graphics.drawable.InsetDrawable(it,-px(3),-px(4),-px(3),-px(4)) }
                    if(background==null) background=GradientDrawable().apply {
                        if(active) colors=intArrayOf(0xff7194f9.toInt(),0xff4d74f5.toInt())
                        else setColor(if(current)Color.WHITE else 0xfffafafa.toInt())
                        setStroke(px(1),if(active)0xff456eef.toInt() else 0xffe8e9eb.toInt())
                    }
                    setPadding(0,0,0,0); contentDescription=date.toString()+" 周"+"一二三四五六日"[date.dayOfWeek.value-1]+" "+subtitle+marker+if(date==now) " 今天" else ""; isSelected=active
                    fun add(v:View,x:Int,y:Int,w:Int,h:Int)=addView(v,FrameLayout.LayoutParams(px(w),px(h)).apply { leftMargin=px(x); topMargin=px(y) })
                    if(marker!="") add(label(marker,21f,if(highlighted)Color.WHITE else if(marker=="休")rest else work),6,5,34,34)
                    if(date in marked) {
                        val image=theme.getDrawable(if(highlighted) "app.calendar.event_dot_focused" else "app.calendar.event_dot")
                        val dot=if(image!=null) ImageView(context).apply { setImageDrawable(image) }
                            else label("●",16f,if(highlighted)Color.WHITE else Color.RED)
                        add(dot,115,12,18,18)
                    }
                    add(label(date.dayOfMonth.toString(),48f,if(highlighted)Color.WHITE else if(current)ink else faded).apply {
                        paint.isFakeBoldText=highlighted
                        if(date.dayOfMonth>=10) letterSpacing=-.02f
                    },if(date.dayOfMonth>=10)0 else 1,41,146,63)
                    add(label(subtitle,18f,if(highlighted)Color.WHITE else if(current)lunarInk else faded).apply {
                        typeface=Fonts.typeface(context,Fonts.WEIGHT_BOLD)
                    },1,106,146,34)
                    if(date.year in 1900..2050) {
                        setOnClickListener { choose(date) }
                        setOnLongClickListener { create(date); true }
                    }
                }
                strip.addView(cell,slot)
            }
        }
    }
}
