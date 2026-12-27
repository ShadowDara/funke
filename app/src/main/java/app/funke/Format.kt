package app.funke

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration

// Reihenfolge zählt: Links zuerst, damit Unterstriche in Adressen erhalten bleiben.
private val pattern = Regex(
    """(https?://[^\s<>"]*[^\s<>".,;:!?)\]])""" +
    """|`([^`\n]+)`""" +
    """|(?<![\w*])(\*{1,2})(?=\S)([^\n]*?[^\s*])\3(?![\w*])""" +
    """|(?<!\w)_(?=\S)([^\n]*?\S)_(?!\w)""" +
    """|(?<!\w)~(?=\S)([^\n]*?\S)~(?!\w)""" +
    """|(?<!\S)(@[\w.=\-/]*\w(?::[\w.\-]*\w(?::\d+)?)?)""")

fun rich(text: String, accent: Color): AnnotatedString = buildAnnotatedString {
    var end = 0
    for (hit in pattern.findAll(text)) {
        append(text.substring(end, hit.range.first))
        end = hit.range.last + 1
        val g = hit.groupValues
        when {
            g[1].isNotEmpty() -> withLink(LinkAnnotation.Url(g[1],
                TextLinkStyles(SpanStyle(color = accent, textDecoration = TextDecoration.Underline)))) { append(g[1]) }
            g[2].isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(g[2]) }
            g[4].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(rich(g[4], accent)) }
            g[5].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(rich(g[5], accent)) }
            g[6].isNotEmpty() -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(rich(g[6], accent)) }
            else -> withStyle(SpanStyle(color = accent, fontWeight = FontWeight.Medium)) { append(g[7]) }
        }
    }
    append(text.substring(end))
}

private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    .replace("\"", "&quot;").replace("\n", "<br>")

/** HTML für andere Matrix-Apps. mentions: "@name" auf Benutzerkennung. */
fun html(text: String, mentions: Map<String, String>): String = buildString {
    var end = 0
    for (hit in pattern.findAll(text)) {
        append(escape(text.substring(end, hit.range.first)))
        end = hit.range.last + 1
        val g = hit.groupValues
        append(when {
            g[1].isNotEmpty() -> "<a href=\"${escape(g[1])}\">${escape(g[1])}</a>"
            g[2].isNotEmpty() -> "<code>${escape(g[2])}</code>"
            g[4].isNotEmpty() -> "<strong>${html(g[4], mentions)}</strong>"
            g[5].isNotEmpty() -> "<em>${html(g[5], mentions)}</em>"
            g[6].isNotEmpty() -> "<del>${html(g[6], mentions)}</del>"
            else -> mentions[g[7]]?.let { "<a href=\"https://matrix.to/#/${escape(it)}\">${escape(g[7])}</a>" } ?: escape(g[7])
        })
    }
    append(escape(text.substring(end)))
}

fun mentioned(text: String, mentions: Map<String, String>) =
    pattern.findAll(text).mapNotNull { mentions[it.groupValues[7]] }.distinct().toList()
