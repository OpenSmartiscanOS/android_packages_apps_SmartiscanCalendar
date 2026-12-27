package org.smartiscan.calendar

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.ScrollView
import kotlin.math.abs
import kotlin.math.sqrt

/** Only the agenda moves at an edge. The weekday grid and pad shadow stay put. */
internal class AgendaScrollView(context: Context) : ScrollView(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private val cards get() = getChildAt(0)

    init {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cards.animate().cancel()
            downX = event.x
            downY = event.y
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            val distance = abs(cards.translationY)
            if (distance > 0f) {
                cards.animate().translationY(0f).setInterpolator(DecelerateInterpolator(2f))
                    .setDuration((1000 * sqrt(distance / 4000f)).toLong()).start()
            }
        }
        return handled
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (cards.height > height) return super.onInterceptTouchEvent(event)
        // A short list normally never intercepts. Cancel a row click for vertical
        // drags and give ScrollView a starting pointer when it takes over.
        if (event.actionMasked == MotionEvent.ACTION_MOVE && event.pointerCount == 1 &&
            abs(event.y - downY) > maxOf(slop.toFloat(), abs(event.x - downX))) {
            val start = MotionEvent.obtain(event)
            start.action = MotionEvent.ACTION_DOWN
            start.setLocation(downX, downY)
            super.onTouchEvent(start)
            start.recycle()
            return true
        }
        return false
    }

    override fun overScrollBy(dx: Int, dy: Int, x: Int, y: Int, rangeX: Int, rangeY: Int,
                              maxX: Int, maxY: Int, touch: Boolean): Boolean {
        if (!touch || height == 0) return super.overScrollBy(dx, dy, x, y, rangeX, rangeY, maxX, maxY, touch)
        val offset = -cards.translationY
        val distance = abs(offset)
        // A11 ViewSmtEx resists outward motion only. On reversal first consume
        // the displaced distance, then scroll normally through the remaining rows.
        val delta = when {
            offset * dy <= 0f -> dy
            distance < height * .5f -> (dy * height.toFloat() / (height + 12 * distance)).toInt()
            distance < height * .67f -> (dy * height.toFloat() / (height + 20 * distance)).toInt()
            abs(dy) > 20 -> dy.compareTo(0)
            else -> 0
        }
        val target = y + offset.toInt() + delta
        val clamped = target.coerceIn(0, rangeY)
        cards.translationY = (clamped - target).coerceIn(-height, height).toFloat()
        return super.overScrollBy(dx, clamped - y, x, y, rangeX, rangeY, maxX, maxY, touch)
    }

    override fun fling(velocityY: Int) {
        if (cards.translationY == 0f) super.fling(velocityY)
    }
}
