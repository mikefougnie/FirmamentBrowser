package com.firmament.browser.net

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * Records what [PacketEngine] sees: a .pcap file (opens in Wireshark), a table of
 * connections, and the most recent packets with their first bytes. Host names come from
 * DNS answers, the TLS "server name" in HTTPS handshakes, and HTTP Host headers.
 * Pure JVM apart from org.json (which Android provides).
 */
class CaptureRecorder(private val pcapFile: File, private val maxPcapBytes: Long = 300L * 1024 * 1024) : PacketEngine.Listener {

    class Pkt(val n: Long, val time: Long, val out: Boolean, val flow: Long, val proto: String, val src: String, val dst: String,
              val sport: Int, val dport: Int, val flags: String, val len: Int, val payload: Int, val head: ByteArray)

    private val pcap = BufferedOutputStream(FileOutputStream(pcapFile), 256 * 1024)
    @Volatile var pcapBytes = 24L; private set
    @Volatile var pcapFull = false; private set
    val flows = ConcurrentHashMap<Long, PacketEngine.Flow>()
    private val packets = ArrayDeque<Pkt>()
    private val maxPackets = 4000
    private var seq = 0L
    @Volatile var totalOut = 0L; @Volatile var totalIn = 0L; @Volatile var packetCount = 0L
    private val names = ConcurrentHashMap<String, String>()     // ip -> host name from DNS
    /** Look up which app owns a flow (Android); return uid or -1. */
    var ownerOf: ((PacketEngine.Flow) -> Int)? = null

    init {
        val h = ByteArray(24)
        le32(h, 0, 0xa1b2c3d4); le16(h, 4, 2); le16(h, 6, 4); le32(h, 16, 65535); le32(h, 20, 101) // LINKTYPE_RAW
        pcap.write(h)
    }

    override fun onFlowOpen(flow: PacketEngine.Flow) {
        flows[flow.id] = flow
        names[flow.dst.hostAddress ?: ""]?.let { flow.host = it }
        try { ownerOf?.invoke(flow)?.let { flow.uid = it } } catch (_: Exception) {}
        while (flows.size > 3000) flows.values.filter { it.closed }.minByOrNull { it.last }?.let { flows.remove(it.id) } ?: break
    }

    override fun onFlowClose(flow: PacketEngine.Flow) {}

    @Synchronized override fun onPacket(out: Boolean, pkt: ByteArray, len: Int, flow: PacketEngine.Flow) {
        val now = System.currentTimeMillis()
        packetCount++
        if (out) totalOut += len else totalIn += len
        // pcap record
        if (!pcapFull) {
            if (pcapBytes + 16 + len > maxPcapBytes) pcapFull = true
            else {
                val r = ByteArray(16)
                le32(r, 0, now / 1000); le32(r, 4, (now % 1000) * 1000); le32(r, 8, len.toLong()); le32(r, 12, len.toLong())
                pcap.write(r); pcap.write(pkt, 0, len); pcapBytes += 16 + len
            }
        }
        // summary
        val ihl = (pkt[0].toInt() and 0x0f) * 4
        val proto = pkt[9].toInt() and 0xff
        var flags = ""; var payloadOff = ihl; var sport = 0; var dport = 0
        if (proto == 6 && len >= ihl + 20) {
            sport = PacketEngine.u16(pkt, ihl); dport = PacketEngine.u16(pkt, ihl + 2)
            val f = pkt[ihl + 13].toInt()
            flags = buildString {
                if (f and 2 != 0) append("SYN ")
                if (f and 16 != 0) append("ACK ")
                if (f and 8 != 0) append("PSH ")
                if (f and 1 != 0) append("FIN ")
                if (f and 4 != 0) append("RST ")
            }.trim()
            payloadOff = ihl + ((pkt[ihl + 12].toInt() ushr 4) and 0x0f) * 4
        } else if (proto == 17 && len >= ihl + 8) {
            sport = PacketEngine.u16(pkt, ihl); dport = PacketEngine.u16(pkt, ihl + 2); payloadOff = ihl + 8
        }
        val payload = (len - payloadOff).coerceAtLeast(0)
        if (payload > 0) learnNames(out, proto, pkt, payloadOff, payload, flow, sport, dport)
        val src = ip(pkt, 12); val dst = ip(pkt, 16)
        packets.addLast(Pkt(++seq, now, out, flow.id, when (proto) { 6 -> "TCP"; 17 -> if (sport == 53 || dport == 53) "DNS" else "UDP"; else -> "IP/$proto" },
            src, dst, sport, dport, flags, len, payload, pkt.copyOfRange(0, minOf(len, 600))))
        while (packets.size > maxPackets) packets.removeFirst()
    }

