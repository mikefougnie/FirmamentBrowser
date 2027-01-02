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
        "MDN Web Docs" to "https://developer.mozilla.org", "NOAA Weather" to "https://www.weather.gov", "Ground News" to "https://ground.news",
        "Qeholia" to "https://www.qeholia.org")
    /** The first set of presets: people who never changed them get the new list. */
    private val OLD_DEFAULT_URLS = listOf("https://www.startpage.com", "https://en.wikipedia.org", "https://github.com",
        "https://developer.mozilla.org", "https://codepen.io", "https://www.godskingdomnow.com")

    /** App features a tile can open. */
    val FEATURES = linkedMapOf(
        "sandbox" to Triple("Dev Studio", "", PlaygroundActivity::class.java),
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
        "email" to Triple("Email", "\uf0e0", MailActivity::class.java),
        "toolbox" to Triple("Toolbox", "", ToolboxActivity::class.java),
        "help" to Triple("Help & guide", "", HelpActivity::class.java))

    fun data(c: Context): JSONObject {
        val p = prefs(c)
        p.getString("tiles", null)?.let { saved -> runCatching { JSONArray(saved) }.getOrNull()?.let { t ->
            if ((0 until t.length()).map { t.getJSONObject(it).optString("url") } == OLD_DEFAULT_URLS) p.edit().remove("tiles").apply()
        } }
        // The Qeholia site moved from godskingdomnow.com to qeholia.org: saved tiles follow it.
        p.getString("tiles", null)?.takeIf { "godskingdomnow.com" in it }?.let { p.edit().putString("tiles", it.replace("godskingdomnow.com", "qeholia.org")).apply() }
        val tiles = p.getString("tiles", null)?.let { runCatching { JSONArray(it) }.getOrNull() }
            ?: JSONArray(DEFAULT_TILES.map { (t, u) -> JSONObject().put("title", t).put("url", u) })
        // Notes and Passwords joined the defaults later: add them once for people who customised before.
        if (!p.getBoolean("addedNotesPasswords", false)) {
            p.getString("features", null)?.let { saved -> runCatching { JSONArray(saved) }.getOrNull()?.let { a ->
                val ids = (0 until a.length()).map { a.getString(it) }.toMutableList()
                listOf("notes", "passwords").forEach { if (it !in ids) ids += it }
                p.edit().putString("features", JSONArray(ids).toString()).apply()
            } }
            p.edit().putBoolean("addedNotesPasswords", true).apply()
        }
        // Email, Notes and Passwords lead the Firmament section; the rest keep their order. Done once for everyone.
        val front = listOf("email", "notes", "passwords")
        if (!p.getBoolean("frontThree", false)) {
            val saved = p.getString("features", null)?.let { runCatching { JSONArray(it) }.getOrNull() }
            val ids = if (saved != null) (0 until saved.length()).map { saved.getString(it) } else listOf("sandbox", "server", "design", "colors", "nettools", "extensions", "notes", "passwords")
            p.edit().putString("features", JSONArray(front + ids.filter { it !in front }).toString()).putBoolean("frontThree", true).apply()
        }
        val shown = p.getString("features", null)?.let { runCatching { JSONArray(it) }.getOrNull() }
            ?: JSONArray(front + listOf("sandbox", "server", "design", "colors", "nettools", "extensions"))
        val feats = JSONArray(FEATURES.map { (id, f) -> JSONObject().put("id", id).put("title", f.first).put("glyph", f.second)
            .apply { if (id == "email") put("badge", runCatching { MailWatch.total(c) }.getOrDefault(0)) } })
        return JSONObject().put("tiles", tiles).put("features", feats).put("shown", shown)
            .put("showRecent", p.getBoolean("showRecent", true)).put("search", Settings.searchTemplate(c))
            .put("wallpaper", wallpaper(c)).put("wallpaperKind", wallpaperKind(c)).put("dim", p.getInt("dim", 35))
    }

    /** The start screen's picture (a data: URL), or "" for none. */
    fun wallpaperFile(c: Context) = java.io.File(c.filesDir, "dial-wallpaper.jpg")
    /** "custom" (a picked picture), "default" (Firmament's space picture) or "none". */
    /** Add a page to Speed Dial (at the end); false if it's already there. */
    fun addTile(c: Context, title: String, url: String): Boolean {
        val p = c.getSharedPreferences("dial", Context.MODE_PRIVATE)
        val tiles = p.getString("tiles", null)?.let { runCatching { JSONArray(it) }.getOrNull() }
            ?: JSONArray(DEFAULT_TILES.map { (t, u) -> JSONObject().put("title", t).put("url", u) })
        val norm = { u: String -> u.trimEnd('/').removePrefix("https://").removePrefix("http://").removePrefix("www.") }
        if ((0 until tiles.length()).any { norm(tiles.getJSONObject(it).optString("url")) == norm(url) }) return false
        tiles.put(JSONObject().put("title", title.ifBlank { android.net.Uri.parse(url).host ?: url }.take(40)).put("url", url))
        p.edit().putString("tiles", tiles.toString()).apply()
        return true
    }

    fun wallpaperKind(c: Context) = when {
        wallpaperFile(c).isFile -> "custom"
        c.getSharedPreferences("dial", Context.MODE_PRIVATE).getBoolean("wallpaperOff", false) -> "none"
        else -> "default"
    }
    @Volatile private var defaultWp: String? = null
    fun wallpaper(c: Context): String = when (wallpaperKind(c)) {
        "custom" -> "data:image/jpeg;base64," + android.util.Base64.encodeToString(wallpaperFile(c).readBytes(), android.util.Base64.NO_WRAP)
        "default" -> defaultWp ?: runCatching { "data:image/jpeg;base64," + android.util.Base64.encodeToString(
            c.assets.open("speeddial/wallpaper-default.jpg").use { it.readBytes() }, android.util.Base64.NO_WRAP) }.getOrDefault("").also { defaultWp = it }
        else -> ""
    }

    /** Save a picked picture as the wallpaper (scaled to at most 1600 px, JPEG). */
    fun setWallpaper(c: Context, uri: android.net.Uri): Boolean = runCatching {
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        c.contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
        var sample = 1; while (maxOf(opts.outWidth, opts.outHeight) / (sample * 2) >= 1600) sample *= 2
        val b = c.contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) }!!
        val sc = minOf(1f, 1600f / maxOf(b.width, b.height))
        val out = if (sc < 1f) android.graphics.Bitmap.createScaledBitmap(b, (b.width * sc).toInt(), (b.height * sc).toInt(), true) else b
        wallpaperFile(c).outputStream().use { out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
        true
    }.getOrDefault(false)

    class Bridge(private val tab: BlinkTab) {
        private val a get() = tab.activity
        /** Only the Speed Dial page may use this (checked on every call). */
        private fun ok() = isDial(tab.url)
        @JavascriptInterface fun skin(): String = safe("") { if (!ok()) "" else Settings.theme(a) }
        @JavascriptInterface fun palette(): String = safe("") { if (!ok()) "" else Settings.customJson(a) }
        @JavascriptInterface fun data(): String = safe("{}") { if (!ok()) "{}" else Dial.data(a).toString() }
        /** The subscriptions and their stored items, as the Feeds tool keeps them. */
        @JavascriptInterface fun feedsJson(): String = safe("{\"feeds\":[]}") { if (!ok()) "{\"feeds\":[]}" else DefaultFeeds.ensure(a.filesDir) }
        /** Fetches a feed's text in the background; the page gets it back in fmFeedDone(url, body). */
        @JavascriptInterface fun fetchFeed(url: String) {
            if (!ok() || !url.startsWith("http")) return
            Thread {
                val body = runCatching { httpGet(url) }.getOrDefault("")
                a.runOnUiThread { tab.web.evaluateJavascript("fmFeedDone(" + JSONObject.quote(url) + "," + JSONObject.quote(body) + ")", null) }
            }.start()
        }
        @JavascriptInterface fun saveFeeds(json: String) = safe(Unit) {
            if (ok()) { val tmp = java.io.File(a.filesDir, "feeds.json.tmp"); tmp.writeText(json); tmp.renameTo(java.io.File(a.filesDir, "feeds.json")) }
        }
        private fun httpGet(url: String): String {
            val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            try {
                c.connectTimeout = 12000; c.readTimeout = 20000
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 Firmament")
                c.setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml;q=0.9, */*;q=0.5")
                if (c.responseCode >= 400) return ""
                return c.inputStream.use { s -> val buf = ByteArray(2_000_000); var n = 0
                    while (n < buf.size) { val r = s.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                    String(buf, 0, n, Charsets.UTF_8) }
            } finally { c.disconnect() }
        }
        /** Opens a news link in a new tab (the start page stays where it is). */
        @JavascriptInterface fun openNew(url: String) = safe(Unit) {
            if (ok() && url.startsWith("http")) (a as? MainActivity)?.let { m -> m.runOnUiThread { m.newTab(url, false) } }
        }
        @JavascriptInterface fun saveTiles(json: String) = safe(Unit) { if (ok()) prefs(a).edit().putString("tiles", JSONArray(json).toString()).apply() }
        @JavascriptInterface fun saveFeatures(json: String) = safe(Unit) { if (ok()) prefs(a).edit().putString("features", JSONArray(json).toString()).apply() }
        @JavascriptInterface fun setShowRecent(on: Boolean) = safe(Unit) { if (ok()) prefs(a).edit().putBoolean("showRecent", on).apply() }
        /** Forgets the visits to the chosen sites; [hostsJson] is a JSON array of host names from the Recently visited list. */
        @JavascriptInterface fun forget(hostsJson: String) = safe(Unit) {
            if (ok()) History.forgetHosts(JSONArray(hostsJson).let { arr -> (0 until arr.length()).map { arr.getString(it) }.toSet() }, Personas.ownerOf(a, tab.session))
        }
        @JavascriptInterface fun recent(): String = safe("[]") { if (!ok()) "[]" else
            JSONArray(History.recent(400, Personas.ownerOf(a, tab.session)).filter { it.url.startsWith("http") }.distinctBy { android.net.Uri.parse(it.url).host }.take(30)
                .map { JSONObject().put("title", it.title).put("url", it.url) }).toString() }
        @JavascriptInterface fun feature(id: String) {
            if (!ok()) return
            val f = FEATURES[id] ?: return
            a.runOnUiThread { Tools.byActivity(f.third)?.let { t -> ToolActivity.open(a, t.id) } ?: runCatching { a.startActivity(Intent(a, f.third)) } }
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
        @JavascriptInterface fun premium(): Boolean = Premium.isPremium
        @JavascriptInterface fun getPremium() { if (ok()) Premium.offer() }
        @JavascriptInterface fun pickWallpaper() { if (ok()) (a as? MainActivity)?.let { m -> m.runOnUiThread { m.pickDialWallpaper() } } }
        @JavascriptInterface fun clearWallpaper() { if (ok()) { wallpaperFile(a).delete(); a.getSharedPreferences("dial", Context.MODE_PRIVATE).edit().putBoolean("wallpaperOff", true).apply(); (a as? MainActivity)?.let { m -> m.runOnUiThread { m.refreshDials() } } } }
        @JavascriptInterface fun defaultWallpaper() { if (ok()) { wallpaperFile(a).delete(); a.getSharedPreferences("dial", Context.MODE_PRIVATE).edit().putBoolean("wallpaperOff", false).apply(); (a as? MainActivity)?.let { m -> m.runOnUiThread { m.refreshDials() } } } }
        @JavascriptInterface fun setDim(n: Int) = safe(Unit) { if (ok()) prefs(a).edit().putInt("dim", n.coerceIn(0, 90)).apply() }
        @JavascriptInterface fun currentPage(): String = if (!ok()) "{}" else JSONObject().toString()
    }
}

/** News sources added once to everyone's subscriptions (the user can remove them in Feeds). */
object DefaultFeeds {
    private const val SEED = """{"feeds":[
 {"url":"https://feeds.bbci.co.uk/news/rss.xml","title":"BBC News","site":"https://www.bbc.com/news","items":[],"read":[],"error":""},
 {"url":"http://feeds.christianitytoday.com/christianitytoday/ctmag","title":"Christianity Today","site":"https://www.christianitytoday.com","items":[],"read":[],"error":""},
 {"url":"https://www.christiantoday.com/culture?format=xml","title":"Christian Today","site":"https://www.christiantoday.com","items":[],"read":[],"error":""}
]}"""

    /** The subscriptions as JSON. The first time, the defaults are added to whatever is already there. */
    fun ensure(dir: java.io.File): String {
        val f = java.io.File(dir, "feeds.json")
        val marker = java.io.File(dir, "feeds.seeded")
        val cur = runCatching { JSONObject(f.readText()) }.getOrElse { JSONObject().put("feeds", JSONArray()) }
        if (!marker.exists()) runCatching {
            val arr = cur.optJSONArray("feeds") ?: JSONArray()
            val have = (0 until arr.length()).map { arr.getJSONObject(it).optString("url") }.toSet()
            val defs = JSONObject(SEED).getJSONArray("feeds")
            for (i in 0 until defs.length()) { val d = defs.getJSONObject(i); if (d.getString("url") !in have) arr.put(d) }
            cur.put("feeds", arr)
            f.writeText(cur.toString()); marker.writeText("1")
        }
        return cur.toString()
    }
}
