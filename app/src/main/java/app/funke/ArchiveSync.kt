package app.funke

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/** Der Speicher gehört zum Konto, nicht zur Anmeldung: nach dem Abmelden bleibt er erhalten. */
private fun Matrix.archiveName(): String =
    MessageDigest.getInstance("SHA-256").digest(me.toByteArray()).joinToString("") { "%02x".format(it) }

private fun Matrix.archiveDir() = File(getApplication<android.app.Application>().filesDir, "archive/${archiveName()}")

private fun Matrix.openArchive(): Archive? {
    val prefs = getApplication<android.app.Application>().getSharedPreferences("archive", 0)
    val name = archiveName()
    var saved = Vault.load(prefs, name)
    if (saved == null) {
        // Einen vorhandenen, gerade nicht lesbaren Schlüssel nie überschreiben.
        if (prefs.contains("v_$name")) {
            archiveStatus = "Der Schlüssel des Speichers ist nicht lesbar"
            return null
        }
        val fresh = Base64.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) }, Base64.NO_WRAP)
        Vault.save(prefs, name, fresh)
        saved = fresh
    }
    return Archive(archiveDir(), Base64.decode(saved, Base64.NO_WRAP))
}

/** Beim Start: Gespeichertes bleibt lesbar, auch wenn nichts Neues mehr dazukommt. */
fun Matrix.startArchive() {
    val on = Privacy.archive(getApplication())
    if (!loggedIn || (!on && !archiveDir().exists())) return
    val store = archive ?: openArchive() ?: return
    archive = store
    archiveJob?.cancel()
    archiveJob = viewModelScope.launch {
        if (on) fillArchive(store)
        else while (isActive) {
            // Selbstlöschendes verschwindet auch ohne eingeschaltetes Speichern.
            if (crypto != null) runCatching { care(store, rooms.keys.toList()) }
            delay(600_000)
        }
    }
}

/** Schaltet nur das Speichern um. Gelöscht wird hier nichts. */
fun Matrix.setArchive(on: Boolean) {
    archiveStatus = ""
    startArchive()
    // Was während der Pause kam, wird nachgeholt.
    if (on) archive?.let { store -> viewModelScope.launch(Dispatchers.IO) { store.restart() } }
}

/** Beendet die Nutzung; die Dateien werden nur mit [delete] entfernt. */
fun Matrix.closeArchive(delete: Boolean) {
    archiveJob?.cancel()
    archiveJob = null
    if (delete) {
        archive?.clear()
        archiveDir().deleteRecursively()
        getApplication<android.app.Application>().getSharedPreferences("archive", 0).edit().remove("v_${archiveName()}").apply()
    }
    archive = null
    archiveQueue.clear()
    archiveGaps.clear()
    archiveStatus = ""
}

/** Ausdrückliches Löschen eines Chats, den man verlassen hat. */
fun Matrix.deleteChat(room: String) {
    archive?.delete(room)
    rooms.remove(room)
}

/** Verlassene Chats bleiben wie bei WhatsApp stehen, sofern etwas gespeichert ist. */
fun Matrix.dropRoom(id: String) {
    val room = rooms[id] ?: return
    val store = archive
    if (!room.space && room.status.isEmpty() && store?.oldest(id) != null) {
        store.markLeft(id, title(room))
        rooms[id] = room.copy(left = true, invite = false, unread = 0, prev = null)
    } else rooms.remove(id)
}

/** Stellt verlassene Chats aus dem Speicher wieder in die Liste, etwa nach neuem Anmelden. */
suspend fun Matrix.restoreLeft() {
    val store = archive ?: return
    // Schon im Zwischenspeicher stehende bekommen nachträglich ihre Markierung.
    val cached = rooms.values.filter { it.left }.map { it.id to title(it) }
    val missing = withContext(Dispatchers.IO) {
        cached.forEach { (id, name) -> store.markLeft(id, name) }
        store.leftRooms().map { (id, name) -> Room(id, name, store.read(id).takeLast(100), left = true) }
    }
    missing.filter { it.id !in rooms }.forEach { rooms[it.id] = it }
}

/** Schreibt, was der Sync gerade gebracht hat. Bleibt bei einem Fehler für den nächsten Versuch liegen. */
suspend fun Matrix.flushArchive() {
    val store = archive ?: return
    val batches = archiveQueue.toList()
    val gaps = archiveGaps.toList()
    try {
        withContext(Dispatchers.IO) {
            gaps.forEach { (room, token) -> store.addGap(room, token) }
            batches.forEach { (room, msgs) -> store.add(room, msgs) }
        }
        if (Privacy.archive(getApplication())) batches.forEach { (room, msgs) -> wantPhotos(store, room, msgs) }
        repeat(minOf(batches.size, archiveQueue.size)) { archiveQueue.removeAt(0) }
        repeat(minOf(gaps.size, archiveGaps.size)) { archiveGaps.removeAt(0) }
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) { archiveStatus = "Speichern fehlgeschlagen: ${e.message}" }
}

/** Merkt Fotos zum Herunterladen vor. */
private fun Matrix.wantPhotos(store: Archive, room: String, msgs: List<Msg>) {
    msgs.filter { (it.type == "m.image" || it.type == "m.sticker") && it.url.isNotEmpty() && !store.hasMedia(room, it.url) }
        .forEach { if (room to it.url !in photos) photos.add(room to it.url) }
}

private fun Matrix.mayDownload() = Privacy.archiveMobile(getApplication()) || onWifi()

/** WLAN ohne Datenlimit; ein Handy-Hotspot zählt damit als mobile Daten. */
private fun Matrix.onWifi(): Boolean {
    val manager = getApplication<android.app.Application>().getSystemService(ConnectivityManager::class.java)
    val network = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
    return network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
        network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
}

