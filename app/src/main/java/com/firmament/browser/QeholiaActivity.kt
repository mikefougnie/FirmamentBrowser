package com.firmament.browser

import android.webkit.JavascriptInterface
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Qeholia Chat (firmament://chat): fellowships, channels, friends and messages on God's Kingdom, Now!
 * It talks to the Qeholia API (/firmament/api.php) with the session the Account page keeps.
 * This page never asks for a password: signing in is on firmament://account.
 */
class QeholiaTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "qeholia/index.html"
    override fun bridge(): Any = QeholiaBridge()

    inner class QeholiaBridge : BaseBridge() {
        /** True when an account session is stored on this phone. */
        @JavascriptInterface fun signedIn(): Boolean = session().isNotEmpty()

        /** Open the Account page, where the user signs in. */
        @JavascriptInterface fun openAccount() {
            MainActivity.instance?.let { m -> m.runOnUiThread { m.openFirmament("firmament://account") } }
        }

        /**
         * One Qeholia API call. [json] = {"get": {...}} for a read, or {"post": {...}} for a write
         * (the form fields, including "a" and the csrf token from the "me" call).
         * value = the API's JSON reply as text.
         */
        @JavascriptInterface fun call(json: String, cb: String) = async(cb) {
            val req = JSONObject(json)
            val jar = session()
            if (jar.isEmpty()) return@async JSONObject().put("ok", false).put("error", "Sign in on the Account page to use Qeholia Chat.").put("code", 401).toString()
            val isPost = req.has("post")
            val params = toMap(req.optJSONObject(if (isPost) "post" else "get") ?: JSONObject())
            val r = if (isPost) {
                send("POST", "$BASE/firmament/api.php", jar, form(params))
            } else {
                val qs = params.entries.joinToString("&") { enc(it.key) + "=" + enc(it.value) }
                send("GET", "$BASE/firmament/api.php" + if (qs.isEmpty()) "" else "?$qs", jar, null)
            }
            // The site may refresh its session cookie on any call; keep the newest.
            if (r.cookies.isNotEmpty()) Passwords.putBlob(this@QeholiaTool, SESSION_BLOB, merge(jar, r.cookies))
            if (r.code == 401) Passwords.putBlob(this@QeholiaTool, SESSION_BLOB, "")
            if (r.code in 300..399) {
                return@async JSONObject().put("ok", false)
                    .put("error", "The Qeholia site redirected the request (HTTP ${r.code}) instead of answering. Its address setup needs fixing.").toString()
            }
            r.body.ifBlank { JSONObject().put("ok", false).put("error", "No reply from Qeholia. Check your connection.").toString() }
        }

        /** Open a site page in a new tab. */
        @JavascriptInterface fun openSite(path: String) {
            MainActivity.instance?.let { m -> m.runOnUiThread { m.newTab("$BASE$path", false) } }
        }

        private fun session(): String = Passwords.getBlob(this@QeholiaTool, SESSION_BLOB)
    }

    companion object {
        const val BASE = "https://qeholia.org"

        /** The account session (the cookie jar) kept encrypted on this phone. Written by the Account page. */
        const val SESSION_BLOB = "qeholia-session"
        private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 Firmament"

        /** One HTTP request. Redirects are not followed, so the sign-in redirect can be read. */
        internal fun send(method: String, url: String, cookie: String, form: String?): Resp {
            val c = URL(url).openConnection() as HttpURLConnection
            c.requestMethod = method
            c.instanceFollowRedirects = false
            c.connectTimeout = 12000; c.readTimeout = 20000
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept", "application/json, text/html;q=0.9, */*;q=0.5")
            if (cookie.isNotEmpty()) c.setRequestProperty("Cookie", cookie)
            if (form != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                c.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
            }
            return try {
                val code = c.responseCode
                val stream = if (code >= 400) c.errorStream else c.inputStream
                val body = stream?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
                Resp(code, body, c.getHeaderField("Location"), c.headerFields["Set-Cookie"] ?: emptyList())
            } finally { c.disconnect() }
        }

        /** The cookie header after adding the Set-Cookie values to the stored ones. */
        internal fun merge(jar: String, setCookies: List<String>): String {
            val m = linkedMapOf<String, String>()
            jar.split("; ").filter { it.contains('=') }.forEach { m[it.substringBefore('=')] = it.substringAfter('=') }
            setCookies.forEach { sc ->
                val p = sc.substringBefore(';')
                if (p.contains('=')) m[p.substringBefore('=')] = p.substringAfter('=')
            }
            return m.entries.filter { it.value.isNotEmpty() }.joinToString("; ") { "${it.key}=${it.value}" }
        }

        internal fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        internal fun form(m: Map<String, String>) = m.entries.joinToString("&") { enc(it.key) + "=" + enc(it.value) }
        private fun toMap(o: JSONObject): Map<String, String> = o.keys().asSequence().associateWith { o.optString(it) }
    }
}

/** One HTTP reply from the Qeholia site. */
internal class Resp(val code: Int, val body: String, val location: String?, val cookies: List<String>)

/** The old way in: opens the chat tab. */
class QeholiaActivity : ToolActivity("chat") {
    // Opening Qeholia Chat reads its new messages: the menu count starts again from zero.
    override fun onResume() { super.onResume(); QeholiaWatch.clearUnread(this) }
}
