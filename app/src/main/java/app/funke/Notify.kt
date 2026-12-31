package app.funke

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.work.*
import kotlinx.coroutines.*
import java.util.concurrent.TimeUnit

class Notify(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        checkAll(applicationContext)
        return Result.success()
    }

    companion object {
        fun start(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("notify", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<Notify>(15, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        }

        @Synchronized
        fun checkAll(context: Context) {
            // Während eines Broadcasts gilt der Prozess als "im Vordergrund", daher eigener Merker.
            if (MainActivity.visible) return
            slots(context).forEach { slot -> runCatching { check(context, slot) } }
        }

        private fun check(context: Context, slot: String) {
            val prefs = context.getSharedPreferences("session$slot", 0)
            if (Vault.load(prefs, "token") == null) return
            val api = Sessions.api(context, slot)
            runBlocking {
                val list = api("GET", "notifications?limit=30", null).getJSONArray("notifications")
                val seen = prefs.getLong("seen", 0)
                val fresh = (0 until list.length()).map { list.getJSONObject(it) }
                    .filter { !it.optBoolean("read") && it.optLong("ts") > seen }
                for ((room, items) in fresh.sortedBy { it.optLong("ts") }.groupBy { it.getString("room_id") }) {
                    val name = runCatching {
                        api("GET", "rooms/${Uri.encode(room)}/state/m.room.name", null).getString("name")
                    }.getOrNull()?.ifBlank { null }
                    var invite = false
                    val names = mutableMapOf<String, String>()
                    for (item in items) {
                        val user = item.getJSONObject("event").getString("sender")
                        if (user !in names) names[user] = runCatching {
                            api("GET", "profile/${Uri.encode(user)}", null).getString("displayname")
                        }.getOrNull()?.ifBlank { null } ?: user.substringBefore(':').removePrefix("@")
                    }
                    val lines = items.map { item ->
                        var e = item.getJSONObject("event")
                        val sender = e.getString("sender")
                        if (e.optString("type") == "m.room.encrypted") e =
                            runCatching { Sessions.crypto(context, slot).decrypt(e, room) }.getOrNull() ?: e
                        invite = e.optString("type") == "m.room.member"
                        val content = e.optJSONObject("content")
                        // Spoiler gehören nicht in die Benachrichtigung.
                        val spoiler = parseHtml(content?.optString("formatted_body").orEmpty())?.takeIf { it.hasSpoiler }
                        val body = spoiler?.masked() ?: content?.optString("body").orEmpty()
                        val ringing = e.optString("type") == "m.call.invite"
                        val isPoll = e.optString("type").endsWith("poll.start")
                        Line(if (ringing) "📞 Eingehender Anruf, zum Annehmen antippen" else if (invite) "Einladung" else if (isPoll) "📊 Neue Umfrage" else body.ifEmpty { "🔒 Neue Nachricht" }, item.optLong("ts"),
                            names[sender])
                        .also {
                            val remaining = item.optLong("ts") + 60000 - System.currentTimeMillis()
                            if (ringing && remaining > 0) Push.ring(context, slot, room, names[sender]!!, remaining)
                        }
                    }
                    Notes.show(context, slot, room, name ?: lines.last().sender!!, name != null, lines,
                        items.last().getJSONObject("event").getString("event_id"), !invite)
                }
                if (fresh.isNotEmpty()) prefs.edit().putLong("seen", fresh.maxOf { it.optLong("ts") }).apply()
            }
        }

        fun build(context: Context, channel: String, title: String, text: String): Notification {
            val importance = if (channel == "msg") NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_MIN
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channel, if (channel == "msg") "Nachrichten" else "Hintergrunddienst", importance))
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            return Notification.Builder(context, channel).setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(title).setContentText(text).setContentIntent(open).setAutoCancel(true).build()
        }
    }
}

/** Dauerhafter Dienst, der etwa alle 20 Sekunden nachfragt. Liest nur /notifications, damit keine Schlüssel verloren gehen. */
class PushService : Service() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val note = Notify.build(this, "service", "Funke", "Sofort-Benachrichtigungen aktiv")
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, note)
        if (job == null) job = scope.launch {
            while (isActive) {
                Notify.checkAll(this@PushService)
                delay(20_000)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() = scope.cancel()

    companion object {
        fun enabled(context: Context) = context.getSharedPreferences("accounts", 0).getBoolean("push", false)

        fun set(context: Context, on: Boolean) {
            context.getSharedPreferences("accounts", 0).edit().putBoolean("push", on).apply()
            val intent = Intent(context, PushService::class.java)
            if (on) context.startForegroundService(intent) else context.stopService(intent)
        }
    }
}
