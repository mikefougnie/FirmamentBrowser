package com.firmament.browser

import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Reader view: the page's article (Mozilla Readability) in clean type, with size, font, width
 * and colours, and Read aloud (Android text-to-speech, the paragraph being read highlighted).
 */
class ReaderTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "reader/index.html"
    override fun bridge(): Any = ReaderBridge()

    private var tts: TextToSpeech? = null

    override fun destroy() { runCatching { tts?.stop(); tts?.shutdown() }; super.destroy() }

    private fun js(code: String) = runOnUiThread { runCatching { web.evaluateJavascript(code, null) } }

    inner class ReaderBridge : BaseBridge() {
        @JavascriptInterface fun article(): String = JSONObject().put("url", pendingUrl).put("html", pendingHtml).toString()

        @JavascriptInterface fun openPage(url: String) = runOnUiThread {
            val m = MainActivity.instance
            if (m != null && url == pendingUrl) finish()             // the page itself: just go back to it
            else { m?.runOnUiThread { m.newTab(url, false) }; finish() }
        }

        @JavascriptInterface fun speak(json: String, from: Int, lang: String) = runOnUiThread {
            val parts = runCatching { JSONArray(json) }.getOrNull() ?: return@runOnUiThread
            fun go(t: TextToSpeech) {
                runCatching { if (lang.isNotBlank()) t.setLanguage(Locale.forLanguageTag(lang)) }
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String) { js("fmSpeaking(${id.toIntOrNull() ?: -1})") }
                    override fun onDone(id: String) { if (id.toIntOrNull() == parts.length() - 1) js("fmSpeaking(-1)") }
                    @Deprecated("Deprecated in Java") override fun onError(id: String) { js("fmSpeaking(-1)") }
                    override fun onStop(id: String, interrupted: Boolean) {}
                })
                t.stop()
                for (i in from.coerceAtLeast(0) until parts.length())
                    t.speak(parts.getString(i), TextToSpeech.QUEUE_ADD, null, i.toString())
            }
            val t = tts
            if (t != null) go(t)
            else tts = TextToSpeech(this@ReaderTool) { status ->
                if (status == TextToSpeech.SUCCESS) tts?.let { go(it) }
                else { toast("Text-to-speech isn't available on this phone"); js("fmSpeaking(-1)") }
            }
        }

        @JavascriptInterface fun stopSpeaking() = runOnUiThread { runCatching { tts?.stop() } }
    }

    companion object {
        @Volatile var pendingUrl = ""
        @Volatile var pendingHtml = ""
    }
}

/** The old way in: opens the tab. */
class ReaderActivity : ToolActivity("reader")
