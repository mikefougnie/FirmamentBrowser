package com.firmament.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import javax.mail.Address
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.Store
import javax.mail.Transport
import javax.mail.UIDFolder
import javax.mail.internet.InternetAddress
import javax.mail.FetchProfile
import javax.mail.search.BodyTerm
import javax.mail.search.FromStringTerm
import javax.mail.search.OrTerm
import javax.mail.search.SearchTerm
import javax.mail.search.SubjectTerm
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart
import javax.mail.internet.MimeUtility

/**
 * Firmament's mail: a small SMTP server for the local web server (PHP's mail(), PHPMailer,
 * WordPress…), a local mailbox that catches what it receives, delivery onward (through one of
 * your email accounts, or straight to the recipients' mail servers), and IMAP/SMTP accounts
 * for the Email app.
 */
object Mail {
    const val SMTP_PORT = 2525
    const val LOCAL = "local"
    private lateinit var app: Context
    private fun prefs() = app.getSharedPreferences("mail", Context.MODE_PRIVATE)
    private val root get() = File(app.filesDir, "mail").apply { mkdirs() }
    val localFolders = listOf("INBOX", "Sent", "Archive", "Spam", "Trash")
    private fun localDir(folder: String) = File(root, "local/" + folder.replace("/", "_")).apply { mkdirs() }
    private val logFile get() = File(root, "delivery-log.json")

    fun init(c: Context) { if (!::app.isInitialized) app = c.applicationContext }

    // ---------------- Settings ----------------
    /** keep: everything stays in Local mail. relay: send through an account. direct: to the recipients' servers. */
    fun delivery() = prefs().getString("delivery", "keep") ?: "keep"
    fun relayAccount() = prefs().getString("relay", "") ?: ""
    fun localAddress() = prefs().getString("address", "") ?: ""
    fun lanAccess() = prefs().getBoolean("lan", false)
    /**
     * The SMTP password. Mail that would leave the phone (through an account or directly), and
     * anything from another device on the Wi-Fi, must sign in with it, so no other app or device
     * can send mail as you. PHP's mail() signs in by itself.
     */
    fun smtpPassword(): String = prefs().getString("smtpPass", null) ?: Passwords.generate(16).replace(Regex("[^A-Za-z0-9]"), "x").also { prefs().edit().putString("smtpPass", it).apply() }
    /** New-mail notifications: "push" (real time, keeps a connection open), "poll" (about every 15 minutes) or "off". */
    fun notifyMode() = prefs().getString("notify", "poll") ?: "poll"
    fun setNotifyMode(m: String) { prefs().edit().putString("notify", m).apply(); MailWatch.schedule(app) }
    fun settings() = JSONObject().put("delivery", delivery()).put("relay", relayAccount()).put("address", localAddress()).put("notify", notifyMode())
        .put("lan", lanAccess()).put("port", SMTP_PORT).put("running", MailServer.running).put("ip", lanIp() ?: "").put("password", smtpPassword())
    fun saveSettings(j: JSONObject) {
        prefs().edit().putString("delivery", j.optString("delivery", "keep")).putString("relay", j.optString("relay"))
            .putString("address", j.optString("address").trim()).putBoolean("lan", j.optBoolean("lan")).apply()
        MailServer.restart(app)
    }

    // ---------------- Accounts (kept encrypted) ----------------
    // Not caught: if the saved accounts cannot be read, saving would overwrite them with an empty list.
    private fun accountsJson(): JSONArray = JSONArray(Passwords.getBlob(app, "mail-accounts").ifBlank { "[]" })
    fun account(id: String): JSONObject? = accountsJson().let { a -> (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("id") == id } }
    /** Accounts without their passwords, for the page. */
    fun accounts(): JSONArray = JSONArray().apply {
        put(JSONObject().put("id", LOCAL).put("name", "Local mail").put("email", localAddress().ifBlank { "me@firmament.local" }).put("local", true))
        val a = accountsJson()
        for (i in 0 until a.length()) put(JSONObject(a.getJSONObject(i).toString()).apply { remove("password"); put("hasPassword", a.getJSONObject(i).optString("password").isNotEmpty()) })
    }
    fun saveAccount(j: JSONObject): String {
        val a = accountsJson(); val id = j.optString("id").ifBlank { "a" + System.currentTimeMillis().toString(36) }
        val old = account(id)
        if (j.optString("password").isBlank() && old != null) j.put("password", old.optString("password"))
        j.put("id", id)
        val out = JSONArray(); var put = false
        for (i in 0 until a.length()) { val x = a.getJSONObject(i); if (x.optString("id") == id) { out.put(j); put = true } else out.put(x) }
        if (!put) out.put(j)
        Passwords.putBlob(app, "mail-accounts", out.toString())
        stores.remove(id)?.let { runCatching { it.close() } }
        return id
    }
    fun deleteAccount(id: String) {
        val a = accountsJson(); val out = JSONArray()
        for (i in 0 until a.length()) a.getJSONObject(i).takeIf { it.optString("id") != id }?.let { out.put(it) }
        Passwords.putBlob(app, "mail-accounts", out.toString())
        stores.remove(id)?.let { runCatching { it.close() } }
    }

    // ---------------- IMAP ----------------
    private val stores = ConcurrentHashMap<String, Store>()
    private fun session(props: Properties = Properties()) = Session.getInstance(props)

    @Synchronized private fun store(id: String): Store {
        stores[id]?.takeIf { it.isConnected }?.let { return it }
        return openStore(id).also { stores[id] = it }
    }

