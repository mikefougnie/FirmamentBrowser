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
        if (!Premium.isPremium) { stopSelf(); return START_NOT_STICKY }       // the connector is a Premium feature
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
                backoff = 1000; update("Connector on — waiting for your AI")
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
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "AI connector", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, McpService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Firmament · AI connector").setContentText(text)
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
    /** The one-time grant to fill sensitive fields (passwords, payment details). */
    fun sensitiveGranted(c: Context) = prefs(c).getBoolean("sensitive", false)
    fun setSensitiveGranted(c: Context, on: Boolean) = prefs(c).edit().putBoolean("sensitive", on).apply()
    fun agentName(c: Context) = prefs(c).getString("agent", null) ?: "the AI assistant"
    fun trustedSites(c: Context): List<String> =
        (prefs(c).getString("trusted", "") ?: "").split(',', ' ', '\n').map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    private fun newToken(): String {
        val b = ByteArray(24); SecureRandom().nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    /** Cloudflare's one-click deploy of the relay (free account; no keys or secrets to copy). */
    const val DEPLOY = "https://deploy.workers.cloudflare.com/?url=https://github.com/mikefougnie/FirmamentBrowser/tree/main/relay"

    private class Target(val name: String, val url: String, val how: String, val use: String)
    private val TARGETS = mapOf(
        "claude" to Target("Claude", "https://claude.ai/settings/connectors",
            "On claude.ai: Settings › Connectors › Add custom connector → name it Firmament → paste the link → Add.",
            "In any Claude chat (web or app), ask things like \"look at my open tabs in Firmament\"."),
        "chatgpt" to Target("ChatGPT", "https://chatgpt.com/#settings/Connectors",
            "On chatgpt.com: Settings › Apps & Connectors › Advanced › turn on Developer mode, then Create → name it Firmament → paste the link → No authentication → Create. (Custom connectors need a paid ChatGPT plan; some plans only allow read tools.)",
            "In a ChatGPT chat, pick Developer mode / the Firmament connector from + and ask it to use your tabs."),
        "grok" to Target("Grok", "https://grok.com/connectors",
            "On grok.com: Connectors › New Connector › Custom → name it Firmament → paste the link → save. (Needs a paid Grok plan.)",
            "In a Grok chat, turn on the Firmament connector and ask it to use your tabs."),
    )

    fun show(a: MainActivity, target: String = "claude") {
        if (!Premium.allowAi()) return
        val t = TARGETS[target] ?: TARGETS.getValue("claude")
        val pad = (16 * a.resources.displayMetrics.density).toInt()
        fun para(t: String, bold: Boolean = false) = TextView(a).apply { text = t; textSize = 14f; setPadding(0, pad / 2, 0, pad / 4); if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD) }
        val relay = EditText(a).apply { hint = "https://firmament-relay.your-name.workers.dev"; setText(relayUrl(a)); inputType = InputType.TYPE_TEXT_VARIATION_URI; isSingleLine = true }
        val trusted = EditText(a).apply { hint = "Sites the AI may use without asking (comma separated)"; setText(trustedSites(a).joinToString(", ")) }
        val js = CheckBox(a).apply { text = "Allow the JavaScript tool (asks each time)"; isChecked = allowJs(a) }
        val sens = CheckBox(a).apply { text = "Allow ${t.name} to access sensitive fields"; isChecked = sensitiveGranted(a) }
        fun save() = prefs(a).edit().putString("relay", relay.text.toString().trim().trimEnd('/'))
            .putString("trusted", trusted.text.toString()).putBoolean("allowJs", js.isChecked)
            .putBoolean("sensitive", sens.isChecked).putString("agent", t.name).apply()
        var dlg: AlertDialog? = null
        fun button(label: String, go: () -> Unit) = android.widget.Button(a).apply { text = label; isAllCaps = false; setOnClickListener { go() } }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0)
            addView(para("Use Firmament from ${t.name} on the web and in its apps, with your ${t.name} plan. The same relay and link work for Claude, ChatGPT and Grok. Or skip all this and use the built-in ${t.name} panel (AI Assistant › ${t.name} panel) with an API key."))
            addView(para("1 · Your relay (one time, free)", true))
            addView(para("Claude's servers need an address to reach your phone. Tap below, sign in to Cloudflare (free), and press Deploy. It sets itself up; there's nothing to copy into it."))
            addView(button("Deploy my relay on Cloudflare") { save(); dlg?.dismiss(); a.newTab(DEPLOY, false); a.notice("When it's deployed, copy its workers.dev address and come back to AI Assistant › ${t.name} connector", true) })
            addView(para("Then paste its address here:")); addView(relay)
            addView(para("2 · Add it to ${t.name}", true))
            addView(button("Copy the connector link and open ${t.name}") {
                save(); val r = relayUrl(a)
                if (r.isBlank()) { a.notice("Paste your relay's address first", true); return@button }
                (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Firmament connector", "$r/mcp/${token(a)}"))
                if (Build.VERSION.SDK_INT >= 33) a.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
                a.startForegroundService(Intent(a, McpService::class.java))
                dlg?.dismiss(); a.newTab(t.url, false)
                a.notice("Link copied. ${t.how}", true)
            })
            addView(para("3 · Use it", true))
            addView(para("Keep the connector on (below). ${t.use} Firmament asks you before the AI acts on a new site or submits anything."))
            addView(para("Options", true)); addView(trusted); addView(js); addView(sens)
        }
        dlg = AlertDialog.Builder(a).setTitle("${t.name} connector").setView(android.widget.ScrollView(a).apply { addView(box) })
            .setPositiveButton("Turn on") { _, _ ->
                save()
                if (relayUrl(a).isBlank()) { a.notice("Deploy your relay and paste its address first", true); return@setPositiveButton }
                if (Build.VERSION.SDK_INT >= 33) a.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
                a.startForegroundService(Intent(a, McpService::class.java))
            }
            .setNegativeButton("Turn off") { _, _ -> save(); a.startService(Intent(a, McpService::class.java).setAction(McpService.ACTION_STOP)) }
            .setNeutralButton("Close") { _, _ -> save() }
            .show()
    }
}
