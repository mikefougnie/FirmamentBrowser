package com.firmament.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Keeps the phone connected to the relay while the Claude connector is on.
 *
 * Claude's custom connectors call the MCP server from Anthropic's cloud, so the phone
 * can't be called directly. Instead the phone holds an outgoing WebSocket to a small
 * relay (relay/ in the repo, a Cloudflare Worker) and the relay forwards Claude's
 * requests down it.
 */
class McpService : Service() {
    private val http = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build()
    private val pool = Executors.newFixedThreadPool(3)
    private var ws: WebSocket? = null
    @Volatile private var running = false
    private var backoff = 1000L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        startForegroundCompat(notification("Connecting to relay…"))
        if (!running) { running = true; active = true; connect() }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false; active = false; ws?.close(1000, "stopped"); McpServer.stop()
        MainActivity.instance?.let { a -> a.runOnUiThread { a.tab()?.let { a.onTabChanged(it) } } }
        pool.shutdownNow(); super.onDestroy()
    }

    private fun connect() {
        val url = McpSettings.relayUrl(this).trimEnd('/').replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + "/phone"
        val req = Request.Builder().url(url).header("Authorization", "Bearer " + McpSettings.token(this)).build()
        ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                backoff = 1000; update("Claude connector on — waiting for Claude")
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                pool.execute {
                    val env = JSONObject(text)
                    val rid = env.opt("rid")
                    val msg = env.opt("msg")
                    val reply: Any? = when (msg) {
                        is JSONArray -> JSONArray().also { out ->
                            for (i in 0 until msg.length()) McpServer.handle(msg.getJSONObject(i))?.let { out.put(it) }
                        }
                        is JSONObject -> McpServer.handle(msg)
                        else -> null
                    }
                    if (msg is JSONObject && msg.optString("method") == "tools/call")
                        update("Claude is using: " + msg.optJSONObject("params")?.optString("name"))
                    webSocket.send(JSONObject().put("rid", rid).put("msg", reply ?: JSONObject.NULL).toString())
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = retry("Relay unreachable: ${response?.code ?: t.message}")
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = retry("Relay closed the connection")
        })
    }

    private fun retry(why: String) {
        if (!running) return
        update("$why — retrying")
        Thread { Thread.sleep(backoff); backoff = minOf(backoff * 2, 60_000); if (running) connect() }.start()
    }

    // ---------------- notification ----------------

    private fun update(text: String) =
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTE_ID, notification(text))

    private fun notification(text: String): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Claude connector", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, McpService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Firmament · Claude connector").setContentText(text)
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    private fun startForegroundCompat(n: Notification) {
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTE_ID, n)
    }

    companion object {
        /** True while the connector service is running. */
        @Volatile var active = false
        const val ACTION_STOP = "stop"
        private const val CHANNEL = "mcp"
        private const val NOTE_ID = 7
    }
}

/** Settings dialog for the Claude connector. */
object McpSettings {
    private fun prefs(c: Context) = c.getSharedPreferences("mcp", Context.MODE_PRIVATE)
    fun relayUrl(c: Context) = prefs(c).getString("relay", "") ?: ""
    fun token(c: Context): String = prefs(c).getString("token", null) ?: newToken().also { prefs(c).edit().putString("token", it).apply() }
    fun allowJs(c: Context) = prefs(c).getBoolean("allowJs", false)
    fun trustedSites(c: Context): List<String> =
        (prefs(c).getString("trusted", "") ?: "").split(',', ' ', '\n').map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    private fun newToken(): String {
        val b = ByteArray(24); SecureRandom().nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    fun show(a: MainActivity) {
        val pad = (16 * a.resources.displayMetrics.density).toInt()
        val relay = EditText(a).apply { hint = "Relay URL, e.g. https://firmament-relay.you.workers.dev"; setText(relayUrl(a)); inputType = InputType.TYPE_TEXT_VARIATION_URI }
        val tok = TextView(a).apply { text = "Secret: ${token(a)}"; setTextIsSelectable(true) }
        val connUrl = TextView(a).apply {
            val r = relayUrl(a).trimEnd('/')
            text = if (r.isBlank()) "Connector URL for claude.ai appears here once you enter the relay URL."
                   else "Connector URL for claude.ai:\n$r/mcp/${token(a)}"
            setTextIsSelectable(true); setPadding(0, pad / 2, 0, pad / 2)
        }
        val trusted = EditText(a).apply { hint = "Sites Claude may use without asking (comma separated)"; setText(trustedSites(a).joinToString(", ")) }
        val js = CheckBox(a).apply { text = "Allow the JavaScript tool (asks each time)"; isChecked = allowJs(a) }
        val help = TextView(a).apply {
            text = "1. Copy the secret into the RELAY_SECRET repository secret on GitHub, then run Actions → “Deploy Claude connector relay” (the guide has the details). Paste the relay URL it prints above.\n" +
                "2. On claude.ai in a browser: Settings → Connectors → Add custom connector, and paste the Connector URL (use Copy connector URL).\n" +
                "3. Turn the connector on here, then chat with Claude in the Claude app. Use split screen to watch."
        }
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0)
            addView(relay); addView(tok); addView(connUrl); addView(trusted); addView(js); addView(help) }
        fun save() = prefs(a).edit().putString("relay", relay.text.toString().trim())
            .putString("trusted", trusted.text.toString()).putBoolean("allowJs", js.isChecked).apply()

        AlertDialog.Builder(a).setTitle("Claude connector").setView(android.widget.ScrollView(a).apply { addView(box) })
            .setPositiveButton("Turn on") { _, _ ->
                save()
                if (relayUrl(a).isBlank()) { a.notice("Enter the relay URL first", true); return@setPositiveButton }
                if (Build.VERSION.SDK_INT >= 33) a.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
                a.startForegroundService(Intent(a, McpService::class.java))
            }
            .setNeutralButton("Copy…") { _, _ ->
                save()
                val r = relayUrl(a).trimEnd('/')
                AlertDialog.Builder(a).setTitle("Copy")
                    .setItems(arrayOf("Connector URL (paste into claude.ai)", "Secret (paste into GitHub secret RELAY_SECRET)")) { _, i ->
                        val v = if (i == 0) { if (r.isBlank()) { a.notice("Enter the relay URL first"); return@setItems }; "$r/mcp/${token(a)}" } else token(a)
                        (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("firmament", v))
                        a.notice(if (i == 0) "Connector URL copied" else "Secret copied")
                    }.show()
            }
            .setNegativeButton("Turn off") { _, _ ->
                save(); a.startService(Intent(a, McpService::class.java).setAction(McpService.ACTION_STOP))
            }
            .show()
    }
}
