package com.firmament.browser

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.min
import kotlin.math.roundToInt

/** Font Awesome Free (Solid) glyphs used across the app. */
object Fa {
    const val CHECK = ""; const val BACK = ""; const val MORE = ""
    private var tf: Typeface? = null
    fun font(a: Activity): Typeface = tf ?: Typeface.createFromAsset(a.assets, "fonts/fa-solid-900.ttf").also { tf = it }
    /** Gives every label that shows an icon in [root] the icon face (views rebuilt on rotation can come back without it). */
    fun fixIcons(a: Activity, root: View) {
        val face = font(a)
        fun walk(v: View) {
            if (v is TextView && v.text.any { it.code in 0xE000..0xF8FF } && v.typeface !== face) v.typeface = face
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
    }
}

/** One option inside an option list. */
class MenuChoice(val label: String, val selected: Boolean = false, val icon: String? = null,
                 /** Set to open a further level (e.g. a bookmarks folder) instead of running [action]. */
                 val children: (() -> List<MenuChoice>)? = null,
                 /** Colour for the icon (e.g. a colour swatch); null = the accent colour. */
                 val iconColor: Int? = null,
                 /** A picture shown instead of [icon], e.g. the real app icon (drawn larger). */
                 val image: android.graphics.drawable.Drawable? = null, val action: () -> Unit = {})

/**
 * A menu item. Exactly one kind: [action] (tap), [toggle] (checkmark when on; tap runs action),
 * or [choices] (opens the next level). [value] shows the current setting on the right.
 */
class MenuEntry(
    val label: String,
    val value: (() -> String?)? = null,
    val toggle: (() -> Boolean)? = null,
    val choices: (() -> List<MenuChoice>)? = null,
    val hint: String? = null,
    val icon: String? = null,
    /** − and + buttons on the right, around [value]; the menu stays open while you step. */
    val stepper: Pair<() -> Unit, () -> Unit>? = null,
    /** Items with the same group sit together under a small heading. */
    val group: String? = null,
    val action: (() -> Unit)? = null,
) {
    fun inGroup(g: String?) = MenuEntry(label, value, toggle, choices, hint, icon, stepper, g, action)
}

/** [icon] is a Font Awesome (Free, Solid) character, e.g. "" = globe. */
class MenuCategory(val icon: String, val title: String, val entries: List<MenuEntry>,
                   /** A group of categories (e.g. "Developer"); opens a level listing them. */
                   val children: List<MenuCategory>? = null,
                   /** Categories with the same group sit together under a small heading. */
                   val group: String? = null,
                   /** Set for a top-level item that does something directly instead of opening a level. */
                   val action: (() -> Unit)? = null,
                   /** A number shown after the title, e.g. unread email: "Email (4)". */
                   val count: (() -> Int)? = null) {
    fun inGroup(g: String?) = MenuCategory(icon, title, entries, children, g, action, count)
    fun withEntries(e: List<MenuEntry>) = MenuCategory(icon, title, e, children, group, action, count)
    val shownTitle get() = count?.invoke()?.takeIf { it > 0 }?.let { "$title ($it)" } ?: title
    fun withChildren(c: List<MenuCategory>) = MenuCategory(icon, title, entries, c, group)
}

/**
 * The ⋮ drop-down. Looks like a normal Android menu, but every level nests: categories →
 * items → options, each opening in place with a "‹ back" row at the top.
 */
object DropdownMenu {
    private class Row(val icon: String?, val label: String, val value: String? = null, val trailing: String? = null,
                      val checked: Boolean = false, val enabled: Boolean = true,
                      val step: Pair<() -> Unit, () -> Unit>? = null, val iconColor: Int? = null,
                      /** A small group heading (Breeze menu section), not tappable. */
                      val section: Boolean = false, val image: android.graphics.drawable.Drawable? = null, val onTap: () -> Unit)
    private class Level(val title: String?, val icon: String?, val rows: () -> List<Row>)