    /** A new IMAP connection of its own (the push watcher keeps one open per account). */
    fun openStore(id: String): Store {
        val a = account(id) ?: throw IllegalStateException("No such account")
        val p = Properties()
        val ssl = a.optString("imapSecurity", "ssl") == "ssl"
        val proto = if (ssl) "imaps" else "imap"
        p["mail.$proto.connectiontimeout"] = "15000"; p["mail.$proto.timeout"] = "30000"
        if (!ssl) p["mail.imap.starttls.enable"] = "true"
        val s = session(p).getStore(proto)
        s.connect(a.optString("imapHost"), a.optInt("imapPort", if (ssl) 993 else 143), a.optString("user").ifBlank { a.optString("email") }, a.optString("password"))
        return s
    }

    /** The real (IMAP) accounts' ids. */
    fun accountIds(): List<String> = accountsJson().let { a -> (0 until a.length()).map { a.getJSONObject(it).optString("id") } }

    /** Unread messages in an account's Inbox (IMAP STATUS: quick, nothing downloaded). */
    fun inboxUnread(id: String): Int =
        if (id == LOCAL) localList("INBOX").count { !it.second.optBoolean("seen") }
        else runCatching { store(id).getFolder("INBOX").unreadMessageCount }.getOrElse { stores.remove(id)?.let { s -> runCatching { s.close() } }; store(id).getFolder("INBOX").unreadMessageCount }

    /**
     * Unread Inbox messages that arrived after [lastUid], newest last, and the highest UID now.
     * With [lastUid] 0 (first look) nothing counts as new: only where we are is returned.
     */
    fun newSince(id: String, lastUid: Long): Pair<Long, List<JSONObject>> {
        val f = store(id).getFolder("INBOX"); f.open(Folder.READ_ONLY)
        try {
            val uf = f as UIDFolder
            val next = runCatching { (f as com.sun.mail.imap.IMAPFolder).uidNext }.getOrDefault(-1L)
            val top = if (next > 0) next - 1 else f.messageCount.takeIf { it > 0 }?.let { uf.getUID(f.getMessage(it)) } ?: 0L
            if (lastUid <= 0 || top <= lastUid) return top to emptyList()
            val msgs = uf.getMessagesByUID(lastUid + 1, UIDFolder.LASTUID).filterNotNull().filter { uf.getUID(it) > lastUid }
            val fp = javax.mail.FetchProfile().apply { add(javax.mail.FetchProfile.Item.ENVELOPE); add(javax.mail.FetchProfile.Item.FLAGS) }
            f.fetch(msgs.toTypedArray(), fp)
            return maxOf(top, msgs.maxOfOrNull { uf.getUID(it) } ?: 0L) to msgs.filter { !it.isSet(Flags.Flag.SEEN) }.takeLast(20).map { summary(it, uf.getUID(it).toString()) }
        } finally { runCatching { f.close(false) } }
    }

    /** A message's text, without marking it read (for finding a security code in new mail). */
    fun peekText(id: String, folder: String, uid: String): String? {
        if (id == LOCAL) return null
        val (m, f) = open(id, folder, uid, false)
        try { return plainOf(m) } finally { runCatching { f?.close(false) } }
    }
    private fun plainOf(p: Part): String? = when {
        p.isMimeType("text/plain") -> p.content.toString()
        p.isMimeType("text/html") -> p.content.toString().replace(Regex("(?s)<style.*?</style>|<script.*?</script>|<[^>]+>"), " ").replace("&nbsp;", " ").replace("&amp;", "&")
        p.isMimeType("multipart/*") -> (p.content as Multipart).let { mp -> (0 until mp.count).firstNotNullOfOrNull { plainOf(mp.getBodyPart(it)) } }
        else -> null
    }

    fun folders(id: String): JSONArray {
        if (id == LOCAL) return JSONArray(localFolders.map { f -> JSONObject().put("name", f).put("label", if (f == "INBOX") "Inbox" else f).put("unread", localList(f).count { !it.second.optBoolean("seen") }) })
        val out = JSONArray()
        fun walk(f: Folder) {
            for (k in f.list()) {
                if (k.type and Folder.HOLDS_MESSAGES != 0) {
                    val unread = runCatching { k.unreadMessageCount }.getOrDefault(0)
                    out.put(JSONObject().put("name", k.fullName).put("label", if (k.fullName.equals("INBOX", true)) "Inbox" else k.fullName.substringAfterLast('/').substringAfterLast('.')).put("unread", unread))
                }
                if (k.type and Folder.HOLDS_FOLDERS != 0) walk(k)
            }
        }
        walk(store(id).defaultFolder)
        return out
    }

    private fun addr(a: Array<Address>?) = a?.joinToString(", ") { x -> (x as? InternetAddress)?.let { it.personal?.let { p -> "$p <${it.address}>" } ?: it.address } ?: x.toString() } ?: ""
    private fun shortAddr(a: Array<Address>?) = (a?.firstOrNull() as? InternetAddress)?.let { it.personal ?: it.address } ?: a?.firstOrNull()?.toString() ?: ""

    /** Newest first; [page] of 40. */
    fun list(id: String, folder: String, page: Int): JSONObject {
        if (id == LOCAL) {
            val all = localList(folder)
            val slice = all.drop(page * 40).take(40)
            return JSONObject().put("total", all.size).put("items", JSONArray(slice.map { it.second }))
        }
        val f = store(id).getFolder(folder); f.open(Folder.READ_ONLY)
        try {
            val n = f.messageCount
            val hi = n - page * 40; val lo = maxOf(1, hi - 39)
            val items = JSONArray()
            if (hi >= 1) {
                val msgs = f.getMessages(lo, hi)
                val fp = javax.mail.FetchProfile().apply { add(javax.mail.FetchProfile.Item.ENVELOPE); add(javax.mail.FetchProfile.Item.FLAGS); add(UIDFolder.FetchProfileItem.UID); add("List-Unsubscribe") }
                f.fetch(msgs, fp)
                for (m in msgs.reversed()) items.put(summary(m, (f as UIDFolder).getUID(m).toString()).put("unsub", m.getHeader("List-Unsubscribe") != null))
            }
            return JSONObject().put("total", n).put("items", items)
        } finally { runCatching { f.close(false) } }
    }

