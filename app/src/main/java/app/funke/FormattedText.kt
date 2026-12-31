package app.funke

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.em

private val bare = Regex("""https?://[^\s<>"]*[^\s<>".,;:!?)\]]""")

private fun hex(value: String) = Color(0xFF000000 or value.substring(1).toLong(16))

/** Baut den sichtbaren Text. Spoiler bleiben verdeckt, bis ihre Nummer in [revealed] steht. */
fun formatted(source: Formatted, accent: Color, cover: Color, revealed: Set<Int>, reveal: (Int) -> Unit): AnnotatedString {
    val result = AnnotatedString.Builder(source.text)
    val spoilers = source.marks.filter { it.kind == Style.SPOILER }
    val hidden = spoilers.filterIndexed { i, _ -> i !in revealed }
    // Verdeckte Stellen bekommen weder Links noch eigene Farben, sonst schimmern sie durch.
    fun covered(start: Int, end: Int) = hidden.any { start < it.end && end > it.start }
    fun link(url: String, start: Int, end: Int) {
        if (!covered(start, end)) result.addLink(LinkAnnotation.Url(url,
            TextLinkStyles(SpanStyle(color = accent, textDecoration = TextDecoration.Underline))), start, end)
    }
    for (mark in source.marks) {
        val style = when (mark.kind) {
            Style.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
            Style.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
            Style.UNDERLINE -> SpanStyle(textDecoration = TextDecoration.Underline)
            Style.STRIKE -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            Style.CODE -> SpanStyle(fontFamily = FontFamily.Monospace)
            Style.QUOTE -> SpanStyle(fontStyle = FontStyle.Italic)
            Style.HEADING -> SpanStyle(fontWeight = FontWeight.Bold, fontSize = if (mark.value <= "2") 1.25.em else 1.1.em)
            Style.COLOR -> if (covered(mark.start, mark.end)) null else SpanStyle(color = hex(mark.value))
            Style.BACKGROUND -> if (covered(mark.start, mark.end)) null else SpanStyle(background = hex(mark.value))
            Style.LINK -> { link(mark.value, mark.start, mark.end); null }
            Style.SPOILER -> null
        }
        if (style != null) result.addStyle(style, mark.start, mark.end)
    }
    // Adressen, die nur als Text dastehen.
    for (hit in bare.findAll(source.text)) {
        val start = hit.range.first
        val end = hit.range.last + 1
        if (source.marks.none { (it.kind == Style.LINK || it.kind == Style.CODE) && start < it.end && end > it.start })
            link(hit.value, start, end)
    }
    spoilers.forEachIndexed { i, mark ->
        if (i !in revealed) {
            result.addStyle(SpanStyle(color = Color.Transparent, background = cover), mark.start, mark.end)
            result.addLink(LinkAnnotation.Clickable("spoiler$i", null) { reveal(i) }, mark.start, mark.end)
        }
    }
    return result.toAnnotatedString()
}
