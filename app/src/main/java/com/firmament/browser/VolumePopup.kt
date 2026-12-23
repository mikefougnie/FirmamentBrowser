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
 * A tab's speaker button: a bar that drops down from the tab, across the screen, and reads as part
 * of the tab. Transport controls for the tab's media (restart, back 10 s, play/pause, forward 10 s,
 * next, download with the Media Grabber, pop out) and a volume slider with mute underneath.
 */
object VolumePopup {
    private var pop: PopupWindow? = null
    /** The tab whose media box is open right now (null when none is). The tab strip reads this for its lines. */
    var openTabId: String? = null
        private set

    /**
     * A transport action on the tab's page: the playing video or audio (or the first one). It runs on the
     * page directly, so it doesn't depend on a helper script. Says so when the page has no media.
     */
    fun media(a: Activity, tab: BrowserTab, action: String, arg: Int = 0) {
        val step = when (action) {
            "restart" -> "t.currentTime=0;"
            "play" -> "var p=t.play();if(p&&p.catch)p.catch(function(){});"
            "pause" -> "t.pause();"
            "skip" -> "t.currentTime=Math.max(0,Math.min(t.duration||Infinity,t.currentTime+($arg)));"
            "toggle" -> "if(t.paused){var p=t.play();if(p&&p.catch)p.catch(function(){});}else{t.pause();}"
            "next" -> "var b=document.querySelector('.ytp-next-button');if(b){b.click();}else{document.dispatchEvent(new KeyboardEvent('keydown',{key:'N',code:'KeyN',shiftKey:true,bubbles:true}));}"
            else -> ""
        }
        val js = "(function(){var m=[].slice.call(document.querySelectorAll('video,audio'));" +
            "var on=m.filter(function(x){return !x.paused&&!x.ended;});" +
            "var t=on[0]||m.filter(function(x){return x.currentTime>0;})[0]||m[0];" +
            "if(!t)return 'none';" + step + "return 'ok';})()"
        tab.evaluate(js) { r -> if (r?.contains("none") == true) a.notice("No video or audio on this page") }
    }

    fun show(a: Activity, anchor: View, tab: BrowserTab, changed: () -> Unit) {
        pop?.dismiss()
        openTabId = tab.id
        val pal = Breeze.pal(a); val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val fa = Fa.font(a)
        fun playing() = Playback.isPlaying(tab.id)
        val m = a as? MainActivity
        // The bar takes the playing tab's own fill, so it reads as part of that tab, selected or not.
        val fill = m?.tabFill(tab) ?: pal.view

        // Part of the playing tab: the tab's own fill, with no line along its top edge, so nothing separates
        // the bar from that tab. Rounded at the bottom only.
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))   // a little space between the tab bar and the buttons
            // The playing tab's colour (the active tab's, or an inactive tab's), with a 1 dp line down both sides and
            // along the bottom. Open at the top, where it joins the tab.
            background = CtxMenu.sheet(fill, pal.border, dp(1).toFloat(), dp(12).toFloat(), true)
            // No elevation: a shadow here would show as a seam between the bar and the tab it hangs from.
        }

        // ---- transport row ----
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        lateinit var playIcon: TextView
        fun refreshPlay() { playIcon.text = if (playing()) "" else ""; playIcon.contentDescription = if (playing()) "Pause" else "Play" }
        fun later(f: () -> Unit) { playIcon.postDelayed({ f() }, 600) }
        fun cell(glyph: String, label: String, onTap: () -> Unit): TextView {
            val icon = TextView(a).apply { text = glyph; typeface = fa; textSize = 16f; gravity = Gravity.CENTER; setTextColor(pal.text) }
            val col = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(4))
                // A raised key, like the buttons on an old cassette deck.
                background = GradientDrawable().apply { setColor(fill); setStroke(dp(1), pal.border); cornerRadius = dp(6).toFloat() }
                foreground = TypedValue().let { tv -> a.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true); a.getDrawable(tv.resourceId) }
                contentDescription = label
                setOnClickListener { onTap() }
                addView(icon)
                addView(TextView(a).apply { text = label; textSize = 10f; setTextColor(pal.muted); maxLines = 1; gravity = Gravity.CENTER })
            }
            row.addView(col, LinearLayout.LayoutParams(0, dp(58), 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
            return icon
        }
        cell("", "Restart") { media(a, tab, "restart") }
        cell("", "Back 10 s") { media(a, tab, "skip", -10) }
        playIcon = cell("", "Play") {
            Playback.gecko[tab.id]?.let { ms -> if (playing()) ms.pause() else ms.play() }
                ?: media(a, tab, "toggle")
            later { refreshPlay() }
        }
        cell("", "Forward 10 s") { media(a, tab, "skip", 10) }
        cell("", "Next") { media(a, tab, "next"); later { refreshPlay() } }
        cell("", "Download") { a.startActivity(Intent(a, MediaGrabberActivity::class.java).putExtra("url", tab.url)) }
        cell("", "Pop out") { pop?.dismiss(); if (m != null) { if (m.tab() !== tab) m.switchTo(m.tabs.indexOf(tab)); m.floatVideo() } }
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
        // Start at the tab strip's bottom edge: the playing tab already runs down over the strip's line.
        var strip: View? = anchor
        while (strip != null && strip.tag != "strip") strip = strip.parent as? View
        val loc = IntArray(2); anchor.getLocationInWindow(loc)
        val top = strip?.let { s -> val sl = IntArray(2); s.getLocationInWindow(sl); sl[1] + s.height }
        pop = PopupWindow(box, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            setOnDismissListener { if (openTabId == tab.id) openTabId = null; changed() }
            setBackgroundDrawable(ColorDrawable(0))
            showAtLocation(anchor, Gravity.TOP or Gravity.START, 0, top ?: (loc[1] + anchor.height))
        }
        changed()
    }
}
