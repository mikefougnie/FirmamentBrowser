package com.firmament.browser

import android.util.Base64
import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Design Tools: CSS generators, images & favicons, social/SEO preview, code checks, fonts, icons. */
class DesignActivity : WebToolActivity() {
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
        /** Open a URL in a browser tab. */
        @JavascriptInterface fun openUrl(url: String) = runOnUiThread {
            MainActivity.instance?.let { m -> m.runOnUiThread { m.newTab(url, false) } }; finish()
        }
    }
}
