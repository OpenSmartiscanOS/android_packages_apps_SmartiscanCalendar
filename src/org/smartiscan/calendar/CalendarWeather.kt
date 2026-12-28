/*
 * Copyright (C) 2026 The Smartiscan Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.smartiscan.calendar

import android.content.ContentResolver
import android.net.Uri
import android.provider.Settings
import java.time.LocalDate
import org.smartiscan.sdk.weather.WeatherContract as Weather

internal object CalendarWeather {
    internal const val UNIT = "smartiscan_weather_temperature_unit"
    val uri: Uri = Uri.parse(Weather.DAILY_URI)

    private val conditions = "晴 多云 阴 阵雨 雷阵雨 雷阵雨伴冰雹 雨夹雪 小雨 中雨 大雨 暴雨 大暴雨 特大暴雨 阵雪 小雪 中雪 大雪 暴雪 雾 冻雨 沙尘暴 小到中雨 中到大雨 大到暴雨 暴雨到大暴雨 大暴雨到特大暴雨 小到中雪 中到大雪 大到暴雪 浮尘 扬沙 沙尘暴 浓雾".split(' ')

    fun read(resolver: ContentResolver): Map<LocalDate, String> = runCatching {
        val fahrenheit = Settings.Secure.getInt(resolver, UNIT, 1) == 2
        val columns = arrayOf(Weather.COLUMN_DATE, Weather.COLUMN_WEATHER_CODE,
            if (fahrenheit) Weather.COLUMN_LOW_FAHRENHEIT else Weather.COLUMN_LOW_CELSIUS,
            if (fahrenheit) Weather.COLUMN_HIGH_FAHRENHEIT else Weather.COLUMN_HIGH_CELSIUS)
        buildMap {
            resolver.query(uri, columns, null, null, null)?.use { cursor ->
                repeat(5) {
                    if (!cursor.moveToNext()) return@use
                    if ((0..3).any(cursor::isNull)) return@repeat
                    val date = runCatching { LocalDate.parse(cursor.getString(0)) }.getOrNull() ?: return@repeat
                    val code = cursor.getInt(1)
                    val condition = conditions.getOrNull(code) ?: when (code) {
                        49, 57, 58 -> "浓雾"
                        in 53..56 -> "霾"
                        else -> return@repeat
                    }
                    val lo = cursor.getInt(2)
                    val hi = cursor.getInt(3)
                    if (lo <= hi) put(date, "$condition  $lo 至 $hi" + if (fahrenheit) "°F" else "°C")
                }
            }
        }
    }.getOrDefault(emptyMap())
}
