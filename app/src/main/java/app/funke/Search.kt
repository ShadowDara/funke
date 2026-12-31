@file:OptIn(ExperimentalMaterial3Api::class)
package app.funke

import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date
import kotlinx.coroutines.delay

/** Wer hat bis zu dieser Nachricht (oder weiter) gelesen? */
fun readers(room: Room, msg: Msg, me: String): Int = readerIds(room, msg, me).size

fun readerIds(room: Room, msg: Msg, me: String): List<String> {
    val position = room.msgs.indexOfFirst { it.id == msg.id }
    val index = room.msgs.withIndex().associate { it.value.id to it.index }
    return room.reads.filter { (user, event) -> user != me && (index[event] ?: -1) >= position }.keys.toList()
}

/** Suchbegriff in Wörter zerlegt; alle müssen vorkommen, die Reihenfolge ist egal. */
fun words(term: String): List<String> =
    term.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.let { list ->
        if (list.sumOf { it.length } < 2) emptyList() else list
    }

fun matches(text: String, words: List<String>) = words.all { text.contains(it, ignoreCase = true) }

/** Der sichtbare Text einer Nachricht: ohne Antwortzitat, bei Anhängen mit Bildunterschrift. */
fun searchable(msg: Msg): String = when (msg.type) {
    "encrypted" -> ""
    "m.image", "m.video", "m.file", "m.audio" -> if (msg.type == "m.audio") msg.body else (msg.data + " " + msg.body).trim()
    else -> if (msg.ref.isEmpty()) msg.body else msg.body.lines().dropWhile { it.startsWith("> ") }.joinToString("\n").trim()
}

