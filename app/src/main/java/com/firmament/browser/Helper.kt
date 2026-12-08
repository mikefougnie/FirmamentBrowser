package com.firmament.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Media downloads are done by Firmament Helper, a separate open-source (GPL-3.0) app.
 * If it is missing, the newest helper APK is fetched from its GitHub release, checked against
 * GitHub's SHA-256 digest and package name, and handed to Android's installer (which asks the
 * user to confirm; Android does not allow silent installs from apps).
 */
object Helper {
    const val PKG = "com.firmament.helper"
    const val ACTION_GRAB = "com.firmament.helper.GRAB"
    const val REPO = "mikefougnie/firmament-helper"
    const val RELEASES_URL = "https://github.com/$REPO/releases"
    private const val UA = "Firmament"

    fun installed(c: Activity): Boolean = try {
        c.packageManager.getPackageInfo(PKG, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    /** Opens the helper with [url], or offers to install it first. */
    fun grab(c: Activity, url: String) {
        if (installed(c)) {
            c.startActivity(Intent(ACTION_GRAB).setPackage(PKG).putExtra("url", url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        AlertDialog.Builder(c)
            .setTitle("Firmament Helper needed")
            .setMessage("Media downloads use Firmament Helper, a separate open-source app. Download and install it now?")
            .setPositiveButton("Download & install") { _, _ -> fetchAndInstall(c) }
            .setNeutralButton("Releases page") { _, _ -> c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL))) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun fetchAndInstall(c: Activity) {
        Thread {
            val result = runCatching { download(c) }
            c.runOnUiThread {
                result.onSuccess { apk -> install(c, apk) }
                    .onFailure { e ->
                        AlertDialog.Builder(c)
                            .setTitle("Couldn't install the helper")
                            .setMessage("${e.message ?: "Unknown error"}\n\nYou can also get it from the releases page.")
                            .setPositiveButton("Releases page") { _, _ -> c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL))) }
                            .setNegativeButton("OK", null)
                            .show()
                    }
            }
        }.start()
    }

    private fun download(c: Activity): File {
        // The list endpoint, not releases/latest: the helper's releases are marked pre-release.
        val releases = JSONArray(get("https://api.github.com/repos/$REPO/releases?per_page=10"))
        var asset: JSONObject? = null
        for (i in 0 until releases.length()) {
            val r = releases.getJSONObject(i)
            if (r.optBoolean("draft")) continue
            val assets = r.optJSONArray("assets") ?: continue
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                if (a.getString("name").endsWith(".apk", ignoreCase = true)) { asset = a; break }
            }
            if (asset != null) break
        }
        val a = asset ?: throw IllegalStateException("The helper has no release with an APK yet")
        val dir = File(c.cacheDir, "helper").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "firmament-helper.apk")
        download(a.getString("browser_download_url"), file)
        a.optString("digest").takeIf { it.startsWith("sha256:") }?.let { digest ->
            if (!sha256(file).equals(digest.removePrefix("sha256:"), ignoreCase = true)) {
                file.delete()
                throw IllegalStateException("The download didn't match GitHub's checksum")
            }
        }
        if (c.packageManager.getPackageArchiveInfo(file.path, 0)?.packageName != PKG) {
            file.delete()
            throw IllegalStateException("The downloaded file isn't Firmament Helper")
        }
        return file
    }

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000; conn.readTimeout = 30000
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        if (conn.responseCode >= 400) throw IllegalStateException("GitHub returned HTTP ${conn.responseCode}")
        return conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun download(url: String, to: File) {
        var u = url
        var hops = 0
        while (true) {
            val conn = URL(u).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000; conn.readTimeout = 60000
            conn.setRequestProperty("User-Agent", UA)
            val code = conn.responseCode
            if (code in 300..399 && hops++ < 10) {
                u = URL(URL(u), conn.getHeaderField("Location")).toString()
                conn.disconnect()
                continue
            }
            if (code >= 400) throw IllegalStateException("Download failed: HTTP $code")
            conn.inputStream.use { i -> to.outputStream().use { o -> i.copyTo(o) } }
            return
        }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val buf = ByteArray(65536)
            while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun install(c: Activity, apk: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !c.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(c)
                .setTitle("Allow installs from Firmament")
                .setMessage("Turn on \"Allow from this source\" for Firmament, then tap Media Grabber again.")
                .setPositiveButton("Open settings") { _, _ ->
                    c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}")))
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val uri = FileProvider.getUriForFile(c, "${c.packageName}.files", apk)
        c.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
