@file:OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package app.funke

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Date
import java.util.UUID

private const val POLL = "org.matrix.msc3381.poll"

/* ---------- Umfragen ---------- */

/** Liest Umfragen im stabilen und im von Element genutzten unstabilen Format. */
fun parsePoll(content: JSONObject): JSONObject? {
    val poll = content.optJSONObject("$POLL.start") ?: content.optJSONObject("m.poll") ?: return null
    fun text(o: JSONObject) = o.optString("org.matrix.msc1767.text").ifEmpty {
        o.optJSONArray("m.text")?.optJSONObject(0)?.optString("body") ?: o.optString("body")
    }
    val answers = poll.optJSONArray("answers") ?: return null
    return JSONObject().put("q", text(poll.getJSONObject("question"))).put("max", poll.optInt("max_selections", 1))
        .put("stable", content.has("m.poll"))
        .put("a", JSONArray((0 until minOf(answers.length(), 20)).map { answers.getJSONObject(it) }
            .map { JSONArray(listOf(it.optString("id").ifEmpty { it.optString("m.id") }, text(it))) }))
}

fun Matrix.createPoll(room: String, question: String, answers: List<String>, multiple: Boolean = false) = run {
    val list = JSONArray(answers.mapIndexed { i, a -> JSONObject().put("id", "a$i").put("org.matrix.msc1767.text", a) })
    val fallback = question + answers.mapIndexed { i, a -> "\n${i + 1}. $a" }.joinToString("")
    queue(room, "📊 $question", JSONObject().put("org.matrix.msc1767.text", fallback).put("$POLL.start", JSONObject()
        .put("question", JSONObject().put("org.matrix.msc1767.text", question))
        .put("kind", "$POLL.disclosed").put("max_selections", if (multiple) answers.size else 1).put("answers", list)), "$POLL.start")
}

private fun reference(id: String) = JSONObject().put("rel_type", "m.reference").put("event_id", id)

@Composable
fun PollView(m: Matrix, room: Room, msg: Msg) {
    val poll = remember(msg.data) { JSONObject(msg.data) }
    val related = room.msgs.filter { it.ref == msg.id }
    val gone = room.msgs.filter { it.type == "redaction" }.map { it.ref }.toSet()
    val end = related.firstOrNull { it.type == "pollend" && it.sender == msg.sender }?.time
    val votes = related.filter { it.type == "vote" && it.id !in gone && (end == null || it.time <= end) }
        .sortedBy { it.time }.associate { it.sender to it.body.split(",") }
    val answers = poll.getJSONArray("a")
    val ids = (0 until answers.length()).map { answers.getJSONArray(it).getString(0) }
    val max = poll.optInt("max", 1).coerceAtLeast(1)
    // Nur die je Person letzte Stimme zählt; zurückgezogene Stimmen fallen heraus.
    val chosen = votes.mapValues { (_, v) -> v.filter { it in ids }.distinct().take(max) }.filterValues { it.isNotEmpty() }
    Column {
        Text("📊 " + poll.getString("q"), style = MaterialTheme.typography.titleMedium)
        if (max > 1) Text("Mehrere Antworten möglich", style = MaterialTheme.typography.labelSmall)
        for (i in 0 until answers.length()) {
            val id = ids[i]
            val count = chosen.values.count { id in it }
            val mine = chosen[m.me].orEmpty()
            Row(Modifier.fillMaxWidth().clickable(enabled = end == null) {
                val stable = poll.optBoolean("stable")
                val c = JSONObject().put("m.relates_to", reference(msg.id))
                val next = JSONArray(if (max == 1) listOf(id) else if (id in mine) mine - id else (mine + id).takeLast(max))
                if (stable) c.put("m.selections", next)
                else c.put("$POLL.response", JSONObject().put("answers", next))
                m.run { m.post(room.id, c, if (stable) "m.poll.response" else "$POLL.response") }
            }, verticalAlignment = Alignment.CenterVertically) {
                if (max > 1) Checkbox(id in mine, null) else RadioButton(id in mine, null)
                Text(answers.getJSONArray(i).getString(1), Modifier.weight(1f).padding(8.dp))
                Text("$count")
            }
            LinearProgressIndicator({ if (chosen.isEmpty()) 0f else count.toFloat() / chosen.size }, Modifier.fillMaxWidth())
        }
        if (end != null) Text("Beendet", style = MaterialTheme.typography.labelSmall)
        else if (msg.sender == m.me) TextButton({
            val stable = poll.optBoolean("stable")
            val c = JSONObject().put("m.relates_to", reference(msg.id)).put("org.matrix.msc1767.text", "Umfrage beendet")
            if (!stable) c.put("$POLL.end", JSONObject())
            m.run { m.post(room.id, c, if (stable) "m.poll.end" else "$POLL.end") }
        }) { Text("Umfrage beenden") }
    }
}

