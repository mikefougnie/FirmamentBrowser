package com.firmament.browser

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.X509TrustManager

/**
 * Nearby file sharing with no server anywhere: Firmament speaks the open LocalSend protocol
 * (v2), so it trades files and messages with LocalSend on Windows, Linux, macOS, Android and
 * iPhone, and with other copies of Firmament, on the same Wi-Fi. Devices find each other by
 * multicast (224.0.0.167:53317) or by asking every address on the network; everything travels
 * over HTTPS with a certificate made on this phone, and nothing arrives without your OK.
 */
object FileShare {
    const val PORT = 53317
    private const val GROUP = "224.0.0.167"
    private const val API = "/api/localsend/v2"
    private lateinit var app: Context
    private fun prefs() = app.getSharedPreferences("fileshare", Context.MODE_PRIVATE)

    class Device(val ip: String, val info: JSONObject) {
        val fingerprint get() = info.optString("fingerprint")
        val alias get() = info.optString("alias", ip)
        val port get() = info.optInt("port", PORT)
        val https get() = info.optString("protocol", "https") != "http"
        var seen = System.currentTimeMillis()
    }
    val devices = ConcurrentHashMap<String, Device>()          // by fingerprint
    @Volatile var running = false; private set
    /** The screen's listener: events like {type:"devices"} / {type:"ask",…} / {type:"received",…}. */
    @Volatile var listener: ((JSONObject) -> Unit)? = null
    private fun emit(j: JSONObject) = runCatching { listener?.invoke(j) }

    // ---------------- Identity ----------------
    fun alias(): String = prefs().getString("alias", null) ?: run {
        val words = listOf("Bright", "Quiet", "Swift", "Gentle", "Golden", "Silver", "Brave", "Clever", "Happy", "Kind")
        val things = listOf("Star", "Comet", "Planet", "Nebula", "Orbit", "Galaxy", "Meteor", "Moon", "Aurora", "Horizon")
        val r = SecureRandom(); "${words[r.nextInt(words.size)]} ${things[r.nextInt(things.size)]}".also { prefs().edit().putString("alias", it).apply() }
    }
    fun setAlias(a: String) { prefs().edit().putString("alias", a.trim().take(40).ifBlank { alias() }).apply(); announce() }

    private val keyFile get() = File(app.filesDir, "fileshare.p12")
    private val keyPass = "firmament".toCharArray()
    private var certFingerprint = ""
    private lateinit var sslContext: SSLContext

