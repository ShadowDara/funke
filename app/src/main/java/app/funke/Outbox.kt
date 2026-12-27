package app.funke

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Wartende Nachricht. Bei Anhängen beschreibt content die Datei unter file. */
data class Pending(val txn: String, val room: String, val label: String, val content: String,
                   val kind: String = "m.room.message", val file: String = "", val failed: String = "")

private const val LIMIT = 20_000_000L

fun loadOutbox(file: File): List<Pending> = runCatching {
    val a = JSONArray(String(Vault.open(file.readBytes())))
    (0 until a.length()).map { a.getJSONArray(it) }.map {
        Pending(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5), it.getString(6))
    }
}.getOrDefault(emptyList())

fun saveOutbox(file: File, list: List<Pending>) {
    val a = JSONArray(list.map { JSONArray(listOf(it.txn, it.room, it.label, it.content, it.kind, it.file, it.failed)) })
    val tmp = File(file.path + ".tmp")
    tmp.writeBytes(Vault.seal(a.toString().toByteArray()))
    tmp.renameTo(file)
}

fun Matrix.queue(room: String, label: String, content: JSONObject, kind: String = "m.room.message") =
    enqueue(Pending(UUID.randomUUID().toString(), room, label, content.toString(), kind))

/** Kopiert (und verkleinert) die Datei sofort, denn die Leserechte auf fremde Adressen verfallen. */
suspend fun Matrix.queueFile(room: String, uri: Uri, voice: String? = null, duration: Long = 0,
                             caption: String = "", compress: Boolean = false, sticker: Boolean = false, wave: List<Int> = emptyList()) {
    val app = getApplication<android.app.Application>()
    val txn = UUID.randomUUID().toString()
    val target = File(File(app.filesDir, "outbox$slot").apply { mkdirs() }, txn)
    val meta = withContext(Dispatchers.IO) {
        val cr = app.contentResolver
        var mime = voice ?: cr.getType(uri) ?: "application/octet-stream"
        var name = if (voice != null) "Sprachnachricht" + (if (voice == "audio/ogg") ".ogg" else ".m4a")
            else cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Datei"
        try {
            if (compress && Build.VERSION.SDK_INT >= 28 && mime.startsWith("image/") && mime != "image/gif") {
                val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(cr, uri)) { d, info, _ ->
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val scale = minOf(1f, 1600f / maxOf(info.size.width, info.size.height))
                    d.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
                }
                target.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                mime = "image/jpeg"
                name = name.substringBeforeLast('.') + ".jpg"
            } else cr.openInputStream(uri)!!.use { input ->
                target.outputStream().use { out ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= LIMIT) { "Datei ist größer als 20 MB" }
                        out.write(buffer, 0, n)
                    }
                }
            }
        } catch (e: Exception) { target.delete(); throw e }
        JSONObject().put("mime", mime).put("name", name).put("caption", caption)
            .put("voice", voice != null).put("duration", duration).put("sticker", sticker)
            .put("wave", org.json.JSONArray(wave))
    }
    val label = meta.optString("caption").ifEmpty { meta.getString("name") }
    enqueue(Pending(txn, room, "📎 $label", meta.toString(), file = target.path))
}

fun Matrix.enqueue(item: Pending) {
    outbox.add(item)
    persistOutbox()
    pump()
}

fun Matrix.retry(item: Pending) {
    val i = outbox.indexOf(item)
    if (i >= 0) outbox[i] = item.copy(failed = "")
    persistOutbox()
    pump()
}

fun Matrix.discard(item: Pending) {
    outbox.remove(item)
    if (item.file.isNotEmpty()) File(item.file).delete()
    persistOutbox()
}

/** Sendet der Reihe nach. Netzfehler werden wiederholt, Ablehnungen bleiben als Fehler stehen. */
fun Matrix.pump() {
    if (sending?.isActive == true) return
    sending = viewModelScope.launch {
        while (isActive) {
            val item = outbox.firstOrNull { it.failed.isEmpty() && rooms[it.room]?.invite == false }
            if (item == null) {
                if (outbox.none { it.failed.isEmpty() }) break
                delay(3000)
                continue
            }
            try {
                if (item.file.isEmpty()) post(item.room, JSONObject(item.content), item.kind, item.txn)
                else sendFile(item.room, File(item.file), JSONObject(item.content), item.txn)
                discard(item)
            } catch (e: CancellationException) { throw e }
            catch (e: java.io.IOException) { delay(10000) }
            catch (e: Exception) {
                val text = e.message ?: "Fehler"
                if (text.startsWith("HTTP 5") || text.contains("Too Many", true)) delay(10000)
                else {
                    val i = outbox.indexOf(item)
                    if (i >= 0) outbox[i] = item.copy(failed = text)
                    persistOutbox()
                }
            }
        }
    }
}
