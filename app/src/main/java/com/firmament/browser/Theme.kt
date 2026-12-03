package com.firmament.browser

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowCompat

/** App settings: theme, home page, search engine. */
object Settings {
    private fun p(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    // ---- theme: "system" (default) | "dark" | "light"
    fun theme(c: Context) = p(c).getString("theme", "system") ?: "system"
    fun setTheme(c: Context, v: String) { p(c).edit().putString("theme", v).apply(); Breeze.applyNightMode(c) }

    // ---- search engines (%s = query)
    val ENGINES = linkedMapOf(
        "Startpage" to "https://www.startpage.com/sp/search?query=%s",
        "DuckDuckGo" to "https://duckduckgo.com/?q=%s",
        "Brave Search" to "https://search.brave.com/search?q=%s",
        "Google" to "https://www.google.com/search?q=%s",
        "Bing" to "https://www.bing.com/search?q=%s",
        "Ecosia" to "https://www.ecosia.org/search?q=%s",
    )
    fun searchName(c: Context) = p(c).getString("searchName", "Startpage") ?: "Startpage"
    fun searchTemplate(c: Context) = p(c).getString("searchTemplate", null) ?: ENGINES.getValue("Startpage")
    fun setSearch(c: Context, name: String, template: String) =
        p(c).edit().putString("searchName", name).putString("searchTemplate", template).apply()
    fun searchUrl(c: Context, q: String) = searchTemplate(c).replace("%s", android.net.Uri.encode(q))

    // ---- home page
    val HOMES = linkedMapOf(
        "Speed Dial" to Dial.URL,
        "Startpage" to "https://www.startpage.com",
        "DuckDuckGo" to "https://duckduckgo.com",
        "Brave Search" to "https://search.brave.com",
        "Blank page" to "about:blank",
    )
    fun home(c: Context) = p(c).getString("home", null) ?: Dial.URL
    fun setHome(c: Context, url: String) = p(c).edit().putString("home", url).apply()
    fun homeName(c: Context) = HOMES.entries.firstOrNull { it.value == home(c) }?.key ?: home(c)

    // ---- display extras
    fun fillPhone(c: Context) = p(c).getBoolean("fillPhone", false)
    fun setFillPhone(c: Context, v: Boolean) = p(c).edit().putBoolean("fillPhone", v).apply()
}

/** KDE Breeze palettes (Breeze Dark / Breeze Light), as used by Kali's KDE desktop. */
object Breeze {
    class Pal(
        val window: Int, val view: Int, val alt: Int, val button: Int, val border: Int,
        val text: Int, val muted: Int, val accent: Int, val accentText: Int,
        val positive: Int, val neutral: Int, val negative: Int, val selected: Int,
    )

    val DARK = Pal(
        window = Color.parseColor("#232629"), view = Color.parseColor("#1b1e20"), alt = Color.parseColor("#2a2e32"),
        button = Color.parseColor("#31363b"), border = Color.parseColor("#4d5257"),
        text = Color.parseColor("#fcfcfc"), muted = Color.parseColor("#a1a9b1"),
        accent = Color.parseColor("#3daee9"), accentText = Color.parseColor("#fcfcfc"),
        positive = Color.parseColor("#27ae60"), neutral = Color.parseColor("#f67400"), negative = Color.parseColor("#da4453"),
        selected = Color.parseColor("#1e5774"),
    )
    val LIGHT = Pal(
        window = Color.parseColor("#eff0f1"), view = Color.parseColor("#fcfcfc"), alt = Color.parseColor("#e3e5e7"),
        button = Color.parseColor("#fcfcfc"), border = Color.parseColor("#bdc3c7"),
        text = Color.parseColor("#232629"), muted = Color.parseColor("#707d8a"),
        accent = Color.parseColor("#3daee9"), accentText = Color.parseColor("#fcfcfc"),
        positive = Color.parseColor("#27ae60"), neutral = Color.parseColor("#f67400"), negative = Color.parseColor("#da4453"),
        selected = Color.parseColor("#c2e3f5"),
    )

    fun isDark(c: Context): Boolean = when (Settings.theme(c)) {
        "dark" -> true
        "light" -> false
        else -> (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }
    fun pal(c: Context) = if (isDark(c)) DARK else LIGHT

    /** Make AppCompat dialogs and resources follow the chosen theme. */
    fun applyNightMode(c: Context) = AppCompatDelegate.setDefaultNightMode(when (Settings.theme(c)) {
        "dark" -> AppCompatDelegate.MODE_NIGHT_YES
        "light" -> AppCompatDelegate.MODE_NIGHT_NO
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    })

    /** Status/navigation bar icons dark or light to match. */
    fun systemBars(a: Activity) {
        val dark = isDark(a)
        a.window.decorView.setBackgroundColor(pal(a).window)
        WindowCompat.getInsetsController(a.window, a.window.decorView).apply {
            isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark
        }
    }

    fun hex(c: Int) = String.format("#%06x", c and 0xffffff)
}
