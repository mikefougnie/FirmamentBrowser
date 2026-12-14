package com.firmament.browser

import android.webkit.JavascriptInterface
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Feeds: an RSS / Atom reader. Subscriptions and recent items are kept in the app's files. */
class FeedsTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "feeds/index.html"
    override fun bridge(): Any = FeedsBridge()

    private val file get() = File(filesDir, "feeds.json")

    inner class FeedsBridge : BaseBridge() {
        @JavascriptInterface fun load(): String = runCatching { DefaultFeeds.ensure(filesDir) }.getOrDefault("{\"feeds\":[]}")
        @JavascriptInterface fun store(json: String): Boolean = runCatching {
            val tmp = File(filesDir, "feeds.json.tmp"); tmp.writeText(json); tmp.renameTo(file)
        }.getOrDefault(false)
        /** What to do on opening (e.g. "add=<url>" from the menu's Subscribe). */
        @JavascriptInterface fun startWith(): String = intent.getStringExtra("topic") ?: ""

        /** GET a URL (following redirects); value = {status, url, type, body}. */
        @JavascriptInterface fun fetch(url: String, cb: String) = async(cb) {
            var u = url; var hops = 0
            while (true) {
                val c = URL(u).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false; c.connectTimeout = 12000; c.readTimeout = 20000
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 Firmament")
                c.setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml;q=0.9, text/xml;q=0.9, text/html;q=0.8, */*;q=0.5")
                val code = c.responseCode
                if (code in 300..399 && hops++ < 8 && c.getHeaderField("Location") != null) { u = URL(URL(u), c.getHeaderField("Location")).toString(); c.disconnect(); continue }
                val stream = if (code >= 400) c.errorStream else c.inputStream
                val bytes = stream?.use { s -> val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16384); var n: Int; var total = 0
                    while (s.read(buf).also { n = it } > 0 && total < 4_000_000) { out.write(buf, 0, n); total += n }; out.toByteArray() } ?: ByteArray(0)
                val type = c.contentType ?: ""
                val cs = Regex("charset=([\\w-]+)", RegexOption.IGNORE_CASE).find(type)?.groupValues?.get(1)
                    ?: Regex("encoding=[\"']([\\w-]+)", RegexOption.IGNORE_CASE).find(String(bytes, 0, minOf(200, bytes.size), Charsets.ISO_8859_1))?.groupValues?.get(1)
                val text = runCatching { String(bytes, charset(cs ?: "UTF-8")) }.getOrElse { String(bytes, Charsets.UTF_8) }
                return@async JSONObject().put("status", code).put("url", u).put("type", type).put("body", text)
            }
            @Suppress("UNREACHABLE_CODE") JSONObject()
        }
        @JavascriptInterface fun openUrl(url: String) = runOnUiThread {
            MainActivity.instance?.let { m -> m.runOnUiThread { m.newTab(url, false) } }; finish()
        }
    }
}

/** The old way in: opens the tab. */
class FeedsActivity : ToolActivity("feeds")
