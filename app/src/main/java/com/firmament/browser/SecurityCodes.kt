package com.firmament.browser

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast

/** One-time codes in mail: found in a message, shown on its notification, and typed into a page's code field. */
object SecurityCodes {
    /** Markup, links, colour codes and entities are removed first, so their digits are never a code. */
    private val tags = Regex("""<style[\s\S]*?</style>|<script[\s\S]*?</script>|<[^>]+>|https?://\S+|www\.\S+|#[0-9a-fA-F]{3,8}\b|&#?\w+;""")
    /** Only a number labelled as a sign-in or verification code: "security code 468496", "OTP: 554411". Promo, zip, error and order numbers never match these words. */
    private val strong = Regex("""(?<![\w#/=&.-])(?:(?:security|verification|verify|confirmation|sign[- ]?in|log[- ]?in|login|authentication|access|one[- ]time|2fa|two[- ]factor|two[- ]step|mfa|passcode)\s+(?:code|passcode|number)|otp|passcode)\b[^\w\n]{0,4}(?:is|:|-|=)?[^\w\n]{0,4}(\d{3}[- ]\d{3}|\d{4,8})(?![\w%$/-]|[.,]\d)""", RegexOption.IGNORE_CASE)
    /** A plain "code is 123456": counts only when the mail is about signing in or verifying, and the word before it is not promo, order or the like. */
    private val plain = Regex("""(?<![\w#/=&.-])code\b[^\w\n]{0,4}(?:is|:|-|=)?[^\w\n]{0,4}(\d{3}[- ]\d{3}|\d{4,8})(?![\w%$/-]|[.,]\d)""", RegexOption.IGNORE_CASE)
    /** The mail is about signing in or verifying. */
    private val verifyContext = Regex("""verif|sign.?in|log.?in|authenticat|one.?time|passcode|two.?(?:factor|step)|2fa|do not share|don'?t share""", RegexOption.IGNORE_CASE)
    /** Words just before a number that mean it is not a code: promo codes, order or tracking numbers, prices, colours. */
    private val notCode = Regex("""promo|coupon|discount|gift|reward|referral|zip|postal|error|order|tracking|invoice|item|sku|product|store|colou?r|price|account|\bref\b|#|\$""", RegexOption.IGNORE_CASE)
    /** A bare six-digit number is a code only right after a code word, in a sign-in or verification mail. */
    private val introduced = Regex("""(?:code|enter|use|is|passcode|:)\s*$""", RegexOption.IGNORE_CASE)
    private val bare = Regex("""(?<![\d#/=&.,$%-])(\d{6})(?![\d%/-]|[.,]\d)""")

    private fun isYear(g: String) = g.length == 4 && g.toInt() in 1900..2099

    /** The code in [text], and whether the text labels it as a code ("security code 123456"). A bare six-digit number is not typed. */
    fun find(text: String): Pair<String, Boolean>? {
        val t = text.take(6000).replace(tags, " ")
        for (m in strong.findAll(t)) {
            val g = m.groupValues[1]
            if (!isYear(g)) return g.filter(Char::isDigit) to true
        }
        if (verifyContext.containsMatchIn(t)) {
            for (m in plain.findAll(t)) {
                val g = m.groupValues[1]
                if (isYear(g) || notCode.containsMatchIn(t.substring(maxOf(0, m.range.first - 25), m.range.first))) continue
                return g.filter(Char::isDigit) to true
            }
        }
        for (m in bare.findAll(t)) {
            val g = m.groupValues[1]
            if (!introduced.containsMatchIn(t.substring(maxOf(0, m.range.first - 20), m.range.first))) continue
            if (!verifyContext.containsMatchIn(t.substring(maxOf(0, m.range.first - 60), minOf(t.length, m.range.last + 61)))) continue
            if (notCode.containsMatchIn(t.substring(maxOf(0, m.range.first - 25), m.range.first))) continue
            return g to false
        }
        return null
    }

    fun autoFill(c: Context): Boolean = c.getSharedPreferences("prefs", Context.MODE_PRIVATE).getBoolean("autoCode", true)

    private val siteMention = Regex("""(?<![\w@/.-])((?:[a-z0-9-]+\.)+(?:com|net|org|io|co|us|app|dev|ai|edu|gov|info|bank|shop|store))(?![\w@-])""", RegexOption.IGNORE_CASE)

    /** The website a code is for: a domain named in the mail ("security code for example.com"), else the sender's domain. */
    fun siteFor(text: String, fromFull: String): String? {
        val t = text.take(6000).replace(tags, " ")
        siteMention.find(t)?.let { return it.groupValues[1].lowercase() }
        return fromFull.substringAfter('@', "").trim().trim('>', ' ', '"').lowercase().takeIf { it.contains('.') }
    }

    /** Whether a page on [tabHost] is the site a code is for (a subdomain counts). */
    fun siteMatches(tabHost: String, site: String): Boolean {
        val h = tabHost.lowercase().removePrefix("www.")
        return h == site || site.endsWith(".$h") || h.endsWith(".$site")
    }

    /** Codes in the new messages [uids] of account [acc]. Read without marking them as read. */
    fun forNew(acc: String, uids: List<String>): Map<String, Pair<String, Boolean>> {
        val out = HashMap<String, Pair<String, Boolean>>()
        for (uid in uids) {
            val text = runCatching { Mail.peekText(acc, "INBOX", uid) }.getOrNull() ?: continue
            find(text)?.let { out[uid] = it }
        }
        return out
    }

    /** Script that types [code] into the code field of the page: a row of single boxes, or one field. Evaluates to true if it did. */
    fun typeScript(code: String): String {
        val c = org.json.JSONObject.quote(code)
        return """(function(c){
var skip=/promo|coupon|discount|zip|postal|post.?code|country|search/i;
function ok(e){return e.offsetParent!==null&&!e.disabled&&!e.readOnly&&!e.value&&['password','hidden','checkbox','radio','submit','button'].indexOf(e.type)<0}
function put(e,v){var s=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set;s.call(e,v);e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}))}
var all=[].slice.call(document.querySelectorAll('input')).filter(ok);
var boxes=all.filter(function(e){return e.maxLength===1});
if(c.length>=4&&boxes.length>=c.length){boxes.slice(0,c.length).forEach(function(e,i){put(e,c[i])});boxes[0].focus();return true}
var one=all.filter(function(e){var w=[e.name,e.id,e.placeholder,e.getAttribute('aria-label'),e.autocomplete].join(' ');return !skip.test(w)&&(e.autocomplete==='one-time-code'||/otp|one.?time|verif|passcode|security.?code|two.?factor|2fa|mfa|code/i.test(w))&&(e.maxLength<0||e.maxLength>=c.length)})[0];
if(!one)return false;one.focus();put(one,c);return true;
})(""" + c + ")"
    }
}

/** Opened by the Copy code button of a new-mail notification: copies the code and closes at once. */
class CodeCopyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringExtra("code")?.let { code ->
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("code", code))
            Toast.makeText(this, "Code $code copied", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