    /** A round button in the row at the top of the menu (back, home, forward…). */
    class Quick(val glyph: String, val label: String, val enabled: Boolean, val highlight: Boolean = false, val action: () -> Unit)

    fun show(a: Activity, anchor: View, cats: List<MenuCategory>, quick: List<Quick> = emptyList()) {
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).roundToInt()
        val pal = Breeze.pal(a)
        val stack = ArrayDeque<Level>()
        // Inset by the border's width so highlighted rows run edge to edge inside it, never over it.
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(1), dp(4), dp(1), dp(4)) }
        val scroll = ScrollView(a).apply { addView(list); isVerticalScrollBarEnabled = false }
        // The top of the main level (quick buttons, then feature search) stays put while the list scrolls.
        val top = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(1), dp(4), dp(1), 0) }
        val outer = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(ScrollCue.wrap(a, scroll, pal.muted), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        val width = min((a.resources.displayMetrics.widthPixels * 0.86).toInt(), dp(330))
        val popup = PopupWindow(outer, width, WRAP_CONTENT, true).apply {
            inputMethodMode = PopupWindow.INPUT_METHOD_NEEDED
            setBackgroundDrawable(GradientDrawable().apply { setColor(pal.window); setStroke(dp(1), pal.border); cornerRadius = dp(4).toFloat() })
            elevation = dp(10).toFloat(); isOutsideTouchable = true
        }

        // On a small screen the menu is only as tall as the room below its anchor allows; the list scrolls within it.
        fun fit() {
            val loc = IntArray(2); anchor.getLocationOnScreen(loc)
            val room = a.resources.displayMetrics.heightPixels - (loc[1] + anchor.height) - dp(16)
            outer.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            val h = min(outer.measuredHeight, maxOf(room, dp(160)))
            if (popup.isShowing) popup.update(width, h) else popup.height = h
        }

        lateinit var render: () -> Unit

        // A group heading: its title, then a dotted rule in the border colour across to near the edge.
        fun sectionView(r: Row) = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(22), dp(3)); isClickable = false
            addView(TextView(a).apply { text = r.label; textSize = 11.5f; setTextColor(pal.muted); typeface = Typeface.DEFAULT_BOLD })
            addView(View(a).apply {
                setLayerType(View.LAYER_TYPE_SOFTWARE, null)          // dashes need software drawing
                background = GradientDrawable().apply {
                    shape = GradientDrawable.LINE
                    setStroke(dp(1), pal.border, dp(3).toFloat(), dp(3).toFloat())
                }
            }, LinearLayout.LayoutParams(0, dp(3), 1f).apply { marginStart = dp(10) })
        }
        fun rowView(r: Row, header: Boolean = false) = if (r.section) sectionView(r) else LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(46); setPadding(dp(14), 0, dp(12), 0)
            if (header) setBackgroundColor(pal.alt)
            else if (r.checked) background = ColorDrawable(pal.selected and 0x55ffffff)
            if (r.image != null) {
                minimumHeight = dp(60)
                addView(android.widget.ImageView(a).apply { setImageDrawable(r.image); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER },
                    LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(4) })
            } else addView(TextView(a).apply {
                text = r.icon ?: ""; typeface = Fa.font(a); textSize = 15f; gravity = Gravity.CENTER
                setTextColor(r.iconColor ?: if (header || r.icon != null) pal.accent else pal.muted)
            }, LinearLayout.LayoutParams(dp(28), WRAP_CONTENT))
            addView(TextView(a).apply {
                text = r.label; textSize = 15f; setTextColor(if (r.enabled) pal.text else pal.muted)
                if (header) typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(8), 0, dp(6), 0); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (r.step != null) {
                // [−]  value  [+]
                fun stepBtn(glyph: String, desc: String, act: () -> Unit) = TextView(a).apply {
                    text = glyph; typeface = Fa.font(a); textSize = 13f; gravity = Gravity.CENTER; setTextColor(pal.accent)
                    contentDescription = desc
                    background = GradientDrawable().apply { setColor(pal.alt); setStroke(dp(1), pal.border); cornerRadius = dp(16).toFloat() }
                    setOnClickListener { act(); render() }
                }
                addView(stepBtn("\uf068", "Smaller") { r.step.first() }, LinearLayout.LayoutParams(dp(34), dp(32)))
                addView(TextView(a).apply {
                    text = r.value ?: ""; textSize = 13f; setTextColor(pal.text); gravity = Gravity.CENTER; setSingleLine()
                }, LinearLayout.LayoutParams(dp(52), WRAP_CONTENT))
                addView(stepBtn("\uf067", "Larger") { r.step.second() }, LinearLayout.LayoutParams(dp(34), dp(32)))
            } else r.value?.takeIf { it.isNotBlank() }?.let { v -> addView(TextView(a).apply {
                text = v; textSize = 12f; setTextColor(pal.muted); maxWidth = dp(120); setSingleLine(); ellipsize = TextUtils.TruncateAt.END
                typeface = Typeface.create("sans-serif-condensed-light", Typeface.NORMAL)
            }) }
            r.trailing?.let { t -> addView(TextView(a).apply {
                text = t; typeface = Fa.font(a); textSize = 12f; setPadding(dp(10), 0, 0, 0)
                setTextColor(if (t == Fa.CHECK) pal.accent else pal.muted)
            }) }
            isEnabled = r.enabled
            setOnClickListener { r.onTap() }
            // ripple-ish feedback
            foreground = android.util.TypedValue().let { tv ->
                a.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true); a.getDrawable(tv.resourceId)
            }
        }

        fun open(level: Level) { stack.addLast(level); render() }

        fun choiceRows(path: String, list: List<MenuChoice>): List<Row> = list.map { ch ->
            if (ch.children != null) Row(ch.icon, ch.label, trailing = Fa.MORE) {
                open(Level("$path › ${ch.label}".let { if (it.length > 42) "… › ${ch.label}" else it }, ch.icon) { choiceRows("$path › ${ch.label}", ch.children!!()) })
            } else Row(ch.icon, ch.label, trailing = if (ch.selected) Fa.CHECK else null, checked = ch.selected, iconColor = ch.iconColor, image = ch.image) { popup.dismiss(); ch.action() }
        }

        /** Insert a heading wherever the group changes. */
        fun <T> grouped(items: List<T>, groupOf: (T) -> String?, row: (T) -> Row): List<Row> {
            val out = ArrayList<Row>(); var last: String? = null
            items.forEach { x -> val g = groupOf(x); if (g != null && g != last) out += Row(null, g, section = true) {}; last = g; out += row(x) }
            return out
        }
        fun entryRow(c: MenuCategory, e: MenuEntry, note: String? = null): Row {
            val on = e.toggle?.invoke() == true
            return Row(e.icon, e.label, note ?: e.value?.invoke() ?: e.hint,
                trailing = when { e.choices != null -> Fa.MORE; e.toggle != null && on -> Fa.CHECK; else -> null }, checked = on,
                step = if (note == null) e.stepper else null) {
                when {
                    e.stepper != null && note == null -> { e.action?.invoke(); render() }     // tapping the label: reset
                    e.choices != null -> open(Level("${c.title} › ${e.label}", e.icon ?: c.icon) { choiceRows("${c.title} › ${e.label}", e.choices!!()) })
                    e.toggle != null -> { e.action?.invoke(); render() }
                    e.stepper != null -> open(Level(c.title, c.icon) { grouped(c.entries, { it.group }) { x -> entryRow(c, x) } })
                    else -> { popup.dismiss(); e.action?.invoke() }
                }
            }
        }
        fun entryRows(c: MenuCategory): List<Row> = grouped(c.entries, { it.group }) { e -> entryRow(c, e) }

        fun quickRow() = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(10))
            quick.forEach { q ->
                addView(android.widget.FrameLayout(a).apply { addView(TextView(a).apply {
                    text = q.glyph; typeface = Fa.font(a); textSize = 18f; gravity = Gravity.CENTER
                    setTextColor(if (q.highlight) pal.accentText else pal.text); contentDescription = q.label
                    background = GradientDrawable().apply { cornerRadius = dp(13).toFloat(); setColor(if (q.highlight) pal.accent else pal.alt); setStroke(dp(1), pal.border) }   // app-icon shape
                    alpha = if (q.enabled) 1f else 0.35f; isEnabled = q.enabled
                    setOnClickListener { popup.dismiss(); q.action() }
                    setOnLongClickListener { android.widget.Toast.makeText(a, q.label, android.widget.Toast.LENGTH_SHORT).show(); true }
                }, android.widget.FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER)) }, LinearLayout.LayoutParams(0, dp(52), 1f))
            }
        }

        // ---- Feature search (main level, under the quick buttons) ----
        var query = ""
        fun catRow(c: MenuCategory, parent: String?): Row {
            val path = if (parent == null) c.title else "$parent › ${c.title}"
            c.action?.let { act -> return Row(c.icon, c.shownTitle) { popup.dismiss(); act() } }
            return Row(c.icon, c.title, trailing = Fa.MORE) {
                val kids = c.children
                if (kids != null) open(Level(path, c.icon) { grouped(kids, { it.group }) { catRow(it, path) } })
                else open(Level(path, c.icon) { entryRows(c) })
            }
        }
        fun searchRows(): List<Row> {
            val hits = ArrayList<Pair<Int, Row>>()
            fun visit(c: MenuCategory, parent: String?) {
                val path = if (parent == null) c.title else "$parent › ${c.title}"
                FeatureSearch.score(query, c.title, "", path)?.let { hits += (it + 5) to catRow(c, parent).let { r -> Row(r.icon, r.label, parent ?: "Menu", r.trailing, onTap = r.onTap) } }
                c.children?.forEach { visit(it, path) }
                c.entries.forEach { e ->
                    FeatureSearch.score(query, e.label, (e.hint ?: "") + " " + (e.group ?: ""), path)?.let { hits += it to entryRow(c, e, note = c.title) }
                }
            }
            cats.forEach { visit(it, null) }
            return hits.sortedByDescending { it.first }.map { it.second }.distinctBy { it.label + "|" + it.value }.take(30)
        }
        val search = android.widget.EditText(a).apply {
            hint = "Search features"; textSize = 15f; setSingleLine(); setTextColor(pal.text); setHintTextColor(pal.muted)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            background = GradientDrawable().apply { setColor(pal.alt); setStroke(dp(1), pal.border); cornerRadius = dp(8).toFloat() }
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setCompoundDrawablesRelative(null, null, null, null)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(t: CharSequence?, st: Int, c: Int, af: Int) {}
                override fun onTextChanged(t: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(t: android.text.Editable?) { query = t?.toString()?.trim() ?: ""; render() }
            })
            setOnEditorActionListener { _, _, _ -> if (query.isNotEmpty()) searchRows().firstOrNull()?.onTap?.invoke(); true }
        }
        val searchIcon = TextView(a).apply { text = "\uf002"; typeface = Fa.font(a); textSize = 13f; setTextColor(pal.muted); gravity = Gravity.CENTER }
        if (quick.isNotEmpty()) top.addView(quickRow())
        top.addView(android.widget.FrameLayout(a).apply {
            setPadding(dp(10), dp(2), dp(10), dp(8))
            addView(search, android.widget.FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(searchIcon, android.widget.FrameLayout.LayoutParams(dp(30), dp(40), Gravity.END or Gravity.CENTER_VERTICAL))
        })
        top.addView(View(a).apply { setBackgroundColor(pal.border) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)))

        render = {
            list.removeAllViews()
            val lvl = stack.last()
            top.visibility = if (lvl.title == null) View.VISIBLE else View.GONE
            if (lvl.title == null && query.isNotEmpty()) {
                val rows = searchRows()
                if (rows.isEmpty()) list.addView(TextView(a).apply { text = "No features match \u201c$query\u201d"; setTextColor(pal.muted); setPadding(dp(18), dp(12), dp(18), dp(12)) })
                else { list.addView(sectionView(Row(null, "Results", section = true) {})); rows.forEach { list.addView(rowView(it)) } }
                scroll.scrollTo(0, 0)
            } else {
            if (lvl.title != null) list.addView(rowView(Row(Fa.BACK, lvl.title) { stack.removeLast(); render() }, header = true))
            val rows = lvl.rows()
            if (rows.isEmpty()) list.addView(TextView(a).apply { text = "Nothing here right now"; setTextColor(pal.muted); setPadding(dp(18), dp(12), dp(18), dp(12)) })
            rows.forEach { list.addView(rowView(it)) }
            scroll.scrollTo(0, 0)
            }
            fit()
        }

        stack.addLast(Level(null, null) { grouped(cats, { it.group }) { catRow(it, null) } })
        render()
        popup.showAsDropDown(anchor, 0, 0, Gravity.END)
    }
}

