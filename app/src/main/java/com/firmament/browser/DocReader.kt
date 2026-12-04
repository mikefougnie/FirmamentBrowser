package com.firmament.browser

import android.content.Context
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Text out of documents for the Claude connector's read_document: PDF (PDFBox), Word (.docx),
 * OpenDocument (.odt/.ods/.odp), Excel (.xlsx), PowerPoint (.pptx), and plain text / CSV /
 * JSON / Markdown / HTML.
 */
object DocReader {
    private var pdfReady = false

    /** Download [url] with [cookies]; returns bytes, final URL and content type. */
    fun fetch(url: String, cookies: String?, ua: String): Triple<ByteArray, String, String> {
        var u = url; var hops = 0
        while (true) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false; c.connectTimeout = 15000; c.readTimeout = 60000
            c.setRequestProperty("User-Agent", ua)
            if (!cookies.isNullOrBlank()) c.setRequestProperty("Cookie", cookies)
            val code = c.responseCode
            if (code in 300..399 && hops++ < 8) { u = URL(URL(u), c.getHeaderField("Location")).toString(); c.disconnect(); continue }
            if (code >= 400) throw IllegalStateException("HTTP $code")
            val b = c.inputStream.use { it.readBytes() }
            return Triple(b, u, c.contentType ?: "")
        }
    }

    fun text(ctx: Context, bytes: ByteArray, name: String, type: String): Pair<String, String> {
        val n = name.lowercase().substringBefore('?'); val t = type.lowercase()
        fun isZip() = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
        return when {
            t.contains("pdf") || n.endsWith(".pdf") || (bytes.size > 4 && String(bytes, 0, 4) == "%PDF") -> "PDF" to pdf(ctx, bytes)
            n.endsWith(".docx") || t.contains("wordprocessingml") -> "Word document" to xmlText(zipEntries(bytes, Regex("^word/(document|footnotes|endnotes)\\.xml$")), "w:p")
            n.endsWith(".pptx") || t.contains("presentationml") -> "PowerPoint" to zipEntries(bytes, Regex("^ppt/slides/slide\\d+\\.xml$")).toSortedMap(compareBy { it.filter(Char::isDigit).toIntOrNull() ?: 0 })
                .entries.joinToString("\n\n") { (k, v) -> "— Slide ${k.filter(Char::isDigit)} —\n" + xmlText(mapOf(k to v), "a:p") }
            n.endsWith(".xlsx") || t.contains("spreadsheetml") -> "Excel" to xlsx(bytes)
            Regex("\\.(odt|ods|odp)$").containsMatchIn(n) || t.contains("opendocument") -> "OpenDocument" to xmlText(zipEntries(bytes, Regex("^content\\.xml$")), "text:p")
            isZip() -> "Zip archive" to "Files inside:\n" + listZip(bytes)
            t.contains("html") || n.endsWith(".html") || n.endsWith(".htm") -> "Web page" to html(String(bytes, Charsets.UTF_8))
            else -> "Text" to String(bytes, Charsets.UTF_8)
        }
    }

    private fun pdf(ctx: Context, bytes: ByteArray): String {
        if (!pdfReady) { com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(ctx.applicationContext); pdfReady = true }
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(bytes).use { doc ->
            val s = com.tom_roush.pdfbox.text.PDFTextStripper().apply { sortByPosition = true; pageEnd = "\n\n— page break —\n\n" }
            val out = s.getText(doc)
            return "(${doc.numberOfPages} pages)\n\n" + out.ifBlank { "This PDF has no text layer (it's probably scanned images). Use screenshot to look at it instead." }
        }
    }

    private fun zipEntries(bytes: ByteArray, want: Regex): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) { val e = z.nextEntry ?: break; if (want.matches(e.name)) out[e.name] = z.readBytes().toString(Charsets.UTF_8) }
        }
        return out
    }
    private fun listZip(bytes: ByteArray): String = buildString {
        ZipInputStream(ByteArrayInputStream(bytes)).use { z -> while (true) { val e = z.nextEntry ?: break; append(e.name).append('\n') } }
    }

    /** XML → text: a line per paragraph element [para], tabs and breaks kept. */
    private fun xmlText(parts: Map<String, String>, para: String): String = parts.values.joinToString("\n\n") { x ->
        x.replace(Regex("</$para>"), "\n").replace(Regex("<(w:tab|text:tab)[^>]*/>"), "\t").replace(Regex("<(w:br|text:line-break|a:br)[^>]*/>"), "\n")
            .replace(Regex("<[^>]+>"), "").let(::unescape).replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun xlsx(bytes: ByteArray): String {
        val parts = zipEntries(bytes, Regex("^xl/(sharedStrings\\.xml|workbook\\.xml|worksheets/sheet\\d+\\.xml)$"))
        val shared = Regex("<si>(.*?)</si>", RegexOption.DOT_MATCHES_ALL).findAll(parts["xl/sharedStrings.xml"] ?: "")
            .map { m -> unescape(Regex("<t[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL).findAll(m.groupValues[1]).joinToString("") { it.groupValues[1] }) }.toList()
        val names = Regex("<sheet [^>]*name=\"([^\"]+)\"").findAll(parts["xl/workbook.xml"] ?: "").map { unescape(it.groupValues[1]) }.toList()
        return parts.keys.filter { it.startsWith("xl/worksheets/") }.sortedBy { it.filter(Char::isDigit).toIntOrNull() ?: 0 }.mapIndexed { i, k ->
            val rows = Regex("<row[^>]*>(.*?)</row>", RegexOption.DOT_MATCHES_ALL).findAll(parts[k]!!).map { r ->
                Regex("<c ([^>]*?)(?:/>|>(.*?)</c>)", RegexOption.DOT_MATCHES_ALL).findAll(r.groupValues[1]).joinToString("\t") { c ->
                    val attrs = c.groupValues[1]; val body = c.groupValues[2]
                    val v = Regex("<v>(.*?)</v>", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1)
                        ?: Regex("<t[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1) ?: ""
                    if (attrs.contains("t=\"s\"")) shared.getOrElse(v.toIntOrNull() ?: -1) { "" } else unescape(v)
                }
            }.joinToString("\n")
            "— Sheet: ${names.getOrElse(i) { "Sheet ${i + 1}" }} —\n$rows"
        }.joinToString("\n\n")
    }

    private fun html(h: String) = unescape(h.replace(Regex("<(script|style|noscript)[^>]*>.*?</\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
        .replace(Regex("<(br|/p|/div|/h\\d|/li|/tr)[^>]*>", RegexOption.IGNORE_CASE), "\n").replace(Regex("<[^>]+>"), ""))
        .replace(Regex("[ \t]+"), " ").replace(Regex("\n\\s*\n+"), "\n\n").trim()

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
        .replace(Regex("&#(\\d+);")) { it.groupValues[1].toIntOrNull()?.let { c -> String(Character.toChars(c)) } ?: it.value }
        .replace(Regex("&#x([0-9a-fA-F]+);")) { it.groupValues[1].toIntOrNull(16)?.let { c -> String(Character.toChars(c)) } ?: it.value }
        .replace("&amp;", "&")
}
