package com.firmament.browser

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Sites sync between phones on the same Wi-Fi. The Sites folder goes as one zip through the nearby
 * share, and the receiver accepts it the same way as any file. The receiver then merges it: a file
 * is copied in when it is new, or newer than its copy here. Nothing is deleted on the other phone,
 * and the zip is kept in Downloads/Firmament as a backup.
 */
object SitesSync {
    const val FILE_NAME = "firmament-sites.zip"

    /** The Sites folder as a zip, in the cache folder the share can read. */
    fun pack(c: Context): File {
        DevServer.init(c)
        val root = DevServer.projectsDir
        val dir = File(c.cacheDir, "share").apply { mkdirs() }
        val out = File(dir, FILE_NAME)
        var n = 0
        ZipOutputStream(out.outputStream().buffered()).use { z ->
            root.walkTopDown().filter { it.isFile }.forEach { f ->
                val rel = f.relativeTo(root).invariantSeparatorsPath
                z.putNextEntry(ZipEntry(rel).apply { time = f.lastModified() })
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
                n++
            }
        }
        if (n == 0) throw IllegalStateException("There are no sites to send yet.")
        return out
    }

    /** Merge a sites zip into the Sites folder. Returns how many files were written. */
    fun unpack(c: Context, uri: Uri): Int {
        DevServer.init(c)
        val root = DevServer.projectsDir.apply { mkdirs() }.canonicalFile
        var n = 0
        c.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input.buffered()).use { z ->
                generateSequence { z.nextEntry }.forEach { e ->
                    if (!e.isDirectory) {
                        val target = File(root, e.name).canonicalFile
                        // Stay inside the Sites folder: no "../" entries.
                        val inside = target.path.startsWith(root.path + File.separator)
                        // Two seconds of slack: zip times are rounded to two seconds.
                        if (inside && (!target.exists() || e.time > target.lastModified() + 2000)) {
                            target.parentFile?.mkdirs()
                            target.outputStream().use { z.copyTo(it) }
                            if (e.time > 0) target.setLastModified(e.time)
                            n++
                        }
                    }
                    z.closeEntry()
                }
            }
        }
        return n
    }
}