    private fun summary(m: Message, uid: String) = JSONObject().put("uid", uid).put("from", shortAddr(m.from)).put("fromFull", addr(m.from))
        .put("subject", m.subject ?: "(no subject)").put("date", (m.sentDate ?: m.receivedDate)?.time ?: 0L)
        .put("seen", m.isSet(Flags.Flag.SEEN)).put("to", addr(m.getRecipients(Message.RecipientType.TO)))
        .put("starred", runCatching { m.isSet(Flags.Flag.FLAGGED) }.getOrDefault(false))
        .put("important", runCatching { m.flags.contains(Flags(IMPORTANT_KW)) }.getOrDefault(false))

    // ---------------- Local mailbox ----------------
    private fun localList(folder: String): List<Pair<File, JSONObject>> =
        (localDir(folder).listFiles { f -> f.name.endsWith(".eml") } ?: emptyArray()).sortedByDescending { it.name }.map { f ->
            val meta = File(f.path.removeSuffix(".eml") + ".json").takeIf { it.exists() }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
            f to (meta ?: runCatching {
                val m = MimeMessage(session(), f.inputStream().buffered())
                summary(m, f.name.removeSuffix(".eml")).also { File(f.path.removeSuffix(".eml") + ".json").writeText(it.toString()) }
            }.getOrDefault(JSONObject().put("uid", f.name.removeSuffix(".eml")).put("subject", "(unreadable)")))
        }

    /** Save a raw message into a local folder; returns its id. */
    fun saveLocal(folder: String, raw: ByteArray, seen: Boolean = false): String {
        val id = "%013d-%04d".format(System.currentTimeMillis(), (Math.random() * 9999).toInt())
        File(localDir(folder), "$id.eml").writeBytes(raw)
        runCatching {
            val m = MimeMessage(session(), ByteArrayInputStream(raw))
            File(localDir(folder), "$id.json").writeText(summary(m, id).put("seen", seen).toString())
        }
        if (folder == "INBOX" && !seen) MainActivity.instance?.let { a -> a.runOnUiThread { a.notice("New local mail: " + runCatching { MimeMessage(session(), ByteArrayInputStream(raw)).subject }.getOrNull().orEmpty()) } }
        return id
    }
    private fun localFile(folder: String, uid: String) = File(localDir(folder), uid.replace("/", "") + ".eml")
    private fun setLocalSeen(folder: String, uid: String, seen: Boolean) {
        val mf = File(localDir(folder), "$uid.json")
        runCatching { val j = JSONObject(mf.readText()); j.put("seen", seen); mf.writeText(j.toString()) }
    }

    // ---------------- Reading ----------------
    private fun open(id: String, folder: String, uid: String, write: Boolean): Pair<Message, Folder?> {
        if (id == LOCAL) return MimeMessage(session(), localFile(folder, uid).inputStream().buffered()) to null
        val f = store(id).getFolder(folder); f.open(if (write) Folder.READ_WRITE else Folder.READ_ONLY)
        val m = (f as UIDFolder).getMessageByUID(uid.toLong()) ?: run { f.close(false); throw IllegalStateException("That message is gone") }
        return m to f
    }

    fun read(id: String, folder: String, uid: String, markSeen: Boolean = true): JSONObject {
        val (m, f) = open(id, folder, uid, markSeen)
        try {
            var html: String? = null; var text: String? = null
            val atts = JSONArray(); val cids = HashMap<String, String>()
            fun walk(p: Part, path: String) {
                val disp = runCatching { p.disposition }.getOrNull()
                when {
                    p.isMimeType("multipart/*") -> { val mp = p.content as Multipart; for (i in 0 until mp.count) walk(mp.getBodyPart(i), "$path.$i") }
                    p.isMimeType("message/rfc822") && disp == null -> walk(p.content as Part, "$path.0")
                    disp.equals(Part.ATTACHMENT, true) || (p.fileName != null && !p.isMimeType("text/*")) -> {
                        val cid = (p as? MimeBodyPart)?.contentID?.trim('<', '>')
                        if (cid != null && p.isMimeType("image/*") && !disp.equals(Part.ATTACHMENT, true)) {
                            cids[cid] = "data:${p.contentType.substringBefore(';')};base64," + android.util.Base64.encodeToString(p.inputStream.readBytes(), android.util.Base64.NO_WRAP)
                        } else atts.put(JSONObject().put("name", runCatching { MimeUtility.decodeText(p.fileName) }.getOrNull() ?: "attachment").put("size", p.size).put("path", path))
                    }
                    p.isMimeType("text/html") && html == null -> html = p.content.toString()
                    p.isMimeType("text/plain") && text == null -> text = p.content.toString()
                    p.isMimeType("image/*") -> {
                        val cid = (p as? MimeBodyPart)?.contentID?.trim('<', '>')
                        if (cid != null) cids[cid] = "data:${p.contentType.substringBefore(';')};base64," + android.util.Base64.encodeToString(p.inputStream.readBytes(), android.util.Base64.NO_WRAP)
                        else atts.put(JSONObject().put("name", p.fileName ?: "image").put("size", p.size).put("path", path))
                    }
                }
            }
            walk(m, "0")
            var h = html
            if (h != null) cids.forEach { (k, v) -> h = h!!.replace("cid:$k", v) }
            if (markSeen) { if (id == LOCAL) setLocalSeen(folder, uid, true) else runCatching { m.setFlag(Flags.Flag.SEEN, true) } }
            return JSONObject().put("uid", uid).put("from", addr(m.from)).put("to", addr(m.getRecipients(Message.RecipientType.TO)))
                .put("cc", addr(m.getRecipients(Message.RecipientType.CC))).put("replyTo", addr(m.replyTo))
                .put("subject", m.subject ?: "(no subject)").put("date", (m.sentDate ?: m.receivedDate)?.time ?: 0L)
                .put("html", h ?: JSONObject.NULL).put("text", text ?: "").put("attachments", atts)
                .put("messageId", (m as? MimeMessage)?.messageID ?: "").put("unsub", m.getHeader("List-Unsubscribe") != null)
        } finally { f?.let { runCatching { it.close(false) } } }
    }

