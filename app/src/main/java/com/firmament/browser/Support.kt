package com.firmament.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * "Buy me a coffee": a Menu entry any time, plus a friendly card on opening — from the
 * second launch, at most once a week, with "Don't ask again". Links come from
 * gradle.properties (SUPPORT_PAYPAL / SUPPORT_VENMO); leave both blank to hide it all.
 */
object Support {
    fun links(): List<Triple<String, String, String>> = listOfNotNull(
        BuildConfig.SUPPORT_PAYPAL.trim().removePrefix("@").takeIf { it.isNotEmpty() }
            ?.let { Triple("PayPal", "https://paypal.me/$it", "paypal.me/$it") },
        BuildConfig.SUPPORT_VENMO.trim().removePrefix("@").takeIf { it.isNotEmpty() }
            ?.let { Triple("Venmo", "https://venmo.com/u/$it", "venmo.com/u/$it") },
    )

    private fun prefs(a: Activity) = a.getSharedPreferences("support", Activity.MODE_PRIVATE)

    fun maybeAsk(a: Activity) {
        if (links().isEmpty() || a.isFinishing) return
        val p = prefs(a)
        val opens = p.getInt("opens", 0) + 1
        p.edit().putInt("opens", opens).apply()
        val week = 7L * 24 * 60 * 60 * 1000
        if (p.getBoolean("never", false) || opens < 2 || System.currentTimeMillis() - p.getLong("shownAt", 0) < week) return
        p.edit().putLong("shownAt", System.currentTimeMillis()).apply()
        show(a, fromMenu = false)
    }

    /** The card, in Breeze colours: a mug, a short thank-you, and a button per link. */
    fun show(a: Activity, fromMenu: Boolean) {
        val links = links(); if (links.isEmpty()) return
        val pal = Breeze.pal(a); val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val fa = Typeface.createFromAsset(a.assets, "fonts/fa-solid-900.ttf")
        var dialog: AlertDialog? = null
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(20), dp(22), dp(14))
            background = GradientDrawable().apply { setColor(pal.alt); setStroke(dp(1), pal.border); cornerRadius = dp(12).toFloat() }
        }
        box.addView(TextView(a).apply {               // fa-mug-hot in the accent colour
            text = ""; typeface = fa; textSize = 38f; setTextColor(pal.accent); gravity = Gravity.CENTER
        })
        box.addView(TextView(a).apply {
            text = "Buy me a coffee"; textSize = 19f; setTypeface(typeface, Typeface.BOLD); setTextColor(pal.text)
            gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(6))
        })
        box.addView(TextView(a).apply {
            text = "Firmament is free, with no ads and no tracking.\nIf it's helped you build or test a site, you can buy me a coffee. Thank you!"
            textSize = 14f; setTextColor(pal.muted); gravity = Gravity.CENTER; setLineSpacing(0f, 1.15f)
        })
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(4)) }
        links.forEachIndexed { i, (name, url, _) ->
            row.addView(TextView(a).apply {
                text = name; textSize = 15f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
                setTextColor(if (i == 0) pal.accentText else pal.text)
                background = GradientDrawable().apply {
                    setColor(if (i == 0) pal.accent else pal.button); setStroke(dp(1), if (i == 0) pal.accent else pal.border); cornerRadius = dp(8).toFloat()
                }
                setPadding(dp(14), dp(10), dp(14), dp(10))
                setOnClickListener { dialog?.dismiss(); runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(10) })
        }
        box.addView(row)
        box.addView(TextView(a).apply {
            text = links.joinToString("  ·  ") { it.third }; textSize = 11f; setTextColor(pal.muted); gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(4))
        })
        val foot = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; setPadding(0, dp(8), 0, 0) }
        fun link(label: String, act: () -> Unit) = TextView(a).apply {
            text = label; textSize = 14f; setTextColor(pal.accent); setPadding(dp(12), dp(8), dp(4), dp(8))
            setOnClickListener { act(); dialog?.dismiss() }
        }
        if (!fromMenu) foot.addView(link("Don't ask again") { prefs(a).edit().putBoolean("never", true).apply() })
        foot.addView(link(if (fromMenu) "Close" else "Not now") {})
        box.addView(foot)
        dialog = AlertDialog.Builder(a).setView(box).create().apply {
            window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            show()
        }
    }
}
