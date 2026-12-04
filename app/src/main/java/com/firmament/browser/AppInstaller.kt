package com.firmament.browser

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

/**
 * One-tap installs of popular PHP platforms into /www (like Softaculous): downloads the newest
 * official release, unpacks it, creates its MySQL database and user, pre-fills the settings it
 * can (WordPress, Drupal), and hands over to the app's own web installer.
 */
object AppInstaller {
    class App(
        val id: String, val name: String, val category: String, val description: String,
        val db: Boolean, val installPath: String, val site: String,
        /** Folder inside the download that is the web root (OpenCart's upload/, MyBB's Upload/). */
        val subdir: String? = null,
        val note: String = "",
        val resolve: () -> String,
    )

    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Firmament"

    private fun get(url: String, accept: String = "*/*"): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000
        c.setRequestProperty("User-Agent", UA); c.setRequestProperty("Accept", accept)
        if (c.responseCode >= 400) throw IllegalStateException("HTTP ${c.responseCode} from ${URL(url).host}")
        return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }
    /** Newest GitHub release: the asset whose name matches [asset], or the source zip. */
    private fun github(repo: String, asset: Regex? = null): String {
        val j = JSONObject(get("https://api.github.com/repos/$repo/releases/latest", "application/vnd.github+json"))
        if (asset != null) {
            val a = j.optJSONArray("assets") ?: JSONArray()
            val list = (0 until a.length()).map { a.getJSONObject(it) }
            (list.firstOrNull { asset.containsMatchIn(it.getString("name")) } ?: list.firstOrNull { it.getString("name").endsWith(".zip", true) })
                ?.let { return it.getString("browser_download_url") }
        }
        return j.getString("zipball_url")
    }

    val APPS = listOf(
        App("wordpress", "WordPress", "Blogs & websites", "The most used website and blog platform. Themes, plugins, block editor.",
            db = true, installPath = "wp-admin/install.php", site = "wordpress.test",
            note = "Database settings are filled in for you; just choose a site title and admin login.") { "https://wordpress.org/latest.zip" },
        App("drupal", "Drupal", "Content management", "Powerful CMS for structured content, communities and big sites.",
            db = true, installPath = "core/install.php", site = "drupal.test",
            note = "Database settings are filled in for you.") {
            val xml = get("https://updates.drupal.org/release-history/drupal/current", "application/xml")
            val link = Regex("<download_link>([^<]+\\.tar\\.gz)</download_link>").find(xml)?.groupValues?.get(1) ?: throw IllegalStateException("Couldn't find Drupal's newest release")
            link.removeSuffix(".tar.gz") + ".zip"
        },
        App("joomla", "Joomla", "Content management", "Popular CMS with built-in multilingual sites, users and extensions.",
            db = true, installPath = "installation/index.php", site = "joomla.test") { github("joomla/joomla-cms", Regex("Full_Package\\.zip$")) },
        App("textpattern", "Textpattern", "Blogs & websites", "Elegant, lightweight CMS for writers and designers (Textile markup, simple templates).",
            db = true, installPath = "textpattern/setup/", site = "textpattern.test") { github("textpattern/textpattern", Regex("^textpattern-[\\d.]+\\.zip$")) },
        App("backdrop", "Backdrop CMS", "Content management", "Drupal's friendly cousin: powerful and simple, for small to medium sites.",
            db = true, installPath = "core/install.php", site = "backdrop.test") { github("backdrop/backdrop", Regex("^backdrop\\.zip$")) },
        App("processwire", "ProcessWire", "Content management", "Developer-friendly CMS with a clean API and custom fields everywhere.",
            db = true, installPath = "install.php", site = "processwire.test") { "https://github.com/processwire/processwire/archive/refs/heads/master.zip" },
        App("grav", "Grav", "Blogs & websites", "Fast flat-file CMS (no database) with an admin panel, Markdown pages.",
            db = false, installPath = "", site = "grav.test") { "https://getgrav.org/download/core/grav-admin/latest" },
        App("bludit", "Bludit", "Blogs & websites", "Simple flat-file blog and site builder (no database).",
            db = false, installPath = "", site = "bludit.test") { github("bludit/bludit") },
        App("phpbb", "phpBB", "Forums", "The classic free forum software: boards, topics, members, moderation.",
            db = true, installPath = "install/", site = "forum.test") {
            val v = runCatching { JSONObject(get("https://version.phpbb.com/phpbb/versions.json")).getJSONObject("stable").let { s -> s.getJSONObject(s.keys().asSequence().sortedDescending().first()).getString("current") } }.getOrDefault("3.3.15")
            "https://download.phpbb.com/pub/release/${v.substringBeforeLast('.')}/$v/phpBB-$v.zip"
        },
        App("mybb", "MyBB", "Forums", "Free, extensible forum software with a friendly admin control panel.",
            db = true, installPath = "install/", site = "mybb.test", subdir = "Upload") { github("mybb/mybb", Regex("\\.zip$")) },
        App("opencart", "OpenCart", "E-commerce", "Open-source online shop: products, carts, payments, extensions.",
            db = true, installPath = "install/", site = "shop.test", subdir = "upload") { github("opencart/opencart", Regex("^opencart-[\\d.]+.*\\.zip$")) },
        App("matomo", "Matomo", "Analytics", "Google-Analytics-style visitor statistics that you host yourself.",
            db = true, installPath = "", site = "matomo.test") { "https://builds.matomo.org/matomo.zip" },
        App("nextcloud", "Nextcloud", "Files & office", "Your own cloud: files, calendar, contacts. Large; best for trying it out.",
            db = true, installPath = "", site = "cloud.test", note = "Large download (~250 MB) and slow to set up on a phone.") { "https://download.nextcloud.com/server/releases/latest.zip" },
    )

    fun catalog(): JSONArray = JSONArray(APPS.map {
        JSONObject().put("id", it.id).put("name", it.name).put("category", it.category).put("description", it.description)
            .put("db", it.db).put("site", DevServer.freeName(it.site)).put("note", it.note)
    })

    private fun secret(n: Int): String {
        val chars = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val r = SecureRandom(); return (1..n).map { chars[r.nextInt(chars.length)] }.joinToString("")
    }

    /**
     * Install [id] as /www/[site]. [progress](stage, percent). Returns {site, url, db:{name,user,pass,host,port}}.
     */
    fun install(ctx: android.content.Context, id: String, site: String, progress: (String, Int) -> Unit): JSONObject {
        val app = APPS.first { it.id == id }
        val name = site.trim().ifBlank { app.site }
        val dir = DevServer.projectDir(name)
        require(!dir.exists() || dir.list().isNullOrEmpty()) { "/www/$name already exists. Choose another name." }
        if (!dir.exists()) Premium.checkNewSite()

        progress("Finding the newest ${app.name}…", -1)
        val url = app.resolve()
        val tmp = File(ctx.cacheDir, "app-$id-${System.nanoTime()}.zip")
        try {
            // Download
            var u = url; var hops = 0
            var c: HttpURLConnection
            while (true) {
                c = URL(u).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false; c.connectTimeout = 15000; c.readTimeout = 60000; c.setRequestProperty("User-Agent", UA)
                val code = c.responseCode
                if (code in 300..399 && hops++ < 10) { u = URL(URL(u), c.getHeaderField("Location")).toString(); c.disconnect(); continue }
                if (code >= 400) throw IllegalStateException("Download failed: HTTP $code")
                break
            }
            val total = c.contentLengthLong
            c.inputStream.use { i -> tmp.outputStream().use { o ->
                val buf = ByteArray(64 * 1024); var done = 0L; var n: Int; var last = -1
                while (i.read(buf).also { n = it } > 0) {
                    o.write(buf, 0, n); done += n
                    val pct = if (total > 0) (done * 100 / total).toInt() else -1
                    if (pct != last) { last = pct; progress("Downloading ${app.name} (${done / 1_048_576} MB)", pct) }
                }
            } }
            // Unpack
            progress("Unpacking…", -1)
            tmp.inputStream().use { DevServer.unzipInto(it, dir, stripTop = true) }
            app.subdir?.let { sub ->
                val s = dir.listFiles()?.firstOrNull { it.isDirectory && it.name.equals(sub, true) }
                if (s != null) {
                    val keep = File(ctx.cacheDir, "app-sub-${System.nanoTime()}"); s.renameTo(keep)
                    dir.listFiles()?.forEach { it.deleteRecursively() }
                    keep.copyRecursively(dir, overwrite = true); keep.deleteRecursively()
                }
            }
        } catch (e: Exception) { dir.deleteRecursively(); throw e } finally { tmp.delete() }

        val out = JSONObject().put("site", name).put("app", app.name)
        // Database + user, and the settings we can write for it.
        if (app.db) {
            progress("Creating the database…", -1)
            val base = name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(20).ifBlank { app.id }
            val db = "${base}_db"; val user = base.take(16); val pass = secret(16)
            DevServer.dbUser(user, pass, db)
            val info = JSONObject().put("name", db).put("user", user).put("pass", pass).put("host", "127.0.0.1").put("port", DevServer.DB_PORT)
                .put("hostPort", "127.0.0.1:${DevServer.DB_PORT}")
            out.put("db", info)
            DevServer.saveSettings(name, DevServer.settings(name).put("db", db).put("dbUser", user).put("app", app.id))
            runCatching { prefill(app.id, dir, db, user, pass) }.onSuccess { if (it) out.put("prefilled", true) }
        } else DevServer.saveSettings(name, DevServer.settings(name).put("app", app.id))

        progress("Starting the server…", -1)
        DevServer.start(name)
        out.put("url", "http://127.0.0.1:${DevServer.WEB_PORT}/" + app.installPath).put("note", app.note)
        return out
    }

    /** Write the app's database settings where it reads them, so its installer can skip that step. */
    private fun prefill(id: String, dir: File, db: String, user: String, pass: String): Boolean {
        fun q(s: String) = "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"
        when (id) {
            "wordpress" -> {
                val sample = File(dir, "wp-config-sample.php").takeIf { it.isFile } ?: return false
                var t = sample.readText()
                    .replace("'database_name_here'", q(db)).replace("'username_here'", q(user)).replace("'password_here'", q(pass))
                    .replace("'localhost'", q("127.0.0.1:${DevServer.DB_PORT}"))
                // Fresh secret keys instead of 'put your unique phrase here'.
                while (t.contains("'put your unique phrase here'")) t = t.replaceFirst("'put your unique phrase here'", q(secret(64)))
                File(dir, "wp-config.php").writeText(t); return true
            }
            "drupal", "backdrop" -> {
                val sd = File(dir, if (id == "drupal") "sites/default" else "")
                val def = File(sd, if (id == "drupal") "default.settings.php" else "settings.php").takeIf { it.isFile } ?: return false
                val settings = File(sd, "settings.php")
                val block = "\n\$databases['default']['default'] = [\n  'database' => ${q(db)},\n  'username' => ${q(user)},\n  'password' => ${q(pass)},\n" +
                    "  'host' => '127.0.0.1',\n  'port' => '${DevServer.DB_PORT}',\n  'driver' => 'mysql',\n  'prefix' => '',\n" +
                    (if (id == "drupal") "  'namespace' => 'Drupal\\\\mysql\\\\Driver\\\\Database\\\\mysql',\n  'autoload' => 'core/modules/mysql/src/Driver/Database/mysql/',\n" else "") +
                    "  'collation' => 'utf8mb4_general_ci',\n];\n"
                if (id == "backdrop") {
                    // Backdrop's settings.php has a $database line; replace it.
                    val t = def.readText().replace("'mysql://user:pass@localhost/database_name'",
                        "'mysql://$user:$pass@127.0.0.1:${DevServer.DB_PORT}/$db'")
                    settings.writeText(t)
                } else settings.writeText(def.readText() + block)
                return true
            }
        }
        return false
    }
}
