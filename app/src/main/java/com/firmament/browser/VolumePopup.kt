package com.firmament.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

/** A tab's speaker button: a vertical volume slider with a mute button, dropping down from it. */
object VolumePopup {
    /** Vertical slider: 0 at the bottom, 1 at the top. */
    @SuppressLint("ViewConstructor")
    class Slider(c: Context, var value: Float, private val track: Int, private val fill: Int, private val thumb: Int, val onChange: (Float) -> Unit) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val d = c.resources.displayMetrics.density
        override fun onDraw(cv: Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val pad = 14 * d; val tw = 6 * d
            val top = pad; val bottom = h - pad; val y = bottom - (bottom - top) * value
            p.color = track; cv.drawRoundRect(RectF(w / 2 - tw / 2, top, w / 2 + tw / 2, bottom), tw, tw, p)
            p.color = fill; cv.drawRoundRect(RectF(w / 2 - tw / 2, y, w / 2 + tw / 2, bottom), tw, tw, p)
            p.color = thumb; cv.drawCircle(w / 2, y, 10 * d, p)
        }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            parent?.requestDisallowInterceptTouchEvent(true)
            val pad = 14 * d
            value = (1f - (e.y - pad) / (height - 2 * pad)).coerceIn(0f, 1f)
            invalidate(); onChange(value)
            return true
        }
    }

    private var pop: PopupWindow? = null
    fun show(a: Activity, anchor: View, tab: BrowserTab, changed: () -> Unit) {
        val pal = Breeze.pal(a); val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val pct = TextView(a).apply { textSize = 12f; setTextColor(pal.muted); gravity = Gravity.CENTER }
        val mute = TextView(a).apply { typeface = Fa.font(a); textSize = 16f; gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(8)) }
        fun refresh() {
            pct.text = if (tab.muted) "Muted" else "${(tab.volume * 100).toInt()}%"
            mute.text = if (tab.muted || tab.volume == 0f) "" else if (tab.volume < 0.5f) "" else ""
            mute.setTextColor(if (tab.muted) pal.accent else pal.text)
        }
        val slider = Slider(a, tab.volume, pal.border, pal.accent, pal.accent) { v ->
            tab.volume = (Math.round(v * 20) / 20f); if (tab.muted && v > 0f) tab.muted = false
            tab.applyVolume(); refresh(); changed()
        }
        mute.setOnClickListener { tab.muted = !tab.muted; tab.applyVolume(); refresh(); changed() }
        mute.contentDescription = "Mute"
        // Media controls beside the slider: back 10 s, play/pause, forward 10 s.
        var playBtn: TextView? = null
        fun playing() = Playback.isPlaying(tab.id)
        fun refreshMedia() { playBtn?.apply { text = if (playing()) "\uf04c" else "\uf04b"; contentDescription = if (playing()) "Pause" else "Play" } }
        fun toggle() {
            Playback.gecko[tab.id]?.let { ms -> if (playing()) ms.pause() else ms.play() }
                ?: tab.evaluate("window.__fmMediaToggle&&__fmMediaToggle('toggle')") {}
            playBtn?.postDelayed({ refreshMedia() }, 250)
        }
        fun skip(sec: Int) = tab.evaluate("window.__fmMediaSkip&&__fmMediaSkip($sec)") {}
        fun ctl(glyph: String, desc: String, onTap: () -> Unit) = TextView(a).apply {
            text = glyph; typeface = Fa.font(a); textSize = 15f; gravity = Gravity.CENTER; setTextColor(pal.text)
            setPadding(0, dp(9), 0, dp(9)); contentDescription = desc
            foreground = android.util.TypedValue().let { tv -> a.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true); a.getDrawable(tv.resourceId) }
            setOnClickListener { onTap() }
        }
        val media = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(ctl("\uf04a", "Back 10 seconds") { skip(-10) }, LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(ctl("\uf04b", "Play") { toggle() }.also { playBtn = it }, LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(ctl("\uf04e", "Forward 10 seconds") { skip(10) }, LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val sliderCol = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(pct, LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(slider, LinearLayout.LayoutParams(dp(52), dp(170)))
            addView(mute, LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(6), dp(8), dp(6), dp(4))
            background = GradientDrawable().apply { setColor(pal.view); cornerRadius = dp(12).toFloat(); setStroke(dp(1), pal.border) }
            elevation = dp(8).toFloat()
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(sliderCol, LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.WRAP_CONTENT))
                addView(media, LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
            })
            addView(TextView(a).apply {
                text = "\uf2d2"; typeface = Fa.font(a); textSize = 15f; gravity = Gravity.CENTER; setTextColor(pal.text); setPadding(0, dp(6), 0, dp(8))
                contentDescription = "Pop out video"
                setOnClickListener { (a as? MainActivity)?.let { m -> pop?.dismiss(); if (m.tab() !== tab) m.switchTo(m.tabs.indexOf(tab)); m.popOutVideo() } }
            }, LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        refresh()
        refreshMedia()
        pop = PopupWindow(box, LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true; elevation = dp(8).toFloat()
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
            showAsDropDown(anchor, -(dp(52) - anchor.width) / 2 - dp(6), dp(2))
        }
    }
}
