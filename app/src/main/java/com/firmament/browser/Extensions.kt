package com.firmament.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.view.ViewGroup
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.WeakHashMap

/**
 * Browser extensions.
 *
 * Gecko tabs: real Firefox add-ons (addons.mozilla.org or a .xpi), managed by GeckoView,
 * with their toolbar actions and popups.
 *
 * Blink tabs: userscripts (Greasy Fork, .user.js) and the content scripts + CSS of
 * Chrome / Opera / Vivaldi extensions (.crx, .zip or a Chrome Web Store link). Each runs
 * at document start in the page, with a GM_* / chrome.storage shim. Background pages,
 * popups and other privileged chrome.* APIs are not available there.
 */
object Extensions {
    /** The activity in front, for install prompts and popups. */
    @Volatile var top: Activity? = null

    // =====================================================================================
    // Blink: userscripts and Chrome content scripts
    // =====================================================================================

    class Item(val json: JSONObject) {
        val id get() = json.getString("id")
        val kind get() = json.getString("kind")              // "userscript" | "chrome"
        val name get() = json.optString("name", id)
        val enabled get() = json.optBoolean("enabled", true)
    }

    private lateinit var dir: File
    private val items = ArrayList<Item>()
    private val tabs = WeakHashMap<BlinkTab, Boolean>()

    @Synchronized fun init(ctx: Context) {
        if (::dir.isInitialized) return
        dir = File(ctx.filesDir, "extensions").apply { mkdirs() }
        val idx = File(dir, "index.json")
        if (idx.exists()) runCatching { JSONArray(idx.readText()).let { a -> for (i in 0 until a.length()) items += Item(a.getJSONObject(i)) } }
    }
    private fun save() { File(dir, "index.json").writeText(JSONArray(items.map { it.json }).toString(1)); refreshTabs() }

    @Synchronized fun blinkList(ctx: Context): JSONArray { init(ctx); return JSONArray(items.map { JSONObject(it.json.toString()).apply { remove("code"); remove("css") } }) }
    @Synchronized fun setEnabled(ctx: Context, id: String, on: Boolean) { init(ctx); items.firstOrNull { it.id == id }?.json?.put("enabled", on); save() }
    @Synchronized fun remove(ctx: Context, id: String) { init(ctx); items.removeAll { it.id == id }; File(dir, "$id.js").delete(); File(dir, id).deleteRecursively(); ChromeExt.stop(id); save() }
    /** A Chrome extension's record (null if not installed). */
    @Synchronized fun chromeItem(ctx: Context, id: String): JSONObject? { init(ctx); return items.firstOrNull { it.id == id && it.kind == "chrome" }?.json }
    @Synchronized fun chromeWithPages(ctx: Context): List<JSONObject> { init(ctx); return items.filter { it.kind == "chrome" && it.enabled && it.json.has("pages") }.map { it.json } }
    fun extDir(ctx: Context, id: String): File { init(ctx); return File(dir, id) }
    fun source(ctx: Context, id: String): String { init(ctx); return File(dir, "$id.js").takeIf { it.exists() }?.readText() ?: "" }

    /** Blink tabs register so they pick up changes on their next page load. */
    fun attach(tab: BlinkTab) { synchronized(tabs) { tabs[tab] = true } }
    fun detach(tab: BlinkTab) { synchronized(tabs) { tabs.remove(tab) } }
    private fun refreshTabs() {
        val list = synchronized(tabs) { tabs.keys.toList() }
        top?.runOnUiThread { list.forEach { it.applyExtensions() } }
    }

    /** One self-contained script per enabled item (a broken one can't stop the others). */
    @Synchronized fun pageScripts(ctx: Context): List<String> {
        init(ctx)
        return items.filter { it.enabled }.mapNotNull { it -> File(dir, "${it.id}.js").takeIf { f -> f.exists() }?.readText() }
    }

    // ---------- userscripts ----------

    /** Parse the ==UserScript== block. */
    fun userscriptMeta(text: String): JSONObject {
        val m = JSONObject(); val lists = HashMap<String, JSONArray>()
        val block = Regex("//\\s*==UserScript==([\\s\\S]*?)//\\s*==/UserScript==").find(text)?.groupValues?.get(1) ?: ""
        Regex("(?m)^\\s*//\\s*@([\\w:-]+)\\s*(.*)$").findAll(block).forEach { r ->
            val k = r.groupValues[1].lowercase(); val v = r.groupValues[2].trim()
            when (k) {
                "match", "include", "exclude", "exclude-match", "require", "grant", "connect" -> lists.getOrPut(k) { JSONArray() }.put(v)
                else -> if (!m.has(k) && !k.contains(':')) m.put(k, v)
            }
        }
        lists.forEach { (k, v) -> m.put(k, v) }
        return m
    }

