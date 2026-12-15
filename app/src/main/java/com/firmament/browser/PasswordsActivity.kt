package com.firmament.browser

import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.webkit.JavascriptInterface
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONArray
import org.json.JSONObject

/**
 * Saved passwords. The list (sites and user names) shows freely; seeing, copying or
 * exporting a password needs the phone's screen lock (PIN, pattern, fingerprint…),
 * which then stays unlocked for two minutes.
 */
class PasswordsTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "passwords/index.html"
    override fun bridge(): Any = PwBridge()

    private var unlockedUntil = 0L
    private var afterUnlock: (() -> Unit)? = null
    private val confirm = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val then = afterUnlock; afterUnlock = null
        if (r.resultCode == android.app.Activity.RESULT_OK) { unlockedUntil = System.currentTimeMillis() + 120_000; then?.invoke() }
        else emitJs("window.unlockFailed && unlockFailed()")
    }
    private var exportText: String? = null
    private val exportDoc = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val t = exportText; exportText = null
        if (uri != null && t != null) runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(t.toByteArray()) }; toast("Exported") }
    }

    override fun onAttached() {
        runCatching { Passwords.init(this) }.onFailure { toast("Couldn't open the password store: ${it.message}") }
    }

    private fun emitJs(js: String) = runOnUiThread { if (hasWeb) web.evaluateJavascript(js, null) }

    /** Run [then] once the user has proved it's them (or immediately if recently unlocked / no lock set). */
    private fun withUnlock(reason: String, then: () -> Unit) = runOnUiThread {
        val km = getSystemService(KeyguardManager::class.java)
        if (System.currentTimeMillis() < unlockedUntil) { then(); return@runOnUiThread }
        if (!km.isDeviceSecure) { toast("Tip: set a screen lock so only you can see saved passwords"); then(); return@runOnUiThread }
        @Suppress("DEPRECATION")
        val i = km.createConfirmDeviceCredentialIntent("Firmament passwords", reason)
        if (i == null) { then(); return@runOnUiThread }
        afterUnlock = then; confirm.launch(i)
    }

    /** Display name for a persona id; "" or an unknown (deleted) persona reads as Default. */
    fun personaName(id: String): String = if (id.isEmpty()) "Default" else Personas.all(this).firstOrNull { it.id == id }?.name ?: "Default"

    inner class PwBridge : BaseBridge() {
        @JavascriptInterface fun list(): String = JSONArray(Passwords.all().map { l ->
            JSONObject().put("id", l.id).put("origin", l.origin).put("host", Passwords.hostOf(l.origin)).put("user", l.username)
                .put("note", l.note).put("updated", l.updated).put("used", l.used).put("len", l.password.length)
                .put("persona", l.persona).put("pname", personaName(l.persona))
        }).toString()
        /** Default first, then the named personas, for the persona dropdowns. */
        @JavascriptInterface fun personas(): String = JSONArray(listOf(JSONObject().put("id", "").put("name", "Default").put("color", 0x7F8C8D)) +
            Personas.all(this@PasswordsTool).map { JSONObject().put("id", it.id).put("name", it.name).put("color", it.color) }).toString()
        @JavascriptInterface fun setPersona(id: Long, persona: String) = Passwords.setPersona(id, persona)
        @JavascriptInterface fun never(): String = JSONArray(Passwords.neverList()).toString()
        @JavascriptInterface fun unNever(origin: String) = Passwords.setNever(origin, false)
        @JavascriptInterface fun locked(): Boolean = System.currentTimeMillis() >= unlockedUntil &&
            getSystemService(KeyguardManager::class.java).isDeviceSecure

        /** Reveal: calls window.revealed(id, password) after unlocking. */
        @JavascriptInterface fun reveal(id: Long) = withUnlock("Show a saved password") {
            val p = Passwords.get(id)?.password ?: return@withUnlock
            emitJs("revealed($id, ${JSONObject.quote(p)})")
        }
        @JavascriptInterface fun copy(id: Long) = withUnlock("Copy a saved password") {
            Passwords.get(id)?.let { copyText(it.password, true); toast("Password copied") }
        }
        @JavascriptInterface fun copyUser(id: Long) { Passwords.get(id)?.let { copyText(it.username, false) } }
        @JavascriptInterface fun save(id: Long, site: String, user: String, pass: String, note: String, persona: String): String {
            val origin = Passwords.originOf(if ("://" in site) site else "https://${site.trim()}")
            if (origin.isEmpty()) return "Enter the site's address"
            return if (id > 0) { Passwords.update(id, origin, user, pass, note, persona); "ok" }
            else { Passwords.save(origin, user, pass, note, persona); "ok" }
        }
        @JavascriptInterface fun delete(id: Long) = Passwords.delete(id)
        @JavascriptInterface fun generate(len: Int): String = Passwords.generate(len.coerceIn(8, 64))
        @JavascriptInterface fun open(origin: String) = runOnUiThread {
            MainActivity.instance?.let { m -> m.runOnUiThread { m.newTab(origin, newSession = false) } }
            startActivity(Intent(this@PasswordsTool, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)); finish()
        }
        @JavascriptInterface fun exportCsv() = withUnlock("Export saved passwords") {
            exportText = Passwords.exportCsv()
            exportDoc.launch("firmament-passwords.csv")
        }
        /** After Fm.openFile("csvPicked"): import the CSV. */
        @JavascriptInterface fun importPicked(): Int = runCatching { Passwords.importCsv(incoming()) }.getOrDefault(-1)
        @JavascriptInterface fun maker() = runOnUiThread {
            startActivity(Intent(this@PasswordsTool, ToolboxActivity::class.java).putExtra("topic", "adder"))
        }
    }
}

/** The old way in: opens the tab. */
class PasswordsActivity : ToolActivity("passwords")
