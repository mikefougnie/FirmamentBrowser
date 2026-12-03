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

    private var prompt: String? = null
    private fun safeFileName(n: String) = n.replace(Regex("[/\\\\:*?\"<>|]"), "_").ifBlank { "file" }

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

        @JavascriptInterface fun create(name: String): String { val n = DevServer.freeName(name); DevServer.createProject(n); return n }
        @JavascriptInterface fun renameSite(old: String, new: String, cb: String) = async(cb) {
            val n = DevServer.renameProject(old, new); Deploy.renameProject(this@ProjectsActivity, old, n); n
        }
        @JavascriptInterface fun suggestName(template: String): String = DevServer.freeName(DevServer.defaultSiteName(template))
        @JavascriptInterface fun templates(): String = JSONObject(DevServer.TEMPLATES as Map<*, *>).toString()
        @JavascriptInterface fun createFromTemplate(name: String, template: String, cb: String) = async(cb) {
            val n = DevServer.freeName(name.ifBlank { DevServer.defaultSiteName(template) })
            DevServer.createFromTemplate(n, template)
            runOnUiThread { DevServerService.ensure(this@ProjectsActivity) }
            n
        }
        @JavascriptInterface fun remove(name: String) { DevServer.projectDir(name).deleteRecursively() }

        @JavascriptInterface fun start(name: String, cb: String) = async(cb) {
            DevServer.start(name); runOnUiThread { DevServerService.ensure(this@ProjectsActivity) }; "Serving $name"
        }
        @JavascriptInterface fun stop(cb: String) = async(cb) { DevServer.stop(); runOnUiThread { DevServerService.stop(this@ProjectsActivity) }; "Stopped" }

        @JavascriptInterface fun openSite(name: String, cb: String) = async(cb) {
            DevServer.start(name); runOnUiThread { DevServerService.ensure(this@ProjectsActivity); openTab("http://127.0.0.1:${DevServer.WEB_PORT}/") }; null
        }
        @JavascriptInterface fun openTool(tool: String, cb: String) = async(cb) {
            DevServer.ensureWeb(); runOnUiThread { DevServerService.ensure(this@ProjectsActivity); openTab("http://127.0.0.1:${DevServer.WEB_PORT}/__firmament/$tool") }; null
        }

        // ---- files ----
        @JavascriptInterface fun listDir(name: String, rel: String): String {
            val dir = DevServer.projectFile(name, rel)
            val a = JSONArray()
            dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))?.forEach {
                a.put(JSONObject().put("name", it.name).put("dir", it.isDirectory).put("size", it.length())
                    .put("mtime", it.lastModified()).put("items", if (it.isDirectory) (it.list()?.size ?: 0) else 0))
            }
            return a.toString()
        }
        /** Every folder in a site (relative paths), for the folder tree and "Move to". */
        @JavascriptInterface fun listFolders(name: String): String {
            val root = DevServer.projectDir(name).canonicalFile
            val a = JSONArray()
            root.walkTopDown().onEnter { a.length() < 5000 }.filter { it.isDirectory && it != root }
                .forEach { a.put(it.relativeTo(root).path) }
            return a.toString()
        }
        /** A small JPEG preview of an image file, as a data: URL ("" if it isn't one). */
        @JavascriptInterface fun thumb(name: String, rel: String, cb: String) = async(cb) {
            val f = DevServer.projectFile(name, rel)
            if (f.extension.lowercase() == "svg") {
                if (f.length() > 300_000) "" else "data:image/svg+xml;base64," + android.util.Base64.encodeToString(f.readBytes(), android.util.Base64.NO_WRAP)
            } else {
                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(f.path, o)
                if (o.outWidth <= 0) "" else {
                    var n = 1; while (o.outWidth / (n * 2) >= 192 && o.outHeight / (n * 2) >= 192) n *= 2
                    val bmp = android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = n })
                    if (bmp == null) "" else {
                        val out = java.io.ByteArrayOutputStream()
                        bmp.compress(if (o.outMimeType == "image/png" || o.outMimeType == "image/gif" || o.outMimeType == "image/webp") android.graphics.Bitmap.CompressFormat.PNG else android.graphics.Bitmap.CompressFormat.JPEG, 75, out)
                        bmp.recycle()
                        (if (o.outMimeType == "image/jpeg") "data:image/jpeg;base64," else "data:image/png;base64,") + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
                    }
                }
            }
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
        /** Rename or move inside a site. Never overwrites; makes missing folders. Returns "" or why it failed. */
        @JavascriptInterface fun rename(name: String, rel: String, newRel: String): String {
            val from = DevServer.projectFile(name, rel); val to = DevServer.projectFile(name, newRel)
            if (!from.exists()) return "$rel no longer exists"
            if (to.exists()) return "${to.name} already exists there"
            if (to.canonicalPath.startsWith(from.canonicalPath + "/")) return "Can't move a folder inside itself"
            to.parentFile?.mkdirs()
            return if (from.renameTo(to)) "" else "Couldn't move $rel"
        }
        @JavascriptInterface fun setDocroot(name: String, rel: String) {
            DevServer.saveSettings(name, DevServer.settings(name).put("docroot", rel.trim('/')))
        }
        @JavascriptInterface fun setDatabase(name: String, db: String) {
            DevServer.saveSettings(name, DevServer.settings(name).put("database", db))
        }

        // ---- file pickers: bring files into a project folder ----
        /** Pick any files (PHP, HTML, images…) and copy them into project/rel. */
        @JavascriptInterface fun importFilesHere(name: String, rel: String, cb: String) = runOnUiThread {
            pickMany { uris -> if (uris.isEmpty()) cancelled(cb) else async(cb) {
                val dir = DevServer.projectFile(name, rel).apply { mkdirs() }
                uris.forEach { u -> contentResolver.openInputStream(u)!!.use { i -> java.io.File(dir, safeFileName(nameOf(u))).outputStream().use { i.copyTo(it) } } }
                "Imported ${uris.size} file(s)"
            } }
        }
        /** Pick a folder on the phone and copy it (with subfolders) into project/rel. */
        @JavascriptInterface fun importFolderHere(name: String, rel: String, cb: String) = runOnUiThread {
            pickTree { t -> if (t == null) cancelled(cb) else async(cb) {
                val label = androidx.documentfile.provider.DocumentFile.fromTreeUri(this@ProjectsActivity, t)?.name ?: "folder"
                val n = copyTree(t, java.io.File(DevServer.projectFile(name, rel), safeFileName(label)))
                "Imported $n file(s) into $label/"
            } }
        }
        /** Pick a .zip and extract it into project/rel. */
        @JavascriptInterface fun importZipHere(name: String, rel: String, cb: String) = runOnUiThread {
            onOpened = { u -> if (u == null) cancelled(cb) else async(cb) {
                contentResolver.openInputStream(u)!!.use { DevServer.unzipInto(it, DevServer.projectFile(name, rel), stripTop = false) }
                "Extracted ${displayName(u)}"
            } }
            openAny.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
        }
        /** New project from a folder on the phone. */
        @JavascriptInterface fun importFolder(cb: String) = runOnUiThread {
            pickTree { t -> if (t == null) cancelled(cb) else async(cb) {
                val label = androidx.documentfile.provider.DocumentFile.fromTreeUri(this@ProjectsActivity, t)?.name ?: "site"
                val n = copyTree(t, DevServer.projectDir(label)); "$label ($n files)"
            } }
        }
        /** New project from loose files (e.g. a few .php files). */
        @JavascriptInterface fun importFiles(cb: String) = runOnUiThread {
            pickMany { uris -> if (uris.isEmpty()) cancelled(cb) else async(cb) {
                val label = prompt ?: safeName(nameOf(uris[0]).substringBeforeLast('.')); prompt = null
                val dir = DevServer.projectDir(label).apply { mkdirs() }
                uris.forEach { u -> contentResolver.openInputStream(u)!!.use { i -> java.io.File(dir, safeFileName(nameOf(u))).outputStream().use { i.copyTo(it) } } }
                label
            } }
        }
        @JavascriptInterface fun setNextName(n: String) { prompt = n.ifBlank { null }?.let { safeName(it) } }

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
        // ---- SQL Editor engines (local MariaDB / SQLite / remote MySQL) ----
        @JavascriptInterface fun connections(): String = Connections.list(this@ProjectsActivity)
        @JavascriptInterface fun saveConnection(json: String): String = Connections.save(this@ProjectsActivity, json)
        @JavascriptInterface fun deleteConnection(id: String) = Connections.delete(this@ProjectsActivity, id)
        /** Run SQL on a connection; value = dbq JSON string. */
        @JavascriptInterface fun dbRun(connId: String, db: String, sql: String, cb: String) = async(cb) {
            DevServer.dbq(Connections.get(this@ProjectsActivity, connId), db, sql)
        }
        /** Pick a .sql file and run it on a connection (SQLite / remote). */
        @JavascriptInterface fun dbRunFile(connId: String, db: String, cb: String) = runOnUiThread {
            onOpened = { u ->
                if (u == null) cancelled(cb) else async(cb) {
                    val tmp = java.io.File(cacheDir, "run-${System.nanoTime()}.sql")
                    contentResolver.openInputStream(u)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    try { DevServer.dbq(Connections.get(this@ProjectsActivity, connId), db, null, tmp) } finally { tmp.delete() }
                }
            }
            openAny.launch(arrayOf("*/*"))
        }
        @JavascriptInterface fun sqliteList(): String = JSONArray(DevServer.sqliteDatabases()).toString()
        @JavascriptInterface fun sqliteDelete(name: String) { java.io.File(DevServer.sqliteDir, safeName(name) + ".sqlite").delete() }
        @JavascriptInterface fun sqliteImport(cb: String) = runOnUiThread {
            onOpened = { u ->
                if (u == null) cancelled(cb) else async(cb) {
                    val name = safeName(displayName(u).substringBeforeLast('.'))
                    contentResolver.openInputStream(u)!!.use { i -> java.io.File(DevServer.sqliteDir, "$name.sqlite").outputStream().use { i.copyTo(it) } }
                    name
                }
            }
            openAny.launch(arrayOf("*/*"))
        }
        @JavascriptInterface fun sqliteExport(name: String, cb: String) = runOnUiThread {
            onCreated = { u -> if (u == null) cancelled(cb) else async(cb) {
                java.io.File(DevServer.sqliteDir, safeName(name) + ".sqlite").inputStream().use { i -> contentResolver.openOutputStream(u)!!.use { i.copyTo(it) } }
                "Exported $name.sqlite"
            } }
            createAny.launch("$name.sqlite")
        }

        // ---- deploy (FTP / FTPS / SFTP) ----
        @JavascriptInterface fun deployProfiles(project: String): String = Deploy.profiles(this@ProjectsActivity, project)
        @JavascriptInterface fun deploySave(project: String, json: String): String = Deploy.save(this@ProjectsActivity, project, json)
        @JavascriptInterface fun deployDelete(project: String, id: String) = Deploy.delete(this@ProjectsActivity, project, id)
        @JavascriptInterface fun deployTest(project: String, id: String, cb: String) = async(cb) { Deploy.test(this@ProjectsActivity, project, id) }
        @JavascriptInterface fun deployCancel() { Deploy.cancelled = true }
        @JavascriptInterface fun deployRun(project: String, id: String, all: Boolean, cb: String) = async(cb) {
            Deploy.sync(this@ProjectsActivity, project, id, all) { d, t, f ->
                runOnUiThread { web.evaluateJavascript("deployProgress($d,$t,${JSONObject.quote(f)})", null) }
            }
        }
        /** Pick files on the phone and upload them straight to the profile's remote folder. */
        @JavascriptInterface fun deployPicked(project: String, id: String, cb: String) = runOnUiThread {
            pickMany { uris -> if (uris.isEmpty()) cancelled(cb) else async(cb) {
                val p = Deploy.profile(this@ProjectsActivity, project, id)
                val root = p.optString("remotePath").trimEnd('/').ifBlank { "." }
                Deploy.open(this@ProjectsActivity, p).use { r ->
                    r.mkdirs(root)
                    uris.forEachIndexed { i, u ->
                        val n = safeFileName(nameOf(u))
                        runOnUiThread { web.evaluateJavascript("deployProgress($i,${uris.size},${JSONObject.quote(n)})", null) }
                        contentResolver.openInputStream(u)!!.use { r.put(it, "$root/$n") }
                    }
                }
                "Uploaded ${uris.size} file(s) to ${p.optString("host")}:$root"
            } }
        }

        @JavascriptInterface fun log(which: String): String = DevServer.log(which)
        @JavascriptInterface fun diag(): String = DevServer.diag()
    }
}

/** phpMyAdmin-style SQL Editor: same bridge as Projects, different page. */
class SqlEditorActivity : ProjectsActivity() {
    override val page: String get() = "sqleditor/index.html"
}
