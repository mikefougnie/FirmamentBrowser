package com.firmament.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.MediaStore
import android.os.Environment
import androidx.core.app.NotificationCompat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.Executors

/**
 * Runs Media Grabber downloads in the background, so the dialog can close while a download continues.
 * Progress shows in a notification with a Cancel action. Jobs run one after another.
 */
class MediaGrabService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    private val processId = "firmament-media-grabber"
    @Volatile private var jobs = 0
    @Volatile private var cancelled = false
    private var doneId = ID + 1

    companion object {
        private const val CHANNEL = "downloads"
        private const val ID = 4310
        const val EXTRA_URL = "url"
        const val EXTRA_AUDIO = "audio"
        const val ACTION_CANCEL = "com.firmament.browser.GRABBER_CANCEL"

        fun start(c: Context, url: String, audioOnly: Boolean) {
            val i = Intent(c, MediaGrabService::class.java).putExtra(EXTRA_URL, url).putExtra(EXTRA_AUDIO, audioOnly)
            androidx.core.content.ContextCompat.startForegroundService(c, i)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            cancelled = true
            runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
            return START_NOT_STICKY
        }
        val url = intent?.getStringExtra(EXTRA_URL) ?: run { if (jobs == 0) stopSelf(); return START_NOT_STICKY }
        val audio = intent.getBooleanExtra(EXTRA_AUDIO, false)
        // Foreground straight away: the system requires it within seconds of a foreground start.
        val n = progress("Waiting for the download to start…", 0)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(ID, n)
        jobs++
        executor.execute { run(url, audio) }
        return START_NOT_STICKY
    }

    private fun fetch(url: String, audioOnly: Boolean, folder: File, existing: Set<String>): File {
        val request = YoutubeDLRequest(url).apply {
            addOption("--no-mtime")
            addOption("--no-playlist")
            addOption("--no-overwrites")
            if (audioOnly) {
                addOption("-f", "bestaudio/best")
                addOption("-x")
                addOption("--audio-format", "mp3")
            } else addOption("-f", "best[ext=mp4]/best")
            addOption("-o", File(folder, "%(title).180B [%(id)s].%(ext)s").absolutePath)
        }
        YoutubeDL.getInstance().execute(request, processId) { pct, eta, line ->
            val text = line.ifBlank { "${pct.toInt()}% · ETA ${eta}s" }
            getSystemService(NotificationManager::class.java).notify(ID, progress(text, pct.toInt().coerceIn(0, 100)))
        }
        return folder.listFiles()
            ?.filter { it.isFile && it.name !in existing && !it.name.endsWith(".part") }
            ?.maxByOrNull { it.lastModified() }
            ?: throw IllegalStateException("yt-dlp finished, but the downloaded file could not be located.")
    }

    private fun updateYtDlp(prefs: android.content.SharedPreferences) {
        getSystemService(NotificationManager::class.java).notify(ID, progress("Updating yt-dlp…", 0))
        runCatching { YoutubeDL.getInstance().updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE) }
        prefs.edit().putLong("ytUpdated", System.currentTimeMillis()).apply()
    }

    /** The error line that matters, not yt-dlp's warning header. */
    private fun summary(m: String?): String {
        val lines = m.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
        return lines.lastOrNull { it.startsWith("ERROR", ignoreCase = true) }
            ?: lines.lastOrNull { !it.startsWith("WARNING", ignoreCase = true) }
            ?: "Unknown error"
    }

    private fun run(url: String, audioOnly: Boolean) {
        try {
            cancelled = false
            YoutubeDL.getInstance().init(applicationContext)
            val prefs = getSharedPreferences("grabber", Context.MODE_PRIVATE)
            // F-Droid policy: executable updates are disabled unless the user explicitly opted in.
            val allowExecutableUpdates = prefs.getBoolean("allowYtDlpUpdates", false)
            if (allowExecutableUpdates && System.currentTimeMillis() - prefs.getLong("ytUpdated", 0L) > 12 * 3600_000L)
                updateYtDlp(prefs)
            val baseFolder = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir, "Media")
            val folder = File(baseFolder, System.currentTimeMillis().toString())
            if (!folder.exists() && !folder.mkdirs()) throw IllegalStateException("Could not create the temporary download folder.")
            val existing = folder.listFiles()?.map { it.name }?.toSet().orEmpty()
            val downloaded = try {
                fetch(url, audioOnly, folder, existing)
            } catch (e: Exception) {
                if (cancelled || !allowExecutableUpdates) throw e
                // Retry with a newer executable only after the user opted in to external updates.
                updateYtDlp(prefs)
                fetch(url, audioOnly, folder, existing)
            }
            val saved = publishDownload(downloaded)
            finished("Download complete", "Saved to $saved")
        } catch (e: Exception) {
            finished("Download failed", summary(e.message))
        } finally {
            jobs--
            if (jobs <= 0) {
                jobs = 0
                if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else { @Suppress("DEPRECATION") stopForeground(true) }
                stopSelf()
            }
        }
    }

    private fun channel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Media Grabber downloads, with progress"; setShowBadge(false) })
    }

    private fun progress(text: String, pct: Int): Notification {
        channel()
        val cancel = PendingIntent.getService(this, 0, Intent(this, MediaGrabService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Media Grabber")
            .setContentText(text)
            .setProgress(100, pct, pct == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Cancel", cancel)
            .build()
    }

    /** A separate notification that stays after the download ends, so the result is kept. */
    private fun finished(title: String, text: String) {
        channel()
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(doneId++, n)
    }

    /**
     * Publish to the public Downloads collection on Android 10+. Older Android
     * versions keep the file in the app-specific Downloads folder.
     */
    private fun publishDownload(source: File): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return source.absolutePath

        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(source.extension.lowercase()) ?: "application/octet-stream"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, source.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Firmament")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = contentResolver
        val destination = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Android could not create a file in Downloads.")
        try {
            resolver.openOutputStream(destination)?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IllegalStateException("Android could not open the destination file.")
            resolver.update(destination, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            source.delete()
            source.parentFile?.delete()
            return "Downloads/Firmament/${source.name}"
        } catch (e: Exception) {
            resolver.delete(destination, null, null)
            throw e
        }
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }
}
