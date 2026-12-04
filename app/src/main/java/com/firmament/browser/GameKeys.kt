package com.firmament.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Gaming keyboard: WASD and the keys PC games use most (Q E R F, Shift, Ctrl, Space, Tab, Esc,
 * 1–5, arrows, Enter, Alt, M). Keys stay down while your finger is on them, and several can be
 * held at once (run + jump + move), as on a real keyboard. Key events go straight to the page,
 * so the browser's own shortcuts (Ctrl+W…) don't get in the way.
 */
class GameKeys(private val a: Activity, private val target: () -> View?) {
    companion object {
        fun enabled(a: Activity) = a.getSharedPreferences("prefs", Activity.MODE_PRIVATE).getBoolean("gameKeys", false)
        fun setEnabled(a: Activity, on: Boolean) = a.getSharedPreferences("prefs", Activity.MODE_PRIVATE).edit().putBoolean("gameKeys", on).apply()
    }

    private val pal = Breeze.pal(a)
    private val d = a.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    /** Modifier keys held right now, so other keys carry them (Shift+W to run…). */
    private var meta = 0

    val view: LinearLayout = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; setBackgroundColor(pal.alt)
        setPadding(dp(4), dp(3), dp(4), dp(3)); isMotionEventSplittingEnabled = true
    }

    private data class K(val label: String, val code: Int, val weight: Float = 1f, val metaBit: Int = 0)
    private val B = 0   // blank spacer

    init {
        val left = listOf(
            listOf(K("Tab", KeyEvent.KEYCODE_TAB, 1.3f), K("Q", KeyEvent.KEYCODE_Q), K("W", KeyEvent.KEYCODE_W), K("E", KeyEvent.KEYCODE_E), K("R", KeyEvent.KEYCODE_R)),
            listOf(K("Shift", KeyEvent.KEYCODE_SHIFT_LEFT, 1.3f, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON), K("A", KeyEvent.KEYCODE_A), K("S", KeyEvent.KEYCODE_S), K("D", KeyEvent.KEYCODE_D), K("F", KeyEvent.KEYCODE_F)),
            listOf(K("Ctrl", KeyEvent.KEYCODE_CTRL_LEFT, 1.3f, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON), K("C", KeyEvent.KEYCODE_C), K("Space", KeyEvent.KEYCODE_SPACE, 3f)))
        val right = listOf(
            listOf(K("Esc", KeyEvent.KEYCODE_ESCAPE, 1.2f), K("1", KeyEvent.KEYCODE_1), K("2", KeyEvent.KEYCODE_2), K("3", KeyEvent.KEYCODE_3), K("4", KeyEvent.KEYCODE_4), K("5", KeyEvent.KEYCODE_5)),
            listOf(K("M", KeyEvent.KEYCODE_M), K("G", KeyEvent.KEYCODE_G), K("Enter", KeyEvent.KEYCODE_ENTER, 1.6f), K("", B, 0.6f), K("↑", KeyEvent.KEYCODE_DPAD_UP, 1.2f), K("", B, 0.6f)),
            listOf(K("Alt", KeyEvent.KEYCODE_ALT_LEFT, 1.2f, KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON), K("Z", KeyEvent.KEYCODE_Z), K("X", KeyEvent.KEYCODE_X),
                   K("←", KeyEvent.KEYCODE_DPAD_LEFT, 1.2f), K("↓", KeyEvent.KEYCODE_DPAD_DOWN, 1.2f), K("→", KeyEvent.KEYCODE_DPAD_RIGHT, 1.2f)))
        view.addView(block(left), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(10) })
        view.addView(block(right), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun block(rows: List<List<K>>) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; isMotionEventSplittingEnabled = true
        rows.forEach { r ->
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; isMotionEventSplittingEnabled = true
                r.forEach { k -> addView(if (k.code == B) View(a) else key(k), LinearLayout.LayoutParams(0, dp(44), k.weight).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }) }
            })
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun key(k: K): TextView {
        val bg = GradientDrawable().apply { setColor(pal.view); cornerRadius = dp(7).toFloat(); setStroke(dp(1), pal.border) }
        return TextView(a).apply {
            text = k.label; textSize = if (k.label.length > 2) 12f else 15f; gravity = Gravity.CENTER; setTextColor(pal.text)
            typeface = Typeface.DEFAULT_BOLD; background = bg; isFocusable = false
            var downAt = 0L
            setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downAt = SystemClock.uptimeMillis(); bg.setColor(pal.accent); setTextColor(pal.accentText)
                        if (k.metaBit != 0) meta = meta or k.metaBit
                        send(KeyEvent(downAt, downAt, KeyEvent.ACTION_DOWN, k.code, 0, meta))
                        performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        bg.setColor(pal.view); setTextColor(pal.text)
                        send(KeyEvent(downAt, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, k.code, 0, meta))
                        if (k.metaBit != 0) meta = meta and k.metaBit.inv()
                    }
                }
                true
            }
        }
    }

    private fun send(e: KeyEvent) {
        val v = target() ?: return
        if (!v.hasFocus()) { v.isFocusableInTouchMode = true; v.requestFocus() }
        v.dispatchKeyEvent(e)
    }
}
