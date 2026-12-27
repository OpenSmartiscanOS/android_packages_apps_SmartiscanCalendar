package org.smartiscan.calendar

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import java.time.LocalDate

/** Keep the weekday header stationary while the old and new week rows slide together. */
internal class CalendarPager(
    context: Context,
    initial: LocalDate,
    private val weekly: Boolean,
    private val grid: (LocalDate) -> MonthGrid,
    private val commit: (LocalDate) -> Unit
) : FrameLayout(context) {
    private var target = initial
    private val pending = ArrayDeque<LocalDate>()
    private var motion: ValueAnimator? = null
    val isTurning get() = motion != null
    private var page = grid(initial)
    private var animatedHeight = 0

    init {
        // Both grids overlap. A background on the incoming grid would hide the outgoing
        // rows and the stationary weekday labels until the transition completes.
        setBackgroundColor(0xfffcfcfc.toInt())
        addView(page, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    fun turn(step: Long) {
        val last = pending.lastOrNull() ?: target
        val next = if (weekly) last.plusWeeks(step) else last.plusMonths(step)
        if (next.year !in 1900..2050) return
        pending.addLast(next)
        if (motion == null) slide(0)
    }

    override fun onMeasure(w: Int, h: Int) {
        super.onMeasure(w, h)
        if (animatedHeight > 0) setMeasuredDimension(measuredWidth, animatedHeight)
    }

    private fun slide(sequence: Int) {
        val previous = target
        target = pending.removeFirst()
        val direction = if (target > previous) 1 else -1
        val incoming = grid(target)
        val outgoing = page
        incoming.getChildAt(0).visibility = View.INVISIBLE
        // Prevent a tap in the still-empty part of the arriving page from selecting a date.
        incoming.isEnabled = false
        incoming.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(incoming, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        incoming.offsetRows(direction * width.toFloat())
        val count = pending.size
        val animator = ValueAnimator.ofFloat(0f, 1f)
        motion = animator
        // SequenceAnimUtils uses the sequence length and the number of queued pages.
        animator.duration = when (sequence) {
            1 -> 200L
            2 -> if (count == 1) 100L else 150L
            else -> 300L
        }
        if (sequence in 1..2) animator.interpolator = when {
            count == sequence -> AccelerateInterpolator()
            sequence == 2 && count == 1 -> LinearInterpolator()
            else -> DecelerateInterpolator()
        }
        animator.addUpdateListener {
            val fraction = it.animatedValue as Float
            val delta = direction * width.toFloat()
            outgoing.offsetRows(-fraction * delta)
            incoming.offsetRows((1f - fraction) * delta)
            if (incoming.height > 0 && incoming.height != outgoing.height) {
                animatedHeight = outgoing.height + ((incoming.height - outgoing.height) * fraction).toInt()
                requestLayout()
            }
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (motion !== animation) return
                motion = null
                animatedHeight = 0
                removeView(outgoing)
                incoming.isEnabled = true
                incoming.getChildAt(0).visibility = View.VISIBLE
                incoming.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
                page = incoming
                if (pending.isEmpty()) commit(target) else slide(pending.size)
            }
        })
        animator.start()
    }

    override fun onDetachedFromWindow() {
        val running = motion
        motion = null
        running?.cancel()
        super.onDetachedFromWindow()
    }
}
