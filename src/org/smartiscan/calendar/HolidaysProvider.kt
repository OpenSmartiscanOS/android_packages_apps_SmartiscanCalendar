package org.smartiscan.calendar

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import java.time.LocalDate

class HolidaysProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor {
        require(uri.authority == "org.smartiscan.calendar.holidays" && uri.pathSegments.size == 2 &&
            uri.pathSegments.first() == "julianday" && uri.lastPathSegment!!.matches(Regex("[0-9]{7}")))
        require(selection == null && selectionArgs == null && sortOrder == null)
        val date = LocalDate.ofEpochDay(uri.lastPathSegment!!.toLong() - 2440588L)
        val type = HolidayData.type(date)
        val columns = projection?.toList() ?: listOf("isHoliday", "holidayType")
        require(columns.size in 1..2 && columns.distinct().size == columns.size)
        return MatrixCursor(columns.toTypedArray(), 1).apply {
            addRow(columns.map { column ->
                when (column) {
                    "isHoliday" -> type.compareTo(0)
                    "holidayType" -> type.coerceAtLeast(0)
                    else -> throw IllegalArgumentException("Unsupported column")
                }
            })
        }
    }

    override fun getType(uri: Uri) = "vnd.android.cursor.item/vnd.org.smartiscan.holiday"
    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