    /** Install (or update) a userscript. [requires] are fetched and run before it, as Tampermonkey does. */
    fun installUserscript(ctx: Context, text: String, source: String): JSONObject {
        init(ctx)
        val meta = userscriptMeta(text)
        require(meta.length() > 0 || text.contains("==UserScript==")) { "This isn't a userscript (no ==UserScript== header)" }
        val name = meta.optString("name").ifBlank { source.substringAfterLast('/').substringBefore(".user.js").ifBlank { "Userscript" } }
        val ns = meta.optString("namespace")
        val id = "us_" + Integer.toHexString((name + "|" + ns).hashCode()).replace("-", "n")
        val requires = StringBuilder()
        meta.optJSONArray("require")?.let { a -> for (i in 0 until a.length()) runCatching { requires.append(fetchText(a.getString(i))).append("\n;\n") } }
        val matches = meta.optJSONArray("match") ?: JSONArray()
        val includes = meta.optJSONArray("include") ?: JSONArray()
        if (matches.length() == 0 && includes.length() == 0) includes.put("*")
        val runAt = when (meta.optString("run-at")) { "document-start" -> "start"; "document-end" -> "end"; else -> "idle" }
        val info = JSONObject().put("id", id).put("kind", "userscript").put("name", name)
            .put("version", meta.optString("version")).put("description", meta.optString("description"))
            .put("matches", matches).put("includes", includes)
            .put("excludes", meta.optJSONArray("exclude") ?: JSONArray()).put("excludeMatches", meta.optJSONArray("exclude-match") ?: JSONArray())
            .put("runAt", runAt).put("allFrames", false)
            .put("source", source).put("enabled", true).put("installed", System.currentTimeMillis())
        File(dir, "$id.js").writeText(buildScript(info, requires.toString() + text, ""))
        synchronized(this) { items.removeAll { it.id == id }; items += Item(info); save() }
        return info
    }

    // ---------- Chrome / Opera / Vivaldi extensions (content scripts) ----------

