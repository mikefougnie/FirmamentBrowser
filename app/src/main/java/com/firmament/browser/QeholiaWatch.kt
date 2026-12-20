package com.firmament.browser

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Qeholia's background check. While signed in, WorkManager asks the site every 15 minutes
 * for messages newer than the last ones seen, and posts a notification for each.
 * The first check only records where things stand, so old messages do not notify.
 */
object QeholiaWatch {
    private const val WORK = "qeholia-check"
    private const val CHANNEL = "qeholia"
    private const val PREFS = "qeholia-watch"

    fun schedule(c: Context) {
        val a = c.applicationContext
        val wm = WorkManager.getInstance(a)
        if (signedIn(a)) {
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<QeholiaCheckWorker>(15, TimeUnit.MINUTES).build())
        } else wm.cancelUniqueWork(WORK)
    }

    /** Forget the last-seen positions, e.g. when a different account signs in. */
    fun reset(c: Context) { c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply() }

    private fun signedIn(c: Context) = Passwords.getBlob(c, QeholiaTool.SESSION_BLOB).isNotEmpty()

    fun check(c: Context) {
        if (!signedIn(c)) return
        val prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val jar = Passwords.getBlob(c, QeholiaTool.SESSION_BLOB)
        val seeded = prefs.getBoolean("seeded", false)
        val query = if (!seeded) "init=1" else "dm=${prefs.getLong("dm", 0)}&msg=${prefs.getLong("msg", 0)}"
        val r = runCatching { QeholiaTool.send("GET", "${QeholiaTool.BASE}/firmament/api.php?$query", jar, null) }.getOrNull() ?: return
        if (r.code == 401) { Passwords.putBlob(c, QeholiaTool.SESSION_BLOB, ""); schedule(c); return }
        val fresh = QeholiaTool.merge(jar, r.cookies)
        if (fresh != jar) Passwords.putBlob(c, QeholiaTool.SESSION_BLOB, fresh)
        val j = runCatching { JSONObject(r.body) }.getOrNull() ?: return
        if (!j.optBoolean("ok")) return
        prefs.edit().putBoolean("seeded", true)
            .putLong("dm", j.optLong("dm")).putLong("msg", j.optLong("msg")).apply()
        if (!seeded) return
        val items = j.optJSONArray("items") ?: return
        if (items.length() > 0) prefs.edit().putInt("unread", unread(c) + items.length()).apply()
        notify(c, (0 until items.length()).map { items.getJSONObject(it) })
    }

    /** Messages that arrived since Qeholia was last opened: shown after the Qeholia entry in the menu. */
    fun unread(c: Context): Int = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("unread", 0)

    fun clearUnread(c: Context) { c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("unread", 0).apply() }

    private fun channel(c: Context, nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Qeholia messages", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun notify(c: Context, items: List<JSONObject>) {
        if (items.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        channel(c, nm)
        for (item in items) {
            val kind = item.optString("kind")
            val id = item.optLong("id")
            val from = item.optJSONObject("from")?.optString("name").orEmpty().ifBlank { "Qeholia" }
            val body = item.optString("body")
            val where = if (kind == "channel") "#${item.optString("channel")} · ${item.optString("fellowship")}" else "Direct message"
            val code = (kind + id).hashCode()
            val open = PendingIntent.getActivity(c, code,
                Intent(c, QeholiaActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_notify_mark)
                .setContentTitle(from)
                .setContentText(body)
                .setSubText(where)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setWhen(item.optLong("ts") * 1000).setShowWhen(true)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            runCatching { nm.notify(code, n) }
        }
    }
}

/** The periodic check WorkManager runs about every 15 minutes. */
class QeholiaCheckWorker(c: Context, p: WorkerParameters) : Worker(c, p) {
    override fun doWork(): Result { runCatching { QeholiaWatch.check(applicationContext) }; runCatching { FirmSync.runAll(applicationContext) }; runCatching { FirmSync.remote(applicationContext) }; return Result.success() }
}
