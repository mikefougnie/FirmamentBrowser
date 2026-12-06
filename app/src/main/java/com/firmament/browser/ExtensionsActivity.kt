package com.firmament.browser

import android.webkit.JavascriptInterface
import org.json.JSONObject
import org.mozilla.geckoview.WebExtensionController
import java.io.File

/** Extensions manager: Firefox add-ons (Gecko tabs) and userscripts / Chrome content scripts (Blink tabs). */
class ExtensionsTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "extensions/index.html"
    override fun bridge(): Any = ExtBridge()

    private fun reply(cb: String, ok: Boolean, value: Any?) = runOnUiThread {
        val v = when (value) { null -> "null"; is String -> JSONObject.quote(value); else -> value.toString() }
        web.evaluateJavascript("fmDone(${JSONObject.quote(cb)}, {ok:$ok,${if (ok) "value" else "error"}:$v})", null)
    }
    private fun openTab(url: String, engine: Engine) = runOnUiThread {
        val m = MainActivity.instance ?: return@runOnUiThread notice("Open the browser first")
        m.runOnUiThread { m.newTab(url, false, engine) }
        finish()
    }

    private fun openStore(firefox: Boolean) = runOnUiThread {
        val m = MainActivity.instance ?: return@runOnUiThread notice("Open the browser first")
        m.runOnUiThread { m.openStore(firefox) }
        finish()
    }

    inner class ExtBridge : BaseBridge() {
        // ---- Firefox add-ons (Gecko tabs) ----
        @JavascriptInterface fun geckoList(cb: String) = runOnUiThread { Extensions.geckoList(this@ExtensionsTool) { reply(cb, true, it) } }
        @JavascriptInterface fun geckoEnable(id: String, on: Boolean, cb: String) = runOnUiThread { Extensions.geckoEnable(this@ExtensionsTool, id, on) { reply(cb, true, it) } }
        @JavascriptInterface fun geckoRemove(id: String, cb: String) = runOnUiThread { Extensions.geckoUninstall(this@ExtensionsTool, id) { reply(cb, true, it) } }
        @JavascriptInterface fun geckoOptions(url: String) = openTab(url, Engine.GECKO)
        @JavascriptInterface fun getAddons() = openStore(true)
        @JavascriptInterface fun geckoInstallUrl(url: String, cb: String) = runOnUiThread {
            Extensions.geckoInstall(this@ExtensionsTool, url.trim(), WebExtensionController.INSTALLATION_METHOD_MANAGER) { reply(cb, true, it) }
        }
        /** A .xpi from the phone: copied in, then installed from that file. */
        @JavascriptInterface fun geckoInstallFile(cb: String) = runOnUiThread {
            pickMany(arrayOf("application/x-xpinstall", "application/zip", "*/*")) { uris ->
                val u = uris.firstOrNull() ?: return@pickMany cancelled(cb)
                kotlin.concurrent.thread {
                    val f = File(File(filesDir, "xpi").apply { mkdirs() }, safeName(nameOf(u)).let { if (it.endsWith(".xpi")) it else "$it.xpi" })
                    runCatching { contentResolver.openInputStream(u)!!.use { i -> f.outputStream().use { i.copyTo(it) } } }
                        .onFailure { return@thread reply(cb, false, it.message ?: "Couldn't read the file") }
                    runOnUiThread { Extensions.geckoInstall(this@ExtensionsTool, f.toURI().toString(), WebExtensionController.INSTALLATION_METHOD_FROM_FILE) { reply(cb, true, it) } }
                }
            }
        }

        // ---- userscripts and Chrome extensions (Blink tabs) ----
        @JavascriptInterface fun blinkList(): String = Extensions.blinkList(this@ExtensionsTool).toString()
        @JavascriptInterface fun blinkEnable(id: String, on: Boolean) = Extensions.setEnabled(this@ExtensionsTool, id, on)
        @JavascriptInterface fun blinkRemove(id: String) = Extensions.remove(this@ExtensionsTool, id)
        @JavascriptInterface fun getUserscripts() = openTab("https://greasyfork.org/", Engine.BLINK)
        @JavascriptInterface fun getChrome() = openStore(false)
        /** A userscript URL, a Chrome Web Store / Opera add-ons link or ID, or a direct .crx/.zip URL. */
        @JavascriptInterface fun blinkInstallUrl(input: String, cb: String) = async(cb) {
            val s = input.trim()
            val storeId = if (s.contains("chromewebstore.google.com") || s.contains("chrome.google.com/webstore") || Regex("^[a-p]{32}$").matches(s)) Extensions.chromeStoreId(s) else null
            when {
                storeId != null -> {
                    val bytes = Extensions.fetchBytes(Extensions.chromeStoreCrxUrl(storeId, BlinkTab.chromeMajor(this@ExtensionsTool)))
                    Extensions.installChrome(this@ExtensionsTool, bytes, "https://chromewebstore.google.com/detail/$storeId")
                }
                s.contains("addons.opera.com") -> throw IllegalArgumentException("Opera's store doesn't offer direct downloads. Download the .crx on a computer and use Install from a file, or find the same extension on the Chrome Web Store.")
                s.substringBefore('?').endsWith(".crx") || s.substringBefore('?').endsWith(".zip") ->
                    Extensions.installChrome(this@ExtensionsTool, Extensions.fetchBytes(s), s)
                else -> Extensions.installUserscript(this@ExtensionsTool, Extensions.fetchText(s), s)
            }
        }
        @JavascriptInterface fun blinkInstallFile(cb: String) = runOnUiThread {
            pickMany { uris ->
                if (uris.isEmpty()) return@pickMany cancelled(cb)
                async(cb) {
                    val u = uris.first(); val n = nameOf(u).lowercase()
                    val bytes = contentResolver.openInputStream(u)!!.use { it.readBytes() }
                    if (n.endsWith(".crx") || n.endsWith(".zip")) Extensions.installChrome(this@ExtensionsTool, bytes, n)
                    else Extensions.installUserscript(this@ExtensionsTool, String(bytes, Charsets.UTF_8), n)
                }
            }
        }
        @JavascriptInterface fun blinkSource(id: String) = runOnUiThread {
            val id2 = TextStore.put(TextStore.Doc("$id.js", Extensions.source(this@ExtensionsTool, id), ""))
            startActivity(android.content.Intent(this@ExtensionsTool, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_DOC, id2))
        }
    }
}

/** The old way in: opens the tab. */
class ExtensionsActivity : ToolActivity("extensions")
