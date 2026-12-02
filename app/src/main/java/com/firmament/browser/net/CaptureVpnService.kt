package com.firmament.browser.net

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import com.firmament.browser.NetToolsActivity

/**
 * Device-wide capture without root: Firmament becomes a local VPN, so every app's IPv4
 * traffic passes through [PacketEngine], which forwards it normally and records it.
 * Nothing leaves the phone except the apps' own traffic to their own servers.
 * IPv6 is allowed to bypass (not captured) so nothing breaks.
 */
class CaptureVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.firmament.capture.START"
        const val ACTION_STOP = "com.firmament.capture.STOP"
        private const val CHANNEL = "capture"

        @Volatile var running = false; private set
        @Volatile var recorder: CaptureRecorder? = null; private set
        @Volatile var engine: PacketEngine? = null; private set
        @Volatile var startedAt = 0L; private set
        @Volatile var pcapFile: File? = null; private set
        @Volatile var lastError = ""

        fun start(c: Context) = c.startService(Intent(c, CaptureVpnService::class.java).setAction(ACTION_START))
        fun stop(c: Context) = c.startService(Intent(c, CaptureVpnService::class.java).setAction(ACTION_STOP))
    }

    private var tunFd: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { shutdown(); stopSelf(); return START_NOT_STICKY }
            else -> if (!running) startCapture()
        }
        return START_NOT_STICKY
    }

    private fun startCapture() {
        try {
            val cm = getSystemService(ConnectivityManager::class.java)
            val lp = cm.activeNetwork?.let { cm.getLinkProperties(it) }
            val b = Builder().setSession("Firmament capture").setMtu(1500)
                .addAddress("10.215.173.1", 32)
                .addRoute("0.0.0.0", 0)
                .setBlocking(true)
            // Keep using the phone's normal DNS servers (their packets pass through us too).
            val dns = lp?.dnsServers.orEmpty().filterIsInstance<Inet4Address>()
            if (dns.isEmpty()) { b.addDnsServer("1.1.1.1"); b.addDnsServer("8.8.8.8") } else dns.forEach { b.addDnsServer(it) }
            lp?.domains?.let { d -> d.split(' ').filter { it.isNotBlank() }.forEach { runCatching { b.addSearchDomain(it) } } }
            runCatching { b.allowFamily(OsConstants.AF_INET6) }                 // IPv6 bypasses rather than being blocked
            if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
            b.setConfigureIntent(PendingIntent.getActivity(this, 0,
                Intent(this, NetToolsActivity::class.java).putExtra("tab", "traffic"), PendingIntent.FLAG_IMMUTABLE))
            val fd = b.establish() ?: throw IllegalStateException("Android didn't allow the capture VPN (is another VPN set to always-on?)")
            tunFd = fd

            val dir = File(cacheDir, "capture").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val file = File(dir, "firmament-" + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) + ".pcap")
            val rec = CaptureRecorder(file)
            if (Build.VERSION.SDK_INT >= 29) rec.ownerOf = { f ->
                runCatching {
                    cm.getConnectionOwnerUid(if (f.tcp) OsConstants.IPPROTO_TCP else OsConstants.IPPROTO_UDP,
                        InetSocketAddress(f.src, f.srcPort), InetSocketAddress(f.dst, f.dstPort))
                }.getOrDefault(-1)
            }
            val ins = FileInputStream(fd.fileDescriptor); val outs = FileOutputStream(fd.fileDescriptor)
            val tun = object : PacketEngine.Tun {
                override fun read(buf: ByteArray) = ins.read(buf)
                override fun write(buf: ByteArray, len: Int) = outs.write(buf, 0, len)
                override fun close() { runCatching { fd.close() } }
            }
            val eng = PacketEngine(tun, { s, d -> if (s != null) protect(s) else if (d != null) protect(d) else true }, rec)
            recorder = rec; engine = eng; pcapFile = file; startedAt = System.currentTimeMillis(); lastError = ""
            eng.start()
            running = true
            notifyRunning()
        } catch (e: Exception) {
            lastError = e.message ?: e.toString()
            shutdown(); stopSelf()
        }
    }

    private fun notifyRunning() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Traffic capture", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, CaptureVpnService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, NetToolsActivity::class.java).putExtra("tab", "traffic"), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Firmament is capturing traffic").setContentText("All apps' IPv4 traffic is being recorded on this phone")
            .setOngoing(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
        runCatching { nm.notify(7301, n) }
    }

    private fun shutdown() {
        running = false
        engine?.stop(); engine = null
        recorder?.close()
        runCatching { tunFd?.close() }; tunFd = null
        runCatching { getSystemService(NotificationManager::class.java).cancel(7301) }
    }

    override fun onRevoke() { shutdown(); stopSelf() }
    override fun onDestroy() { shutdown(); super.onDestroy() }
}
