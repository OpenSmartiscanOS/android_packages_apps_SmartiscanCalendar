/*
 * Copyright (C) 2026 The Smartiscan Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.smartiscan.calendar

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** An all-day reminder uses an offset from local midnight and a wall-clock time. */
internal class CalendarReminderChoice(initialMinutes: Int?) {
    private val initialDay = initialMinutes?.let(::dayFor)
    private val days = standardDays.let { if (initialDay in it) it else it + initialDay }
    var selected = days.indexOf(initialDay)
        private set
    var time: LocalTime = initialMinutes?.let { timeFor(dayFor(it), it) } ?: LocalTime.of(9, 0)
        private set

    val choices = days.map(::label)
    val canSetTime: Boolean get() = days[selected] != null
    val minutes: Int? get() = days[selected]?.let { it * 1440 - time.toSecondOfDay() / 60 }

    fun select(index: Int) {
        require(index in days.indices)
        selected = index
    }

    fun setTime(hour: Int, minute: Int) {
        check(canSetTime)
        time = LocalTime.of(hour, minute)
    }

    fun formattedTime(use24Hours: Boolean): String = time.format(
        DateTimeFormatter.ofPattern(if (use24Hours) "HH:mm" else "ah:mm", Locale.CHINA)
    )

    companion object {
        private val standardDays = listOf(null, 0, 1, 2, 7)

        private fun dayFor(minutes: Int): Int = Math.floorDiv(minutes, 1440) + if (minutes % 1440 == 0) 0 else 1

        private fun timeFor(day: Int, minutes: Int): LocalTime =
            LocalTime.ofSecondOfDay((day * 1440L - minutes) * 60)

        /** The reminder time remains local when the day has a daylight saving transition. */
        fun triggerAt(eventDate: LocalDate, minutes: Int, zone: ZoneId): Long {
            val day = dayFor(minutes)
            return eventDate.minusDays(day.toLong()).atTime(timeFor(day, minutes)).atZone(zone).toInstant().toEpochMilli()
        }

        // Existing imported offsets get an extra option so they remain selectable.
        private fun label(day: Int?): String = when (day) {
            null -> "无"
            0 -> "任务发生当天"
            7 -> "1 周前"
            else -> if (day < 0) "${-day} 天后" else "$day 天前"
        }

        fun caption(minutes: Int?): String = label(minutes?.let(::dayFor))
    }
}