    /** Save an attachment to Downloads; returns the file path. */
    fun saveAttachment(id: String, folder: String, uid: String, path: String): String {
        val (m, f) = open(id, folder, uid, false)
        try {
            var p: Part = m
            for (seg in path.split('.').drop(1)) p = if (p.isMimeType("message/rfc822")) p.content as Part else (p.content as Multipart).getBodyPart(seg.toInt())
            val name = (runCatching { MimeUtility.decodeText(p.fileName) }.getOrNull() ?: "attachment").replace(Regex("[/\\\\:*?\"<>|]"), "_")
            val dir = app.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: app.filesDir
            var out = File(dir, name); var k = 1
            while (out.exists()) out = File(dir, name.substringBeforeLast('.') + " ($k)" + (if (name.contains('.')) "." + name.substringAfterLast('.') else "")).also { k++ }
            p.inputStream.use { i -> out.outputStream().use { i.copyTo(it) } }
            return out.absolutePath
        } finally { f?.let { runCatching { it.close(false) } } }
    }

    fun delete(id: String, folder: String, uid: String) {
        if (id == LOCAL) {
            val src = localFile(folder, uid)
            if (folder == "Trash") { src.delete(); File(src.path.removeSuffix(".eml") + ".json").delete() }
            else { src.renameTo(File(localDir("Trash"), src.name)); File(src.path.removeSuffix(".eml") + ".json").renameTo(File(localDir("Trash"), "$uid.json")) }
            return
        }
        val (m, f) = open(id, folder, uid, true)
        try {
            val trash = runCatching { store(id).defaultFolder.list("*").firstOrNull { it.fullName.contains("Trash", true) || it.fullName.contains("Deleted", true) || it.fullName.contains("Bin", true) } }.getOrNull()
            if (trash != null && trash.fullName != folder) f!!.copyMessages(arrayOf(m), trash)
            m.setFlag(Flags.Flag.DELETED, true)
        } finally { f?.let { runCatching { it.close(true) } } }
    }

    fun markUnread(id: String, folder: String, uid: String) = setSeen(id, folder, uid, false)

    // ---------------- Unsubscribe and spam ----------------
    /** A message's List-Unsubscribe header: its web and mailto addresses, and whether one-click works. */
    class Unsub(val https: String?, val mailto: String?, val oneClick: Boolean)

    fun unsubscribeInfo(id: String, folder: String, uid: String): Unsub? {
        if (id == LOCAL) return null
        val (m, f) = open(id, folder, uid, false)
        try {
            val h = m.getHeader("List-Unsubscribe")?.joinToString(",") ?: return null
            val parts = Regex("<([^>]+)>").findAll(h).map { it.groupValues[1].trim() }.toList()
            val https = parts.firstOrNull { it.startsWith("https://", true) || it.startsWith("http://", true) }
            val mailto = parts.firstOrNull { it.startsWith("mailto:", true) }
            val post = m.getHeader("List-Unsubscribe-Post")?.joinToString(" ") ?: ""
            return Unsub(https, mailto, https != null && post.contains("One-Click", true))
        } finally { f?.let { runCatching { it.close(false) } } }
    }

