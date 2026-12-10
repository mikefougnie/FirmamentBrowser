package com.firmament.browser

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Web notifications from sites, shown as Android notifications. Tapping one brings Firmament to
 * the tab that sent it and tells the page (its "click" event).
 */
object Notifier {
    const val ACTION_CLICK = "com.firmament.browser.NOTIFICATION_CLICK"
    private const val CHANNEL = "sites"
    private val next = AtomicInteger(1000)
    /** notification id → (tab id, page's id for it) */
    val sent = ConcurrentHashMap<Int, Pair<String, String>>()
    /** Gecko notifications, so a tap can be passed back. */
    val gecko = ConcurrentHashMap<Int, org.mozilla.geckoview.WebNotification>()
    private val byTag = ConcurrentHashMap<String, Int>()
    /** Website notifications each tab sent while you weren't looking at it (shown as a badge on the tab). */
    val unseen = ConcurrentHashMap<String, Int>()

    private fun channel(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Website notifications", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Notifications from sites you've allowed (Site settings › Notifications)" })
    }

    /** Show one; returns the Android notification id. */
    fun show(c: Context, tabId: String, pageId: String, host: String, title: String, body: String, tag: String): Int {
        channel(c)
        val key = if (tag.isNotBlank()) "$host|$tag" else ""
        val id = (if (key.isNotEmpty()) byTag[key] else null) ?: next.incrementAndGet()
        if (key.isNotEmpty()) byTag[key] = id
        sent[id] = tabId to pageId
        MainActivity.instance?.let { m ->
            if (tabId.isNotBlank() && (m.tab()?.id != tabId || !m.isResumedNow)) { unseen.merge(tabId, 1, Int::plus); m.runOnUiThread { m.refreshTabStrip() } }
        }
        val open = PendingIntent.getActivity(c, id, Intent(c, MainActivity::class.java).setAction(ACTION_CLICK).putExtra("nid", id)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_notify_mark)
            .setContentTitle(title.ifBlank { host }).setContentText(body).setSubText(host)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(open).setAutoCancel(true).build()
        runCatching { c.getSystemService(NotificationManager::class.java).notify(id, n) }
        return id
    }

    fun close(c: Context, id: Int) { runCatching { c.getSystemService(NotificationManager::class.java).cancel(id) }; sent.remove(id); gecko.remove(id) }

    /** Gecko pages: GeckoView hands us its notifications here (permission is checked by Gecko). */
    fun geckoDelegate(c: Context) = object : org.mozilla.geckoview.WebNotificationDelegate {
        private val ids = ConcurrentHashMap<org.mozilla.geckoview.WebNotification, Int>()
        override fun onShowNotification(n: org.mozilla.geckoview.WebNotification) {
            val host = runCatching { android.net.Uri.parse(n.source ?: "").host }.getOrNull() ?: ""
            val tab = MainActivity.instance?.tabs?.firstOrNull { it is GeckoTab && runCatching { android.net.Uri.parse(it.url).host }.getOrNull() == host }
            val id = show(c, tab?.id ?: "", "", host, n.title ?: "", n.text ?: "", n.tag)
            ids[n] = id; gecko[id] = n
        }
        override fun onCloseNotification(n: org.mozilla.geckoview.WebNotification) { ids.remove(n)?.let { close(c, it) } }
    }
}
