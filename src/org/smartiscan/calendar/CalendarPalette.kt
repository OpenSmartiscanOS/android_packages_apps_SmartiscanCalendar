package org.smartiscan.calendar

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import org.smartiscan.sdk.theme.ThemeManager
import org.smartiscan.ui.Design

internal enum class CalendarInk(val key: String, val label: String, rgb: Int, val text: Int) {
    RED("red", "红色", 0xee4f42, 0xffcc3e39.toInt()),
    ORANGE("orange", "橙色", 0xffa926, 0xffe68422.toInt()),
    YELLOW("yellow", "黄色", 0xffde32, 0xffe6b217.toInt()),
    GREEN("green", "绿色", 0xb7da2b, 0xff8aad37.toInt()),
    CYAN("cyan", "青色", 0x7ae0f5, 0xff42ceeb.toInt()),
    BLUE("blue", "蓝色", 0x5b88f2, 0xff3965cc.toInt()),
    PURPLE("purple", "紫色", 0xa456de, 0xff934ecc.toInt()),
    WHITE("white", "白色", 0xe1e4e7, 0x66000000);

    val color = Color.BLACK or rgb
    fun card(context: Context, day: Boolean): Drawable {
        val name = if (day) "day_view_" + (if (this == WHITE) "grey" else key) + "_item_up"
            else "month_" + key + "_grid"
        return ThemeManager.from(context).getDrawable("app.calendar." + name) ?: GradientDrawable().apply {
            val tint = this@CalendarInk.color and 0xffffff
            setColor(0x1a000000 or tint)
            setStroke(Design.px(context, 2f), 0x55000000 or tint)
            cornerRadius = Design.px(context, if (day) 5f else 20f).toFloat()
        }
    }
    companion object {
        fun forColor(value: Int?): CalendarInk = when (value) {
            null, 0xff527beb.toInt() -> BLUE
            Color.WHITE -> WHITE
            else -> entries.firstOrNull { it.color == value } ?: BLUE
        }
    }
}
