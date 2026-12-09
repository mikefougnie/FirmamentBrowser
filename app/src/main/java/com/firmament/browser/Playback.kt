package com.firmament.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import java.util.concurrent.ConcurrentHashMap

/**
 * Media playing in tabs. While something plays, a media notification (with Play/Pause) keeps
 * Firmament running, so videos and music carry on when you leave the app or turn the screen off.
 */
object Playback {
    class State(val tabId: String, var playing: Boolean, var title: String, var site: String)
    private val tabs = ConcurrentHashMap<String, State>()
    private val withMedia = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Gecko tabs' media sessions, for the notification's buttons. */
    val gecko = ConcurrentHashMap<String, org.mozilla.geckoview.MediaSession>()

    fun isPlaying(tabId: String) = tabs[tabId]?.playing == true

    // When each tab last reported playing. A video that stalls to buffer can report "not playing" for a moment.
    private val lastPlaying = ConcurrentHashMap<String, Long>()
    /** Whether the tab was playing within the last [ms]: its view must stay attached through a tab switch. */
    fun playedRecently(tabId: String, ms: Long = 60_000L) = (lastPlaying[tabId] ?: 0L) > System.currentTimeMillis() - ms

    /** Whether the tab's page has any media, playing or paused: its speaker stays up for play/restart. */
    fun hasMedia(tabId: String) = withMedia.contains(tabId)

    fun hasMedia(tabId: String, has: Boolean) {
        val was = withMedia.contains(tabId)
        if (has) withMedia.add(tabId) else withMedia.remove(tabId)
        if (was != has) changed()
    }
    /** Tabs with sound show a speaker; redraw the tab bar when that changes. */
    private fun changed() { MainActivity.instance?.let { m -> m.runOnUiThread { m.onPlaybackChanged() } } }

    fun current(): State? = tabs.values.firstOrNull { it.playing } ?: tabs.values.lastOrNull()

    private var wake: android.os.PowerManager.WakeLock? = null
    /** While anything plays, keep the processor awake so the sound goes on with the screen off. */
    private fun keepAwake(c: Context) {
        val want = tabs.values.any { it.playing }
        val w = wake
        if (want && (w == null || !w.isHeld)) {
            wake = (c.applicationContext.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
                .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "Firmament:playback")
                .apply { setReferenceCounted(false); acquire(4 * 60 * 60 * 1000L) }
        } else if (!want) { runCatching { w?.release() }; wake = null }
    }

    fun update(c: Context, tabId: String, playing: Boolean, title: String, site: String) {
        val isNew = !tabs.containsKey(tabId)
        val s = tabs.getOrPut(tabId) { State(tabId, playing, title, site) }
        val was = if (isNew) !playing else s.playing
        s.playing = playing; if (title.isNotBlank()) s.title = title; if (site.isNotBlank()) s.site = site
        if (playing) lastPlaying[tabId] = System.currentTimeMillis()
        keepAwake(c)
        if (was != playing) changed()
        if (tabs.values.any { it.playing }) PlaybackService.show(c.applicationContext)
        else if (PlaybackService.running) PlaybackService.show(c.applicationContext)   // keep it, showing Play
    }

    fun forget(c: Context, tabId: String) {
        tabs.remove(tabId); withMedia.remove(tabId); gecko.remove(tabId); keepAwake(c); changed()
        if (tabs.isEmpty()) stop(c)
    }

    fun stop(c: Context) { if (tabs.values.none { it.playing }) runCatching { c.applicationContext.stopService(Intent(c.applicationContext, PlaybackService::class.java)) } }

    /**
     * A control from the notification, the lock screen or a headset: "toggle", "play", "pause", "next",
     * "back" (10 s), "fwd" (10 s) or "restart". Acts on the page of the tab that is playing.
     */
    fun command(c: Context, cmd: String) {
        val s = current() ?: return
        val m = MainActivity.instance ?: return
        m.runOnUiThread {
            gecko[s.tabId]?.let { ms ->
                when (cmd) { "pause" -> ms.pause(); "play" -> ms.play(); "toggle" -> if (s.playing) ms.pause() else ms.play() }
                return@runOnUiThread
            }
            val tab = m.tabs.firstOrNull { it.id == s.tabId } ?: return@runOnUiThread
            when (cmd) {
                "toggle", "play", "pause", "next", "restart" -> VolumePopup.media(m, tab, cmd)
                "back" -> VolumePopup.media(m, tab, "skip", -10)
                "fwd" -> VolumePopup.media(m, tab, "skip", 10)
            }
        }
    }
}

class PlaybackService : Service() {
    companion object {
        @Volatile var running = false
        private const val CHANNEL = "playback"
        private const val ID = 4207
        fun show(c: Context) {
            val i = Intent(c, PlaybackService::class.java)
            runCatching { if (running) c.startService(i) else androidx.core.content.ContextCompat.startForegroundService(c, i) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra("cmd")?.let { cmd ->
            if (cmd == "close") { Playback.command(this, "pause"); running = false; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
            Playback.command(this, cmd)
        }
        val n = build()
        if (!running) {
            running = true
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(ID, n)
        } else getSystemService(NotificationManager::class.java).notify(ID, n)
        return START_NOT_STICKY
    }

    /** The media session: lock screen, headset and notification controls for whatever tab is playing. */
    private var session: MediaSessionCompat? = null
    private fun session(): MediaSessionCompat = session ?: MediaSessionCompat(this, "Firmament").also { ms ->
        val svc = this
        ms.setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() { Playback.command(svc, "play") }
            override fun onPause() { Playback.command(svc, "pause") }
            override fun onStop() { Playback.command(svc, "pause") }
            override fun onSkipToNext() { Playback.command(svc, "next") }
            override fun onRewind() { Playback.command(svc, "back") }
            override fun onFastForward() { Playback.command(svc, "fwd") }
        })
        ms.isActive = true
        session = ms
    }

    override fun onDestroy() { running = false; session?.release(); session = null; super.onDestroy() }

    private fun build(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Media playing", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while a tab plays sound, so it keeps playing in the background"; setShowBadge(false) })
        val s = Playback.current()
        fun act(cmd: String, req: Int) = PendingIntent.getService(this, req, Intent(this, PlaybackService::class.java).putExtra("cmd", cmd), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val playing = s?.playing == true
        val ms = session()
        ms.setMetadata(MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, s?.title?.ifBlank { null } ?: "Playing in Firmament")
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, s?.site ?: "")
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, "Firmament").build())
        ms.setPlaybackState(PlaybackStateCompat.Builder()
            .setState(if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1f)
            .setActions(PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or PlaybackStateCompat.ACTION_PLAY_PAUSE or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or PlaybackStateCompat.ACTION_REWIND or PlaybackStateCompat.ACTION_FAST_FORWARD or PlaybackStateCompat.ACTION_STOP).build())
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(s?.title?.ifBlank { null } ?: "Playing in Firmament").setContentText(s?.site ?: "")
            .setContentIntent(open).setOngoing(playing).setOnlyAlertOnce(true).setSilent(true)
            .addAction(android.R.drawable.ic_media_rew, "Back 10 s", act("back", 3))
            .addAction(if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play, if (playing) "Pause" else "Play", act("toggle", 1))
            .addAction(android.R.drawable.ic_media_ff, "Forward 10 s", act("fwd", 4))
            .addAction(android.R.drawable.ic_media_next, "Next", act("next", 5))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Close", act("close", 2))
            .setStyle(androidx.media.app.NotificationCompat.MediaStyle().setMediaSession(ms.sessionToken).setShowActionsInCompactView(1, 3))
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT).setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
    }
}