    /** A self-signed certificate for this phone, made once; its SHA-256 is our fingerprint. */
    private fun loadIdentity() {
        val ks = KeyStore.getInstance("PKCS12")
        if (keyFile.exists()) keyFile.inputStream().use { ks.load(it, keyPass) }
        else {
            ks.load(null, null)
            val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val now = System.currentTimeMillis()
            val name = X500Name("CN=LocalSend User")
            val holder = JcaX509v3CertificateBuilder(name, BigInteger.valueOf(now), Date(now - 86_400_000L), Date(now + 3650L * 86_400_000L), name, kp.public)
                .build(JcaContentSignerBuilder("SHA256withRSA").build(kp.private))
            val cert = JcaX509CertificateConverter().getCertificate(holder)
            ks.setKeyEntry("ls", kp.private, keyPass, arrayOf(cert))
            keyFile.outputStream().use { ks.store(it, keyPass) }
        }
        val cert = ks.getCertificate("ls") as X509Certificate
        certFingerprint = sha256(cert.encoded)
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, keyPass) }
        sslContext = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
    }
    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    fun myInfo(announce: Boolean? = null) = JSONObject().put("alias", alias()).put("version", "2.1")
        .put("deviceModel", "Firmament").put("deviceType", "mobile").put("fingerprint", certFingerprint)
        .put("port", PORT).put("protocol", "https").put("download", false).apply { if (announce != null) put("announce", announce) }

    // ---------------- Start / stop ----------------
    private var server: SSLServerSocket? = null
    private var mcast: MulticastSocket? = null
    private var lock: WifiManager.MulticastLock? = null

    @Synchronized fun start(c: Context) {
        app = c.applicationContext
        if (running) { announce(); return }
        loadIdentity()
        val s = (sslContext.serverSocketFactory.createServerSocket(PORT) as SSLServerSocket)
        server = s; running = true
        kotlin.concurrent.thread(isDaemon = true, name = "share-http") {
            while (running) {
                val sock = runCatching { s.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) { runCatching { handle(sock) }; runCatching { sock.close() } }
            }
        }
        lock = (app.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("firmament-share").apply { setReferenceCounted(false); acquire() }
        kotlin.concurrent.thread(isDaemon = true, name = "share-mcast") { listenMulticast() }
    }

    private fun listenMulticast() {
        val m = try { MulticastSocket(PORT).apply { reuseAddress = true; joinGroup(InetAddress.getByName(GROUP)) } } catch (e: Exception) { return }
        mcast = m
        announce()
        val buf = ByteArray(8192)
        while (running) {
            val p = DatagramPacket(buf, buf.size)
            try { m.receive(p) } catch (e: Exception) { if (!running) return else continue }
            val j = try { JSONObject(String(p.data, 0, p.length, Charsets.UTF_8)) } catch (e: Exception) { continue }
            val ip = p.address.hostAddress ?: continue
            if (j.optString("fingerprint") == certFingerprint) continue
            found(ip, j)
            // Someone new announced: answer with our info so they see us too.
            if (j.optBoolean("announce")) kotlin.concurrent.thread {
                val d = Device(ip, j)
                val ok = runCatching { post(d, "/register", myInfo().toString()).use { it.isSuccessful } }.getOrDefault(false)
                if (!ok) udp(myInfo(announce = false))
            }
        }
    }

    @Synchronized fun stop() {
        running = false
        runCatching { server?.close() }; server = null
        runCatching { mcast?.close() }; mcast = null
        runCatching { lock?.release() }; lock = null
        devices.clear()
    }

    private fun udp(j: JSONObject) = runCatching {
        val b = j.toString().toByteArray()
        java.net.DatagramSocket().use { it.send(DatagramPacket(b, b.size, InetAddress.getByName(GROUP), PORT)) }
    }
    fun announce() { if (running) kotlin.concurrent.thread { udp(myInfo(announce = true)) } }

    private fun found(ip: String, j: JSONObject) {
        val fp = j.optString("fingerprint").ifBlank { return }
        if (fp == certFingerprint) return
        val isNew = !devices.containsKey(fp)
        devices[fp] = Device(ip, j)
        if (isNew) emit(JSONObject().put("type", "devices"))
    }

    /** Ask every address on this Wi-Fi network (when multicast is blocked). */
    fun scan() {
        announce()
        val me = myIp() ?: return
        val base = me.substringBeforeLast('.')
        val pool = java.util.concurrent.Executors.newFixedThreadPool(32)
        for (i in 1..254) {
            val ip = "$base.$i"; if (ip == me) continue
            pool.execute {
                runCatching {
                    val d = Device(ip, JSONObject().put("protocol", "https").put("port", PORT))
                    quick.newCall(Request.Builder().url(url(d, "/register")).post(myInfo().toString().toRequestBody(JSON)).build()).execute().use { r ->
                        if (r.isSuccessful) found(ip, JSONObject(r.body?.string() ?: "{}").apply { if (!has("port")) put("port", PORT); if (!has("protocol")) put("protocol", "https") })
                    }
                }
            }
        }
        pool.shutdown(); pool.awaitTermination(8, TimeUnit.SECONDS)
        emit(JSONObject().put("type", "devices"))
    }

    fun myIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.name.startsWith("rmnet") && !it.name.startsWith("ccmni") }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    // ---------------- Receiving (the HTTPS server) ----------------
    private class Session(val id: String, val from: Device, val files: Map<String, JSONObject>, val tokens: Map<String, String>, val ip: String) {
        val done = HashSet<String>()
    }
    private val sessions = ConcurrentHashMap<String, Session>()
    private val asks = ConcurrentHashMap<String, Pair<CountDownLatch, Array<Boolean>>>()
    @Volatile private var busy: String? = null

    /** The screen's answer to an incoming request. */
    fun answer(askId: String, accept: Boolean) { asks[askId]?.let { it.second[0] = accept; it.first.countDown() } }

    private fun handle(sock: Socket) {
        sock.soTimeout = 60_000
        val inp = BufferedInputStream(sock.getInputStream())
        val out = sock.getOutputStream()
        while (true) {
            val line = readLine(inp) ?: return
            if (line.isBlank()) continue
            val (method, target) = line.split(' ').let { it.getOrNull(0) to (it.getOrNull(1) ?: "/") }
            val headers = HashMap<String, String>()
            while (true) { val h = readLine(inp) ?: return; if (h.isEmpty()) break; h.indexOf(':').takeIf { it > 0 }?.let { headers[h.substring(0, it).trim().lowercase()] = h.substring(it + 1).trim() } }
            val path = target.substringBefore('?')
            val q = target.substringAfter('?', "").split('&').filter { it.contains('=') }.associate { it.substringBefore('=') to Uri.decode(it.substringAfter('=')) }
            val body = bodyStream(inp, headers)
            val ip = sock.inetAddress.hostAddress ?: ""
            val (code, resp) = runCatching { route(method ?: "", path, q, body, ip) }.getOrElse { 500 to JSONObject().put("message", it.message ?: "error").toString() }
            body.drain()
            val bytes = resp.toByteArray()
            out.write(("HTTP/1.1 $code ${if (code < 300) "OK" else "Error"}\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: keep-alive\r\n\r\n").toByteArray())
            out.write(bytes); out.flush()
            if (headers["connection"].equals("close", true)) return
        }
    }

    private fun route(method: String, path: String, q: Map<String, String>, body: Body, ip: String): Pair<Int, String> = when {
        path == "$API/register" && method == "POST" -> {
            runCatching { JSONObject(body.text()) }.getOrNull()?.let { found(ip, it) }
            200 to myInfo().toString()
        }
        path == "$API/info" -> 200 to myInfo().toString()
        path == "$API/prepare-upload" && method == "POST" -> prepare(JSONObject(body.text()), ip)
        path == "$API/upload" && method == "POST" -> upload(q, body, ip)
        path == "$API/cancel" && method == "POST" -> { q["sessionId"]?.let { sessions.remove(it) }; if (busy == q["sessionId"]) busy = null; emit(JSONObject().put("type", "cancelled")); 200 to "" }
        else -> 404 to "{}"
    }

    private fun prepare(j: JSONObject, ip: String): Pair<Int, String> {
        val info = j.optJSONObject("info") ?: return 400 to "{}"
        val filesJ = j.optJSONObject("files") ?: return 400 to "{}"
        if (busy != null && sessions.containsKey(busy!!)) return 409 to "{}"
        val from = Device(ip, info); found(ip, info)
        val files = filesJ.keys().asSequence().associateWith { filesJ.getJSONObject(it) }
        // A text message: show it, nothing to transfer.
        val only = files.values.singleOrNull()
        val isText = only != null && only.optString("fileType").startsWith("text/plain") && only.has("preview") && files.size == 1
        val askId = "a" + System.nanoTime()
        val latch = CountDownLatch(1); val ans = arrayOf(false)
        asks[askId] = latch to ans
        emit(JSONObject().put("type", "ask").put("id", askId).put("from", from.alias).put("model", info.optString("deviceModel"))
            .put("text", if (isText) only!!.optString("preview") else JSONObject.NULL)
            .put("files", org.json.JSONArray(files.values.map { JSONObject().put("name", it.optString("fileName")).put("size", it.optLong("size")) })))
        MainActivity.instance?.let { m -> m.runOnUiThread { m.notice("${from.alias} wants to send you ${if (isText) "a message" else "${files.size} file" + (if (files.size == 1) "" else "s")}. Open F › Send / Receive Files.", true) } }
        val answered = latch.await(90, TimeUnit.SECONDS); asks.remove(askId)
        if (!answered || !ans[0]) return 403 to "{}"
        if (isText) { saveText(from.alias, only!!.optString("preview")); return 204 to "" }
        val sid = "s" + System.nanoTime()
        val tokens = files.keys.associateWith { "t" + SecureRandom().nextLong().toString(36) }
        sessions[sid] = Session(sid, from, files, tokens, ip); busy = sid
        return 200 to JSONObject().put("sessionId", sid).put("files", JSONObject(tokens)).toString()
    }

    private fun upload(q: Map<String, String>, body: Body, ip: String): Pair<Int, String> {
        val s = sessions[q["sessionId"] ?: ""] ?: return 403 to "{}"
        val fid = q["fileId"] ?: return 400 to "{}"
        if (s.ip != ip || s.tokens[fid] != q["token"]) return 403 to "{}"
        val meta = s.files[fid] ?: return 400 to "{}"
        val name = meta.optString("fileName", "file").replace(Regex("[\\\\:*?\"<>|]"), "_").split('/').filter { it.isNotBlank() && it != ".." }.joinToString("/").ifBlank { "file" }
        val md = MessageDigest.getInstance("SHA-256")
        val saved = save(name, meta.optString("fileType").ifBlank { "application/octet-stream" }) { o ->
            val buf = ByteArray(65536); var total = 0L; val size = meta.optLong("size")
            var lastEmit = 0L
            while (true) {
                val n = body.read(buf); if (n < 0) break
                o.write(buf, 0, n); md.update(buf, 0, n); total += n
                if (System.currentTimeMillis() - lastEmit > 300) { lastEmit = System.currentTimeMillis(); emit(JSONObject().put("type", "progress").put("name", name).put("done", total).put("size", size)) }
            }
        }
        val want = meta.optString("sha256")
        if (want.isNotBlank() && !want.equals(md.digest().joinToString("") { "%02x".format(it) }, true)) { saved.second(); return 422 to "{}" }
        synchronized(s) { s.done += fid; if (s.done.size == s.files.size) { sessions.remove(s.id); if (busy == s.id) busy = null } }
        if (name.equals(SitesSync.FILE_NAME, true)) {
            // A sites zip from another phone: merge it into the Sites folder. The zip stays in Downloads.
            // Merge on a background thread: a database import can take minutes, and the sender must not time out waiting.
            val from = s.from.alias
            val zip = saved.first
            Thread {
                val merged = if (Premium.isPremium) runCatching { SitesSync.unpack(app, zip) }.getOrNull() else null
                val text = if (merged == null) "Couldn't update sites from $from"
                    else "Sites updated from $from: ${merged.files} file(s), ${merged.databases} database(s)" +
                        if (merged.failed.isNotEmpty()) "; ${merged.failed.size} failed" else ""
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(app, text, android.widget.Toast.LENGTH_LONG).show()
                }
            }.start()
        }
        log(JSONObject().put("dir", "in").put("who", s.from.alias).put("name", name).put("size", meta.optLong("size")).put("uri", saved.first.toString()).put("t", System.currentTimeMillis()))
        emit(JSONObject().put("type", "received").put("name", name).put("from", s.from.alias))
        return 200 to ""
    }

    /** Saves into Downloads/Firmament (where the Files app sees it). Returns the uri and an undo. */
    private fun save(name: String, mime: String, write: (OutputStream) -> Unit): Pair<Uri, () -> Unit> {
        val display = name.substringAfterLast('/')
        val sub = name.substringBeforeLast('/', "").let { if (it.isBlank()) "" else "/$it" }
        if (Build.VERSION.SDK_INT >= 29) {
            val cr = app.contentResolver
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, display); put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Firmament$sub"); put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw IllegalStateException("Can't save $display")
            try { cr.openOutputStream(uri)!!.use(write) } catch (e: Exception) { cr.delete(uri, null, null); throw e }
            cr.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            return uri to { runCatching { cr.delete(uri, null, null) }; Unit }
        }
        val dir = File(app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Firmament$sub").apply { mkdirs() }
        var f = File(dir, display); var k = 1
        while (f.exists()) f = File(dir, display.substringBeforeLast('.') + " ($k)" + (if (display.contains('.')) "." + display.substringAfterLast('.') else "")).also { k++ }
        f.outputStream().use(write)
        return Uri.fromFile(f) to { f.delete(); Unit }
    }

    private fun saveText(who: String, text: String) {
        log(JSONObject().put("dir", "in").put("who", who).put("text", text).put("t", System.currentTimeMillis()))
        emit(JSONObject().put("type", "message").put("from", who).put("text", text))
    }

    // ---------------- Sending ----------------
    private val JSON = "application/json".toMediaTypeOrNull()
    private val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
        override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
    private fun client(timeoutSec: Long) = OkHttpClient.Builder()
        .sslSocketFactory(SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), SecureRandom()) }.socketFactory, trustAll)
        .hostnameVerifier { _, _ -> true }
        .connectTimeout(timeoutSec.coerceAtMost(10), TimeUnit.SECONDS).readTimeout(timeoutSec, TimeUnit.SECONDS).writeTimeout(timeoutSec, TimeUnit.SECONDS)
        // Devices are trusted by the certificate fingerprint they announced (pinned here), as LocalSend does.
        .addNetworkInterceptor { chain ->
            val r = chain.proceed(chain.request())
            val want = chain.request().header("X-Fm-Pin")
            val got = (chain.connection()?.handshake()?.peerCertificates?.firstOrNull() as? X509Certificate)?.let { sha256(it.encoded) }
            if (!want.isNullOrBlank() && got != null && !want.equals(got, true)) { r.close(); throw java.io.IOException("That device's certificate changed. Refresh the list and try again.") }
            r
        }.build()
    private val quick by lazy { client(2) }
    private val normal by lazy { client(120) }
    private val slow by lazy { client(3600) }

    private fun url(d: Device, path: String, q: String = "") = "${if (d.https) "https" else "http"}://${d.ip}:${d.port}$API$path$q"
    private fun post(d: Device, path: String, json: String, q: String = "", c: OkHttpClient = normal) =
        c.newCall(Request.Builder().url(url(d, path, q)).header("X-Fm-Pin", if (d.https) d.fingerprint else "").post(json.toRequestBody(JSON)).build()).execute()

    /** Send files (content uris) or a text message to [fp]. Blocks; returns a summary. */
    fun send(fp: String, uris: List<Uri>, text: String?, progress: (String, Long, Long) -> Unit): String {
        val d = devices[fp] ?: throw IllegalStateException("That device isn't nearby any more. Refresh the list.")
        val files = JSONObject(); val src = HashMap<String, Uri>()
        if (text != null) {
            files.put("t0", JSONObject().put("id", "t0").put("fileName", "message.txt").put("size", text.toByteArray().size).put("fileType", "text/plain").put("preview", text))
        } else uris.forEachIndexed { i, u ->
            val id = "f$i"; src[id] = u
            val (name, size) = nameSize(u)
            files.put(id, JSONObject().put("id", id).put("fileName", name).put("size", size).put("fileType", app.contentResolver.getType(u) ?: "application/octet-stream"))
        }
        val r = post(d, "/prepare-upload", JSONObject().put("info", myInfo()).put("files", files).toString(), c = slow)
        val code = r.code; val body = r.body?.string() ?: ""; r.close()
        when (code) {
            204 -> { log(JSONObject().put("dir", "out").put("who", d.alias).put("text", text ?: "").put("t", System.currentTimeMillis())); return if (text != null) "Message delivered" else "Nothing needed sending" }
            200 -> {}
            401 -> throw IllegalStateException("${d.alias} needs a PIN. Turn off the PIN in its LocalSend settings.")
            403 -> throw IllegalStateException("${d.alias} declined")
            409 -> throw IllegalStateException("${d.alias} is busy with another transfer")
            else -> throw IllegalStateException("${d.alias} answered $code")
        }
        val j = JSONObject(body); val sid = j.getString("sessionId"); val tokens = j.optJSONObject("files") ?: JSONObject()
        if (text != null && tokens.has("t0")) {
            val bytes = text.toByteArray()
            slow.newCall(Request.Builder().url(url(d, "/upload", "?sessionId=$sid&fileId=t0&token=${tokens.getString("t0")}")).header("X-Fm-Pin", d.fingerprint)
                .post(bytes.toRequestBody("text/plain".toMediaTypeOrNull())).build()).execute().close()
            return "Message delivered"
        }
        var sent = 0
        for (id in tokens.keys()) {
            val u = src[id] ?: continue
            val meta = files.getJSONObject(id); val size = meta.optLong("size"); val name = meta.optString("fileName")
            val rb = object : RequestBody() {
                override fun contentType() = "application/octet-stream".toMediaTypeOrNull()
                override fun contentLength() = if (size > 0) size else -1
                override fun writeTo(sink: BufferedSink) {
                    app.contentResolver.openInputStream(u)!!.use { i ->
                        val buf = ByteArray(65536); var total = 0L; var last = 0L
                        while (true) { val n = i.read(buf); if (n < 0) break; sink.write(buf, 0, n); total += n
                            if (System.currentTimeMillis() - last > 300) { last = System.currentTimeMillis(); progress(name, total, size) } }
                    }
                }
            }
            slow.newCall(Request.Builder().url(url(d, "/upload", "?sessionId=$sid&fileId=$id&token=${tokens.getString(id)}")).header("X-Fm-Pin", d.fingerprint).post(rb).build()).execute().use { res ->
                if (!res.isSuccessful) throw IllegalStateException("$name: ${d.alias} answered ${res.code}")
            }
            sent++
            log(JSONObject().put("dir", "out").put("who", d.alias).put("name", name).put("size", size).put("t", System.currentTimeMillis()))
        }
        return "Sent $sent file" + (if (sent == 1) "" else "s") + " to ${d.alias}" + (if (sent < uris.size) " (${uris.size - sent} declined)" else "")
    }

    private fun nameSize(u: Uri): Pair<String, Long> {
        var name = u.lastPathSegment ?: "file"; var size = -1L
        runCatching {
            app.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) { c.getString(0)?.let { name = it }; if (!c.isNull(1)) size = c.getLong(1) }
            }
        }
        if (size < 0) size = runCatching { app.contentResolver.openInputStream(u)!!.use { i -> var t = 0L; val b = ByteArray(65536); while (true) { val n = i.read(b); if (n < 0) break; t += n }; t } }.getOrDefault(0L)
        return name to size
    }

    // ---------------- History ----------------
    private val logFile get() = File(app.filesDir, "fileshare-log.json")
    @Synchronized private fun log(j: JSONObject) {
        val a = runCatching { org.json.JSONArray(logFile.readText()) }.getOrDefault(org.json.JSONArray())
        val out = org.json.JSONArray().put(j); for (i in 0 until minOf(a.length(), 99)) out.put(a.get(i))
        logFile.writeText(out.toString())
    }
    fun history(): org.json.JSONArray = runCatching { org.json.JSONArray(logFile.readText()) }.getOrDefault(org.json.JSONArray())
    fun clearHistory() { logFile.delete() }

    // ---------------- Minimal HTTP body reading ----------------
    private fun readLine(i: InputStream): String? {
        val b = ByteArrayOutputStream()
        while (true) { val c = i.read(); if (c < 0) return if (b.size() == 0) null else b.toString("ISO-8859-1"); if (c == '\n'.code) break; if (c != '\r'.code) b.write(c); if (b.size() > 16384) return null }
        return b.toString("ISO-8859-1")
    }
    private class Body(private val i: InputStream, private var left: Long, private val chunked: Boolean) {
        private var chunkLeft = 0L; private var ended = false
        fun read(buf: ByteArray): Int {
            if (chunked) {
                if (ended) return -1
                if (chunkLeft == 0L) {
                    val l = readLine(i) ?: return -1
                    chunkLeft = l.substringBefore(';').trim().toLongOrNull(16) ?: return -1
                    if (chunkLeft == 0L) { while ((readLine(i) ?: "").isNotEmpty()) {}; ended = true; return -1 }
                }
                val n = i.read(buf, 0, minOf(buf.size.toLong(), chunkLeft).toInt()); if (n < 0) return -1
                chunkLeft -= n; if (chunkLeft == 0L) readLine(i)
                return n
            }
            if (left <= 0) return -1
            val n = i.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n < 0) return -1
            left -= n; return n
        }
        fun text(): String { val o = ByteArrayOutputStream(); val b = ByteArray(8192); while (true) { val n = read(b); if (n < 0) break; o.write(b, 0, n); if (o.size() > 10_000_000) break }; return o.toString("UTF-8") }
        fun drain() { val b = ByteArray(8192); while (read(b) >= 0) {} }
    }
    private fun bodyStream(i: InputStream, h: Map<String, String>) =
        Body(i, h["content-length"]?.toLongOrNull() ?: 0L, h["transfer-encoding"]?.contains("chunked", true) == true)
}