/**
 * A Breeze drop-down list hung under a view (a tab group's tabs, a tab's long-press menu…):
 * headings with a dotted rule, rows with an icon, a label, an optional note and close button.
 */
object ListPopup {
    class Item(val label: String, val glyph: String? = null, val icon: android.graphics.Bitmap? = null, val sub: String? = null,
               val selected: Boolean = false, val glyphColor: Int? = null, val danger: Boolean = false,
               val onClose: (() -> Unit)? = null, val header: Boolean = false, val onTap: () -> Unit = {})
    fun header(t: String) = Item(t, header = true)

    fun show(a: Activity, anchor: View, items: List<Item>): PopupWindow {
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).roundToInt()
        val pal = Breeze.pal(a)
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(1), dp(4), dp(1), dp(4)) }
        val scroll = ScrollView(a).apply { addView(list); isVerticalScrollBarEnabled = false }
        val width = min((a.resources.displayMetrics.widthPixels * 0.86).toInt(), dp(320))
        val box = ScrollCue.wrap(a, scroll, pal.muted)
        val popup = PopupWindow(box, width, WRAP_CONTENT, true).apply {
            setBackgroundDrawable(GradientDrawable().apply { setColor(pal.window); setStroke(dp(1), pal.border); cornerRadius = dp(4).toFloat() })
            elevation = dp(10).toFloat(); isOutsideTouchable = true
        }
        val fa = Fa.font(a)
        items.forEach { it ->
            if (it.header) {
                list.addView(LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(10), dp(22), dp(3))
                    addView(TextView(a).apply { text = it.label; textSize = 11.5f; setTextColor(pal.muted); typeface = Typeface.DEFAULT_BOLD; maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
                        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                    addView(View(a).apply {
                        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                        background = GradientDrawable().apply { shape = GradientDrawable.LINE; setStroke(dp(1), pal.border, dp(3).toFloat(), dp(3).toFloat()) }
                    }, LinearLayout.LayoutParams(0, dp(3), 1f).apply { marginStart = dp(10) })
                })
                return@forEach
            }
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(44); setPadding(dp(14), 0, if (it.onClose != null) 0 else dp(12), 0)
                if (it.selected) background = ColorDrawable(pal.selected and 0x55ffffff)
                foreground = android.util.TypedValue().let { tv -> a.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true); a.getDrawable(tv.resourceId) }
                setOnClickListener { _ -> popup.dismiss(); it.onTap() }
            }
            if (it.icon != null) row.addView(android.widget.ImageView(a).apply { setImageBitmap(it.icon); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER },
                LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(10); marginStart = dp(5) })
            else row.addView(TextView(a).apply {
                text = it.glyph ?: ""; typeface = fa; textSize = 14f; gravity = Gravity.CENTER
                setTextColor(it.glyphColor ?: if (it.danger) 0xFFE5534B.toInt() else pal.accent)
            }, LinearLayout.LayoutParams(dp(28), WRAP_CONTENT).apply { marginEnd = dp(4) })
            row.addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(a).apply { text = it.label; textSize = 14.5f; setTextColor(if (it.danger) 0xFFE5534B.toInt() else pal.text); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                it.sub?.let { s -> addView(TextView(a).apply { text = s; textSize = 11.5f; setTextColor(pal.muted); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }) }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            it.onClose?.let { close -> row.addView(TextView(a).apply {
                text = "✕"; textSize = 13f; setTextColor(pal.muted); gravity = Gravity.CENTER; contentDescription = "Close"
                setOnClickListener { _ -> popup.dismiss(); close() }
            }, LinearLayout.LayoutParams(dp(44), dp(44))) }
            list.addView(row)
        }
        // Capped to the room below the anchor, so on a small screen the list scrolls.
        run {
            val loc = IntArray(2); anchor.getLocationOnScreen(loc)
            val room = a.resources.displayMetrics.heightPixels - (loc[1] + anchor.height) - dp(16)
            box.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            popup.height = min(box.measuredHeight, maxOf(room, dp(160)))
        }
        popup.showAsDropDown(anchor, 0, 0, Gravity.START)
        return popup
    }
}

