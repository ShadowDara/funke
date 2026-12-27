package app.funke

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import org.json.JSONObject

class Rules(val power: JSONObject, val creators: Set<String>, val version: Int)

private fun roomPath(room: String) = "rooms/${Uri.encode(room)}"

suspend fun Matrix.loadRules(room: String) {
    val power = call("GET", "${roomPath(room)}/state/m.room.power_levels")
    val event = call("GET", "${roomPath(room)}/state/m.room.create?format=event")
    val content = event.optJSONObject("content") ?: event
    val more = content.optJSONArray("additional_creators")
    val creators = (0 until (more?.length() ?: 0)).map { more!!.getString(it) } + event.optString("sender")
    rules[room] = Rules(power, creators.filter { it.isNotEmpty() }.toSet(), content.optString("room_version", "1").toIntOrNull() ?: 0)
}

/** Ohne geladene Regeln wird nichts gesperrt, der Server entscheidet ohnehin. */
fun Matrix.may(room: String, action: String, fallback: Int): Boolean {
    val r = rules[room] ?: return true
    // Ab Raumversion 12 stehen die Ersteller nicht in der Liste und dürfen alles.
    if (r.version >= 12 && (r.creators.isEmpty() || me in r.creators)) return true
    val level = r.power.optJSONObject("users")?.let { if (it.has(me)) it.getInt(me) else null } ?: r.power.optInt("users_default", 0)
    val needed = if (action == "send") r.power.optJSONObject("events")?.let {
        if (it.has("m.room.message")) it.getInt("m.room.message") else null
    } ?: r.power.optInt("events_default", 0) else r.power.optInt(action, fallback)
    return level >= needed
}

private suspend fun Matrix.setRight(room: String, key: String, level: Int) {
    val power = call("GET", "${roomPath(room)}/state/m.room.power_levels")
    power.put(key, level)
    val events = power.optJSONObject("events") ?: JSONObject()
    if (key == "events_default") {
        events.remove("m.room.message")
        events.put("m.reaction", 0) // Reagieren bleibt auch in Kanälen erlaubt.
    }
    if (key == "state_default") listOf("m.room.name", "m.room.avatar", "m.room.topic").forEach { events.put(it, level) }
    call("PUT", "${roomPath(room)}/state/m.room.power_levels", power.put("events", events))
    loadRules(room)
}

@Composable
fun AdminSection(m: Matrix, room: Room) {
    var requests by remember { mutableStateOf(emptyList<String>()) }
    var banned by remember { mutableStateOf(emptyList<String>()) }
    var knocking by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    suspend fun members(kind: String): List<String> {
        val chunk = m.call("GET", "${roomPath(room.id)}/members?membership=$kind").getJSONArray("chunk")
        return (0 until chunk.length()).map { chunk.getJSONObject(it).getString("state_key") }
    }
    LaunchedEffect(room.id) {
        runCatching { m.loadRules(room.id) }
        runCatching { requests = members("knock") }
        runCatching { banned = members("ban") }
        runCatching { knocking = m.call("GET", "${roomPath(room.id)}/state/m.room.join_rules").optString("join_rule") == "knock" }
    }
    Column {
        Text("Rechte", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
        listOf(
            Triple("Nachrichten senden", "events_default", 0), Triple("Einladen", "invite", 0),
            Triple("Gruppe bearbeiten", "state_default", 50), Triple("Entfernen", "kick", 50),
            Triple("Bannen", "ban", 50), Triple("Fremde Nachrichten löschen", "redact", 50)
        ).forEach { (label, key, fallback) ->
            val level = m.rules[room.id]?.power?.optInt(key, fallback) ?: fallback
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f))
                // Antippen wechselt zwischen allen und Admins (Moderatoren zählen als Admins).
                TextButton({ m.run { m.setRight(room.id, key, if (level > 0) 0 else 50) } }) { Text(if (level > 0) "Nur Admins" else "Alle") }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Beitrittsanfragen", Modifier.weight(1f))
            Switch(knocking, { on -> m.run {
                m.call("PUT", "${roomPath(room.id)}/state/m.room.join_rules", JSONObject().put("join_rule", if (on) "knock" else "invite"))
                knocking = on
            } })
        }
        if (knocking) TextButton({ clipboard.setText(AnnotatedString("${room.id}?via=${m.me.substringAfter(':')}")) }) { Text("Adresse für Anfragen kopieren") }
        requests.forEach { user ->
            Text("Anfrage: $user")
            Row {
                TextButton({ m.run { m.call("POST", "${roomPath(room.id)}/invite", JSONObject().put("user_id", user)); requests = requests - user } }) { Text("Annehmen") }
                TextButton({ m.run { m.call("POST", "${roomPath(room.id)}/kick", JSONObject().put("user_id", user)); requests = requests - user } }) { Text("Ablehnen") }
            }
        }
        banned.forEach { user ->
            Text("Gebannt: $user")
            TextButton({ m.run { m.call("POST", "${roomPath(room.id)}/unban", JSONObject().put("user_id", user)); banned = banned - user } }) { Text("Entbannen") }
        }
    }
}

/** Eingabe: #adresse oder !raum?via=server */
fun Matrix.knock(target: String) = run {
    val id = target.trim().substringBefore('?')
    val via = target.substringAfter("via=", "")
    call("POST", "knock/${Uri.encode(id)}" + if (via.isEmpty()) "" else "?via=${Uri.encode(via)}&server_name=${Uri.encode(via)}", JSONObject())
    info = "Anfrage gesendet. Nach der Annahme erscheint eine Einladung."
}
