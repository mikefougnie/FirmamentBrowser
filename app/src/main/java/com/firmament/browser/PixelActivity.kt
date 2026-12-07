package com.firmament.browser

import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.webkit.JavascriptInterface
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONObject

/** Pixel editor: draws with transparency, opens images from the phone and saves PNGs back to it. */
/** An image sent to the pixel editor from elsewhere in the browser. */
class PixelPending(val name: String, val mime: String, val bytes: ByteArray)

class PixelTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "pixel/index.html"
    override fun bridge(): Any = PixelBridge()

    companion object {
        /** An image another part of the browser sent here (for example "Open in pixel editor"); the page takes it once. */
        @Volatile var pending: PixelPending? = null
    }

    /** The file that was opened (Save writes back to it); null for a new drawing. */
    private var current: Uri? = null
    private var currentName = ""
    private var openCb: String? = null
    private var saveCb: String? = null
    private var savePng: ByteArray? = null

    private val openImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val cb = openCb ?: return@registerForActivityResult; openCb = null
        if (uri == null) { cancelled(cb); return@registerForActivityResult }
        async(cb) {
            val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            if (bytes.size > 25_000_000) throw IllegalStateException("That image is too big for the pixel editor")
            val mime = contentResolver.getType(uri) ?: "image/png"
            // Only PNG and WebP can be written back with transparency; others save as a new PNG.
            val writable = mime == "image/png" && runCatching { contentResolver.openOutputStream(uri, "wa")?.close(); true }.getOrDefault(false)
            current = if (writable) uri else null
            currentName = nameOf(uri)
            JSONObject().put("name", currentName).put("canSave", writable)
                .put("data", "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)).toString()
        }
    }
    private val saveAs = registerForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val cb = saveCb ?: return@registerForActivityResult; saveCb = null
        val png = savePng; savePng = null
        if (uri == null || png == null) { cancelled(cb); return@registerForActivityResult }
        async(cb) {
            contentResolver.openOutputStream(uri, "wt")!!.use { it.write(png) }
            current = uri; currentName = nameOf(uri)
            JSONObject().put("name", currentName).toString()
        }
    }

    inner class PixelBridge : BaseBridge() {
        @JavascriptInterface fun openImage(cb: String) = runOnUiThread { openCb = cb; openImage.launch(arrayOf("image/png", "image/gif", "image/jpeg", "image/webp", "image/bmp", "image/x-icon", "image/*")) }
        /** Save over the opened file (PNG); falls back to Save as when there isn't one. */
        @JavascriptInterface fun save(pngBase64: String, suggested: String, cb: String) {
            val png = Base64.decode(pngBase64.substringAfter(','), Base64.DEFAULT)
            val target = current
            if (target == null) runOnUiThread { saveCb = cb; savePng = png; saveAs.launch(suggested) }
            else async(cb) { contentResolver.openOutputStream(target, "wt")!!.use { it.write(png) }; JSONObject().put("name", currentName).toString() }
        }
        @JavascriptInterface fun saveAs(pngBase64: String, suggested: String, cb: String) = runOnUiThread {
            saveCb = cb; savePng = Base64.decode(pngBase64.substringAfter(','), Base64.DEFAULT); saveAs.launch(suggested)
        }
        @JavascriptInterface fun newDrawing() { current = null; currentName = "" }
        /** The image sent from the browser (if any), once: the page opens it as a new drawing. */
        @JavascriptInterface fun pendingImage(cb: String) = async(cb) {
            val p = pending ?: return@async null
            pending = null; current = null; currentName = p.name
            JSONObject().put("name", p.name).put("canSave", false)
                .put("data", "data:${p.mime};base64," + Base64.encodeToString(p.bytes, Base64.NO_WRAP)).toString()
        }
        /** Share the PNG with another app. */
        @JavascriptInterface fun sharePng(pngBase64: String, name: String) = runOnUiThread {
            val dir = java.io.File(cacheDir, "share").apply { mkdirs() }
            val f = java.io.File(dir, name.ifBlank { "pixel-art.png" }); f.writeBytes(Base64.decode(pngBase64.substringAfter(','), Base64.DEFAULT))
            val uri = androidx.core.content.FileProvider.getUriForFile(this@PixelTool, "$packageName.files", f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
        }
    }
}

/** The old way in: opens the tab. */
class PixelActivity : ToolActivity("pixel")
