package app.funke

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.platform.LocalContext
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
    var joinRule by remember { mutableStateOf("") }
    var alias by remember { mutableStateOf("") }
    var history by remember { mutableStateOf("shared") }
    val context = LocalContext.current
    suspend fun setJoinRule(rule: String) {
        m.call("PUT", "${roomPath(room.id)}/state/m.room.join_rules", JSONObject().put("join_rule", rule))
        joinRule = rule
    }
    val clipboard = LocalClipboardManager.current
    suspend fun members(kind: String): List<String> {
        val chunk = m.call("GET", "${roomPath(room.id)}/members?membership=$kind").getJSONArray("chunk")
        return (0 until chunk.length()).map { chunk.getJSONObject(it).getString("state_key") }
    }
    LaunchedEffect(room.id) {
        runCatching { m.loadRules(room.id) }
        runCatching { requests = members("knock") }
        runCatching { banned = members("ban") }
        runCatching { joinRule = m.call("GET", "${roomPath(room.id)}/state/m.room.join_rules").optString("join_rule") }
        runCatching { alias = m.call("GET", "${roomPath(room.id)}/state/m.room.canonical_alias").optString("alias") }
        runCatching { history = m.call("GET", "${roomPath(room.id)}/state/m.room.history_visibility").optString("history_visibility") }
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
            Switch(joinRule == "knock", { on -> m.run { setJoinRule(if (on) "knock" else "invite") } })
        }
        // Community-Gruppen ("restricted") nicht anfassen, sonst ginge die Regel verloren.
        if (!room.space && !joinRule.contains("restricted")) Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Beitritt per Link")
                Text("Jeder mit dem Link kann beitreten", style = MaterialTheme.typography.labelSmall)
            }
            Switch(joinRule == "public", { on -> m.run { setJoinRule(if (on) "public" else "invite") } })
        }
        if (joinRule == "public") {
            val link = "https://matrix.to/#/" + alias.ifEmpty { "${room.id}?via=${m.me.substringAfter(':')}" }
            Row {
                TextButton({ clipboard.setText(AnnotatedString(link)) }) { Text("Link kopieren") }
                TextButton({
                    context.startActivity(Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), "Link teilen"))
                }) { Text("Link teilen") }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Verlauf für neue Mitglieder")
                if (room.encrypted) Text("Ältere verschlüsselte Nachrichten bleiben eventuell unlesbar",
                    style = MaterialTheme.typography.labelSmall)
            }
            Switch(history == "shared" || history == "world_readable", { on -> m.run {
                val value = if (on) "shared" else "invited"
                m.call("PUT", "${roomPath(room.id)}/state/m.room.history_visibility", JSONObject().put("history_visibility", value))
                history = value
            } })
        }
        if (joinRule == "knock") TextButton({ clipboard.setText(AnnotatedString("${room.id}?via=${m.me.substringAfter(':')}")) }) { Text("Adresse für Anfragen kopieren") }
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
