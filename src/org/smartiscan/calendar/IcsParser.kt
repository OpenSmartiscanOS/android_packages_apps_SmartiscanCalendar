package org.smartiscan.calendar

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

data class ParsedIcsEvent(
    val uid: String?, val title: String, val beginMillis: Long, val endMillis: Long,
    val allDay: Boolean, val timeZone: String, val location: String, val description: String,
    val recurrenceRule: String?, val exdate:String?, val alarms:List<Int>,
) {
    fun toDraft(calendarId: Long) = EventDraft(calendarId, title, beginMillis, endMillis,
        allDay, timeZone, location, description, recurrenceRule, alarms, uid=uid, exdate=exdate)
}

object IcsParser {
    private const val MAX_BYTES = 4 * 1024 * 1024
    private val date = DateTimeFormatter.BASIC_ISO_DATE
    private val dateTime = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss", Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT)
    private val days = Regex("(?:[+-]?[1-9][0-9]?)?(?:MO|TU|WE|TH|FR|SA|SU)")
    private val weekday = Regex("MO|TU|WE|TH|FR|SA|SU")
    private val dateValue = Regex("[0-9]{8}")
    private val timeValue = Regex("[0-9]{8}T[0-9]{6}Z?")

    internal var apkPath: String? = null
    // A bundled system app can have primaryCpuAbi=null. Load only from our own signed,
    // zipaligned APK in that case. Never accept a library path from an import Intent.
    private val library by lazy {
        try {
            System.loadLibrary("smartiscan_ics")
        } catch (missing: UnsatisfiedLinkError) {
            val path = apkPath ?: throw missing
            val abi = android.os.Build.SUPPORTED_64_BIT_ABIS.firstOrNull() ?: throw missing
            System.load("$path!/lib/$abi/libsmartiscan_ics.so")
        }
    }

    private external fun decode(input: ByteArray): String?

    fun parse(input: InputStream, floatingZone: ZoneId = ZoneId.systemDefault()): List<ParsedIcsEvent> {
        val bytes = input.readNBytes(MAX_BYTES + 1)
        require(bytes.size <= MAX_BYTES) { "ICS 文件过大" }
        library
        val json = JSONArray(requireNotNull(decode(bytes)) { "ICS 格式无效或包含不支持的内容" })
        return List(json.length()) { i ->
            try {
                event(json.getJSONObject(i), floatingZone)
            } catch (e: RuntimeException) {
                // Parser diagnostics can contain private event fields.
                throw IllegalArgumentException("ICS 第 " + (i + 1) + " 个日程的日期或重复规则无效")
            }
        }
    }

    private data class DateValue(val date: LocalDate, val millis: Long, val allDay: Boolean, val zone: ZoneId)

    private fun value(obj: JSONObject, key: String, floatingZone: ZoneId): DateValue {
        val raw = obj.getString(key)
        val valueType = obj.optString(key + "_VALUE").uppercase(Locale.ROOT)
        val tz = obj.optString(key + "_TZID")
        if (dateValue.matches(raw)) {
            require(valueType == "DATE" && tz.isEmpty())
            val day = LocalDate.parse(raw, date)
            require(day.year in 1900..2199)
            return DateValue(day, day.toEpochDay() * 86400000L, true, ZoneOffset.UTC)
        }
        require((valueType.isEmpty() || valueType == "DATE-TIME") && timeValue.matches(raw))
        val utc = raw.endsWith('Z')
        require(!utc || tz.isEmpty())
        val zone = when {
            utc -> ZoneOffset.UTC
            tz.isNotEmpty() -> ZoneId.of(tz)
            else -> floatingZone
        }
        val local = LocalDateTime.parse(raw.removeSuffix("Z"), dateTime)
        require(local.year in 1900..2199)
        // RFC 5545 selects the first occurrence in an overlap and the pre-gap offset.
        return DateValue(local.toLocalDate(), local.atZone(zone).toInstant().toEpochMilli(), false, zone)
    }