    /** Install from a .crx (Chrome's signed zip) or a plain .zip with a manifest.json. */
    fun installChrome(ctx: Context, bytes: ByteArray, source: String): JSONObject {
        init(ctx)
        val zip = crxToZip(bytes)
        val files = HashMap<String, ByteArray>()
        val tmp = File.createTempFile("ext", ".zip", ctx.cacheDir)
        try {
            tmp.writeBytes(zip)
            java.util.zip.ZipFile(tmp).use { zf -> for (e in zf.entries()) if (!e.isDirectory && e.size < 8_000_000) files[e.name.trimStart('/')] = zf.getInputStream(e).use { it.readBytes() } }
        } finally { tmp.delete() }
        // The manifest may sit in a top folder
        val mPath = files.keys.filter { it.endsWith("manifest.json") }.minByOrNull { it.count { c -> c == '/' } }
            ?: throw IllegalArgumentException("No manifest.json in this extension")
        val base = mPath.removeSuffix("manifest.json")
        fun file(p: String) = files[base + p.trimStart('/')]?.toString(Charsets.UTF_8)
        val manifest = JSONObject(String(files[mPath]!!, Charsets.UTF_8).replace("﻿", ""))
        // Localised name: __MSG_appName__ from _locales/<default>/messages.json
        val locale = manifest.optString("default_locale", "en")
        val messages = runCatching { JSONObject(file("_locales/$locale/messages.json") ?: file("_locales/en/messages.json") ?: "{}") }.getOrDefault(JSONObject())
        fun msg(s: String) = Regex("__MSG_(\\w+)__").replace(s) { r ->
            messages.keys().asSequence().firstOrNull { it.equals(r.groupValues[1], true) }?.let { messages.getJSONObject(it).optString("message") } ?: r.value }
        val name = msg(manifest.optString("name", "Extension"))
        val cs = manifest.optJSONArray("content_scripts") ?: JSONArray()
        val extId = "cx_" + Integer.toHexString((name + manifest.optString("version")).hashCode()).replace("-", "n")
        val msgs = JSONObject(); messages.keys().forEach { k -> msgs.put(k.lowercase(), messages.getJSONObject(k).optString("message")) }
        // Its own pages (popup, options, new tab, background) run from its files: see ChromeExt.
        val act = manifest.optJSONObject("action") ?: manifest.optJSONObject("browser_action") ?: manifest.optJSONObject("page_action")
        val bg = manifest.optJSONObject("background")
        val pages = JSONObject()
            .put("popup", act?.optString("default_popup") ?: "")
            .put("options", manifest.optJSONObject("options_ui")?.optString("page") ?: manifest.optString("options_page"))
            .put("newtab", manifest.optJSONObject("chrome_url_overrides")?.optString("newtab") ?: "")
            .put("bgWorker", bg?.optString("service_worker") ?: "").put("bgModule", bg?.optString("type") == "module")
            .put("bgScripts", bg?.optJSONArray("scripts") ?: JSONArray()).put("bgPage", bg?.optString("page") ?: "")
            .put("hasAction", act != null)
        val hasPages = listOf("popup", "options", "newtab", "bgWorker", "bgPage").any { pages.optString(it).isNotBlank() } || pages.getJSONArray("bgScripts").length() > 0
        require(cs.length() > 0 || hasPages) { "\"$name\" has nothing Firmament can run (no pages or page scripts)." }
        val out = JSONObject().put("id", extId).put("kind", "chrome").put("name", name)
            .put("version", manifest.optString("version")).put("description", msg(manifest.optString("description")))
            .put("source", source).put("enabled", true).put("installed", System.currentTimeMillis())
        val parts = StringBuilder(); var n = 0; val allMatches = JSONArray()
        for (i in 0 until cs.length()) {
            val c = cs.getJSONObject(i)
            val js = StringBuilder(); c.optJSONArray("js")?.let { a -> for (k in 0 until a.length()) file(a.getString(k))?.let { js.append(it).append("\n;\n") } }
            val css = StringBuilder(); c.optJSONArray("css")?.let { a -> for (k in 0 until a.length()) file(a.getString(k))?.let { css.append(it).append('\n') } }
            if (js.isEmpty() && css.isEmpty()) continue
            val m = c.optJSONArray("matches") ?: JSONArray(); for (k in 0 until m.length()) allMatches.put(m.get(k))
            val info = JSONObject().put("id", extId).put("kind", "chrome").put("name", name).put("version", manifest.optString("version"))
                .put("matches", m).put("includes", c.optJSONArray("include_globs") ?: JSONArray())
                .put("excludes", c.optJSONArray("exclude_globs") ?: JSONArray()).put("excludeMatches", c.optJSONArray("exclude_matches") ?: JSONArray())
                .put("runAt", when (c.optString("run_at")) { "document_start" -> "start"; "document_end" -> "end"; else -> "idle" })
                .put("allFrames", c.optBoolean("all_frames", false)).put("messages", msgs)
            parts.append(buildScript(info, js.toString(), css.toString())).append("\n"); n++
        }
        require(n > 0 || hasPages) { "\"$name\"'s content scripts are empty" }
        out.put("matches", allMatches).put("parts", n).put("pages", pages)
        File(dir, "$extId.js").writeText(parts.toString())
        // Keep all its files, for its pages.
        val fdir = File(dir, extId); fdir.deleteRecursively(); fdir.mkdirs()
        files.forEach { (k, v) -> if (k.startsWith(base)) { val f = File(fdir, k.removePrefix(base)); if (f.canonicalPath.startsWith(fdir.canonicalPath)) { f.parentFile?.mkdirs(); f.writeBytes(v) } } }
        File(fdir, "__messages.json").writeText(msgs.toString())
        synchronized(this) { items.removeAll { it.id == extId }; items += Item(out); save() }
        return out
    }

    /** A .crx is "Cr24" + version + header length + header, then the zip. */
    private fun crxToZip(b: ByteArray): ByteArray {
        if (b.size > 16 && b[0] == 'C'.code.toByte() && b[1] == 'r'.code.toByte() && b[2] == '2'.code.toByte() && b[3] == '4'.code.toByte()) {
            fun u32(o: Int) = (b[o].toInt() and 255) or ((b[o + 1].toInt() and 255) shl 8) or ((b[o + 2].toInt() and 255) shl 16) or ((b[o + 3].toInt() and 255) shl 24)
            val ver = u32(4)
            val start = if (ver == 2) 16 + u32(8) + u32(12) else 12 + u32(8)
            return b.copyOfRange(start, b.size)
        }
        return b
    }

