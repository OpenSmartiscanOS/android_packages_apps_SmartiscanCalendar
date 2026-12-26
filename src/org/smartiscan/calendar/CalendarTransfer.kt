package org.smartiscan.calendar

import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** Export changed occurrences as independent events and exclude their original dates. */
object CalendarTransfer {
    class UnsupportedDates : IllegalArgumentException()
    private val stamp=DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss",Locale.ROOT)
    private val date=DateTimeFormatter.BASIC_ISO_DATE
    private fun escape(text:String)=text.replace("\\","\\\\").replace("\r\n","\n").replace('\r','\n')
        .replace("\n","\\n").replace(",","\\,").replace(";","\\;")
    fun export(repo:CalendarRepository,id:Long):ByteArray {
        val items=repo.byCalendar(id)
        require(items.size in 1..500)
        val exceptions=items.filter { it.originalId!=null }.groupBy { it.originalId }
        val output=StringBuilder()
        fun line(value:String) {
            require(value.toByteArray().size<=16384)
            var length=0
            var i=0
            while(i<value.length) {
                val cp=value.codePointAt(i)
                val n=when { cp<128->1; cp<2048->2; cp<65536->3; else->4 }
                if(length+n>75) { output.append("\r\n "); length=1 }
                output.appendCodePoint(cp); i+=Character.charCount(cp); length+=n
            }
            output.append("\r\n")
            require(output.length<=4*1024*1024)
        }
        line("BEGIN:VCALENDAR"); line("VERSION:2.0"); line("PRODID:-//Smartiscan//Calendar//ZH")
        for(e in items.filterNot { it.canceled }) {
            if(e.lunar || !e.rdate.isNullOrBlank()) throw UnsupportedDates()
            line("BEGIN:VEVENT")
            line("UID:"+escape(e.uid?.takeIf { e.originalId==null } ?: UUID.randomUUID().toString()+"@smartiscan"))
            line("DTSTAMP:"+utcStamp.format(java.time.Instant.now()))
            fun time(key:String,ms:Long) {
                val zone=e.timeZone.zoneOrDefault()
                val local=ms.inZone(zone)
                if(e.allDay) line(key+";VALUE=DATE:"+ms.inZone(ZoneOffset.UTC).toLocalDate().format(date))
                else if(zone.normalized()==ZoneOffset.UTC) line(key+":"+utcStamp.format(local))
                else {
                    require(zone.id.matches(Regex("[A-Za-z0-9_/+.-]+")))
                    line(key+";TZID="+zone.id+":"+stamp.format(local))
                }
            }
            time("DTSTART",e.beginMillis)
            if(e.endMillis>e.beginMillis) time("DTEND",e.endMillis)
            line("SUMMARY:"+escape(e.title)); line("DESCRIPTION:"+escape(e.description)); line("LOCATION:"+escape(e.location))
            e.recurrenceRule?.let { require(!it.contains('\n') && !it.contains('\r')); line("RRULE:"+it) }
            val skip=mutableSetOf<String>()
            e.exdate?.takeIf { it.isNotEmpty() }?.let { skip.addAll(it.split(',')) }
            exceptions[e.id].orEmpty().forEach { skip.add(utcStamp.format(java.time.Instant.ofEpochMilli(checkNotNull(it.originalTime)))) }
            if(skip.isNotEmpty()) {
                require(skip.all { it.matches(Regex("[0-9]{8}(T[0-9]{6}Z)?")) })
                if(e.allDay) line("EXDATE;VALUE=DATE:"+skip.joinToString(",") { it.take(8) }) else line("EXDATE:"+skip.joinToString(","))
            }
            for(m in repo.remindersForEvent(e.id)) {
                line("BEGIN:VALARM"); line("ACTION:DISPLAY"); line("DESCRIPTION:Reminder")
                line("TRIGGER:"+(if(m>0) "-" else "")+"PT"+kotlin.math.abs(m)+"M"); line("END:VALARM")
            }
            line("END:VEVENT")
        }
        line("END:VCALENDAR")
        val bytes=output.toString().toByteArray()
        IcsParser.parse(bytes.inputStream())
        return bytes
    }
}