    private fun learnNames(out: Boolean, proto: Int, p: ByteArray, off: Int, len: Int, flow: PacketEngine.Flow, sport: Int, dport: Int) {
        try {
            if (proto == 17 && sport == 53 && !out) parseDns(p, off, len)
            if (proto == 17 && dport == 53 && out && flow.host == null) dnsQuestion(p, off, len)?.let { flow.note = "DNS " + it }
            if (proto == 6 && out && flow.host == null) {
                (tlsSni(p, off, len) ?: httpHost(p, off, len))?.let { flow.host = it }
            }
        } catch (_: Exception) { }
    }

    /** DNS answers: remember ip -> name, and name any open flows to that ip. */
    private fun parseDns(p: ByteArray, off: Int, len: Int) {
        val end = off + len
        val qd = PacketEngine.u16(p, off + 4); val an = PacketEngine.u16(p, off + 6)
        var i = off + 12
        var qname: String? = null
        repeat(qd) { val (n, next) = readName(p, i, off); if (qname == null) qname = n; i = next + 4 }
        repeat(an) {
            if (i >= end) return
            val (_, next) = readName(p, i, off); i = next
            val type = PacketEngine.u16(p, i); val rdlen = PacketEngine.u16(p, i + 8); i += 10
            if ((type == 1 && rdlen == 4) || (type == 28 && rdlen == 16)) {
                val addr = InetAddress.getByAddress(p.copyOfRange(i, i + rdlen)).hostAddress ?: ""
                qname?.let { q -> names[addr] = q; flows.values.forEach { f -> if (f.host == null && f.dst.hostAddress == addr) f.host = q } }
            }
            i += rdlen
        }
    }

    private fun dnsQuestion(p: ByteArray, off: Int, len: Int): String? =
        if (len > 12 && PacketEngine.u16(p, off + 4) > 0) readName(p, off + 12, off).first else null

    private fun readName(p: ByteArray, start: Int, msg: Int): Pair<String, Int> {
        val sb = StringBuilder(); var i = start; var end = -1; var hops = 0
        while (i < p.size && hops < 40) {
            val l = p[i].toInt() and 0xff
            if (l == 0) { i++; break }
            if (l and 0xc0 == 0xc0) { if (end < 0) end = i + 2; i = msg + (((l and 0x3f) shl 8) or (p[i + 1].toInt() and 0xff)); hops++; continue }
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(String(p, i + 1, l, Charsets.US_ASCII)); i += l + 1
        }
        return sb.toString() to (if (end >= 0) end else i)
    }

    /** Server name from a TLS ClientHello. */
    private fun tlsSni(p: ByteArray, off: Int, len: Int): String? {
        if (len < 43 || p[off].toInt() != 0x16 || p[off + 5].toInt() != 0x01) return null
        var i = off + 9 + 2 + 32                         // record + handshake headers, version, random
        i += 1 + (p[i].toInt() and 0xff)                 // session id
        i += 2 + PacketEngine.u16(p, i)                  // cipher suites
        i += 1 + (p[i].toInt() and 0xff)                 // compression
        val extEnd = i + 2 + PacketEngine.u16(p, i); i += 2
        while (i + 4 <= minOf(extEnd, off + len)) {
            val type = PacketEngine.u16(p, i); val l = PacketEngine.u16(p, i + 2)
            if (type == 0) { val nl = PacketEngine.u16(p, i + 7); return String(p, i + 9, nl, Charsets.US_ASCII) }
            i += 4 + l
        }
        return null
    }