@Composable
private fun PollDialog(m: Matrix, room: String, close: () -> Unit) {
    var question by remember { mutableStateOf("") }
    var answers by remember { mutableStateOf(listOf("", "")) }
    var multiple by remember { mutableStateOf(false) }
    val filled = answers.map { it.trim() }.filter { it.isNotEmpty() }
    AlertDialog(onDismissRequest = close, title = { Text("Neue Umfrage") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(question, { question = it }, label = { Text("Frage") })
                answers.forEachIndexed { i, a ->
                    OutlinedTextField(a, { v -> answers = answers.toMutableList().also { it[i] = v } }, label = { Text("Antwort ${i + 1}") })
                }
                if (answers.size < 10) TextButton({ answers = answers + "" }) { Text("Antwort hinzufügen") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(multiple, { multiple = it }); Text("Mehrere Antworten erlauben")
                }
            }
        },
        confirmButton = { TextButton({ m.createPoll(room, question.trim(), filled, multiple); close() },
            enabled = question.isNotBlank() && filled.size >= 2) { Text("Senden") } },
        dismissButton = { TextButton(close) { Text("Abbrechen") } })
}

/* ---------- Standort ---------- */

@Composable
fun LocationView(msg: Msg) {
    val context = LocalContext.current
    TextButton({
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(msg.data))) }
    }, enabled = msg.data.startsWith("geo:")) { Text("📍 Standort in Karten öffnen") }
}

@Composable
private fun LocationDialog(m: Matrix, room: String, close: () -> Unit) {
    val context = LocalContext.current
    var place by remember { mutableStateOf<Location?>(null) }
    var failed by remember { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it.values.any { ok -> ok }) allowed = true else failed = true
    }
    DisposableEffect(allowed) {
        val cancel = CancellationSignal()
        val service = context.getSystemService(LocationManager::class.java)
        // Ältere Android-Versionen verlangen alle Methoden.
        val listener = object : android.location.LocationListener {
            override fun onLocationChanged(l: Location) { place = l }
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(p: String?, status: Int, extras: android.os.Bundle?) {}
            override fun onProviderEnabled(p: String) {}
            override fun onProviderDisabled(p: String) {}
        }
        if (!allowed) permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
        else runCatching {
            val enabled = service.getProviders(true)
            val provider = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).first { it in enabled }
            if (Build.VERSION.SDK_INT >= 30) service.getCurrentLocation(provider, cancel, context.mainExecutor) {
                if (it == null) failed = true else place = it
            } else @Suppress("DEPRECATION") service.requestSingleUpdate(provider, listener, Looper.getMainLooper())
        }.onFailure { failed = true }
        onDispose { cancel.cancel(); runCatching { service.removeUpdates(listener) } }
    }
    AlertDialog(onDismissRequest = close, title = { Text("Standort senden") },
        text = { Text(place?.let { "Genauigkeit etwa ${it.accuracy.toInt()} m" }
            ?: if (failed) "Standort nicht verfügbar. Prüfe Berechtigung und Ortungsdienst." else "Standort wird gesucht …") },
        confirmButton = { TextButton({
            val p = place!!
            m.run { m.queue(room, "📍 Standort", JSONObject().put("msgtype", "m.location").put("body", "Standort")
                .put("geo_uri", "geo:${p.latitude},${p.longitude};u=${p.accuracy.toInt()}")) }
            close()
        }, enabled = place != null) { Text("Senden") } },
        dismissButton = { TextButton(close) { Text("Abbrechen") } })
}

/* ---------- Sticker ---------- */

@Composable
private fun StickerDialog(m: Matrix, room: String, create: () -> Unit, close: () -> Unit) {
    val encrypted = m.rooms[room]?.encrypted ?: return
    // Schlüssel verschlüsselter Sticker nie in offene Räume senden.
    val known = m.rooms.values.flatMap { it.msgs }.filter { it.type == "m.sticker" && it.url.isNotEmpty() }
        .filter { encrypted || !it.url.startsWith("{") }.distinctBy { it.url }.takeLast(30)
    AlertDialog(onDismissRequest = close, title = { Text("Sticker") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                if (known.isEmpty()) item { Text("Noch keine Sticker empfangen oder gesendet.") }
                items(known) { s ->
                    val send: () -> Unit = { m.forward(room, listOf(s)); close() }
                    Box(Modifier.size(120.dp)) { Picture(m, s.url, send, {}) }
                }
            }
        },
        confirmButton = { TextButton(create) { Text("Aus Bild erstellen") } },
        dismissButton = { TextButton(close) { Text("Schließen") } })
}

/* ---------- Geplante Nachrichten ---------- */

data class Scheduled(val id: String, val room: String, val time: Long, val text: String)

fun loadScheduled(saved: String?): List<Scheduled> = runCatching {
    val a = JSONArray(saved ?: "[]")
    (0 until a.length()).map { a.getJSONArray(it) }.map { Scheduled(it.getString(0), it.getString(1), it.getLong(2), it.getString(3)) }
}.getOrDefault(emptyList())

