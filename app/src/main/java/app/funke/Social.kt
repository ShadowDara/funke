package app.funke

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

private const val DAY = 86_400_000L

private suspend fun Matrix.createStatusRoom() {
    fun state(type: String, content: JSONObject) = JSONObject().put("type", type).put("state_key", "").put("content", content)
    call("POST", "createRoom", JSONObject().put("name", "Status von ${name(me)}").put("preset", "private_chat")
        .put("creation_content", JSONObject().put("type", "app.funke.status").put("app.funke.owner", me))
        .put("power_level_content_override", JSONObject().put("events_default", 50).put("invite", 50))
        .put("initial_state", JSONArray()
            .put(state("m.room.encryption", JSONObject().put("algorithm", "m.megolm.v1.aes-sha2")))
            .put(state(Expiry.TYPE, JSONObject().put("ms", DAY).put("since", System.currentTimeMillis())))))
}

@Composable
fun StatusDialog(m: Matrix, close: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var inviting by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    val all = m.rooms.values.filter { it.status.isNotEmpty() && !it.invite }
    val own = all.firstOrNull { it.status == m.me }
    var chosen by remember { mutableStateOf<android.net.Uri?>(null) }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { chosen = it }
    val picked = chosen
    if (picked != null && own != null) SendPreview(m, own.id, listOf(picked)) { chosen = null }
    AlertDialog(onDismissRequest = close, title = { Text("Status") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                m.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (own == null) TextButton({ creating = true; m.run { m.createStatusRoom() } }, enabled = !creating) { Text("Status einrichten") }
                else {
                    OutlinedTextField(text, { text = it }, label = { Text("Mein Status") })
                    Row {
                        TextButton({
                            val value = text.trim(); text = ""
                            m.run { m.post(own.id, textContent(value, "", emptyMap())) }
                        }, enabled = text.isNotBlank()) { Text("Posten") }
                        TextButton({ photo.launch("image/*") }) { Text("Foto") }
                        TextButton({ inviting = true }) { Text("Kontakt einladen") }
                    }
                    // Anders als bei WhatsApp sehen sich die Eingeladenen in der Mitgliederliste.
                    Text("Eingeladene sehen sich gegenseitig.", style = MaterialTheme.typography.labelSmall)
                }
                all.forEach { room ->
                    val posts = visible(room.msgs).map { it.first }.filter {
                        it.sender == room.status && it.time > System.currentTimeMillis() - DAY && it.type.startsWith("m.")
                    }
                    if (posts.isNotEmpty()) Text(m.name(room.status), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
                    posts.forEach {
                        if (it.type == "m.image" && it.url.isNotEmpty()) Picture(m, it.url, {}) {} else Text(it.body)
                        Text(time(it.time), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Schließen") } })
    if (inviting && own != null) PickDialog("Einladen",
        m.profiles.keys.filter { it != m.me }.map { it to m.name(it) },
        { inviting = false; m.invite(own.id, it) }) { inviting = false }
}

@Composable
fun DiscoverDialog(m: Matrix, close: () -> Unit) {
    var term by remember { mutableStateOf("") }
    var server by remember { mutableStateOf("") }
    var found by remember { mutableStateOf(emptyList<JSONObject>()) }
    AlertDialog(onDismissRequest = close, title = { Text("Öffentliche Gruppen") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                m.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                OutlinedTextField(term, { term = it }, label = { Text("Suchbegriff") }, singleLine = true)
                OutlinedTextField(server, { server = it }, label = { Text("Server (leer = eigener)") }, singleLine = true)
                TextButton({ m.run {
                    val query = if (server.isBlank()) "" else "?server=${Uri.encode(server.trim())}"
                    val chunk = m.call("POST", "publicRooms$query", JSONObject().put("limit", 30)
                        .put("filter", JSONObject().put("generic_search_term", term.trim()))).getJSONArray("chunk")
                    found = (0 until chunk.length()).map { chunk.getJSONObject(it) }
                } }) { Text("Suchen") }
                found.forEach { r ->
                    val id = r.getString("room_id")
                    Text("${r.optString("name", id)} (${r.optInt("num_joined_members")})", Modifier.padding(top = 8.dp))
                    Text(r.optString("topic"), maxLines = 2, style = MaterialTheme.typography.bodySmall)
                    if (m.rooms[id]?.invite == false) Text("Schon beigetreten")
                    else TextButton({
                        val via = server.trim().ifEmpty { m.me.substringAfter(':') }
                        m.join(r.optString("canonical_alias").ifEmpty { "$id?via=$via" })
                    }) { Text("Beitreten") }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Schließen") } })
}

/** Live-Standort: eine Nachricht, die laufend bearbeitet wird. Läuft nur, solange Funke lebt. */
@android.annotation.SuppressLint("MissingPermission")
fun Matrix.shareLive(room: String) {
    live?.cancel()
    live = viewModelScope.launch {
        val service = getApplication<android.app.Application>().getSystemService(LocationManager::class.java)
        var place: Location? = null
        val listener = object : android.location.LocationListener {
            override fun onLocationChanged(l: Location) { place = l }
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(p: String?, status: Int, extras: android.os.Bundle?) {}
            override fun onProviderEnabled(p: String) {}
            override fun onProviderDisabled(p: String) {}
        }
        liveRoom = room
        try {
            val provider = listOf("fused", LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .first { it in service.getProviders(true) }
            service.requestLocationUpdates(provider, 15_000L, 10f, listener, Looper.getMainLooper())
            var event = ""
            var sent: Location? = null
            val end = System.currentTimeMillis() + 15 * 60_000
            while (System.currentTimeMillis() < end) {
                val now = place
                if (now != null && now !== sent) runCatching {
                    fun content() = JSONObject().put("msgtype", "m.location").put("body", "Live-Standort")
                        .put("geo_uri", "geo:${now.latitude},${now.longitude}")
                    val plain = content()
                    if (event.isNotEmpty()) plain.put("m.new_content", content())
                        .put("m.relates_to", JSONObject().put("rel_type", "m.replace").put("event_id", event))
                    val (type, body) = prepare(room, plain, "m.room.message")
                    val id = call("PUT", "rooms/${Uri.encode(room)}/send/$type/${UUID.randomUUID()}", body).getString("event_id")
                    if (event.isEmpty()) event = id
                    sent = now
                }
                delay(15_000)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { error = "Standort nicht verfügbar" }
        finally { service.removeUpdates(listener); liveRoom = "" }
    }
}

/** Liefert die Aktionen für das Anhang-Menü: Videonachricht, Live-Standort, Kontakt. */
@Composable
fun extraActions(m: Matrix, room: String): List<Pair<String, () -> Unit>> {
    val context = LocalContext.current
    var file by remember { mutableStateOf<String?>(null) }
    var contacts by remember { mutableStateOf(false) }
    fun uri(f: File) = FileProvider.getUriForFile(context, "app.funke.files", f)
    val video = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val f = file?.let(::File) ?: return@rememberLauncherForActivityResult
        if (f.length() > 0) m.run { m.queueFile(room, uri(f)); f.delete() } else f.delete()
    }
    fun record() {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val f = File(dir, "Videonachricht-${System.currentTimeMillis()}.mp4")
        file = f.path
        runCatching {
            video.launch(Intent(MediaStore.ACTION_VIDEO_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri(f))
                .putExtra(MediaStore.EXTRA_DURATION_LIMIT, 60).putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 0)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        }.onFailure { m.error = "Keine Kamera-App gefunden" }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) record() }
    val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) m.shareLive(room) }
    if (contacts) PickDialog("Kontakt senden", m.profiles.keys.filter { it != m.me }.map { it to "${m.name(it)} ($it)" }, { user ->
        contacts = false
        m.send(room, "👤 ${m.name(user)}\nhttps://matrix.to/#/$user")
    }) { contacts = false }
    return listOf(
        "🎥 Videonachricht" to {
            if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) record()
            else camera.launch(Manifest.permission.CAMERA)
        },
        "📡 Live-Standort (15 Min.)" to {
            if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) m.shareLive(room)
            else location.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
        },
        "👤 Kontakt" to { contacts = true })
}
