package app.funke

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** HTTP und Verschlüsselung, die auch ohne geöffnete Oberfläche funktionieren. */
/** Behält die Antwort, etwa für die Sitzungskennung einer erneuten Anmeldung. */
internal class ApiError(message: String, val reply: JSONObject) : IllegalStateException(message)

internal object Sessions {
    private val open = HashMap<String, Crypto>()
    private val mutex = Mutex()

    suspend fun request(server: String, token: String?, method: String, path: String, body: JSONObject?, readTimeout: Int = 45000): JSONObject =
        withContext(Dispatchers.IO) {
            val c = URL("$server/_matrix/client" + if (path.startsWith("/")) path else "/v3/$path").openConnection() as HttpURLConnection
            try {
                c.requestMethod = method
                c.connectTimeout = 15000
                c.readTimeout = readTimeout
                token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
                if (body != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(body.toString().toByteArray()) }
                }
                val ok = c.responseCode in 200..299
                val text = (if (ok) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: "{}"
                if (!ok) {
                    val reply = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
                    throw ApiError(reply.optString("error").ifEmpty { "HTTP ${c.responseCode}" }, reply)
                }
                JSONObject(text)
            } finally { c.disconnect() }
        }

    fun api(context: Context, slot: String): Api = { method, path, body ->
        val prefs = context.getSharedPreferences("session$slot", 0)
        val token = Vault.load(prefs, "token") ?: error("Nicht angemeldet")
        request(prefs.getString("server", "")!!, token, method, path, body)
    }

    /** Pro Konto darf nur eine Instanz auf den Schlüsselspeicher zugreifen. */
    suspend fun crypto(context: Context, slot: String): Crypto = mutex.withLock {
        open[slot] ?: withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val prefs = app.getSharedPreferences("session$slot", 0)
            val api = api(app, slot)
            val device = prefs.getString("device", null)
                ?: api("GET", "account/whoami", null).getString("device_id").also { prefs.edit().putString("device", it).apply() }
            val dir = File(app.filesDir, "crypto$slot/$device")
            // Bestehende Speicher ohne Passwort bleiben lesbar, neue werden verschlüsselt.
            var pass = Vault.load(prefs, "pass")
            if (pass == null && !dir.exists()) pass = (UUID.randomUUID().toString() + UUID.randomUUID()).also { Vault.save(prefs, "pass", it) }
            dir.mkdirs()
            Crypto(prefs.getString("user", "")!!, device, dir.path, pass, api).also { open[slot] = it }
        }
    }

    suspend fun close(slot: String) = mutex.withLock { open.remove(slot)?.close() }
}
