package com.firmament.browser

/** Which engine actually renders the tab. */
enum class Engine { BLINK, GECKO }

/**
 * What the tab claims to be. Chrome/Edge/Brave/Vivaldi are all Blink underneath, so on
 * the Blink engine they differ only in user agent + client-hint brands. Firefox uses Gecko.
 * Versions come from the real engine, so the claim matches actual behaviour.
 */
enum class Personality(val label: String, val engine: Engine) {
    PHONE("Phone default", Engine.BLINK),
    CHROME("Chrome (Windows)", Engine.BLINK),
    EDGE("Edge (Windows)", Engine.BLINK),
    BRAVE("Brave (Windows)", Engine.BLINK),
    VIVALDI("Vivaldi (Windows)", Engine.BLINK),
    FIREFOX("Firefox (Windows)", Engine.GECKO),
    FIREFOX_PHONE("Firefox phone default", Engine.GECKO);

    val isDesktop get() = this != PHONE && this != FIREFOX_PHONE

    fun userAgent(chromeMajor: Int, firefoxMajor: Int): String? = when (this) {
        PHONE, FIREFOX_PHONE -> null
        CHROME, BRAVE, VIVALDI -> chromeUa(chromeMajor)          // Brave & Vivaldi send Chrome's UA
        EDGE -> chromeUa(chromeMajor) + " Edg/$chromeMajor.0.0.0"
        FIREFOX -> "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:$firefoxMajor.0) Gecko/20100101 Firefox/$firefoxMajor.0"
    }

    /** Brand list for Sec-CH-UA / navigator.userAgentData. */
    fun brands(chromeMajor: Int): List<Pair<String, Int>> = when (this) {
        EDGE -> listOf("Microsoft Edge" to chromeMajor, "Chromium" to chromeMajor, "Not_A Brand" to 24)
        BRAVE -> listOf("Brave" to chromeMajor, "Chromium" to chromeMajor, "Not_A Brand" to 24)
        // Vivaldi doesn't advertise its own brand; it looks like Chrome to sites.
        else -> listOf("Google Chrome" to chromeMajor, "Chromium" to chromeMajor, "Not_A Brand" to 24)
    }

    private fun chromeUa(v: Int) =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$v.0.0.0 Safari/537.36"
}