/** Holt den Verlauf aller Chats, reihum eine Seite je Chat, damit Neues überall zuerst da ist. */
private suspend fun Matrix.fillArchive(store: Archive) {
    var lastCare = 0L
    var scanned = false
    photos.clear()
    while (currentCoroutineContext().isActive) {
        // Ohne Verschlüsselung würden alle alten Nachrichten unlesbar gespeichert.
        if (crypto == null) { delay(1000); continue }
        val open = rooms.values.filter { !it.invite && !it.space && it.status.isEmpty() && !it.left }.map { it.id }
        if (open.isEmpty()) { delay(2000); continue } // erster Sync läuft noch
        if (!scanned) {
            // Einmal je Start: Fotos zu bereits gespeicherten Nachrichten nachholen.
            open.forEach { id -> wantPhotos(store, id, withContext(Dispatchers.IO) { store.read(id) }) }
            scanned = true
        }
        var left = 0
        var failed = ""
        var waiting = false
        for (room in open) {
            try {
                val task = withContext(Dispatchers.IO) { store.tasks(room).firstOrNull() } ?: continue
                left++
                // Vor jeder Seite prüfen, damit beim Verlassen des WLANs sofort Schluss ist.
                if (!mayDownload()) { waiting = true; continue }
                archiveStatus = "Verlauf wird geladen …"
                val from = if (task.token.isEmpty()) "" else "&from=${Uri.encode(task.token)}"
                val res = call("GET", "rooms/${Uri.encode(room)}/messages?dir=b&limit=100$from")
                val page = withContext(Dispatchers.IO) {
                    val chunk = res.getJSONArray("chunk")
                    val msgs = (0 until chunk.length()).mapNotNull { parse(chunk.getJSONObject(it), room) }
                    val added = store.add(room, msgs)
                    val end = res.optString("end")
                    val done = end.isEmpty() || end == task.token || (task.stopAtKnown && msgs.isNotEmpty() && added == 0)
                    store.advance(room, task, if (done) null else task.copy(token = end))
                    msgs
                }
                wantPhotos(store, room, page)
                delay(300) // den Server nicht überrennen
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failed = e.message.orEmpty(); delay(5000) }
        }
        // Einige Fotos je Runde, damit der Text nicht warten muss.
        var fetched = 0
        while (photos.isNotEmpty() && fetched < 20 && mayDownload()) {
            val (room, url) = photos.removeAt(0)
            fetched++
            try {
                val bytes = download(url)
                if (bytes.size <= 25_000_000) withContext(Dispatchers.IO) { store.putMedia(room, url, bytes) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failed = e.message.orEmpty() } // beim nächsten Start erneut
        }
        if (left == 0 && photos.isNotEmpty()) {
            archiveStatus = if (mayDownload()) "Fotos werden geladen, noch ${photos.size}" else "Wartet auf WLAN, noch ${photos.size} Fotos"
            delay(if (fetched > 0) 300 else 10_000)
        } else if (left == 0) {
            if (System.currentTimeMillis() - lastCare > 600_000) {
                runCatching { care(store, open) }
                lastCare = System.currentTimeMillis()
            }
            val size = withContext(Dispatchers.IO) { store.bytes() }
            archiveStatus = "Vollständig gespeichert (${"%.1f".format(size / 1_000_000.0)} MB)"
            delay(15_000)
        } else if (waiting) {
            archiveStatus = "Wartet auf WLAN, noch $left Chats"
            delay(10_000)
        } else archiveStatus = "Verlauf wird geladen, noch $left Chats" + if (failed.isEmpty()) "" else " · $failed"
    }
}

/** Abgelaufenes entfernen und nachträglich entschlüsseln, falls Schlüssel dazugekommen sind. */
private suspend fun Matrix.care(store: Archive, open: List<String>) = withContext(Dispatchers.IO) {
    val context = getApplication<android.app.Application>()
    for (room in open) {
        ensureActive()
        Expiry.get(context, slot, room)?.let { (ms, since) ->
            store.remove(room) { it.time >= since && it.time + ms < System.currentTimeMillis() }
        }
        store.add(room, store.read(room).filter { it.raw.isNotEmpty() }.mapNotNull { parse(JSONObject(it.raw), room) })
    }
}

/** Gespeicherte Nachrichten eines Chats mit angewendeten Bearbeitungen, ohne Blockierte und Abgelaufenes. */
suspend fun Matrix.archived(room: String): List<Msg> {
    val store = archive ?: return emptyList()
    val expiry = Expiry.get(getApplication(), slot, room)
    val blocked = ignored
    return withContext(Dispatchers.IO) {
        visible(store.read(room)).map { it.first }.filter {
            it.sender !in blocked && (expiry == null || it.time < expiry.second || it.time + expiry.first > System.currentTimeMillis())
        }
    }
}

/** Holt alles ab einer Nachricht oder einem Datum aus dem Speicher in den Chat, ohne Netz. */
suspend fun Matrix.showFromArchive(room: String, event: String?, since: Long?): Boolean {
    val store = archive ?: return false
    val all = withContext(Dispatchers.IO) { store.read(room) }
    val from = since ?: all.firstOrNull { it.id == event }?.time ?: return false
    val current = rooms[room] ?: return false
    val merged = (current.msgs + all.filter { it.time >= from - 86_400_000L }).distinctBy { it.id }.sortedBy { it.time }
    if (merged.size == current.msgs.size) return false
    rooms[room] = current.copy(msgs = merged)
    return true
}