    /** The extension ID in a Chrome Web Store (or Opera add-ons) link, or the ID itself. */
    fun chromeStoreId(s: String): String? = Regex("(?<![a-p])([a-p]{32})(?![a-p])").find(s)?.groupValues?.get(1)
    fun chromeStoreCrxUrl(id: String, chrome: Int) =
        "https://clients2.google.com/service/update2/crx?response=redirect&prodversion=$chrome.0.0.0&acceptformat=crx2,crx3&x=id%3D$id%26uc"

    // ---------- the page-side runner ----------

    /**
     * Wrap code so it only runs on matching pages, at the right time, with the userscript
     * GM_* API (and a small chrome.* shim for Chrome content scripts).
     */
    private fun buildScript(info: JSONObject, code: String, css: String): String {
        val meta = JSONObject(info.toString()).apply { remove("description"); remove("source"); remove("installed"); remove("enabled") }
        return """
;(function () {
  var I = ${meta}, CSS = ${JSONObject.quote(css)};
  if (!I.allFrames && window.top !== window) return;
  var href = location.href;
  function esc(s) { return s.replace(/[.+?^${'$'}{}()|[\]\\]/g, '\\${'$'}&'); }
  function pat(p) {                                   // Chrome match pattern → RegExp
    if (p === '<all_urls>') return /^(https?|file|ftp):\/\//;
    var m = /^(\*|https?|file|ftp):\/\/(\*|\*\.[^\/*]+|[^\/*]*)(\/.*)?${'$'}/.exec(p); if (!m) return null;
    var sch = m[1] === '*' ? 'https?' : m[1], host = m[2], path = m[3] || '/*';
    host = host === '*' ? '[^/]*' : host.indexOf('*.') === 0 ? '(?:[^/]*\\.)?' + esc(host.slice(2)) : esc(host);
    return new RegExp('^' + sch + ':\\/\\/' + host + (m[1] === 'file' ? '' : '(?::\\d+)?') + esc(path).replace(/\*/g, '.*') + '${'$'}');
  }
  function glob(g) {                                  // @include glob (or /regex/) → RegExp
    if (g.length > 1 && g[0] === '/' && g[g.length - 1] === '/') { try { return new RegExp(g.slice(1, -1)); } catch (e) { return null; } }
    if (g === '*') return /^/;
    return new RegExp('^' + esc(g).replace(/\*/g, '.*').replace(/\\\.tld\b/g, '\\.[a-z.]+') + '${'$'}');
  }
  function any(list, f) { for (var i = 0; i < (list || []).length; i++) { var r = f(list[i]); if (r && r.test(href)) return true; } return false; }
  var ok = any(I.matches, pat) || any(I.includes, glob);
  if (!ok || any(I.excludeMatches, pat) || any(I.excludes, glob)) return;
  var P = 'fmx:' + I.id + ':';
  function addStyle(c) {
    var s = document.createElement('style'); s.textContent = c;
    var put = function () { var p = document.head || document.documentElement; if (p) { p.appendChild(s); return true; } return false; };
    if (!put()) { var mo = new MutationObserver(function () { if (put()) mo.disconnect(); }); mo.observe(document, { childList: true, subtree: true }); }
    return s;
  }
  function getV(k, d) { try { var v = localStorage.getItem(P + k); return v === null ? d : JSON.parse(v); } catch (e) { return d; } }
  function setV(k, v) { try { localStorage.setItem(P + k, JSON.stringify(v)); } catch (e) {} }
  function delV(k) { try { localStorage.removeItem(P + k); } catch (e) {} }
  function listV() { var o = []; try { for (var i = 0; i < localStorage.length; i++) { var k = localStorage.key(i); if (k.indexOf(P) === 0) o.push(k.slice(P.length)); } } catch (e) {} return o; }
  function xhr(o) {
    var c = new AbortController();
    fetch(o.url, { method: o.method || 'GET', headers: o.headers, body: o.data, credentials: o.anonymous ? 'omit' : 'include', signal: c.signal })
      .then(function (r) { return r.text().then(function (t) {
        var h = ''; r.headers.forEach(function (v, k) { h += k + ': ' + v + '\r\n'; });
        var res = { status: r.status, statusText: r.statusText, responseText: t, response: o.responseType === 'json' ? (function () { try { return JSON.parse(t); } catch (e) { return null; } })() : t, finalUrl: r.url, responseHeaders: h, readyState: 4 };
        o.onload && o.onload(res); o.onloadend && o.onloadend(res); }); })
      .catch(function (e) { o.onerror && o.onerror({ error: String(e) }); o.onloadend && o.onloadend({ error: String(e) }); });
    return { abort: function () { c.abort(); } };
  }
  var info = { script: { name: I.name, version: I.version || '', namespace: '' }, scriptHandler: 'Firmament', version: '1' };
  var GM = { info: info, getValue: function (k, d) { return Promise.resolve(getV(k, d)); }, setValue: function (k, v) { setV(k, v); return Promise.resolve(); },
    deleteValue: function (k) { delV(k); return Promise.resolve(); }, listValues: function () { return Promise.resolve(listV()); },
    addStyle: addStyle, xmlHttpRequest: xhr, openInTab: function (u) { window.open(u, '_blank'); },
    setClipboard: function (t) { try { navigator.clipboard.writeText(t); } catch (e) {} }, registerMenuCommand: function () { return 0; },
    notification: function (o) { console.log('[' + I.name + ']', typeof o === 'string' ? o : o && o.text); } };
  var store = { get: function (keys, cb) { var o = {}; var ks = keys == null ? listV() : typeof keys === 'string' ? [keys] : Array.isArray(keys) ? keys : Object.keys(keys);
      ks.forEach(function (k) { var d = keys && typeof keys === 'object' && !Array.isArray(keys) ? keys[k] : undefined; var v = getV(k, d); if (v !== undefined) o[k] = v; });
      if (cb) cb(o); return Promise.resolve(o); },
    set: function (o, cb) { Object.keys(o).forEach(function (k) { setV(k, o[k]); }); if (cb) cb(); return Promise.resolve(); },
    remove: function (ks, cb) { [].concat(ks).forEach(delV); if (cb) cb(); return Promise.resolve(); },
    clear: function (cb) { listV().forEach(delV); if (cb) cb(); return Promise.resolve(); } };
  var chromeShim = { runtime: { id: I.id, getURL: function (p) { return ''; }, sendMessage: function () { var cb = arguments[arguments.length - 1]; if (typeof cb === 'function') cb(); return Promise.resolve(); },
      onMessage: { addListener: function () {}, removeListener: function () {} }, getManifest: function () { return { name: I.name, version: I.version }; } },
    storage: { local: store, sync: store, onChanged: { addListener: function () {} } },
    i18n: { getMessage: function (k) { return (I.messages || {})[String(k).toLowerCase()] || ''; }, getUILanguage: function () { return navigator.language; } } };
  function run() {
    try { if (CSS) addStyle(CSS); } catch (e) { console.error('[Firmament extension: ' + I.name + '] CSS', e); }
    try {
      (function (unsafeWindow, GM, GM_info, GM_addStyle, GM_getValue, GM_setValue, GM_deleteValue, GM_listValues, GM_xmlhttpRequest, GM_openInTab, GM_setClipboard, GM_registerMenuCommand, GM_notification, chrome, browser) {
${code}
      })(window, GM, info, addStyle, getV, setV, delV, listV, xhr, GM.openInTab, GM.setClipboard, GM.registerMenuCommand, GM.notification,
         I.kind === 'chrome' ? chromeShim : window.chrome, I.kind === 'chrome' ? chromeShim : window.browser);
    } catch (e) { console.error('[Firmament extension: ' + I.name + ']', e); }
  }
  if (I.runAt === 'start') run();
  else if (I.runAt === 'end') { if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', run, { once: true }); else run(); }
  else { var go = function () { setTimeout(run, 0); }; if (document.readyState === 'complete') go(); else window.addEventListener('load', go, { once: true }); }
})();
"""
    }

