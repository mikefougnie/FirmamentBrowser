package com.firmament.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Chrome extensions' own pages in Blink: popup, options, new-tab and game pages, and the
 * background page / service worker. Each extension gets its own secure origin
 * (https://cx-….ext.firmament), served from its files, with a chrome.* layer
 * (shared/chrome-ext.js) backed by [Bridge]. Messages between its pages and its background
 * page are passed through here.
 */
object ChromeExt {
    private const val SUFFIX = ".ext.firmament"
    fun host(id: String) = id.replace('_', '-') + SUFFIX
    fun origin(id: String) = "https://" + host(id)
    fun idOf(host: String?): String? = host?.takeIf { it.endsWith(SUFFIX) }?.removeSuffix(SUFFIX)?.replace('-', '_')
    fun isExtUrl(u: String?) = u != null && idOf(runCatching { Uri.parse(u).host }.getOrNull()) != null

    private val MIME = mapOf("html" to "text/html", "htm" to "text/html", "js" to "text/javascript", "mjs" to "text/javascript", "css" to "text/css",
        "json" to "application/json", "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif", "svg" to "image/svg+xml",
        "webp" to "image/webp", "ico" to "image/x-icon", "woff" to "font/woff", "woff2" to "font/woff2", "ttf" to "font/ttf", "otf" to "font/otf",
        "mp3" to "audio/mpeg", "ogg" to "audio/ogg", "wav" to "audio/wav", "mp4" to "video/mp4", "webm" to "video/webm", "wasm" to "application/wasm",
        "txt" to "text/plain", "xml" to "application/xml", "glb" to "model/gltf-binary", "gltf" to "model/gltf+json", "data" to "application/octet-stream")

    private fun bootScript(ctx: Context, id: String, isBackground: Boolean): String {
        val d = Extensions.extDir(ctx, id)
        val manifest = runCatching { JSONObject(File(d, "manifest.json").readText().replace("﻿", "")) }.getOrDefault(JSONObject())
        val messages = runCatching { JSONObject(File(d, "__messages.json").readText()) }.getOrDefault(JSONObject())
        val x = JSONObject().put("id", id).put("origin", origin(id)).put("manifest", manifest).put("messages", messages)
            .put("isBackground", isBackground).put("isTab", !isBackground)
        return "window.__FM_EXT=$x;\n" + asset(ctx, "shared/chrome-ext.js")
    }

    /** Answer a request to an extension origin, or null if it isn't one. */
    fun serve(ctx: Context, url: Uri): WebResourceResponse? {
        val id = idOf(url.host) ?: return null
        val path = (url.path ?: "/").trimStart('/').ifEmpty { "index.html" }
        val headers = mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-cache")
        fun res(type: String, bytes: ByteArray, code: Int = 200) = WebResourceResponse(type, "utf-8", code, if (code == 200) "OK" else "Not Found", headers, ByteArrayInputStream(bytes))
        if (path == "__fm/chrome.js") return res("text/javascript", bootScript(ctx, id, url.getQueryParameter("bg") == "1").toByteArray())
        if (path == "__fm/background.html") return res("text/html", backgroundHtml(ctx, id).toByteArray())
        val dir = Extensions.extDir(ctx, id)
        val f = File(dir, Uri.decode(path))
        if (!f.canonicalPath.startsWith(dir.canonicalPath) || !f.isFile) return res("text/plain", "Not found".toByteArray(), 404)
        val ext = f.extension.lowercase()
        val type = MIME[ext] ?: "application/octet-stream"
        if (ext == "html" || ext == "htm") {
            // The chrome.* layer goes in before the page's own scripts.
            val html = f.readText()
            val tag = "<script src=\"/__fm/chrome.js\"></script>"
            val i = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(html)?.range?.last?.plus(1)
                ?: Regex("<html[^>]*>", RegexOption.IGNORE_CASE).find(html)?.range?.last?.plus(1) ?: 0
            return res(type, (html.substring(0, i) + tag + html.substring(i)).toByteArray())
        }
        return res(type, f.readBytes())
    }

    /** The page that runs an extension's background scripts or service worker. */
    private fun backgroundHtml(ctx: Context, id: String): String {
        val p = Extensions.chromeItem(ctx, id)?.optJSONObject("pages") ?: JSONObject()
        if (p.optString("bgPage").isNotBlank()) return "<!doctype html><meta http-equiv=refresh content=\"0;url=/${p.optString("bgPage")}\">"
        val sb = StringBuilder("<!doctype html><html><head><script src=\"/__fm/chrome.js?bg=1\"></script><script>\n")
        // Service-worker globals, so a worker script runs as a page.
        sb.append("""self.importScripts=function(){for(var i=0;i<arguments.length;i++){var x=new XMLHttpRequest();x.open('GET',new URL(arguments[i],location.origin+'/').href,false);x.send();(0,eval)(x.responseText+'\n//# sourceURL='+arguments[i]);}};
self.skipWaiting=function(){return Promise.resolve();};self.clients={matchAll:function(){return Promise.resolve([]);},claim:function(){return Promise.resolve();},openWindow:function(u){return chrome.tabs.create({url:u});}};
self.registration={showNotification:function(t,o){chrome.notifications.create({title:t,message:(o&&o.body)||''});return Promise.resolve();},scope:location.origin+'/'};
</script>""")
        val worker = p.optString("bgWorker")
        if (worker.isNotBlank()) sb.append("<script ${if (p.optBoolean("bgModule")) "type=\"module\" " else ""}src=\"/${worker.trimStart('/')}\"></script>")
        val scripts = p.optJSONArray("bgScripts") ?: JSONArray()
        for (i in 0 until scripts.length()) sb.append("<script src=\"/${scripts.getString(i).trimStart('/')}\"></script>")
        sb.append("<script>setTimeout(function(){var k='__fm_installed';var first=!localStorage.getItem(k);localStorage.setItem(k,'1');" +
            "chrome.runtime.onInstalled._fire({reason:first?'install':'update'});chrome.runtime.onStartup._fire();window.__fmBgReady=true;},0);</script></head><body></body></html>")
        return sb.toString()
    }

    // ---------------- storage ----------------
    private val lock = Any()
    private fun storeFile(ctx: Context, id: String, area: String) = File(Extensions.extDir(ctx, id), "__storage_${area.filter { it.isLetter() }}.json")
    fun storageGet(ctx: Context, id: String, area: String): String = synchronized(lock) { storeFile(ctx, id, area).takeIf { it.exists() }?.readText() ?: "{}" }
    /** Merge [json] in; returns the changes {key: {oldValue, newValue}}. */
    fun storageSet(ctx: Context, id: String, area: String, json: String): String = synchronized(lock) {
        val f = storeFile(ctx, id, area); val cur = runCatching { JSONObject(f.readText()) }.getOrDefault(JSONObject())
        val add = JSONObject(json); val ch = JSONObject()
        add.keys().forEach { k -> val old = cur.opt(k); val nv = add.get(k); ch.put(k, JSONObject().apply { if (old != null) put("oldValue", old); put("newValue", nv) }); cur.put(k, nv) }
        f.writeText(cur.toString()); ch.toString()
    }
    fun storageRemove(ctx: Context, id: String, area: String, keys: String) = synchronized(lock) {
        val f = storeFile(ctx, id, area); val cur = runCatching { JSONObject(f.readText()) }.getOrDefault(JSONObject())
        val a = JSONArray(keys); for (i in 0 until a.length()) cur.remove(a.getString(i)); f.writeText(cur.toString())
    }
    fun storageClear(ctx: Context, id: String, area: String) = synchronized(lock) { storeFile(ctx, id, area).delete() }

    // ---------------- background pages and messages ----------------
    private val backgrounds = ConcurrentHashMap<String, WebView>()
    private val ready = ConcurrentHashMap<String, Boolean>()
    private val waiting = ConcurrentHashMap<String, MutableList<(WebView) -> Unit>>()
    private val pending = ConcurrentHashMap<String, Pair<WebView, String>>()
    private var seq = 0

    fun hasBackground(ctx: Context, id: String): Boolean {
        val p = Extensions.chromeItem(ctx, id)?.optJSONObject("pages") ?: return false
        return p.optString("bgWorker").isNotBlank() || p.optString("bgPage").isNotBlank() || (p.optJSONArray("bgScripts")?.length() ?: 0) > 0
    }

    /** Run [then] with the extension's background page, starting it if needed. */
    @SuppressLint("SetJavaScriptEnabled")
    fun withBackground(a: Activity, id: String, then: (WebView) -> Unit) = a.runOnUiThread {
        backgrounds[id]?.let { w -> if (ready[id] == true) then(w) else waiting.getOrPut(id) { mutableListOf() } += then; return@runOnUiThread }
        val w = WebView(a.applicationContext)
        w.settings.javaScriptEnabled = true; w.settings.domStorageEnabled = true
        w.settings.allowFileAccess = false
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest) = serve(a, r.url)
            override fun onPageFinished(v: WebView, u: String) {
                v.postDelayed({
                    ready[id] = true
                    waiting.remove(id)?.forEach { it(v) }
                }, 150)
            }
        }
        w.addJavascriptInterface(Bridge(a, w) { id }, "FmExt")
        backgrounds[id] = w
        waiting.getOrPut(id) { mutableListOf() } += then
        w.loadUrl(origin(id) + "/__fm/background.html")
    }

    fun stop(id: String) { backgrounds.remove(id)?.let { w -> w.post { w.destroy() } }; ready.remove(id); waiting.remove(id) }

    private fun activeTabJson(): String {
        val t = MainActivity.instance?.tab()
        return JSONObject().put("id", 1).put("index", 0).put("windowId", 1).put("active", true).put("highlighted", true)
            .put("url", t?.url ?: "").put("title", t?.title ?: "").put("incognito", t?.isPrivate == true).toString()
    }

    /** The toolbar button: popup, else the background's action.onClicked, else its own page. */
    fun action(a: Activity, id: String) {
        val item = Extensions.chromeItem(a, id) ?: return
        val p = item.optJSONObject("pages") ?: JSONObject()
        val popup = popupOverride[id] ?: p.optString("popup")
        when {
            popup.isNotBlank() -> showPopup(a, id, popup, item.optString("name"))
            hasBackground(a, id) -> withBackground(a, id) { w ->
                w.evaluateJavascript("window.__fmActionClicked?__fmActionClicked(${JSONObject.quote(activeTabJson())}):0") { n ->
                    if (n == "0" || n == "null") openOwnPage(a, id, p)
                }
            }
            else -> openOwnPage(a, id, p)
        }
    }

    private fun openOwnPage(a: Activity, id: String, p: JSONObject) {
        val page = p.optString("newtab").ifBlank { p.optString("options") }.ifBlank { if (File(Extensions.extDir(a, id), "index.html").isFile) "index.html" else "" }
        if (page.isBlank()) { a.notice("This extension has nothing to show here. It works through its page scripts on the sites it supports."); return }
        openTab(origin(id) + "/" + page.trimStart('/'))
    }

    fun openTab(url: String) { MainActivity.instance?.let { m -> m.runOnUiThread { m.newTab(url, false, Engine.BLINK) } } }

    private val popupOverride = ConcurrentHashMap<String, String>()

    @SuppressLint("SetJavaScriptEnabled")
    fun showPopup(a: Activity, id: String, page: String, name: String) = a.runOnUiThread {
        val w = WebView(a)
        w.settings.javaScriptEnabled = true; w.settings.domStorageEnabled = true
        w.setBackgroundColor(Breeze.pal(a).view)
        var dlg: AlertDialog? = null
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest) = serve(a, r.url)
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (idOf(r.url.host) == id) return false
                openTab(r.url.toString()); dlg?.dismiss(); return true      // links open in tabs, as in Chrome
            }
        }
        w.webChromeClient = object : android.webkit.WebChromeClient() { override fun onCloseWindow(window: WebView) { dlg?.dismiss() } }
        w.settings.setSupportMultipleWindows(false)
        w.addJavascriptInterface(Bridge(a, w) { id }.also { it.onClose = { dlg?.dismiss() } }, "FmExt")
        w.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (a.resources.displayMetrics.heightPixels * 0.62).toInt())
        w.loadUrl(origin(id) + "/" + page.trimStart('/'))
        dlg = AlertDialog.Builder(a).setTitle(name).setView(w).setPositiveButton("Close", null).setOnDismissListener { w.destroy() }.show()
    }

    /**
     * window.FmExt for an extension's pages. [idOf] says which extension the WebView is showing
     * right now (null = not an extension page: every call is refused).
     */
    class Bridge(private val a: Activity, private val view: WebView, private val idOf: () -> String?) {
        var onClose: (() -> Unit)? = null
        private fun id(): String? = idOf()
        private fun js(w: WebView, code: String) = w.post { runCatching { w.evaluateJavascript(code, null) } }

        @JavascriptInterface fun storageGet(area: String): String = id()?.let { storageGet(a, it, area) } ?: "{}"
        @JavascriptInterface fun storageSet(area: String, json: String): String = id()?.let { runCatching { storageSet(a, it, area, json) }.getOrDefault("{}") } ?: "{}"
        @JavascriptInterface fun storageRemove(area: String, keys: String) { id()?.let { runCatching { storageRemove(a, it, area, keys) } } }
        @JavascriptInterface fun storageClear(area: String) { id()?.let { storageClear(a, it, area) } }
        @JavascriptInterface fun activeTab(): String = if (id() == null) "{}" else activeTabJson()
        @JavascriptInterface fun tabsCreate(url: String, active: Boolean): String {
            if (id() == null) return "{}"
            openTab(url); onClose?.let { c -> a.runOnUiThread { c() } }
            return JSONObject().put("id", 2).put("url", url).put("active", active).toString()
        }
        @JavascriptInterface fun tabsUpdate(url: String) { if (id() != null) MainActivity.instance?.let { m -> m.runOnUiThread { m.tab()?.load(url) } } }
        @JavascriptInterface fun openOptions() {
            val i = id() ?: return
            val o = Extensions.chromeItem(a, i)?.optJSONObject("pages")?.optString("options") ?: return
            if (o.isNotBlank()) openTab(origin(i) + "/" + o.trimStart('/'))
        }
        @JavascriptInterface fun notify(title: String, message: String) {
            val i = id() ?: return
            Notifier.show(a, "", "", Extensions.chromeItem(a, i)?.optString("name") ?: "Extension", title, message, "")
        }
        @JavascriptInterface fun setPopup(page: String) { id()?.let { i -> if (page.isBlank()) popupOverride.remove(i) else popupOverride[i] = page } }
        @JavascriptInterface fun openPopup() { id()?.let { i -> action(a, i) } }
        /** A page sends a message: deliver it to the background page; the answer comes back via [reply]. */
        @JavascriptInterface fun sendMessage(json: String, replyId: String) {
            val i = id() ?: return
            if (!hasBackground(a, i) || backgrounds[i] === view) { js(view, "window.__fmReply&&__fmReply(${JSONObject.quote(replyId)},null)"); return }
            val token = "t" + (++seq)
            pending[token] = view to replyId
            val sender = JSONObject().put("id", i).put("url", view.url ?: "").put("origin", origin(i)).toString()
            withBackground(a, i) { bg -> bg.evaluateJavascript("window.__fmDeliver&&__fmDeliver(${JSONObject.quote(json)},${JSONObject.quote(token)},${JSONObject.quote(sender)})", null) }
        }
        @JavascriptInterface fun reply(token: String, json: String) {
            val (w, replyId) = pending.remove(token) ?: return
            js(w, "window.__fmReply&&__fmReply(${JSONObject.quote(replyId)},${JSONObject.quote(json)})")
        }
    }
}
