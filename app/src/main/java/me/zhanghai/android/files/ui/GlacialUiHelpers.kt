/*
 * Copyright (c) 2026 Haoke Community Optimization (based on Material Files by Hai Zhang)
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ProgressBar
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import me.zhanghai.android.files.R

private val FAST_OUT_SLOW_IN = FastOutSlowInInterpolator()
private val DECELERATE_SMOOTH = DecelerateInterpolator(1.6f)

fun Context.isReducedMotionEnabled(): Boolean =
    try {
        Settings.Global.getFloat(
            contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    } catch (_: Exception) {
        false
    }

@SuppressLint("ClickableViewAccessibility")
fun View.attachGlacialPressFeedback() {
    setOnTouchListener { v, event ->
        if (!v.context.isReducedMotionEnabled()) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate()
                        .scaleX(0.96f)
                        .scaleY(0.96f)
                        .alpha(0.92f)
                        .setDuration(110L)
                        .setInterpolator(FAST_OUT_SLOW_IN)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(150L)
                        .setInterpolator(FAST_OUT_SLOW_IN)
                        .start()
                }
            }
        }
        false
    }
}

fun ProgressBar.animateGlacialProgress(targetProgress: Int) {
    val clamped = targetProgress.coerceIn(0, max)
    if (context.isReducedMotionEnabled() || progress == clamped) {
        progress = clamped
        return
    }
    ObjectAnimator.ofInt(this, "progress", progress, clamped).apply {
        duration = 320L
        interpolator = DECELERATE_SMOOTH
        start()
    }
}

/**
 * Lightweight hairline divider inside Glacial Frosted Glass list containers.
 * Draws only in single-column list mode and skips the last row for clean card edges.
 */
class GlacialListDividerDecoration(
    context: Context,
    insetStartDp: Float = 68f,
    insetEndDp: Float = 16f
) : RecyclerView.ItemDecoration() {
    private val density = context.resources.displayMetrics.density
    private val insetStartPx = (insetStartDp * density).toInt()
    private val insetEndPx = (insetEndDp * density).toInt()
    private val dividerHeightPx = (1f * density).coerceAtLeast(1f)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.glacial_divider)
        style = Paint.Style.FILL
    }

    override fun onDrawOver(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val layoutManager = parent.layoutManager
        if (layoutManager is GridLayoutManager && layoutManager.spanCount > 1) {
            return
        }
        val adapter = parent.adapter ?: return
        val itemCount = adapter.itemCount
        if (itemCount <= 1) {
            return
        }
        val isRtl = parent.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val left = parent.paddingLeft + if (isRtl) insetEndPx else insetStartPx
        val right = parent.width - parent.paddingRight - if (isRtl) insetStartPx else insetEndPx
        if (right <= left) {
            return
        }
        val childCount = parent.childCount
        for (i in 0 until childCount) {
            val child = parent.getChildAt(i)
            val adapterPos = parent.getChildAdapterPosition(child)
            if (adapterPos == RecyclerView.NO_POSITION || adapterPos >= itemCount - 1) {
                continue
            }
            val bottom = child.bottom + child.translationY
            canvas.drawRect(
                left.toFloat(),
                bottom - dividerHeightPx,
                right.toFloat(),
                bottom,
                paint
            )
        }
    }
}
