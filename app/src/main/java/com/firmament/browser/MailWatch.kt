package com.firmament.browser

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Watches the Inboxes: unread counts for the badges (F menu, toolbar button, Speed Dial) and a
 * notification for each new message. Checks run when the browser opens, every few minutes while
 * it's in use, about every 15 minutes in the background, and at once when the push watcher
 * ([MailPushService]) hears from a server.
 */
object MailWatch {
    private const val CHANNEL = "mail"
    private const val WORK = "mail-check"
    private val exec = Executors.newSingleThreadExecutor()
    private val counts = ConcurrentHashMap<String, Int>()
    @Volatile private var loaded = false
    /** The Email screen is open in front: no need to ring for mail you're looking at. */
    @Volatile var mailOpen = false

    private fun prefs(c: Context) = c.getSharedPreferences("mailwatch", Context.MODE_PRIVATE)

    /** Unread in every Inbox (your accounts and Local mail). */
    fun total(c: Context): Int { load(c); return counts.values.sum() }
    fun counts(c: Context): JSONObject { load(c); return JSONObject(counts as Map<*, *>) }

    private fun load(c: Context) {
        if (loaded) return
        runCatching { val j = JSONObject(prefs(c).getString("counts", "{}")!!); j.keys().forEach { counts[it] = j.optInt(it) } }
        loaded = true
    }

    /** Check now, in the background. */
    fun checkSoon(c: Context, notify: Boolean = true) { val a = c.applicationContext; exec.execute { check(a, notify) } }
    /** Re-count after reading or deleting (no notifications). */
    fun recount(c: Context) = checkSoon(c, notify = false)

    /** Count every Inbox and notify about messages that are new since the last look. Blocking. */
    @Synchronized fun check(c: Context, notify: Boolean = true) {
        Mail.init(c); load(c)
        val p = prefs(c)
        val ids = Mail.accountIds()
        counts.keys.retainAll(ids.toSet() + Mail.LOCAL)
        runCatching { counts[Mail.LOCAL] = Mail.inboxUnread(Mail.LOCAL) }
        for (id in ids) {
            runCatching { counts[id] = Mail.inboxUnread(id) }
            runCatching {
                val last = p.getLong("last_$id", 0L)
                val (top, arrived) = Mail.newSince(id, last)
                // Blocked senders' new mail goes straight to Spam, and is not announced.
                val fresh = arrived.filterNot { j ->
                    Mail.isBlocked(j.optString("fromFull")) && runCatching { Mail.bulk(id, "INBOX", listOf(j.optString("uid")), "spam") }.isSuccess
                }
                if (top != last) p.edit().putLong("last_$id", top).apply()
                // Security codes in the new mail: shown on the notification, and typed into a page that asks for one.
                val codes = if (fresh.isNotEmpty() && fresh.size <= 5) SecurityCodes.forNew(id, fresh.map { it.optString("uid") }) else emptyMap()
                if (SecurityCodes.autoFill(c)) codes.entries.firstOrNull { it.value.second }?.let { (uid, p) ->
                    val text = runCatching { Mail.peekText(id, "INBOX", uid) }.getOrNull() ?: ""
                    val from = fresh.firstOrNull { it.optString("uid") == uid }?.optString("fromFull") ?: ""
                    MainActivity.instance?.codeArrived(p.first, SecurityCodes.siteFor(text, from))
                }
                if (notify && fresh.isNotEmpty() && Mail.notifyMode() != "off" && !mailOpen) notifyNew(c, id, fresh, codes)
            }
        }
        p.edit().putString("counts", JSONObject(counts as Map<*, *>).toString()).apply()
        changed()
    }

    /** Tell the browser's badges. */
    private fun changed() {
        val m = MainActivity.instance ?: return
        m.runOnUiThread { m.mailCountChanged() }
    }

    // ---------------- Notifications ----------------
    private fun channel(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "New email", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "A notification for each new message in your Inbox"
            })
    }

    private fun openIntent(c: Context, topic: String, code: Int) = PendingIntent.getActivity(c, code,
        Intent(c, MailActivity::class.java).putExtra("topic", topic).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notifyNew(c: Context, acc: String, msgs: List<JSONObject>, codes: Map<String, Pair<String, Boolean>> = emptyMap()) {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        channel(c)
        val email = Mail.account(acc)?.optString("email").orEmpty()
        val group = "mail-$acc"
        val nm = NotificationManagerCompat.from(c)
        msgs.forEach { m ->
            val uid = m.optString("uid"); val code = "$acc:$uid".hashCode()
            val otp = codes[uid]?.first
            val b = NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_notify_mark)
                .setContentTitle(m.optString("from").ifBlank { "New email" })
                .setContentText(if (otp != null) "Security code $otp · " + m.optString("subject") else m.optString("subject"))
                .setSubText(email)
                .setWhen(m.optLong("date").takeIf { it > 0 } ?: System.currentTimeMillis()).setShowWhen(true)
                .setCategory(NotificationCompat.CATEGORY_EMAIL)
                .setGroup(group).setAutoCancel(true)
                .setContentIntent(openIntent(c, "open:$acc:$uid", code))
            if (otp != null) b.addAction(0, "Copy code", PendingIntent.getActivity(c, code + 1,
                Intent(c, CodeCopyActivity::class.java).putExtra("code", otp).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            val n = b.build()
            runCatching { nm.notify(code, n) }
        }
        // A summary that bundles this account's messages together.
        val summary = NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_notify_mark)
            .setContentTitle("New email").setSubText(email)
            .setStyle(NotificationCompat.InboxStyle().also { s -> msgs.takeLast(6).forEach { s.addLine(it.optString("from") + "  " + it.optString("subject")) } }.setSummaryText(email))
            .setCategory(NotificationCompat.CATEGORY_EMAIL)
            .setGroup(group).setGroupSummary(true).setAutoCancel(true)
            .setContentIntent(openIntent(c, "inbox:$acc", acc.hashCode()))
            .build()
        runCatching { nm.notify(group.hashCode(), summary) }
    }

    /** Clear an account's notifications (you opened its Inbox). */
    fun clear(c: Context, acc: String) {
        val nm = NotificationManagerCompat.from(c)
        runCatching { c.getSystemService(NotificationManager::class.java).activeNotifications.filter { n -> n.notification.group?.let { g -> if (acc == "all") g.startsWith("mail-") else g == "mail-$acc" } == true }.forEach { nm.cancel(it.id) } }
    }

    // ---------------- Scheduling ----------------
    /** Background checks about every 15 minutes, and the push watcher when it's chosen. */
    fun schedule(c: Context) {
        val a = c.applicationContext; Mail.init(a)
        val wm = WorkManager.getInstance(a)
        val mode = Mail.notifyMode()
        val any = Mail.accountIds().isNotEmpty()
        if (any && mode != "off")
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<MailCheckWorker>(15, TimeUnit.MINUTES).build())
        else wm.cancelUniqueWork(WORK)
        if (any && mode == "push") MailPushService.start(a) else MailPushService.stop(a)
    }
}

/** The background check WorkManager runs about every 15 minutes. */
class MailCheckWorker(c: Context, p: WorkerParameters) : Worker(c, p) {
    override fun doWork(): Result { runCatching { MailWatch.check(applicationContext) }; return Result.success() }
}
