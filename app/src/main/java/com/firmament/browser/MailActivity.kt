package com.firmament.browser

import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Email: Local mail (what your sites send) and your own IMAP/SMTP accounts, plus the mail server's settings. */
class MailTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "mail/index.html"
    // The mail store must be ready before the page asks for accounts (a restored tab asks at once).
    override fun bridge(): Any { Mail.init(this); return MailBridge() }

    override fun onAttached() {
        Mail.init(this)
        kotlin.concurrent.thread { MailServer.start(this) }
        askNotify()
    }
    override fun onShown() { MailWatch.mailOpen = true }
    override fun onHidden() { MailWatch.mailOpen = false }
    override fun destroy() { MailWatch.mailOpen = false; super.destroy() }

    /** New-mail notifications need Android's permission (13+); ask once there's an account to watch. */
    private fun askNotify() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && Mail.notifyMode() != "off" && Mail.accountIds().isNotEmpty() &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            act.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
    }

    inner class MailBridge : BaseBridge() {
        /** Whether a security code that arrives by mail is typed into the page in front. */
        @JavascriptInterface fun autoCode(): Boolean = SecurityCodes.autoFill(act)
        @JavascriptInterface fun setAutoCode(on: Boolean) { act.getSharedPreferences("prefs", android.content.Context.MODE_PRIVATE).edit().putBoolean("autoCode", on).apply() }
        @JavascriptInterface fun startWith(): String = intent.getStringExtra("topic") ?: ""
        @JavascriptInterface fun info(): String = Mail.settings().toString()
        @JavascriptInterface fun saveSettings(json: String) = Mail.saveSettings(JSONObject(json))
        @JavascriptInterface fun accounts(): String = Mail.accounts().toString()
        @JavascriptInterface fun saveAccount(json: String): String = Mail.saveAccount(JSONObject(json)).also { MailWatch.schedule(this@MailTool); MailWatch.recount(this@MailTool); runOnUiThread { askNotify() } }
        @JavascriptInterface fun deleteAccount(id: String) { Mail.deleteAccount(id); MailWatch.schedule(this@MailTool); MailWatch.recount(this@MailTool) }
        /** Unread in each Inbox, by account id (from the last check). */
        @JavascriptInterface fun unreadCounts(): String = MailWatch.counts(this@MailTool).toString()
        /** Check every Inbox now; value = the new counts. */
        @JavascriptInterface fun checkNow(cb: String) = async(cb) { MailWatch.check(this@MailTool, notify = false); MailWatch.counts(this@MailTool).toString() }
        /** "push", "poll" or "off". */
        @JavascriptInterface fun setNotify(mode: String) { Mail.setNotifyMode(mode); runOnUiThread { askNotify() } }
        @JavascriptInterface fun clearNotes(acc: String) = MailWatch.clear(this@MailTool, acc)
        @JavascriptInterface fun test(json: String, cb: String) = async(cb) { JSONObject.quote(Mail.test(JSONObject(json))) }
        @JavascriptInterface fun folders(acc: String, cb: String) = async(cb) { Mail.folders(acc).toString() }
        @JavascriptInterface fun list(acc: String, folder: String, page: Int, cb: String) = async(cb) { Mail.list(acc, folder, page).toString() }
        @JavascriptInterface fun read(acc: String, folder: String, uid: String, cb: String) = async(cb) { Mail.read(acc, folder, uid).toString().also { MailWatch.recount(this@MailTool) } }
        /** The first words of a message, for the third line of its row in the list. Reads without marking it. */
        @JavascriptInterface fun snippet(acc: String, folder: String, uid: String, cb: String) = async(cb) {
            val full = Mail.peekText(acc, folder, uid) ?: ""
            JSONObject().put("text", full.replace(Regex("\\s+"), " ").trim().take(160))
                .put("code", SecurityCodes.find(full)?.first ?: "")
                .put("bill", Bills.find(full)?.toJson() ?: JSONObject.NULL)
                .put("track", Tracking.find(full)?.toJson() ?: JSONObject.NULL).toString()
        }
        /** Read a message ahead of time (the page prefetches the ones at the top of the list): it stays unread. */
        @JavascriptInterface fun prefetch(acc: String, folder: String, uid: String, cb: String) = async(cb) { Mail.read(acc, folder, uid, markSeen = false).toString() }
        @JavascriptInterface fun unsubscribe(acc: String, folder: String, uid: String, cb: String) = async(cb) { Mail.unsubscribe(acc, folder, uid).toString() }
        @JavascriptInterface fun spam(acc: String, folder: String, uid: String, cb: String) = async(cb) { Mail.spam(acc, folder, uid); MailWatch.recount(this@MailTool); "true" }
        @JavascriptInterface fun notSpam(acc: String, folder: String, uid: String, cb: String) = async(cb) { Mail.notSpam(acc, folder, uid); MailWatch.recount(this@MailTool); "true" }
        @JavascriptInterface fun send(json: String, cb: String) = async(cb) { JSONObject.quote(Mail.send(JSONObject(json))) }
        /** Gmail-style action on several messages: uids is a JSON array, or "all" for the whole folder. */
        @JavascriptInterface fun bulk(acc: String, folder: String, uids: String, op: String, arg: String, cb: String) = async(cb) {
            val list = if (uids == "all") null else JSONArray(uids).let { a -> (0 until a.length()).map { a.getString(it) } }
            Mail.bulk(acc, folder, list, op, arg).also { MailWatch.recount(this@MailTool) }.toString()
        }
        @JavascriptInterface fun search(acc: String, folder: String, q: String, cb: String) = async(cb) { Mail.search(acc, folder, q).toString() }
        @JavascriptInterface fun blockSender(addr: String, cb: String) = async(cb) { Mail.blockSender(addr).also { MailWatch.recount(this@MailTool) }.toString() }
        @JavascriptInterface fun blocked(): String = Mail.blocked().toString()
        @JavascriptInterface fun unblock(addr: String) = Mail.unblock(addr)
        @JavascriptInterface fun del(acc: String, folder: String, uid: String, cb: String) = async(cb) { Mail.delete(acc, folder, uid); MailWatch.recount(this@MailTool); "true" }
        @JavascriptInterface fun seen(acc: String, folder: String, uid: String, seen: Boolean, cb: String) = async(cb) { Mail.setSeen(acc, folder, uid, seen); MailWatch.recount(this@MailTool); "true" }
        @JavascriptInterface fun unread(acc: String, folder: String, uid: String, cb: String) = async(cb) { Mail.markUnread(acc, folder, uid); MailWatch.recount(this@MailTool); "true" }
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
            MainActivity.instance?.let { m -> m.runOnUiThread { m.newTab(url, false) } }
        }
        @JavascriptInterface fun openSaved(path: String) = runOnUiThread {
            runCatching {
                val f = File(path)
                val uri = androidx.core.content.FileProvider.getUriForFile(this@MailTool, "$packageName.files", f)
                val type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
                startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }.onFailure { toast("Saved to ${File(path).parent}") }
        }
    }
}

/** The old way in: opens the tab. */
class MailActivity : ToolActivity("mail")
