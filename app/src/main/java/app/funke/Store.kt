package app.funke

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Verschlüsselter Zwischenspeicher: Räume, letzte Nachrichten und Sync-Position. */
object Store {
    fun save(file: File, since: String, rooms: List<Room>) {
        val list = JSONArray()
        for (r in rooms) {
            val msgs = JSONArray()
            r.msgs.takeLast(100).forEach {
                msgs.put(JSONArray(listOf(it.id, it.sender, it.body, it.time, it.type, it.url, it.raw, it.ref, it.data, it.thread)))
            }
            // Wurde gekürzt, passt die alte Verlaufsposition nicht mehr.
            list.put(JSONObject().put("id", r.id).put("name", r.name).put("unread", r.unread)
                .put("reads", JSONObject(r.reads)).put("tags", JSONArray(r.tags.toList())).put("pinned", JSONArray(r.pinned)).put("encrypted", r.encrypted).put("invite", r.invite).put("space", r.space).put("status", r.status).put("successor", r.successor).put("left", r.left)
                .put("prev", if (r.msgs.size <= 100) r.prev else null).put("msgs", msgs))
        }
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(Vault.seal(JSONObject().put("since", since).put("rooms", list).toString().toByteArray()))
        tmp.renameTo(file)
    }

    private fun strings(o: JSONObject, name: String) =
        o.optJSONArray(name)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()

    fun load(file: File): Pair<String, List<Room>>? = runCatching {
        val json = JSONObject(String(Vault.open(file.readBytes())))
        val list = json.getJSONArray("rooms")
        json.getString("since") to (0 until list.length()).map { i ->
            val r = list.getJSONObject(i)
            val m = r.getJSONArray("msgs")
            val msgs = (0 until m.length()).map { j ->
                val a = m.getJSONArray(j)
                Msg(a.getString(0), a.getString(1), a.getString(2), a.getLong(3), a.getString(4), a.getString(5), a.getString(6), a.optString(7), a.optString(8), a.optString(9))
            }
            Room(r.getString("id"), r.getString("name"), msgs, r.getInt("unread"), r.getBoolean("encrypted"),
                r.getBoolean("invite"), r.optString("prev").ifEmpty { null },
                r.optJSONObject("reads")?.let { o -> o.keys().asSequence().associateWith { o.getString(it) } } ?: emptyMap(),
                strings(r, "tags").toSet(), strings(r, "pinned"), r.optBoolean("space"), r.optString("status"), r.optString("successor"), r.optBoolean("left"))
        }
    }.getOrNull()
}
