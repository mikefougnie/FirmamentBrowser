package com.firmament.browser

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Short in-app message, shown above the navigation bar and keyboard. Replaces Android
 * toasts, which some phones place under the gesture bar in edge-to-edge apps.
 */
fun Activity.notice(msg: String, long: Boolean = false) = runOnUiThread {
    val content = findViewById<ViewGroup>(android.R.id.content) ?: return@runOnUiThread
    val d = resources.displayMetrics.density
    val tv = TextView(this).apply {
        text = msg; setTextColor(Color.WHITE); textSize = 14f
        setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
        background = GradientDrawable().apply { setColor(0xF0303134.toInt()); cornerRadius = 12 * d }
        elevation = 12 * d
        maxLines = 6
    }
    val insets = ViewCompat.getRootWindowInsets(window.decorView)
        ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
    val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
        bottomMargin = (insets?.bottom ?: 0) + (24 * d).toInt()
        leftMargin = (16 * d).toInt(); rightMargin = (16 * d).toInt()
    }
    content.addView(tv, lp)
    tv.alpha = 0f
    tv.animate().alpha(1f).setDuration(150).start()
    tv.postDelayed({ tv.animate().alpha(0f).setDuration(200).withEndAction { content.removeView(tv) }.start() },
        if (long) 4000L else 2200L)
}

/** Keep content out from under the status bar, nav bar, cutout and keyboard (edge-to-edge on Android 15+). */
fun applySystemInsets(v: android.view.View) {
    ViewCompat.setOnApplyWindowInsetsListener(v) { view, insets ->
        val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
        view.setPadding(b.left, b.top, b.right, b.bottom)
        WindowInsetsCompat.CONSUMED
    }
    ViewCompat.requestApplyInsets(v)
}
