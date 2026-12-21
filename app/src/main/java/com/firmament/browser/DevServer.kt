package com.firmament.browser

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Local PHP + MariaDB, like XAMPP on the phone.
 *
 * Binaries ship in the APK's native library folder as lib*_exe.so (Android only lets apps
 * execute files from there). MariaDB keeps its data in files/dev/mysql; projects live in
 * files/dev/projects/<name>. PHP's built-in server serves the active project on
 * http://127.0.0.1:8080 through router.php; MariaDB listens on 127.0.0.1:3307 and a socket.
 */
object DevServer {
    const val WEB_PORT = 8080
    const val DB_PORT = 3307
    private const val TAG = "DevServer"

    private lateinit var app: Context
    private val nativeDir get() = File(app.applicationInfo.nativeLibraryDir)
    private val base get() = File(app.filesDir, "dev")
    private val runtime get() = File(base, "runtime")
    private val dataDir get() = File(base, "mysql")
    private val runDir get() = File(base, "run")
    private val tmpDir get() = File(base, "tmp")
    private val logDir get() = File(base, "logs")
    private val toolsDir get() = File(base, "tools")
    /** The web folder: every site is /www/<name>/, e.g. /www/example.com/. */
    val projectsDir get() = File(base, "www")
    val penDir get() = File(base, "pen")
    val sqliteDir get() = File(base, "sqlite").apply { mkdirs() }
    val socket get() = File(runDir, "mysqld.sock")

    @Volatile private var db: Process? = null
    @Volatile private var web: Process? = null
    @Volatile var activeProject: String? = null; private set
    @Volatile var lastError: String = ""

    fun init(ctx: Context) {
        if (!::app.isInitialized) app = ctx.applicationContext
        // Sites used to live in dev/projects; they are now dev/www.
        File(base, "projects").takeIf { it.isDirectory && !projectsDir.exists() }?.renameTo(projectsDir)
        listOf(base, runDir, tmpDir, logDir, toolsDir, projectsDir).forEach { it.mkdirs() }
    }

    private fun exe(name: String) = File(nativeDir, name)
    val available get() = exe("libphp_exe.so").exists() && exe("libmariadbd_exe.so").exists()
    val dbRunning get() = db?.isAlive == true
    val webRunning get() = web?.isAlive == true

    // ---------------- setup ----------------

    /** Unpack MariaDB's share files and Firmament's PHP tools when the app version changes. */
    @Synchronized private fun ensureRuntime() {
        val stamp = File(runtime, ".version")
        val version = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime.toString()
        if (stamp.exists() && stamp.readText() == version) return
        runtime.deleteRecursively(); runtime.mkdirs()
        app.assets.open("devserver/runtime-share.zip").use { unzip(it, runtime, stripTop = false) }
        for (f in app.assets.list("devserver") ?: emptyArray())
            if (f.endsWith(".php")) app.assets.open("devserver/$f").use { i -> File(toolsDir, f).outputStream().use { i.copyTo(it) } }
        stamp.writeText(version)
    }

    /** Secret for Firmament's server tools (search & replace…): only links made by the app carry it. */
    val toolKey: String get() = app.getSharedPreferences("devserver", Context.MODE_PRIVATE).let { p ->
        p.getString("toolKey", null) ?: java.util.UUID.randomUUID().toString().replace("-", "").also { p.edit().putString("toolKey", it).apply() } }
    /** A link to one of the server's tools, with its key. */
    fun toolUrl(tool: String) = "http://127.0.0.1:$WEB_PORT/__firmament/$tool" + (if ('?' in tool) "&" else "?") + "fmk=$toolKey"

    private fun env(pb: ProcessBuilder): ProcessBuilder {
        val e = pb.environment()
        if (secured()) e["MYSQL_PWD"] = rootPassword()
        e["FM_DB_PASSWORD"] = if (secured()) rootPassword() else ""
        e["LD_LIBRARY_PATH"] = nativeDir.absolutePath
        e["TMPDIR"] = tmpDir.absolutePath
        e["HOME"] = base.absolutePath
        e["FM_TOOLS"] = toolsDir.absolutePath
        e["FM_DB_PORT"] = DB_PORT.toString()
        e["FM_KEY"] = toolKey
        Mail.init(app)   // the PHP server can start before the mail server; Mail needs its context first
        e["FM_SMTP_KEY"] = Mail.smtpPassword()
        e["FM_PEN"] = penDir.absolutePath
        e["FM_WWW"] = projectsDir.absolutePath
        e["TZ"] = TimeZone.getDefault().id
        e["PHP_INI_SCAN_DIR"] = ""             // don't look in Termux's config folder
        e["TMP"] = tmpDir.absolutePath; e["TEMP"] = tmpDir.absolutePath
        e["OPENSSL_CONF"] = "/dev/null"
        e["SSL_CERT_FILE"] = File(runtime, "etc/tls/cert.pem").absolutePath
        return pb
    }

