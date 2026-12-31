package app.funke

import android.content.Context
import android.net.Uri
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.work.*
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import java.util.concurrent.TimeUnit

object Privacy {
    private fun prefs(c: Context) = c.getSharedPreferences("privacy", 0)
    fun on(c: Context, key: String) = prefs(c).getBoolean(key, true)
    fun set(c: Context, key: String, value: Boolean) = prefs(c).edit().putBoolean(key, value).apply()
    /** Anders als die übrigen Schalter ist dieser anfangs aus. */
    fun archive(c: Context) = prefs(c).getBoolean("archive", false)
    fun archiveMobile(c: Context) = prefs(c).getBoolean("archiveMobile", false)
    fun receipt(c: Context) = if (on(c, "receipts")) "m.read" else "m.read.private"
}

/** Frist je Chat als "Dauer,Beginn" in Millisekunden. Nur Nachrichten ab Beginn verfallen. */
object Expiry {
    const val TYPE = "app.funke.expiry"
    private fun prefs(c: Context) = c.getSharedPreferences("expiry", 0)

    fun get(c: Context, slot: String, room: String): Pair<Long, Long>? =
        prefs(c).getString("$slot|$room", null)?.split(',')?.let { it[0].toLong() to it[1].toLong() }

    fun set(c: Context, slot: String, room: String, content: JSONObject) {
        val ms = content.optLong("ms")
        prefs(c).edit().apply {
            if (ms > 0) putString("$slot|$room", "$ms,${content.optLong("since")}") else remove("$slot|$room")
        }.apply()
    }

    /** Löscht die eigenen abgelaufenen Nachrichten auf dem Server. */
    suspend fun sweep(c: Context, slot: String) {
        val me = c.getSharedPreferences("session$slot", 0).getString("user", "").orEmpty()
        val rooms = prefs(c).all.keys.filter { it.startsWith("$slot|") }.map { it.substringAfter('|') }
        val api = Sessions.api(c, slot)
        val filter = Uri.encode(JSONObject().put("senders", JSONArray().put(me)).toString())
        for (room in rooms) runCatching {
            val (ms, since) = get(c, slot, room) ?: return@runCatching
            val path = "rooms/${Uri.encode(room)}"
            var from = ""
            var page = 0
            while (page++ < 10) {
                val res = api("GET", "$path/messages?dir=b&limit=100&filter=$filter$from", null)
                val chunk = res.getJSONArray("chunk")
                for (i in 0 until chunk.length()) {
                    val e = chunk.getJSONObject(i)
                    val time = e.optLong("origin_server_ts")
                    val message = e.optString("type") in listOf("m.room.message", "m.room.encrypted", "m.sticker",
                        "m.poll.start", "org.matrix.msc3381.poll.start")
                    val gone = e.optJSONObject("unsigned")?.has("redacted_because") == true
                    if (message && !gone && !e.has("state_key") && time >= since && time + ms < System.currentTimeMillis())
                        api("PUT", "$path/redact/${Uri.encode(e.getString("event_id"))}/${UUID.randomUUID()}", JSONObject())
                }
                val end = res.optString("end")
                if (end.isEmpty() || chunk.length() == 0 || chunk.getJSONObject(chunk.length() - 1).optLong("origin_server_ts") < since) break
                from = "&from=${Uri.encode(end)}"
            }
        }
    }

    fun schedule(c: Context) {
        WorkManager.getInstance(c).enqueueUniquePeriodicWork("sweep", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<Sweeper>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
    }
}

class Sweeper(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        slots(applicationContext).forEach { runCatching { Expiry.sweep(applicationContext, it) } }
        return Result.success()
    }
}

@Composable
fun ExpiryRow(m: Matrix, room: Room) {
    val context = LocalContext.current
    var ms by remember { mutableLongStateOf(Expiry.get(context, m.slot, room.id)?.first ?: 0L) }
    val day = 86_400_000L
    val options = listOf(0L to "Aus", day to "24 Stunden", 7 * day to "7 Tage", 90 * day to "90 Tage")
    val index = options.indexOfFirst { it.first == ms }.coerceAtLeast(0)
    TextButton({
        val next = options[(index + 1) % options.size].first
        m.run {
            val content = JSONObject().put("ms", next).put("since", System.currentTimeMillis())
            m.call("PUT", "rooms/${Uri.encode(room.id)}/state/${Expiry.TYPE}", content)
            Expiry.set(context, m.slot, room.id, content)
            ms = next
        }
    }) { Text("Selbstlöschende Nachrichten: ${options[index].second}") }
}

/** "online" oder "zuletzt online", nur in Chats mit genau einer anderen Person. */
@Composable
fun PresenceLine(m: Matrix, room: String) {
    val status by produceState("", room) {
        val joined = runCatching { m.call("GET", "rooms/${Uri.encode(room)}/joined_members").getJSONObject("joined") }.getOrNull()
        val other = joined?.keys()?.asSequence()?.filter { it != m.me }?.toList()?.singleOrNull() ?: return@produceState
        while (true) {
            value = runCatching {
                val p = m.call("GET", "presence/${Uri.encode(other)}/status")
                if (p.optString("presence") == "online" || p.optBoolean("currently_active")) "online"
                else if (p.has("last_active_ago")) "zuletzt online " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                    .format(Date(System.currentTimeMillis() - p.getLong("last_active_ago")))
                else ""
            }.getOrDefault("")
            delay(30_000)
        }
    }
    if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.labelMedium)
}
