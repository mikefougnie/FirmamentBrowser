package com.firmament.browser

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView

/** A scrolling menu's chevrons: up at the top while there is more above, down at the bottom while there is more below. */
object ScrollCue {
    fun wrap(a: Activity, scroll: ScrollView, color: Int): FrameLayout {
        val d = a.resources.displayMetrics.density
        val fa = Fa.font(a)
        fun cue(glyph: String, gravity: Int) = TextView(a).apply {
            text = glyph; typeface = fa; textSize = 13f; setTextColor(color); this.gravity = Gravity.CENTER
            setPadding((14 * d).toInt(), (1 * d).toInt(), (14 * d).toInt(), (1 * d).toInt())
            visibility = View.GONE; isClickable = false; isFocusable = false
            contentDescription = if (glyph == "") "More above" else "More below"
        }
        val up = cue("", Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        val down = cue("", Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        // Show a chevron only when the list can move that way, and only while the list is showing.
        fun update() {
            val live = scroll.visibility == View.VISIBLE && scroll.height > 0
            up.visibility = if (live && scroll.canScrollVertically(-1)) View.VISIBLE else View.GONE
            down.visibility = if (live && scroll.canScrollVertically(1)) View.VISIBLE else View.GONE
        }
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> update() }
        return object : FrameLayout(a) {
            // Re-checked whenever the menu is laid out: its size, its rows and its visibility can all change.
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); update() }
        }.apply {
            addView(scroll, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(up, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            addView(down, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        }
    }
}
