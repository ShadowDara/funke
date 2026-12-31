package app.funke

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

data class Msg(val id: String, val sender: String, val body: String, val time: Long, val type: String = "m.text", val url: String = "", val raw: String = "", val ref: String = "", val data: String = "", val thread: String = "")
val textTypes = setOf("m.text", "m.notice", "m.emote")

data class Room(val id: String, val name: String = "", val msgs: List<Msg> = emptyList(), val unread: Int = 0,
    val encrypted: Boolean = false, val invite: Boolean = false, val prev: String? = null,
    val reads: Map<String, String> = emptyMap(),
    val tags: Set<String> = emptySet(), val pinned: List<String> = emptyList(), val space: Boolean = false, val status: String = "",
    val successor: String = "", val left: Boolean = false) { // Nachfolgeraum als "!id?via=server"
    val title get() = name.ifBlank { "Chat" }
}

class Matrix(app: Application, val slot: String) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("session$slot", 0)
    private var server = prefs.getString("server", "")!!
    private var token by mutableStateOf(Vault.load(prefs, "token"))
    var me = prefs.getString("user", "")!!; private set
    val loggedIn get() = token != null
    val rooms = mutableStateMapOf<String, Room>()
    var error by mutableStateOf<String?>(null)
    private val outboxFile get() = java.io.File(getApplication<Application>().filesDir, "queue$slot")
    val outbox = mutableStateListOf<Pending>().apply { addAll(loadOutbox(java.io.File(app.filesDir, "queue$slot"))) }
    internal var sending: Job? = null
    val rules = mutableStateMapOf<String, Rules>()
    var live: Job? = null
    var liveRoom by mutableStateOf("")
    val drafts = mutableStateMapOf<String, String>().apply {
        prefs.getString("drafts", null)?.let { JSONObject(it) }?.let { o -> o.keys().forEach { put(it, o.getString(it)) } }
    }
    val marks = mutableStateMapOf<String, Boolean>().apply { prefs.getStringSet("marks", emptySet())!!.forEach { put(it, true) } }
    fun storeDraft(room: String, text: String) {
        if (text.isEmpty()) drafts.remove(room) else drafts[room] = text
        prefs.edit().putString("drafts", JSONObject(drafts.toMap()).toString()).apply()
    }
    fun storeMark(room: String, unread: Boolean) {
        if (unread) marks[room] = true else marks.remove(room)
        prefs.edit().putStringSet("marks", marks.keys.toSet()).apply()
    }
    var ignored by mutableStateOf(prefs.getStringSet("ignored", emptySet())!!.toSet()); private set
    fun saveIgnored(users: Set<String>) { ignored = users; prefs.edit().putStringSet("ignored", users).apply() }
    fun persistOutbox() = saveOutbox(outboxFile, outbox.toList())

    internal val session get() = prefs
    var archive by mutableStateOf<Archive?>(null); internal set
    var archiveStatus by mutableStateOf(""); internal set
    internal var archiveJob: Job? = null
    internal val archiveQueue = mutableListOf<Pair<String, List<Msg>>>()
    internal val archiveGaps = mutableListOf<Pair<String, String>>()
    internal val photos = mutableListOf<Pair<String, String>>() // Raum und Verweis, noch zu laden

    var direct by mutableStateOf(prefs.getStringSet("direct", emptySet())!!.toSet()); private set
    fun saveDirect(rooms: Set<String>) { direct = rooms; prefs.edit().putStringSet("direct", rooms).apply() }
    /** Weder als Direktchat vermerkt noch ein namenloser Raum zu zweit. */
    fun isGroup(id: String) = id !in direct && id !in titles

    val profiles = mutableStateMapOf<String, Pair<String, String>>() // Kennung -> (Name, Bild)
    val avatars = mutableStateMapOf<String, String>()
    private val titles = mutableStateMapOf<String, String>()
    private val loaded = mutableSetOf<String>()
    fun name(user: String) = profiles[user]?.first?.ifBlank { null } ?: user.substringBefore(':').removePrefix("@")
    fun title(room: Room) = titles[room.id] ?: room.title

    /** Lädt Namen und Bilder eines Raums, einmal pro App-Start. */
    fun loadRoom(id: String) {
        if (!loaded.add(id)) return
        viewModelScope.launch {
            try {
                val path = "rooms/${Uri.encode(id)}"
                val joined = call("GET", "$path/joined_members").getJSONObject("joined")
                for (user in joined.keys()) joined.getJSONObject(user).let {
                    profiles[user] = (if (it.isNull("display_name")) "" else it.optString("display_name")) to
                        (if (it.isNull("avatar_url")) "" else it.optString("avatar_url"))
                }
                val picture = runCatching { call("GET", "$path/state/m.room.avatar").optString("url") }.getOrDefault("")
                val other = joined.keys().asSequence().filter { it != me }.toList().singleOrNull()
                avatars[id] = picture.ifEmpty { other?.let { profiles[it]?.second }.orEmpty() }
                val named = runCatching { call("GET", "$path/state/m.room.name").optString("name") }.getOrDefault("")
                if (named.isEmpty() && other != null) titles[id] = name(other)
                runCatching { Expiry.set(getApplication(), slot, id, call("GET", "$path/state/${Expiry.TYPE}")) }
                if (call("GET", "$path/state/m.room.create").optString("type") == "m.space")
                    rooms[id]?.let { rooms[id] = it.copy(space = true) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { loaded.remove(id) }
        }
    }

    suspend fun thumbnail(mxc: String): ByteArray = withContext(Dispatchers.IO) {
        val c = http("client/v1/media/thumbnail/${mxc.removePrefix("mxc://")}?width=96&height=96&method=crop")
        try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
    }

    private fun uploadBytes(path: String, mime: String, bytes: ByteArray): String {
        val c = http(path)
        try {
            c.doOutput = true
            c.setRequestProperty("Content-Type", mime)
            c.outputStream.use { it.write(bytes) }
            // Ablehnungen (z. B. zu groß) nicht wie Netzfehler endlos wiederholen.
            if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getString("content_uri")
        } finally { c.disconnect() }
    }

    suspend fun uploadAvatar(file: Uri): String = withContext(Dispatchers.IO) {
        val cr = getApplication<Application>().contentResolver
        val bytes = cr.openInputStream(file)!!.use { it.readBytes() }
        require(bytes.size <= 5_000_000) { "Bild ist größer als 5 MB" }
        uploadBytes("media/v3/upload", cr.getType(file) ?: "image/jpeg", bytes)
    }

    var scheduled by mutableStateOf(loadScheduled(prefs.getString("scheduled", null)))
        private set

    fun setSchedule(list: List<Scheduled>) {
        scheduled = list.filter { it.time > System.currentTimeMillis() }
        prefs.edit().putString("scheduled", saveScheduled(scheduled)).apply()
    }
    private var syncJob: Job? = null
    var muted by mutableStateOf(prefs.getStringSet("muted", emptySet())!!.toSet())
        private set
    var stars by mutableStateOf(prefs.getStringSet("stars", emptySet())!!.toSet())
        private set

    fun muteList(value: Set<String>) {
        muted = value
        prefs.edit().putStringSet("muted", value).apply()
    }

    fun star(ids: List<String>) {
        stars = if (stars.containsAll(ids)) stars - ids.toSet() else stars + ids
        prefs.edit().putStringSet("stars", stars).apply()
    }

    private fun pushRules(res: JSONObject) {
        val events = res.optJSONObject("account_data")?.optJSONArray("events") ?: return
        for (i in 0 until events.length()) {
            val e = events.getJSONObject(i)
            if (e.optString("type") != "m.push_rules") continue
            val global = e.getJSONObject("content").getJSONObject("global")
            val found = mutableSetOf<String>()
            for (kind in listOf("room", "override")) {
                val rules = global.optJSONArray(kind) ?: continue
                for (j in 0 until rules.length()) {
                    val rule = rules.getJSONObject(j)
                    val id = rule.getString("rule_id")
                    if (id.startsWith("!") && rule.optBoolean("enabled", true) && !rule.getJSONArray("actions").toString().contains("\"notify\""))
                        found += id
                }
            }
            muteList(found)
        }
    }
    val typing = mutableStateMapOf<String, List<String>>()
    private val cache get() = java.io.File(getApplication<Application>().filesDir, "cache2$slot")
    internal var crypto: Crypto? = null
        private set
    val peers = mutableStateListOf<String>()

    private fun track(e: JSONObject, room: String) {
        if (System.currentTimeMillis() - e.optLong("origin_server_ts") > 600_000) return
        var event = e
        if (e.optString("type") == "m.room.encrypted") {
            val clear = crypto?.decrypt(e, room) ?: return
            val content = clear.getJSONObject("content")
            e.getJSONObject("content").optJSONObject("m.relates_to")?.let { content.put("m.relates_to", it) }
            event = JSONObject(e.toString()).put("type", clear.getString("type")).put("content", content)
        }
        val request = event.optJSONObject("content")?.optString("msgtype") == "m.key.verification.request"
        if (!request && !event.optString("type").startsWith("m.key.verification.")) return
        val sender = event.getString("sender")
        if (sender != me && sender !in peers) peers.add(sender)
        crypto?.receive(event.put("room_id", room), room)
    }

    fun verifyOwnDevice() = run { (crypto ?: error("Noch nicht bereit")).verifySelf() }

    fun verifyPerson(room: String, user: String) = run {
        if (user !in peers) peers.add(user)
        (crypto ?: error("Noch nicht bereit")).verifyUser(room, user)
    }
    private val store get() = java.io.File(getApplication<Application>().filesDir, "crypto$slot")

    private suspend fun startCrypto() {
        if (crypto != null) return
        crypto = Sessions.crypto(getApplication(), slot)
        resumeBackup()
    }

    init { if (loggedIn) { startSync(); Notify.start(app) } }

    suspend fun call(method: String, path: String, body: JSONObject? = null): JSONObject =
        Sessions.request(server, token, method, path, body)

    internal fun run(block: suspend () -> Unit) = viewModelScope.launch {
        try { error = null; block() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message }
    }

    var loggingIn by mutableStateOf(false); private set

    private fun normalizeServer(input: String): String {
        val s = input.trim().trimEnd('/')
        return when {
            s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true) -> s
            else -> "https://$s"
        }
    }

    fun login(homeserver: String, user: String, password: String) {
        if (loggingIn) return
        val raw = homeserver.trim()
        val hasScheme = raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)
        if (raw.isEmpty() || user.isBlank() || password.isEmpty()) {
            error = "Bitte Homeserver, Benutzername und Passwort ausfüllen."
            return
        }
        server = normalizeServer(raw)
        loggingIn = true
        viewModelScope.launch {
            try {
                error = null
                signIn(JSONObject()
                    .put("type", "m.login.password")
                    .put("identifier", JSONObject().put("type", "m.id.user").put("user", user.trim()))
                    .put("password", password))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val hint = if (!hasScheme && (e is java.net.SocketTimeoutException || e is javax.net.ssl.SSLException || e is java.net.ConnectException))
                    "\nTipp: Falls der Server nur HTTP nutzt (z. B. Port 8008), „http://“ voranstellen."
                else ""
                error = (e.message ?: e.javaClass.simpleName) + hint
            } finally {
                loggingIn = false
            }
        }
    }

    private suspend fun signIn(request: JSONObject) {
        val res = Sessions.request(server, null, "POST", "login", request.put("initial_device_display_name", "Funke Android"), readTimeout = 15000)
        me = res.getString("user_id")
        Vault.save(prefs, "token", res.getString("access_token"))
        token = res.getString("access_token")
        prefs.edit().putString("server", server).putString("user", me).apply()
        prefs.edit().putLong("seen", System.currentTimeMillis()).apply()
        startSync()
        Notify.start(getApplication())
    }

    fun logout(deleteArchive: Boolean = false) = run {
        syncJob?.cancel()
        sending?.cancel()
        closeArchive(deleteArchive)
        outbox.clear()
        outboxFile.delete()
        java.io.File(getApplication<Application>().filesDir, "outbox$slot").deleteRecursively()
        runCatching { call("POST", "logout", JSONObject()) }
        prefs.edit().clear().apply()
        token = null
        rooms.clear()
        cache.delete()
        muted = emptySet()
        stars = emptySet()
        scheduled = emptyList()
        direct = emptySet()
        Sessions.close(slot)
        Notes.cancelAll(getApplication(), slot)
        crypto = null
        store.deleteRecursively()
    }

    var info by mutableStateOf<String?>(null)

    fun recover(recoveryKey: String) = run {
        val engine = crypto ?: error("Verschlüsselung ist noch nicht bereit")
        val device = call("GET", "account/whoami").getString("device_id")
        info = try {
            engine.recover(me, device, recoveryKey).also { Vault.save(prefs, "recovery", recoveryKey) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { "Fehlgeschlagen: ${e.message}" }
        retryDecryption()
    }

    private suspend fun resumeBackup() {
        val saved = Vault.load(prefs, "recovery") ?: return
        runCatching {
            val base = "user/${Uri.encode(me)}/account_data/"
            val keyId = call("GET", base + "m.secret_storage.default_key").getString("key")
            val name = "m.megolm_backup.v1"
            crypto!!.enableBackup(SecretStorage(saved).open(name, call("GET", base + name), keyId))
        }
    }

    fun startSso(homeserver: String, open: (Uri) -> Unit) {
        val url = normalizeServer(homeserver)
        val state = UUID.randomUUID().toString()
        prefs.edit().putString("sso", state).putString("sso_server", url).apply()
        open(Uri.parse("$url/_matrix/client/v3/login/sso/redirect?redirectUrl=" + Uri.encode("app.funke://sso?state=$state")))
    }

    fun finishSso(data: Uri): Boolean {
        val state = prefs.getString("sso", null)
        val loginToken = data.getQueryParameter("loginToken")
        if (loggedIn || state == null || loginToken == null || data.getQueryParameter("state") != state) return false
        prefs.edit().remove("sso").apply()
        run {
            server = prefs.getString("sso_server", "")!!
            signIn(JSONObject().put("type", "m.login.token").put("token", loginToken))
        }
        return true
    }

    fun shutdown() = viewModelScope.cancel()

    fun importKeys(file: Uri, password: String) = run {
        val engine = crypto ?: error("Verschlüsselung ist noch nicht bereit")
        val text = withContext(Dispatchers.IO) {
            getApplication<Application>().contentResolver.openInputStream(file)!!.use { it.bufferedReader().readText() }
        }
        engine.importKeys(text, password)
        retryDecryption()
    }

    private fun startSync() {
        pump()
        Push.register(getApplication())
        Expiry.schedule(getApplication())
        startArchive()
        syncJob = viewModelScope.launch {
            // Läuft mit dem Sync und endet mit ihm.
            launch {
                while (isActive) {
                    runCatching { Expiry.sweep(getApplication(), slot) }
                    delay(60_000)
                }
            }
            val saved = withContext(Dispatchers.IO) { Store.load(cache) }
            // Inzwischen gelöschte verlassene Chats nicht wieder anzeigen.
            saved?.second?.filter { !it.left || archive?.oldest(it.id) != null }?.forEach { rooms[it.id] = it }
            restoreLeft()
            var since: String? = saved?.first
            val filter = Uri.encode("""{"room":{"timeline":{"limit":30},"state":{"lazy_load_members":true}}}""")
            while (isActive) {
                try {
                    startCrypto()
                    val online = MainActivity.visible && Privacy.on(getApplication(), "presence")
                    val res = call("GET", "sync?timeout=30000&filter=$filter&set_presence=${if (online) "online" else "offline"}" + (since?.let { "&since=${Uri.encode(it)}" } ?: ""))
                    ensureActive()
                    crypto!!.sync(res)
                    ensureActive()
                    apply(res)
                    retryDecryption()
                    flushArchive() // vor dem Merken der Sync-Position
                    val next = res.getString("next_batch")
                    since = next
                    if (res.has("rooms")) {
                        val snapshot = rooms.values.toList()
                        withContext(Dispatchers.IO) { runCatching { Store.save(cache, next, snapshot) } }
                    }
                    error = null
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = "Verbindung: ${e.message}"; delay(5000) }
            }
        }
    }

    private fun apply(res: JSONObject) {
        pushRules(res)
        res.optJSONObject("account_data")?.optJSONArray("events")?.let { events ->
            for (i in 0 until events.length()) events.getJSONObject(i).takeIf { it.optString("type") == "m.ignored_user_list" }?.let { e ->
                saveIgnored(e.getJSONObject("content").optJSONObject("ignored_users")?.keys()?.asSequence()?.toSet() ?: emptySet())
            }
        }
        res.optJSONObject("account_data")?.optJSONArray("events")?.let { events ->
            for (i in 0 until events.length()) events.getJSONObject(i).let { globalData(it.optString("type"), it.getJSONObject("content")) }
        }
        val all = res.optJSONObject("rooms") ?: return
        all.optJSONObject("leave")?.keys()?.forEach { dropRoom(it) }
        all.optJSONObject("invite")?.let { inv ->
            for (id in inv.keys()) {
                var name = "Einladung"
                val ev = inv.getJSONObject(id).optJSONObject("invite_state")?.optJSONArray("events")
                for (i in 0 until (ev?.length() ?: 0)) {
                    val e = ev!!.getJSONObject(i)
                    if (e.optString("type") == "m.room.name") name = e.getJSONObject("content").optString("name")
                    else if (name == "Einladung" && e.optString("type") == "m.room.member" && e.optString("state_key") == me)
                        name = "Einladung von " + e.optString("sender")
                }
                var status = ""
                for (i in 0 until (ev?.length() ?: 0)) ev!!.getJSONObject(i).optJSONObject("content")?.let { c ->
                    if (c.optString("type") == "app.funke.status") status = c.optString("app.funke.owner")
                }
                rooms[id] = Room(id, name, invite = true, status = status)
            }
        }
        val joined = all.optJSONObject("join") ?: return
        for (id in joined.keys()) {
            val j = joined.getJSONObject(id)
            val known = rooms[id]?.takeUnless { it.invite }
            var room = known?.copy(left = false) ?: Room(id)
            if (known == null || known.left) archive?.unmarkLeft(id)
            val timeline = j.optJSONObject("timeline")
            val gap = known == null || timeline?.optBoolean("limited") == true
            if (gap) room = room.copy(msgs = emptyList(), prev = timeline?.optString("prev_batch")?.ifEmpty { null })
            val msgs = room.msgs.toMutableList()
            val added = mutableListOf<Msg>()
            if (archive != null && known != null && timeline?.optBoolean("limited") == true)
                timeline.optString("prev_batch").takeIf { it.isNotEmpty() }?.let { archiveGaps += id to it }
            for (section in listOf("state", "timeline")) {
                val events = j.optJSONObject(section)?.optJSONArray("events") ?: continue
                for (i in 0 until events.length()) {
                    val e = events.getJSONObject(i)
                    val type = e.optString("type")
                    if (type == "m.room.create" && e.getJSONObject("content").optString("type") == "m.space") room = room.copy(space = true)
                    if (type == "m.room.power_levels") rules[id]?.let { rules[id] = Rules(e.getJSONObject("content"), it.creators, it.version) }
                    if (type == "m.room.create" && e.getJSONObject("content").optString("type") == "app.funke.status")
                        room = room.copy(status = e.optString("sender"))
                    if (type == Expiry.TYPE) Expiry.set(getApplication(), slot, id, e.getJSONObject("content"))
                    if (type == "m.room.tombstone" && e.has("state_key")) {
                        val next = e.getJSONObject("content").optString("replacement_room")
                        if (next.isNotEmpty()) room = room.copy(successor = "$next?via=${e.optString("sender").substringAfter(':')}")
                    }
                    if (type == "m.room.pinned_events") {
                        val ids = e.getJSONObject("content").optJSONArray("pinned")
                        room = room.copy(pinned = (0 until (ids?.length() ?: 0)).map { ids!!.getString(it) })
                    }
                    if (type == "m.room.name") room = room.copy(name = e.getJSONObject("content").optString("name"))
                    if (type == "m.room.encryption" || type == "m.room.encrypted") room = room.copy(encrypted = true)
                    if (section == "timeline") { track(e, id); Calls.handle(getApplication(), this, e, id) }
                    parse(e, id)?.let { msgs += it; added += it }
                }
            }
            val heroes = j.optJSONObject("summary")?.optJSONArray("m.heroes")
            if (room.name.isBlank() && heroes != null && heroes.length() > 0)
                room = room.copy(name = (0 until heroes.length()).joinToString { heroes.getString(it).substringBefore(':').removePrefix("@") })
            val data = j.optJSONObject("account_data")?.optJSONArray("events")
            for (i in 0 until (data?.length() ?: 0)) {
                val e = data!!.getJSONObject(i)
                roomData(id, e.optString("type"), e.getJSONObject("content"))
                if (e.optString("type") == "m.tag")
                    room = room.copy(tags = e.getJSONObject("content").getJSONObject("tags").keys().asSequence().toSet())
            }
            val eph = j.optJSONObject("ephemeral")?.optJSONArray("events")
            for (i in 0 until (eph?.length() ?: 0)) {
                val e = eph!!.getJSONObject(i)
                if (e.optString("type") == "m.receipt") {
                    val reads = room.reads.toMutableMap()
                    val content = e.getJSONObject("content")
                    for (event in content.keys()) {
                        content.getJSONObject(event).optJSONObject("m.read")?.keys()?.forEach { reads[it] = event }
                    }
                    room = room.copy(reads = reads)
                }
                if (e.optString("type") == "m.typing") {
                    val ids = e.getJSONObject("content").getJSONArray("user_ids")
                    typing[id] = (0 until ids.length()).map { ids.getString(it) }.filter { it != me }
                }
            }
            val unread = j.optJSONObject("unread_notifications")?.optInt("notification_count", room.unread) ?: room.unread
            rooms[id] = room.copy(msgs = msgs.distinctBy { it.id }, unread = unread)
            if (archive != null && room.status.isEmpty()) {
                val keep = if (Privacy.archive(getApplication())) added else added.filter { it.type == "redaction" }
                if (keep.isNotEmpty()) archiveQueue += id to keep
            }
        }
    }

    internal fun parse(e: JSONObject, room: String): Msg? {
        val encrypted = e.optString("type") == "m.room.encrypted"
        val clear = if (encrypted) crypto?.decrypt(e, room) else e
        val c = (clear ?: e).optJSONObject("content") ?: return null
        val relates = c.optJSONObject("m.relates_to") ?: e.optJSONObject("content")?.optJSONObject("m.relates_to")
        var ref = relates?.optJSONObject("m.in_reply_to")?.optString("event_id") ?: ""
        var body = c.optString("body")
        val thread = if (relates?.optString("rel_type") == "m.thread") relates!!.optString("event_id") else ""
        // Der Ersatzverweis für alte Clients ist keine echte Antwort.
        if (thread.isNotEmpty() && relates?.optBoolean("is_falling_back") == true) ref = ""
        val type: String
        var data = ""
        val kind = clear?.optString("type") ?: ""
        val poll = if (kind == "m.poll.start" || kind == "org.matrix.msc3381.poll.start") parsePoll(c) else null
        when {
            clear == null -> { type = "encrypted"; body = "🔒 Noch nicht entschlüsselbar" }
            clear.optString("type") == "m.reaction" -> {
                type = "reaction"; ref = relates?.optString("event_id") ?: ""; body = relates?.optString("key") ?: ""
            }
            clear.optString("type") == "m.room.redaction" -> {
                type = "redaction"; ref = e.optString("redacts").ifEmpty { c.optString("redacts") }; body = "-"
            }
            poll != null -> { type = "poll"; data = poll.toString(); body = "📊 " + poll.getString("q") }
            kind == "m.poll.response" || kind == "org.matrix.msc3381.poll.response" -> {
                type = "vote"; ref = relates?.optString("event_id") ?: ""
                val a = c.optJSONArray("m.selections") ?: c.optJSONObject("org.matrix.msc3381.poll.response")?.optJSONArray("answers")
                body = (0 until (a?.length() ?: 0)).joinToString(",") { a!!.optString(it) }.ifEmpty { "-" }
            }
            kind == "m.poll.end" || kind == "org.matrix.msc3381.poll.end" -> {
                type = "pollend"; ref = relates?.optString("event_id") ?: ""; body = "-"
            }
            kind == "m.sticker" -> { type = "m.sticker"; body = body.ifEmpty { "Sticker" } }
            kind != "m.room.message" -> return null
            relates?.optString("rel_type") == "m.replace" -> {
                type = "edit"; ref = relates.optString("event_id")
                body = c.optJSONObject("m.new_content")?.optString("body") ?: ""
                data = c.optJSONObject("m.new_content")?.optString("geo_uri") ?: ""
            }
            else -> {
                type = c.optString("msgtype")
                data = c.optString("geo_uri")
                // Bildunterschrift: body ist dann der Text, filename der Dateiname.
                val name = c.optString("filename")
                if (name.isNotEmpty() && name != body) { data = body; body = name }
                c.optJSONObject("org.matrix.msc1767.audio")?.optJSONArray("waveform")?.let { w ->
                    data = (0 until minOf(w.length(), 120)).joinToString(",") { w.optInt(it).toString() }
                }
            }
        }
        // Formatierter Text landet bei Textnachrichten in data; Anhänge nutzen das Feld anders.
        val content = if (type == "edit") c.optJSONObject("m.new_content") else c
        if (content != null && data.isEmpty() && (type == "edit" || type in textTypes) &&
            content.optString("format") == "org.matrix.custom.html") {
            val formatted = content.optString("formatted_body")
            parseHtml(formatted)?.let {
                data = formatted
                if (it.hasSpoiler) body = it.masked()
            }
        }
        if (body.isEmpty()) return null
        return Msg(e.getString("event_id"), e.getString("sender"), body, e.optLong("origin_server_ts"), type,
            c.optString("url").ifEmpty { c.optJSONObject("file")?.toString() ?: "" },
            if (clear == null) e.toString() else "", ref, data, thread)
    }

    private fun retryDecryption() {
        for ((id, r) in rooms.toMap()) {
            if (r.msgs.none { it.raw.isNotEmpty() }) continue
            val msgs = r.msgs.map { if (it.raw.isEmpty()) it else parse(JSONObject(it.raw), id) ?: it }
            rooms[id] = r.copy(msgs = msgs)
            if (archive != null && Privacy.archive(getApplication())) msgs.filter { it.raw.isEmpty() }.filter { new -> r.msgs.any { it.id == new.id && it.raw.isNotEmpty() } }
                .takeIf { it.isNotEmpty() }?.let { archiveQueue += id to it }
        }
    }

    fun older(id: String) = run { loadOlder(id) }

    suspend fun loadOlder(id: String, limit: Int = 30) {
        // Zuerst aus dem Speicher: schneller und auch ohne Netz.
        archive?.let { store ->
            val first = rooms[id]?.msgs?.minOfOrNull { it.time } ?: Long.MAX_VALUE
            val stored = withContext(Dispatchers.IO) { store.read(id).filter { it.time < first }.takeLast(limit) }
            if (stored.isNotEmpty()) {
                rooms[id]?.let { r -> rooms[id] = r.copy(msgs = (stored + r.msgs).distinctBy { it.id }) }
                return
            }
        }
        val from = rooms[id]?.prev ?: return
        val res = call("GET", "rooms/${Uri.encode(id)}/messages?dir=b&limit=$limit&from=${Uri.encode(from)}")
        val chunk = res.getJSONArray("chunk")
        val old = (chunk.length() - 1 downTo 0).mapNotNull { parse(chunk.getJSONObject(it), id) }
        rooms[id]?.let { r ->
            rooms[id] = r.copy(msgs = (old + r.msgs).distinctBy { it.id }.sortedBy { it.time }, prev = res.optString("end").ifEmpty { null })
        }
    }

    fun leave(id: String) = run {
        call("POST", "rooms/${Uri.encode(id)}/leave", JSONObject())
        dropRoom(id)
    }

    private fun http(path: String) = (URL("$server/_matrix/$path").openConnection() as HttpURLConnection).apply {
        setRequestProperty("Authorization", "Bearer $token")
        connectTimeout = 15000
        readTimeout = 60000
    }

    suspend fun download(ref: String): ByteArray = withContext(Dispatchers.IO) {
        // Gespeicherte Fotos kommen vom Gerät, auch ohne Netz.
        archive?.media(ref)?.let { return@withContext it }
        val file = if (ref.startsWith("{")) JSONObject(ref) else null
        val c = http("client/v1/media/download/" + (file?.getString("url") ?: ref).removePrefix("mxc://"))
        val bytes = try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
        if (file == null) bytes else Media.decrypt(bytes, file)
    }

    fun save(mxc: String, target: Uri) = run {
        val bytes = download(mxc)
        withContext(Dispatchers.IO) { getApplication<Application>().contentResolver.openOutputStream(target)!!.use { it.write(bytes) } }
    }

    fun upload(room: String, file: Uri, voice: String? = null, duration: Long = 0, wave: List<Int> = emptyList()) =
        run { queueFile(room, file, voice, duration, compress = true, wave = wave) }

    suspend fun sendFile(room: String, file: java.io.File, meta: JSONObject, txn: String) {
        val encrypted = rooms[room]?.encrypted ?: error("Chat noch nicht geladen")
        var mime = meta.getString("mime")
        val name = meta.getString("name")
        val caption = meta.optString("caption")
        val sticker = meta.optBoolean("sticker")
        val type = if (meta.optBoolean("voice")) "m.audio" else if (mime.startsWith("image/")) "m.image"
            else if (mime.startsWith("video/")) "m.video" else "m.file"
        val content = JSONObject().put("body", caption.ifEmpty { name }).put("info", JSONObject().put("mimetype", mime))
        if (!sticker) content.put("msgtype", type)
        if (caption.isNotEmpty()) content.put("filename", name)
        if (meta.optBoolean("voice")) {
            val duration = meta.optLong("duration")
            content.getJSONObject("info").put("duration", duration)
            content.put("org.matrix.msc3245.voice", JSONObject())
                .put("org.matrix.msc1767.audio", JSONObject().put("duration", duration)
                    .put("waveform", meta.optJSONArray("wave") ?: org.json.JSONArray()))
        }
        val url = withContext(Dispatchers.IO) {
            var bytes = file.readBytes()
            if (encrypted) {
                val (data, info) = Media.encrypt(bytes)
                bytes = data
                mime = "application/octet-stream"
                content.put("file", info)
            }
            uploadBytes("media/v3/upload" + if (encrypted) "" else "?filename=${Uri.encode(name)}", mime, bytes)
        }
        if (encrypted) content.getJSONObject("file").put("url", url) else content.put("url", url)
        post(room, content, if (sticker) "m.sticker" else "m.room.message", txn)
    }

    fun send(room: String, text: String) = run { post(room, JSONObject().put("msgtype", "m.text").put("body", text)) }

    suspend fun post(room: String, plain: JSONObject, kind: String = "m.room.message", txn: String = UUID.randomUUID().toString()) {
        if (rooms[room] == null) return
        val (type, content) = prepare(room, plain, kind)
        call("PUT", "rooms/${Uri.encode(room)}/send/$type/$txn", content)
    }

    /** Verschlüsselt den Inhalt, falls der Raum verschlüsselt ist. */
    suspend fun prepare(room: String, plain: JSONObject, kind: String): Pair<String, JSONObject> {
        val encrypted = rooms[room]?.encrypted ?: error("Chat noch nicht geladen")
        if (!encrypted) return kind to plain
        startCrypto() // beim Teilen direkt nach dem Start noch nicht geladen
        val members = call("GET", "rooms/${Uri.encode(room)}/joined_members").getJSONObject("joined")
        return "m.room.encrypted" to crypto!!.encrypt(room, members.keys().asSequence().toList(), plain, kind)
    }

    fun markRead(room: String, event: String) = run {
        call("POST", "rooms/${Uri.encode(room)}/receipt/${Privacy.receipt(getApplication())}/${Uri.encode(event)}", JSONObject())
    }

    fun join(alias: String) = run {
        val id = alias.trim().substringBefore('?')
        val via = alias.substringAfter("via=", "").trim()
        val query = if (via.isEmpty()) "" else "?via=${Uri.encode(via)}&server_name=${Uri.encode(via)}"
        call("POST", "join/${Uri.encode(id)}$query", JSONObject())
    }
}
