package com.apex.androidisland

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Silky-smooth custom Canvas step slider (Fix #1):
 * - Uses a persistent frame loop that is NEVER cancelled mid-drag
 * - Critically-damped 1:1 tracking for wide ranges + crisp spring settle on release
 * - Press halo anchored directly to the bar handle (never detached)
 */
class StepSliderView(
    context: Context,
    private val label: String,
    private val minVal: Int,
    private val maxVal: Int,
    private val stepVal: Int,
    private val defaultVal: Int,
    initialVal: Int,
    private val unit: String? = null,
    private val labels: Array<String>? = null,
    private val onValueChanged: (Int) -> Unit
) : View(context) {

    private val density = resources.displayMetrics.density
    private val barH = 44f * density
    private val zoneH = 0.70f * barH
    private val padBottom = 10f * density
    private val stepCount = (maxVal - minVal) / stepVal
    private val continuousDrag = stepCount > 8

    var value: Int = initialVal
        private set

    private var pos: Float = tOf(initialVal)
    private var vel: Float = 0f
    private var targetPos: Float = pos
    private var thumbAlpha: Float = 0f
    private var thumbTarget: Float = 0f
    private var labelAlpha: Float = 1f
    private var isDragging: Boolean = false
    private var animRunning: Boolean = false
    private var lastFrameNs: Long = 0L

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EDEDED") }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1A1A1A") }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.024f * barH
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 0.28f * barH
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val rect = RectF()

    private val frameRunnable = object : Runnable {
        override fun run() {
            val now = System.nanoTime()
            val dt = ((now - lastFrameNs) / 1_000_000_000f).coerceIn(0.001f, 0.032f)
            lastFrameNs = now

            if (isDragging && continuousDrag) {
                val alpha = 1f - exp(-38f * dt)
                val prev = pos
                pos += (targetPos - pos) * alpha
                vel = (pos - prev) / dt
            } else {
                val k = 560f
                val c = 2f * 0.80f * sqrt(k)
                val substeps = max(1, ceil(dt / 0.004f).toInt())
                val h = dt / substeps
                for (i in 0 until substeps) {
                    vel += (-k * (pos - targetPos) - c * vel) * h
                    pos += vel * h
                }
            }

            thumbAlpha += (thumbTarget - thumbAlpha) * min(1f, dt * 16f)
            labelAlpha += (1f - labelAlpha) * min(1f, dt * 12f)
            invalidate()

            val settled = !isDragging
                && abs(pos - targetPos) < 0.0005f
                && abs(vel) < 0.006f
                && abs(thumbTarget - thumbAlpha) < 0.01f
                && labelAlpha > 0.995f

            if (!settled) {
                postOnAnimation(this)
            } else {
                pos = targetPos
                vel = 0f
                thumbAlpha = thumbTarget
                labelAlpha = 1f
                animRunning = false
                invalidate()
            }
        }
    }

    private fun ensureLoop() {
        if (animRunning) return
        animRunning = true
        lastFrameNs = System.nanoTime()
        postOnAnimation(frameRunnable)
    }

    private fun tOf(v: Int): Float = (v - minVal).toFloat() / (maxVal - minVal).toFloat()

    private fun xOf(t: Float): Float = 0.73f * barH + t * (width - 1.04f * barH)

    private fun valueText(): String {
        val lbls = labels
        return if (lbls != null) {
            lbls[((value - minVal) / stepVal).coerceIn(0, lbls.lastIndex)]
        } else {
            "$value ${unit.orEmpty()}".trim()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (zoneH + barH + padBottom).roundToInt()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        if (w <= 0f) return

        textPaint.color = Color.argb((labelAlpha * 255).roundToInt().coerceIn(0, 255), 17, 17, 17)
        canvas.drawText("$label · ${valueText()}", w / 2f, zoneH * 0.62f, textPaint)

        canvas.save()
        canvas.translate(0f, zoneH)

        rect.set(0f, 0f, w, barH)
        canvas.drawRoundRect(rect, barH / 2f, barH / 2f, trackPaint)

        val clamped = pos.coerceIn(0f, 1f)
        val bx = xOf(clamped)
        val ins = 0.05f * barH
        val end = bx + 0.26f * barH
        rect.set(ins, ins, max(end, barH) - ins, barH - ins)
        canvas.drawRoundRect(rect, barH / 2f, barH / 2f, fillPaint)

        if (stepCount <= 8) {
            val defIdx = (defaultVal - minVal) / stepVal
            for (i in 0..stepCount) {
                if (i == defIdx) continue
                val x = xOf(i.toFloat() / stepCount)
                if (abs(x - bx) < 0.2f * barH) continue
                dotPaint.color = if (x < end) Color.argb(115, 255, 255, 255) else Color.parseColor("#8C8C8C")
                canvas.drawCircle(x, barH / 2f, 0.037f * barH, dotPaint)
            }
        }

        val defX = xOf(tOf(defaultVal))
        if (abs(defX - bx) >= 0.2f * barH) {
            ringPaint.color = if (defX < end) Color.parseColor("#DADADA") else Color.parseColor("#8C8C8C")
            canvas.drawCircle(defX, barH / 2f, 0.07f * barH, ringPaint)
        }

        if (thumbAlpha > 0.01f) {
            haloPaint.color = Color.argb((0.16f * thumbAlpha * 255).roundToInt(), 255, 255, 255)
            canvas.drawCircle(bx, barH / 2f, 0.28f * barH, haloPaint)
        }

        rect.set(
            bx - 0.028f * barH,
            barH / 2f - 0.21f * barH,
            bx + 0.028f * barH,
            barH / 2f + 0.21f * barH
        )
        canvas.drawRoundRect(rect, 0.03f * barH, 0.03f * barH, handlePaint)

        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isDragging = true
                thumbTarget = 1f
                handlePointer(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging) handlePointer(event.x)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                isDragging = false
                thumbTarget = 0f
                targetPos = tOf(value)
                ensureLoop()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handlePointer(x: Float) {
        val span = (width - 1.04f * barH).coerceAtLeast(1f)
        val t = ((x - 0.73f * barH) / span).coerceIn(0f, 1f)
        val newVal = minVal + (t * stepCount).roundToInt() * stepVal
        targetPos = if (continuousDrag && isDragging) t else tOf(newVal)
        if (newVal != value) {
            value = newVal
            labelAlpha = 0.55f
            onValueChanged(newVal)
        }
        ensureLoop()
    }
}
