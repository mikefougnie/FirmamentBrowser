package com.firmament.browser

import android.content.Context
import android.content.Intent
import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject

/**
 * Speed Dial: the new-tab page. Your own tiles, Firmament's features, and recent sites.
 * It's a page from the app's assets shown in a Blink tab; [Bridge] is only answered while that
 * tab is actually on the Speed Dial (sites can't call it).
 */
object Dial {
    const val URL = "https://appassets.androidplatform.net/assets/speeddial/index.html"
    fun isDial(u: String?) = u != null && u.startsWith("https://appassets.androidplatform.net/assets/speeddial/")

    private fun prefs(c: Context) = c.getSharedPreferences("dial", Context.MODE_PRIVATE)

    /** The default tiles for a first run. */
    private val DEFAULT_TILES = listOf(
        "Startpage" to "https://www.startpage.com", "Wikipedia" to "https://en.wikipedia.org", "GitHub" to "https://github.com",
        "MDN Web Docs" to "https://developer.mozilla.org", "CodePen" to "https://codepen.io", "God's Kingdom Now" to "https://www.godskingdomnow.com")

    /** App features a tile can open. */
    val FEATURES = linkedMapOf(
        "sandbox" to Triple("Full Stack Sandbox", "", PlaygroundActivity::class.java),
        "server" to Triple("Server files", "", ProjectsActivity::class.java),
        "design" to Triple("Design tools", "", DesignActivity::class.java),
        "colors" to Triple("Color Studio", "", ColorStudioActivity::class.java),
        "builder" to Triple("Site Builder", "", BuilderActivity::class.java),
        "sql" to Triple("SQL Editor", "", SqlEditorActivity::class.java),
        "nettools" to Triple("Network Tools", "", NetToolsActivity::class.java),
        "extensions" to Triple("Extensions", "", ExtensionsActivity::class.java),
        "notes" to Triple("Notes", "", NotesActivity::class.java),
        "feeds" to Triple("Feeds", "", FeedsActivity::class.java),
        "git" to Triple("Git", "", GitActivity::class.java),
        "apps" to Triple("App installer", "", AppsActivity::class.java),
        "bookmarks" to Triple("Bookmarks", "", BookmarksActivity::class.java),
        "history" to Triple("History", "", HistoryActivity::class.java),
        "passwords" to Triple("Passwords", "", PasswordsActivity::class.java),
        "toolbox" to Triple("Toolbox", "", ToolboxActivity::class.java),
        "help" to Triple("Help & guide", "", HelpActivity::class.java))

    fun data(c: Context): JSONObject {
        val p = prefs(c)
        val tiles = p.getString("tiles", null)?.let { runCatching { JSONArray(it) }.getOrNull() }
            ?: JSONArray(DEFAULT_TILES.map { (t, u) -> JSONObject().put("title", t).put("url", u) })
        val shown = p.getString("features", null)?.let { runCatching { JSONArray(it) }.getOrNull() }
            ?: JSONArray(listOf("sandbox", "server", "design", "colors", "nettools", "extensions"))
        val feats = JSONArray(FEATURES.map { (id, f) -> JSONObject().put("id", id).put("title", f.first).put("glyph", f.second) })
        return JSONObject().put("tiles", tiles).put("features", feats).put("shown", shown)
            .put("showRecent", p.getBoolean("showRecent", true)).put("search", Settings.searchTemplate(c))
    }

    class Bridge(private val tab: BlinkTab) {
        private val a get() = tab.activity
        /** Only the Speed Dial page may use this (checked on every call). */
        private fun ok() = isDial(tab.url)
        @JavascriptInterface fun data(): String = safe("{}") { if (!ok()) "{}" else Dial.data(a).toString() }
        @JavascriptInterface fun saveTiles(json: String) = safe(Unit) { if (ok()) prefs(a).edit().putString("tiles", JSONArray(json).toString()).apply() }
        @JavascriptInterface fun saveFeatures(json: String) = safe(Unit) { if (ok()) prefs(a).edit().putString("features", JSONArray(json).toString()).apply() }
        @JavascriptInterface fun setShowRecent(on: Boolean) = safe(Unit) { if (ok()) prefs(a).edit().putBoolean("showRecent", on).apply() }
        @JavascriptInterface fun recent(): String = safe("[]") { if (!ok()) "[]" else
            JSONArray(History.recent(40).filter { it.url.startsWith("http") }.distinctBy { android.net.Uri.parse(it.url).host }.take(8)
                .map { JSONObject().put("title", it.title).put("url", it.url) }).toString() }
        @JavascriptInterface fun feature(id: String) {
            if (!ok()) return
            val f = FEATURES[id] ?: return
            a.runOnUiThread { runCatching { a.startActivity(Intent(a, f.third)) } }
        }
        /** The site's cached icon, as a data: URL ("" if none yet). */
        @JavascriptInterface fun icon(url: String): String = safe("") {
            if (!ok()) return@safe ""
            val b = Favicons.cached(url) ?: return@safe ""
            val out = java.io.ByteArrayOutputStream(); b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            "data:image/png;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        }
        /** A bridge call must never take the app down (it runs on WebView's own thread). */
        private inline fun <T> safe(fallback: T, f: () -> T): T = try { f() } catch (e: Throwable) { fallback }
        @JavascriptInterface fun currentPage(): String = if (!ok()) "{}" else JSONObject().toString()
    }
}
