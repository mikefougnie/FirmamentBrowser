package com.firmament.browser

import android.webkit.JavascriptInterface
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Qeholia: fellowships, channels, friends and messages on God's Kingdom, Now!
 * The site's Firmament API (/firmament/api.php) reads the signed-in user from the site's
 * session cookie, so this tool signs in through the API with a board account and
 * keeps that session cookie, encrypted, between launches. The password is never stored.
 */
class QeholiaTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "qeholia/index.html"
    override fun bridge(): Any = QeholiaBridge()

    inner class QeholiaBridge : BaseBridge() {
        /** True when a session cookie is stored. */
        @JavascriptInterface fun signedIn(): Boolean = session().isNotEmpty()

        /** Sign in with the site login. value = {ok, error?}. */
        @JavascriptInterface fun signIn(username: String, password: String, cb: String) = async(cb) {
            try { loginWith(username, password) } catch (e: Exception) { JSONObject().put("ok", false).put("error", "Couldn't reach Qeholia. Check your connection and try again.") }
        }

        /** Create a board account, then sign in with it. value = {ok, error?}. The website's sign-up page is the fallback. */
        @JavascriptInterface fun register(username: String, email: String, password: String, cb: String) = async(cb) {
            try {
                val r = send("POST", "$BASE/firmament/api.php", "", form(mapOf("a" to "register", "username" to username.trim(), "email" to email.trim(), "password" to password)))
                finishSignIn(username.trim(), r)
            } catch (e: Exception) { JSONObject().put("ok", false).put("error", "Couldn't reach Qeholia. Check your connection and try again.") }
        }

        private fun loginWith(username: String, password: String): JSONObject {
            val r = send("POST", "$BASE/firmament/api.php", "", form(mapOf("a" to "login", "username" to username.trim(), "password" to password)))
            return finishSignIn(username.trim(), r)
        }

        /** Keep the session cookie the API set, once its reply says the sign-in worked. */
        private fun finishSignIn(username: String, r: Resp): JSONObject {
            if (!r.body.trimStart().startsWith("{")) {
                val title = Regex("<title>([^<]{0,120})</title>", RegexOption.IGNORE_CASE).find(r.body)?.groupValues?.get(1)?.trim()
                return JSONObject().put("ok", false).put("error", "Qeholia returned a web page instead of data (HTTP ${r.code}${if (!title.isNullOrEmpty()) ", titled \"$title\"" else ""}).")
            }
            val j = JSONObject(r.body)
            if (!j.optBoolean("ok")) return JSONObject().put("ok", false).put("error", j.optString("error", "Qeholia could not sign you in."))
            val cookie = merge("", r.cookies)
            if (cookie.isEmpty()) return JSONObject().put("ok", false).put("error", "Signed in, but Qeholia sent no session. Try again.")
            Passwords.putBlob(this@QeholiaTool, SESSION_BLOB, cookie)
            this@QeholiaTool.getSharedPreferences("qeholia", android.content.Context.MODE_PRIVATE).edit().putString("user", username).apply()
            QeholiaWatch.reset(this@QeholiaTool)
            QeholiaWatch.schedule(this@QeholiaTool)
            return JSONObject().put("ok", true)
        }

        /** Forget the session on this device. */
        @JavascriptInterface fun signOut() {
            Passwords.putBlob(this@QeholiaTool, SESSION_BLOB, "")
            this@QeholiaTool.getSharedPreferences("qeholia", android.content.Context.MODE_PRIVATE).edit().remove("user").apply()
            QeholiaWatch.reset(this@QeholiaTool)
            QeholiaWatch.schedule(this@QeholiaTool)
        }

        /**
         * One Qeholia API call. [json] = {"get": {...}} for a read, or {"post": {...}} for a write
         * (the form fields, including "a" and the csrf token from the "me" call).
         * value = the API's JSON reply as text.
         */
        @JavascriptInterface fun call(json: String, cb: String) = async(cb) {
            val req = JSONObject(json)
            val jar = session()
            if (jar.isEmpty()) return@async JSONObject().put("ok", false).put("error", "Sign in to use Qeholia.").put("code", 401).toString()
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

        /** Open a site page in a new tab (for sign-up and help). */
        @JavascriptInterface fun openSite(path: String) = runOnUiThread {
            MainActivity.instance?.let { m -> m.runOnUiThread { m.newTab("$BASE$path", false) } }
        }

        private fun session(): String = Passwords.getBlob(this@QeholiaTool, SESSION_BLOB)
    }

    companion object {
        const val BASE = "https://qeholia.org"
        const val SESSION_BLOB = "qeholia-session"

        /** The username of the signed-in Qeholia account on this phone, or null when signed out. */
        fun signedInAs(c: android.content.Context): String? =
            if (Passwords.getBlob(c, SESSION_BLOB).isEmpty()) null
            else c.getSharedPreferences("qeholia", android.content.Context.MODE_PRIVATE).getString("user", null)
        private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 Firmament"

        internal class Resp(val code: Int, val body: String, val location: String?, val cookies: List<String>)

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

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        private fun form(m: Map<String, String>) = m.entries.joinToString("&") { enc(it.key) + "=" + enc(it.value) }
        private fun toMap(o: JSONObject): Map<String, String> = o.keys().asSequence().associateWith { o.optString(it) }
    }
}

/** The old way in: opens the tab. */
class QeholiaActivity : ToolActivity("qeholia") {
    // Opening Qeholia reads its new messages: the menu count starts again from zero.
    override fun onResume() { super.onResume(); QeholiaWatch.clearUnread(this) }
}
