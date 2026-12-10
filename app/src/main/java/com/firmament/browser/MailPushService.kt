package com.firmament.browser

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.sun.mail.imap.IMAPFolder
import javax.mail.Folder
import javax.mail.event.MessageCountAdapter
import javax.mail.event.MessageCountEvent

/**
 * Real-time ("push") email: keeps one IMAP connection per account open in IDLE, so the server
 * tells us the moment a message arrives. Android requires a visible notification while it runs.
 * Servers without IDLE are checked every two minutes instead.
 */
class MailPushService : Service() {
    companion object {
        private const val CHANNEL = "mail-push"
        private const val ID = 0x6d61
        @Volatile var running = false; private set
        fun start(c: Context) {
            runCatching { androidx.core.content.ContextCompat.startForegroundService(c, Intent(c, MailPushService::class.java)) }
        }
        fun stop(c: Context) { if (running) c.stopService(Intent(c, MailPushService::class.java)) }
    }

    private val threads = java.util.concurrent.ConcurrentHashMap<String, Thread>()
    private val stores = java.util.concurrent.CopyOnWriteArrayList<javax.mail.Store>()
    @Volatile private var alive = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Watching for new email", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Shown while Firmament keeps your mail connections open for instant notifications. You can hide this channel."
                setShowBadge(false)
            })
        val open = PendingIntent.getActivity(this, ID, Intent(this, MailActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notify_mark)
            .setContentTitle("Watching for new email").setContentText("Instant notifications are on (Email › Notifications)")
            .setOngoing(true).setPriority(NotificationCompat.PRIORITY_MIN).setContentIntent(open).build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0
        runCatching { ServiceCompat.startForeground(this, ID, n, type) }.onFailure { stopSelf(); return START_NOT_STICKY }
        alive = true; running = true
        Mail.init(this)
        // Watch every account (started again after accounts change: new ones join, removed ones stop).
        val ids = Mail.accountIds().toSet()
        threads.keys.filter { it !in ids }.forEach { threads.remove(it)?.interrupt() }
        ids.filter { !threads.containsKey(it) }.forEach { id -> threads[id] = Thread({ watch(id) }, "mail-push-$id").apply { isDaemon = true; start() } }
        return START_STICKY
    }

    /** One account: IDLE on its Inbox, check when something arrives, reconnect with a growing pause on errors. */
    private fun watch(id: String) {
        var pause = 15_000L
        while (alive && threads[id] === Thread.currentThread()) {
            var store: javax.mail.Store? = null
            try {
                store = Mail.openStore(id); stores += store
                val inbox = store.getFolder("INBOX") as IMAPFolder
                inbox.open(Folder.READ_ONLY)
                inbox.addMessageCountListener(object : MessageCountAdapter() {
                    override fun messagesAdded(e: MessageCountEvent) { MailWatch.checkSoon(this@MailPushService) }
                    override fun messagesRemoved(e: MessageCountEvent) { MailWatch.recount(this@MailPushService) }
                })
                pause = 15_000L
                // Servers drop an IDLE after ~30 minutes; NOOP every 9 ends it so we start a fresh one.
                val keep = Thread {
                    try { while (alive && inbox.isOpen) { Thread.sleep(9 * 60_000L); runCatching { inbox.doCommand { p -> p.simpleCommand("NOOP", null); null } } } }
                    catch (_: InterruptedException) {}
                }.apply { isDaemon = true; start() }
                try {
                    while (alive && inbox.isOpen) {
                        try { inbox.idle(true) }
                        catch (e: javax.mail.MessagingException) {
                            if (e.message?.contains("IDLE", true) == true) {   // no IDLE on this server: check every two minutes
                                Thread.sleep(2 * 60_000L); MailWatch.checkSoon(this)
                            } else throw e
                        }
                    }
                } finally { keep.interrupt() }
            } catch (_: InterruptedException) { return
            } catch (_: Exception) {
                runCatching { Thread.sleep(pause) }.onFailure { return }
                pause = (pause * 2).coerceAtMost(5 * 60_000L)
            } finally { store?.let { stores.remove(it); runCatching { it.close() } } }
        }
    }

    override fun onDestroy() {
        alive = false; running = false
        threads.values.forEach { it.interrupt() }; threads.clear()
        Thread { stores.forEach { runCatching { it.close() } } }.start()   // ends the blocking IDLE reads
        super.onDestroy()
    }
}
