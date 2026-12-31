package app.funke

/** Ergebnis des HTML-Einlesens: reiner Text und Bereiche mit Formatierung. Ohne Android, einzeln testbar. */
data class Mark(val start: Int, val end: Int, val kind: Style, val value: String = "")
enum class Style { BOLD, ITALIC, UNDERLINE, STRIKE, CODE, QUOTE, HEADING, LINK, SPOILER, COLOR, BACKGROUND }
data class Formatted(val text: String, val marks: List<Mark>) {
    val hasSpoiler get() = marks.any { it.kind == Style.SPOILER }

    /** Für Vorschau, Suche und Kopieren: Spoiler dürfen dort nicht lesbar sein. */
    fun masked(): String {
        val out = StringBuilder()
        var at = 0
        for (m in marks.filter { it.kind == Style.SPOILER }.sortedBy { it.start }) {
            if (m.start < at) continue
            out.append(text, at, m.start).append("▮▮▮")
            at = m.end
        }
        return out.append(text.substring(at)).toString()
    }
}

// Possessive Wiederholungen, damit fremde Eingaben nicht den Stapel sprengen.
private val token = Regex("""<!--[\s\S]*?-->|<(/?)([a-zA-Z][a-zA-Z0-9-]*+)((?:[^<>"']++|"[^"]*+"|'[^']*+')*+)>""")
private val attribute = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*+)(?:\s*+=\s*+(?:"([^"]*+)"|'([^']*+)'|([^\s"'>]++)))?""")
private val entity = Regex("&(#[xX][0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-zA-Z]{2,6});")
private val colour = Regex("#[0-9a-fA-F]{6}")
private val safeLink = Regex("(?i)(https?://|mailto:).*")

private fun decode(s: String) = entity.replace(s) {
    val name = it.groupValues[1]
    if (name.startsWith("#")) {
        val code = if (name[1] == 'x' || name[1] == 'X') name.substring(2).toInt(16) else name.substring(1).toInt()
        if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else it.value
    } else when (name) {
        "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> "\u00a0"
        else -> it.value
    }
}

private class Open(val tag: String, val start: Int, val styles: List<Pair<Style, String>>)

/** Liest das in Matrix erlaubte HTML. Gibt null zurück, wenn lieber der reine Text gezeigt wird. */
fun parseHtml(html: String): Formatted? {
    if (html.isEmpty() || html.length > 60_000) return null
    val out = StringBuilder()
    val marks = mutableListOf<Mark>()
    val stack = mutableListOf<Open>()
    val lists = mutableListOf<Int>() // -1: Punkte, sonst die nächste Nummer
    var quotes = 0
    var pre = 0
    var skip = 0

    fun newline(count: Int = 1) {
        if (out.isEmpty()) return
        while (out.endsWith(" ")) out.setLength(out.length - 1)
        var have = 0
        while (have < out.length && out[out.length - 1 - have] == '\n') have++
        repeat(count - have) { out.append('\n') }
    }
    fun add(s: String) {
        if (s.isEmpty()) return
        if (quotes > 0 && (out.isEmpty() || out.last() == '\n')) repeat(quotes) { out.append("▎ ") }
        out.append(s)
    }
    fun text(raw: String) {
        if (skip > 0 || raw.isEmpty()) return
        if (pre > 0) {
            decode(raw).split('\n').forEachIndexed { i, line -> if (i > 0) out.append('\n'); add(line) }
        } else {
            var s = raw.replace(Regex("[ \t\r\n]+"), " ")
            if (out.isEmpty() || out.last() == '\n' || out.last() == ' ') s = s.removePrefix(" ")
            add(decode(s))
        }
    }
    fun close(open: Open) {
        for ((style, value) in open.styles) if (out.length > open.start) marks += Mark(open.start, out.length, style, value)
        when (open.tag) {
            "mx-reply", "script", "style" -> skip--
            "blockquote" -> { quotes--; newline() }
            "pre" -> { pre--; newline() }
            "ul", "ol" -> { lists.removeLastOrNull(); newline() }
            "p" -> newline(2)
            "div", "li", "h1", "h2", "h3", "h4", "h5", "h6", "tr", "table" -> newline()
        }
    }

    var end = 0
    for (hit in token.findAll(html)) {
        text(html.substring(end, hit.range.first))
        end = hit.range.last + 1
        val (slash, name, rest) = hit.destructured
        val tag = name.lowercase()
        if (tag.isEmpty()) continue // Kommentar
        if (slash.isNotEmpty()) {
            val i = stack.indexOfLast { it.tag == tag }
            if (i >= 0) while (stack.size > i) close(stack.removeAt(stack.lastIndex))
            continue
        }
        val attrs = attribute.findAll(rest).associate { m ->
            m.groupValues[1].lowercase() to decode(m.groupValues[2] + m.groupValues[3] + m.groupValues[4])
        }
        if (skip > 0 && tag !in setOf("mx-reply", "script", "style")) continue
        when (tag) {
            "br" -> { out.append('\n'); continue }
            "hr" -> { newline(); add("———"); newline(); continue }
            "img" -> { text(attrs["alt"] ?: attrs["title"] ?: ""); continue }
        }
        if (rest.trimEnd().endsWith("/") || stack.size >= 100) continue
        val styles = mutableListOf<Pair<Style, String>>()
        when (tag) {
            "mx-reply", "script", "style" -> skip++
            "b", "strong", "th" -> styles += Style.BOLD to ""
            "i", "em" -> styles += Style.ITALIC to ""
            "u", "ins" -> styles += Style.UNDERLINE to ""
            "s", "del", "strike" -> styles += Style.STRIKE to ""
            "code" -> styles += Style.CODE to ""
            "pre" -> { newline(); pre++ }
            "blockquote" -> { newline(); quotes++; styles += Style.QUOTE to "" }
            "h1", "h2", "h3", "h4", "h5", "h6" -> { newline(); styles += Style.HEADING to tag.substring(1) }
            "p" -> newline(2)
            "div", "table", "tr" -> newline()
            "ul" -> { newline(); lists += -1 }
            "ol" -> { newline(); lists += attrs["start"]?.toIntOrNull() ?: 1 }
            "li" -> {
                newline()
                val number = lists.lastOrNull() ?: -1
                add("  ".repeat(maxOf(lists.size - 1, 0).coerceAtMost(8)) + if (number < 0) "• " else "$number. ")
                if (number >= 0) lists[lists.lastIndex] = number + 1
            }
            "a" -> attrs["href"]?.takeIf { safeLink.matches(it) }?.let { styles += Style.LINK to it }
        }
        if (tag == "td" || tag == "th") if (out.isNotEmpty() && out.last() != '\n') add(" | ")
        attrs["data-mx-spoiler"]?.let { styles += Style.SPOILER to it }
        attrs["data-mx-color"]?.takeIf { colour.matches(it) }?.let { styles += Style.COLOR to it }
        attrs["data-mx-bg-color"]?.takeIf { colour.matches(it) }?.let { styles += Style.BACKGROUND to it }
        stack += Open(tag, out.length, styles)
    }
    text(html.substring(end))
    while (stack.isNotEmpty()) close(stack.removeAt(stack.lastIndex))
    val trimmed = out.toString().trimEnd()
    if (trimmed.isEmpty()) return null
    return Formatted(trimmed, marks.mapNotNull {
        val to = minOf(it.end, trimmed.length)
        if (to > it.start) it.copy(end = to) else null
    })
}
