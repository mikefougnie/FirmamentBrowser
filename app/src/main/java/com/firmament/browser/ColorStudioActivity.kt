package com.firmament.browser

import android.content.Intent
import android.webkit.JavascriptInterface

/** Color Studio: picker, harmonies, contrast, and sampling colours with the camera. */
class ColorStudioActivity : WebToolActivity() {
    override val page = "colors/index.html"
    override fun bridge(): Any = ColorBridge()

    inner class ColorBridge : BaseBridge() {
        @JavascriptInterface fun openBuilder() = runOnUiThread { startActivity(Intent(this@ColorStudioActivity, BuilderActivity::class.java)) }
    }
}

/** Barcode and QR scanner. */
class ScannerActivity : WebToolActivity() {
    override val page = "scanner/index.html"
    override fun bridge(): Any = ScanBridge()

    inner class ScanBridge : BaseBridge() {
        /** Open an address (or a search for any other text) in a new tab. */
        @JavascriptInterface fun openInTab(url: String) = runOnUiThread {
            val m = MainActivity.instance
            if (m != null) { m.runOnUiThread { m.newTab(url, newSession = false) }; startActivity(Intent(this@ScannerActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
            else startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url), this@ScannerActivity, MainActivity::class.java))
            finish()
        }
        @JavascriptInterface fun searchUrl(q: String): String = Settings.searchUrl(this@ScannerActivity, q)
        /** Hand non-web codes (tel:, mailto:, geo:, WIFI:…) to the phone. */
        @JavascriptInterface fun openExternal(uri: String) = runOnUiThread {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri))) }.onFailure { toast("No app can open that") }
        }
    }
}
