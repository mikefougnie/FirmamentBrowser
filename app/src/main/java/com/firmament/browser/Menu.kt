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
}

/** One option inside an option list. */
class MenuChoice(val label: String, val selected: Boolean = false, val icon: String? = null,
                 /** Set to open a further level (e.g. a bookmarks folder) instead of running [action]. */
                 val children: (() -> List<MenuChoice>)? = null,
                 /** Colour for the icon (e.g. a colour swatch); null = the accent colour. */
                 val iconColor: Int? = null, val action: () -> Unit = {})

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
                   val group: String? = null) {
    fun inGroup(g: String?) = MenuCategory(icon, title, entries, children, g)
    fun withEntries(e: List<MenuEntry>) = MenuCategory(icon, title, e, children, group)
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
                      val section: Boolean = false, val onTap: () -> Unit)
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
        val width = min((a.resources.displayMetrics.widthPixels * 0.86).toInt(), dp(330))
        val popup = PopupWindow(scroll, width, WRAP_CONTENT, true).apply {
            setBackgroundDrawable(GradientDrawable().apply { setColor(pal.view); setStroke(dp(1), pal.border); cornerRadius = dp(4).toFloat() })
            elevation = dp(10).toFloat(); isOutsideTouchable = true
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
            addView(TextView(a).apply {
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
            } else Row(ch.icon, ch.label, trailing = if (ch.selected) Fa.CHECK else null, checked = ch.selected, iconColor = ch.iconColor) { popup.dismiss(); ch.action() }
        }

        /** Insert a heading wherever the group changes. */
        fun <T> grouped(items: List<T>, groupOf: (T) -> String?, row: (T) -> Row): List<Row> {
            val out = ArrayList<Row>(); var last: String? = null
            items.forEach { x -> val g = groupOf(x); if (g != null && g != last) out += Row(null, g, section = true) {}; last = g; out += row(x) }
            return out
        }
        fun entryRows(c: MenuCategory): List<Row> = grouped(c.entries, { it.group }) { e ->
            val on = e.toggle?.invoke() == true
            Row(e.icon, e.label, e.value?.invoke() ?: e.hint,
                trailing = when { e.choices != null -> Fa.MORE; e.toggle != null && on -> Fa.CHECK; else -> null }, checked = on, step = e.stepper) {
                when {
                    e.stepper != null -> { e.action?.invoke(); render() }     // tapping the label: reset
                    e.choices != null -> open(Level("${c.title} › ${e.label}", e.icon ?: c.icon) { choiceRows("${c.title} › ${e.label}", e.choices!!()) })
                    e.toggle != null -> { e.action?.invoke(); render() }
                    else -> { popup.dismiss(); e.action?.invoke() }
                }
            }
        }

        fun quickRow() = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(10))
            quick.forEach { q ->
                addView(android.widget.FrameLayout(a).apply { addView(TextView(a).apply {
                    text = q.glyph; typeface = Fa.font(a); textSize = 18f; gravity = Gravity.CENTER
                    setTextColor(if (q.highlight) pal.accentText else pal.text); contentDescription = q.label
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (q.highlight) pal.accent else pal.alt); setStroke(dp(1), pal.border) }
                    alpha = if (q.enabled) 1f else 0.35f; isEnabled = q.enabled
                    setOnClickListener { popup.dismiss(); q.action() }
                    setOnLongClickListener { android.widget.Toast.makeText(a, q.label, android.widget.Toast.LENGTH_SHORT).show(); true }
                }, android.widget.FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER)) }, LinearLayout.LayoutParams(0, dp(52), 1f))
            }
        }

        render = {
            list.removeAllViews()
            val lvl = stack.last()
            if (lvl.title == null && quick.isNotEmpty()) {
                list.addView(quickRow())
                list.addView(View(a).apply { setBackgroundColor(pal.border) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)).apply { bottomMargin = dp(4) })
            }
            if (lvl.title != null) list.addView(rowView(Row(Fa.BACK, lvl.title) { stack.removeLast(); render() }, header = true))
            val rows = lvl.rows()
            if (rows.isEmpty()) list.addView(TextView(a).apply { text = "Nothing here right now"; setTextColor(pal.muted); setPadding(dp(18), dp(12), dp(18), dp(12)) })
            rows.forEach { list.addView(rowView(it)) }
            scroll.scrollTo(0, 0)
        }

        fun catRow(c: MenuCategory, parent: String?): Row {
            val path = if (parent == null) c.title else "$parent › ${c.title}"
            return Row(c.icon, c.title, trailing = Fa.MORE) {
                val kids = c.children
                if (kids != null) open(Level(path, c.icon) { grouped(kids, { it.group }) { catRow(it, path) } })
                else open(Level(path, c.icon) { entryRows(c) })
            }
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
        val popup = PopupWindow(scroll, width, WRAP_CONTENT, true).apply {
            setBackgroundDrawable(GradientDrawable().apply { setColor(pal.view); setStroke(dp(1), pal.border); cornerRadius = dp(4).toFloat() })
            elevation = dp(10).toFloat(); isOutsideTouchable = true
        }
        val fa = Fa.font(a)
        items.forEach { it ->
            if (it.header) {
                list.addView(LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(10), dp(22), dp(3))
                    addView(TextView(a).apply { text = it.label; textSize = 11.5f; setTextColor(pal.muted); typeface = Typeface.DEFAULT_BOLD; maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
                        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { width = WRAP_CONTENT })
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
        popup.showAsDropDown(anchor, 0, 0, Gravity.START)
        return popup
    }
}
