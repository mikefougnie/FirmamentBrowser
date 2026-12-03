package com.firmament.browser

import java.io.File

/**
 * Finds the database name, user and password an imported site expects, by reading its
 * config files: WordPress (define('DB_NAME', …)), Laravel and others (.env), arrays such as
 * 'db' => ['name' => …, 'user' => …, 'pass' => …], $variables, and literal
 * mysqli/mysqli_connect calls. Nothing is guessed: only values written in the files are used.
 */
object DbConfig {
    data class Found(val db: String?, val user: String, val pass: String, val file: String)

    private val DB = setOf("db", "dbname", "db_name", "database", "database_name", "db_database", "name", "dbase")
    private val USER = setOf("user", "username", "dbuser", "db_user", "db_username", "user_name", "dbusername", "uname")
    private val PASS = setOf("pass", "password", "dbpass", "db_pass", "db_password", "passwd", "pwd", "dbpassword")

    private val nameRe = Regex("""(?i)(config|setting|database|db|connect|conn|env)""")

    fun detect(site: File): List<Found> {
        val files = site.walkTopDown().maxDepth(4)
            .onEnter { it.name !in setOf("node_modules", "vendor", ".git", "uploads", "cache", "images", "img") }
            .filter { it.isFile && it.length() in 1..300_000 && (it.name == ".env" || it.name == "wp-config.php" ||
                (it.extension in setOf("php", "inc", "ini", "env") && nameRe.containsMatchIn(it.name))) }
            .take(400).toList()
        val out = LinkedHashMap<String, Found>()
        for (f in files) {
            val text = try { f.readText() } catch (e: Exception) { continue }
            val rel = f.relativeTo(site).path
            scan(text).forEach { (db, u, p) -> if (u.isNotBlank() && u != "root") out.putIfAbsent("$u|$db", Found(db, u, p, rel)) }
        }
        return out.values.toList()
    }

    /** (db?, user, pass) triples found in one file. */
    private fun scan(t: String): List<Triple<String?, String, String>> {
        val res = ArrayList<Triple<String?, String, String>>()
        // WordPress-style constants
        fun def(k: String) = Regex("""define\s*\(\s*['"]$k['"]\s*,\s*['"]([^'"]*)['"]""", RegexOption.IGNORE_CASE).find(t)?.groupValues?.get(1)
        val wu = def("DB_USER")
        if (wu != null) res += Triple(def("DB_NAME"), wu, def("DB_PASSWORD") ?: "")
        // .env style
        fun env(k: String) = Regex("""(?m)^\s*$k\s*=\s*"?([^"\r\n]*)"?\s*$""").find(t)?.groupValues?.get(1)?.trim()
        val eu = env("DB_USERNAME") ?: env("DB_USER")
        if (eu != null) res += Triple(env("DB_DATABASE") ?: env("DB_NAME"), eu, env("DB_PASSWORD") ?: env("DB_PASS") ?: "")
        // literal mysqli('host', 'user', 'pass', 'db') / mysqli_connect(…)
        Regex("""mysqli(?:_connect)?\s*\(\s*['"][^'"]*['"]\s*,\s*['"]([^'"]*)['"]\s*,\s*['"]([^'"]*)['"](?:\s*,\s*['"]([^'"]*)['"])?""")
            .findAll(t).forEach { m -> res += Triple(m.groupValues[3].ifBlank { null }, m.groupValues[1], m.groupValues[2]) }
        // key => 'value' and $key = 'value' pairs, grouped by closeness: a user with the nearest db and password
        data class KV(val key: String, val value: String, val at: Int)
        val kvs = ArrayList<KV>()
        Regex("""['"](\w+)['"]\s*(?:=>|:)\s*['"]([^'"\r\n]*)['"]""").findAll(t).forEach { kvs += KV(it.groupValues[1].lowercase(), it.groupValues[2], it.range.first) }
        Regex("""\$(?:\w+\[['"])?(\w+)(?:['"]\])?\s*=\s*['"]([^'"\r\n]*)['"]\s*;""").findAll(t).forEach { kvs += KV(it.groupValues[1].lowercase(), it.groupValues[2], it.range.first) }
        for (u in kvs.filter { it.key in USER && it.value.isNotBlank() }) {
            fun near(keys: Set<String>) = kvs.filter { it.key in keys && kotlin.math.abs(it.at - u.at) < 600 }.minByOrNull { kotlin.math.abs(it.at - u.at) }
            val p = near(PASS) ?: continue
            val d = near(DB)?.value?.takeIf { Regex("""^[A-Za-z0-9_$-]{1,64}$""").matches(it) }
            res += Triple(d, u.value, p.value)
        }
        return res
    }

    /** The database a site's config names (most often), if any. */
    fun databaseName(found: List<Found>): String? = found.mapNotNull { it.db }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
}
