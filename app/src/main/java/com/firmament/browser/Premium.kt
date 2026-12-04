package com.firmament.browser

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.Base64
import android.widget.EditText
import org.json.JSONObject
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * Free and Premium. Free has everything except: at most [FREE_SITES] local sites, and no AI
 * assistant (panels or connector). Premium is unlocked with a licence key signed by the developer's
 * private key (kept off GitHub; tools/premium-key.py makes keys), checked here offline with the
 * public key, so it works for APKs from anywhere, with no account or server.
 */
object Premium {
    const val FREE_SITES = 3
    private const val PUBLIC_KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE3+RGDTTCHgBiAfEvJlhBtgiR80xcFpLrDiNFlET0Rloxje7DFOzSLq/NmQEp4+TOmlbpYwPwsz0+Yc4/yMXoEw=="

    private var app: Context? = null
    @Volatile private var top: Activity? = null
    @Volatile private var cached: Boolean? = null

    fun init(a: Application) {
        if (app != null) return
        app = a
        a.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(x: Activity) { top = x }
            override fun onActivityPaused(x: Activity) { if (top === x) top = null }
            override fun onActivityCreated(x: Activity, b: Bundle?) {}
            override fun onActivityStarted(x: Activity) {}
            override fun onActivityStopped(x: Activity) {}
            override fun onActivitySaveInstanceState(x: Activity, b: Bundle) {}
            override fun onActivityDestroyed(x: Activity) {}
        })
    }

    private fun prefs(c: Context) = c.getSharedPreferences("premium", Context.MODE_PRIVATE)

    val isPremium: Boolean get() = cached ?: (app?.let { verify(prefs(it).getString("key", "") ?: "") != null } ?: false).also { cached = it }

    /** Who the key was made for, if Premium. */
    fun owner(): String? = app?.let { verify(prefs(it).getString("key", "") ?: "")?.optString("n") }

    /** The key's details if it's genuine, else null. Format: FM1.<payload>.<signature>, both base64url. */
    fun verify(key: String): JSONObject? = runCatching {
        val parts = key.trim().replace(Regex("\\s"), "").split('.')
        if (parts.size != 3 || parts[0] != "FM1") return null
        val flags = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        val payload = Base64.decode(parts[1], flags)
        val sig = Base64.decode(parts[2], flags)
        val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.decode(PUBLIC_KEY, Base64.DEFAULT)))
        val ok = Signature.getInstance("SHA256withECDSA").run { initVerify(pub); update(payload); verify(sig) }
        if (ok) JSONObject(String(payload)) else null
    }.getOrNull()

    fun activate(c: Context, key: String): Boolean {
        val info = verify(key) ?: return false
        prefs(c).edit().putString("key", key.trim()).apply(); cached = true
        MainActivity.instance?.runOnUiThread { MainActivity.instance?.refreshDials(); MainActivity.instance?.notice("Firmament Premium unlocked" + (info.optString("n").takeIf { it.isNotBlank() }?.let { " for $it" } ?: "") + ". Thank you!") }
        return true
    }

    // ---------------- Gates ----------------

    /** For AI features: true if allowed, else shows the Premium offer. */
    fun allowAi(): Boolean {
        if (isPremium) return true
        offer("The AI assistant (Claude, ChatGPT, Gemini and Grok, in the panel and through the connector) is part of Firmament Premium.")
        return false
    }

    /** Call before a new site folder is made: throws, and shows the offer, once the free limit is reached. */
    fun checkNewSite() {
        if (isPremium) return
        val n = DevServer.projects().count { !it.startsWith(".") }
        if (n >= FREE_SITES) {
            offer("The free version runs up to $FREE_SITES local sites, and you have $n. Firmament Premium runs as many as you like.")
            throw IllegalStateException("The free version of Firmament runs up to $FREE_SITES sites. Get Firmament Premium for unlimited sites, or delete a site you no longer need.")
        }
    }

    /** The "Get Premium" dialog, on whatever screen is showing. [reason] says what was blocked, if anything. */
    fun offer(reason: String? = null) {
        val a = top ?: MainActivity.instance ?: return
        a.runOnUiThread {
            if (a.isFinishing) return@runOnUiThread
            if (isPremium) {
                AlertDialog.Builder(a).setTitle("Firmament Premium")
                    .setMessage("Premium is unlocked" + (owner()?.takeIf { it.isNotBlank() }?.let { " for $it" } ?: "") + ". Thank you for supporting Firmament!")
                    .setPositiveButton("OK", null).show()
                return@runOnUiThread
            }
            val msg = (reason?.let { "$it\n\n" } ?: "") +
                "Firmament is free for hobby use, with nearly every feature. Firmament Premium adds:\n\n" +
                "•  Unlimited local sites (free: $FREE_SITES)\n" +
                "•  The AI assistant: Claude, ChatGPT, Gemini and Grok panels that see and use your tabs, and the connector for claude.ai, chatgpt.com and grok.com\n\n" +
                "Already bought it? Tap Enter licence key."
            AlertDialog.Builder(a).setTitle("Get Firmament Premium").setMessage(msg)
                .setPositiveButton("Get Premium") { _, _ -> buy(a) }
                .setNeutralButton("Enter licence key") { _, _ -> askKey(a) }
                .setNegativeButton("Not now", null).show()
        }
    }

    private fun buy(a: Activity) {
        val url = BuildConfig.PREMIUM_URL
        if (url.isBlank()) { AlertDialog.Builder(a).setTitle("Firmament Premium").setMessage("Premium purchases aren't open yet. Check back soon!").setPositiveButton("OK", null).show(); return }
        val m = MainActivity.instance
        if (m != null && a === m) m.newTab(url, false)
        else runCatching { a.startActivity(Intent(a, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse(url))) }
    }

    private fun askKey(a: Activity) {
        val input = EditText(a).apply { hint = "FM1.…"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_MULTI_LINE; minLines = 3 }
        val pad = (20 * a.resources.displayMetrics.density).toInt()
        val box = android.widget.FrameLayout(a).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        AlertDialog.Builder(a).setTitle("Enter licence key").setMessage("Paste the key from your purchase email.").setView(box)
            .setPositiveButton("Unlock") { _, _ ->
                if (!activate(a, input.text.toString()))
                    AlertDialog.Builder(a).setTitle("That key didn't work").setMessage("Check that you pasted the whole key, starting with FM1.").setPositiveButton("Try again") { _, _ -> askKey(a) }.setNegativeButton("Cancel", null).show()
            }
            .setNegativeButton("Cancel", null).show()
    }
}
