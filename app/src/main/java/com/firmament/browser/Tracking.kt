package com.firmament.browser

import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/** A package tracking number in a message: the carrier and the number. */
object Tracking {
    class Pkg(val carrier: String, val number: String) {
        fun toJson(): JSONObject = JSONObject().put("carrier", carrier).put("number", number)
    }

    // UPS numbers are unmistakable: 1Z plus 16 characters.
    private val ups = Regex("""\b1Z[0-9A-Z]{16}\b""")
    private val usps = Regex("""\b(?:9[1-5]\d{18,20}|\d{20,22})\b""")
    private val fedex = Regex("""\b(?:\d{12}|\d{15})\b""")
    private val dhl = Regex("""\b\d{10,11}\b""")
    private val cue = Regex("""track(?:ing|ed)?|shipment|shipped|package|parcel|delivery|delivered|out\s+for\s+delivery""", RegexOption.IGNORE_CASE)
    private val carrierName = Regex("""\b(UPS|USPS|FedEx|DHL)\b""", RegexOption.IGNORE_CASE)

    fun find(text: String): Pkg? {
        ups.find(text)?.let { return Pkg("UPS", it.value) }
        // Other carriers' numbers are only trusted next to a tracking word, so order and phone numbers are not taken.
        for (m in cue.findAll(text)) {
            val win = text.substring(max(0, m.range.first - 90), min(text.length, m.range.last + 120))
            val named = carrierName.find(win)?.value?.uppercase()
            val num = when (named) {
                "USPS" -> usps.find(win)?.value?.let { "USPS" to it }
                "FEDEX" -> fedex.find(win)?.value?.let { "FedEx" to it }
                "DHL" -> dhl.find(win)?.value?.let { "DHL" to it }
                else -> usps.find(win)?.value?.let { "USPS" to it }
                    ?: fedex.find(win)?.value?.let { "FedEx" to it }
            }
            if (num != null) return Pkg(num.first, num.second)
        }
        return null
    }
}
