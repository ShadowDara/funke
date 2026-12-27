package app.funke

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.crypto.*
import uniffi.matrix_sdk_crypto.DecryptionSettings
import uniffi.matrix_sdk_crypto.TrustRequirement
import java.util.UUID

internal typealias Api = suspend (String, String, JSONObject?) -> JSONObject

class Crypto(user: String, device: String, path: String, pass: String?, internal val api: Api) {
    internal val machine = OlmMachine(user, device, path, pass)
    private val lock = Mutex()
    private val trust = DecryptionSettings(TrustRequirement.UNTRUSTED)

    suspend fun sync(res: JSONObject) = io {
        val lists = res.optJSONObject("device_lists")
        val counts = res.optJSONObject("device_one_time_keys_count")
        machine.receiveSyncChanges(
            (res.optJSONObject("to_device")?.optJSONArray("events") ?: JSONArray()).toString(),
            DeviceLists(strings(lists?.optJSONArray("changed")), strings(lists?.optJSONArray("left"))),
            counts?.keys()?.asSequence()?.associateWith { counts.getInt(it) } ?: emptyMap(),
            res.optJSONArray("device_unused_fallback_key_types")?.let { strings(it) },
            res.getString("next_batch"), trust)
        flush()
        runCatching { machine.backupRoomKeys()?.let { perform(it) } }
        Unit
    }

    fun decrypt(event: JSONObject, room: String): JSONObject? = runCatching {
        JSONObject(machine.decryptRoomEvent(event.toString(), room, false, false, trust).clearEvent)
    }.getOrNull()

    suspend fun encrypt(room: String, users: List<String>, content: JSONObject, type: String = "m.room.message"): JSONObject =
        io { encryptNow(room, users, type, content) }

    private suspend fun encryptNow(room: String, users: List<String>, type: String, content: JSONObject): JSONObject {
        machine.updateTrackedUsers(users)
        flush()
        machine.getMissingSessions(users)?.let { perform(it) }
        machine.shareRoomKey(room, users, EncryptionSettings(
            algorithm = EventEncryptionAlgorithm.MEGOLM_V1_AES_SHA2,
            rotationPeriod = 604800uL, rotationPeriodMsgs = 100uL,
            historyVisibility = HistoryVisibility.JOINED,
            onlyAllowTrustedDevices = false, errorOnVerifiedUserProblem = false
        )).forEach { perform(it) }
        return JSONObject(machine.encrypt(room, type, content.toString()))
    }

    fun close() = machine.close()

    /** Sendet in einen Raum, verschlüsselt falls der Raum verschlüsselt ist. */
    internal suspend fun sendRoom(room: String, type: String, content: JSONObject): JSONObject {
        val path = "rooms/${android.net.Uri.encode(room)}"
        val encrypted = try { api("GET", "$path/state/m.room.encryption", null); true }
        catch (e: IllegalStateException) { if (e.message?.contains("not found", true) == true) false else throw e }
        if (!encrypted) return api("PUT", "$path/send/$type/${UUID.randomUUID()}", content)
        val users = strings(JSONArray(api("GET", "$path/joined_members", null).getJSONObject("joined").keys().asSequence().toList()))
        return api("PUT", "$path/send/m.room.encrypted/${UUID.randomUUID()}", encryptNow(room, users, type, content))
    }

    internal suspend fun send(out: OutgoingVerificationRequest) {
        when (out) {
            is OutgoingVerificationRequest.ToDevice -> api("PUT", "sendToDevice/${out.eventType}/${UUID.randomUUID()}",
                JSONObject().put("messages", JSONObject(out.body)))
            is OutgoingVerificationRequest.InRoom -> sendRoom(out.roomId, out.eventType, JSONObject(out.content))
        }
    }

    fun receive(event: JSONObject, room: String) {
        runCatching { machine.receiveVerificationEvent(event.toString(), room) }
    }

