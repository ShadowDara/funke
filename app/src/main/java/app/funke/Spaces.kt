package app.funke

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

private fun state(type: String, content: JSONObject) = JSONObject().put("type", type).put("state_key", "").put("content", content)

private suspend fun Matrix.child(space: String, room: String, add: Boolean) {
    val content = if (add) JSONObject().put("via", JSONArray().put(me.substringAfter(':'))) else JSONObject()
    call("PUT", "rooms/${Uri.encode(space)}/state/m.space.child/${Uri.encode(room)}", content)
}

/** Neue Community oder, mit parent, neue Gruppe darin, der Mitglieder selbst beitreten können. */
private suspend fun Matrix.createIn(name: String, parent: String?) {
    val body = JSONObject().put("name", name).put("preset", "private_chat")
    if (parent == null) body.put("creation_content", JSONObject().put("type", "m.space"))
        .put("power_level_content_override", JSONObject().put("events_default", 100))
    else body.put("initial_state", JSONArray()
        .put(state("m.room.encryption", JSONObject().put("algorithm", "m.megolm.v1.aes-sha2")))
        .put(state("m.room.join_rules", JSONObject().put("join_rule", "restricted")
            .put("allow", JSONArray().put(JSONObject().put("type", "m.room_membership").put("room_id", parent))))))
    val id = call("POST", "createRoom", body).getString("room_id")
    if (parent != null) child(parent, id, true)
}

@Composable
fun SpacesDialog(m: Matrix, open: (String) -> Unit, close: () -> Unit) {
    var selected by remember { mutableStateOf<String?>(null) }
    var children by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    var name by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    val space = selected?.let { m.rooms[it] }
    LaunchedEffect(selected, reload) {
        children = emptyList()
        val id = selected ?: return@LaunchedEffect
        runCatching {
            val rooms = m.call("GET", "/v1/rooms/${Uri.encode(id)}/hierarchy?max_depth=1").getJSONArray("rooms")
            children = (0 until rooms.length()).map { rooms.getJSONObject(it) }.filter { it.getString("room_id") != id }
                .map { it.getString("room_id") to it.optString("name", "Gruppe") }
        }.onFailure { m.error = it.message }
    }
    AlertDialog(onDismissRequest = close, title = { Text(space?.title ?: "Communities") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                m.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (space == null) m.rooms.values.filter { it.space && !it.invite }.forEach {
                    Text(m.title(it), Modifier.fillMaxWidth().clickable { selected = it.id }.padding(vertical = 12.dp))
                } else {
                    children.forEach { (id, title) ->
                        val joined = m.rooms[id]?.invite == false
                        Text(title, Modifier.padding(top = 8.dp))
                        Row {
                            if (joined) TextButton({ open(id); close() }) { Text("Öffnen") }
                            else TextButton({ m.join("$id?via=${m.me.substringAfter(':')}") }) { Text("Beitreten") }
                            TextButton({ m.run { m.child(space.id, id, false); reload++ } }) { Text("Entfernen") }
                        }
                    }
                    TextButton({ adding = true }) { Text("Bestehende Gruppe hinzufügen") }
                    TextButton({ info = true }) { Text("Mitglieder und Rechte") }
                }
                OutlinedTextField(name, { name = it }, label = { Text(if (space == null) "Neue Community" else "Neue Gruppe") }, singleLine = true)
                TextButton({
                    val title = name.trim(); val parent = space?.id
                    name = ""
                    m.run { m.createIn(title, parent); reload++ }
                }, enabled = name.isNotBlank()) { Text("Erstellen") }
            }
        },
        confirmButton = { TextButton(close) { Text("Schließen") } },
        dismissButton = { if (space != null) TextButton({ selected = null }) { Text("Zurück") } })
    if (adding && space != null) PickDialog("Gruppe hinzufügen",
        m.rooms.values.filter { !it.space && !it.invite }.map { it.id to it.title },
        { id -> adding = false; m.run { m.child(space.id, id, true); reload++ } }) { adding = false }
    if (info && space != null) RoomInfo(m, space) { info = false }
}