    /** Unsubscribe. A one-click request is sent from here; a web page or a mailto is handed back for the page to open. */
    fun unsubscribe(id: String, folder: String, uid: String): JSONObject {
        val u = unsubscribeInfo(id, folder, uid) ?: return JSONObject().put("mode", "none")
        val https = u.https
        if (u.oneClick && https != null) {
            val c = (java.net.URL(https).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "POST"; doOutput = true; connectTimeout = 15000; readTimeout = 15000
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
            c.outputStream.use { it.write("List-Unsubscribe=One-Click".toByteArray()) }
            val code = c.responseCode
            c.disconnect()
            if (code in 200..399) return JSONObject().put("mode", "done")
            return JSONObject().put("mode", "link").put("url", https)
        }
        if (https != null) return JSONObject().put("mode", "link").put("url", https)
        u.mailto?.let { m ->
            val to = m.removePrefix("mailto:").substringBefore('?')
            val subject = runCatching { java.net.URLDecoder.decode(m.substringAfter("subject=", ""), "UTF-8").substringBefore('&') }.getOrDefault("")
            return JSONObject().put("mode", "mailto").put("to", to).put("subject", subject)
        }
        return JSONObject().put("mode", "none")
    }

    /** Report spam: the message goes to this account's Spam (or Junk) folder. */
    fun spam(id: String, folder: String, uid: String) {
        require(id != LOCAL) { "Spam reports are for email accounts" }
        val junk = runCatching { store(id).defaultFolder.list("*").firstOrNull { it.fullName.contains("Spam", true) || it.fullName.contains("Junk", true) } }.getOrNull()
            ?: throw IllegalStateException("This account has no Spam or Junk folder")
        if (junk.fullName == folder) return
        val (m, f) = open(id, folder, uid, true)
        try {
            f!!.copyMessages(arrayOf(m), junk)
            m.setFlag(Flags.Flag.DELETED, true)
        } finally { f?.let { runCatching { it.close(true) } } }
    }
    /** Not spam: a message in Spam (or Junk) goes back to the Inbox. */
    fun notSpam(id: String, folder: String, uid: String) {
        require(id != LOCAL) { "Spam reports are for email accounts" }
        val inbox = store(id).getFolder("INBOX")
        val (m, f) = open(id, folder, uid, true)
        try {
            f!!.copyMessages(arrayOf(m), inbox)
            m.setFlag(Flags.Flag.DELETED, true)
        } finally { f?.let { runCatching { it.close(true) } } }
    }
    fun setSeen(id: String, folder: String, uid: String, seen: Boolean) {
        if (id == LOCAL) { setLocalSeen(folder, uid, seen); return }
        val (m, f) = open(id, folder, uid, true)
        try { m.setFlag(Flags.Flag.SEEN, seen) } finally { f?.let { runCatching { it.close(false) } } }
    }

    // ---------------- Gmail-style actions ----------------
    /** The IMAP keyword that marks a message important (Gmail and most servers understand it). */
    private const val IMPORTANT_KW = "\$Important"

    /** A server folder whose name contains one of the words (Trash, Spam, All Mail…), or null. */
    private fun findFolder(st: Store, words: List<String>): Folder? =
        runCatching { st.defaultFolder.list("*").firstOrNull { f -> words.any { f.fullName.contains(it, true) } } }.getOrNull()

    private fun localUids(folder: String): List<String> =
        (localDir(folder).listFiles { f -> f.name.endsWith(".eml") } ?: emptyArray()).map { it.name.removeSuffix(".eml") }

    /**
     * One action on several messages in one folder. uids = null means every message in the folder.
     * ops: delete, spam, archive, move (arg = folder), star, important, read (arg "on" or "off").
     * Returns how many messages it touched.
     */
    fun bulk(id: String, folder: String, uids: List<String>?, op: String, arg: String = ""): Int {
        if (id == LOCAL) return bulkLocal(folder, uids ?: localUids(folder), op, arg)
        val st = store(id)
        val f = st.getFolder(folder); f.open(Folder.READ_WRITE)
        try {
            val uf = f as UIDFolder
            val msgs: Array<Message> = if (uids == null) f.messages
                else uids.mapNotNull { uf.getMessageByUID(it.toLong()) }.toTypedArray()
            if (msgs.isEmpty()) return 0
            fun moveTo(dest: Folder) { if (dest.fullName != folder) { f.copyMessages(msgs, dest); msgs.forEach { it.setFlag(Flags.Flag.DELETED, true) } } }
            when (op) {
                "delete" -> {
                    val t = findFolder(st, listOf("Trash", "Deleted", "Bin"))
                    if (t != null && t.fullName != folder) moveTo(t) else msgs.forEach { it.setFlag(Flags.Flag.DELETED, true) }
                }
                "spam" -> moveTo(findFolder(st, listOf("Spam", "Junk")) ?: throw IllegalStateException("This account has no Spam or Junk folder"))
                "archive" -> moveTo(findFolder(st, listOf("All Mail", "Archive")) ?: throw IllegalStateException("This account has no Archive folder"))
                "move" -> moveTo(st.getFolder(arg).also { if (!it.exists()) throw IllegalStateException("No folder called $arg") })
                "star" -> msgs.forEach { it.setFlag(Flags.Flag.FLAGGED, arg == "on") }
                "important" -> msgs.forEach { it.setFlags(Flags(IMPORTANT_KW), arg == "on") }
                "read" -> msgs.forEach { it.setFlag(Flags.Flag.SEEN, arg == "on") }
                else -> throw IllegalArgumentException("Unknown action $op")
            }
            return msgs.size
        } finally { runCatching { f.close(true) } }
    }

    private fun bulkLocal(folder: String, uids: List<String>, op: String, arg: String): Int {
        var n = 0
        for (uid in uids) {
            val eml = localFile(folder, uid)
            if (!eml.exists()) continue
            val meta = File(localDir(folder), "$uid.json")
            fun patch(k: String, v: Boolean) = runCatching {
                val j = if (meta.exists()) JSONObject(meta.readText()) else JSONObject()
                meta.writeText(j.put(k, v).toString())
            }
            fun moveTo(dest: String) {
                if (dest == folder) return
                val d = localDir(dest)
                eml.renameTo(File(d, eml.name))
                if (meta.exists()) meta.renameTo(File(d, meta.name))
            }
            when (op) {
                "delete" -> if (folder == "Trash") { eml.delete(); meta.delete() } else moveTo("Trash")
                "spam" -> moveTo("Spam")
                "archive" -> moveTo("Archive")
                "move" -> moveTo(arg)
                "star" -> patch("starred", arg == "on")
                "important" -> patch("important", arg == "on")
                "read" -> patch("seen", arg == "on")
                else -> throw IllegalArgumentException("Unknown action $op")
            }
            n++
        }
        return n
    }

    /** Messages in a folder whose sender, subject or body contain the text. Searches the account's server. */
    fun search(id: String, folder: String, q: String): JSONArray {
        if (q.isBlank()) return JSONArray()
        if (id == LOCAL) return JSONArray(localList(folder).filter { (_, j) ->
            listOf(j.optString("from"), j.optString("fromFull"), j.optString("subject")).any { it.contains(q, true) }
        }.map { it.second }.take(200))
        val f = store(id).getFolder(folder); f.open(Folder.READ_ONLY)
        try {
            val uf = f as UIDFolder
            val found = f.search(OrTerm(arrayOf<SearchTerm>(FromStringTerm(q), SubjectTerm(q), BodyTerm(q))))
            if (found.isEmpty()) return JSONArray()
            f.fetch(found, FetchProfile().apply { add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS); add(UIDFolder.FetchProfileItem.UID) })
            return JSONArray(found.toList().takeLast(200).reversed().map { summary(it, uf.getUID(it).toString()) })
        } finally { runCatching { f.close(false) } }
    }

