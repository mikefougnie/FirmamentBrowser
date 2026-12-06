package com.firmament.browser

import android.app.Activity
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.Executors

/**
 * Extracts downloadable media using yt-dlp. Only works with media the user is
 * authorized to download; DRM-protected streams and access-control bypasses
 * are intentionally not supported.
 */
class MediaGrabberActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val processId = "firmament-media-grabber"
    private lateinit var urlField: EditText
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var downloadButton: Button
    private var downloading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Media Grabber"
        buildUi()
        urlField.setText(intent.getStringExtra("url").orEmpty())
        try {
            YoutubeDL.getInstance().init(applicationContext)
        } catch (e: Exception) {
            status.text = "Downloader initialization failed: ${e.message ?: e.javaClass.simpleName}"
            downloadButton.isEnabled = false
        }
    }

    private fun buildUi() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val scroll = ScrollView(this).apply { addView(content) }
        setContentView(scroll)

        content.addView(TextView(this).apply {
            text = "Download video"
            textSize = 24f
        })
        content.addView(TextView(this).apply {
            text = "Paste a page URL, or open Media Grabber from the browser menu to use the current page. Supported sites depend on yt-dlp extractors."
            textSize = 14f
            setPadding(0, pad / 3, 0, pad)
        })
        urlField = EditText(this).apply {
            hint = "https://example.com/video"
            singleLine = false
            minLines = 2
            setTextIsSelectable(true)
        }
        content.addView(urlField, LinearLayout.LayoutParams(-1, -2))
        downloadButton = Button(this).apply {
            text = "Download video"
            setOnClickListener { startDownload() }
        }
        content.addView(downloadButton)
        content.addView(Button(this).apply {
            text = "Cancel download"
            setOnClickListener { cancelDownload() }
        })
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        content.addView(progress, LinearLayout.LayoutParams(-1, -2))
        status = TextView(this).apply {
            text = "Ready"
            textSize = 14f
            setPadding(0, pad / 2, 0, 0)
        }
        content.addView(status)
    }

    private fun startDownload() {
        if (downloading) return
        val url = urlField.text.toString().trim()
        val parsed = runCatching { android.net.Uri.parse(url) }.getOrNull()
        if (parsed?.scheme !in listOf("http", "https") || parsed?.host.isNullOrBlank()) {
            urlField.error = "Enter a valid http or https URL"
            return
        }

        val folder = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Media")
        if (!folder.exists() && !folder.mkdirs()) {
            status.text = "Could not create the download folder."
            return
        }

        val request = YoutubeDLRequest(url).apply {
            addOption("--no-mtime")
            addOption("--no-playlist")
            addOption("-f", "bestvideo[ext=mp4]+bestaudio[ext=m4a]/best[ext=mp4]/best")
            addOption("--merge-output-format", "mp4")
            addOption("-o", File(folder, "%(title).180B [%(id)s].%(ext)s").absolutePath)
        }

        downloading = true
        downloadButton.isEnabled = false
        progress.progress = 0
        status.text = "Starting…"
        executor.execute {
            try {
                val response = YoutubeDL.getInstance().execute(request, processId) { pct, eta, line ->
                    runOnUiThread {
                        progress.progress = pct.toInt().coerceIn(0, 100)
                        status.text = line.ifBlank {
                            "Downloading: ${pct.toInt()}% · ETA ${eta}s"
                        }
                    }
                }
                runOnUiThread {
                    progress.progress = 100
                    status.text = "Download complete.\nSaved in: ${folder.absolutePath}\n\n${response.out.takeLast(1200)}"
                    Toast.makeText(this, "Video downloaded", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "Download failed.\n${e.message ?: e.javaClass.simpleName}"
                }
            } finally {
                runOnUiThread {
                    downloading = false
                    downloadButton.isEnabled = true
                }
            }
        }
    }

    private fun cancelDownload() {
        if (!downloading) return
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        status.text = "Cancellation requested…"
    }

    override fun onDestroy() {
        if (isFinishing && downloading) {
            runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        }
        executor.shutdown()
        super.onDestroy()
    }
}