    private fun mariadbArgs(vararg extra: String) = listOf(
        exe("libmariadbd_exe.so").absolutePath, "--no-defaults",
        "--basedir=${runtime.absolutePath}", "--datadir=${dataDir.absolutePath}",
        "--lc-messages-dir=${File(runtime, "share/mariadb").absolutePath}",
        "--character-sets-dir=${File(runtime, "share/mariadb/charsets").absolutePath}",
        "--plugin-dir=${nativeDir.absolutePath}", "--tmpdir=${tmpDir.absolutePath}",
        "--socket=${socket.absolutePath}", "--port=$DB_PORT", "--bind-address=127.0.0.1",
        "--pid-file=${File(runDir, "mysqld.pid").absolutePath}",
        "--skip-name-resolve", "--innodb-use-native-aio=0", "--innodb-buffer-pool-size=64M",
        "--max-allowed-packet=256M", "--character-set-server=utf8mb4", "--collation-server=utf8mb4_unicode_ci",
    ) + extra

    /** First run: create the system tables. Root gets no password (local-only server). */
    private fun initDb() {
        if (File(dataDir, "mysql").exists()) return
        dataDir.mkdirs()
        val share = File(runtime, "share/mariadb")
        val sql = buildString {
            append("CREATE DATABASE IF NOT EXISTS mysql;\nUSE mysql;\n")
            append(File(share, "mariadb_system_tables.sql").readText())
            append("\nSET @auth_root_authentication_method='normal';\nSET @skip_auth_root_nopasswd=NULL;\nSET @auth_root_socket=NULL;\n")
            append(File(share, "mariadb_system_tables_data.sql").readText())
        }
        val p = env(ProcessBuilder(mariadbArgs("--bootstrap", "--log-warnings=0"))).redirectErrorStream(true)
            .redirectOutput(File(logDir, "mariadb-init.log")).start()
        p.outputStream.use { it.write(sql.toByteArray()) }
        if (!p.waitFor(120, TimeUnit.SECONDS) || p.exitValue() != 0) {
            dataDir.deleteRecursively()
            throw IllegalStateException("Database setup failed:\n" + File(logDir, "mariadb-init.log").readText().takeLast(1500))
        }
    }

    private fun phpIni(): File {
        val ini = File(base, "php.ini")
        ini.writeText("""
            memory_limit=512M
            upload_max_filesize=1024M
            post_max_size=1024M
            max_execution_time=300
            display_errors=On
            ; Like XAMPP/hosting: errors and warnings show, but PHP 8.4/8.5 "Deprecated" notices about older
            ; code (Textpattern, WordPress plugins…) don't, and output is buffered. Without these, one early
            ; notice was sent before the headers, so css.php went out as text/html and pages lost their styles.
            error_reporting=E_ALL & ~E_DEPRECATED
            output_buffering=4096
            log_errors=On
            error_log=${File(logDir, "php-errors.log").absolutePath}
            ; mail() goes to Firmament's own SMTP server (Local mail, then onward by its delivery setting).
            sendmail_path="${exe("libphp_exe.so").absolutePath} -n ${File(toolsDir, "fm-sendmail.php").absolutePath}"
            SMTP=127.0.0.1
            smtp_port=${Mail.SMTP_PORT}
            date.timezone=${TimeZone.getDefault().id}
            sys_temp_dir=${tmpDir.absolutePath}
            upload_tmp_dir=${tmpDir.absolutePath}
            session.save_path=${tmpDir.absolutePath}
            mysqli.default_host=127.0.0.1
            mysqli.default_port=$DB_PORT
            mysqli.default_user=root
            mysqli.default_password=${if (secured()) rootPassword() else ""}
            mysqli.default_socket=${socket.absolutePath}
            pdo_mysql.default_socket=${socket.absolutePath}
            mysql.default_socket=${socket.absolutePath}
            ; Termux's PHP defaults to /data/data/com.termux/… for these; keep everything in our own folders.
            opcache.lockfile_path=${tmpDir.absolutePath}
            opcache.file_cache=
            opcache.validate_timestamps=1
            opcache.revalidate_freq=0
            soap.wsdl_cache_dir=${tmpDir.absolutePath}
            openssl.cafile=${File(runtime, "etc/tls/cert.pem").absolutePath}
            curl.cainfo=${File(runtime, "etc/tls/cert.pem").absolutePath}
        """.trimIndent())
        return ini
    }

    // ---------------- start / stop ----------------