    fun fetchText(url: String): String = String(fetchBytes(url), Charsets.UTF_8)
    fun fetchBytes(url: String, ua: String = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"): ByteArray {
        var u = url; var hops = 0
        while (true) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false; c.connectTimeout = 15000; c.readTimeout = 30000
            c.setRequestProperty("User-Agent", ua)
            val code = c.responseCode
            if (code in 300..399 && hops++ < 8) { u = URL(URL(u), c.getHeaderField("Location")).toString(); c.disconnect(); continue }
            if (code !in 200..299) throw IllegalStateException("Download failed: HTTP $code")
            return c.inputStream.use { it.readBytes() }
        }
    }

    /** From a Blink tab: a link to a .user.js was opened. Ask, then install. */
    fun offerUserscript(a: Activity, url: String) {
        kotlin.concurrent.thread {
            val text = runCatching { fetchText(url) }.getOrElse { e -> a.runOnUiThread { toast(a, e.message ?: "Couldn't download") }; return@thread }
            val meta = userscriptMeta(text)
            a.runOnUiThread {
                val runs = (listOf("match", "include").flatMap { k -> meta.optJSONArray(k)?.let { arr -> (0 until arr.length()).map { arr.getString(it) } }.orEmpty() }).take(6)
                AlertDialog.Builder(a).setTitle("Install userscript?")
                    .setMessage("${meta.optString("name", "Userscript")} ${meta.optString("version")}\n\n${meta.optString("description")}\n\nRuns on:\n" +
                        (runs.ifEmpty { listOf("every page") }).joinToString("\n") + "\n\nIt runs in Blink tabs. Only install scripts you trust.")
                    .setPositiveButton("Install") { _, _ ->
                        kotlin.concurrent.thread {
                            val r = runCatching { installUserscript(a, text, url) }
                            a.runOnUiThread { toast(a, r.fold({ "Installed ${it.optString("name")}. Reload a page to use it." }, { it.message ?: "Install failed" })) }
                        }
                    }
                    .setNeutralButton("View code") { _, _ -> (a as? MainActivity)?.newTab("view-source:$url", false, Engine.BLINK) }
                    .setNegativeButton("Cancel", null).show()
            }
        }
    }

    private fun toast(a: Activity, s: String) = android.widget.Toast.makeText(a, s, android.widget.Toast.LENGTH_LONG).show()

    // =====================================================================================
    // Gecko: Firefox add-ons
    // =====================================================================================

    /** Each add-on's toolbar action (browser or page action), for the F menu. */
    val actions = LinkedHashMap<String, Pair<WebExtension, WebExtension.Action>>()
    private var geckoReady = false

    private fun isOurs(e: WebExtension) = e.isBuiltIn || e.id == "gecko-ext@firmament"

    /** Called once the Gecko runtime exists: prompts, action delegates for installed add-ons. */
    fun setupGecko(ctx: Context) {
        if (geckoReady) return; geckoReady = true
        val c = GeckoTab.runtime(ctx).webExtensionController
        c.promptDelegate = object : WebExtensionController.PromptDelegate {
            override fun onInstallPromptRequest(ext: WebExtension, permissions: Array<String>, origins: Array<String>, data: Array<String>): GeckoResult<WebExtension.PermissionPromptResponse> {
                val r = GeckoResult<WebExtension.PermissionPromptResponse>()
                val a = top ?: return GeckoResult.fromValue(WebExtension.PermissionPromptResponse(false, false, false))
                val perms = (permissions.toList() + origins.toList()).filter { it.isNotBlank() }
                AlertDialog.Builder(a).setTitle("Add ${ext.metaData.name ?: ext.id}?")
                    .setMessage("Firefox add-on for Gecko tabs.\n\n" + (if (perms.isEmpty()) "It asks for no special permissions." else "It can:\n• " + perms.joinToString("\n• ") { describe(it) }))
                    .setPositiveButton("Add") { _, _ -> r.complete(WebExtension.PermissionPromptResponse(true, false, false)) }
                    .setNegativeButton("Cancel") { _, _ -> r.complete(WebExtension.PermissionPromptResponse(false, false, false)) }
                    .setOnCancelListener { r.complete(WebExtension.PermissionPromptResponse(false, false, false)) }
                    .show()
                return r
            }
            override fun onUpdatePrompt(ext: WebExtension, p: Array<String>, o: Array<String>, d: Array<String>): GeckoResult<AllowOrDeny> = GeckoResult.fromValue(AllowOrDeny.ALLOW)
            override fun onOptionalPrompt(ext: WebExtension, p: Array<String>, o: Array<String>, d: Array<String>): GeckoResult<AllowOrDeny> {
                val r = GeckoResult<AllowOrDeny>(); val a = top ?: return GeckoResult.fromValue(AllowOrDeny.DENY)
                AlertDialog.Builder(a).setTitle("${ext.metaData.name ?: ext.id} asks for more access")
                    .setMessage("• " + (p.toList() + o.toList()).joinToString("\n• ") { describe(it) })
                    .setPositiveButton("Allow") { _, _ -> r.complete(AllowOrDeny.ALLOW) }
                    .setNegativeButton("Deny") { _, _ -> r.complete(AllowOrDeny.DENY) }
                    .setOnCancelListener { r.complete(AllowOrDeny.DENY) }.show()
                return r
            }
        }
        c.list().accept({ list -> list?.filter { !isOurs(it) }?.forEach { watch(it) } }, { })
    }

    private fun describe(p: String) = when (p) {
        "<all_urls>", "*://*/*" -> "read and change all websites"
        "tabs" -> "see your tabs"; "storage", "unlimitedStorage" -> "store data"; "cookies" -> "read and change cookies"
        "webRequest", "webRequestBlocking" -> "watch and block page requests"; "downloads" -> "manage downloads"
        "history" -> "read your history"; "bookmarks" -> "read and change bookmarks"; "clipboardWrite" -> "write to the clipboard"
        "notifications" -> "show notifications"; "activeTab" -> "use the tab you're on when you tap it"
        else -> p
    }

    /** Track an add-on's toolbar action and show its popup when tapped. */
    fun watch(ext: WebExtension) {
        runCatching { ext.tabDelegate = tabDelegate }
        runCatching { ext.setDownloadDelegate(downloadDelegate) }
        ext.setActionDelegate(object : WebExtension.ActionDelegate {
            override fun onBrowserAction(e: WebExtension, s: GeckoSession?, action: WebExtension.Action) { if (s == null) actions[e.id] = e to action }
            override fun onPageAction(e: WebExtension, s: GeckoSession?, action: WebExtension.Action) { if (s == null && !actions.containsKey(e.id)) actions[e.id] = e to action }
            override fun onTogglePopup(e: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? = popup(e)
            override fun onOpenPopup(e: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? = popup(e)
        })
    }

    /**
     * Add-ons that save files (downloads.download: Video DownloadHelper and the like): Android's
     * download manager fetches them into Downloads, with the add-on's request headers.
     */
    private var nextDownload = 1
    private val downloadDelegate = object : WebExtension.DownloadDelegate {
        override fun onDownload(source: WebExtension, request: WebExtension.DownloadRequest): GeckoResult<WebExtension.DownloadInitData>? {
            val ctx = top ?: return null
            val url = request.request.uri
            val name = (request.filename?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: android.webkit.URLUtil.guessFileName(url, null, null)).replace(Regex("[\\\\/:*?\"<>|]"), "_")
            val result = GeckoResult<WebExtension.DownloadInitData>()
            val id = nextDownload++
            ctx.runOnUiThread {
                runCatching {
                    if (url.startsWith("data:")) {
                        val bytes = android.util.Base64.decode(url.substringAfter(","), android.util.Base64.DEFAULT)
                        val f = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), name)
                        f.writeBytes(bytes)
                    } else {
                        require(url.startsWith("http")) { "This add-on tried to save a page-made file (blob:), which Android can't download." }
                        val r = android.app.DownloadManager.Request(android.net.Uri.parse(url)).setTitle(name)
                            .setDescription("From ${source.metaData.name ?: "an add-on"}")
                            .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                            .setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, name)
                        request.request.headers.forEach { (k, v) -> if (!k.equals("host", true)) runCatching { r.addRequestHeader(k, v) } }
                        if (request.request.headers.keys.none { it.equals("user-agent", true) })
                            r.addRequestHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:${org.mozilla.geckoview.BuildConfig.MOZILLA_VERSION.substringBefore('.')}.0) Gecko/20100101 Firefox/${org.mozilla.geckoview.BuildConfig.MOZILLA_VERSION.substringBefore('.')}.0")
                        (ctx.getSystemService(Context.DOWNLOAD_SERVICE) as android.app.DownloadManager).enqueue(r)
                    }
                    val dl = GeckoTab.runtime(ctx).webExtensionController.createDownload(id)
                    val now = System.currentTimeMillis()
                    val info = object : WebExtension.Download.Info {
                        override fun filename() = name
                        override fun startTime() = now
                        override fun state() = WebExtension.Download.STATE_IN_PROGRESS
                        override fun fileExists() = false
                    }
                    ctx.notice("Downloading $name (see your notifications)")
                    result.complete(WebExtension.DownloadInitData(dl, info))
                }.onFailure { e -> ctx.notice("Couldn't download: ${e.message}", true); result.completeExceptionally(e) }
            }
            return result
        }
    }

    /** Add-ons that open tabs (tabs.create, the options page) get real Gecko tabs. */
    private val tabDelegate = object : WebExtension.TabDelegate {
        override fun onNewTab(source: WebExtension, details: WebExtension.CreateTabDetails): GeckoResult<GeckoSession>? {
            val m = MainActivity.instance ?: return null
            return GeckoResult.fromValue(m.newExtensionTab().geckoSession)
        }
        override fun onOpenOptionsPage(source: WebExtension) {
            val u = source.metaData.optionsPageUrl ?: return
            MainActivity.instance?.let { m -> m.runOnUiThread { m.newTab(u, false, Engine.GECKO) } }
        }
    }

    private fun popup(e: WebExtension): GeckoResult<GeckoSession>? {
        val a = top ?: return null
        val s = GeckoSession(); s.open(GeckoTab.runtime(a))
        val gv = GeckoView(a); gv.setSession(s)
        val h = (a.resources.displayMetrics.heightPixels * 0.6).toInt()
        gv.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h)
        AlertDialog.Builder(a).setTitle(e.metaData.name ?: e.id).setView(gv)
            .setPositiveButton("Close", null).setOnDismissListener { s.close() }.show()
        return GeckoResult.fromValue(s)
    }

    fun geckoInstall(ctx: Context, uri: String, method: String?, done: (String) -> Unit) {
        setupGecko(ctx)
        GeckoTab.runtime(ctx).webExtensionController.install(uri, method).accept(
            { e -> if (e != null) { watch(e); done("Added ${e.metaData.name ?: e.id}") } else done("Not installed") },
            { err -> done(cleanError(err)) })
    }
    fun cleanError(t: Throwable?): String {
        val m = t?.message ?: t?.toString() ?: "Failed"
        return when {
            m.contains("ERROR_USER_CANCELED", true) || m.contains("canceled", true) -> "Cancelled"
            m.contains("SIGNEDSTATE", true) || m.contains("signature", true) || m.contains("ERROR_CORRUPT_FILE", true) -> "This add-on isn't signed by Mozilla, so Firefox won't install it"
            m.contains("INCOMPATIBLE", true) -> "This add-on doesn't support Firefox for Android"
            m.contains("NETWORK", true) -> "Couldn't download the add-on"
            else -> m
        }
    }

    fun geckoList(ctx: Context, done: (JSONArray) -> Unit) {
        setupGecko(ctx)
        GeckoTab.runtime(ctx).webExtensionController.list().accept({ list ->
            done(JSONArray((list ?: emptyList()).filter { !isOurs(it) }.map { e ->
                JSONObject().put("id", e.id).put("name", e.metaData.name ?: e.id).put("version", e.metaData.version)
                    .put("description", e.metaData.description ?: "").put("enabled", e.metaData.enabled)
                    .put("options", e.metaData.optionsPageUrl ?: "").put("homepage", e.metaData.homepageUrl ?: "")
                    .put("action", actions.containsKey(e.id))
            }))
        }, { done(JSONArray()) })
    }
    private fun find(ctx: Context, id: String, f: (WebExtension) -> Unit, missing: () -> Unit) =
        GeckoTab.runtime(ctx).webExtensionController.list().accept({ l -> l?.firstOrNull { it.id == id }?.let(f) ?: missing() }, { missing() })

    fun geckoEnable(ctx: Context, id: String, on: Boolean, done: (String) -> Unit) = find(ctx, id, { e ->
        val c = GeckoTab.runtime(ctx).webExtensionController
        (if (on) c.enable(e, WebExtensionController.EnableSource.USER) else c.disable(e, WebExtensionController.EnableSource.USER))
            .accept({ x -> if (x != null && on) watch(x); if (!on) actions.remove(id); done(if (on) "Turned on" else "Turned off") }, { err -> done(cleanError(err)) })
    }, { done("Not found") })

    fun geckoUninstall(ctx: Context, id: String, done: (String) -> Unit) = find(ctx, id, { e ->
        GeckoTab.runtime(ctx).webExtensionController.uninstall(e).accept({ actions.remove(id); done("Removed") }, { err -> done(cleanError(err)) })
    }, { done("Not found") })
}
