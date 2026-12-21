package com.firmament.browser

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FilterInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** What a sites zip brought in on this phone. */
class Merged(val files: Int, val databases: Int, val failed: List<String>)

/**
 * Sites sync between phones on the same Wi-Fi. The Sites folder and the local MariaDB databases go
 * as one zip through the nearby share, and the receiver accepts it the same way as any file.
 * Files are copied in when new or newer than the copy here. A database is replaced when the copy in
 * the zip is newer than the database here. Nothing else is deleted on the other phone, and the zip
 * stays in Downloads/Firmament as a backup.
 */
object SitesSync {
    const val FILE_NAME = "firmament-sites.zip"
    private const val DB_PREFIX = "__databases/"
    private val DB_NAME = Regex("[A-Za-z0-9_$-]{1,64}")
    private val SYSTEM_DBS = setOf("mysql", "information_schema", "performance_schema", "sys")

    /** The Sites folder and every local database as one zip, in the cache folder the share can read. */
    fun pack(c: Context): File {
        DevServer.init(c)
        val root = DevServer.projectsDir
        val dir = File(c.cacheDir, "share").apply { mkdirs() }
        val out = File(dir, FILE_NAME)
        val tmp = File(dir, "db-export").apply { mkdirs() }
        val dbs = if (DevServer.available) DevServer.databases() else emptyList()
        var n = 0
        try {
            ZipOutputStream(out.outputStream().buffered()).use { z ->
                root.walkTopDown().filter { it.isFile }.forEach { f ->
                    val rel = f.relativeTo(root).invariantSeparatorsPath
                    z.putNextEntry(ZipEntry(rel).apply { time = f.lastModified() })
                    f.inputStream().use { it.copyTo(z) }
                    z.closeEntry()
                    n++
                }
                for (db in dbs) {
                    val modified = DevServer.databaseModified(db).takeIf { it > 0 } ?: System.currentTimeMillis()
                    val dump = File(tmp, "$db.sql")
                    dump.outputStream().buffered().use { DevServer.exportSql(db, it) }
                    z.putNextEntry(ZipEntry("$DB_PREFIX$db.sql").apply { time = modified })
                    dump.inputStream().use { it.copyTo(z) }
                    z.closeEntry()
                    dump.delete()
                    n++
                }
            }
        } finally {
            tmp.deleteRecursively()
        }
        if (n == 0) throw IllegalStateException("There are no sites or databases to send yet.")
        return out
    }

    /** Merge a sites zip into the Sites folder and the local databases. */
    fun unpack(c: Context, uri: Uri): Merged {
        DevServer.init(c)
        val root = DevServer.projectsDir.apply { mkdirs() }.canonicalFile
        var files = 0
        var dbs = 0
        val failed = ArrayList<String>()
        c.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input.buffered()).use { z ->
                generateSequence { z.nextEntry }.forEach { e ->
                    if (e.isDirectory) {
                        // nothing to write
                    } else if (e.name.startsWith(DB_PREFIX)) {
                        val db = e.name.removePrefix(DB_PREFIX).removeSuffix(".sql")
                        // Replace only when the zip's copy is newer than this phone's copy (two seconds of slack).
                        val newer = e.name.endsWith(".sql") && DB_NAME.matches(db) && db !in SYSTEM_DBS &&
                            e.time > DevServer.databaseModified(db) + 2000
                        if (newer) {
                            val err = restoreDb(db, z)
                            if (err == null) dbs++ else failed += "$db: $err"
                        }
                    } else {
                        val target = File(root, e.name).canonicalFile
                        // Stay inside the Sites folder: no "../" entries.
                        val inside = target.path.startsWith(root.path + File.separator)
                        if (inside && (!target.exists() || e.time > target.lastModified() + 2000)) {
                            target.parentFile?.mkdirs()
                            target.outputStream().use { z.copyTo(it) }
                            if (e.time > 0) target.setLastModified(e.time)
                            files++
                        }
                    }
                    z.closeEntry()
                }
            }
        } ?: throw IllegalStateException("Can't open the sites zip")
        return Merged(files, dbs, failed)
    }

    /** Drop [db] and load the dump from [z]. Returns null on success, or the error text. */
    private fun restoreDb(db: String, z: ZipInputStream): String? {
        DevServer.query("DROP DATABASE IF EXISTS `$db`")
        // importSql closes its input; keep the zip open for the next entries.
        val report = DevServer.importSql(db, object : FilterInputStream(z) { override fun close() {} }, gz = false)
        return if (report.startsWith("Imported")) null else report.take(300)
    }
}