    /** Blocked senders (lower-case addresses). Their new mail goes to Spam when Firmament checks. */
    fun blocked(): JSONArray = runCatching { JSONArray(prefs().getString("blocked", "[]")) }.getOrDefault(JSONArray())
    private fun setBlocked(list: List<String>) = prefs().edit().putString("blocked", JSONArray(list).toString()).apply()
    fun isBlocked(text: String): Boolean = (0 until blocked().length()).any { text.contains(blocked().getString(it), true) }

    fun unblock(addr: String) = setBlocked((0 until blocked().length()).map { blocked().getString(it) }.filterNot { it.equals(addr.trim(), true) })

    /** Block a sender, and move the mail they already sent to every Inbox into Spam. Returns how many moved. */
    fun blockSender(addr: String): Int {
        val a = addr.trim().lowercase()
        require(Regex("^[^@\\s]+@[^@\\s]+$").matches(a)) { "Not an email address" }
        setBlocked((0 until blocked().length()).map { blocked().getString(it) } + a)
        var moved = 0
        for (id in accountIds()) runCatching {
            if (id == LOCAL) {
                val uids = localList("INBOX").filter { it.second.optString("fromFull").contains(a, true) }.map { it.second.optString("uid") }
                moved += bulkLocal("INBOX", uids, "spam", "")
            } else {
                val f = store(id).getFolder("INBOX"); f.open(Folder.READ_ONLY)
                val uids = try { (f as UIDFolder).let { uf -> f.search(FromStringTerm(a)).map { uf.getUID(it).toString() } } } finally { runCatching { f.close(false) } }
                if (uids.isNotEmpty()) moved += bulk(id, "INBOX", uids, "spam")
            }
        }
        return moved
    }

    // ---------------- Sending ----------------
    /** Compose and send from the Email app. j: {account, to, cc, bcc, subject, text, inReplyTo, attachments:[path]} */
    fun send(j: JSONObject): String {
        val id = j.optString("account", LOCAL)
        val acc = if (id == LOCAL) null else account(id) ?: throw IllegalStateException("No such account")
        val from = if (acc == null) localAddress().ifBlank { "me@firmament.local" } else acc.optString("email")
        val name = acc?.optString("name")?.takeIf { it.isNotBlank() && it.contains(' ') }
        val m = MimeMessage(session())
        m.setFrom(InternetAddress(from, name, "UTF-8"))
        fun rc(t: Message.RecipientType, k: String) = j.optString(k).takeIf { it.isNotBlank() }?.let { m.setRecipients(t, InternetAddress.parse(it.replace(';', ','), false)) }
        rc(Message.RecipientType.TO, "to"); rc(Message.RecipientType.CC, "cc"); rc(Message.RecipientType.BCC, "bcc")
        if (m.allRecipients.isNullOrEmpty()) throw IllegalStateException("Add someone to send it to")
        m.setSubject(j.optString("subject"), "UTF-8")
        j.optString("inReplyTo").takeIf { it.isNotBlank() }?.let { m.setHeader("In-Reply-To", it); m.setHeader("References", it) }
        val files = j.optJSONArray("attachments")
        if (files == null || files.length() == 0) m.setText(j.optString("text"), "UTF-8")
        else {
            val mp = MimeMultipart()
            mp.addBodyPart(MimeBodyPart().apply { setText(j.optString("text"), "UTF-8") })
            for (i in 0 until files.length()) mp.addBodyPart(MimeBodyPart().apply { attachFile(File(files.getString(i))) })
            m.setContent(mp)
        }
        m.sentDate = java.util.Date(); m.setHeader("X-Mailer", "Firmament")
        m.saveChanges()
        val raw = ByteArrayOutputStream().also { m.writeTo(it) }.toByteArray()
        val rcpts = m.allRecipients.map { (it as InternetAddress).address }
        val result = if (acc != null) { smtpThrough(acc, MimeMessage(session(), ByteArrayInputStream(raw)), rcpts); "Sent through ${acc.optString("email")}" }
                     else deliver(from, rcpts, raw, fromApp = true)
        if (acc == null) saveLocal("Sent", raw, seen = true)
        return result
    }

    private fun smtpThrough(acc: JSONObject, m: MimeMessage, rcpts: List<String>) {
        val p = Properties()
        val sec = acc.optString("smtpSecurity", "starttls")
        p["mail.smtp.auth"] = "true"; p["mail.smtp.connectiontimeout"] = "15000"; p["mail.smtp.timeout"] = "30000"
        if (sec == "ssl") p["mail.smtp.ssl.enable"] = "true" else if (sec == "starttls") { p["mail.smtp.starttls.enable"] = "true"; p["mail.smtp.starttls.required"] = "true" }
        val t = session(p).getTransport("smtp")
        t.connect(acc.optString("smtpHost"), acc.optInt("smtpPort", if (sec == "ssl") 465 else 587), acc.optString("user").ifBlank { acc.optString("email") }, acc.optString("password"))
        try { t.sendMessage(m, rcpts.map { InternetAddress(it) }.toTypedArray()) } finally { t.close() }
    }

