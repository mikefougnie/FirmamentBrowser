package com.firmament.browser

import android.content.Context
import android.webkit.JavascriptInterface
import org.json.JSONObject

/**
 * Account: the Qeholia board login for this phone, and what is kept on it (browser settings,
 * bookmarks, the remote lock and reset). Signing in and signing up happen only here. Qeholia Chat
 * and the sync features use the session this page keeps; they never ask for a password.
 */
class AccountTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "account/index.html"
    override fun bridge(): Any = AccountBridge()

    inner class AccountBridge : BaseBridge() {
        /** {signedIn, user} for the page to show. */
        @JavascriptInterface fun status(): String {
            val user = signedInAs(this@AccountTool)
            return JSONObject().put("signedIn", user != null).put("user", user ?: "").put("last", JSONObject().put("bookmarks", FirmSync.lastOf(this@AccountTool, "bookmarks")).put("settings", FirmSync.lastOf(this@AccountTool, "settings")).put("notes", FirmSync.lastOf(this@AccountTool, "notes"))).toString()
        }

        /** Sign in with a board account. value = {ok, error?}. */
        @JavascriptInterface fun signIn(username: String, password: String, cb: String) = async(cb) {
            try {
                val r = QeholiaTool.send("POST", "${QeholiaTool.BASE}/firmament/api.php", "",
                    QeholiaTool.form(mapOf("a" to "login", "username" to username.trim(), "password" to password)))
                finishSignIn(username.trim(), r)
            } catch (e: Exception) { JSONObject().put("ok", false).put("error", "Couldn't reach Qeholia. Check your connection and try again.") }
        }

        /** Create a board account and sign in with it. value = {ok, error?}. */
        @JavascriptInterface fun register(username: String, email: String, password: String, cb: String) = async(cb) {
            try {
                val r = QeholiaTool.send("POST", "${QeholiaTool.BASE}/firmament/api.php", "",
                    QeholiaTool.form(mapOf("a" to "register", "username" to username.trim(), "email" to email.trim(), "password" to password)))
                finishSignIn(username.trim(), r)
            } catch (e: Exception) { JSONObject().put("ok", false).put("error", "Couldn't reach Qeholia. Check your connection and try again.") }
        }

        /** Sync one kind now ("bookmarks", "settings" or "notes"). value = {ok, message, at}. */
        @JavascriptInterface fun syncNow(kind: String, cb: String) = async(cb) {
            val r = FirmSync.runOne(this@AccountTool, kind)
            JSONObject().put("ok", r.ok).put("message", r.message).put("at", r.at)
        }

        /** This phone's id on the account. */
        @JavascriptInterface fun deviceId(): String = FirmSync.deviceId(this@AccountTool)

        /** The phones on the account. value = {ok, devices, error?}. */
        @JavascriptInterface fun devices(cb: String) = async(cb) { FirmSync.devices(this@AccountTool) }

        /** Ask a phone to lock or reset its PIN. kind = "lock" or "pin_reset". value = {ok, error?}. */
        @JavascriptInterface fun remoteRequest(device: String, kind: String, cb: String) = async(cb) { FirmSync.remoteRequest(this@AccountTool, device, kind) }

        /** Forget the account on this phone. Nothing is deleted on the site. */
        @JavascriptInterface fun signOut() {
            FirmSync.reset(this@AccountTool)
            Passwords.putBlob(this@AccountTool, QeholiaTool.SESSION_BLOB, "")
            this@AccountTool.getSharedPreferences("qeholia", Context.MODE_PRIVATE).edit().remove("user").apply()
            QeholiaWatch.reset(this@AccountTool)
            QeholiaWatch.schedule(this@AccountTool)
        }

        /** Start a request to delete the signed-in account and its synced data. */
        @JavascriptInterface fun requestDeletion() = runOnUiThread {
            val user = signedInAs(this@AccountTool) ?: return@runOnUiThread
            val mail = android.net.Uri.parse("mailto:michaelfougnie@gmail.com?subject=" + android.net.Uri.encode("Delete my Qeholia account") +
                "&body=" + android.net.Uri.encode("Please delete my Qeholia account and its synced data.\nUsername: $user\n"))
            runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_SENDTO, mail)) }
                .onFailure { android.widget.Toast.makeText(this@AccountTool, "Email michaelfougnie@gmail.com to delete your account.", android.widget.Toast.LENGTH_LONG).show() }
        }

        /** Open a website page in a new tab (website sign-up and help). */
        @JavascriptInterface fun openSite(path: String) {
            MainActivity.instance?.let { m -> m.runOnUiThread { m.newTab("${QeholiaTool.BASE}$path", false) } }
        }
    }

    /** Keep the session cookie the API set, once its reply says the sign-in worked. */
    private fun finishSignIn(username: String, r: Resp): JSONObject {
        if (!r.body.trimStart().startsWith("{")) {
            val title = Regex("<title>([^<]{0,120})</title>", RegexOption.IGNORE_CASE).find(r.body)?.groupValues?.get(1)?.trim()
            return JSONObject().put("ok", false).put("error", "Qeholia returned a web page instead of data (HTTP ${r.code}${if (!title.isNullOrEmpty()) ", titled \"$title\"" else ""}).")
        }
        val j = JSONObject(r.body)
        if (!j.optBoolean("ok")) return JSONObject().put("ok", false).put("error", j.optString("error", "Qeholia could not sign you in."))
        val cookie = QeholiaTool.merge("", r.cookies)
        if (cookie.isEmpty()) return JSONObject().put("ok", false).put("error", "Signed in, but Qeholia sent no session. Try again.")
        val prev = getSharedPreferences("qeholia", Context.MODE_PRIVATE).getString("user", null)
        // A different account must not inherit the last one's sync position.
        if (prev != null && prev != username) FirmSync.reset(this)
        Passwords.putBlob(this, QeholiaTool.SESSION_BLOB, cookie)
        getSharedPreferences("qeholia", Context.MODE_PRIVATE).edit().putString("user", username).apply()
        QeholiaWatch.reset(this)
        QeholiaWatch.schedule(this)
        kotlin.concurrent.thread { FirmSync.runAll(this) }
        return JSONObject().put("ok", true)
    }

    companion object {
        /** The board username of the account signed in on this phone, or null when signed out. */
        fun signedInAs(c: Context): String? =
            if (Passwords.getBlob(c, QeholiaTool.SESSION_BLOB).isEmpty()) null
            else c.getSharedPreferences("qeholia", Context.MODE_PRIVATE).getString("user", null)
    }
}

/** The old way in: opens the Account tab. */
class AccountActivity : ToolActivity("account")
