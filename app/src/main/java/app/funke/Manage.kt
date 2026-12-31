package app.funke

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.util.UUID

private fun path(room: String) = "rooms/${Uri.encode(room)}"

fun Matrix.toggleIgnore(user: String) = run {
    val url = "user/${Uri.encode(me)}/account_data/m.ignored_user_list"
    val data = try { call("GET", url) } catch (e: Exception) {
        // Nur "nicht vorhanden" darf eine leere Liste ergeben, sonst würde sie überschrieben.
        if (e.message?.contains("not found", true) == true) JSONObject() else throw e
    }
    val users = data.optJSONObject("ignored_users") ?: JSONObject()
    if (users.has(user)) users.remove(user) else users.put(user, JSONObject())
    call("PUT", url, data.put("ignored_users", users))
    saveIgnored(users.keys().asSequence().toSet())
}

fun Matrix.report(room: String, event: String, reason: String) = run {
    call("POST", "${path(room)}/report/${Uri.encode(event)}", JSONObject().put("reason", reason).put("score", -100))
    info = "Nachricht gemeldet"
}

private suspend fun Matrix.setState(room: String, type: String, content: JSONObject) {
    call("PUT", "${path(room)}/state/$type", content)
}

private suspend fun Matrix.setLevel(room: String, user: String, level: Int) {
    val power = call("GET", "${path(room)}/state/m.room.power_levels")
    val users = power.optJSONObject("users") ?: JSONObject()
    setState(room, "m.room.power_levels", power.put("users", users.put(user, level)))
}

@Composable
fun RoomInfo(m: Matrix, room: Room, close: () -> Unit) {
    var people by remember { mutableStateOf(emptyList<String>()) }
    var levels by remember { mutableStateOf(emptyMap<String, Int>()) }
    var user by remember { mutableStateOf("") }
    var name by remember { mutableStateOf(room.name) }
    var topic by remember { mutableStateOf("") }
    var oldTopic by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    LaunchedEffect(room.id) {
        m.members(room.id) { people = it }
        runCatching { m.call("GET", "${path(room.id)}/state/m.room.topic").optString("topic") }
            .onSuccess { topic = it; oldTopic = it }
        runCatching { m.call("GET", "${path(room.id)}/state/m.room.power_levels").getJSONObject("users") }
            .onSuccess { u -> levels = u.keys().asSequence().associateWith { u.getInt(it) } }
    }
    var cropping by remember { mutableStateOf<android.net.Uri?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { cropping = it }
    cropping?.let { source ->
        CropPicture(source, 1f, round = true) { file ->
            cropping = null
            if (file != null) m.run {
                val url = m.uploadAvatar(file)
                m.setState(room.id, "m.room.avatar", JSONObject().put("url", url))
                m.avatars[room.id] = url
            }
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text(m.title(room)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                Text(if (room.encrypted) "Ende-zu-Ende verschlüsselt" else "Nicht verschlüsselt")
                var wallpaper by remember { mutableStateOf(false) }
                TextButton({ wallpaper = true }) { Text("Chat-Hintergrund") }
                if (wallpaper) WallpaperDialog(room.id) { wallpaper = false }
                m.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(topic, { topic = it }, label = { Text("Beschreibung") }, maxLines = 4)
                TextButton({ m.run {
                    if (name != room.name) m.setState(room.id, "m.room.name", JSONObject().put("name", name.trim()))
                    if (topic != oldTopic) { m.setState(room.id, "m.room.topic", JSONObject().put("topic", topic.trim())); oldTopic = topic }
                } }) { Text("Name und Beschreibung speichern") }
                TextButton({ pick.launch("image/*") }) { Text("Gruppenbild ändern") }
                people.forEach { person ->
                    val level = levels[person] ?: 0
                    Text(m.name(person) + if (level >= 100) " · Admin" else if (level >= 50) " · Moderator" else "", Modifier.padding(top = 12.dp))
                    Text(person, style = MaterialTheme.typography.bodySmall)
                    if (person != m.me) {
                        TextButton({ m.verifyPerson(room.id, person); close() }) { Text("Verifizieren") }
                        if (level < 100) TextButton({ confirm = "$person zum Admin machen? Das kannst du nicht zurücknehmen." to {
                            m.run { m.setLevel(room.id, person, 100); levels = levels + (person to 100) }
                        } }) { Text("Zum Admin machen") }
                        if (level < 50) TextButton({ m.run { m.setLevel(room.id, person, 50); levels = levels + (person to 50) } }) {
                            Text("Zum Moderator machen")
                        }
                        if (level in 50..99) TextButton({ m.run { m.setLevel(room.id, person, 0); levels = levels + (person to 0) } }) {
                            Text("Moderatorrechte entziehen")
                        }
                        TextButton({ confirm = "$person entfernen?" to {
                            m.run { m.call("POST", "${path(room.id)}/kick", JSONObject().put("user_id", person)); people = people - person }
                        } }) { Text("Entfernen") }
                        TextButton({ confirm = "$person bannen?" to {
                            m.run { m.call("POST", "${path(room.id)}/ban", JSONObject().put("user_id", person)); people = people - person }
                        } }) { Text("Bannen") }
                        TextButton({ m.toggleIgnore(person) }) { Text(if (person in m.ignored) "Blockierung aufheben" else "Blockieren") }
                    }
                }
                if (!room.space) ExpiryRow(m, room)
                AdminSection(m, room)
                OutlinedTextField(user, { user = it }, placeholder = { Text("@name:server.de") }, singleLine = true)
                TextButton({ m.invite(room.id, user); user = "" }, enabled = user.isNotBlank()) { Text("Einladen") }
                TextButton({ confirm = "Chat wirklich verlassen?" to { m.leave(room.id); close() } }) {
                    Text("Chat verlassen", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Schließen") } })
    confirm?.let { (question, action) ->
        AlertDialog(onDismissRequest = { confirm = null }, text = { Text(question) },
            confirmButton = { TextButton({ action(); confirm = null }) { Text("Ja") } },
            dismissButton = { TextButton({ confirm = null }) { Text("Abbrechen") } })
    }
}
