package com.firmament.browser

import android.app.Activity
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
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
    private lateinit var cancelButton: Button
    @Volatile private var downloading = false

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
            text = "Media Grabber"
            textSize = 24f
        })
        content.addView(TextView(this).apply {
            text = "Paste a page URL, or open Media Grabber from the browser menu to use the current page. Supported sites depend on yt-dlp extractors."
            textSize = 14f
            setPadding(0, pad / 3, 0, pad)
        })
        urlField = EditText(this).apply {
            hint = "https://example.com/video"
            setSingleLine(false)
            minLines = 2
            setTextIsSelectable(true)
        }
        content.addView(urlField, LinearLayout.LayoutParams(-1, -2))
        formatButton = Button(this).apply {
            text = "Format: video (tap for audio)"
            setOnClickListener { audioOnly = !audioOnly; updateButtons() }
        }
        content.addView(formatButton)
        downloadButton = Button(this).apply {
            setOnClickListener { startDownload() }
        }
        updateButtons()
        content.addView(downloadButton)
        cancelButton = Button(this).apply {
            text = "Cancel download"
            isEnabled = false
            setOnClickListener { cancelDownload() }
        }
        content.addView(cancelButton)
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

    /** Video (the best mp4 or video file), or audio only (converted to MP3). */
    private var audioOnly = false
    private lateinit var formatButton: Button

    private fun updateButtons() {
        formatButton.text = if (audioOnly) "Format: audio, MP3 (tap for video)" else "Format: video (tap for audio)"
        downloadButton.text = if (audioOnly) "Download audio" else "Download video"
    }

    private fun startDownload() {
        if (downloading) return
        val url = urlField.text.toString().trim()
        val parsed = runCatching { Uri.parse(url) }.getOrNull()
        if (parsed?.scheme !in listOf("http", "https") || parsed?.host.isNullOrBlank()) {
            urlField.error = "Enter a valid http or https URL"
            return
        }

        val baseFolder = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir, "Media")
        val folder = File(baseFolder, System.currentTimeMillis().toString())
        if (!folder.exists() && !folder.mkdirs()) {
            status.text = "Could not create the temporary download folder."
            return
        }
        val existingFiles = folder.listFiles()?.map { it.name }?.toSet().orEmpty()

        val request = YoutubeDLRequest(url).apply {
            addOption("--no-mtime")
            addOption("--no-playlist")
            addOption("--no-overwrites")
            if (audioOnly) {
                // Audio files (a podcast, a song page, a direct .mp3/.m4a link) become MP3.
                addOption("-f", "bestaudio/best")
                addOption("-x")
                addOption("--audio-format", "mp3")
            } else addOption("-f", "best[ext=mp4]/best")
            addOption("-o", File(folder, "%(title).180B [%(id)s].%(ext)s").absolutePath)
        }

        downloading = true
        downloadButton.isEnabled = false
        cancelButton.isEnabled = true
        progress.progress = 0
        status.text = "Starting…"

        executor.execute {
            try {
                val response = YoutubeDL.getInstance().execute(request, processId) { pct, eta, line ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            progress.progress = pct.toInt().coerceIn(0, 100)
                            status.text = line.ifBlank {
                                "Downloading: ${pct.toInt()}% · ETA ${eta}s"
                            }
                        }
                    }
                }
                val downloaded = folder.listFiles()
                    ?.filter { it.isFile && it.name !in existingFiles && !it.name.endsWith(".part") }
                    ?.maxByOrNull { it.lastModified() }
                    ?: throw IllegalStateException("yt-dlp finished, but the downloaded file could not be located.")

                val savedLocation = publishDownload(downloaded)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        progress.progress = 100
                        status.text = "Download complete.\nSaved to: $savedLocation\n\n${response.out.takeLast(1000)}"
                        Toast.makeText(this, "Video downloaded", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        status.text = "Download failed.\n${e.message ?: e.javaClass.simpleName}"
                    }
                }
            } finally {
                downloading = false
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        downloadButton.isEnabled = true
                        cancelButton.isEnabled = false
                    }
                }
            }
        }
    }

    /**
     * Publish to the public Downloads collection on Android 10+. Older Android
     * versions retain the file in the app-specific Downloads folder.
     */
    private fun publishDownload(source: File): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return source.absolutePath
        }

        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(source.extension.lowercase()) ?: "application/octet-stream"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, source.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Firmament")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        val resolver = contentResolver
        val destination = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Android could not create a file in Downloads.")

        try {
            resolver.openOutputStream(destination)?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IllegalStateException("Android could not open the destination file.")
            val ready = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(destination, ready, null, null)
            source.delete()
            source.parentFile?.delete()
            return "Downloads/Firmament/${source.name}"
        } catch (e: Exception) {
            resolver.delete(destination, null, null)
            throw e
        }
    }

    private fun cancelDownload() {
        if (!downloading) return
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        status.text = "Cancellation requested…"
        cancelButton.isEnabled = false
    }

    override fun onDestroy() {
        if (isFinishing && downloading) {
            runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        }
        executor.shutdown()
        super.onDestroy()
    }
}
