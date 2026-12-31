package app.funke

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

private const val DRAFT = "app.funke.draft"
private const val SETTINGS = "app.funke.settings"
private const val MARK = "m.marked_unread"
private fun accountData(m: Matrix, room: String, type: String) =
    "user/${Uri.encode(m.me)}/rooms/${Uri.encode(room)}/account_data/$type"

fun Matrix.roomData(room: String, type: String, content: JSONObject) {
    if (type == DRAFT) storeDraft(room, content.optString("body"))
    if (type == MARK) storeMark(room, content.optBoolean("unread"))
}

fun Matrix.globalData(type: String, content: JSONObject) {
    if (type == "m.direct") saveDirect(content.keys().asSequence().flatMap { user ->
        val list = content.optJSONArray(user)
        (0 until (list?.length() ?: 0)).map { list!!.getString(it) }
    }.toSet())
    if (type == SETTINGS) listOf("receipts", "presence").forEach {
        if (content.has(it)) Privacy.set(getApplication(), it, content.getBoolean(it))
    }
}

/** Entwürfe aus verschlüsselten Chats bleiben auf dem Gerät, Kontodaten sind für den Server lesbar. */
fun Matrix.saveDraft(room: String, text: String) {
    if (drafts[room].orEmpty() == text || rooms[room] == null) return
    storeDraft(room, text)
    if (rooms[room]?.encrypted == false) run { call("PUT", accountData(this, room, DRAFT), JSONObject().put("body", text)) }
}

fun Matrix.markUnread(room: String, unread: Boolean) {
    storeMark(room, unread)
    run { call("PUT", accountData(this, room, MARK), JSONObject().put("unread", unread)) }
}

fun Matrix.pushSettings() = run {
    val content = JSONObject()
    listOf("receipts", "presence").forEach { content.put(it, Privacy.on(getApplication(), it)) }
    call("PUT", "user/${Uri.encode(me)}/account_data/$SETTINGS", content)
}

/** Stumm einschließlich Erwähnungen. "Stummschalten" allein lässt Erwähnungen durch. */
fun Matrix.muteAll(room: String) = run {
    val condition = JSONObject().put("kind", "event_match").put("key", "room_id").put("pattern", room)
    call("PUT", "pushrules/global/override/${Uri.encode(room)}",
        JSONObject().put("actions", JSONArray()).put("conditions", JSONArray().put(condition)))
    muteList(muted + room)
}

fun channelId(slot: String, room: String) = "chat|$slot|$room"

/** Ton, Vibration usw. stellt man im Android-Dialog für den Kanal dieses Chats ein. */
fun openSound(c: Context, slot: String, room: String, title: String) {
    c.getSystemService(NotificationManager::class.java)
        .createNotificationChannel(NotificationChannel(channelId(slot, room), title, NotificationManager.IMPORTANCE_HIGH))
    c.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
        .putExtra(Settings.EXTRA_CHANNEL_ID, channelId(slot, room)))
}