fun saveScheduled(list: List<Scheduled>) = JSONArray(list.map { JSONArray(listOf(it.id, it.room, it.time, it.text)) }).toString()

private const val DELAYED = "/unstable/org.matrix.msc4140"

fun Matrix.schedule(room: String, text: String, time: Long, mentions: Map<String, String>, done: () -> Unit) = run {
    // Erst fragen: ein Server ohne Unterstützung würde die Nachricht sofort senden.
    val features = call("GET", "/versions").optJSONObject("unstable_features")
    require(features?.optBoolean("org.matrix.msc4140") == true) { "Dein Server unterstützt keine geplanten Nachrichten" }
    val (type, content) = prepare(room, textContent(text, "", mentions), "m.room.message")
    val delay = time - System.currentTimeMillis()
    require(delay > 0) { "Der Zeitpunkt liegt in der Vergangenheit" }
    val txn = UUID.randomUUID().toString()
    val res = try {
        call("PUT", "$DELAYED/rooms/${Uri.encode(room)}/delayed_event/$type/$txn",
            JSONObject().put("delay_ms", delay).put("content", content))
    } catch (e: IllegalStateException) {
        if (e.message?.contains("unrecognized", true) != true) throw e
        call("PUT", "rooms/${Uri.encode(room)}/send/$type/$txn?org.matrix.msc4140.delay=$delay", content)
    }
    setSchedule(scheduled + Scheduled(res.getString("delay_id"), room, time, text))
    done()
}

fun Matrix.unschedule(item: Scheduled) = run {
    val path = "$DELAYED/delayed_events/${Uri.encode(item.id)}"
    try { call("POST", "$path/cancel", JSONObject()) }
    catch (e: IllegalStateException) {
        if (e.message?.contains("unrecognized", true) != true) throw e
        call("POST", path, JSONObject().put("action", "cancel"))
    }
    setSchedule(scheduled - item)
}

/* ---------- Anhang-Menü ---------- */

@Composable
fun AttachMenu(m: Matrix, room: String, text: String, mentions: Map<String, String>, sent: () -> Unit) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf(emptyList<Uri>()) }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) {
        if (it.size > 10) m.error = "Höchstens 10 Dateien auf einmal"
        chosen = it.take(10)
    }
    val sticker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) {
        it?.let { f -> m.run { m.queueFile(room, f, compress = true, sticker = true) } }
    }

    fun plan() {
        val now = Calendar.getInstance()
        DatePickerDialog(context, { _, y, mo, d ->
            TimePickerDialog(context, { _, h, min ->
                val at = Calendar.getInstance().apply { set(y, mo, d, h, min, 0) }.timeInMillis
                m.schedule(room, text.trim(), at, mentions, sent)
            }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), DateFormat.is24HourFormat(context)).show()
        }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH))
            .apply { datePicker.minDate = now.timeInMillis - 1000 }.show()
    }

    val more = extraActions(m, room)
    if (chosen.isNotEmpty()) SendPreview(m, room, chosen) { chosen = emptyList() }
    Box {
        IconButton({ menu = true }) { Icon(Icons.Filled.Add, "Anhang") }
        DropdownMenu(menu, { menu = false }) {
            @Composable fun entry(label: String, enabled: Boolean = true, click: () -> Unit) =
                DropdownMenuItem({ Text(label) }, { menu = false; click() }, enabled = enabled)
            entry("📄 Datei") { file.launch("*/*") }
            more.forEach { (label, action) -> entry(label, click = action) }
            entry("📊 Umfrage") { dialog = "poll" }
            entry("📍 Standort") { dialog = "location" }
            entry("🙂 Sticker") { dialog = "sticker" }
            entry("GIF") { file.launch("image/gif") }
            entry("🕒 Text später senden", text.isNotBlank()) { plan() }
        }
    }
    if (dialog == "poll") PollDialog(m, room) { dialog = "" }
    if (dialog == "location") LocationDialog(m, room) { dialog = "" }
    if (dialog == "sticker") StickerDialog(m, room, { dialog = ""; sticker.launch("image/*") }) { dialog = "" }
}

@Composable
fun ScheduledBar(m: Matrix, room: String) {
    var open by remember { mutableStateOf(false) }
    val list = m.scheduled.filter { it.room == room && it.time > System.currentTimeMillis() }.sortedBy { it.time }
    if (list.isEmpty()) return
    val context = LocalContext.current
    TextButton({ open = true }) { Text("🕒 ${list.size} geplant") }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text("Geplante Nachrichten") },
        text = {
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(list) { s ->
                    val at = Date(s.time)
                    Text("${DateFormat.getDateFormat(context).format(at)} ${DateFormat.getTimeFormat(context).format(at)}\n${s.text}")
                    TextButton({ m.unschedule(s) }) { Text("Abbrechen") }
                }
            }
        },
        confirmButton = { TextButton({ open = false }) { Text("Schließen") } })
}
