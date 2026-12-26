package org.smartiscan.calendar

import android.content.Context
import android.graphics.*
import android.util.TypedValue
import android.widget.*
import java.time.*
import org.smartiscan.ui.Design

internal class CalendarDayTimeline(context: Context, date: LocalDate, events: List<EventRecord>, zone:ZoneId, onEvent: (EventRecord) -> Unit) : LinearLayout(context) {
    private fun px(n:Int)=Design.px(context,n.toFloat())
    private data class Slot(val event:EventRecord,val start:Int,val end:Int,var column:Int=0)
    init {
        orientation=VERTICAL; setBackgroundColor(0xfff8f8f8.toInt())
        val all=events.filter { it.allDay }
        val header=LinearLayout(context)
        header.addView(TextView(context).apply { text="全天"; gravity=17; setTextSize(TypedValue.COMPLEX_UNIT_PX,px(30).toFloat()); setTextColor(0xffaaaaaa.toInt()) },px(170),px(108))
        for(item in all) header.addView(TextView(context).apply { text=item.title; setOnClickListener { onEvent(item) } },LayoutParams(0,px(108),1f))
        addView(header)
        fun minute(time:Long):Int {
            val local=time.inZone(zone)
            return when { local.toLocalDate()<date -> 0; local.toLocalDate()>date -> 1440; else -> local.hour*60+local.minute }
        }
        val slots=events.filterNot { it.allDay }.map { e->
            val start=minute(e.beginMillis); Slot(e,start,minOf(1440,maxOf(start+15,minute(e.endMillis))))
        }.sortedBy { it.start }
        // ScrollView measures its child with UNSPECIFIED height. Keep the entire day
        // measurable even when there are no child event views.
        val grid=object:FrameLayout(context) {
            override fun onMeasure(w:Int,h:Int) {
                super.onMeasure(w,MeasureSpec.makeMeasureSpec(px(24*160+72),MeasureSpec.EXACTLY))
            }
            private val halfHour=DashPathEffect(floatArrayOf(px(6).toFloat(),px(8).toFloat()),0f)
            private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
            init { setWillNotDraw(false) }
            override fun onDraw(canvas:Canvas) {
                super.onDraw(canvas)
                for(i in 0..47) {
                    val y=px(i*80+36).toFloat()
                    paint.color=0xffdedede.toInt()
                    paint.pathEffect=if(i%2==1) halfHour else null
                    canvas.drawLine(px(200).toFloat(),y,width.toFloat(),y,paint)
                    if(i%2==0) {
                        val hour=i/2
                        paint.color=0xff999999.toInt(); paint.textSize=px(29).toFloat(); paint.textAlign=Paint.Align.RIGHT
                        canvas.drawText(((hour+11)%12+1).toString()+":00",px(103).toFloat(),y+px(10),paint)
                        paint.textSize=px(16).toFloat()
                        canvas.drawText(if(hour<12) "上午" else "下午",px(136).toFloat(),y+px(2),paint)
                    }
                }
            }
            override fun dispatchDraw(canvas:Canvas) {
                super.dispatchDraw(canvas)
                if(date==LocalDate.now(zone)) {
                    val y=px(36+minute(System.currentTimeMillis())*160/60).toFloat()
                    paint.color=0xffda5c5c.toInt(); canvas.drawCircle(px(170).toFloat(),y,px(7).toFloat(),paint)
                    canvas.drawRect(px(170).toFloat(),y,width.toFloat(),y+px(2),paint); postInvalidateDelayed(60000)
                }
            }
        }
        var index=0
        while(index<slots.size) {
            val first=index; var limit=slots[index].end; val ends=mutableListOf<Int>()
            while(index<slots.size && slots[index].start<limit) {
                val s=slots[index++]; limit=maxOf(limit,s.end)
                val free=ends.indexOfFirst { it<=s.start }
                if(free<0) { s.column=ends.size; ends.add(s.end) } else { s.column=free; ends[free]=s.end }
            }
            val w=844/ends.size
            for(i in first until index) {
                val s=slots[i]
                grid.addView(TextView(context).apply {
                    text=s.event.title; setTextSize(TypedValue.COMPLEX_UNIT_PX,px(28).toFloat()); setBackgroundColor(s.event.color ?: Color.LTGRAY)
                    setOnClickListener { onEvent(s.event) }
                }, FrameLayout.LayoutParams(px(maxOf(1,w-3)),px((s.end-s.start)*160/60)).apply {
                    leftMargin=px(170+w*s.column); topMargin=px(36+s.start*160/60)
                })
            }
        }
        val scroll=ScrollView(context)
        scroll.addView(grid,LayoutParams.MATCH_PARENT,px(24*160+72)); addView(scroll,LayoutParams.MATCH_PARENT,px(1708))
        val hour=if(slots.isEmpty() || date==LocalDate.now(zone)) LocalTime.now(zone).hour else slots.first().start/60
        scroll.post { scroll.scrollTo(0,px(maxOf(0,hour-6)*160)) }
    }
}
