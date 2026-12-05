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
    private val openAny = registerForActivityResult(ActivityResultContracts.OpenDocument()) { val f = onOpened; onOpened = null; f?.invoke(it) }
    private val createAny = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { val f = onCreated; onCreated = null; f?.invoke(it) }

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

        /** The database each site's config names ("" = none), found once per session. */
        private val configDb = HashMap<String, String>()
        @JavascriptInterface fun list(): String {
            val a = JSONArray()
            val dbs by lazy { if (DevServer.dbRunning) runCatching { DevServer.databases() }.getOrDefault(emptyList()) else emptyList() }
            DevServer.projects().forEach { p ->
                val s = DevServer.settings(p)
                // No database linked yet (it came in some other way)? Use the one the site's config names, if it exists.
                if (s.optString("database").isBlank()) {
                    val named = configDb.getOrPut(p) { runCatching { DbConfig.databaseName(DbConfig.detect(DevServer.projectDir(p))) ?: "" }.getOrDefault("") }
                    if (named.isNotEmpty() && named in dbs) { s.put("database", named); DevServer.saveSettings(p, s) }
                }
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
        /** Open one file or folder of a site in a browser tab (it must be inside the web root). */
        @JavascriptInterface fun openPage(name: String, rel: String, cb: String) = async(cb) {
            val f = DevServer.projectFile(name, rel).canonicalFile; val root = DevServer.docRoot(name).canonicalFile
            require(f == root || f.path.startsWith(root.path + java.io.File.separator)) { "${f.name} is outside the web root (/${root.relativeTo(DevServer.projectDir(name).canonicalFile).path}), so the server can't show it" }
            val path = f.relativeTo(root).path.split(java.io.File.separatorChar).filter { it.isNotEmpty() }
                .joinToString("/") { android.net.Uri.encode(it) } + if (f.isDirectory && f != root) "/" else ""
            DevServer.start(name); runOnUiThread { DevServerService.ensure(this@ProjectsActivity); openTab("http://127.0.0.1:${DevServer.WEB_PORT}/$path") }; null
        }
        @JavascriptInterface fun openTool(tool: String, cb: String) = async(cb) {
            DevServer.ensureWeb(); runOnUiThread { DevServerService.ensure(this@ProjectsActivity); openTab(DevServer.toolUrl(tool)) }; null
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
        /** Copy a file or folder inside a site. Never overwrites. Returns "" or why it failed. */
        @JavascriptInterface fun copyPath(name: String, rel: String, newRel: String): String {
            val from = DevServer.projectFile(name, rel); val to = DevServer.projectFile(name, newRel)
            if (!from.exists()) return "$rel no longer exists"
            if (to.exists()) return "${to.name} already exists there"
            if (to.canonicalPath.startsWith(from.canonicalPath + "/")) return "Can't copy a folder into itself"
            return try { from.copyRecursively(to, overwrite = false); "" } catch (e: Exception) { "Couldn't copy $rel: ${e.message}" }
        }
        /** Save a file from a site to the phone (a folder is saved as a .zip). */
        @JavascriptInterface fun downloadPath(name: String, rel: String, cb: String) = runOnUiThread {
            val f = DevServer.projectFile(name, rel)
            onCreated = { u ->
                if (u == null) cancelled(cb)
                else async(cb) {
                    contentResolver.openOutputStream(u)!!.use { out ->
                        if (f.isDirectory) java.util.zip.ZipOutputStream(out.buffered()).use { z ->
                            f.walkTopDown().filter { it.isFile }.forEach { x ->
                                z.putNextEntry(java.util.zip.ZipEntry(f.name + "/" + x.relativeTo(f).path.replace(java.io.File.separatorChar, '/')))
                                x.inputStream().use { it.copyTo(z) }; z.closeEntry()
                            }
                        } else f.inputStream().use { it.copyTo(out) }
                    }
                    "Saved ${f.name}${if (f.isDirectory) ".zip" else ""}"
                }
            }
            createAny.launch(if (f.isDirectory) "${f.name}.zip" else f.name)
        }
        /** Unpack a .zip that is inside a site, into the folder it sits in. */
        @JavascriptInterface fun extractHere(name: String, rel: String, cb: String) = async(cb) {
            val f = DevServer.projectFile(name, rel)
            f.inputStream().use { DevServer.unzipInto(it, f.parentFile!!, stripTop = false) }
            "Extracted ${f.name}"
        }
        /** Import a .sql that is inside a site into the site's database. */
        @JavascriptInterface fun importSqlFile(name: String, rel: String, cb: String) = async(cb) {
            val f = DevServer.projectFile(name, rel)
            val found = DbConfig.detect(DevServer.projectDir(name))
            val db = DevServer.settings(name).optString("database").ifBlank { null } ?: DbConfig.databaseName(found) ?: sqlBaseName(f.name)
            val msg = f.inputStream().use { DevServer.importSql(db, it, f.name.lowercase().endsWith(".gz")) }
            DevServer.saveSettings(name, DevServer.settings(name).put("database", db))
            found.forEach { c -> runCatching { DevServer.dbUser(c.user, c.pass, c.db ?: db) } }
            "$msg · database \"$db\""
        }
        /**
         * Check that the site can sign in to its database the way its config says, and fix what
         * Firmament can: a missing user, a changed password, a missing database.
         */
        @JavascriptInterface fun checkSiteDb(name: String, cb: String) = async(cb) { checkDb(name) }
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
        @JavascriptInterface fun createUser(user: String, pass: String, db: String, cb: String) = async(cb) { DevServer.dbUser(user, pass, db); "User $user can now use $db" }

        /**
         * One step: pick a site's .zip and its .sql together (or either one). The site is named
         * after the zip's top folder (or the zip), the database as the site's config names it
         * (else after the .sql file), and the config's database user is created so the site
         * runs exactly as it is.
         */
        @JavascriptInterface fun importSite(cb: String) = runOnUiThread {
            pickMany(arrayOf("*/*")) { uris ->
                if (uris.isEmpty()) return@pickMany cancelled(cb)
                async(cb) {
                    val zips = uris.filter { nameOf(it).lowercase().endsWith(".zip") }
                    val sqls = uris.filter { nameOf(it).lowercase().let { n -> n.endsWith(".sql") || n.endsWith(".sql.gz") } }
                    if (zips.isEmpty() && sqls.isEmpty()) throw IllegalArgumentException("Pick the site's .zip and/or its .sql file")
                    val out = JSONObject(); val notes = JSONArray()
                    var site: String? = null
                    // Every .sql to import: picked ones, and any found in the zip.
                    val dumps = ArrayList<Pair<String, () -> java.io.InputStream>>()
                    var bundle: DevServer.Bundle? = null
                    zips.firstOrNull()?.let { z ->
                        val b = contentResolver.openInputStream(z)!!.use { DevServer.importBundle(it, nameOf(z).substringBeforeLast('.')) }
                        bundle = b; site = b.site; out.put("site", b.site)
                        if (b.site != safeName(b.wanted).trim('.', ' ')) notes.put("/www/${b.wanted}/ already exists, so this copy is /www/${b.site}/")
                        b.sql.forEach { f -> dumps += f.name to { f.inputStream() } }
                    }
                    if (zips.size > 1) notes.put("Only the first .zip was imported")
                    sqls.forEach { u -> dumps += nameOf(u) to { contentResolver.openInputStream(u)!! } }
                    val found = site?.let { DbConfig.detect(DevServer.projectDir(it)) }.orEmpty()
                    val cfgDb = DbConfig.databaseName(found)
                    try {
                        dumps.forEachIndexed { i, (fname, open) ->
                            val fromFile = sqlBaseName(fname)
                            // One dump and a config that names its database: use that name, so the site connects.
                            val db = if (dumps.size == 1 && cfgDb != null) cfgDb else fromFile
                            if (db != fromFile) notes.put("$fname was imported as database \"$db\", the name the site's config uses")
                            val msg = open().use { DevServer.importSql(db, it, fname.lowercase().endsWith(".gz")) }
                            if (!msg.startsWith("Imported")) notes.put(msg)
                            if (i == 0) {
                                out.put("database", db)
                                site?.let { s -> DevServer.saveSettings(s, DevServer.settings(s).put("database", db)) }
                            }
                        }
                    } finally { bundle?.tmp?.deleteRecursively() }
                    // The config's own login, so the site connects as it does at the host.
                    val users = JSONArray()
                    for (f in found) {
                        val db = f.db ?: out.optString("database").ifBlank { null } ?: continue
                        try { DevServer.dbUser(f.user, f.pass, db); users.put("${f.user} → $db") }
                        catch (e: Exception) { notes.put("Couldn't create user ${f.user}: ${e.message}") }
                    }
                    if (site != null && found.isEmpty() && dumps.isNotEmpty())
                        notes.put("No database login was found in the site's files. If it connects with its own user, add it under Server & databases › Database user.")
                    out.put("users", users).put("notes", notes)
                }
            }
        }
        private fun checkDb(name: String): String {
            DevServer.start(null)
            val found = DbConfig.detect(DevServer.projectDir(name))
            val linked = DevServer.settings(name).optString("database").ifBlank { null }
            if (found.isEmpty()) return "No database login was found in the site's config files.\n\nIf it signs in with its own user, add it under Server › Server tools › Database user." +
                (linked?.let { "\n\nLinked database: $it" } ?: "")
            fun b64(v: String) = android.util.Base64.encodeToString(v.toByteArray(), android.util.Base64.NO_WRAP)
            // Sign in exactly as a PHP site would: PDO to "localhost" (the socket), then 127.0.0.1.
            fun test(f: DbConfig.Found, db: String): String = DevServer.runPhp(
                "\$u=base64_decode('${b64(f.user)}');\$p=base64_decode('${b64(f.pass)}');\$d=base64_decode('${b64(db)}');" +
                "try{\$x=new PDO('mysql:host=localhost;dbname='.\$d,\$u,\$p,[PDO::ATTR_ERRMODE=>PDO::ERRMODE_EXCEPTION]);" +
                "echo 'OK '.\$x->query('SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()')->fetchColumn();}" +
                "catch(Throwable \$e){echo 'ERR '.\$e->getMessage();}", name).trim()
            val out = StringBuilder()
            for (f in found) {
                val db = f.db ?: linked ?: continue
                var r = test(f, db)
                var fixed = false
                if (!r.startsWith("OK")) {
                    runCatching { DevServer.dbUser(f.user, f.pass, db) }.onFailure { out.append("Couldn't create user ${f.user}: ${it.message}\n") }
                    r = test(f, db); fixed = r.startsWith("OK")
                }
                out.append("${f.user} → $db (from ${f.file})\n")
                out.append(when {
                    r.startsWith("OK") -> {
                        val n = r.removePrefix("OK ").trim().toIntOrNull() ?: 0
                        (if (fixed) "Fixed: the user is set up and signs in now." else "Signs in fine.") +
                            if (n == 0) " But the database is empty: use Import database (.sql)." else " $n tables."
                    }
                    else -> "Still can't sign in: ${r.removePrefix("ERR ").take(300)}"
                }).append("\n\n")
            }
            if (linked != null && found.none { it.db == linked }) out.append("Linked database: $linked\n")
            return out.toString().trim().ifBlank { "Nothing to check." }
        }
        private fun sqlBaseName(fname: String) =
            fname.replace(Regex("(?i)\\.sql(\\.gz)?$"), "").replace(Regex("[^A-Za-z0-9_]"), "_").take(64).ifBlank { "site_db" }

        /** Import a .sql into a site's database (its linked one, else the name its config uses). */
        @JavascriptInterface fun importSiteSql(name: String, cb: String) = runOnUiThread {
            onOpened = { u ->
                if (u == null) cancelled(cb)
                else async(cb) {
                    val found = DbConfig.detect(DevServer.projectDir(name))
                    val fname = displayName(u)
                    val db = DevServer.settings(name).optString("database").ifBlank { null }
                        ?: DbConfig.databaseName(found) ?: sqlBaseName(fname)
                    val msg = contentResolver.openInputStream(u)!!.use { DevServer.importSql(db, it, fname.lowercase().endsWith(".gz")) }
                    DevServer.saveSettings(name, DevServer.settings(name).put("database", db))
                    found.forEach { f -> runCatching { DevServer.dbUser(f.user, f.pass, f.db ?: db) } }
                    "$msg · database \"$db\""
                }
            }
            openAny.launch(arrayOf("*/*"))
        }

        /** Export: the site as <site>.zip (files inside a <site>/ folder), then its database as <db>.sql. */
        @JavascriptInterface fun exportSite(name: String, withDb: Boolean, cb: String) = runOnUiThread {
            fun done(ok: Boolean, v: String) = runOnUiThread {
                web.evaluateJavascript("fmDone(${JSONObject.quote(cb)}, {ok:$ok,${if (ok) "value" else "error"}:${JSONObject.quote(v)}})", null)
            }
            onCreated = { u ->
                if (u == null) cancelled(cb)
                else kotlin.concurrent.thread {
                    try {
                        contentResolver.openOutputStream(u)!!.use { DevServer.exportZip(name, it, topFolder = true) }
                        val db = if (!withDb) null else DevServer.settings(name).optString("database").ifBlank { null }
                            ?: DbConfig.databaseName(DbConfig.detect(DevServer.projectDir(name)))?.takeIf { it in DevServer.databases() }
                        if (db == null) done(true, if (withDb) "Exported $name.zip (no database linked to this site)" else "Exported $name.zip")
                        else runOnUiThread {
                            onCreated = { u2 ->
                                if (u2 == null) done(true, "Exported $name.zip (database skipped)")
                                else async(cb) { contentResolver.openOutputStream(u2)!!.use { DevServer.exportSql(db, it) }; "Exported $name.zip and $db.sql" }
                            }
                            createAny.launch("$db.sql")
                        }
                    } catch (e: Throwable) { done(false, e.message ?: e.toString()) }
                }
            }
            createAny.launch("$name.zip")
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

        /** Pick mode (opened from the Sandbox): hand the tapped file back and close. */
        @JavascriptInterface fun pickFile(site: String, rel: String) = runOnUiThread {
            setResult(RESULT_OK, Intent().putExtra("site", site).putExtra("rel", rel)); finish()
        }
        @JavascriptInterface fun log(which: String): String = DevServer.log(which)
        /** For the server file view: free space, the log files, and each database's size and table count. */
        @JavascriptInterface fun serverInfo(): String {
            val st = android.os.StatFs(DevServer.projectsDir.apply { mkdirs() }.path)
            val logs = JSONArray()
            listOf("php-server.log", "php-errors.log", "mariadb.err", "mariadb-init.log").forEach { n ->
                val f = DevServer.logFile(n); if (f.exists()) logs.put(JSONObject().put("name", n).put("size", f.length()).put("mtime", f.lastModified()))
            }
            return JSONObject().put("free", st.availableBytes).put("total", st.totalBytes).put("logs", logs).toString()
        }
        @JavascriptInterface fun dbInfo(cb: String) = async(cb) {
            DevServer.start(null)
            val sizes = HashMap<String, Pair<Long, Int>>()
            DevServer.query("SELECT table_schema, COALESCE(SUM(data_length + index_length), 0), COUNT(*) FROM information_schema.tables GROUP BY table_schema")
                .lines().drop(1).forEach { l -> val c = l.split('\t'); if (c.size >= 3) sizes[c[0]] = (c[1].toLongOrNull() ?: 0L) to (c[2].toIntOrNull() ?: 0) }
            val used = HashMap<String, MutableList<String>>()
            DevServer.projects().forEach { p -> DevServer.settings(p).optString("database").takeIf { it.isNotBlank() }?.let { used.getOrPut(it) { mutableListOf() } += p } }
            JSONArray(DevServer.databases().map { d ->
                JSONObject().put("name", d).put("size", sizes[d]?.first ?: 0).put("tables", sizes[d]?.second ?: 0).put("sites", JSONArray(used[d].orEmpty()))
            })
        }
        @JavascriptInterface fun dropDatabase(db: String, cb: String) = async(cb) {
            DevServer.query("DROP DATABASE IF EXISTS `${db.replace("`", "")}`")
            DevServer.projects().forEach { p -> if (DevServer.settings(p).optString("database") == db) DevServer.saveSettings(p, DevServer.settings(p).put("database", "")) }
            "Deleted database $db"
        }
        @JavascriptInterface fun diag(): String = DevServer.diag()
    }
}

/** phpMyAdmin-style SQL Editor: same bridge as Projects, different page. */
class SqlEditorActivity : ProjectsActivity() {
    override val page: String get() = "sqleditor/index.html"
}
