package com.firmament.browser

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.SeekBar
import android.widget.TextView

/**
 * A tab's speaker button: a bar that comes down from the tab strip, across the screen. Transport
 * controls for the tab's media (restart, back 10 s, play/pause, forward 10 s, next, download with
 * the Media Grabber, pop out) and a volume slider with mute underneath.
 */
object VolumePopup {
    private var pop: PopupWindow? = null

    fun show(a: Activity, anchor: View, tab: BrowserTab, changed: () -> Unit) {
        pop?.dismiss()
        val pal = Breeze.pal(a); val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val fa = Fa.font(a)
        fun playing() = Playback.isPlaying(tab.id)
        val m = a as? MainActivity

        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(8))
            background = GradientDrawable().apply {
                setColor(pal.view); setStroke(dp(1), pal.border)
                val r = dp(12).toFloat(); cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r)
            }
            elevation = dp(8).toFloat()
        }

        // ---- transport row ----
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        lateinit var playIcon: TextView
        fun refreshPlay() { playIcon.text = if (playing()) "" else ""; playIcon.contentDescription = if (playing()) "Pause" else "Play" }
        fun later(f: () -> Unit) { playIcon.postDelayed({ f() }, 250) }
        fun cell(glyph: String, label: String, onTap: () -> Unit): TextView {
            val icon = TextView(a).apply { text = glyph; typeface = fa; textSize = 16f; gravity = Gravity.CENTER; setTextColor(pal.text) }
            val col = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(4))
                // A raised key, like the buttons on an old cassette deck.
                background = GradientDrawable().apply { setColor(pal.view); setStroke(dp(1), pal.border); cornerRadius = dp(6).toFloat() }
                foreground = TypedValue().let { tv -> a.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true); a.getDrawable(tv.resourceId) }
                contentDescription = label
                setOnClickListener { onTap() }
                addView(icon)
                addView(TextView(a).apply { text = label; textSize = 10f; setTextColor(pal.muted); maxLines = 1; gravity = Gravity.CENTER })
            }
            row.addView(col, LinearLayout.LayoutParams(0, dp(58), 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
            return icon
        }
        fun js(code: String) = tab.evaluate(code) {}
        cell("", "Restart") { js("window.__fmMediaRestart&&__fmMediaRestart()") }
        cell("", "Back 10 s") { js("window.__fmMediaSkip&&__fmMediaSkip(-10)") }
        playIcon = cell("", "Play") {
            Playback.gecko[tab.id]?.let { ms -> if (playing()) ms.pause() else ms.play() }
                ?: js("window.__fmMediaToggle&&__fmMediaToggle('toggle')")
            later { refreshPlay() }
        }
        cell("", "Forward 10 s") { js("window.__fmMediaSkip&&__fmMediaSkip(10)") }
        cell("", "Next") { js("window.__fmMediaNext&&__fmMediaNext()"); later { refreshPlay() } }
        cell("", "Download") { a.startActivity(Intent(a, MediaGrabberActivity::class.java).putExtra("url", tab.url)) }
        cell("", "Pop out") { pop?.dismiss(); if (m != null) { if (m.tab() !== tab) m.switchTo(m.tabs.indexOf(tab)); m.popOutVideo() } }
        box.addView(row)

        // ---- volume row ----
        val volRow = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(2), dp(4), 0) }
        val muteIcon = TextView(a).apply { typeface = fa; textSize = 15f; setTextColor(pal.text); setPadding(dp(8), dp(6), dp(8), dp(6)); contentDescription = "Mute" }
        val pct = TextView(a).apply { textSize = 12f; setTextColor(pal.muted); minWidth = dp(46); gravity = Gravity.END }
        fun refreshVol() {
            muteIcon.text = if (tab.muted || tab.volume == 0f) "" else ""
            muteIcon.setTextColor(if (tab.muted) pal.accent else pal.text)
            pct.text = if (tab.muted) "Muted" else "${(tab.volume * 100).toInt()}%"
        }
        val seek = SeekBar(a).apply {
            max = 100; progress = (tab.volume * 100).toInt().coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    tab.volume = Math.round(p / 5f) / 20f
                    if (tab.muted && p > 0) tab.muted = false
                    tab.applyVolume(); refreshVol(); changed()
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        muteIcon.setOnClickListener { tab.muted = !tab.muted; tab.applyVolume(); refreshVol(); changed() }
        volRow.addView(muteIcon)
        volRow.addView(seek, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        volRow.addView(pct)
        box.addView(volRow)

        refreshPlay(); refreshVol()
        // Drop down from the tab strip, across the whole screen.
        val loc = IntArray(2); anchor.getLocationInWindow(loc)
        pop = PopupWindow(box, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true; elevation = dp(8).toFloat()
            setBackgroundDrawable(ColorDrawable(0))
            showAtLocation(anchor, Gravity.TOP or Gravity.START, 0, loc[1] + anchor.height)
        }
    }
}
