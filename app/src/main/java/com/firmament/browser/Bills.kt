package com.firmament.browser

import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Finds a bill in a message's text: the amount it asks for, when it is due, and whether it is past due or with
 * collections. A bill needs a due phrase ("amount due", "payment due", "pay by") with an amount near it; a
 * receipt or a payment notice ("payment received", "thank you for your payment") is never a bill.
 */
object Bills {
    class Bill(val amount: String, val dueIso: String?, val dueLabel: String?, val pastDue: Boolean, val collections: Boolean) {
        fun toJson(): JSONObject = JSONObject().put("amount", amount).put("dueIso", dueIso ?: "")
            .put("dueLabel", dueLabel ?: "").put("pastDue", pastDue).put("collections", collections)
    }

    private val dueWord = Regex("""amount\s+owed|balance\s+owed|you\s+owe|total\s+owed|(?:current|outstanding|statement|account|total|unpaid)\s+balance|balance\s+due|amount\s+due|total\s+due|payment\s+due|past\s+due|due\s+(?:on|by)|pay\s+by|minimum\s+payment""", RegexOption.IGNORE_CASE)
    // With a $ or USD, or a comma-grouped amount with cents (statements often leave the $ off).
    private val amount = Regex("""(?:US\$|\$|USD\s?)\s?\d{1,3}(?:,\d{3})+(?:\.\d{2})?|(?:US\$|\$|USD\s?)\s?\d+(?:\.\d{2})?|\b\d{1,3}(?:,\d{3})+\.\d{2}\b""", RegexOption.IGNORE_CASE)
    private val notBill = Regex("""payment\s+(?:received|confirmed|processed|was\s+successful)|thank\s+you\s+for\s+your\s+payment|paid\s+in\s+full|you\s+paid|\breceipt\b|was\s+charged|\brefund""", RegexOption.IGNORE_CASE)
    private val pastDue = Regex("""past\s+due|overdue|late\s+fee|final\s+notice|second\s+notice|final\s+demand""", RegexOption.IGNORE_CASE)
    private val collections = Regex("""in\s+collections?|collection\s+agency|referred\s+to\s+(?:a\s+)?collections?|credit\s+bureau|charge-?off""", RegexOption.IGNORE_CASE)
    private val monthDay = Regex("""\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.?\s+(\d{1,2})(?:st|nd|rd|th)?(?:,?\s+(\d{4}))?\b""", RegexOption.IGNORE_CASE)
    private val slashDate = Regex("""\b\d{1,2}/\d{1,2}/(?:\d{4}|\d{2})\b""")
    private val isoDate = Regex("""\b\d{4}-\d{2}-\d{2}\b""")
    private val labelFmt = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)

    fun find(text: String, today: LocalDate = LocalDate.now(ZoneId.systemDefault())): Bill? {
        if (notBill.containsMatchIn(text)) return null
        for (m in dueWord.findAll(text)) {
            val win = text.substring((m.range.first - 60).coerceAtLeast(0), (m.range.last + 120).coerceAtMost(text.length))
            val amt = amount.find(win)?.value ?: continue
            val due = findDate(win, today)
            val past = pastDue.containsMatchIn(text) || (due != null && due.isBefore(today))
            return Bill(
                amount = amt.replace(Regex("""US\$|USD\s?""", RegexOption.IGNORE_CASE), "$").replace(" ", ""),
                dueIso = due?.toString(), dueLabel = due?.format(labelFmt),
                pastDue = past, collections = collections.containsMatchIn(text))
        }
        return null
    }

    private fun findDate(s: String, today: LocalDate): LocalDate? {
        monthDay.find(s)?.let { m ->
            val y = m.groupValues[3].ifEmpty { null }
            val str = m.value.replace(Regex("""(st|nd|rd|th)\b""", RegexOption.IGNORE_CASE), "").replace(".", "").replace(",", "")
                .replace(Regex("""sept\b""", RegexOption.IGNORE_CASE), "Sep").trim()
            val full = if (y == null) "$str ${today.year}" else str
            val d = parse(full, "MMM d yyyy") ?: parse(full, "MMMM d yyyy") ?: return null
            // No year in the message: the date nearest the front of this year (a bill from last year rolls to next).
            return if (y == null && d.isBefore(today.minusDays(300))) d.plusYears(1) else d
        }
        slashDate.find(s)?.let { return parse(it.value, "M/d/yyyy") ?: parse(it.value, "M/d/yy") }
        isoDate.find(s)?.let { return parse(it.value, "yyyy-MM-dd") }
        return null
    }

    private fun parse(s: String, pattern: String): LocalDate? = try {
        LocalDate.parse(s, java.time.format.DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(Locale.ENGLISH))
    } catch (e: Exception) { null }
}