    /** Start MariaDB (if needed) and serve [project] on port 8080. Blocking; call off the UI thread. */
    @Synchronized fun start(project: String?, withWeb: Boolean = false) {
        check(available) { "This build doesn't include the PHP/MariaDB runtime." }
        ensureRuntime()
        migrateConfigs()
        if (!dbRunning) {
            initDb()
            socket.delete()
            db = env(ProcessBuilder(mariadbArgs("--log-error=${File(logDir, "mariadb.err").absolutePath}")))
                .redirectErrorStream(true).redirectOutput(File(logDir, "mariadb.out")).start()
            val end = System.currentTimeMillis() + 30_000
            while (!socket.exists() && db?.isAlive == true && System.currentTimeMillis() < end) Thread.sleep(200)
            if (!socket.exists()) {
                val log = File(logDir, "mariadb.err").takeIf { it.exists() }?.readText()?.takeLast(1500) ?: ""
                db?.destroy(); db = null
                throw IllegalStateException("MariaDB didn't start.\n$log")
            }
            secureRoot()
        }
        // One PHP server serves all of /www; router.php picks the site from the host name
        // (example.com.localhost) or, for 127.0.0.1, the site picked last (default-site).
        if ((project != null || withWeb) && !webRunning) {
            web?.destroy(); web?.waitFor(3, TimeUnit.SECONDS)
            val root = projectsDir.apply { mkdirs() }
            val pb = env(ProcessBuilder(exe("libphp_exe.so").absolutePath, "-c", phpIni().absolutePath,
                "-S", "127.0.0.1:$WEB_PORT", "-t", root.absolutePath, File(toolsDir, "router.php").absolutePath))
            pb.environment()["PHP_CLI_SERVER_WORKERS"] = "4"   // serve several requests at once
            web = pb.directory(root).redirectErrorStream(true).redirectOutput(File(logDir, "php-server.log")).start()
            Thread.sleep(400)
            if (web?.isAlive != true) throw IllegalStateException("PHP server didn't start:\n" + File(logDir, "php-server.log").readText().takeLast(1500))
        }
        if (project != null) use(project)
        MailServer.start(app)      // PHP's mail() and SMTP on 127.0.0.1:2525 (see Mail.kt)
        lastError = ""
    }

    /** Has the root login been given a password (so the passwordless first-run login is gone)? */
    fun secured() = File(dataDir, "fm-secured").exists()

    /** The root password: generated on first need, kept encrypted with the Keystore. */
    fun rootPassword(): String = Passwords.getBlob(app, "db-root").ifEmpty {
        Passwords.generate(20).also { Passwords.putBlob(app, "db-root", it) }
    }

    /** A generated password for one site's own database user (like the sites you publish), kept encrypted. */
    fun siteDbPassword(blob: String): String = Passwords.getBlob(app, blob).ifEmpty {
        Passwords.generate(20).also { Passwords.putBlob(app, blob, it) }
    }

    private fun sqlQuote(s: String) = "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"

    /** Run SQL as root with the given password (not the marker-dependent default in [client]). */
    private fun queryAs(sql: String, pw: String): String {
        val pb = client("--batch", "--raw", "-e", sql)
        pb.environment()["MYSQL_PWD"] = pw
        val p = pb.redirectErrorStream(true).start()
        val out = readUpTo(p.inputStream, 100_000)
        p.waitFor(30, TimeUnit.SECONDS)
        return out
    }

    /**
     * First run: give root a password on both the socket and TCP, then remember that it is set.
     * If an earlier run already set the password but lost the marker, the stored password is checked instead.
     */
    private fun secureRoot() {
        if (secured()) return
        val pw = rootPassword()
        val q = sqlQuote(pw)
        val out = query("ALTER USER 'root'@'localhost' IDENTIFIED BY $q; " +
            "CREATE USER IF NOT EXISTS 'root'@'127.0.0.1' IDENTIFIED BY $q; " +
            "ALTER USER 'root'@'127.0.0.1' IDENTIFIED BY $q; " +
            "GRANT ALL PRIVILEGES ON *.* TO 'root'@'127.0.0.1' WITH GRANT OPTION; FLUSH PRIVILEGES;")
        val ready = !out.contains("ERROR") || !queryAs("SELECT 1", pw).contains("ERROR")
        if (!ready) return
        File(dataDir, "fm-secured").writeText("1")
        // A web server started before this point has no password in its environment: restart it.
        web?.destroy(); web = null
    }

    /** Change root's password (Settings › Database password). Restarts the local server. */
    @Synchronized fun changeRootPassword(newPw: String): Boolean {
        start(null)
        val q = sqlQuote(newPw)
        val out = query("ALTER USER 'root'@'localhost' IDENTIFIED BY $q; " +
            "ALTER USER 'root'@'127.0.0.1' IDENTIFIED BY $q; FLUSH PRIVILEGES;")
        if (out.contains("ERROR")) return false
        Passwords.putBlob(app, "db-root", newPw)
        File(dataDir, "fm-secured").writeText("1")
        stop()
        return true
    }

    @Synchronized fun stop() {
        web?.destroy(); web = null; activeProject = null
        db?.let { p -> p.destroy(); if (!p.waitFor(15, TimeUnit.SECONDS)) p.destroyForcibly() } // SIGTERM = clean MariaDB shutdown
        db = null
    }

    // ---------------- database tools ----------------

    private fun client(vararg args: String) = env(ProcessBuilder(
        listOf(exe("libmariadb_exe.so").absolutePath, "--no-defaults", "-S", socket.absolutePath, "-uroot",
            "--default-character-set=utf8mb4") + args))

