package com.firmament.browser

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.telephony.TelephonyManager
import android.webkit.JavascriptInterface
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import com.firmament.browser.net.CaptureVpnService
import com.firmament.browser.net.NetLog
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Network Tools: identify the network, ping, port check, HTTP timing, DNS, traceroute,
 * speed test, and traffic capture. Each tool tries the most capable method first and
 * quietly falls back (e.g. ICMP ping → TCP connect timing; device capture → Firmament's
 * own tab traffic).
 */
class NetToolsTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "nettools/index.html"
    override fun bridge(): Any = NetBridge()

    private val jobs = ConcurrentHashMap<String, () -> Unit>()          // id -> cancel
    private val http by lazy { OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }

    private var vpnCb: String? = null
    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val cb = vpnCb ?: return@registerForActivityResult; vpnCb = null
        if (r.resultCode == android.app.Activity.RESULT_OK) startVpnThen(cb) else emit(cb, JSONObject().put("ok", false).put("why", "denied"))
    }
    private val locPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (hasWeb) web.evaluateJavascript("window.refreshInfo && refreshInfo()", null)
    }
    private var savePcapFrom: java.io.File? = null
    private val savePcap = registerForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.tcpdump.pcap")) { uri ->
        val f = savePcapFrom ?: return@registerForActivityResult
        if (uri != null) runCatching {
            CaptureVpnService.recorder?.flush()
            contentResolver.openOutputStream(uri, "wt")?.use { o -> f.inputStream().use { it.copyTo(o) } }; toast("Saved ${f.length() / 1024} KB")
        }.onFailure { toast("Couldn't save: ${it.message}") }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("tab")?.let { t -> if (hasWeb) web.evaluateJavascript("window.showTab && showTab(${JSONObject.quote(t)})", null) }
    }

    override fun destroy() {
        jobs.values.forEach { runCatching { it() } }
        NetLog.observing = false
        super.destroy()
    }

    /** Send an event to the page: fmEvent(id, data). */
    private fun emit(id: String, data: JSONObject) = runOnUiThread {
        if (hasWeb) web.evaluateJavascript("window.fmEvent && fmEvent(${JSONObject.quote(id)}, $data)", null)
    }

    private fun startVpnThen(cb: String) {
        CaptureVpnService.lastError = ""
        CaptureVpnService.start(this)
        thread {
            val end = System.currentTimeMillis() + 4000
            while (!CaptureVpnService.running && CaptureVpnService.lastError.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(100)
            emit(cb, JSONObject().put("ok", CaptureVpnService.running).put("why", CaptureVpnService.lastError))
        }
    }

    private fun appName(uid: Int): String = when {
        uid < 0 -> ""
        uid == 0 -> "root"
        uid == 1000 -> "Android system"
        uid == android.os.Process.myUid() -> "Firmament"
        else -> {
            val pm = packageManager
            val pkgs = pm.getPackagesForUid(uid)
            pkgs?.firstOrNull()?.let { p -> runCatching { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() }.getOrDefault(p) }
                ?: pm.getNameForUid(uid) ?: "uid $uid"
        }
    }
    private val appNames = ConcurrentHashMap<Int, String>()

    inner class NetBridge : BaseBridge() {

        @JavascriptInterface fun cancel(id: String) { jobs.remove(id)?.invoke() }
        /** The tab to open first (from the menu), once. */
        @JavascriptInterface fun initialTab(): String = (intent.getStringExtra("tab") ?: "").also { intent.removeExtra("tab") }

        // ---------------------------------------------------------- identify the network
        @android.annotation.SuppressLint("MissingPermission") // every phone-state call below is wrapped in runCatching
        @JavascriptInterface fun netInfo(): String {
            val o = JSONObject()
            val cm = getSystemService(ConnectivityManager::class.java)
            val n = cm.activeNetwork
            val caps = n?.let { cm.getNetworkCapabilities(it) }
            val lp = n?.let { cm.getLinkProperties(it) }
            if (n == null || caps == null) return o.put("connected", false).toString()
            val type = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "Bluetooth tether"
                else -> "Other"
            }
            o.put("connected", true).put("type", type)
                .put("internet", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
                .put("validated", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                .put("captive", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL))
                .put("metered", !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
                .put("vpn", caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
                .put("downKbps", caps.linkDownstreamBandwidthKbps).put("upKbps", caps.linkUpstreamBandwidthKbps)
            if (Build.VERSION.SDK_INT >= 29) caps.signalStrength.takeIf { it != Int.MIN_VALUE }?.let { o.put("signal", it) }
            lp?.let { l ->
                o.put("iface", l.interfaceName ?: "")
                o.put("addresses", JSONArray(l.linkAddresses.map { it.toString() }))
                o.put("dns", JSONArray(l.dnsServers.map { it.hostAddress }))
                o.put("gateway", JSONArray(l.routes.filter { it.isDefaultRoute && it.gateway != null }.mapNotNull { it.gateway?.hostAddress }.distinct()))
                o.put("domains", l.domains ?: "")
                if (Build.VERSION.SDK_INT >= 28) o.put("privateDns", if (l.isPrivateDnsActive) (l.privateDnsServerName ?: "automatic") else "off")
                if (Build.VERSION.SDK_INT >= 29) o.put("mtu", l.mtu)
                l.httpProxy?.let { o.put("proxy", "${it.host}:${it.port}") }
            }
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) runCatching {
                @Suppress("DEPRECATION")
                val wi = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager).connectionInfo
                val ssid = wi.ssid?.trim('"')
                val known = ssid != null && ssid != "<unknown ssid>" && ssid.isNotBlank()
                o.put("ssid", if (known) ssid else "").put("ssidHidden", !known)
                    .put("needsLocation", !known && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                o.put("rssi", wi.rssi).put("linkMbps", wi.linkSpeed).put("freqMHz", wi.frequency)
                if (known && wi.bssid != null && wi.bssid != "02:00:00:00:00:00") o.put("bssid", wi.bssid)
                if (Build.VERSION.SDK_INT >= 29) { o.put("txMbps", wi.txLinkSpeedMbps).put("rxMbps", wi.rxLinkSpeedMbps) }
                if (Build.VERSION.SDK_INT >= 30) o.put("wifiStandard", when (wi.wifiStandard) { 4 -> "Wi-Fi 4 (802.11n)"; 5 -> "Wi-Fi 5 (802.11ac)"; 6 -> "Wi-Fi 6 (802.11ax)"; 7 -> "Wi-Fi 7 (802.11be)"; 1 -> "802.11a/b/g"; else -> "" })
                o.put("band", when { wi.frequency in 2400..2500 -> "2.4 GHz"; wi.frequency in 4900..5900 -> "5 GHz"; wi.frequency > 5900 -> "6 GHz"; else -> "" })
            }
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) runCatching {
                val tm = getSystemService(TelephonyManager::class.java)
                o.put("carrier", tm.networkOperatorName ?: "").put("sim", tm.simOperatorName ?: "")
                o.put("roaming", tm.isNetworkRoaming)
                runCatching { o.put("radio", radioName(tm.dataNetworkType)) }
            }
            o.put("capturing", CaptureVpnService.running)
            return o.toString()
        }

        @JavascriptInterface fun askLocation() = runOnUiThread { locPerm.launch(Manifest.permission.ACCESS_FINE_LOCATION) }

        /** Public IP, provider and location: ipinfo.io, falling back to Cloudflare's trace. */
        @JavascriptInterface fun publicInfo(id: String) = thread {
            val o = JSONObject()
            runCatching {
                http.newCall(Request.Builder().url("https://ipinfo.io/json").header("Accept", "application/json").build()).execute().use { r ->
                    val j = JSONObject(r.body!!.string())
                    o.put("ip", j.optString("ip")).put("isp", j.optString("org")).put("city", j.optString("city"))
                        .put("region", j.optString("region")).put("country", j.optString("country")).put("host", j.optString("hostname"))
                }
            }
            runCatching {
                http.newCall(Request.Builder().url("https://www.cloudflare.com/cdn-cgi/trace").build()).execute().use { r ->
                    val m = r.body!!.string().lines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
                    if (o.optString("ip").isEmpty()) o.put("ip", m["ip"]).put("country", m["loc"])
                    o.put("edge", m["colo"] ?: "").put("httpVersion", m["http"] ?: "").put("tls", m["tls"] ?: "").put("warp", m["warp"] ?: "")
                    if ((m["ip"] ?: "").contains(':')) o.put("ipv6", m["ip"])
                }
            }
            // Second address family, if any (IPv4 vs IPv6)
            runCatching {
                http.newCall(Request.Builder().url("https://api64.ipify.org").build()).execute().use { r -> val ip = r.body!!.string().trim(); if (ip.contains(':')) o.put("ipv6", ip) }
            }
            o.put("online", o.optString("ip").isNotEmpty())
            emit(id, o)
        }

        // ---------------------------------------------------------- ping
        /** ICMP ping through Android's ping command; falls back to timing TCP connections. */
        @JavascriptInterface fun ping(host: String, count: Int, id: String) = thread {
            val h = host.trim().removePrefix("http://").removePrefix("https://").substringBefore('/').substringBefore(':')
            val v6 = h.contains(':')
            val cmd = listOf(if (v6) "/system/bin/ping6" else "/system/bin/ping", "-c", count.coerceIn(1, 100).toString(), "-W", "2", h)
            var gotReply = false; var cancelled = false
            val ok = runCatching {
                val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
                jobs[id] = { cancelled = true; p.destroy() }
                p.inputStream.bufferedReader().forEachLine { line ->
                    if (" bytes from " in line) gotReply = true
                    emit(id, JSONObject().put("line", line))
                }
                p.waitFor(); jobs.remove(id)
                p.exitValue() == 0 || gotReply
            }.getOrDefault(false)
            if (!ok && !gotReply && !cancelled) {
                // ICMP blocked or not allowed: time TCP connections instead (443, then 80).
                emit(id, JSONObject().put("line", "ICMP got no reply; timing TCP connections instead (many servers block ping)…"))
                tcpPing(h, count, id)
            }
            emit(id, JSONObject().put("done", true))
        }

        private fun tcpPing(h: String, count: Int, id: String) {
            var stop = false; jobs[id] = { stop = true }
            val addr = runCatching { InetAddress.getByName(h) }.getOrNull() ?: run { emit(id, JSONObject().put("line", "Couldn't find $h")); return }
            val port = listOf(443, 80).firstOrNull { p -> runCatching { Socket().use { it.connect(InetSocketAddress(addr, p), 2000) }; true }.getOrDefault(false) }
                ?: run { emit(id, JSONObject().put("line", "No reply on ports 443 or 80 either.")); return }
            val times = mutableListOf<Double>()
            for (i in 1..count.coerceIn(1, 100)) {
                if (stop) break
                val t0 = System.nanoTime()
                val r = runCatching { Socket().use { it.connect(InetSocketAddress(addr, port), 3000) } }
                val ms = (System.nanoTime() - t0) / 1e6
                if (r.isSuccess) { times += ms; emit(id, JSONObject().put("line", "tcp connect to ${addr.hostAddress}:$port seq=$i time=${"%.1f".format(ms)} ms")) }
                else emit(id, JSONObject().put("line", "seq=$i: ${r.exceptionOrNull()?.message}"))
                Thread.sleep(700)
            }
            if (times.isNotEmpty()) emit(id, JSONObject().put("line", "--- ${times.size}/$count answered, min/avg/max = ${"%.1f/%.1f/%.1f".format(times.min(), times.average(), times.max())} ms"))
            jobs.remove(id)
        }

        // ---------------------------------------------------------- ports
        @JavascriptInterface fun portCheck(host: String, ports: String, id: String) = thread {
            val addr = runCatching { InetAddress.getByName(host.trim()) }.getOrNull()
                ?: return@thread emit(id, JSONObject().put("error", "Couldn't find ${host.trim()}"))
            emit(id, JSONObject().put("ip", addr.hostAddress))
            val list = ports.split(',', ' ').flatMap { p ->
                if ('-' in p) { val (a, b) = p.split('-').map { it.trim().toIntOrNull() ?: 0 }; (a..minOf(b, a + 1023)).toList() } else listOfNotNull(p.trim().toIntOrNull())
            }.filter { it in 1..65535 }.distinct().take(1024)
            val pool = java.util.concurrent.Executors.newFixedThreadPool(32)
            jobs[id] = { pool.shutdownNow() }
            list.forEach { port -> pool.execute {
                val t0 = System.nanoTime()
                val r = runCatching { Socket().use { it.connect(InetSocketAddress(addr, port), 2500) } }
                val ms = (System.nanoTime() - t0) / 1e6
                val e = r.exceptionOrNull()
                val state = when { r.isSuccess -> "open"; e?.message?.contains("refused", true) == true -> "closed"; else -> "filtered" }
                emit(id, JSONObject().put("port", port).put("state", state).put("ms", ms).put("service", SERVICES[port] ?: ""))
            } }
            pool.shutdown(); pool.awaitTermination(5, TimeUnit.MINUTES); jobs.remove(id)
            emit(id, JSONObject().put("done", true))
        }

        // ---------------------------------------------------------- HTTP timing
        @JavascriptInterface fun httpTiming(urlIn: String, method: String, id: String) = thread {
            var url = urlIn.trim().let { if ("://" in it) it else "https://$it" }
            val hops = JSONArray()
            try {
                repeat(10) {
                    val t = JSONObject(); val start = System.nanoTime()
                    fun mark(k: String) { t.put(k, (System.nanoTime() - start) / 1e6) }
                    val client = http.newBuilder().followRedirects(false).followSslRedirects(false)
                        .eventListener(object : EventListener() {
                            override fun dnsStart(call: Call, domainName: String) = mark("dnsStart")
                            override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) { mark("dnsEnd"); t.put("ips", JSONArray(inetAddressList.map { it.hostAddress })) }
                            override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) { mark("connectStart"); t.put("remote", inetSocketAddress.address?.hostAddress + ":" + inetSocketAddress.port) }
                            override fun secureConnectStart(call: Call) = mark("tlsStart")
                            override fun secureConnectEnd(call: Call, handshake: okhttp3.Handshake?) {
                                mark("tlsEnd")
                                handshake?.let { h ->
                                    t.put("tls", h.tlsVersion.javaName + " · " + h.cipherSuite.javaName)
                                    (h.peerCertificates.firstOrNull() as? java.security.cert.X509Certificate)?.let { c ->
                                        t.put("cert", JSONObject().put("subject", c.subjectX500Principal.name).put("issuer", c.issuerX500Principal.name)
                                            .put("expires", java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(c.notAfter))
                                            .put("daysLeft", (c.notAfter.time - System.currentTimeMillis()) / 86_400_000))
                                    }
                                }
                            }
                            override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: okhttp3.Protocol?) = mark("connectEnd")
                            override fun requestHeadersStart(call: Call) = mark("sendStart")
                            override fun responseHeadersStart(call: Call) = mark("firstByte")
                            override fun responseBodyEnd(call: Call, byteCount: Long) { mark("done"); t.put("bytes", byteCount) }
                        }).build()
                    val req = Request.Builder().url(url).header("User-Agent", "Firmament/${appVersion(this@NetToolsTool)} (Network Tools)")
                        .method(if (method == "HEAD") "HEAD" else "GET", null).build()
                    jobs[id] = { client.dispatcher.cancelAll() }
                    client.newCall(req).execute().use { r ->
                        r.body?.source()?.let { s -> val b = okio.Buffer(); while (s.read(b, 65_536) != -1L) b.clear() }
                        if (!t.has("done")) mark("done")
                        val hs = JSONArray(); r.headers.forEach { (k, v) -> hs.put(JSONArray().put(k).put(v)) }
                        t.put("url", url).put("status", r.code).put("message", r.message).put("protocol", r.protocol.toString()).put("headers", hs)
                        hops.put(t)
                        val loc = r.header("Location")
                        if (r.code in 300..399 && loc != null) url = r.request.url.resolve(loc)?.toString() ?: return@thread emit(id, JSONObject().put("hops", hops))
                        else return@thread emit(id, JSONObject().put("hops", hops))
                    }
                }
                emit(id, JSONObject().put("hops", hops).put("error", "Too many redirects"))
            } catch (e: Exception) {
                emit(id, JSONObject().put("hops", hops).put("error", e.message ?: e.toString()))
            } finally { jobs.remove(id) }
        }

        // ---------------------------------------------------------- DNS
        /** The phone's own resolver, plus every record type over DNS-over-HTTPS (Cloudflare, then Google). */
        @JavascriptInterface fun dns(name: String, types: String, id: String) = thread {
            val n = name.trim().removePrefix("http://").removePrefix("https://").substringBefore('/')
            val o = JSONObject().put("name", n)
            val t0 = System.nanoTime()
            runCatching { InetAddress.getAllByName(n).map { it.hostAddress } }.onSuccess {
                o.put("system", JSONArray(it)).put("systemMs", (System.nanoTime() - t0) / 1e6)
            }.onFailure { o.put("systemError", it.message ?: "not found") }
            // Reverse lookup for IP addresses
            val isIp = Regex("^[0-9.]+$|:").containsMatchIn(n)
            val q = if (isIp) ptrName(n) else n
            val tl = if (isIp) listOf("PTR") else types.split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }
            val recs = JSONArray()
            for (t in tl) {
                var got = false
                for (base in listOf("https://cloudflare-dns.com/dns-query", "https://dns.google/resolve")) {
                    val r = runCatching {
                        http.newCall(Request.Builder().url("$base?name=${java.net.URLEncoder.encode(q, "UTF-8")}&type=$t").header("Accept", "application/dns-json").build())
                            .execute().use { JSONObject(it.body!!.string()) }
                    }.getOrNull() ?: continue
                    r.optJSONArray("Answer")?.let { a -> for (i in 0 until a.length()) { val x = a.getJSONObject(i); recs.put(JSONObject().put("type", TYPES[x.optInt("type")] ?: x.optInt("type").toString()).put("name", x.optString("name")).put("ttl", x.optInt("TTL")).put("data", x.optString("data"))) } }
                    if (r.optInt("Status") == 3) o.put("nxdomain", true)
                    o.put("via", base.substringAfter("//").substringBefore('/')); got = true; break
                }
                if (!got) o.put("dohError", "DNS-over-HTTPS unavailable; showing the phone's own answer only")
            }
            emit(id, o.put("records", recs))
        }

        // ---------------------------------------------------------- traceroute
        @JavascriptInterface fun traceroute(host: String, id: String) = thread {
            val h = host.trim().removePrefix("http://").removePrefix("https://").substringBefore('/')
            val target = runCatching { InetAddress.getByName(h) }.getOrNull()
                ?: return@thread emit(id, JSONObject().put("error", "Couldn't find $h").put("done", true))
            emit(id, JSONObject().put("target", target.hostAddress))
            var stop = false; jobs[id] = { stop = true }
            var anyIcmp = false
            for (ttl in 1..30) {
                if (stop) break
                val t0 = System.nanoTime()
                val out = runCatching {
                    val p = ProcessBuilder("/system/bin/ping", "-c", "1", "-W", "2", "-t", "$ttl", target.hostAddress!!).redirectErrorStream(true).start()
                    p.waitFor(4, TimeUnit.SECONDS); p.destroy(); p.inputStream.bufferedReader().readText()
                }.getOrDefault("")
                val ms = (System.nanoTime() - t0) / 1e6
                val from = Regex("[Ff]rom ([0-9a-fA-F.:]+)").find(out)?.groupValues?.get(1)?.trimEnd(':')
                val reply = Regex("bytes from ([0-9a-fA-F.:]+)").find(out)?.groupValues?.get(1)?.trimEnd(':')
                val rtt = Regex("time=([0-9.]+)").find(out)?.groupValues?.get(1)?.toDoubleOrNull()
                val ip = reply ?: from
                if (ip != null) anyIcmp = true
                val hop = JSONObject().put("ttl", ttl).put("ip", ip ?: "*").put("ms", rtt ?: if (ip != null) ms else JSONObject.NULL)
                if (ip != null) runCatching { InetAddress.getByName(ip).canonicalHostName.takeIf { it != ip } }.getOrNull()?.let { hop.put("name", it) }
                emit(id, hop)
                if (reply != null || ip == target.hostAddress) break
                if (ttl == 4 && !anyIcmp) { emit(id, JSONObject().put("note", "No replies so far: this network or phone may block traceroute (it uses ping).")) }
            }
            jobs.remove(id); emit(id, JSONObject().put("done", true))
        }

        // ---------------------------------------------------------- speed test
        /** Cloudflare's speed test servers: latency, jitter, download, upload. */
        @JavascriptInterface fun speedTest(id: String) = thread {
            val base = "https://speed.cloudflare.com"
            val client = http.newBuilder().readTimeout(30, TimeUnit.SECONDS).build()
            var stop = false; jobs[id] = { stop = true; client.dispatcher.cancelAll() }
            try {
                // Latency: time to first byte of tiny requests (connection reused).
                emit(id, JSONObject().put("phase", "latency"))
                val lat = mutableListOf<Double>()
                repeat(12) {
                    if (stop) return@thread
                    val t0 = System.nanoTime()
                    client.newCall(Request.Builder().url("$base/__down?bytes=0").build()).execute().use { it.body?.bytes() }
                    lat += (System.nanoTime() - t0) / 1e6
                }
                val l = lat.drop(2).sorted()
                val median = l[l.size / 2]
                val jitter = lat.drop(2).zipWithNext { a, b -> kotlin.math.abs(a - b) }.average()
                emit(id, JSONObject().put("latency", median).put("jitter", jitter))
                // Download: 4 parallel streams for ~10 s.
                emit(id, JSONObject().put("phase", "download"))
                val down = measure(id, "download", 10_000) { count, alive ->
                    while (alive()) client.newCall(Request.Builder().url("$base/__down?bytes=25000000").build()).execute().use { r ->
                        val s = r.body!!.source(); val buf = okio.Buffer()
                        while (alive()) { val n = s.read(buf, 65_536); if (n < 0) break; count.addAndGet(n); buf.clear() }
                    }
                }
                if (stop) return@thread
                emit(id, JSONObject().put("download", down))
                // Upload: 4 parallel streams for ~10 s.
                emit(id, JSONObject().put("phase", "upload"))
                val chunk = ByteArray(65_536).also { java.util.Random().nextBytes(it) }
                val up = measure(id, "upload", 10_000) { count, alive ->
                    while (alive()) {
                        val body = object : RequestBody() {
                            override fun contentType() = "application/octet-stream".toMediaTypeOrNull()
                            override fun contentLength() = 10_000_000L
                            override fun writeTo(sink: BufferedSink) {
                                var left = 10_000_000L
                                while (left > 0) { if (!alive()) throw java.io.IOException("done"); val n = minOf(left, chunk.size.toLong()).toInt(); sink.write(chunk, 0, n); sink.flush(); count.addAndGet(n.toLong()); left -= n }
                            }
                        }
                        runCatching { client.newCall(Request.Builder().url("$base/__up").post(body).build()).execute().close() }
                    }
                }
                emit(id, JSONObject().put("upload", up).put("server", "Cloudflare").put("done", true))
            } catch (e: Exception) {
                if (!stop) emit(id, JSONObject().put("error", "Speed test couldn't reach Cloudflare: ${e.message}").put("done", true))
            } finally { jobs.remove(id) }
        }

        /** Run [work] on 4 threads for [ms]; emit live Mbps; return the average Mbps of the steady part. */
        private fun measure(id: String, phase: String, ms: Long, work: (AtomicLong, () -> Boolean) -> Unit): Double {
            val count = AtomicLong(); val t0 = System.currentTimeMillis()
            val alive = { System.currentTimeMillis() - t0 < ms && jobs.containsKey(id) }
            val threads = (1..4).map { thread { runCatching { work(count, alive) } } }
            var lastB = 0L; var lastT = t0; var warmB = 0L; var warmT = 0L
            while (alive()) {
                Thread.sleep(250)
                val now = System.currentTimeMillis(); val b = count.get()
                val mbps = (b - lastB) * 8 / 1e6 / ((now - lastT) / 1000.0)
                lastB = b; lastT = now
                if (warmT == 0L && now - t0 > 2000) { warmB = b; warmT = now }       // skip the slow start
                emit(id, JSONObject().put("live", mbps).put("phase", phase).put("elapsed", now - t0))
            }
            threads.forEach { it.join(3000) }
            val end = System.currentTimeMillis(); val total = count.get()
            return if (warmT > 0 && end > warmT) (total - warmB) * 8 / 1e6 / ((end - warmT) / 1000.0) else total * 8 / 1e6 / ((end - t0) / 1000.0)
        }

        // ---------------------------------------------------------- traffic
        /** Start device-wide capture (VPN); the page falls back to tab traffic if this fails. */
        @JavascriptInterface fun captureStart(id: String) = runOnUiThread {
            val consent = runCatching { VpnService.prepare(this@NetToolsTool) }.getOrElse {
                emit(id, JSONObject().put("ok", false).put("why", it.message ?: "VPN not available")); return@runOnUiThread
            }
            if (consent == null) startVpnThen(id)
            else { vpnCb = id; runCatching { vpnConsent.launch(consent) }.onFailure { emit(id, JSONObject().put("ok", false).put("why", "VPN not available")) } }
        }
        @JavascriptInterface fun captureStop() = CaptureVpnService.stop(this@NetToolsTool)
        @JavascriptInterface fun captureState(): String {
            val r = CaptureVpnService.recorder
            return JSONObject().put("running", CaptureVpnService.running).put("since", CaptureVpnService.startedAt)
                .put("packets", r?.packetCount ?: 0).put("out", r?.totalOut ?: 0).put("in", r?.totalIn ?: 0)
                .put("pcapBytes", r?.pcapBytes ?: 0).put("pcapFull", r?.pcapFull ?: false).put("flows", CaptureVpnService.engine?.flowCount ?: 0)
                .put("error", CaptureVpnService.lastError).put("has", r != null).toString()
        }
        @JavascriptInterface fun captureFlows(): String =
            CaptureVpnService.recorder?.flowsJson { uid -> appNames.getOrPut(uid) { appName(uid) } }?.toString() ?: "[]"
        @JavascriptInterface fun capturePackets(after: Long, flow: Long): String = CaptureVpnService.recorder?.packetsJson(after, flow)?.toString() ?: "[]"
        @JavascriptInterface fun packetHex(n: Long): String = CaptureVpnService.recorder?.packetBytes(n) ?: ""
        @JavascriptInterface fun savePcap() = runOnUiThread {
            val f = CaptureVpnService.pcapFile ?: return@runOnUiThread toast("Nothing captured yet")
            CaptureVpnService.recorder?.flush(); savePcapFrom = f; savePcap.launch(f.name)
        }
        @JavascriptInterface fun sharePcap() = runOnUiThread {
            val f = CaptureVpnService.pcapFile ?: return@runOnUiThread toast("Nothing captured yet")
            CaptureVpnService.recorder?.flush()
            val uri = FileProvider.getUriForFile(this@NetToolsTool, "$packageName.files", f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/vnd.tcpdump.pcap")
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share capture"))
        }

        /** Firmament's own tabs (decrypted), via DevTools; also the fallback for device capture. */
        @JavascriptInterface fun tabTrafficStart(): String {
            NetLog.observing = true
            val m = MainActivity.instance
            var blink = 0; var gecko = 0
            m?.runOnUiThread { m.tabs.forEach { t -> if (t is BlinkTab) t.observeNetwork() } }
            m?.tabs?.forEach { if (it is BlinkTab) blink++ else gecko++ }
            return JSONObject().put("blink", blink).put("gecko", gecko).toString()
        }
        @JavascriptInterface fun tabTrafficStop() { NetLog.observing = false }
        @JavascriptInterface fun tabTraffic(after: Long): String = NetLog.json(after).toString()
        @JavascriptInterface fun tabTrafficClear() = NetLog.clear()
        @JavascriptInterface fun tabDetail(id: String): String = NetLog.detail(id)
        @JavascriptInterface fun tabBody(id: String, cb: String) = NetLog.body(id) { body, b64 ->
            emit(cb, JSONObject().put("body", when {
                body == null -> JSONObject.NULL
                b64 -> runCatching { String(android.util.Base64.decode(body, android.util.Base64.DEFAULT)).let { s -> if (s.count { it == '�' } > s.length / 10) "[binary, ${s.length} bytes]" else s } }.getOrDefault("[binary]")
                else -> body
            }))
        }
        @JavascriptInterface fun saveHar() {
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
            saveFile("firmament-$stamp.har", NetLog.har())
        }
        @JavascriptInterface fun reloadTabs() { MainActivity.instance?.let { m -> m.runOnUiThread { m.tab()?.reload(false) } } }
    }

    private fun ptrName(ip: String): String {
        val a = InetAddress.getByName(ip)
        return if (a is java.net.Inet4Address) ip.split('.').reversed().joinToString(".") + ".in-addr.arpa"
        else a.address.joinToString("") { "%02x".format(it) }.reversed().toCharArray().joinToString(".") + ".ip6.arpa"
    }

    private fun radioName(t: Int) = when (t) {
        TelephonyManager.NETWORK_TYPE_NR -> "5G"; TelephonyManager.NETWORK_TYPE_LTE -> "4G LTE"
        TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_HSPA, TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
        TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
        else -> ""
    }

    companion object {
        val TYPES = mapOf(1 to "A", 2 to "NS", 5 to "CNAME", 6 to "SOA", 12 to "PTR", 15 to "MX", 16 to "TXT", 28 to "AAAA", 33 to "SRV", 65 to "HTTPS", 257 to "CAA")
        val SERVICES = mapOf(20 to "FTP data", 21 to "FTP", 22 to "SSH/SFTP", 23 to "Telnet", 25 to "SMTP", 53 to "DNS", 80 to "HTTP", 110 to "POP3", 143 to "IMAP",
            443 to "HTTPS", 465 to "SMTPS", 587 to "SMTP submission", 993 to "IMAPS", 995 to "POP3S", 1433 to "SQL Server", 1521 to "Oracle", 2082 to "cPanel", 2083 to "cPanel SSL",
            2086 to "WHM", 2087 to "WHM SSL", 3000 to "Dev server", 3306 to "MySQL", 3389 to "Remote Desktop", 5432 to "PostgreSQL", 5900 to "VNC", 6379 to "Redis",
            8080 to "HTTP alt", 8443 to "HTTPS alt", 8888 to "HTTP alt", 9000 to "PHP-FPM", 27017 to "MongoDB")
    }
}

/** The old way in: opens the tab. */
class NetToolsActivity : ToolActivity("nettools")
