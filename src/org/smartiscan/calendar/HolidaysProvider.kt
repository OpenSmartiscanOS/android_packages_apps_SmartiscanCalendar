package org.smartiscan.calendar

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import java.time.LocalDate

class HolidaysProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor {
        val date = dateFromUri(uri)
        require(selection.isNullOrEmpty() && selectionArgs.isNullOrEmpty() && sortOrder.isNullOrEmpty()) {
            "Holiday queries do not accept SQL arguments"
        }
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

    override fun query(uri: Uri, projection: Array<out String>?, queryArgs: Bundle?,
        cancellationSignal: CancellationSignal?): MatrixCursor {
        require(queryArgs == null || queryArgs.keySet().all {
            it == ContentResolver.QUERY_ARG_SQL_SELECTION ||
                it == ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS || it == ContentResolver.QUERY_ARG_SQL_SORT_ORDER
        }) { "Unsupported holiday query arguments" }
        cancellationSignal?.throwIfCanceled()
        return query(uri, projection, queryArgs?.getString(ContentResolver.QUERY_ARG_SQL_SELECTION),
            queryArgs?.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS),
            queryArgs?.getString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER))
    }

    override fun getType(uri: Uri): String {
        dateFromUri(uri)
        return "vnd.android.cursor.item/vnd.org.smartiscan.holiday"
    }

    private fun dateFromUri(uri: Uri): LocalDate {
        val match = julianPath.matchEntire(uri.encodedPath.orEmpty())
        require(uri.scheme == ContentResolver.SCHEME_CONTENT && uri.authority == AUTHORITY &&
            uri.encodedQuery == null && uri.encodedFragment == null && match != null) {
            "Expected content://$AUTHORITY/julianday/<Julian day number>"
        }
        return LocalDate.ofEpochDay(match.groupValues[1].toLong() - 2440588L)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    private companion object {
        const val AUTHORITY = "org.smartiscan.calendar.holidays"
        val julianPath = Regex("/julianday/([0-9]{7})")
    }
}
