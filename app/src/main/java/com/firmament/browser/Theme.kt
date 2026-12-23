package com.firmament.browser

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import org.json.JSONObject

/** App settings: theme, home page, search engine. */
object Settings {
    private fun p(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    // ---- theme: "system" (default) | "dark" | "light"
    fun theme(c: Context) = p(c).getString("theme", "system") ?: "system"
    fun setTheme(c: Context, v: String) { p(c).edit().putString("theme", v).apply(); Breeze.applyNightMode(c) }

    // ---- custom theme: one colour per role, saved as "#rrggbb" (until edited, each is Breeze Dark's)
    val CUSTOM_ROLES = linkedMapOf(
        "tabBar" to "Tab bar", "navBar" to "Nav bar",
        "window" to "Background", "view" to "Fields and editor", "alt" to "Panels", "button" to "Buttons",
        "border" to "Lines and borders", "text" to "Text", "muted" to "Secondary text", "accent" to "Accent",
        "accentText" to "Text on accent", "positive" to "Positive", "neutral" to "Neutral", "negative" to "Negative",
        "selected" to "Selected",
    )
    fun customColor(c: Context, role: String): Int =
        p(c).getString("custom_$role", null)?.let { runCatching { Color.parseColor(it) }.getOrNull() }
            ?: Breeze.roleColor(Breeze.DARK, role)
    fun setCustomColor(c: Context, role: String, hex: String) = p(c).edit().putString("custom_$role", hex).apply()
    fun resetCustom(c: Context) { val e = p(c).edit(); CUSTOM_ROLES.keys.forEach { e.remove("custom_$it") }; e.apply() }
    /** The palette as JSON for the web pages: {"window":"#rrggbb", ...}. */
    fun customJson(c: Context): String = JSONObject().apply { CUSTOM_ROLES.keys.forEach { put(it, Breeze.hex(Breeze.roleColor(Breeze.pal(c), it))) } }.toString()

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
        val tabBar: Int = alt, val navBar: Int = window,   // default to the panel and background colours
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

    /** Qeholia skins: leather (dark) and parchment (light), in the site's copper and brown. */
    val QEHOLIA_DARK = Pal(
        window = Color.parseColor("#1a1411"), view = Color.parseColor("#241b15"), alt = Color.parseColor("#2e231b"),
        button = Color.parseColor("#33281f"), border = Color.parseColor("#5a4632"),
        text = Color.parseColor("#efe3c9"), muted = Color.parseColor("#b09c7e"),
        accent = Color.parseColor("#c47536"), accentText = Color.parseColor("#1a1411"),
        positive = Color.parseColor("#7fa35a"), neutral = Color.parseColor("#d59b4a"), negative = Color.parseColor("#c4574a"),
        selected = Color.parseColor("#5a3a20"),
    )
    val QEHOLIA_LIGHT = Pal(
        window = Color.parseColor("#e9dcc0"), view = Color.parseColor("#f6eedc"), alt = Color.parseColor("#dccba6"),
        button = Color.parseColor("#f1e6cc"), border = Color.parseColor("#b08f62"),
        text = Color.parseColor("#3a2a1a"), muted = Color.parseColor("#7a6248"),
        accent = Color.parseColor("#a86126"), accentText = Color.parseColor("#faf3e0"),
        positive = Color.parseColor("#56743a"), neutral = Color.parseColor("#b7762a"), negative = Color.parseColor("#a4402f"),
        selected = Color.parseColor("#e6c996"),
    )

    /** CRT: black glass with phosphor green, as set by the user's own Custom colours. */
    val CRT = Pal(
        window = Color.parseColor("#000000"), view = Color.parseColor("#000000"), alt = Color.parseColor("#000000"),
        button = Color.parseColor("#000000"), border = Color.parseColor("#00ff00"),
        text = Color.parseColor("#00ff00"), muted = Color.parseColor("#006600"),
        accent = Color.parseColor("#006600"), accentText = Color.parseColor("#66ff66"),
        positive = Color.parseColor("#27ae60"), neutral = Color.parseColor("#f67400"), negative = Color.parseColor("#da4453"),
        selected = Color.parseColor("#00ff00"),
    )

    fun roleColor(p: Pal, role: String): Int = when (role) {
        "window" -> p.window; "view" -> p.view; "alt" -> p.alt; "button" -> p.button; "border" -> p.border
        "text" -> p.text; "muted" -> p.muted; "accent" -> p.accent; "accentText" -> p.accentText
        "positive" -> p.positive; "neutral" -> p.neutral; "negative" -> p.negative
        "tabBar" -> p.tabBar; "navBar" -> p.navBar; else -> p.selected
    }

    /** The user's Custom theme, built from the saved colour for each role. */
    fun custom(c: Context): Pal {
        fun k(role: String) = Settings.customColor(c, role)
        return Pal(
            window = k("window"), view = k("view"), alt = k("alt"), button = k("button"), border = k("border"),
            text = k("text"), muted = k("muted"), accent = k("accent"), accentText = k("accentText"),
            positive = k("positive"), neutral = k("neutral"), negative = k("negative"), selected = k("selected"),
            tabBar = k("tabBar"), navBar = k("navBar"),
        )
    }
    private fun customIsDark(c: Context) = ColorUtils.calculateLuminance(custom(c).window) < 0.5

    fun isDark(c: Context): Boolean = when (Settings.theme(c)) {
        "dark", "qeholia-dark" -> true
        "light", "qeholia-light" -> false
        "custom" -> customIsDark(c)
        "crt" -> true
        else -> (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }
    fun pal(c: Context): Pal = when (Settings.theme(c)) {
        "qeholia-dark" -> QEHOLIA_DARK
        "qeholia-light" -> QEHOLIA_LIGHT
        "custom" -> custom(c)
        "crt" -> CRT
        else -> if (isDark(c)) DARK else LIGHT
    }

    /** Make AppCompat dialogs and resources follow the chosen theme. */
    fun applyNightMode(c: Context) = AppCompatDelegate.setDefaultNightMode(when (Settings.theme(c)) {
        "dark", "qeholia-dark" -> AppCompatDelegate.MODE_NIGHT_YES
        "light", "qeholia-light" -> AppCompatDelegate.MODE_NIGHT_NO
        "custom" -> if (customIsDark(c)) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        "crt" -> AppCompatDelegate.MODE_NIGHT_YES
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
