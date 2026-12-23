package com.firmament.browser

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout

/**
 * A colour picker drawn natively: a saturation and brightness square, and a hue bar.
 * [onChange] runs as the colour moves; [setPicked] shows a colour without calling it.
 */
class ColorPicker(c: Context, initial: Int, private val onChange: (Int) -> Unit) : LinearLayout(c) {
    private var hue = 0f
    private var sat = 1f
    private var bri = 1f
    private val sv = SvView(c)
    private val hueBar = HueView(c)

    init {
        orientation = VERTICAL
        setPicked(initial)
        addView(sv, LayoutParams(-1, dp(200)).apply { bottomMargin = dp(12) })
        addView(hueBar, LayoutParams(-1, dp(28)))
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    /** The colour picked now. */
    fun color(): Int = Color.HSVToColor(floatArrayOf(hue, sat, bri))

    /** Show a colour; this does not call [onChange]. */
    fun setPicked(color: Int) {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hue = hsv[0]; sat = hsv[1]; bri = hsv[2]
        sv.invalidate(); hueBar.invalidate()
    }

    private fun changed() {
        sv.invalidate(); hueBar.invalidate()
        onChange(color())
    }

    /** Saturation (left to right) and brightness (bottom to top) for the current hue. */
    private inner class SvView(c: Context) : View(c) {
        private val paint = Paint()
        override fun onDraw(cv: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            paint.style = Paint.Style.FILL
            paint.shader = null
            paint.color = Color.HSVToColor(floatArrayOf(hue, 1f, 1f))
            cv.drawRect(0f, 0f, w, h, paint)
            paint.shader = LinearGradient(0f, 0f, w, 0f, Color.WHITE, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            cv.drawRect(0f, 0f, w, h, paint)
            paint.shader = LinearGradient(0f, 0f, 0f, h, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)
            cv.drawRect(0f, 0f, w, h, paint)
            paint.shader = null
            // The handle: a white ring with a dark edge, so it shows on any colour.
            val x = sat * w; val y = (1f - bri) * h
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(3).toFloat(); paint.color = Color.BLACK
            cv.drawCircle(x, y, dp(10).toFloat(), paint)
            paint.strokeWidth = dp(2).toFloat(); paint.color = Color.WHITE
            cv.drawCircle(x, y, dp(10).toFloat(), paint)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE) {
                sat = (e.x / width).coerceIn(0f, 1f)
                bri = (1f - e.y / height).coerceIn(0f, 1f)
                parent?.requestDisallowInterceptTouchEvent(true)
                changed()
            }
            return true
        }
    }

    /** The hue, 0 to 360, left to right. */
    private inner class HueView(c: Context) : View(c) {
        private val paint = Paint()
        private val stops = IntArray(7) { i -> Color.HSVToColor(floatArrayOf(i * 60f, 1f, 1f)) }
        override fun onDraw(cv: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            paint.style = Paint.Style.FILL
            paint.shader = LinearGradient(0f, 0f, w, 0f, stops, null, Shader.TileMode.CLAMP)
            cv.drawRect(0f, 0f, w, h, paint)
            paint.shader = null
            val x = hue / 360f * w
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(2).toFloat(); paint.color = Color.WHITE
            cv.drawRect(x - dp(4), 0f, x + dp(4), h, paint)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE) {
                hue = (e.x / width * 360f).coerceIn(0f, 359.9f)
                parent?.requestDisallowInterceptTouchEvent(true)
                changed()
            }
            return true
        }
    }
}
