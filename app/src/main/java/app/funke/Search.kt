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
import java.util.Date

/** Wer hat bis zu dieser Nachricht (oder weiter) gelesen? */
fun readers(room: Room, msg: Msg, me: String): Int = readerIds(room, msg, me).size

fun readerIds(room: Room, msg: Msg, me: String): List<String> {
    val position = room.msgs.indexOfFirst { it.id == msg.id }
    val index = room.msgs.withIndex().associate { it.value.id to it.index }
    return room.reads.filter { (user, event) -> user != me && (index[event] ?: -1) >= position }.keys.toList()
}

/** Durchsucht die geladenen Nachrichten aller Chats, ohne etwas an den Server zu schicken. */
@Composable
fun SearchDialog(rooms: Collection<Room>, open: (String) -> Unit, close: () -> Unit) {
    var term by remember { mutableStateOf("") }
    val context = LocalContext.current
    val hits = if (term.trim().length < 2) emptyList() else rooms.flatMap { room ->
        visible(room.msgs).map { it.first }
            .filter { it.type != "encrypted" && it.body.contains(term.trim(), ignoreCase = true) }
            .map { room to it }
    }.sortedByDescending { it.second.time }.take(100)
    AlertDialog(onDismissRequest = close, title = { Text("Nachrichten suchen") },
        text = {
            Column {
                OutlinedTextField(term, { term = it }, placeholder = { Text("Mindestens 2 Zeichen") }, singleLine = true)
                if (term.trim().length >= 2 && hits.isEmpty()) Text("Nichts in den geladenen Nachrichten gefunden.")
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(hits) { (room, msg) ->
                        Column(Modifier.fillMaxWidth().clickable { open(room.id); close() }.padding(vertical = 8.dp)) {
                            Text(room.title + ", " + DateFormat.getDateFormat(context).format(Date(msg.time)),
                                style = MaterialTheme.typography.labelMedium)
                            Text(msg.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Schließen") } })
}
