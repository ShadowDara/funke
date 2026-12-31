package app.funke

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

val hidden = setOf("edit", "reaction", "redaction", "vote", "pollend")

/** Wendet Bearbeitungen, Reaktionen und Löschungen auf die Nachrichten an. */
fun visible(all: List<Msg>): List<Pair<Msg, Map<String, Int>>> {
    val gone = all.filter { it.type == "redaction" }.map { it.ref }.toSet()
    val live = all.filter { it.id !in gone }
    val edits = live.filter { it.type == "edit" }.groupBy { it.ref }
    val reactions = live.filter { it.type == "reaction" }.groupBy { it.ref }
    return live.filter { it.type !in hidden }.map { m ->
        // Nur der ursprüngliche Absender darf seine Nachricht ändern.
        val edit = edits[m.id]?.lastOrNull { it.sender == m.sender }
        (if (edit == null) m else m.copy(body = edit.body, data = if (m.type == "m.location" || m.type in textTypes) edit.data else m.data)) to
            (reactions[m.id]?.distinctBy { it.sender to it.body }?.groupingBy { it.body }?.eachCount() ?: emptyMap())
    }
}

private fun relation(type: String, id: String) = JSONObject().put("rel_type", type).put("event_id", id)

fun textContent(text: String, prefix: String, mentions: Map<String, String>): JSONObject {
    val users = mentioned(text, mentions)
    val c = JSONObject().put("msgtype", "m.text").put("body", prefix + text)
    val formatted = html(text, mentions)
    // Nur mitschicken, wenn wirklich etwas formatiert ist.
    if (Regex("<(?!br>)").containsMatchIn(formatted))
        c.put("format", "org.matrix.custom.html").put("formatted_body", prefix + formatted)
    return c.put("m.mentions", JSONObject().apply { if (users.isNotEmpty()) put("user_ids", JSONArray(users)) })
}

fun Matrix.sendText(room: String, text: String, reply: String?, edit: String?, mentions: Map<String, String> = emptyMap(),
                    thread: String? = null, last: String? = null) = run {
    val c = textContent(text, if (edit != null) "* " else "", mentions)
    if (edit != null) c.put("m.new_content", textContent(text, "", mentions)).put("m.relates_to", relation("m.replace", edit))
    else if (thread != null) c.put("m.relates_to", relation("m.thread", thread).put("is_falling_back", reply == null)
        .put("m.in_reply_to", JSONObject().put("event_id", reply ?: last ?: thread)))
    else if (reply != null) c.put("m.relates_to", JSONObject().put("m.in_reply_to", JSONObject().put("event_id", reply)))
    queue(room, text, c)
}

/** Kennung der eigenen, noch gültigen Reaktion, sonst null. */
fun ownReaction(all: List<Msg>, me: String, event: String, key: String): String? {
    val gone = all.filter { it.type == "redaction" }.map { it.ref }.toSet()
    return all.firstOrNull {
        it.type == "reaction" && it.ref == event && it.sender == me && it.body == key && it.id !in gone
    }?.id
}

/** Wie bei WhatsApp: dieselbe Reaktion noch einmal nimmt sie zurück. */
fun Matrix.react(room: String, event: String, key: String) = run {
    val own = ownReaction(rooms[room]?.msgs.orEmpty(), me, event, key)
    if (own != null) call("PUT", "rooms/${Uri.encode(room)}/redact/${Uri.encode(own)}/${UUID.randomUUID()}", JSONObject())
    else call("PUT", "rooms/${Uri.encode(room)}/send/m.reaction/${UUID.randomUUID()}",
        JSONObject().put("m.relates_to", relation("m.annotation", event).put("key", key)))
}

fun Matrix.delete(room: String, event: String) = run {
    call("PUT", "rooms/${Uri.encode(room)}/redact/${Uri.encode(event)}/${UUID.randomUUID()}", JSONObject())
}

fun Matrix.setTyping(room: String, on: Boolean) = run {
    call("PUT", "rooms/${Uri.encode(room)}/typing/${Uri.encode(me)}", JSONObject().put("typing", on).put("timeout", 10000))
}

fun Matrix.create(name: String, user: String?, encrypted: Boolean) = run {
    val c = JSONObject().put("preset", if (user != null) "trusted_private_chat" else "private_chat")
    if (user != null) c.put("is_direct", true).put("invite", JSONArray().put(user))
    else c.put("name", name)
    if (encrypted) c.put("initial_state", JSONArray().put(JSONObject().put("type", "m.room.encryption")
        .put("state_key", "").put("content", JSONObject().put("algorithm", "m.megolm.v1.aes-sha2"))))
    val id = call("POST", "createRoom", c).getString("room_id")
    if (user != null) addDirect(user, id)
}

private suspend fun Matrix.addDirect(user: String, room: String) {
    val url = "user/${Uri.encode(me)}/account_data/m.direct"
    val data = try { call("GET", url) } catch (e: IllegalStateException) {
        // Nur "nicht vorhanden" darf leer ergeben, sonst würde die Liste überschrieben.
        if (e.message?.contains("not found", true) == true) JSONObject() else throw e
    }
    val list = data.optJSONArray(user) ?: JSONArray()
    call("PUT", url, data.put(user, list.put(room)))
    saveDirect(direct + room)
}

fun Matrix.search(term: String, result: (List<Pair<String, String>>) -> Unit) = run {
    val list = call("POST", "user_directory/search", JSONObject().put("search_term", term).put("limit", 10)).getJSONArray("results")
    result((0 until list.length()).map { list.getJSONObject(it) }.map { it.getString("user_id") to it.optString("display_name") })
}

fun Matrix.members(room: String, result: (List<String>) -> Unit) = run {
    result(call("GET", "rooms/${Uri.encode(room)}/joined_members").getJSONObject("joined").keys().asSequence().toList())
}

fun Matrix.invite(room: String, user: String) = run {
    call("POST", "rooms/${Uri.encode(room)}/invite", JSONObject().put("user_id", user.trim()))
}
