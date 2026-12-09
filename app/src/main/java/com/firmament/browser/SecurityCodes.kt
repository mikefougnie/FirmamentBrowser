package com.firmament.browser

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast

/** One-time codes in mail: found in a message, shown on its notification, and typed into a page's code field. */
object SecurityCodes {
    private val keyword = Regex("""\b(?:code|passcode|pin|otp|verification|one[- ]time)\b\D{0,60}?\b(\d{3}[- ]?\d{3}|\d{4,8})\b""", RegexOption.IGNORE_CASE)
    private val bare = Regex("""(?:^|[^\d.,$%])(\d{6})(?![\d.,%])""")

    /** The code in [text], and whether the text says what it is ("code 123456"). A bare six-digit number is not typed. */
    fun find(text: String): Pair<String, Boolean>? {
        val t = text.take(6000)
        keyword.find(t)?.let { return it.groupValues[1].filter(Char::isDigit) to true }
        return bare.find(t)?.let { it.groupValues[1] to false }
    }

    fun autoFill(c: Context): Boolean = c.getSharedPreferences("prefs", Context.MODE_PRIVATE).getBoolean("autoCode", true)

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