    private fun isLocalAddr(a: String): Boolean {
        val d = a.substringAfterLast('@', "").lowercase().trim('[', ']')
        return d.isEmpty() || d == "localhost" || d.endsWith(".localhost") || d == "firmament.local" || d.endsWith(".local") || d.endsWith(".test") ||
            d == "127.0.0.1" || d == (lanIp() ?: "-")
    }

    /**
     * Mail from the SMTP server (and Local mail's Send): local addresses land in Local mail; the
     * rest goes out by the delivery setting. Always logged. Returns a short summary.
     */
    fun isRemote(a: String) = !isLocalAddr(a) && delivery() != "keep"

    fun deliver(from: String, rcpts: List<String>, raw: ByteArray, fromApp: Boolean = false): String {
        val (local, remote) = rcpts.partition { isLocalAddr(it) || delivery() == "keep" }
        // Mail from sites is always caught in Local mail (like Mailpit), so you can see what they sent.
        if (!fromApp || local.isNotEmpty()) saveLocal("INBOX", raw)
        val out = StringBuilder()
        if (local.isNotEmpty()) out.append("Kept in Local mail: ${local.joinToString()}. ")
        if (remote.isNotEmpty()) {
            val res = runCatching {
                when (delivery()) {
                    "relay" -> { val acc = account(relayAccount()) ?: throw IllegalStateException("Choose an account to send through in Mail server settings"); smtpThrough(acc, MimeMessage(session(), ByteArrayInputStream(raw)), remote); "Sent through ${acc.optString("email")}" }
                    "direct" -> direct(from, remote, raw)
                    else -> "Kept"
                }
            }
            val msg = res.getOrElse { "Not sent: ${it.message}" }
            out.append(msg)
            log(from, remote, runCatching { MimeMessage(session(), ByteArrayInputStream(raw)).subject }.getOrNull() ?: "", res.isSuccess, msg)
            if (res.isFailure && fromApp) throw IllegalStateException(msg)
        }
        return out.toString().trim()
    }

    /** Straight to each recipient domain's mail server (MX), on port 25. Mobile networks usually block this. */
    private fun direct(from: String, rcpts: List<String>, raw: ByteArray): String {
        val ip = publicIp()
        val results = rcpts.groupBy { it.substringAfterLast('@').lowercase() }.map { (domain, list) ->
            val hosts = mx(domain).ifEmpty { listOf(domain) }
            var last: Throwable? = null
            for (h in hosts) {
                val ok = runCatching {
                    val p = Properties()
                    p["mail.smtp.host"] = h; p["mail.smtp.port"] = "25"; p["mail.smtp.localhost"] = if (ip != null) "[$ip]" else "firmament.local"
                    p["mail.smtp.starttls.enable"] = "true"; p["mail.smtp.ssl.trust"] = "*"; p["mail.smtp.connectiontimeout"] = "12000"; p["mail.smtp.timeout"] = "30000"
                    p["mail.smtp.from"] = from
                    val s = session(p); val t = s.getTransport("smtp"); t.connect()
                    try { t.sendMessage(MimeMessage(s, ByteArrayInputStream(raw)), list.map { InternetAddress(it) }.toTypedArray()) } finally { t.close() }
                }
                if (ok.isSuccess) { last = null; break } else last = ok.exceptionOrNull()
            }
            if (last != null) throw IllegalStateException("$domain: " + (last.message ?: last.toString()).let {
                if (it.contains("connect", true) || it.contains("timed out", true)) "$it (your network probably blocks port 25; choose \"Send through an account\")" else it })
            "Delivered to $domain"
        }
        return results.joinToString("; ")
    }

    private fun mx(domain: String): List<String> = runCatching {
        val c = URL("https://dns.google/resolve?name=${java.net.URLEncoder.encode(domain, "UTF-8")}&type=MX").openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        val a = JSONObject(c.inputStream.readBytes().toString(Charsets.UTF_8)).optJSONArray("Answer") ?: JSONArray()
        (0 until a.length()).map { a.getJSONObject(it).optString("data").split(' ') }.filter { it.size == 2 }
            .sortedBy { it[0].toIntOrNull() ?: 99 }.map { it[1].trimEnd('.') }
    }.getOrDefault(emptyList())

    private fun publicIp(): String? = runCatching {
        (URL("https://api.ipify.org").openConnection() as HttpURLConnection).run { connectTimeout = 6000; readTimeout = 6000; inputStream.readBytes().toString(Charsets.UTF_8).trim() }
    }.getOrNull()

    fun lanIp(): String? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    private fun log(from: String, to: List<String>, subject: String, ok: Boolean, msg: String) {
        val a = runCatching { JSONArray(logFile.readText()) }.getOrDefault(JSONArray())
        val out = JSONArray().put(JSONObject().put("t", System.currentTimeMillis()).put("from", from).put("to", to.joinToString()).put("subject", subject).put("ok", ok).put("msg", msg))
        for (i in 0 until minOf(a.length(), 199)) out.put(a.get(i))
        logFile.writeText(out.toString())
    }
    fun deliveryLog(): JSONArray = runCatching { JSONArray(logFile.readText()) }.getOrDefault(JSONArray())

