package com.firmament.browser

import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Email: Local mail (what your sites send) and your own IMAP/SMTP accounts, plus the mail server's settings. */
class MailActivity : WebToolActivity() {
    override val page = "mail/index.html"
    override fun bridge(): Any = MailBridge()

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        Mail.init(this)
        kotlin.concurrent.thread { MailServer.start(this) }
        super.onCreate(savedInstanceState)
    }

    inner class MailBridge : BaseBridge() {
        @JavascriptInterface fun startWith(): String = intent.getStringExtra("topic") ?: ""
        @JavascriptInterface fun info(): String = Mail.settings().toString()
        @JavascriptInterface fun saveSettings(json: String) = Mail.saveSettings(JSONObject(json))
        @JavascriptInterface fun accounts(): String = Mail.accounts().toString()
        @JavascriptInterface fun saveAccount(json: String): String = Mail.saveAccount(JSONObject(json))
        @JavascriptInterface fun deleteAccount(id: String) = Mail.deleteAccount(id)
        @JavascriptInterface fun test(json: String, cb: String) = async(cb) { JSONObject.quote(Mail.test(JSONObject(json))) }
        @JavascriptInterface fun folders(acc: String, cb: String) = async(cb) { Mail.folders(acc).toString() }
        @JavascriptInterface fun list(acc: String, folder: String, page: Int, cb: String) = async(cb) { Mail.list(acc, folder, page).toString() }
        @JavascriptInterface fun read(acc: String, folder: String, uid: String, cb: String) = async(cb) { Mail.read(acc, folder, uid).toString() }
        @JavascriptInterface fun send(json: String, cb: String) = async(cb) { JSONObject.quote(Mail.send(JSONObject(json))) }
        @JavascriptInterface fun del(acc: String, folder: String, uid: String, cb: String) = async(cb) { Mail.delete(acc, folder, uid); "true" }
        @JavascriptInterface fun unread(acc: String, folder: String, uid: String, cb: String) = async(cb) { Mail.markUnread(acc, folder, uid); "true" }
        @JavascriptInterface fun attachment(acc: String, folder: String, uid: String, path: String, cb: String) = async(cb) {
            JSONObject.quote(Mail.saveAttachment(acc, folder, uid, path))
        }
        @JavascriptInterface fun log(): String = Mail.deliveryLog().toString()
        /** Pick files to attach; they're copied into the app's cache. cb gets [{path,name,size}]. */
        @JavascriptInterface fun pickAttachments(cb: String) = runOnUiThread {
            pickMany { uris ->
                async(cb) {
                    val dir = File(cacheDir, "mail-attach").apply { mkdirs() }
                    JSONArray(uris.map { u ->
                        val name = nameOf(u).replace(Regex("[/\\\\]"), "_")
                        val f = File(File(dir, System.nanoTime().toString()).apply { mkdirs() }, name)
                        contentResolver.openInputStream(u)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
                        JSONObject().put("path", f.absolutePath).put("name", name).put("size", f.length())
                    }).toString()
                }
            }
        }
        @JavascriptInterface fun openUrl(url: String) = runOnUiThread {
            MainActivity.instance?.let { m -> m.runOnUiThread { m.newTab(url, false) } }; finish()
        }
        @JavascriptInterface fun openSaved(path: String) = runOnUiThread {
            runCatching {
                val f = File(path)
                val uri = androidx.core.content.FileProvider.getUriForFile(this@MailActivity, "$packageName.files", f)
                val type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
                startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }.onFailure { toast("Saved to ${File(path).parent}") }
        }
    }
}
