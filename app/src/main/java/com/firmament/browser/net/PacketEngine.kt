package com.firmament.browser.net

import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.random.Random

/**
 * A small user-space TCP/UDP forwarder for a VPN-style TUN interface (IPv4).
 *
 * Every packet an app sends arrives here as raw IP. TCP connections are terminated here and
 * re-opened as ordinary sockets to the real server; UDP datagrams are relayed the same way.
 * Replies are wrapped back into IP packets and written to the TUN. Each packet in both
 * directions is reported to [listener], which is how capture works.
 *
 * Pure JVM (no Android classes) so it can be tested on a Linux TUN device.
 * All state lives on one thread (the selector thread); the TUN reader only queues packets.
 */
class PacketEngine(
    private val tun: Tun,
    /** Keep a socket out of the VPN (VpnService.protect). Called before connecting. */
    private val protect: (java.net.Socket?, java.net.DatagramSocket?) -> Boolean,
    private val listener: Listener,
    /** For tests: map a destination to another address. */
    private val redirect: (InetAddress) -> InetAddress = { it },
) {
    interface Tun {
        /** Read one IP packet into [buf]; returns its length, or -1 when closed. */
        fun read(buf: ByteArray): Int
        fun write(buf: ByteArray, len: Int)
        fun close()
    }

    interface Listener {
        /** [out] = app → internet. [pkt] holds one whole IP packet of [len] bytes. */
        fun onPacket(out: Boolean, pkt: ByteArray, len: Int, flow: Flow)
        fun onFlowOpen(flow: Flow) {}
        fun onFlowClose(flow: Flow) {}
    }

    /** One connection or UDP conversation, as seen from the app's side. */
    class Flow(val id: Long, val tcp: Boolean, val src: InetAddress, val srcPort: Int, val dst: InetAddress, val dstPort: Int) {
        @Volatile var bytesOut = 0L; @Volatile var bytesIn = 0L
        @Volatile var pktsOut = 0; @Volatile var pktsIn = 0
        val start = System.currentTimeMillis()
        @Volatile var last = start
        @Volatile var state = "open"
        @Volatile var closed = false
        /** Set by the listener: app uid, host name… */
        @Volatile var uid = -1
        @Volatile var host: String? = null
        @Volatile var note: String? = null
    }

    @Volatile var running = false; private set
    private val selector = Selector.open()
    private val inbox = ConcurrentLinkedQueue<ByteArray>()
    private val tcp = HashMap<String, TcpConn>()
    private val udp = HashMap<String, UdpConn>()
    private var nextFlow = 1L
    private var ipId = 0
    private val out = ByteArray(65_600)
    private var readerThread: Thread? = null
    private var loopThread: Thread? = null

    fun start() {
        running = true
        readerThread = Thread({
            val buf = ByteArray(65_535)
            try {
                while (running) {
                    val n = tun.read(buf)
                    if (n < 0) break
                    if (n > 0) { inbox.add(buf.copyOf(n)); selector.wakeup() }
                }
            } catch (_: Exception) { }
            running = false; selector.wakeup()
        }, "tun-reader").apply { isDaemon = true; start() }
        loopThread = Thread({ loop() }, "packet-engine").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        try { tun.close() } catch (_: Exception) {}
        selector.wakeup()
        loopThread?.join(2000)
    }

    val flowCount get() = tcp.size + udp.size

    // ------------------------------------------------------------------ main loop

    private fun loop() {
        var lastSweep = 0L
        try {
            while (running) {
                selector.select(100)
                while (true) { val p = inbox.poll() ?: break; try { fromApp(p) } catch (e: Exception) { /* bad packet */ } }
                val it = selector.selectedKeys().iterator()
                while (it.hasNext()) {
                    val k = it.next(); it.remove()
                    if (!k.isValid) continue
                    when (val a = k.attachment()) {
                        is TcpConn -> a.onIo(k)
                        is UdpConn -> a.onRead()
                    }
                }
                val now = System.currentTimeMillis()
                for (c in tcp.values.toList()) c.onTimer(now)
                if (now - lastSweep > 2000) { lastSweep = now; sweep(now) }
            }
        } catch (e: Exception) {
            // fall through to cleanup
        } finally {
            for (c in tcp.values.toList()) c.close(sendRst = false)
            for (u in udp.values.toList()) u.close()
            try { selector.close() } catch (_: Exception) {}
        }
    }

    private fun sweep(now: Long) {
        for (u in udp.values.toList()) if (now - u.flow.last > (if (u.flow.dstPort == 53) 15_000 else 120_000)) u.close()
        for (c in tcp.values.toList()) {
            val idle = now - c.flow.last
            if (idle > 600_000 || ((c.appFin || c.serverFin) && idle > 60_000) || (c.state == TcpState.CONNECTING && idle > 30_000)) c.close(sendRst = true)
        }
    }

    // ------------------------------------------------------------------ packets from apps

    private fun fromApp(p: ByteArray) {
        if (p.size < 20 || (p[0].toInt() ushr 4) != 4) return             // IPv4 only
        val ihl = (p[0].toInt() and 0x0f) * 4
        val total = u16(p, 2).coerceAtMost(p.size)
        if (ihl < 20 || total < ihl) return
        val frag = u16(p, 6)
        if ((frag and 0x3fff) != 0) return                                 // fragments: not supported
        val proto = p[9].toInt() and 0xff
        val src = InetAddress.getByAddress(p.copyOfRange(12, 16))
        val dst = InetAddress.getByAddress(p.copyOfRange(16, 20))
        when (proto) {
            6 -> tcpFromApp(p, ihl, total, src, dst)
            17 -> udpFromApp(p, ihl, total, src, dst)
            else -> {}                                                       // ICMP etc.: dropped
        }
    }

    // ------------------------------------------------------------------ UDP

    private inner class UdpConn(val key: String, val flow: Flow) {
        val ch: DatagramChannel = DatagramChannel.open()
        val sk: SelectionKey
        init {
            protect(null, ch.socket())
            ch.configureBlocking(false)
            ch.connect(InetSocketAddress(redirect(flow.dst), flow.dstPort))
            sk = ch.register(selector, SelectionKey.OP_READ, this)
        }
        private val rb = ByteBuffer.allocate(65_535)
        fun onRead() {
            try {
                while (true) {
                    rb.clear()
                    val n = ch.read(rb)
                    if (n <= 0) break
                    val len = buildUdp(flow.dst, flow.dstPort, flow.src, flow.srcPort, rb.array(), 0, n)
                    flow.bytesIn += n; flow.pktsIn++; flow.last = System.currentTimeMillis()
                    emit(false, len, flow)
                }
            } catch (e: IOException) { close() }
        }
        fun close() {
            udp.remove(key); try { sk.cancel(); ch.close() } catch (_: Exception) {}
            if (!flow.closed) { flow.closed = true; flow.state = "closed"; listener.onFlowClose(flow) }
        }
    }

    private fun udpFromApp(p: ByteArray, ihl: Int, total: Int, src: InetAddress, dst: InetAddress) {
        if (total < ihl + 8) return
        val sp = u16(p, ihl); val dp = u16(p, ihl + 2)
        val key = "u ${src.hostAddress}:$sp ${dst.hostAddress}:$dp"
        val c = udp[key] ?: run {
            val f = Flow(nextFlow++, false, src, sp, dst, dp)
            try { UdpConn(key, f).also { udp[key] = it; listener.onFlowOpen(f) } } catch (e: Exception) { return }
        }
        val dataLen = total - ihl - 8
        c.flow.bytesOut += dataLen; c.flow.pktsOut++; c.flow.last = System.currentTimeMillis()
        listener.onPacket(true, p, total, c.flow)
        try { c.ch.write(ByteBuffer.wrap(p, ihl + 8, dataLen)) } catch (e: IOException) { c.close() }
    }

    // ------------------------------------------------------------------ TCP

    private enum class TcpState { CONNECTING, SYN_ACK_SENT, ESTABLISHED, CLOSED }

    private class Seg(val seq: Long, val data: ByteArray, var sentAt: Long)

    private inner class TcpConn(val key: String, val flow: Flow, appIsn: Long, var appMss: Int, var appWin: Int) {
        val ch: SocketChannel = SocketChannel.open()
        var sk: SelectionKey
        var state = TcpState.CONNECTING
        val ourIsn = Random.nextLong(0, 0xffffffffL)
        var ourNext = (ourIsn + 1) and MASK      // next byte we send to the app
        var appAcked = ourNext                    // highest byte the app acknowledged
        var appNext = (appIsn + 1) and MASK       // next byte expected from the app
        var appFin = false; var serverFin = false; var finSent = false
        val toServer = ArrayDeque<ByteBuffer>(); var pendingBytes = 0
        val unacked = ArrayDeque<Seg>()
        /** Segments that arrived early (after a gap), keyed by sequence number. */
        val early = java.util.TreeMap<Long, ByteArray>()
        var dupAcks = 0; var lastAckSeen = -1L
        var rto = 400L; var finSentAt = 0L; var synAckAt = 0L
        var readPaused = false
        var lastWinAdvertised = 65535

        init {
            protect(ch.socket(), null)
            ch.configureBlocking(false)
            ch.socket().tcpNoDelay = true
            val done = ch.connect(InetSocketAddress(redirect(flow.dst), flow.dstPort))
            sk = ch.register(selector, if (done) 0 else SelectionKey.OP_CONNECT, this)
            if (done) onConnected()
        }

        fun interest() {
            if (!sk.isValid) return
            var ops = 0
            if (state == TcpState.CONNECTING) ops = SelectionKey.OP_CONNECT
            else {
                if (!serverFin && !readPaused) ops = ops or SelectionKey.OP_READ
                if (toServer.isNotEmpty()) ops = ops or SelectionKey.OP_WRITE
            }
            sk.interestOps(ops)
        }

        fun onConnected() {
            state = TcpState.SYN_ACK_SENT
            flow.state = "connected"
            sendSynAck()
            interest()
        }

        fun sendSynAck() { synAckAt = System.currentTimeMillis(); sendTcp(SYN or ACK, ourIsn, appNext, ByteArray(0), 0, 0, mss = 1400) }

        fun ourWindow() = (65535 - pendingBytes).coerceIn(0, 65535)

        fun ack() { lastWinAdvertised = ourWindow(); sendTcp(ACK, ourNext, appNext, ByteArray(0), 0, 0) }

        fun onIo(k: SelectionKey) {
            try {
                if (k.isConnectable) {
                    if (ch.finishConnect()) onConnected()
                    return
                }
                if (k.isWritable) flush()
                if (k.isValid && k.isReadable) readServer()
            } catch (e: IOException) {
                close(sendRst = true)
            }
        }

        fun inflight() = (ourNext - appAcked) and MASK

        fun readServer() {
            if (state != TcpState.ESTABLISHED && state != TcpState.SYN_ACK_SENT) return
            var room = appWin - inflight().toInt()
            if (room <= 0) { readPaused = true; interest(); return }
            val buf = ByteBuffer.allocate(room.coerceAtMost(32_768))
            val n = ch.read(buf)
            if (n < 0) {
                serverFin = true; flow.state = if (appFin) "closing" else "server closed"
                sendFin(); interest(); maybeFinish(); return
            }
            if (n == 0) return
            val data = buf.array()
            var off = 0
            val mss = appMss.coerceIn(536, 1400)
            val now = System.currentTimeMillis()
            while (off < n) {
                val len = minOf(mss, n - off)
                val seg = data.copyOfRange(off, off + len)
                sendTcp(ACK or PSH, ourNext, appNext, seg, 0, len)
                unacked.add(Seg(ourNext, seg, now))
                ourNext = (ourNext + len) and MASK
                off += len
            }
            flow.bytesIn += n; flow.last = now
            room = appWin - inflight().toInt()
            if (room <= 0) { readPaused = true; interest() }
        }

        fun sendFin() {
            if (finSent) return
            finSent = true; finSentAt = System.currentTimeMillis()
            sendTcp(FIN or ACK, ourNext, appNext, ByteArray(0), 0, 0)
            ourNext = (ourNext + 1) and MASK
        }

        fun flush() {
            while (toServer.isNotEmpty()) {
                val b = toServer.peek()
                val before = b.remaining()
                ch.write(b)
                pendingBytes -= before - b.remaining()
                if (b.hasRemaining()) break
                toServer.poll()
            }
            if (toServer.isEmpty() && appFin) try { ch.shutdownOutput() } catch (_: Exception) {}
            // Tell the app there's room again if we had been throttling it.
            if (lastWinAdvertised < 16_384 && ourWindow() >= 32_768) ack()
            interest()
        }

        fun fromApp(p: ByteArray, ihl: Int, total: Int) {
            val t = ihl
            val seq = u32(p, t + 4); val ackNo = u32(p, t + 8)
            val doff = ((p[t + 12].toInt() ushr 4) and 0x0f) * 4
            val flags = p[t + 13].toInt() and 0xff
            val win = u16(p, t + 14)
            val dataOff = t + doff; val len = total - dataOff
            flow.last = System.currentTimeMillis()

            if (flags and RST != 0) { close(sendRst = false); return }
            if (flags and SYN != 0) {                           // the app repeated its SYN
                if (state == TcpState.SYN_ACK_SENT) sendSynAck()
                return
            }
            if (state == TcpState.CONNECTING) return
            if (flags and ACK != 0) {
                val winChanged = win != appWin
                appWin = win
                if (state == TcpState.SYN_ACK_SENT && ackNo == ((ourIsn + 1) and MASK)) { state = TcpState.ESTABLISHED; flow.state = "established" }
                onAck(ackNo, pureAck = len == 0 && flags and FIN == 0 && !winChanged)
            }
            if (len > 0) {
                val behind = (appNext - seq) and MASK                    // bytes of this segment we already have
                when {
                    behind == 0L || behind in 1 until len.toLong() -> {   // in order, or overlaps what we have
                        val skip = behind.toInt()
                        accept(p.copyOfRange(dataOff + skip, dataOff + len))
                        // Anything that arrived early and now fits on the end.
                        while (early.isNotEmpty()) {
                            val (s0, d) = early.firstEntry().let { it.key to it.value }
                            val gap = (appNext - s0) and MASK
                            if (gap > 0x7fffffff) break                    // still a hole before it
                            early.remove(s0)
                            if (gap < d.size) accept(d.copyOfRange(gap.toInt(), d.size))
                        }
                        if (state == TcpState.CLOSED) return
                        ack()
                    }
                    behind > 0x7fffffff -> {                              // ahead of a gap: keep it for later
                        if (early.size < 256) early[seq] = p.copyOfRange(dataOff, dataOff + len)
                        ack()                                             // duplicate ACK tells the app what's missing
                    }
                    else -> ack()                                         // all old: repeat our ACK
                }
            }
            if (flags and FIN != 0 && ((seq + len) and MASK) == appNext && !appFin) {
                appFin = true
                appNext = (appNext + 1) and MASK
                flow.state = if (serverFin) "closing" else "app closed"
                ack()
                if (toServer.isEmpty()) try { ch.shutdownOutput() } catch (_: Exception) {}
            }
            maybeFinish()
        }

        fun accept(d: ByteArray) {
            toServer.add(ByteBuffer.wrap(d)); pendingBytes += d.size
            appNext = (appNext + d.size) and MASK
            flow.bytesOut += d.size
            try { flush() } catch (e: IOException) { close(sendRst = true) }
        }

        fun onAck(ackNo: Long, pureAck: Boolean) {
            val adv = (ackNo - appAcked) and MASK
            if (adv in 1..0x7fffffff) {
                appAcked = ackNo; dupAcks = 0; rto = 400
                while (unacked.isNotEmpty()) {
                    val s = unacked.peek()
                    if (((s.seq + s.data.size - ackNo) and MASK).let { it == 0L || it > 0x7fffffff }) unacked.poll() else break
                }
            } else if (pureAck && ackNo == appAcked && unacked.isNotEmpty()) {
                if (ackNo == lastAckSeen && ++dupAcks == 3) retransmit()  // fast retransmit
            }
            lastAckSeen = ackNo
            if (readPaused && appWin - inflight() > 0) { readPaused = false; interest() }
        }

        fun retransmit() {
            val now = System.currentTimeMillis()
            // Go back to the first unacknowledged byte and resend what fits in the window.
            var budget = appWin.toLong().coerceAtLeast(appMss.toLong())
            for (s in unacked) {
                if (budget <= 0) break
                sendTcp(ACK or PSH, s.seq, appNext, s.data, 0, s.data.size)
                s.sentAt = now; budget -= s.data.size
            }
        }

        fun onTimer(now: Long) {
            if (state == TcpState.CLOSED) return
            val first = unacked.peek()
            if (first != null && now - first.sentAt > rto) { retransmit(); rto = (rto * 2).coerceAtMost(4000) }
            else if (finSent && unacked.isEmpty() && appAcked != ourNext && now - finSentAt > rto) {
                sendTcp(FIN or ACK, (ourNext - 1) and MASK, appNext, ByteArray(0), 0, 0)
                finSentAt = now; rto = (rto * 2).coerceAtMost(4000)
            }
            if (state == TcpState.SYN_ACK_SENT && now - synAckAt > 1000) sendSynAck()
        }

        fun maybeFinish() {
            if (appFin && serverFin && finSent && appAcked == ourNext && toServer.isEmpty()) close(sendRst = false)
        }

        fun close(sendRst: Boolean) {
            if (state == TcpState.CLOSED) return
            if (sendRst) sendTcp(RST or ACK, ourNext, appNext, ByteArray(0), 0, 0)
            state = TcpState.CLOSED
            tcp.remove(key)
            try { sk.cancel(); ch.close() } catch (_: Exception) {}
            if (!flow.closed) { flow.closed = true; flow.state = if (sendRst) "reset" else "closed"; listener.onFlowClose(flow) }
        }

        fun sendTcp(flags: Int, seq: Long, ackNo: Long, data: ByteArray, off: Int, len: Int, mss: Int = 0) {
            val n = buildTcp(flow.dst, flow.dstPort, flow.src, flow.srcPort, seq, ackNo, flags, ourWindow(), mss, data, off, len)
            if (len > 0) flow.pktsIn++
            emit(false, n, flow)
        }
    }

    private fun tcpFromApp(p: ByteArray, ihl: Int, total: Int, src: InetAddress, dst: InetAddress) {
        if (total < ihl + 20) return
        val sp = u16(p, ihl); val dp = u16(p, ihl + 2)
        val flags = p[ihl + 13].toInt() and 0xff
        val key = "t ${src.hostAddress}:$sp ${dst.hostAddress}:$dp"
        var c = tcp[key]
        if (c == null) {
            if (flags and SYN == 0 || flags and ACK != 0) {
                // Not a new connection and we don't know it: reset so the app gives up quickly.
                if (flags and RST == 0) {
                    val seq = u32(p, ihl + 4); val ack = u32(p, ihl + 8)
                    val dl = total - ihl - ((p[ihl + 12].toInt() ushr 4) and 0x0f) * 4
                    val n = if (flags and ACK != 0) buildTcp(dst, dp, src, sp, ack, 0, RST, 0, 0, ByteArray(0), 0, 0)
                            else buildTcp(dst, dp, src, sp, 0, (seq + dl) and MASK, RST or ACK, 0, 0, ByteArray(0), 0, 0)
                    tun.write(out, n)
                }
                return
            }
            val f = Flow(nextFlow++, true, src, sp, dst, dp)
            val isn = u32(p, ihl + 4)
            val win = u16(p, ihl + 14)
            val mss = parseMss(p, ihl)
            listener.onPacket(true, p, total, f.also { it.pktsOut++ })
            try {
                c = TcpConn(key, f, isn, mss, win)
                tcp[key] = c
                listener.onFlowOpen(f)
            } catch (e: Exception) {
                val n = buildTcp(dst, dp, src, sp, 0, (isn + 1) and MASK, RST or ACK, 0, 0, ByteArray(0), 0, 0)
                tun.write(out, n)
            }
            return
        }
        c.flow.pktsOut++
        listener.onPacket(true, p, total, c.flow)
        c.fromApp(p, ihl, total)
    }

    private fun parseMss(p: ByteArray, t: Int): Int {
        val doff = ((p[t + 12].toInt() ushr 4) and 0x0f) * 4
        var i = t + 20
        while (i < t + doff && i < p.size) {
            when (p[i].toInt() and 0xff) {
                0 -> return 536
                1 -> i++
                2 -> return u16(p, i + 2)
                else -> { val l = p[i + 1].toInt() and 0xff; if (l < 2) return 536; i += l }
            }
        }
        return 536
    }

    // ------------------------------------------------------------------ building packets

    private fun emit(outgoing: Boolean, len: Int, flow: Flow) {
        listener.onPacket(outgoing, out, len, flow)
        try { tun.write(out, len) } catch (e: Exception) { running = false }
    }

    private fun ipHeader(src: InetAddress, dst: InetAddress, proto: Int, total: Int) {
        out[0] = 0x45; out[1] = 0
        put16(out, 2, total); put16(out, 4, (ipId++) and 0xffff); put16(out, 6, 0x4000)   // don't fragment
        out[8] = 64; out[9] = proto.toByte(); put16(out, 10, 0)
        System.arraycopy(src.address, 0, out, 12, 4); System.arraycopy(dst.address, 0, out, 16, 4)
        put16(out, 10, checksum(out, 0, 20, 0))
    }

    private fun buildTcp(src: InetAddress, sp: Int, dst: InetAddress, dp: Int, seq: Long, ackNo: Long, flags: Int,
                         win: Int, mss: Int, data: ByteArray, off: Int, len: Int): Int {
        val optLen = if (mss > 0) 4 else 0
        val hl = 20 + optLen
        val total = 20 + hl + len
        ipHeader(src, dst, 6, total)
        val t = 20
        put16(out, t, sp); put16(out, t + 2, dp)
        put32(out, t + 4, seq); put32(out, t + 8, ackNo)
        out[t + 12] = ((hl / 4) shl 4).toByte(); out[t + 13] = flags.toByte()
        put16(out, t + 14, win); put16(out, t + 16, 0); put16(out, t + 18, 0)
        if (mss > 0) { out[t + 20] = 2; out[t + 21] = 4; put16(out, t + 22, mss) }
        if (len > 0) System.arraycopy(data, off, out, t + hl, len)
        put16(out, t + 16, l4Checksum(src, dst, 6, t, hl + len))
        return total
    }

    private fun buildUdp(src: InetAddress, sp: Int, dst: InetAddress, dp: Int, data: ByteArray, off: Int, len: Int): Int {
        val total = 20 + 8 + len
        ipHeader(src, dst, 17, total)
        put16(out, 20, sp); put16(out, 22, dp); put16(out, 24, 8 + len); put16(out, 26, 0)
        System.arraycopy(data, off, out, 28, len)
        val c = l4Checksum(src, dst, 17, 20, 8 + len)
        put16(out, 26, if (c == 0) 0xffff else c)
        return total
    }

    private fun l4Checksum(src: InetAddress, dst: InetAddress, proto: Int, off: Int, len: Int): Int {
        var sum = 0L
        val s = src.address; val d = dst.address
        sum += ((s[0].toInt() and 0xff) shl 8 or (s[1].toInt() and 0xff)) + ((s[2].toInt() and 0xff) shl 8 or (s[3].toInt() and 0xff))
        sum += ((d[0].toInt() and 0xff) shl 8 or (d[1].toInt() and 0xff)) + ((d[2].toInt() and 0xff) shl 8 or (d[3].toInt() and 0xff))
        sum += proto + len
        return checksum(out, off, len, sum)
    }

    companion object {
        const val FIN = 1; const val SYN = 2; const val RST = 4; const val PSH = 8; const val ACK = 16
        const val MASK = 0xffffffffL

        fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xff) shl 8) or (b[i + 1].toInt() and 0xff)
        fun u32(b: ByteArray, i: Int) = ((u16(b, i).toLong() shl 16) or u16(b, i + 2).toLong()) and MASK
        fun put16(b: ByteArray, i: Int, v: Int) { b[i] = (v ushr 8).toByte(); b[i + 1] = v.toByte() }
        fun put32(b: ByteArray, i: Int, v: Long) { put16(b, i, (v ushr 16).toInt() and 0xffff); put16(b, i + 2, (v and 0xffff).toInt()) }

        fun checksum(b: ByteArray, off: Int, len: Int, initial: Long): Int {
            var sum = initial
            var i = off
            while (i + 1 < off + len) { sum += u16(b, i); i += 2 }
            if (i < off + len) sum += (b[i].toInt() and 0xff) shl 8
            while (sum ushr 16 != 0L) sum = (sum and 0xffff) + (sum ushr 16)
            return (sum.inv() and 0xffff).toInt()
        }

        @Suppress("unused") private fun isV4(a: InetAddress) = a is Inet4Address
    }
}
