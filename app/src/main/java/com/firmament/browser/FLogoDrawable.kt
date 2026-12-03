package com.firmament.browser

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable

/**
 * The Firmament mark for the menu button: a bold slanted "F" with an orbit ring that
 * passes behind the letter at the top and in front of it at the bottom, like the app icon.
 */
class FLogoDrawable(private val letter: Int, private val ring: Int) : Drawable() {
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC); textAlign = Paint.Align.CENTER
    }
    private val orbit = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    override fun draw(c: Canvas) {
        val b = bounds; val s = minOf(b.width(), b.height()).toFloat()
        val cx = b.exactCenterX(); val cy = b.exactCenterY()
        val oval = RectF(cx - s * 0.56f, cy - s * 0.2f, cx + s * 0.56f, cy + s * 0.2f)
        orbit.strokeWidth = s * 0.07f; orbit.color = ring
        glow.strokeWidth = s * 0.17f; glow.color = (ring and 0x00ffffff) or 0x40000000
        c.save(); c.rotate(-20f, cx, cy)
        // back half of the orbit (behind the letter), a little faded
        orbit.alpha = 150; c.drawArc(oval, 180f, 180f, false, orbit)
        c.restore()
        // the F, with a soft top-to-bottom shine
        text.textSize = s * 0.86f
        text.shader = LinearGradient(0f, cy - s * 0.4f, 0f, cy + s * 0.4f, lighten(letter), ring, Shader.TileMode.CLAMP)
        val fm = text.fontMetrics
        c.drawText("F", cx + s * 0.02f, cy - (fm.ascent + fm.descent) / 2f, text)
        // front half of the orbit, glowing
        c.save(); c.rotate(-20f, cx, cy)
        c.drawArc(oval, 8f, 164f, false, glow)
        orbit.alpha = 255; c.drawArc(oval, 0f, 180f, false, orbit)
        c.restore()
    }

    private fun lighten(c: Int): Int {
        fun ch(v: Int) = (v + (255 - v) * 0.35f).toInt().coerceAtMost(255)
        return android.graphics.Color.rgb(ch(android.graphics.Color.red(c)), ch(android.graphics.Color.green(c)), ch(android.graphics.Color.blue(c)))
    }

    override fun getIntrinsicWidth() = -1
    override fun getIntrinsicHeight() = -1
    override fun setAlpha(a: Int) { text.alpha = a; orbit.alpha = a }
    override fun setColorFilter(f: ColorFilter?) { text.colorFilter = f; orbit.colorFilter = f }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
