package com.firmament.browser

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Developer keyboard: the keys phones don't have (Esc, Tab, Ctrl, Alt, Shift, Win/⌘, arrows,
 * Home/End, Page Up/Down, Insert/Delete, F1–F12) plus the symbols code needs, in two rows above
 * the phone's keyboard. Ctrl, Alt, Shift and Win stick for the next key (tap again or long-press
 * to lock); while Ctrl or Alt is on, the lower row shows letters so you can type Ctrl+C and so on.
 */
class DevKeys(private val a: Activity, private val target: () -> View?) {
    companion object {
        fun enabled(a: Activity) = a.getSharedPreferences("prefs", Activity.MODE_PRIVATE).getBoolean("devKeys", false)
        fun setEnabled(a: Activity, on: Boolean) = a.getSharedPreferences("prefs", Activity.MODE_PRIVATE).edit().putBoolean("devKeys", on).apply()
    }

    private val pal = Breeze.pal(a)
    private val d = a.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private enum class Mod(val label: String, val meta: Int, val code: Int) {
        CTRL("Ctrl", KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON, KeyEvent.KEYCODE_CTRL_LEFT),
        ALT("Alt", KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON, KeyEvent.KEYCODE_ALT_LEFT),
        SHIFT("Shift", KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON, KeyEvent.KEYCODE_SHIFT_LEFT),
        META("Win", KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON, KeyEvent.KEYCODE_META_LEFT)
    }
    private val on = HashSet<Mod>(); private val locked = HashSet<Mod>()
    private var fn = false
    private val modViews = HashMap<Mod, TextView>()
    private lateinit var fnView: TextView

