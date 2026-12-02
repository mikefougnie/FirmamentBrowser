package com.firmament.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.OpenableColumns
import android.webkit.JavascriptInterface
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

/** Keeps the app (and so PHP + MariaDB) alive while the local server runs. */
class DevServerService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { thread { DevServer.stop() }; stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("dev", "Local server", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, DevServerService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 1, Intent(this, ProjectsActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "dev")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("Local server running")
            .setContentText((DevServer.activeProject?.let { "$it · " } ?: "") + "http://127.0.0.1:${DevServer.WEB_PORT}")
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(8, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(8, n)
        return START_NOT_STICKY
    }

    override fun onDestroy() { thread { DevServer.stop() }; super.onDestroy() }

    companion object {
        fun ensure(c: Context) = c.startForegroundService(Intent(c, DevServerService::class.java))
        fun stop(c: Context) = c.startService(Intent(c, DevServerService::class.java).setAction("stop"))
    }
}

/** Projects: local PHP/MariaDB sites, their files and databases. */
open class ProjectsActivity : WebToolActivity() {
    override val page: String get() = "projects/index.html"

    private var onOpened: ((Uri?) -> Unit)? = null
    private var onCreated: ((Uri?) -> Unit)? = null
    private val openAny = registerForActivityResult(ActivityResultContracts.OpenDocument()) { onOpened?.invoke(it); onOpened = null }
    private val createAny = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { onCreated?.invoke(it); onCreated = null }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        DevServer.init(this)
        super.onCreate(savedInstanceState)
    }

    override fun onResume() { super.onResume(); if (hasWeb) web.evaluateJavascript("window.refresh && refresh()", null) }

    override fun bridge(): Any = ProjectsBridge()

