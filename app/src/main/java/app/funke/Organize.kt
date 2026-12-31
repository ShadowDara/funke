package app.funke

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

const val PINNED = "m.favourite"
const val ARCHIVED = "u.archived"

fun Matrix.toggleTag(room: String, tag: String) = run {
    val r = rooms[room] ?: return@run
    val on = tag !in r.tags
    call(if (on) "PUT" else "DELETE", "user/${Uri.encode(me)}/rooms/${Uri.encode(room)}/tags/$tag", if (on) JSONObject() else null)
    rooms[room]?.let { rooms[room] = it.copy(tags = if (on) it.tags + tag else it.tags - tag) }
}

fun Matrix.toggleMute(room: String) = run {
    val id = Uri.encode(room)
    if (room in muted) {
        // Je nach Client liegt die Regel unter "room" oder "override".
        val results = listOf("room", "override").map { runCatching { call("DELETE", "pushrules/global/$it/$id") } }
        if (results.any { it.isSuccess }) muteList(muted - room)
    } else {
        call("PUT", "pushrules/global/room/$id", JSONObject().put("actions", JSONArray()))
        muteList(muted + room)
    }
}

fun Matrix.togglePin(room: String, event: String) = run {
    val path = "rooms/${Uri.encode(room)}/state/m.room.pinned_events"
    val old = try { call("GET", path).optJSONArray("pinned") }
    catch (e: IllegalStateException) { if (e.message?.contains("not found", true) == true) null else throw e }
    val list = (0 until (old?.length() ?: 0)).map { old!!.getString(it) }
    val new = if (event in list) list - event else list + event
    call("PUT", path, JSONObject().put("pinned", JSONArray(new)))
    rooms[room]?.let { rooms[room] = it.copy(pinned = new) }
}

/** Leitet Nachrichten weiter. Schlüssel verschlüsselter Anhänge gehen nie in offene Räume. */
fun Matrix.forward(target: String, messages: List<Msg>) = run {
    val encrypted = rooms[target]?.encrypted ?: return@run
    for (msg in messages) {
        val c = JSONObject().put("msgtype", msg.type).put("body", msg.body)
        if (msg.url.startsWith("{")) {
            require(encrypted) { "Verschlüsselte Anhänge nur in verschlüsselte Räume weiterleiten" }
            c.put("file", JSONObject(msg.url))
        } else if (msg.url.isNotEmpty()) c.put("url", msg.url)
        if (msg.type in textTypes && msg.data.isNotEmpty())
            c.put("format", "org.matrix.custom.html").put("formatted_body", msg.data)
        if (msg.type == "m.location") c.put("geo_uri", msg.data)
        else if (msg.url.isNotEmpty() && msg.data.isNotEmpty()) c.put("body", msg.data).put("filename", msg.body)
        if (msg.type == "m.sticker") c.remove("msgtype")
        post(target, c, if (msg.type == "m.sticker") "m.sticker" else "m.room.message")
    }
}

@Composable
fun PickDialog(title: String, entries: List<Pair<String, String>>, pick: (String) -> Unit, close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                if (entries.isEmpty()) item { Text("Keine Einträge") }
                items(entries) { (id, label) ->
                    Text(label, Modifier.fillMaxWidth().clickable { pick(id) }.padding(vertical = 12.dp), maxLines = 2)
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Schließen") } })
}