    /** Check an account's settings by signing in to both servers. */
    fun test(j: JSONObject): String {
        val acc = JSONObject(j.toString()); if (acc.optString("password").isBlank()) acc.optString("id").takeIf { it.isNotBlank() }?.let { account(it) }?.let { acc.put("password", it.optString("password")) }
        val ssl = acc.optString("imapSecurity", "ssl") == "ssl"
        val p = Properties(); if (!ssl) p["mail.imap.starttls.enable"] = "true"
        p["mail.imaps.connectiontimeout"] = "15000"; p["mail.imap.connectiontimeout"] = "15000"
        val user = acc.optString("user").ifBlank { acc.optString("email") }
        session(p).getStore(if (ssl) "imaps" else "imap").apply { connect(acc.optString("imapHost"), acc.optInt("imapPort", if (ssl) 993 else 143), user, acc.optString("password")); close() }
        val sec = acc.optString("smtpSecurity", "starttls")
        val q = Properties(); q["mail.smtp.auth"] = "true"; q["mail.smtp.connectiontimeout"] = "15000"
        if (sec == "ssl") q["mail.smtp.ssl.enable"] = "true" else if (sec == "starttls") q["mail.smtp.starttls.enable"] = "true"
        session(q).getTransport("smtp").apply { connect(acc.optString("smtpHost"), acc.optInt("smtpPort", if (sec == "ssl") 465 else 587), user, acc.optString("password")); close() }
        return "Signed in to both servers"
    }
}

/**
 * A small SMTP server on port 2525 (localhost, or the Wi-Fi network if allowed). Accepts any
 * login (AUTH PLAIN/LOGIN) so apps configured for SMTP work, and hands each message to [Mail.deliver].
 */
object MailServer {
    @Volatile var running = false; private set
    private var server: ServerSocket? = null

    @Synchronized fun start(c: Context) {
        Mail.init(c)
        if (running) return
        val s = runCatching {
            ServerSocket().apply { reuseAddress = true; bind(java.net.InetSocketAddress(if (Mail.lanAccess()) InetAddress.getByName("0.0.0.0") else InetAddress.getLoopbackAddress(), Mail.SMTP_PORT)) }
        }.getOrNull() ?: return
        server = s; running = true
        kotlin.concurrent.thread(isDaemon = true, name = "smtp") {
            while (running) {
                val sock = runCatching { s.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { session(sock) }; runCatching { sock.close() } }
            }
        }
    }
    @Synchronized fun stop() { running = false; runCatching { server?.close() }; server = null }
    fun restart(c: Context) { stop(); start(c) }

    private fun session(sock: Socket) {
        sock.soTimeout = 120_000
        val inp = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
        val out: OutputStream = sock.getOutputStream()
        fun say(s: String) { out.write((s + "\r\n").toByteArray(Charsets.ISO_8859_1)); out.flush() }
        say("220 firmament.local ESMTP Firmament")
        var from = ""; val rcpts = mutableListOf<String>()
        val lan = !sock.inetAddress.isLoopbackAddress
        var authed = false
        val pass = Mail.smtpPassword()
        fun b64(s: String?) = runCatching { String(android.util.Base64.decode((s ?: "").trim(), android.util.Base64.DEFAULT), Charsets.UTF_8) }.getOrDefault("")
        while (true) {
            val line = inp.readLine() ?: return
            val cmd = line.substringBefore(' ').uppercase()
            fun arg() = Regex("<([^>]*)>").find(line)?.groupValues?.get(1) ?: line.substringAfter(':').trim()
            when (cmd) {
                "EHLO" -> { say("250-firmament.local"); say("250-8BITMIME"); say("250-SIZE 52428800"); say("250-AUTH PLAIN LOGIN"); say("250 SMTPUTF8") }
                "HELO" -> say("250 firmament.local")
                "AUTH" -> {
                    // Any username; the password is Firmament's SMTP password (Mail server settings).
                    val parts = line.split(' ')
                    val given = when {
                        parts.getOrNull(1).equals("PLAIN", true) -> b64(if (parts.size > 2) parts[2] else { say("334 "); inp.readLine() }).split('\u0000').lastOrNull()
                        parts.getOrNull(1).equals("LOGIN", true) -> { if (parts.size <= 2) { say("334 VXNlcm5hbWU6"); inp.readLine() }; say("334 UGFzc3dvcmQ6"); b64(inp.readLine()) }
                        else -> { say("504 Unrecognized authentication type"); null }
                    }
                    if (given != null) {
                        if (given == pass) { authed = true; say("235 2.7.0 Authentication successful") }
                        else { say("535 5.7.8 Wrong password: use the SMTP password from Firmament's Mail server settings"); Thread.sleep(1000) }
                    }
                }
                "MAIL" -> { if (lan && !authed) { say("530 5.7.0 Sign in first (Firmament's SMTP password)"); continue }; from = arg(); rcpts.clear(); say("250 OK") }
                "RCPT" -> {
                    val to = arg()
                    if (!authed && Mail.isRemote(to)) say("530 5.7.0 Sign in with Firmament's SMTP password to send outside the phone")
                    else { rcpts += to; say("250 OK") }
                }
                "DATA" -> {
                    if (rcpts.isEmpty()) { say("503 Need RCPT first"); continue }
                    say("354 End data with <CR><LF>.<CR><LF>")
                    val buf = ByteArrayOutputStream()
                    while (true) {
                        val l = inp.readLine() ?: return
                        if (l == ".") break
                        buf.write((if (l.startsWith("..")) l.substring(1) else l).toByteArray(Charsets.ISO_8859_1)); buf.write(13); buf.write(10)
                        if (buf.size() > 52_428_800) { say("552 Too big"); return }
                    }
                    val summary = runCatching { Mail.deliver(from, rcpts.toList(), buf.toByteArray()) }
                    if (summary.isSuccess) say("250 OK: queued") else say("451 ${summary.exceptionOrNull()?.message?.take(200)}")
                    from = ""; rcpts.clear()
                }
                "RSET" -> { from = ""; rcpts.clear(); say("250 OK") }
                "NOOP" -> say("250 OK")
                "VRFY" -> say("252 Cannot VRFY user")
                "QUIT" -> { say("221 Bye"); return }
                "STARTTLS" -> say("454 TLS not available")
                else -> say("502 Command not implemented")
            }
        }
    }
}
