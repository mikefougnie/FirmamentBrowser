package com.firmament.browser

/**
 * The toolbar's saved layout as plain logic (no Android types), so it can be unit tested.
 * Stored values are comma-separated ids; unknown ids are dropped.
 */
object ToolbarPrefs {
    /**
     * The nav bar's ids in order, with the address bar ([addr]) placed among them.
     * Ids on the extra bar ([extra]) are left out whether or not that bar is showing.
     */
    fun navLayout(raw: String?, default: String, addr: String, known: Set<String>, extra: Set<String>): List<String> {
        val items = (raw ?: default).split(',').filter { (it in known && it !in extra) || it == addr }.distinct()
        return if (addr in items) items else listOf(addr) + items
    }

    /** The extra bar's ids, in order. A null [raw] means nothing was saved yet, so [default] applies. */
    fun extraLayout(raw: String?, default: String, known: Set<String>): List<String> =
        (raw ?: default).split(',').filter { it in known }.distinct()
}
