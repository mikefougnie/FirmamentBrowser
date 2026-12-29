package com.firmament.browser

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.yausername.youtubedl_android.YoutubeDL

/**
 * A small dialog. Pressing Download hands the job to MediaGrabService and closes, so the
 * download continues in the background with progress in the notification.
 * Only works with media the user is authorized to download; DRM-protected streams and
 * access-control bypasses are intentionally not supported.
 */
class MediaGrabberActivity : Activity() {
    private lateinit var urlField: EditText
    private lateinit var status: TextView
    private lateinit var formatButton: Button
    private lateinit var downloadButton: Button
    private lateinit var updateOptIn: CheckBox
    /** Audio only (converted to MP3), or video (the best mp4 or video file). */
    private var audioOnly = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setFinishOnTouchOutside(true)
        buildUi()
        // Shrink the window to a dialog, centred over the page.
        window.setLayout((resources.displayMetrics.widthPixels * 0.92).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
        urlField.setText(intent.getStringExtra("url").orEmpty())
        try {
            YoutubeDL.getInstance().init(applicationContext)
        } catch (e: Exception) {
            status.text = "Downloader initialization failed: ${e.message ?: e.javaClass.simpleName}"
            downloadButton.isEnabled = false
        }
    }

    private fun buildUi() {
        val pad = (18 * resources.displayMetrics.density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        setContentView(content)

        content.addView(TextView(this).apply { text = "Media Grabber"; textSize = 20f })
        urlField = EditText(this).apply {
            hint = "https://example.com/video"
            setSingleLine(false)
            minLines = 2
            setTextIsSelectable(true)
        }
        content.addView(urlField, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        formatButton = Button(this).apply { setOnClickListener { audioOnly = !audioOnly; updateButtons() } }
        content.addView(formatButton)
        downloadButton = Button(this).apply { setOnClickListener { startDownload() } }
        content.addView(downloadButton)
        updateOptIn = CheckBox(this).apply {
            text = "Allow yt-dlp executable updates outside app updates"
            isChecked = getSharedPreferences("grabber", MODE_PRIVATE).getBoolean("allowYtDlpUpdates", false)
            setOnCheckedChangeListener { _, checked ->
                val prefs = getSharedPreferences("grabber", MODE_PRIVATE)
                if (checked) {
                    android.app.AlertDialog.Builder(this@MediaGrabberActivity)
                        .setTitle("Allow downloader executable updates?")
                        .setMessage("This lets Media Grabber download and replace the yt-dlp executable independently of Firmament updates. The bundled version continues to work if you decline. Only enable this if you understand and want this separate executable update path.")
                        .setPositiveButton("Allow updates") { _, _ -> prefs.edit().putBoolean("allowYtDlpUpdates", true).apply() }
                        .setNegativeButton("Keep bundled version") { _, _ -> prefs.edit().putBoolean("allowYtDlpUpdates", false).apply(); isChecked = false }
                        .setOnCancelListener { prefs.edit().putBoolean("allowYtDlpUpdates", false).apply(); isChecked = false }
                        .show()
                } else prefs.edit().putBoolean("allowYtDlpUpdates", false).apply()
            }
        }
        content.addView(updateOptIn)
        status = TextView(this).apply {
            text = "The download keeps going if you close this. Progress and Cancel are in the notification."
            textSize = 13f
            setPadding(0, pad / 2, 0, 0)
        }
        content.addView(status)
        updateButtons()
    }

    private fun updateButtons() {
        formatButton.text = if (audioOnly) "Format: audio, MP3 (tap for video)" else "Format: video (tap for audio)"
        downloadButton.text = if (audioOnly) "Download audio" else "Download video"
    }

    private fun startDownload() {
        val url = urlField.text.toString().trim()
        val parsed = runCatching { Uri.parse(url) }.getOrNull()
        if (parsed?.scheme !in listOf("http", "https") || parsed?.host.isNullOrBlank()) {
            urlField.error = "Enter a valid http or https URL"
            return
        }
        MediaGrabService.start(this, url, audioOnly)
        Toast.makeText(this, "Downloading in the background", Toast.LENGTH_SHORT).show()
        finish()
    }
}