    /** Run SQL and return tab-separated results (first line = column names). */
    fun query(sql: String, database: String? = null, maxBytes: Int = 1_000_000, xml: Boolean = false): String {
        if (!dbRunning) start(null)
        val args = if (xml) mutableListOf("--xml", "-e", sql) else mutableListOf("--batch", "--raw", "-e", sql)
        if (!database.isNullOrBlank()) args += database
        val p = client(*args.toTypedArray()).redirectErrorStream(true).start()
        val out = readUpTo(p.inputStream, maxBytes)
        p.inputStream.close()
        p.waitFor(120, TimeUnit.SECONDS)
        return if (out.length >= maxBytes) "$out\n… (truncated)" else out
    }

    fun databases(): List<String> = query("SHOW DATABASES").lines().drop(1).filter {
        it.isNotBlank() && it !in setOf("information_schema", "performance_schema", "mysql", "sys")
    }

    /** When [database] last changed on disk (its newest file), or 0 if it has no files yet. */
    fun databaseModified(database: String): Long =
        File(dataDir, database).walkTopDown().filter { it.isFile }.maxOfOrNull { it.lastModified() } ?: 0L

    /** Stream a .sql (or .sql.gz) dump into [database], creating it if needed. No size limit. */
    fun importSql(database: String, input: InputStream, gz: Boolean): String {
        start(null)
        query("CREATE DATABASE IF NOT EXISTS `${database.replace("`", "")}` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci")
        val p = client("--max-allowed-packet=256M", "--force", database).redirectErrorStream(true).start()
        val err = StringBuilder()
        val reader = Thread { err.append(p.inputStream.bufferedReader().readText()) }.apply { start() }
        (if (gz) GZIPInputStream(input) else input).use { i -> p.outputStream.use { o -> mysqlCompat(i, o) } }
        p.waitFor(); reader.join(5000)
        return if (p.exitValue() == 0) "Imported into $database" else "Import finished with errors:\n${err.takeLast(2000)}"
    }

    /**
     * Copy a dump, fixing the MySQL-8-only bits MariaDB rejects: utf8mb4_0900_* collations,
     * /*!80xxx … */ version comments (e.g. DEFAULT ENCRYPTION), and GTID / log-bin SET lines.
     * Data rows (INSERT lines) pass through untouched. ISO-8859-1 keeps every byte as-is.
     */
    private fun mysqlCompat(input: InputStream, out: OutputStream) {
        val r = input.bufferedReader(Charsets.ISO_8859_1)
        val w = out.bufferedWriter(Charsets.ISO_8859_1)
        val coll = Regex("utf8mb4_0900_\\w+")
        val v8 = Regex("/\\*!80\\d{3}\\s[^*]*\\*/;?")
        while (true) {
            val line = r.readLine() ?: break
            if (line.startsWith("INSERT INTO") || line.startsWith("REPLACE INTO")) { w.write(line); w.write("\n"); continue }
            if (line.startsWith("SET @@GLOBAL.GTID_PURGED") || line.startsWith("SET @@SESSION.SQL_LOG_BIN") ||
                line.startsWith("SET @MYSQLDUMP_TEMP_LOG_BIN")) continue
            w.write(line.replace(coll, "utf8mb4_unicode_ci").replace(v8, "")); w.write("\n")
        }
        w.flush()
    }

    // ---------------- query backend (local MariaDB, SQLite, remote MySQL) ----------------

    /**
     * Run SQL through dbq.php. [conn] is a saved connection (see Connections);
     * returns dbq's JSON: {sets:[{columns,rows,affected,insertId}], error, ms, server}.
     */
    fun dbq(conn: JSONObject, database: String?, sql: String?, sqlFile: File? = null): String {
        ensureRuntime()
        val req = JSONObject()
        when (conn.optString("driver")) {
            "sqlite" -> {
                val name = database?.takeIf { it.isNotBlank() } ?: return """{"sets":[],"error":"Choose or create a SQLite database first"}"""
                req.put("driver", "sqlite").put("file", File(sqliteDir, safeName(name).removeSuffix(".sqlite") + ".sqlite").absolutePath)
            }
            "local" -> {
                if (!dbRunning) start(null)
                req.put("driver", "mysql").put("socket", socket.absolutePath).put("host", "localhost").put("user", "root").put("password", if (secured()) rootPassword() else "")
                    .put("database", database ?: "")
            }
            else -> req.put("driver", "mysql").put("host", conn.optString("host")).put("port", conn.optInt("port", 3306))
                .put("user", conn.optString("user")).put("password", conn.optString("password"))
                .put("database", database?.ifBlank { null } ?: conn.optString("database")).put("ssl", conn.optBoolean("ssl"))
        }
        if (sqlFile != null) req.put("sqlFile", sqlFile.absolutePath) else req.put("sql", sql ?: "")
        val p = env(ProcessBuilder(exe("libphp_exe.so").absolutePath, "-c", phpIni().absolutePath, File(toolsDir, "dbq.php").absolutePath))
            .redirectError(File(logDir, "dbq.err")).start()
        p.outputStream.use { it.write(req.toString().toByteArray()) }
        val out = readUpTo(p.inputStream, 32_000_000)
        if (!p.waitFor(300, TimeUnit.SECONDS)) { p.destroyForcibly(); return """{"sets":[],"error":"Timed out after 5 minutes"}""" }
        return out.ifBlank { JSONObject().put("sets", org.json.JSONArray()).put("error", "PHP error: " + log("dbq.err").takeLast(800)).toString() }
    }

    fun sqliteDatabases(): List<String> = sqliteDir.listFiles { f -> f.name.endsWith(".sqlite") }
        ?.map { it.name.removeSuffix(".sqlite") }?.sorted() ?: emptyList()

    /** Dump [database] to [out] (structure, data, routines, triggers). */
    fun exportSql(database: String, out: OutputStream) {
        start(null)
        val p = env(ProcessBuilder(exe("libmariadb_dump_exe.so").absolutePath, "--no-defaults", "-S", socket.absolutePath,
            "-uroot", "--single-transaction", "--routines", "--triggers", "--default-character-set=utf8mb4", database))
            .redirectError(File(logDir, "dump.err")).start()
        p.inputStream.use { i -> out.use { i.copyTo(it, 1 shl 16) } }
        p.waitFor()
        check(p.exitValue() == 0) { File(logDir, "dump.err").readText().takeLast(1500) }
    }

    /** Run PHP code with the server's settings (cwd = project root). */
    fun runPhp(code: String, project: String?): String {
        ensureRuntime()
        val dir = project?.let { projectDir(it) } ?: base
        val p = env(ProcessBuilder(exe("libphp_exe.so").absolutePath, "-c", phpIni().absolutePath, "-r", code))
            .directory(dir).redirectErrorStream(true).start()
        val out = readUpTo(p.inputStream, 500_000)
        if (!p.waitFor(60, TimeUnit.SECONDS)) { p.destroyForcibly(); return "$out\n(timed out after 60 s)" }
        return out
    }

    private fun readUpTo(i: InputStream, max: Int): String {
        val buf = java.io.ByteArrayOutputStream(); val chunk = ByteArray(8192)
        while (buf.size() < max) { val n = i.read(chunk, 0, minOf(chunk.size, max - buf.size())); if (n < 0) break; buf.write(chunk, 0, n) }
        return buf.toString("UTF-8")
    }

    /** Make sure the web server is up. */
    fun ensureWeb() = start(activeProject, withWeb = true)

    /** Serve [project] at http://127.0.0.1:8080/ (every site is also at its own .localhost address). */
    fun use(project: String) {
        File(toolsDir, "default-site").writeText(projectDir(project).name)
        activeProject = projectDir(project).name
    }

    /** The site's own address: http://example.com.localhost:8080/ (needs a host-name-safe folder name). */
    fun siteHostUrl(project: String): String? =
        projectDir(project).name.lowercase().takeIf { Regex("[a-z0-9]([a-z0-9.-]*[a-z0-9])?").matches(it) }
            ?.let { "http://$it.localhost:$WEB_PORT/" }

    /**
     * Write the playground's PHP pen and return its URL. [head] (console hook + CSS) is
     * inserted before </head> or at the top, [tail] (JS) at the end — via an output-buffer
     * callback, so header()/redirects in the pen still work.
     */
    fun writePen(php: String, head: String, tail: String): String {
        penDir.mkdirs()
        fun b64(s: String) = android.util.Base64.encodeToString(s.toByteArray(), android.util.Base64.NO_WRAP)
        val prefix = "<?php ob_start(function(\$o){\$h=base64_decode('${b64(head)}');\$t=base64_decode('${b64(tail)}');" +
            "\$p=stripos(\$o,'</head>');\$o=\$p===false?\$h.\$o:substr_replace(\$o,\$h,\$p,0);return \$o.\$t;}); ?>"
        File(penDir, "index.php").writeText(prefix + php)
        query("CREATE DATABASE IF NOT EXISTS playground CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci")
        ensureWeb()
        return "http://127.0.0.1:$WEB_PORT/__firmament/pen/?t=${System.currentTimeMillis()}"
    }

    fun logFile(name: String) = File(logDir, safeName(name))
    fun log(name: String): String = File(logDir, name).takeIf { it.exists() }?.readText()?.takeLast(20_000) ?: ""

    // ---------------- projects ----------------

    fun projectDir(name: String): File {
        val d = File(projectsDir, safeName(name))
        require(d.canonicalPath.startsWith(projectsDir.canonicalPath)) { "Bad project name" }
        return d
    }

    fun projects(): List<String> = projectsDir.listFiles { f -> f.isDirectory }?.map { it.name }?.sorted() ?: emptyList()

    /**
     * Older projects (learning forums made before this change) keep a literal database
     * password and the learner user in config.php. Move them to root and FM_DB_PASSWORD,
     * the same as the templates. Only the two settings lines change.
     */
    fun migrateConfigs() {
        val userLine = Regex("\\\$DB_USER\\s*=\\s*(['\"])learner\\1\\s*;")
        val passLine = Regex("\\\$DB_PASS\\s*=\\s*(['\"]).*?\\1\\s*;")
        projectsDir.walkTopDown().maxDepth(4).filter { it.isFile && it.name == "config.php" }.forEach { f ->
            val text = try { f.readText() } catch (_: Exception) { return@forEach }
            val out = passLine.replace(userLine.replace(text) { "\$DB_USER = 'root';" }) { "\$DB_PASS = getenv('FM_DB_PASSWORD') ?: '';" }
            if (out != text) try { f.writeText(out) } catch (_: Exception) {}
        }
    }

    /**
     * Sign in to the site's database exactly as its config says (PDO to "localhost"), repairing
     * the user if that fails. Returns (all good, a report).
     */
    fun checkSiteDb(name: String): Pair<Boolean, String> {
        start(null)
        val found = DbConfig.detect(projectDir(name))
        val linked = settings(name).optString("database").ifBlank { null }
        if (found.isEmpty()) return true to "No database login was found in the site's config files.\n\nIf it signs in with its own user, add it under Server › Server tools › Database user." +
            (linked?.let { "\n\nLinked database: $it" } ?: "")
        fun b64(v: String) = android.util.Base64.encodeToString(v.toByteArray(), android.util.Base64.NO_WRAP)
        // Sign in exactly as a PHP site would: PDO to "localhost" (the socket), then 127.0.0.1.
        fun test(f: DbConfig.Found, db: String): String = runPhp(
            "\$u=base64_decode('${b64(f.user)}');\$p=base64_decode('${b64(f.pass)}');\$d=base64_decode('${b64(db)}');" +
            "try{\$x=new PDO('mysql:host=localhost;dbname='.\$d,\$u,\$p,[PDO::ATTR_ERRMODE=>PDO::ERRMODE_EXCEPTION]);" +
            "echo 'OK '.\$x->query('SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()')->fetchColumn();}" +
            "catch(Throwable \$e){echo 'ERR '.\$e->getMessage();}", name).trim()
        val out = StringBuilder(); var allOk = true
        for (f in found) {
            val db = f.db ?: linked ?: continue
            var r = test(f, db)
            var fixed = false
            if (!r.startsWith("OK")) {
                runCatching { dbUser(f.user, f.pass, db) }.onFailure { out.append("Couldn't create user ${f.user}: ${it.message}\n") }
                r = test(f, db); fixed = r.startsWith("OK")
            }
            out.append("${f.user} → $db (from ${f.file})\n")
            out.append(when {
                r.startsWith("OK") -> {
                    val n = r.removePrefix("OK ").trim().toIntOrNull() ?: 0
                    (if (fixed) "Fixed: the user is set up and signs in now." else "Signs in fine.") +
                        if (n == 0) { allOk = false; " But the database is empty: use Import database (.sql)." } else " $n tables."
                }
                else -> { allOk = false; "Still can't sign in: ${r.removePrefix("ERR ").take(300)}" }
            }).append("\n\n")
        }
        if (linked != null && found.none { it.db == linked }) out.append("Linked database: $linked\n")
        return allOk to out.toString().trim().ifBlank { "Nothing to check." }
    }
    /**
     * Pretend HTTPS: the local server speaks plain HTTP, so an https:// address on this phone
     * (127.0.0.1, localhost, *.localhost) is loaded over http:// instead. The site itself is told
     * it's on HTTPS (see router.php), so its HTTPS code runs as it does at the host.
     */
    fun localHttp(u: String): String? {
        val m = Regex("^https://(127\\.0\\.0\\.1|localhost|[^/:?#]+\\.localhost)(:(\\d+))?([/?#].*)?$", RegexOption.IGNORE_CASE).find(u) ?: return null
        val port = m.groupValues[3].toIntOrNull()?.takeIf { it != 443 } ?: WEB_PORT
        return "http://${m.groupValues[1]}:$port${m.groupValues[4].ifEmpty { "/" }}"
    }

    fun settings(name: String): JSONObject =
        File(projectDir(name), ".firmament.json").takeIf { it.exists() }?.let { JSONObject(it.readText()) } ?: JSONObject()

    fun saveSettings(name: String, s: JSONObject) = File(projectDir(name), ".firmament.json").writeText(s.toString(2))

    /** Web root: the setting, else public/ if it has index.php (Laravel etc.), else the project folder. */
    fun docRoot(name: String): File {
        val dir = projectDir(name)
        settings(name).optString("docroot").takeIf { it.isNotBlank() }?.let { return File(dir, it) }
        return if (File(dir, "public/index.php").exists()) File(dir, "public") else dir
    }

    /** The file "/" serves: .htaccess DirectoryIndex (e.g. home.php) first, then index.php/html/htm. Relative to the site, or "". */
    fun frontPage(name: String): String {
        val dir = projectDir(name); val root = docRoot(name)
        val ix = Regex("(?mi)^\\s*DirectoryIndex\\s+(.+)$").find(File(root, ".htaccess").takeIf { it.isFile }?.readText() ?: "")
            ?.groupValues?.get(1)?.trim()?.split(Regex("\\s+")).orEmpty()
        return (ix + listOf("index.php", "index.html", "index.htm")).map { File(root, it) }.firstOrNull { it.isFile }
            ?.relativeTo(dir)?.path?.replace(File.separatorChar, '/') ?: ""
    }

    fun createProject(name: String): File {
        val d = projectDir(name)
        if (!d.exists()) {
            Premium.checkNewSite()
            d.mkdirs()
            File(d, "index.php").writeText("""<?php
                |${'$'}db = new mysqli('127.0.0.1', 'root', '', '', ${DB_PORT});
                |?><!doctype html>
                |<meta name="viewport" content="width=device-width, initial-scale=1">
                |<h1>${name.replace("<", "&lt;")}</h1>
                |<p>PHP <?= PHP_VERSION ?> · MariaDB <?= ${'$'}db->server_info ?></p>
                |<p>Edit this file in Firmament → Sites (/www/${name.replace("<", "&lt;")}/).</p>
                |""".trimMargin())
        }
        return d
    }

    // ---------------- templates ----------------

    /** Built-in starter projects (assets/templates/<id>/). */
    val TEMPLATES = linkedMapOf(
        "form" to "Simple form · PHP + SQL + JS + CSS (the sample)",
        "forum" to "Learning forum · PHP + MySQL (accounts, posts, comments, profiles)",
    )

    /** Suggested folder name in /www for a template, domain-style. */
    fun defaultSiteName(template: String) = when (template) { "form" -> "simple-form.test"; "forum" -> "learning-forum.test"; else -> "$template.test" }

    /** A site name that doesn't exist yet: example.test, example-2.test, example-3.test… */
    fun freeName(base: String): String {
        val b = safeName(base).trim('.', ' ')
        val dot = b.lastIndexOf('.').takeIf { it > 0 }
        var n = b; var i = 2
        while (projectDir(n).exists()) n = if (dot != null) b.substring(0, dot) + "-${i++}" + b.substring(dot) else "$b-${i++}"
        return n
    }

    /** Rename /www/<old> to /www/<new>. */
    fun renameProject(old: String, new: String): String {
        val n = safeName(new).trim('.', ' ')
        val from = projectDir(old); val to = projectDir(n)
        require(n.isNotBlank() && n != "." && n != "..") { "Enter a name" }
        require(!to.exists()) { "/www/$n already exists" }
        check(from.renameTo(to)) { "Couldn't rename" }
        if (activeProject == old) use(n)
        return n
    }

    /**
     * Create [name] from a template: copy its files, create a database for it, fill in
     * {{DB_NAME}}, and run its setup.sql. Returns the database name.
     */
    fun createFromTemplate(name: String, template: String): String {
        require(template in TEMPLATES) { "Unknown template" }
        val dir = projectDir(name)
        require(!dir.exists()) { "A project called $name already exists" }
        Premium.checkNewSite()
        val db = safeName(name).lowercase().replace(Regex("[^a-z0-9_]"), "_").take(60)
        fun copy(asset: String, to: File) {
            val kids = app.assets.list(asset).orEmpty()
            if (kids.isEmpty()) {
                val text = app.assets.open(asset).use { it.readBytes() }
                to.parentFile?.mkdirs()
                if (to.name.endsWith(".php") || to.name.endsWith(".md") || to.name.endsWith(".sql"))
                    to.writeText(String(text).replace("{{DB_NAME}}", db))
                else to.writeBytes(text)
            } else kids.forEach { copy("$asset/$it", File(to, it)) }
        }
        copy("templates/$template", dir)
        val setup = File(dir, "setup.sql")
        if (setup.exists()) {
            start(null)
            query("DROP DATABASE IF EXISTS `$db`")
            val msg = setup.inputStream().use { importSql(db, it, gz = false) }
            if (!msg.startsWith("Imported")) throw IllegalStateException(msg)
        }
        saveSettings(name, settings(name).put("database", db).put("template", template))
        return db
    }

    /** Unzip a site into a new project. A single top-level folder in the zip is stripped. */
    fun importZip(name: String, input: InputStream) {
        val d = projectDir(name); if (!d.exists()) Premium.checkNewSite(); d.mkdirs()
        unzip(input, d, stripTop = true)
    }

    /** The single top-level folder of a zip (e.g. "website.com"), or null. Reads names only. */
    fun zipTopFolder(input: InputStream): String? {
        val tmp = File(tmpDir, "probe-${System.nanoTime()}"); tmp.mkdirs()
        return try { extract(input, tmp); tmp.listFiles().orEmpty().filter { it.name != "__MACOSX" }.singleOrNull()?.takeIf { it.isDirectory }?.name }
        finally { tmp.deleteRecursively() }
    }

    /** Create (or update) a MySQL user with full rights on one database. */
    fun dbUser(user: String, pass: String, db: String) {
        fun q(s: String) = "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"
        val d = db.replace("`", "")
        start(null)
        query("CREATE DATABASE IF NOT EXISTS `$d`; " +
            listOf("localhost", "127.0.0.1", "%").joinToString(" ") { h ->
                "CREATE USER IF NOT EXISTS ${q(user)}@'$h' IDENTIFIED BY ${q(pass)}; " +
                "ALTER USER ${q(user)}@'$h' IDENTIFIED BY ${q(pass)}; GRANT ALL PRIVILEGES ON `$d`.* TO ${q(user)}@'$h';"
            } + " FLUSH PRIVILEGES;")
    }

    /** Zip a site. With [topFolder], entries sit under "<name>/" like most hosting backups. */
    fun exportZip(name: String, out: OutputStream, topFolder: Boolean = false) {
        val root = projectDir(name)
        ZipOutputStream(out.buffered()).use { z ->
            root.walkTopDown().filter { it.isFile && it.name != ".firmament.json" }.forEach { f ->
                z.putNextEntry(ZipEntry((if (topFolder) "$name/" else "") + f.relativeTo(root).path.replace(File.separatorChar, '/')))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
    }

    /** Resolve a path inside a project, refusing anything that escapes it. */
    fun projectFile(name: String, rel: String): File {
        val root = projectDir(name).canonicalFile
        val f = File(root, rel.trimStart('/')).canonicalFile
        require(f.path == root.path || f.path.startsWith(root.path + File.separator)) { "Path is outside the project" }
        return f
    }

    fun unzipInto(input: InputStream, dest: File, stripTop: Boolean) { dest.mkdirs(); unzip(input, dest, stripTop) }

    /** A site unpacked from a zip, and the .sql files found with it (in a temp folder: delete [tmp] when done). */
    class Bundle(val site: String, val wanted: String, val sql: List<File>, val tmp: File)

    /**
     * Unpack a site zip into /www. Handles the usual backup shapes:
     *  - website.com/ … and nameddatabase.sql side by side at the top (the .sql stays out of the site),
     *  - a single website.com/ folder (a .sql inside its top level is used too),
     *  - loose site files at the top (the site is named [fallback]).
     */
    fun importBundle(input: InputStream, fallback: String): Bundle {
        Premium.checkNewSite()
        val tmp = File(tmpDir, "bundle-${System.nanoTime()}"); tmp.mkdirs()
        extract(input, tmp)
        fun isSql(f: File) = f.isFile && f.name.lowercase().let { it.endsWith(".sql") || it.endsWith(".sql.gz") }
        val top = tmp.listFiles().orEmpty().filter { it.name != "__MACOSX" && it.name != ".DS_Store" }
        val rootSql = top.filter(::isSql)
        val dirs = top.filter { it.isDirectory }
        val loose = top.filter { it.isFile && !isSql(it) }
        val sqlDir = File(tmp, ".sql-${System.nanoTime()}").apply { mkdirs() }
        val sql = rootSql.map { f -> File(sqlDir, f.name).also { f.renameTo(it) } }.toMutableList()
        val (src, wanted) = if (dirs.size == 1 && loose.isEmpty()) dirs[0] to dirs[0].name else tmp to fallback
        if (sql.isEmpty()) src.listFiles().orEmpty().filter(::isSql).forEach { sql += it }   // a dump kept inside the site
        val name = freeName(wanted.ifBlank { "site" })
        val dest = projectDir(name); dest.mkdirs()
        src.listFiles().orEmpty().filter { it != sqlDir && it.name != "__MACOSX" }.forEach { it.copyRecursively(File(dest, it.name), overwrite = true) }
        return Bundle(name, wanted, sql, tmp)
    }

    /**
     * Unpack a zip into [into]. Reads it through its central directory (java.util.zip.ZipFile),
     * because the streaming reader rejects common zips (stored entries with a data
     * descriptor, as written by many phones and tools) and would stop part-way.
     */
    private fun extract(input: InputStream, into: File) {
        val tmpZip = File(tmpDir.apply { mkdirs() }, "in-${System.nanoTime()}.zip")
        try {
            tmpZip.outputStream().use { input.copyTo(it) }
            val canon = into.canonicalPath + File.separator
            java.util.zip.ZipFile(tmpZip).use { zf ->
                for (e in zf.entries()) {
                    val f = File(into, e.name)
                    if (!f.canonicalPath.startsWith(canon)) throw SecurityException("Bad zip entry ${e.name}")
                    if (e.isDirectory) f.mkdirs()
                    else { f.parentFile?.mkdirs(); zf.getInputStream(e).use { i -> f.outputStream().use { i.copyTo(it) } } }
                }
            }
        } finally { tmpZip.delete() }
    }

    private fun unzip(input: InputStream, dest: File, stripTop: Boolean) {
        val tmp = File(tmpDir, "unzip-${System.nanoTime()}"); tmp.mkdirs()
        extract(input, tmp)
        val top = tmp.listFiles().orEmpty().filter { it.name != "__MACOSX" }
        val src = if (stripTop && top.size == 1 && top[0].isDirectory) top[0] else tmp
        src.copyRecursively(dest, overwrite = true)
        tmp.deleteRecursively()
    }

    fun diag(): String = "native=${nativeDir}\nphp=${exe("libphp_exe.so").exists()} mariadbd=${exe("libmariadbd_exe.so").exists()}\n" +
        "db=${dbRunning} web=${webRunning} project=$activeProject".also { Log.i(TAG, it) }
}