    /** Verifiziert dieses Gerät per Cross-Signing, stellt das Backup wieder her und aktiviert es. */
    suspend fun recover(user: String, device: String, recoveryKey: String): String = io {
        val storage = SecretStorage(recoveryKey)
        val base = "user/${android.net.Uri.encode(user)}/account_data/"
        val keyId = api("GET", base + "m.secret_storage.default_key", null).getString("key")
        suspend fun secret(name: String) = storage.open(name, api("GET", base + name, null), keyId)

        machine.updateTrackedUsers(listOf(user))
        flush()
        machine.importCrossSigningKeys(CrossSigningKeyExport(
            secret("m.cross_signing.master"), secret("m.cross_signing.self_signing"), secret("m.cross_signing.user_signing")))
        val signed = api("POST", "keys/signatures/upload", JSONObject(machine.verifyDevice(user, device).body))
        require((signed.optJSONObject("failures")?.length() ?: 0) == 0) { "Server hat die Signatur abgelehnt" }

        val backupKey = secret("m.megolm_backup.v1")
        val count = enableBackup(backupKey).let { version ->
            val rooms = api("GET", "room_keys/keys?version=$version", null).getJSONObject("rooms")
            val recovery = BackupRecoveryKey.fromBase64(backupKey)
            val keys = JSONArray()
            for (room in rooms.keys()) {
                val sessions = rooms.getJSONObject(room).getJSONObject("sessions")
                for (id in sessions.keys()) runCatching {
                    val s = sessions.getJSONObject(id).getJSONObject("session_data")
                    val plain = recovery.decryptV1(s.getString("ephemeral"), s.getString("mac"), s.getString("ciphertext"))
                    keys.put(JSONObject(plain).put("room_id", room).put("session_id", id))
                }
            }
            machine.importRoomKeysFromBackup(keys.toString(), version, object : ProgressListener {
                override fun onProgress(progress: Int, total: Int) {}
            })
            keys.length()
        }
        "Gerät verifiziert, Backup aktiv, $count Schlüssel gelesen."
    }

    /** Aktiviert das Backup nur, wenn der Schlüssel zum Backup auf dem Server passt. */
    suspend fun enableBackup(backupKey: String): String {
        val server = api("GET", "room_keys/version", null)
        val public = BackupRecoveryKey.fromBase64(backupKey).megolmV1PublicKey()
        require(public.publicKey == server.getJSONObject("auth_data").getString("public_key")) {
            "Backup-Schlüssel passt nicht zum Server"
        }
        val version = server.getString("version")
        machine.enableBackupV1(public, version)
        return version
    }

    suspend fun importKeys(keys: String, password: String) = io {
        machine.importRoomKeys(keys, password, object : ProgressListener {
            override fun onProgress(progress: Int, total: Int) {}
        })
        Unit
    }

    internal suspend fun <T> io(block: suspend () -> T): T = lock.withLock { withContext(Dispatchers.IO) { block() } }
    internal suspend fun flush() { machine.outgoingRequests().forEach { perform(it) } }
    private fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }

    private suspend fun perform(r: Request) {
        when (r) {
            is Request.KeysUpload -> done(r.requestId, RequestType.KEYS_UPLOAD, api("POST", "keys/upload", JSONObject(r.body)))
            is Request.KeysQuery -> done(r.requestId, RequestType.KEYS_QUERY, api("POST", "keys/query",
                JSONObject().put("device_keys", JSONObject().also { o -> r.users.forEach { o.put(it, JSONArray()) } })))
            is Request.KeysClaim -> done(r.requestId, RequestType.KEYS_CLAIM, api("POST", "keys/claim",
                JSONObject().put("one_time_keys", JSONObject().also { o ->
                    r.oneTimeKeys.forEach { (user, devices) -> o.put(user, JSONObject(devices)) } })))
            is Request.ToDevice -> done(r.requestId, RequestType.TO_DEVICE, api("PUT",
                "sendToDevice/${r.eventType}/${UUID.randomUUID()}", JSONObject().put("messages", JSONObject(r.body))))
            is Request.SignatureUpload -> done(r.requestId, RequestType.SIGNATURE_UPLOAD,
                api("POST", "keys/signatures/upload", JSONObject(r.body)))
            is Request.KeysBackup -> done(r.requestId, RequestType.KEYS_BACKUP, api("PUT",
                "room_keys/keys?version=${r.version}", JSONObject().put("rooms", JSONObject(r.rooms))))
            is Request.RoomMessage -> done(r.requestId, RequestType.ROOM_MESSAGE,
                sendRoom(r.roomId, r.eventType, JSONObject(r.content)))
            else -> {}
        }
    }

    private fun done(id: String, type: RequestType, response: JSONObject) =
        machine.markRequestAsSent(id, type, response.toString())
}