/** Bei langen Texten den Ausschnitt um den ersten Treffer zeigen. */
fun snippet(text: String, words: List<String>): String {
    val first = words.map { text.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull() ?: 0
    return if (first <= 40) text else "…" + text.substring(first - 30)
}

fun highlight(text: AnnotatedString, words: List<String>, color: Color): AnnotatedString {
    if (words.isEmpty()) return text
    val result = AnnotatedString.Builder(text)
    for (word in words) {
        var at = text.text.indexOf(word, ignoreCase = true)
        while (at >= 0) {
            result.addStyle(SpanStyle(background = color, fontWeight = FontWeight.Bold), at, at + word.length)
            at = text.text.indexOf(word, at + word.length, ignoreCase = true)
        }
    }
    return result.toAnnotatedString()
}

private val anyLink = Regex("https?://\\S+")

private enum class Kind(val label: String, val test: (Msg) -> Boolean) {
    ALL("Alle", { true }),
    PHOTOS("Fotos", { it.type == "m.image" }),
    VIDEOS("Videos", { it.type == "m.video" }),
    LINKS("Links", { anyLink.containsMatchIn(it.body) }),
    FILES("Dokumente", { it.type == "m.file" }),
    AUDIO("Audio", { it.type == "m.audio" })
}

private data class Hit(val room: String, val id: String, val sender: String, val time: Long, val text: String)

/** Server-Suche, nur in unverschlüsselten Räumen. Verschlüsselte Inhalte kennt der Server nicht. */
private suspend fun Matrix.searchServer(term: String, rooms: List<String>): List<Hit> {
    val query = JSONObject().put("search_term", term).put("order_by", "recent")
        .put("filter", JSONObject().put("rooms", JSONArray(rooms)).put("limit", 50))
    val results = call("POST", "search", JSONObject().put("search_categories", JSONObject().put("room_events", query)))
        .getJSONObject("search_categories").getJSONObject("room_events").optJSONArray("results") ?: return emptyList()
    return (0 until results.length()).mapNotNull { i ->
        val e = results.getJSONObject(i).getJSONObject("result")
        val c = e.getJSONObject("content")
        // Bearbeitungen haben keine eigene Sprechblase, zu der man springen könnte.
        if (c.optJSONObject("m.relates_to")?.optString("rel_type") == "m.replace" || c.optString("body").isEmpty()) null
        else Hit(e.getString("room_id"), e.getString("event_id"), e.getString("sender"), e.optLong("origin_server_ts"), c.getString("body"))
    }
}

/** Durchsucht Chatnamen und Nachrichten aller Chats. Ein Treffer öffnet den Chat an dieser Stelle. */
@Composable
fun SearchDialog(m: Matrix, open: (String, String?) -> Unit, close: () -> Unit) {
    var term by rememberSaveable { mutableStateOf("") }
    var kind by remember { mutableStateOf(Kind.ALL) }
    var remote by remember { mutableStateOf(emptyList<Hit>()) }
    var searched by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val words = words(term)
    val rooms = m.rooms.values.filter { !it.invite && !it.space && it.status.isEmpty() }
    val chats = if (words.isEmpty() || kind != Kind.ALL) emptyList() else rooms.filter { matches(m.title(it), words) }
    val stored by produceState(emptyList<Hit>(), term, kind, m.archive) {
        value = emptyList()
        val wanted = kind
        val query = words(term)
        if (m.archive == null || (query.isEmpty() && wanted == Kind.ALL)) return@produceState
        delay(300) // erst suchen, wenn kurz nicht getippt wird
        value = rooms.map { it.id }.flatMap { id ->
            m.archived(id).filter { it.type != "encrypted" && wanted.test(it) && matches(searchable(it), query) }
                .map { Hit(id, it.id, it.sender, it.time, searchable(it)) }.takeLast(200)
        }
    }
    val local = if (words.isEmpty() && kind == Kind.ALL) emptyList() else rooms.flatMap { room ->
        val expiry = Expiry.get(context, m.slot, room.id)
        visible(room.msgs).map { it.first }.filter {
            it.type != "encrypted" && it.sender !in m.ignored && kind.test(it) && matches(searchable(it), words) &&
                (expiry == null || it.time < expiry.second || it.time + expiry.first > System.currentTimeMillis())
        }.map { Hit(room.id, it.id, it.sender, it.time, searchable(it)) }
    }
    val extra = if (kind == Kind.ALL && searched == term.trim()) remote else emptyList()
    val hits = (local + stored + extra).distinctBy { it.id }.sortedByDescending { it.time }.take(200)
    val plain = rooms.filter { !it.encrypted }.map { it.id }
    val mark = MaterialTheme.colorScheme.tertiaryContainer
    fun pick(room: String, event: String?) { open(room, event); close() }

    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") }
                    OutlinedTextField(term, { term = it }, Modifier.weight(1f), placeholder = { Text("Suchen …") }, singleLine = true,
                        trailingIcon = { if (term.isNotEmpty()) TextButton({ term = "" }) { Text("✕") } })
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    Kind.entries.forEach { k -> FilterChip(kind == k, { kind = k }, { Text(k.label) }) }
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    if (chats.isNotEmpty()) item { Text("Chats", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall) }
                    items(chats, key = { it.id }) { room ->
                        Row(Modifier.fillMaxWidth().clickable { pick(room.id, null) }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Avatar(m.title(room), m, m.avatars[room.id].orEmpty())
                            Text(highlight(AnnotatedString(m.title(room)), words, mark), Modifier.padding(start = 12.dp))
                        }
                    }
                    if (hits.isNotEmpty()) item { Text("Nachrichten", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall) }
                    items(hits, key = { "m" + it.id }) { hit ->
                        Column(Modifier.fillMaxWidth().clickable { pick(hit.room, hit.id) }.padding(vertical = 8.dp)) {
                            Text((m.rooms[hit.room]?.let { m.title(it) } ?: "Chat") + " · " + m.name(hit.sender) + " · " +
                                DateFormat.getDateFormat(context).format(Date(hit.time)), style = MaterialTheme.typography.labelMedium)
                            Text(highlight(AnnotatedString(snippet(hit.text, words)), words, mark), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    item {
                        if (words.isNotEmpty() && hits.isEmpty() && chats.isEmpty()) Text("Nichts gefunden.", Modifier.padding(vertical = 8.dp))
                        if (words.isNotEmpty() && kind == Kind.ALL && plain.isNotEmpty()) TextButton({
                            val value = term.trim()
                            busy = true
                            m.run { try { remote = m.searchServer(value, plain); searched = value } finally { busy = false } }
                        }, enabled = !busy) { Text(if (busy) "Server wird durchsucht …" else "Auch auf dem Server suchen (unverschlüsselte Chats)") }
                        m.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        Text(if (m.archive != null) "Durchsucht wird der lokal gespeicherte Verlauf. ${m.archiveStatus}"
                            else "Verschlüsselte Chats werden nur soweit geladen durchsucht. " +
                                "Für alles: Einstellungen → Alle Nachrichten lokal speichern.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
