package org.smartiscan.calendar.tests

import android.net.Uri
import android.os.Bundle
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class CalendarSmoke : android.test.InstrumentationTestCase() {
    fun testProvider() {
            val resolver = instrumentation.targetContext.contentResolver
            val jd = julian(LocalDate.of(2026, 1, 1))
            val row = resolver.query(Uri.parse("content://org.smartiscan.calendar.holidays/julianday/$jd"), arrayOf("isHoliday", "holidayType"), null, null, null)!!.use {
                check(it.moveToFirst()); "${it.getInt(0)},${it.getInt(1)}"
            }
            check(row == "1,1") { "holiday query returned $row" }
            for (path in listOf("2450000?bad=1", "24500000", "-1", "2461042/more", "%32202026", "2461042#frag")) {
                try {
                    resolver.query(Uri.parse("content://org.smartiscan.calendar.holidays/julianday/$path"), arrayOf("isHoliday"), null, null, null)?.close()
                    fail("accepted $path")
                } catch (expected: IllegalArgumentException) {}
            }
    }
    fun testIcs() {
            val parserClass = Class.forName("org.smartiscan.calendar.IcsParser")
            val parser = parserClass.getField("INSTANCE").get(null)
            val parse = parserClass.getMethod("parse", java.io.InputStream::class.java, ZoneId::class.java)
            fun parseIcs(body: String) = parse.invoke(parser, ByteArrayInputStream(body.toByteArray()), ZoneId.of("America/Los_Angeles")) as List<*>
            val ics = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:e1\r\nDTSTART;TZID=Asia/Tokyo:20270102T090000\r\nDTEND;TZID=Asia/Tokyo:20270102T100000\r\nSUMMARY:Comma\\, semicolon\\; slash\\\\ and line\\nfold\r\nRRULE:FREQ=WEEKLY;BYDAY=MO,WE;COUNT=4\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:e2\r\nDTSTART;VALUE=DATE:20270103\r\nDTEND;VALUE=DATE:20270105\r\nSUMMARY:two days\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
            val events = parseIcs(ics)
            check(events.size == 2)
            val c = events[0]!!.javaClass
            fun get(event: Any, name: String) = c.getDeclaredField(name).apply { isAccessible = true }.get(event)
            check(get(events[0]!!, "timeZone") == "Asia/Tokyo")
            check(get(events[0]!!, "title") == "Comma, semicolon; slash\\ and line\nfold")
            check(get(events[1]!!, "allDay") == true)
            check((get(events[1]!!, "endMillis") as Long) - (get(events[1]!!, "beginMillis") as Long) == 2 * 86400000L)
            val invalid = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nDTSTART:20270101T100000\nDTEND:20270101T090000\nEND:VEVENT\nEND:VCALENDAR"
            check(runCatching { parseIcs(invalid) }.isFailure)
            val utc = parseIcs("BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nDTSTART:20270102T090000Z\r\nDTEND:20270102T100000Z\r\nEND:VEVENT\r\nEND:VCALENDAR").single()!!
            check(get(utc, "timeZone") == "UTC")
            val floating = parseIcs("BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nDTSTART:20270102T090000\r\nDTEND:20270102T100000\r\nEND:VEVENT\r\nEND:VCALENDAR").single()!!
            check(get(floating, "timeZone") == "America/Los_Angeles")
            val overlap = parseIcs("BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nDTSTART;TZID=America/Los_Angeles:20271107T013000\r\nDTEND;TZID=America/Los_Angeles:20271107T023000\r\nEND:VEVENT\r\nEND:VCALENDAR").single()!!
            check((get(overlap, "endMillis") as Long) > (get(overlap, "beginMillis") as Long))
            val badRules = listOf("FREQ=HOURLY", "FREQ=DAILY;COUNT=2;UNTIL=20270104T000000Z", "FREQ=WEEKLY;BYMONTHDAY=2", "FREQ=MONTHLY;BYDAY=MO;BYDAY=TU", "FREQ=DAILY;BOGUS=1")
            for (rule in badRules) check(runCatching { parseIcs("BEGIN:VCALENDAR\nBEGIN:VEVENT\nDTSTART:20270101T090000Z\nRRULE:$rule\nEND:VEVENT\nEND:VCALENDAR") }.isFailure) { "accepted RRULE $rule" }
            check(runCatching { parseIcs("BEGIN:VCALENDAR\nBEGIN:VEVENT\nDTSTART;VALUE=DATE:20270230\nEND:VEVENT\nEND:VCALENDAR") }.isFailure)
            check(runCatching { parseIcs("BEGIN:VCALENDAR\nBEGIN:VEVENT\nDTSTART;TZID=No/Such_Zone:20270101T090000\nEND:VEVENT\nEND:VCALENDAR") }.isFailure)
            check(runCatching { parseIcs("BEGIN:VCALENDAR\nBEGIN:VEVENT\nDTSTART:20270101T090000Z\nDTEND;VALUE=DATE:20270102\nEND:VEVENT\nEND:VCALENDAR") }.isFailure)
            check(runCatching { parse.invoke(parser, ByteArrayInputStream(ByteArray(4 * 1024 * 1024 + 1)), ZoneId.of("UTC")) }.isFailure)
            check(get(events.first()!!, "recurrenceRule") == "FREQ=WEEKLY;BYDAY=MO,WE;COUNT=4")
            check(get(events.first()!!, "beginMillis") == java.time.Instant.parse("2027-01-02T00:00:00Z").toEpochMilli())
            val single = "BEGIN:VEVENT\nDTSTART:20270102T090000Z\nSUMMARY:fold\n ed\nEND:VEVENT\n"
            fun wrapped(v:String) = "BEGIN:VCALENDAR\n" + v + "END:VCALENDAR"
            assertEquals("folded", get(parseIcs(wrapped(single)).single()!!, "title"))
            assertEquals(500,parseIcs(wrapped(single.repeat(500))).size)
            for (body in listOf(single.repeat(501),single.replace("fold", "x".repeat(16385)),single.replace("fold", "a\u0000b"),single.replace("SUMMARY", "DTSTART:20270102T090000Z\nSUMMARY"),single.replace("END:VEVENT", "END:VCALENDAR"),single.replace("fold", "bad\\q"))) {
                try { parseIcs(wrapped(body)); fail("invalid calendar accepted") }
                catch (expected: java.lang.reflect.InvocationTargetException) { assertTrue(expected.cause is IllegalArgumentException) }
            }
    }
    fun testLunar() {
        // Hong Kong Observatory Gregorian-Lunar Calendar Conversion Tables.
        fun lunar(date: LocalDate) = org.smartiscan.ui.widget.LunarDate(java.util.Calendar.getInstance().apply {
            clear()
            set(date.year, date.monthValue - 1, date.dayOfMonth, 12, 0)
        })
        for (year in listOf(2027,2033)) {
            var leaps = 0
            for (day in 1..LocalDate.of(year,1,1).lengthOfYear()) {
                val date = LocalDate.ofYearDay(year,day)
                val l = lunar(date)
                if (l.isLeapMonth) leaps++
                val back = l.toSolar()!!
                assertEquals(date, LocalDate.of(back.get(1), back.get(2)+1, back.get(5)))
            }
            assertEquals(if (year == 2027) 0 else 10, leaps)
        }
        assertEquals("丁未年正月初一", lunar(LocalDate.of(2027,2,6)).toString())
        assertEquals("丁未年五月廿七", lunar(LocalDate.of(2027,7,1)).toString())
        assertEquals("癸丑年冬月三十", lunar(LocalDate.of(2033,12,21)).toString())
        assertEquals("癸丑年闰冬月初一", lunar(LocalDate.of(2033,12,22)).toString())
        assertEquals("癸丑年腊月初一", lunar(LocalDate.of(2034,1,20)).toString())
    }
    private fun julian(date: LocalDate): Long {
        val a = (14 - date.monthValue) / 12; val y = date.year + 4800 - a; val m = date.monthValue + 12 * a - 3
        return (date.dayOfMonth + (153 * m + 2) / 5 + 365 * y + y / 4 - y / 100 + y / 400 - 32045).toLong()
    }
}