    private fun httpHost(p: ByteArray, off: Int, len: Int): String? {
        val s = String(p, off, minOf(len, 2048), Charsets.ISO_8859_1)
        if (!Regex("^(GET|POST|PUT|HEAD|DELETE|OPTIONS|PATCH|CONNECT) ").containsMatchIn(s)) return null
        return Regex("(?im)^Host:\\s*([^\\r\\n]+)").find(s)?.groupValues?.get(1)?.trim()
    }

    fun close() { try { pcap.flush(); pcap.close() } catch (_: Exception) {} }
    fun flush() { try { synchronized(this) { pcap.flush() } } catch (_: Exception) {} }

    // ------------------------------------------------------------------ for the UI

    fun flowsJson(appName: (Int) -> String): JSONArray {
        val a = JSONArray()
        flows.values.sortedByDescending { it.last }.take(1500).forEach { f ->
            a.put(JSONObject().put("id", f.id).put("proto", if (f.tcp) "TCP" else if (f.dstPort == 53) "DNS" else "UDP")
                .put("app", if (f.uid >= 0) appName(f.uid) else "").put("uid", f.uid)
                .put("dst", f.dst.hostAddress).put("port", f.dstPort).put("sport", f.srcPort)
                .put("host", f.host ?: names[f.dst.hostAddress ?: ""] ?: "").put("note", f.note ?: "")
                .put("out", f.bytesOut).put("in", f.bytesIn).put("pout", f.pktsOut).put("pin", f.pktsIn)
                .put("start", f.start).put("last", f.last).put("state", f.state).put("closed", f.closed))
        }
        return a
    }

    @Synchronized fun packetsJson(after: Long, flow: Long, limit: Int = 500): JSONArray {
        val a = JSONArray()
        packets.filter { it.n > after && (flow <= 0 || it.flow == flow) }.takeLast(limit).forEach { k ->
            a.put(JSONObject().put("n", k.n).put("t", k.time).put("out", k.out).put("flow", k.flow).put("proto", k.proto)
                .put("src", k.src).put("dst", k.dst).put("sport", k.sport).put("dport", k.dport).put("flags", k.flags)
                .put("len", k.len).put("payload", k.payload))
        }
        return a
    }

    /** Hex and text of one packet (first 600 bytes). */
    @Synchronized fun packetBytes(n: Long): String = packets.firstOrNull { it.n == n }?.head?.let { b ->
        val sb = StringBuilder()
        for (row in b.indices step 16) {
            sb.append(String.format("%04x  ", row))
            for (j in 0 until 16) sb.append(if (row + j < b.size) String.format("%02x ", b[row + j]) else "   ")
            sb.append(" ")
            for (j in 0 until 16) if (row + j < b.size) { val c = b[row + j].toInt() and 0xff; sb.append(if (c in 32..126) c.toChar() else '.') }
            sb.append('\n')
        }
        sb.toString()
    } ?: ""

    companion object {
        fun ip(b: ByteArray, i: Int) = "${b[i].toInt() and 0xff}.${b[i + 1].toInt() and 0xff}.${b[i + 2].toInt() and 0xff}.${b[i + 3].toInt() and 0xff}"
        fun le16(b: ByteArray, i: Int, v: Int) { b[i] = v.toByte(); b[i + 1] = (v ushr 8).toByte() }
        fun le32(b: ByteArray, i: Int, v: Long) { for (k in 0..3) b[i + k] = (v ushr (8 * k)).toByte() }
    }
}