/** Forgiving matching for the menu's feature search: words in any order, prefixes, small typos, initials, synonyms. */
object FeatureSearch {
    private val SYNONYMS = mapOf(
        "ai" to "claude chatgpt gemini grok assistant connector", "gpt" to "chatgpt", "openai" to "chatgpt", "xai" to "grok", "anthropic" to "claude", "google" to "gemini",
        "persona" to "personas new tab as", "profile" to "personas", "container" to "personas", "identity" to "personas", "account" to "personas email",
        "work" to "personas", "personal" to "personas", "session" to "login session personas",
        "share" to "send receive files", "transfer" to "send receive files", "localsend" to "send receive files", "airdrop" to "send receive files",
        "upload" to "send receive files deploy", "sync" to "send receive files",
        "backup" to "export my settings import settings", "export" to "export my settings", "import" to "import settings", "restore" to "import settings",
        "pixel" to "pixel editor", "sprite" to "pixel editor", "draw" to "pixel editor", "paint" to "pixel editor", "png" to "pixel editor", "icon" to "pixel editor app icon", "favicon" to "pixel editor design tools",
        "mail" to "email mail server smtp", "smtp" to "mail server smtp", "imap" to "email", "gmail" to "email", "inbox" to "email",
        "sendmail" to "mail server smtp", "messaging" to "email", "messages" to "email",
        "php" to "legacy php local server sites", "mysql" to "local server sites database", "database" to "local server sql", "server" to "local server",
        "xampp" to "local server", "wordpress" to "app installer", "drupal" to "app installer", "cms" to "app installer",
        "adblock" to "block ads trackers", "ads" to "block ads", "privacy" to "private tab block trackers", "incognito" to "private tab",
        "dark" to "theme force dark", "night" to "theme dark", "colour" to "color", "color" to "colour theme", "zoom" to "text size",
        "font" to "text size fonts", "fullscreen" to "full screen", "f11" to "full screen", "desktop" to "desktop site", "pip" to "pop out video",
        "picture" to "pop out video", "music" to "pop out video", "video" to "pop out video", "keyboard" to "developer gaming keyboard",
        "wasd" to "gaming keyboard", "ctrl" to "developer keyboard", "addons" to "extensions", "plugins" to "extensions", "extension" to "extensions",
        "passwords" to "password", "login" to "password session", "qr" to "barcode scanner", "barcode" to "scanner", "capture" to "screenshot traffic",
        "ping" to "network", "dns" to "network", "wifi" to "identify network", "internet" to "speed test", "speed" to "speed test",
        "rss" to "feeds", "atom" to "feeds", "read" to "reader view reading list", "later" to "reading list", "git" to "git github", "github" to "git",
        "codepen" to "codepen", "translate" to "translate page", "print" to "print save page", "pdf" to "print save page", "notes" to "notes",
        "bookmark" to "bookmarks", "favorites" to "bookmarks", "favourites" to "bookmarks", "history" to "history", "download" to "downloads",
        "help" to "help guide", "about" to "about", "donate" to "buy me a coffee", "split" to "split screen", "tabs" to "tab overview",
        "ua" to "browser identity", "useragent" to "browser identity", "engine" to "rendering engine gecko blink", "firefox" to "gecko extensions", "chrome" to "blink extensions",
        "api" to "http client", "rest" to "http client", "postman" to "http client", "json" to "data", "base64" to "encode decode", "hash" to "crypto",
        "seo" to "design tools", "image" to "design tools", "svg" to "design tools", "icons" to "design tools", "inspect" to "developer", "devtools" to "developer",
    )
    private fun norm(s: String) = s.lowercase().replace('&', ' ').replace(Regex("[^a-z0-9+ ]"), " ").replace(Regex("\\s+"), " ").trim()
    private fun words(s: String) = norm(s).split(' ').filter { it.isNotEmpty() }