    private fun event(obj: JSONObject, floatingZone: ZoneId): ParsedIcsEvent {
        val start = value(obj, "DTSTART", floatingZone)
        val end = if (obj.has("DTEND")) value(obj, "DTEND", floatingZone) else null
        require(end == null || (start.allDay == end.allDay && end.millis > start.millis))
        val endMillis = end?.millis ?: (start.millis + if (start.allDay) 86400000L else 0L)
        val rule = obj.optString("RRULE").takeIf { obj.has("RRULE") }?.also { validateRule(it, start) }
        val exdate=if(obj.has("EXDATE")) {
            require(rule!=null)
            val values=obj.getString("EXDATE").split(',')
            require(values.size in 1..500)
            values.joinToString(",") { raw ->
                val excluded=value(obj.put("EXDATE",raw),"EXDATE",floatingZone)
                require(excluded.allDay==start.allDay)
                utcStamp.format(java.time.Instant.ofEpochMilli(excluded.millis))
            }
        } else null
        val alerts=obj.getJSONArray("alarms")
        val alarms=List(alerts.length()) { index ->
            val duration=java.time.Duration.parse(alerts.getString(index))
            require(duration.nano==0 && duration.seconds%60==0L && duration.seconds in -1209600L..86340L)
            -(duration.seconds/60).toInt()
        }.distinct()
        return ParsedIcsEvent(obj.optString("UID").takeIf { it.isNotBlank() },
            obj.optString("SUMMARY").ifBlank { "无标题日程" }, start.millis, endMillis, start.allDay,
            if (start.zone == ZoneOffset.UTC) "UTC" else start.zone.id,
            obj.optString("LOCATION"), obj.optString("DESCRIPTION"), rule, exdate, alarms)
    }

    private fun validateRule(rule: String, start: DateValue) {
        val fields = linkedMapOf<String, String>()
        for (part in rule.split(';')) {
            val pair = part.split('=', limit = 2)
            require(pair.size == 2 && pair[1].isNotEmpty() && fields.put(pair[0], pair[1]) == null)
        }
        val frequency = fields["FREQ"]
        require(frequency in setOf("DAILY", "WEEKLY", "MONTHLY", "YEARLY"))
        require(!(fields.containsKey("COUNT") && fields.containsKey("UNTIL")))
        require(fields.keys.none { it !in setOf("FREQ", "COUNT", "UNTIL", "INTERVAL", "BYDAY", "BYMONTHDAY", "BYMONTH", "BYSETPOS", "WKST") })
        fun numbers(key: String, range: IntRange, max: Int) {
            fields[key]?.let { raw ->
                val values = raw.split(',')
                require(values.size <= max && values.distinct().size == values.size && values.all {
                    val number = it.toIntOrNull()
                    number != null && number in range && number != 0
                })
            }
        }
        numbers("COUNT", 1..10000, 1)
        numbers("INTERVAL", 1..366, 1)
        numbers("BYMONTH", 1..12, 12)
        numbers("BYMONTHDAY", -31..31, 31)
        numbers("BYSETPOS", -366..366, 16)
        require(frequency != "WEEKLY" || "BYMONTHDAY" !in fields)
        require("BYSETPOS" !in fields || fields.keys.any { it in setOf("BYMONTH", "BYMONTHDAY", "BYDAY") })
        fields["BYDAY"]?.let { raw ->
            val values = raw.split(',')
            require(values.size <= 31 && values.distinct().size == values.size && values.all {
                days.matches(it) && (weekday.matches(it) || (frequency in setOf("MONTHLY", "YEARLY") &&
                    it.dropLast(2).toInt() in -53..53))
            })
        }
        fields["WKST"]?.let { require(weekday.matches(it)) }
        fields["UNTIL"]?.let { raw ->
            if (start.allDay) {
                require(dateValue.matches(raw) && LocalDate.parse(raw, date) >= start.date)
            } else {
                require(raw.endsWith('Z') && timeValue.matches(raw) &&
                    LocalDateTime.parse(raw.removeSuffix("Z"), dateTime).toInstant(ZoneOffset.UTC).toEpochMilli() >= start.millis)
            }
        }
    }
}
