package app.funke

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import kotlinx.coroutines.*
import org.json.JSONObject

/** sender == null bedeutet: eigene Nachricht. */
class Line(val text: String, val time: Long, val sender: String?)

object Notes {
    private fun tag(slot: String, room: String) = "$slot|$room"
    private fun manager(c: Context) = c.getSystemService(NotificationManager::class.java)

    fun cancel(c: Context, slot: String, room: String) = manager(c).cancel(tag(slot, room), 1)

    fun cancelAll(c: Context, slot: String) = manager(c).activeNotifications
        .filter { it.tag?.startsWith("$slot|") == true }.forEach { manager(c).cancel(it.tag, it.id) }

    fun show(c: Context, slot: String, room: String, title: String?, group: Boolean, lines: List<Line>,
             event: String, canReply: Boolean, silent: Boolean = false) {
        manager(c).createNotificationChannel(NotificationChannel("msg", "Nachrichten", NotificationManager.IMPORTANCE_HIGH))
        val old = manager(c).activeNotifications.firstOrNull { it.tag == tag(slot, room) }?.notification
        val style = old?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }
            ?: NotificationCompat.MessagingStyle(Person.Builder().setName("Du").build())
                .setConversationTitle(if (group) title else null).setGroupConversation(group)
        lines.forEach { l -> style.addMessage(l.text, l.time, l.sender?.let { Person.Builder().setName(it).build() }) }

        fun intent(cls: Class<*>, action: String) = Intent(c, cls).setAction(action)
            .setData(Uri.fromParts("funke", tag(slot, room), null))
            .putExtra("slot", slot).putExtra("room", room).putExtra("event", event)
        fun broadcast(action: String, flags: Int) = PendingIntent.getBroadcast(c, 0, intent(ReplyReceiver::class.java, action),
            flags or PendingIntent.FLAG_UPDATE_CURRENT)

        // Eigener Kanal, falls für diesen Chat ein Ton eingestellt wurde.
        val channel = channelId(slot, room).takeIf { manager(c).getNotificationChannel(it) != null } ?: "msg"
        val b = NotificationCompat.Builder(c, channel).setSmallIcon(android.R.drawable.stat_notify_chat)
            .setStyle(style).setColor(0xFF008069.toInt()).setAutoCancel(true).setOnlyAlertOnce(silent)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(NotificationCompat.Builder(c, "msg").setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle("Funke").setContentText("Neue Nachricht").build())
            .setContentIntent(PendingIntent.getActivity(c, 0, intent(MainActivity::class.java, "open"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        if (canReply) {
            // Ein RemoteInput braucht einen veränderbaren PendingIntent.
            val mutable = if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            b.addAction(NotificationCompat.Action.Builder(android.R.drawable.ic_menu_send, "Antworten", broadcast("reply", mutable))
                .addRemoteInput(RemoteInput.Builder("reply").setLabel("Nachricht").build())
                .setAuthenticationRequired(true).build())
            b.addAction(0, "Als gelesen markieren", broadcast("read", PendingIntent.FLAG_IMMUTABLE))
        }
        manager(c).notify(tag(slot, room), 1, b.build())
    }
}

class ReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val slot = intent.getStringExtra("slot") ?: return
        val room = intent.getStringExtra("room") ?: return
        val event = intent.getStringExtra("event") ?: return
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence("reply")?.toString()?.trim()
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val api = Sessions.api(app, slot)
                suspend fun read() = api("POST", "rooms/${Uri.encode(room)}/receipt/${Privacy.receipt(app)}/${Uri.encode(event)}", JSONObject())
                if (intent.action == "read") {
                    Notes.cancel(app, slot, room)
                    runCatching { read() }
                } else if (!text.isNullOrEmpty()) {
                    val sent = runCatching {
                        val crypto = Sessions.crypto(app, slot)
                        // sendRoom verschlüsselt selbst, falls der Raum verschlüsselt ist.
                        crypto.io { crypto.sendRoom(room, "m.room.message", JSONObject().put("msgtype", "m.text").put("body", text)) }
                    }.isSuccess
                    val line = Line(if (sent) text else "⚠️ Nicht gesendet: $text", System.currentTimeMillis(), null)
                    Notes.show(app, slot, room, null, false, listOf(line), event, true, silent = true)
                    if (sent) runCatching { read() }
                }
            } finally { pending.finish() }
        }
    }
}