    private fun lev(a: String, b: String, max: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > max) return max + 1
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1); cur[0] = i; var best = cur[0]
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                best = minOf(best, cur[j])
            }
            if (best > max) return max + 1
            prev = cur
        }
        return prev[b.length]
    }

    /** How well one query word matches one candidate word (0 = not at all). */
    private fun wordScore(q: String, w: String): Int = when {
        w == q -> 10
        w.startsWith(q) -> 8
        q.length >= 3 && w.contains(q) -> 5
        q.length >= 4 && lev(q, w.take(q.length + 1), if (q.length >= 7) 2 else 1) <= (if (q.length >= 7) 2 else 1) -> 4
        q.length >= 4 && lev(q, w, if (q.length >= 7) 2 else 1) <= (if (q.length >= 7) 2 else 1) -> 4
        else -> 0
    }

    private fun subsequence(q: String, t: String): Boolean { var i = 0; for (ch in t) if (i < q.length && ch == q[i]) i++; return i == q.length }

    /** A score for [label] (plus [extra] text and its [path]) against [query], or null when it doesn't match. */
    fun score(query: String, label: String, extra: String, path: String): Int? {
        val q = norm(query); if (q.isEmpty()) return null
        val l = norm(label)
        val lw = words(label); val ew = words(extra) + words(path)
        var total = 0
        if (l == q) total += 100 else if (l.startsWith(q)) total += 60 else if (q.length >= 2 && l.contains(q)) total += 40
        // Initials: "lp" → Legacy PHP, "fsb" → Full Stack Sandbox.
        if (q.length in 2..5 && !q.contains(' ') && lw.size >= 2 && lw.joinToString("") { it.take(1) }.startsWith(q)) total += 35
        var all = true
        for (qw in words(query)) {
            var best = lw.maxOfOrNull { wordScore(qw, it) * 3 } ?: 0
            best = maxOf(best, ew.maxOfOrNull { wordScore(qw, it) } ?: 0)
            SYNONYMS[qw]?.let { syn -> val sw = words(syn); if (best == 0) best = if (sw.any { s -> lw.any { it.startsWith(s) } }) 12 else if (sw.any { s -> ew.any { it == s } }) 3 else 0 }
            if (best == 0) all = false
            total += best
        }
        if (!all) {
            // Last resort: letters in order ("lgcyphp").
            if (q.length >= 4 && subsequence(q.replace(" ", ""), l.replace(" ", ""))) return 8
            return null
        }
        return total - l.length / 8
    }
}
