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
    private var firstMove = false
    private var dragging = false
    private var lastY = 0
    private val cards get() = getChildAt(0)

    init {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            cards.animate().cancel()
            downX = event.x
            downY = event.y
            firstMove = true
            dragging = false
        }
        // AbsListView uses a smaller threshold only on the first MOVE. A short
        // agenda has no native scroll range, so handle its drag here and cancel
        // any pending row click as soon as vertical movement wins.
        if (action == MotionEvent.ACTION_MOVE && event.pointerCount == 1 && cards.height <= height) {
            val threshold = if (firstMove) (slop * .6f).toInt() else slop
            firstMove = false
            val travel = event.y - downY
            if (!dragging && abs(travel) > maxOf(threshold.toFloat(), abs(event.x - downX))) {
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
                dragging = true
                lastY = downY.toInt() + if (travel > 0) threshold else -threshold
            }
            if (dragging) {
                val y = event.y.toInt()
                overScrollBy(0, lastY - y, 0, 0, 0, 0, 0, height, true)
                lastY = y
            }
        }
        val handled = dragging || super.dispatchTouchEvent(event)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            dragging = false
            val distance = abs(cards.translationY)
            if (distance > 0f) {
                cards.animate().translationY(0f).setInterpolator(DecelerateInterpolator(2f))
                    .setDuration((1000 * sqrt(distance / 4000f)).toLong()).start()
            }
        }
        return handled
    }

    override fun overScrollBy(dx: Int, dy: Int, x: Int, y: Int, rangeX: Int, rangeY: Int,
                              maxX: Int, maxY: Int, touch: Boolean): Boolean {
        if (!touch || height == 0) return super.overScrollBy(dx, dy, x, y, rangeX, rangeY, maxX, maxY, touch)
        val offset = -cards.translationY
        val distance = abs(offset)
        // A11 ViewSmtEx resists outward motion only. On reversal first consume
        // the displaced distance, then scroll normally through the remaining rows.
        val delta = when {
            // With no scrollable rows the crossing MOVE stops at rest. A
            // subsequent MOVE may pull the cards out on the opposite side.
            rangeY == 0 && offset * dy < 0f && abs(dy) > distance -> -offset.toInt()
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
