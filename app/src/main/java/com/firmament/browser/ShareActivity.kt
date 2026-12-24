package com.firmament.browser

import android.content.Intent
import android.net.Uri
import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject

/** Messaging › Send / Receive Files: send and receive files and messages with LocalSend-compatible devices on the same Wi-Fi. */
class ShareTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "share/index.html"
    override fun bridge(): Any = ShareBridge()
    private var startError: String? = null

    override fun onAttached() {
        FileShare.listener = { ev -> runOnUiThread { runCatching { web.evaluateJavascript("window.shareEvent && shareEvent($ev)", null) } } }
        kotlin.concurrent.thread {
            startError = runCatching { FileShare.start(this) }.exceptionOrNull()?.let {
                if (it is java.net.BindException) "Another app (probably LocalSend) is already using port ${FileShare.PORT} on this phone. Close it to receive here." else it.message ?: it.toString()
            }
            runOnUiThread { runCatching { web.evaluateJavascript("window.shareEvent && shareEvent({type:'started'})", null) } }
        }
        // Files shared to Firmament from other apps arrive ready to send.
        pendingShare = shared(intent)
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); pendingShare = shared(intent); web.evaluateJavascript("window.shareEvent && shareEvent({type:'pending'})", null) }
    private var pendingShare: List<Uri> = emptyList()
    @Suppress("DEPRECATION")
    private fun shared(i: Intent?): List<Uri> = when (i?.action) {
        Intent.ACTION_SEND -> listOfNotNull(i.getParcelableExtra(Intent.EXTRA_STREAM))
        Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
        else -> emptyList()
    }

    override fun destroy() {
        FileShare.listener = null
        // Stay visible only while this screen is open.
        FileShare.stop()
        super.destroy()
    }

    inner class ShareBridge : BaseBridge() {
        @JavascriptInterface fun status(): String = JSONObject().put("running", FileShare.running).put("alias", FileShare.alias())
            .put("ip", FileShare.myIp() ?: "").put("error", startError ?: "").put("pending", pendingShare.size).toString()
        @JavascriptInterface fun setAlias(a: String) = FileShare.setAlias(a)
        @JavascriptInterface fun devices(): String = JSONArray(FileShare.devices.values.sortedBy { it.alias.lowercase() }.map { d ->
            JSONObject().put("fp", d.fingerprint).put("alias", d.alias).put("model", d.info.optString("deviceModel")).put("type", d.info.optString("deviceType")).put("ip", d.ip)
        }).toString()
        @JavascriptInterface fun scan(cb: String) = async(cb) { FileShare.scan(); "true" }
        @JavascriptInterface fun answer(id: String, accept: Boolean) = FileShare.answer(id, accept)
        private fun progress(name: String, done: Long, size: Long) = runOnUiThread {
            runCatching { web.evaluateJavascript("window.shareEvent && shareEvent(" + JSONObject().put("type", "sending").put("name", name).put("done", done).put("size", size) + ")", null) }
        }
        /** Pick files, then send them to [fp]. */
        @JavascriptInterface fun sendFiles(fp: String, cb: String) = runOnUiThread {
            if (pendingShare.isNotEmpty()) { val u = pendingShare; pendingShare = emptyList(); async(cb) { JSONObject.quote(FileShare.send(fp, u, null, ::progress)) }; return@runOnUiThread }
            pickMany { uris ->
                if (uris.isEmpty()) async(cb) { throw IllegalStateException("Cancelled") }
                else async(cb) { JSONObject.quote(FileShare.send(fp, uris, null, ::progress)) }
            }
        }
        /** Send this phone's Sites folder (as one zip) to a nearby phone, which merges it. */
        @JavascriptInterface fun sendSites(fp: String, cb: String) = async(cb) {
            if (!Premium.requirePro("Sending your sites")) return@async JSONObject.quote("Sending sites is part of Firmament Premium.")
            val zip = SitesSync.pack(this@ShareTool)
            val uri = androidx.core.content.FileProvider.getUriForFile(this@ShareTool, "${this@ShareTool.packageName}.files", zip)
            JSONObject.quote(FileShare.send(fp, listOf(uri), null, ::progress))
        }
        @JavascriptInterface fun sendText(fp: String, text: String, cb: String) = async(cb) { JSONObject.quote(FileShare.send(fp, emptyList(), text, ::progress)) }
        @JavascriptInterface fun history(): String = FileShare.history().toString()
        @JavascriptInterface fun clearHistory() = FileShare.clearHistory()
        @JavascriptInterface fun openUri(u: String) = runOnUiThread {
            runCatching {
                val uri = Uri.parse(u)
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, contentResolver.getType(uri) ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }.onFailure { toast("Saved in Downloads › Firmament") }
        }
        @JavascriptInterface fun openUrlInTab(u: String) = runOnUiThread { MainActivity.instance?.let { m -> m.newTab(u, false) }; finish() }
    }
}

/** The old way in: opens the tab. */
class ShareActivity : ToolActivity("share") {
    override fun windowed(i: android.content.Intent) = i.action == android.content.Intent.ACTION_SEND || i.action == android.content.Intent.ACTION_SEND_MULTIPLE
}
