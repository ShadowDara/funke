package app.funke

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.crypto.*

private val sasOnly = listOf("m.sas.v1")
// Reihenfolge wie in der Matrix-Spezifikation
private val emojis = ("🐶 Hund,🐱 Katze,🦁 Löwe,🐎 Pferd,🦄 Einhorn,🐷 Schwein,🐘 Elefant,🐰 Hase,🐼 Panda,🐓 Hahn,🐧 Pinguin," +
    "🐢 Schildkröte,🐟 Fisch,🐙 Oktopus,🦋 Schmetterling,🌷 Blume,🌳 Baum,🌵 Kaktus,🍄 Pilz,🌏 Globus,🌙 Mond,☁️ Wolke," +
    "🔥 Feuer,🍌 Banane,🍎 Apfel,🍓 Erdbeere,🌽 Mais,🍕 Pizza,🎂 Kuchen,❤️ Herz,😀 Smiley,🤖 Roboter,🎩 Hut,👓 Brille," +
    "🔧 Schraubenschlüssel,🎅 Weihnachtsmann,👍 Daumen hoch,☂️ Regenschirm,⌛ Sanduhr,⏰ Wecker,🎁 Geschenk,💡 Glühbirne," +
    "📕 Buch,✏️ Bleistift,📎 Büroklammer,✂️ Schere,🔒 Schloss,🔑 Schlüssel,🔨 Hammer,☎️ Telefon,🏁 Flagge,🚂 Zug," +
    "🚲 Fahrrad,✈️ Flugzeug,🚀 Rakete,🏆 Pokal,⚽ Ball,🎸 Gitarre,🎺 Trompete,🔔 Glocke,⚓ Anker,🎧 Kopfhörer,📁 Ordner," +
    "📌 Stecknadel").split(",")

data class Check(val user: String, val flow: String, val incoming: Boolean, val emoji: List<String>, val done: Boolean)

suspend fun Crypto.verifySelf() = io {
    val result = machine.requestSelfVerification(sasOnly) ?: error("Cross-Signing ist für dieses Konto nicht eingerichtet")
    send(result.request)
}

suspend fun Crypto.verifyUser(room: String, user: String) = io {
    machine.updateTrackedUsers(listOf(user))
    flush()
    val content = machine.verificationRequestContent(user, sasOnly) ?: error("Person hat kein Cross-Signing eingerichtet")
    val event = sendRoom(room, "m.room.message", JSONObject(content)).getString("event_id")
    machine.requestVerification(user, room, event, sasOnly) ?: error("Verifizierung nicht möglich")
    Unit
}

/** Liefert den offenen Vorgang und führt die automatischen Schritte aus. */
suspend fun Crypto.poll(users: List<String>, current: Check?, accepted: MutableSet<String>): Check? = io {
    if (current != null) {
        val sas = machine.getVerification(current.user, current.flow)?.asSas()
        if (sas?.isDone() == true) return@io current.copy(done = true)
    }
    for (user in users) for (request in machine.getVerificationRequests(user)) {
        if (request.isDone() || request.isCancelled()) continue
        val flow = request.flowId()
        var sas = machine.getVerification(user, flow)?.asSas()
        if (sas == null && request.isReady() && request.weStarted()) {
            request.startSasVerification()?.let { send(it.request); sas = it.sas }
        }
        val s = sas
        if (s != null && !s.weStarted() && accepted.add(flow)) s.accept()?.let { send(it) }
        val indices = sas?.getEmojiIndices()?.map { emojis[it] } ?: emptyList()
        return@io Check(user, flow, !request.weStarted() && !request.isReady() && sas == null, indices, false)
    }
    null
}

suspend fun Crypto.accept(check: Check) = io {
    machine.getVerificationRequest(check.user, check.flow)?.accept(sasOnly)?.let { send(it) }
    Unit
}

suspend fun Crypto.confirm(check: Check) = io {
    machine.getVerification(check.user, check.flow)?.asSas()?.confirm()?.let { result ->
        result.requests.forEach { send(it) }
        result.signatureRequest?.let { api("POST", "keys/signatures/upload", JSONObject(it.body)) }
    }
    Unit
}

suspend fun Crypto.cancel(check: Check) = io {
    val sas = machine.getVerification(check.user, check.flow)?.asSas()
    val out = if (sas != null) sas.cancel("m.user") else machine.getVerificationRequest(check.user, check.flow)?.cancel()
    out?.let { send(it) }
    Unit
}

@Composable
fun VerificationDialog(m: Matrix) {
    var check by remember { mutableStateOf<Check?>(null) }
    var confirmed by remember { mutableStateOf<String?>(null) }
    val accepted = remember { mutableSetOf<String>() }
    LaunchedEffect(Unit) {
        while (true) {
            if (check?.done != true) runCatching { check = m.crypto?.poll(listOf(m.me) + m.peers, check, accepted) }
            delay(1000)
        }
    }
    val c = check ?: return
    fun act(block: suspend Crypto.() -> Unit) = m.run { m.crypto?.block() }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(if (c.done) "Verifiziert" else "Verifizierung: ${c.user}") },
        text = {
            Text(when {
                c.done -> "Die Emojis stimmten überein."
                c.incoming -> "Möchte sich mit dir verifizieren."
                c.emoji.isEmpty() || confirmed == c.flow -> "Warte auf die Gegenseite …"
                else -> c.emoji.joinToString("\n") + "\n\nZeigt die Gegenseite genau diese Reihenfolge?"
            })
        },
        confirmButton = {
            if (c.done) TextButton({ check = null }) { Text("OK") }
            else if (c.incoming) TextButton({ act { accept(c) } }) { Text("Annehmen") }
            else if (c.emoji.isNotEmpty() && confirmed != c.flow)
                TextButton({ confirmed = c.flow; act { confirm(c) } }) { Text("Stimmt überein") }
        },
        dismissButton = { if (!c.done) TextButton({ act { cancel(c) }; check = null }) { Text("Abbrechen") } }
    )
}
