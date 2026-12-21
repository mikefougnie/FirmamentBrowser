package com.firmament.browser

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast

/** A bar at the bottom of the screen for each download: progress while it runs, then Open / Show in folder. */
object DownloadBar {
    private const val TAG = "fmDownloads"
    private val handler = Handler(Looper.getMainLooper())

    fun track(a: Activity, id: Long, name: String) {
        val dm = a.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val root = a.findViewById<ViewGroup>(android.R.id.content)
        val dp = { v: Int -> (v * a.resources.displayMetrics.density).toInt() }
        val accent = 0xFF3DAEE9.toInt()
        val holder = root.findViewWithTag<LinearLayout>(TAG) ?: LinearLayout(a).apply {
            tag = TAG; orientation = LinearLayout.VERTICAL
            root.addView(this, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        // The bar sits above the phone's navigation bar (the app draws under it), so its holder
        // leaves room for that bar and carries the same colour, so the strip below the buttons is part of the bar.
        holder.setBackgroundColor(0xFF232629.toInt())
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(holder) { v, ins ->
            v.setPadding(0, 0, 0, ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom)
            ins
        }
        holder.requestApplyInsets()
        val bar = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF232629.toInt()); setPadding(dp(16), dp(10), dp(12), dp(10)) }
        val title = TextView(a).apply { text = name; setTextColor(0xFFFCFCFC.toInt()); textSize = 15f; maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
        val status = TextView(a).apply { text = "Starting\u2026"; setTextColor(0xFFA1A9B1.toInt()); textSize = 12.5f }
        val actions = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.START }
        val progress = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true; max = 100; progressTintList = ColorStateList.valueOf(accent) }
        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(title); addView(status) }, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(top)
        // The buttons sit on their own row under the file name, so a finished download never squeezes them.
        bar.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        bar.addView(progress, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(8) })
        holder.addView(bar)

        fun button(label: String, click: () -> Unit) = Button(a).apply {
            text = label; isAllCaps = false; setTextColor(accent); setBackgroundColor(0); setOnClickListener { click() }
        }
        lateinit var poll: Runnable
        fun close() { handler.removeCallbacks(poll); holder.removeView(bar); if (holder.childCount == 0) root.removeView(holder) }
        fun show(vararg buttons: Button) { actions.removeAllViews(); buttons.forEach { actions.addView(it) } }

        show(button("Cancel") { runCatching { dm.remove(id) }; close() })
        poll = Runnable {
            val c = runCatching { dm.query(DownloadManager.Query().setFilterById(id)) }.getOrNull()
            if (c == null || !c.moveToFirst()) { c?.close(); close(); return@Runnable }
            val st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val got = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            c.close()
            when (st) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    progress.isIndeterminate = false; progress.progress = 100
                    status.text = "Download complete \u00b7 " + mb(got)
                    show(button("Open") { openFile(a, dm, id) }, button("Show in folder") { showFolder(a) }, button("\u2715") { close() })
                }
                DownloadManager.STATUS_FAILED -> {
                    status.text = "Download failed"; progress.visibility = View.GONE
                    show(button("Dismiss") { close() })
                }
                else -> {
                    if (total > 0) {
                        val pct = got * 100 / total
                        progress.isIndeterminate = false; progress.progress = pct.toInt()
                        status.text = "Downloading $pct% \u00b7 " + mb(got) + " of " + mb(total)
                    } else status.text = "Downloading " + mb(got)
                    handler.postDelayed(poll, 400)
                }
            }
        }
        handler.post(poll)
    }

    private fun mb(b: Long) = String.format("%.1f MB", b / 1048576.0)

    private fun openFile(a: Activity, dm: DownloadManager, id: Long) {
        // Prefer a FileProvider link to the saved file (other apps, and the package installer for an APK, can read it);
        // the download manager's own address is the fallback.
        val local = runCatching {
            dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                if (c.moveToFirst()) android.net.Uri.parse(c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))).path else null
            }
        }.getOrNull()
        val file = local?.let { java.io.File(it) }?.takeIf { it.exists() }
        val uri = file?.let { runCatching { androidx.core.content.FileProvider.getUriForFile(a, "${a.packageName}.files", it) }.getOrNull() }
            ?: dm.getUriForDownloadedFile(id) ?: run { Toast.makeText(a, "Can't find that file", Toast.LENGTH_SHORT).show(); return }
        // The extension decides the type (SQL, APK, zip...), since the download manager often reports a generic one.
        val ext = file?.extension?.lowercase().orEmpty()
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: dm.getMimeTypeForDownloadedFile(id) ?: "*/*"
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .setClipData(android.content.ClipData.newRawUri("", uri))
        // The chooser lets the person pick an app when none is the default, and it passes the read grant on.
        runCatching { a.startActivity(Intent.createChooser(view, "Open with")) }
            .onFailure { Toast.makeText(a, "No app can open .$ext files. Use Show in folder instead.", Toast.LENGTH_LONG).show() }
    }

    private fun showFolder(a: Activity) {
        runCatching { a.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) }
            .onFailure { Toast.makeText(a, "No downloads app found", Toast.LENGTH_SHORT).show() }
    }
}
