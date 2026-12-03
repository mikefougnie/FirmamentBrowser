package com.firmament.browser

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import java.io.File

/**
 * Keeps the last crash so it can be shown (and copied or shared) the next time the app opens.
 */
object CrashLog {
    private var installed = false
    private fun file(c: Context) = File(c.filesDir, "last-crash.txt")

    fun install(c: Context) {
        if (installed) return; installed = true
        val app = c.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val pi = app.packageManager.getPackageInfo(app.packageName, 0)
                file(app).writeText("Firmament ${pi.versionName} · Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT}) · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n" +
                    "Thread: ${t.name}\n\n" + android.util.Log.getStackTraceString(e))
            }
            prev?.uncaughtException(t, e)
        }
    }

    /** If the app crashed last time, say so and offer the details. */
    fun offer(a: Activity) {
        val f = file(a); if (!f.exists()) return
        val text = runCatching { f.readText() }.getOrDefault(""); f.delete()
        if (text.isBlank()) return
        android.app.AlertDialog.Builder(a).setTitle("Firmament closed unexpectedly last time")
            .setMessage("Sorry about that. These details show where it went wrong. Copy or share them so it can be fixed.\n\n" + text.take(3500))
            .setPositiveButton("Copy") { _, _ ->
                (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Firmament crash", text))
                android.widget.Toast.makeText(a, "Copied", android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Share") { _, _ ->
                a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share crash details"))
            }
            .setNegativeButton("Close", null).show()
    }
}