    val view: LinearLayout = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.alt)
        setPadding(0, dp(2), 0, dp(2))
    }
    private val row1 = LinearLayout(a)
    private val row2 = LinearLayout(a)

    init {
        view.addView(scroll(row1)); view.addView(scroll(row2))
        key("Esc") { press(KeyEvent.KEYCODE_ESCAPE) }
        key("Tab") { press(KeyEvent.KEYCODE_TAB) }
        Mod.values().forEach { m -> modViews[m] = key(m.label, long = { toggleLock(m) }) { toggleMod(m) } }
        fnView = key("Fn") { fn = !fn; refresh() }
        key("Home") { press(KeyEvent.KEYCODE_MOVE_HOME) }
        key("↑", wide = true) { press(KeyEvent.KEYCODE_DPAD_UP) }
        key("End") { press(KeyEvent.KEYCODE_MOVE_END) }
        key("PgUp") { press(KeyEvent.KEYCODE_PAGE_UP) }
        key("Del") { press(KeyEvent.KEYCODE_FORWARD_DEL) }
        key("Ins") { press(KeyEvent.KEYCODE_INSERT) }
        refresh()
    }

    private fun scroll(r: LinearLayout) = HorizontalScrollView(a).apply {
        isHorizontalScrollBarEnabled = false; isFillViewport = true
        r.orientation = LinearLayout.HORIZONTAL; addView(r)
    }

    private fun key(label: String, row: LinearLayout = row1, wide: Boolean = false, long: (() -> Unit)? = null, tap: () -> Unit): TextView {
        val t = TextView(a).apply {
            text = label; textSize = 13f; gravity = Gravity.CENTER; setTextColor(pal.text); typeface = Typeface.DEFAULT_BOLD
            minWidth = dp(if (wide) 48 else 40); setPadding(dp(9), 0, dp(9), 0)
            background = GradientDrawable().apply { setColor(pal.view); cornerRadius = dp(6).toFloat(); setStroke(dp(1), pal.border) }
            isFocusable = false   // never take the keyboard focus from the page
            setOnClickListener { tap() }
            if (long != null) setOnLongClickListener { long(); true }
            else setOnLongClickListener { // hold to repeat (arrows, delete…)
                val h = android.os.Handler(android.os.Looper.getMainLooper())
                val rep = object : Runnable { override fun run() { if (isPressed) { tap(); h.postDelayed(this, 60) } } }
                h.post(rep); true
            }
        }
        row.addView(t, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
        return t
    }

    private fun toggleMod(m: Mod) { if (m in locked) { locked -= m; on -= m } else if (m in on) on -= m else on += m; refresh() }
    private fun toggleLock(m: Mod) { if (m in locked) { locked -= m; on -= m } else { locked += m; on += m }; refresh() }

    /** Paint the modifier keys and fill the lower row for the current mode. */
    private fun refresh() {
        modViews.forEach { (m, v) ->
            val active = m in on
            (v.background as GradientDrawable).setColor(if (active) pal.accent else pal.view)
            v.setTextColor(if (active) pal.accentText else pal.text)
            v.text = if (m in locked) m.label + " 🔒" else m.label
        }
        (fnView.background as GradientDrawable).setColor(if (fn) pal.accent else pal.view); fnView.setTextColor(if (fn) pal.accentText else pal.text)
        row2.removeAllViews()
        when {
            fn -> (1..12).forEach { n -> key("F$n", row2) { press(KeyEvent.KEYCODE_F1 + n - 1) } }
            Mod.CTRL in on || Mod.ALT in on || Mod.META in on -> {
                ('A'..'Z').forEach { c -> key(c.toString(), row2) { press(KeyEvent.KEYCODE_A + (c - 'A')) } }
                ('0'..'9').forEach { c -> key(c.toString(), row2) { press(KeyEvent.KEYCODE_0 + (c - '0')) } }
                listOf("/" to KeyEvent.KEYCODE_SLASH, "[" to KeyEvent.KEYCODE_LEFT_BRACKET, "]" to KeyEvent.KEYCODE_RIGHT_BRACKET,
                    "-" to KeyEvent.KEYCODE_MINUS, "=" to KeyEvent.KEYCODE_EQUALS, "Enter" to KeyEvent.KEYCODE_ENTER, "Space" to KeyEvent.KEYCODE_SPACE)
                    .forEach { (l, k) -> key(l, row2) { press(k) } }
            }
            else -> {
                key("←", row2, wide = true) { press(KeyEvent.KEYCODE_DPAD_LEFT) }
                key("↓", row2, wide = true) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
                key("→", row2, wide = true) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
                key("PgDn", row2) { press(KeyEvent.KEYCODE_PAGE_DOWN) }
                "{ } [ ] ( ) < > / \\ | ; : ' \" ` ~ = + - * _ & $ # @ ! ? %".split(' ').forEach { c -> key(c, row2) { type(c) } }
            }
        }
    }

    private fun meta() = on.fold(0) { acc, m -> acc or m.meta }

    private fun dest(): View? = target()

    /** Through the activity first, so its shortcuts (F11, F12, Ctrl+T…) work; then the page. */
    private fun send(v: View, e: KeyEvent) { if (!a.dispatchKeyEvent(e) && a.currentFocus == null) v.dispatchKeyEvent(e) }

    /** Press and release one key with the modifiers that are on. */
    private fun press(code: Int) {
        val v = dest() ?: return
        val m = meta(); val t = SystemClock.uptimeMillis()
        // Modifier key downs first, so pages that track keydown of Ctrl/Alt see them too.
        val mods = on.toList()
        mods.forEach { send(v, KeyEvent(t, t, KeyEvent.ACTION_DOWN, it.code, 0, m)) }
        send(v, KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, m))
        send(v, KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0, m))
        mods.reversed().forEach { send(v, KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, it.code, 0, 0)) }
        release()
    }

    /** Type a character (symbols), as the keys a hardware keyboard would send for it. */
    private fun type(s: String) {
        val v = dest() ?: return
        val evs = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(s.toCharArray())
        if (evs != null) evs.forEach { send(v, it) }
        release()
    }

    /** One-shot modifiers turn off after a key; locked ones stay. */
    private fun release() { if (on.any { it !in locked }) { on.retainAll(locked); refresh() } }
}