    private fun displayName(u: Uri): String =
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null } ?: (u.lastPathSegment ?: "file")

    private fun openTab(url: String) {
        val m = MainActivity.instance ?: return toast("Open the browser first")
        m.runOnUiThread { m.newTab(url, newSession = false, engine = Engine.BLINK) }
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    inner class ProjectsBridge : BaseBridge() {
        @JavascriptInterface fun status(): String = JSONObject()
            .put("available", DevServer.available).put("db", DevServer.dbRunning).put("web", DevServer.webRunning)
            .put("project", DevServer.activeProject ?: "").put("url", "http://127.0.0.1:${DevServer.WEB_PORT}/")
            .put("dbPort", DevServer.DB_PORT).put("socket", DevServer.socket.absolutePath).toString()

        @JavascriptInterface fun list(): String {
            val a = JSONArray()
            DevServer.projects().forEach { p ->
                val s = DevServer.settings(p)
                a.put(JSONObject().put("name", p).put("database", s.optString("database"))
                    .put("docroot", DevServer.docRoot(p).relativeTo(DevServer.projectDir(p)).path))
            }
            return a.toString()
        }

        @JavascriptInterface fun create(name: String) { DevServer.createProject(name) }
        @JavascriptInterface fun remove(name: String) { if (DevServer.activeProject == name) DevServer.stop(); DevServer.projectDir(name).deleteRecursively() }

        @JavascriptInterface fun start(name: String, cb: String) = async(cb) {
            DevServer.start(name); runOnUiThread { DevServerService.ensure(this@ProjectsActivity) }; "Serving $name"
        }
        @JavascriptInterface fun stop(cb: String) = async(cb) { DevServer.stop(); runOnUiThread { DevServerService.stop(this@ProjectsActivity) }; "Stopped" }

        @JavascriptInterface fun openSite(name: String, cb: String) = async(cb) {
            DevServer.start(name); runOnUiThread { DevServerService.ensure(this@ProjectsActivity); openTab("http://127.0.0.1:${DevServer.WEB_PORT}/") }; null
        }
        @JavascriptInterface fun openTool(tool: String, cb: String) = async(cb) {
            val p = DevServer.activeProject ?: DevServer.projects().firstOrNull() ?: DevServer.createProject("default").name
            DevServer.start(p); runOnUiThread { DevServerService.ensure(this@ProjectsActivity); openTab("http://127.0.0.1:${DevServer.WEB_PORT}/__firmament/$tool") }; null
        }

        // ---- files ----
        @JavascriptInterface fun listDir(name: String, rel: String): String {
            val dir = DevServer.projectFile(name, rel)
            val a = JSONArray()
            dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))?.forEach {
                a.put(JSONObject().put("name", it.name).put("dir", it.isDirectory).put("size", it.length()))
            }
            return a.toString()
        }
        @JavascriptInterface fun openFile(name: String, rel: String) {
            val f = DevServer.projectFile(name, rel)
            if (f.length() > 20_000_000) return toast("File is too big to edit here")
            val id = TextStore.put(TextStore.Doc(f.name, f.readText(), "http://127.0.0.1:${DevServer.WEB_PORT}/$rel",
                mode = TextStore.Mode.FILE, path = f.absolutePath))
            startActivity(Intent(this@ProjectsActivity, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_DOC, id))
        }
        @JavascriptInterface fun newFile(name: String, rel: String, dir: Boolean) {
            val f = DevServer.projectFile(name, rel)
            if (dir) f.mkdirs() else { f.parentFile?.mkdirs(); if (!f.exists()) f.writeText("") }
        }
        @JavascriptInterface fun deletePath(name: String, rel: String) { DevServer.projectFile(name, rel).deleteRecursively() }
        @JavascriptInterface fun rename(name: String, rel: String, newRel: String) {
            DevServer.projectFile(name, rel).renameTo(DevServer.projectFile(name, newRel))
        }
        @JavascriptInterface fun setDocroot(name: String, rel: String) {
            DevServer.saveSettings(name, DevServer.settings(name).put("docroot", rel.trim('/')))
        }
        @JavascriptInterface fun setDatabase(name: String, db: String) {
            DevServer.saveSettings(name, DevServer.settings(name).put("database", db))
        }

        // ---- zip import/export (streamed: any size) ----
        @JavascriptInterface fun importZip(cb: String) = runOnUiThread {
            onOpened = { u ->
                if (u == null) cancelled(cb)
                else async(cb) {
                    val name = displayName(u).substringBeforeLast('.').ifBlank { "site" }
                    contentResolver.openInputStream(u)!!.use { DevServer.importZip(name, it) }
                    name
                }
            }
            openAny.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
        }
        @JavascriptInterface fun exportZip(name: String, cb: String) = runOnUiThread {
            onCreated = { u -> if (u == null) cancelled(cb) else async(cb) { contentResolver.openOutputStream(u)!!.use { DevServer.exportZip(name, it) }; "Exported" } }
            createAny.launch("$name.zip")
        }

        // ---- databases ----
        @JavascriptInterface fun databases(cb: String) = async(cb) { JSONArray(DevServer.databases()) }
        @JavascriptInterface fun query(db: String, sql: String, cb: String) = async(cb) { DevServer.query(sql, db) }
        /** Results as MariaDB XML (keeps NULLs and special characters exact). Up to 8 MB. */
        @JavascriptInterface fun queryXml(db: String, sql: String, cb: String) = async(cb) { DevServer.query(sql, db.ifBlank { null }, 8_000_000, xml = true) }
        @JavascriptInterface fun startDb(cb: String) = async(cb) { DevServer.start(null); runOnUiThread { DevServerService.ensure(this@ProjectsActivity) }; "Database running" }
        @JavascriptInterface fun openSqlEditor() = runOnUiThread { startActivity(Intent(this@ProjectsActivity, SqlEditorActivity::class.java)) }
        @JavascriptInterface fun importSql(db: String, cb: String) = runOnUiThread {
            onOpened = { u ->
                if (u == null) cancelled(cb)
                else async(cb) {
                    val fname = displayName(u)
                    val target = db.ifBlank { fname.substringBefore('.').replace(Regex("[^A-Za-z0-9_]"), "_") }
                    contentResolver.openInputStream(u)!!.use { DevServer.importSql(target, it, fname.endsWith(".gz")) }
                }
            }
            openAny.launch(arrayOf("*/*"))
        }
        @JavascriptInterface fun exportSql(db: String, cb: String) = runOnUiThread {
            onCreated = { u -> if (u == null) cancelled(cb) else async(cb) { contentResolver.openOutputStream(u)!!.use { DevServer.exportSql(db, it) }; "Exported $db" } }
            createAny.launch("$db.sql")
        }
        @JavascriptInterface fun createUser(user: String, pass: String, db: String, cb: String) = async(cb) {
            fun q(s: String) = "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"
            val d = db.replace("`", "")
            DevServer.query("CREATE DATABASE IF NOT EXISTS `$d`; " +
                listOf("localhost", "127.0.0.1").joinToString(" ") { h ->
                    "CREATE USER IF NOT EXISTS ${q(user)}@'$h' IDENTIFIED BY ${q(pass)}; " +
                    "ALTER USER ${q(user)}@'$h' IDENTIFIED BY ${q(pass)}; GRANT ALL PRIVILEGES ON `$d`.* TO ${q(user)}@'$h';"
                } + " FLUSH PRIVILEGES;")
            "User $user can now use $d"
        }
        @JavascriptInterface fun log(which: String): String = DevServer.log(which)
        @JavascriptInterface fun diag(): String = DevServer.diag()
    }
}

/** phpMyAdmin-style SQL Editor: same bridge as Projects, different page. */
class SqlEditorActivity : ProjectsActivity() {
    override val page: String get() = "sqleditor/index.html"
}
