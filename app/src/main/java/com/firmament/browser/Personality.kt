package com.firmament.browser

/** Which engine actually renders the tab. */
enum class Engine { BLINK, GECKO }

/**
 * What the tab claims to be. Chrome/Edge/Brave/Vivaldi are all Blink underneath, so on
 * the Blink engine they differ only in user agent + client-hint brands. Firefox uses Gecko.
 * Versions come from the real engine, so the claim matches actual behaviour.
 */
enum class Personality(val label: String, val engine: Engine) {
    PHONE("Firmament (phone)", Engine.BLINK),
    CHROME("Chrome (Windows)", Engine.BLINK),
    EDGE("Edge (Windows)", Engine.BLINK),
    BRAVE("Brave (Windows)", Engine.BLINK),
    VIVALDI("Vivaldi (Windows)", Engine.BLINK),
    SAFARI_MAC("Safari (Mac) · name only, renders as Blink", Engine.BLINK),
    SAFARI_IPHONE("Safari (iPhone) · name only, renders as Blink", Engine.BLINK),
    FIREFOX("Firefox (Windows)", Engine.GECKO),
    FIREFOX_PHONE("Firmament (phone, Gecko)", Engine.GECKO);

    val isDesktop get() = this != PHONE && this != FIREFOX_PHONE && this != SAFARI_IPHONE

    /**
     * User agent. The phone defaults say "Firmament/<version>" and drop WebView's "; wv" and
     * "Version/4.0" markers (some sites, e.g. sign-in pages, refuse anything marked as an
     * in-app WebView). The others copy the real browsers exactly, so sites can't tell.
     */
    fun userAgent(ctx: android.content.Context, chromeMajor: Int, firefoxMajor: Int): String = when (this) {
        PHONE -> android.webkit.WebSettings.getDefaultUserAgent(ctx)
            .replace("; wv)", ")").replace(" Version/4.0", "") + " Firmament/${appVersion(ctx)}"
        FIREFOX_PHONE -> "Mozilla/5.0 (Android ${android.os.Build.VERSION.RELEASE}; Mobile; rv:$firefoxMajor.0) " +
            "Gecko/$firefoxMajor.0 Firefox/$firefoxMajor.0 Firmament/${appVersion(ctx)}"
        CHROME, BRAVE, VIVALDI -> chromeUa(chromeMajor)          // Brave & Vivaldi send Chrome's UA
        EDGE -> chromeUa(chromeMajor) + " Edg/$chromeMajor.0.0.0"
        SAFARI_MAC -> "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
        SAFARI_IPHONE -> "Mozilla/5.0 (iPhone; CPU iPhone OS 18_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Mobile/15E148 Safari/604.1"
        FIREFOX -> "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:$firefoxMajor.0) Gecko/20100101 Firefox/$firefoxMajor.0"
    }

    /** Brand list for Sec-CH-UA / navigator.userAgentData. */
    fun brands(chromeMajor: Int): List<Pair<String, Int>> = when (this) {
        PHONE -> listOf("Firmament" to chromeMajor, "Chromium" to chromeMajor, "Not_A Brand" to 24)
        EDGE -> listOf("Microsoft Edge" to chromeMajor, "Chromium" to chromeMajor, "Not_A Brand" to 24)
        BRAVE -> listOf("Brave" to chromeMajor, "Chromium" to chromeMajor, "Not_A Brand" to 24)
        SAFARI_MAC, SAFARI_IPHONE -> listOf("Not_A Brand" to 99)   // Safari sends no client hints
        // Vivaldi doesn't advertise its own brand; it looks like Chrome to sites.
        else -> listOf("Google Chrome" to chromeMajor, "Chromium" to chromeMajor, "Not_A Brand" to 24)
    }

    /** Platform for client hints: (platform, version, mobile). */
    val platform: Triple<String, String, Boolean> get() = when (this) {
        PHONE -> Triple("Android", android.os.Build.VERSION.RELEASE, true)
        SAFARI_MAC -> Triple("macOS", "15.0.0", false)
        SAFARI_IPHONE -> Triple("iOS", "18.6.0", true)
        else -> Triple("Windows", "15.0.0", false)
    }

    private fun chromeUa(v: Int) =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$v.0.0.0 Safari/537.36"
}

fun appVersion(ctx: android.content.Context): String =
    runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "1"
