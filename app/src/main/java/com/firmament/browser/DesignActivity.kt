package com.firmament.browser

import android.util.Base64
import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Design Tools: CSS generators, images & favicons, social/SEO preview, code checks, fonts, icons. */
class DesignTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    companion object {
        @Volatile var pendingAudit = ""
        @Volatile var pendingShot: android.graphics.Bitmap? = null
        @Volatile var pendingShotScale = 1f
        @Volatile var pendingShotUrl = ""
    }
    override val page = "design/index.html"
    override fun bridge(): Any = DesignBridge()

    inner class DesignBridge : BaseBridge() {
        /** Pick images from the phone; value = [{name, type, data (data: URL)}]. */
        @JavascriptInterface fun pickImages(multi: Boolean, cb: String) = runOnUiThread {
            pickMany(arrayOf("image/*")) { uris ->
                if (uris.isEmpty()) return@pickMany cancelled(cb)
                async(cb) {
                    JSONArray((if (multi) uris else uris.take(1)).map { u ->
                        val type = contentResolver.getType(u) ?: "image/png"
                        val b = contentResolver.openInputStream(u)!!.use { it.readBytes() }
                        JSONObject().put("name", nameOf(u)).put("type", type).put("size", b.size)
                            .put("data", "data:$type;base64," + Base64.encodeToString(b, Base64.NO_WRAP))
                    })
                }
            }
        }
        /** Save bytes (base64) to a file the user picks. */
        @JavascriptInterface fun saveBytes(name: String, base64: String, cb: String) = runOnUiThread {
            saveAs(name) { u ->
                if (u == null) cancelled(cb)
                else async(cb) { contentResolver.openOutputStream(u)!!.use { it.write(Base64.decode(base64, Base64.DEFAULT)) }; "Saved $name" }
            }
        }
        /** Sites in /www, for "save into a site". */
        @JavascriptInterface fun sites(): String = runCatching { JSONArray(DevServer.projects()).toString() }.getOrDefault("[]")
        /** Write bytes (base64) into /www/<site>/<rel>, making folders. */
        @JavascriptInterface fun saveToSite(site: String, rel: String, base64: String): String = runCatching {
            val f = DevServer.projectFile(site, rel); f.parentFile?.mkdirs(); f.writeBytes(Base64.decode(base64, Base64.DEFAULT)); "Saved /www/$site/$rel"
        }.getOrElse { it.message ?: "Couldn't save" }

        /**
         * Fetch a URL without the browser's cross-site limits (for previews and link checks).
         * value = {status, url, type, headers, body (text, up to 3 MB), ms}
         */
        @JavascriptInterface fun fetchUrl(url: String, method: String, cb: String) = async(cb) {
            val t0 = System.currentTimeMillis()
            var u = url; var hops = 0
            while (true) {
                val c = URL(u).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false; c.connectTimeout = 12000; c.readTimeout = 20000
                c.requestMethod = method.ifBlank { "GET" }
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 Firmament")
                c.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                val code = runCatching { c.responseCode }.getOrElse { e -> return@async JSONObject().put("status", 0).put("url", u).put("error", e.message ?: e.toString()).put("ms", System.currentTimeMillis() - t0) }
                if (code in 300..399 && hops++ < 8 && c.getHeaderField("Location") != null) { u = URL(URL(u), c.getHeaderField("Location")).toString(); c.disconnect(); continue }
                val h = JSONObject(); c.headerFields.forEach { (k, v) -> if (k != null) h.put(k.lowercase(), v.joinToString(", ")) }
                val body = if (method.equals("HEAD", true)) "" else runCatching {
                    (if (code >= 400) c.errorStream else c.inputStream)?.use { s -> val b = s.readNBytes(3_000_000); String(b, Charsets.UTF_8) } ?: ""
                }.getOrDefault("")
                return@async JSONObject().put("status", code).put("url", u).put("type", c.contentType ?: "").put("headers", h)
                    .put("body", body).put("ms", System.currentTimeMillis() - t0)
            }
            @Suppress("UNREACHABLE_CODE") null
        }
        /** POST text to a URL (the W3C validators); value = {status, body}. */
        @JavascriptInterface fun postText(url: String, contentType: String, body: String, cb: String) = async(cb) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 30000
            c.setRequestProperty("Content-Type", contentType); c.setRequestProperty("User-Agent", "Firmament (Android) validator client")
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            JSONObject().put("status", code).put("body", ((if (code >= 400) c.errorStream else c.inputStream)?.use { String(it.readBytes()) }) ?: "")
        }
        /** GET a URL as bytes; value = {status, url, type, base64}. For fonts and images. */
        @JavascriptInterface fun fetchBytes(url: String, cb: String) = async(cb) {
            var u = url; var hops = 0
            while (true) {
                val c = URL(u).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false; c.connectTimeout = 12000; c.readTimeout = 30000
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
                val code = c.responseCode
                if (code in 300..399 && hops++ < 8 && c.getHeaderField("Location") != null) { u = URL(URL(u), c.getHeaderField("Location")).toString(); c.disconnect(); continue }
                val b = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readNBytes(20_000_000) } ?: ByteArray(0)
                return@async JSONObject().put("status", code).put("url", u).put("type", c.contentType ?: "").put("base64", Base64.encodeToString(b, Base64.NO_WRAP))
            }
            @Suppress("UNREACHABLE_CODE") null
        }

        /** The page audit result handed over from the browser ("" if none). */
        @JavascriptInterface fun auditResult(): String = pendingAudit
        /** Close and audit the browser's page again. */
        @JavascriptInterface fun auditAgain() = runOnUiThread { finish(); MainActivity.instance?.let { m -> m.runOnUiThread { m.auditPage() } } }

        /** The browser page's screenshot for Measure: {data, density, url, title} ("" if none). */
        @JavascriptInterface fun pageShot(): String {
            val b = pendingShot ?: return ""
            val out = java.io.ByteArrayOutputStream(); b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            return JSONObject().put("data", "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
                .put("density", pendingShotScale.toDouble()).put("url", pendingShotUrl).toString()
        }
        @JavascriptInterface fun measureAgain() = runOnUiThread { finish(); MainActivity.instance?.let { m -> m.runOnUiThread { m.measurePage() } } }

        /**
         * Screenshots of [url] at several screen sizes. [devices] = [{name, w, h, mobile}] in CSS px.
         * Each is drawn by its own hidden WebView at 1 CSS px = 1 pixel; value = [{name, w, h, data}].
         */
        @JavascriptInterface fun deviceShots(url: String, devices: String, cb: String) = runOnUiThread {
            val list = runCatching { JSONArray(devices) }.getOrNull() ?: return@runOnUiThread
            val results = JSONArray()
            val root = web.parent as android.widget.FrameLayout
            fun finishAll() = async(cb) { results }
            fun shoot(i: Int) {
                if (i >= list.length()) { finishAll(); return }
                val d = list.getJSONObject(i)
                val w = d.getInt("w"); val h = d.getInt("h"); val mobile = d.optBoolean("mobile")
                val v = android.webkit.WebView(this@DesignTool)
                v.settings.javaScriptEnabled = true; v.settings.domStorageEnabled = true
                v.settings.useWideViewPort = true; v.settings.loadWithOverviewMode = false
                v.settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                v.settings.userAgentString = if (mobile) "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                    else "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                v.setInitialScale(100)
                v.isVerticalScrollBarEnabled = false; v.isHorizontalScrollBarEnabled = false
                root.addView(v, 0, android.widget.FrameLayout.LayoutParams(w, h))   // under the tool page, out of sight
                var done = false
                fun capture() {
                    if (done) return; done = true
                    runCatching {
                        val b = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                        v.draw(android.graphics.Canvas(b))
                        val out = java.io.ByteArrayOutputStream(); b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, out)
                        results.put(JSONObject().put("name", d.optString("name")).put("w", w).put("h", h)
                            .put("data", "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)))
                    }
                    root.removeView(v); v.destroy()
                    shoot(i + 1)
                }
                v.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageFinished(view: android.webkit.WebView, u: String) { view.postDelayed({ capture() }, 1500) }
                }
                v.postDelayed({ capture() }, 20000)   // give up waiting after 20 s
                v.loadUrl(url)
            }
            shoot(0)
        }

        /** Open a URL in a browser tab. */
        @JavascriptInterface fun openUrl(url: String) = runOnUiThread {
            MainActivity.instance?.let { m -> m.runOnUiThread { m.newTab(url, false) } }; finish()
        }
    }
}

/** The old way in: opens the tab. */
class DesignActivity : ToolActivity("design")
