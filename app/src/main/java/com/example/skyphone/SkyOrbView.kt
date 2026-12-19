package com.example.skyphone

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Animated blue-glass floating orb with a soft moving mist and voice-reactive pulse. */
class SkyOrbView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var phase = 0f
    private var listening = false
    private var running = false
    private var voiceLevel = 0f

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2800L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    fun setState(isRunning: Boolean, isListening: Boolean) {
        running = isRunning
        listening = isListening
        invalidate()
    }

    fun setVoiceLevel(level: Float) {
        voiceLevel = level.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val unit = min(width, height) / 58f
        val angle = phase * (2f * PI.toFloat())
        val idleBreath = sin(angle).toFloat() * 0.025f
        val voicePulse = if (listening) voiceLevel * 0.12f else 0f

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(unit * (1f + idleBreath + voicePulse), unit * (1f + idleBreath + voicePulse))

        // Diffuse, drifting blue mist.
        drawGlow(canvas, -5f + sin(angle).toFloat() * 4f, -5f + cos(angle).toFloat() * 3f, 29f,
            0x996AB8FF.toInt(), 0x33619EFF, 0x00619EFF)
        drawGlow(canvas, 8f + cos(angle * 0.8f).toFloat() * 4f, 7f + sin(angle * 0.8f).toFloat() * 3f, 26f,
            0x8863A0FF.toInt(), 0x225B83F6, 0x005B83F6)
        drawGlow(canvas, -2f, 1f, 23f, 0x7755D7FF.toInt(), 0x224A8DFF, 0x004A8DFF)

        // Glass-like blue core.
        paint.shader = RadialGradient(
            -5f, -7f, 28f,
            intArrayOf(0xFF83C5FF.toInt(), 0xFF347CF4.toInt(), 0xFF1745B7.toInt()),
            floatArrayOf(0f, 0.56f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(0f, 0f, 20f, paint)
        paint.shader = null

        // Thin luminous rim.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.1f
        paint.color = 0x99D9EEFF.toInt()
        canvas.drawCircle(0f, 0f, 19.4f, paint)
        paint.style = Paint.Style.FILL

        if (running) {
            paint.color = Color.WHITE
            canvas.drawRoundRect(RectF(-5f, -6f, 5f, 6f), 1.8f, 1.8f, paint)
        } else if (listening) {
            paint.color = Color.WHITE
            val bars = floatArrayOf(3f, 8f + voiceLevel * 8f, 13f + voiceLevel * 12f, 8f + voiceLevel * 8f, 3f)
            for (i in bars.indices) {
                val x = (i - 2) * 5f
                canvas.drawRoundRect(RectF(x - 1.25f, -bars[i] / 2f, x + 1.25f, bars[i] / 2f), 1.3f, 1.3f, paint)
            }
        } else {
            paint.color = Color.WHITE
            paint.textSize = 23f
            paint.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText("S", 0f, 8f, paint)
        }
        canvas.restore()
    }

    private fun drawGlow(canvas: Canvas, x: Float, y: Float, radius: Float, inner: Int, middle: Int, outer: Int) {
        paint.shader = RadialGradient(
            x, y, radius,
            intArrayOf(inner, middle, outer),
            floatArrayOf(0f, 0.58f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x, y, radius, paint)
        paint.shader = null
    }
}
