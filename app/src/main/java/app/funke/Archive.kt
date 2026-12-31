package app.funke

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Eine noch offene Strecke Verlauf: ab [token] rückwärts, bei Lücken nur bis zu Bekanntem. */
data class Task(val token: String, val stopAtKnown: Boolean)

/**
 * Alle Nachrichten auf dem Gerät, AES-verschlüsselt: je Raum ein Ordner, je Woche eine Datei.
 * Reines Java ohne Android, damit es sich einzeln testen lässt.
 */
class Archive(private val root: File, key: ByteArray) {
    private val key = SecretKeySpec(key, "AES")
    private var closed = false
    private val week = 7 * 86_400_000L

    private fun dir(room: String) = File(root,
        MessageDigest.getInstance("SHA-256").digest(room.toByteArray()).joinToString("") { "%02x".format(it) })

    private fun buckets(room: String): List<File> =
        dir(room).listFiles { f -> f.name.endsWith(".w") }.orEmpty().sortedBy { it.name.removeSuffix(".w").toLong() }

    private fun seal(file: File, plain: ByteArray) {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)) }
        file.parentFile!!.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(iv + cipher.doFinal(plain))
        check(tmp.renameTo(file)) { "Speichern fehlgeschlagen" }
    }

    private fun unseal(data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        return cipher.doFinal(data, 12, data.size - 12)
    }

    private fun write(file: File, strings: List<String>) {
        val plain = ByteArrayOutputStream()
        DataOutputStream(plain).use { out ->
            out.writeInt(strings.size)
            strings.forEach { val b = it.toByteArray(); out.writeInt(b.size); out.write(b) }
        }
        seal(file, plain.toByteArray())
    }

    private fun read(file: File): List<String> {
        if (!file.exists()) return emptyList()
        val data = file.readBytes()
        return runCatching {
            val input = DataInputStream(ByteArrayInputStream(unseal(data)))
            List(input.readInt()) { String(ByteArray(input.readInt()).also { input.readFully(it) }) }
        }.getOrElse {
            file.renameTo(File(file.path + ".defekt-" + System.currentTimeMillis()))
            emptyList()
        }
    }

    private fun load(file: File): List<Msg> = read(file).chunked(10).map {
        Msg(it[0], it[1], it[2], it[3].toLong(), it[4], it[5], it[6], it[7], it[8], it[9])
    }

    private fun save(file: File, msgs: Collection<Msg>) {
        if (msgs.isEmpty()) file.delete()
        else write(file, msgs.flatMap {
            listOf(it.id, it.sender, it.body, it.time.toString(), it.type, it.url, it.raw, it.ref, it.data, it.thread)
        })
    }

    /** Fügt hinzu oder ergänzt. Gibt zurück, wie viele Nachrichten vorher unbekannt waren. */
    @Synchronized
    fun add(room: String, msgs: List<Msg>): Int {
        if (closed || msgs.isEmpty()) return 0
        // Gelöschtes merken: beim Rückwärtsladen kommt die Löschung vor der Nachricht.
        val goneFile = File(dir(room), "gone")
        val gone = read(goneFile).toMutableSet()
        val removed = msgs.filter { it.type == "redaction" && it.ref.isNotEmpty() && it.ref !in gone }.map { it.ref }.toSet()
        if (removed.isNotEmpty()) {
            gone += removed
            write(goneFile, gone.toList())
            remove(room) { it.id in removed || (it.type == "edit" && it.ref in removed) }
        }
        var added = 0
        msgs.filter { it.type != "redaction" && it.id !in gone && !(it.type == "edit" && it.ref in gone) }
            .groupBy { it.time / week }.forEach { (number, group) ->
                val file = File(dir(room), "$number.w")
                val known = load(file).associateByTo(LinkedHashMap()) { it.id }
                var changed = false
                for (msg in group) {
                    val old = known[msg.id]
                    if (old == null) added++
                    // Nur ersetzen, wenn die Nachricht jetzt entschlüsselt ist.
                    if (old == null || (old.raw.isNotEmpty() && msg.raw.isEmpty())) { known[msg.id] = msg; changed = true }
                }
                if (changed) save(file, known.values)
            }
        return added
    }

    @Synchronized
    fun read(room: String): List<Msg> = if (closed) emptyList() else buckets(room).flatMap { load(it) }.sortedBy { it.time }

    /** Zeitpunkt der ältesten gespeicherten Nachricht. */
    @Synchronized
    fun oldest(room: String): Long? =
        if (closed) null else buckets(room).firstOrNull()?.let { file -> load(file).minOfOrNull { it.time } }

    @Synchronized
    fun remove(room: String, which: (Msg) -> Boolean) {
        if (closed) return
        for (file in buckets(room)) {
            val all = load(file)
            val kept = all.filterNot(which)
            if (kept.size != all.size) {
                save(file, kept)
                // Gelöschte und abgelaufene Fotos verschwinden mit ihrer Nachricht.
                all.filter { which(it) && it.url.isNotEmpty() }.forEach { File(dir(room), mediaName(it.url)).delete() }
            }
        }
    }

    @Synchronized
    fun tasks(room: String): List<Task> {
        val file = File(dir(room), "tasks")
        // Ein neuer Raum beginnt beim neuesten Stand und läuft bis zum Anfang.
        if (!file.exists()) return listOf(Task("", false))
        return read(file).chunked(2).map { Task(it[0], it[1].toBoolean()) }
    }

    private fun saveTasks(room: String, tasks: List<Task>) =
        write(File(dir(room), "tasks"), tasks.flatMap { listOf(it.token, it.stopAtKnown.toString()) })

    @Synchronized
    fun addGap(room: String, token: String) {
        if (!closed) saveTasks(room, (tasks(room) + Task(token, true)).distinct())
    }

    /** Ersetzt eine abgearbeitete Seite durch die nächste, oder entfernt die Aufgabe. */
    @Synchronized
    fun advance(room: String, done: Task, next: Task?) {
        if (!closed) saveTasks(room, tasks(room).mapNotNull { if (it == done) next else it })
    }

    /** Lädt jeden Raum noch einmal durch, etwa nach einer Pause. Vorhandenes bleibt erhalten. */
    @Synchronized
    fun restart() { root.listFiles().orEmpty().forEach { File(it, "tasks").delete() } }

    @Synchronized
    fun delete(room: String) { dir(room).deleteRecursively() }

    /** Löscht alles; danach nimmt diese Instanz nichts mehr an. */
    @Synchronized
    fun clear() { closed = true; root.deleteRecursively() }

    private fun mediaName(ref: String) =
        "m-" + MessageDigest.getInstance("SHA-256").digest(ref.toByteArray()).joinToString("") { "%02x".format(it) }

    @Synchronized
    fun putMedia(room: String, ref: String, bytes: ByteArray) {
        if (!closed) seal(File(dir(room), mediaName(ref)), bytes)
    }

    @Synchronized
    fun media(ref: String): ByteArray? {
        if (closed) return null
        val name = mediaName(ref)
        val file = root.listFiles().orEmpty().map { File(it, name) }.firstOrNull { it.exists() } ?: return null
        return runCatching { unseal(file.readBytes()) }.getOrElse { file.delete(); null }
    }

    @Synchronized
    fun hasMedia(room: String, ref: String) = File(dir(room), mediaName(ref)).exists()

    /** Verlassene Chats merken, damit sie nach neuem Anmelden wieder in der Liste stehen. */
    @Synchronized
    fun markLeft(room: String, name: String) {
        if (!closed) write(File(dir(room), "left"), listOf(room, name))
    }

    @Synchronized
    fun unmarkLeft(room: String) { File(dir(room), "left").delete() }

    @Synchronized
    fun leftRooms(): List<Pair<String, String>> =
        if (closed) emptyList() else root.listFiles().orEmpty().map { read(File(it, "left")) }
            .filter { it.size == 2 }.map { it[0] to it[1] }

    fun bytes(): Long = root.walk().filter { it.isFile }.sumOf { it.length() }
}
