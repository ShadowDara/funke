package app.funke

import android.app.BroadcastOptions
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** Echter Push über UnifiedPush (Android-Protokoll AND_3), z. B. mit der App ntfy. */
object Push {
    private const val DISTRIBUTOR = "org.unifiedpush.android.distributor"
    private fun prefs(c: Context) = c.getSharedPreferences("push", 0)
    fun enabled(c: Context) = prefs(c).getString("distributor", null) != null

    fun distributors(c: Context): List<String> =
        c.packageManager.queryBroadcastReceivers(Intent("$DISTRIBUTOR.REGISTER"), 0).map { it.activityInfo.packageName }.distinct()

    /** Registriert jedes Konto einzeln. Wird bei jedem App-Start wiederholt. */
    fun register(c: Context, distributor: String? = prefs(c).getString("distributor", null)) {
        if (distributor == null) return
        prefs(c).edit().putString("distributor", distributor).apply()
        for (slot in slots(c)) {
            if (Vault.load(c.getSharedPreferences("session$slot", 0), "token") == null) continue
            val token = prefs(c).getString("token$slot", null)
                ?: UUID.randomUUID().toString().also { prefs(c).edit().putString("token$slot", it).apply() }
            val intent = Intent("$DISTRIBUTOR.REGISTER").setPackage(distributor).putExtra("token", token)
                .putExtra("pi", PendingIntent.getBroadcast(c, 0, Intent().setPackage("org.unifiedpush.dummy_app"), PendingIntent.FLAG_IMMUTABLE))
            if (Build.VERSION.SDK_INT >= 34)
                c.sendBroadcast(intent, null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle())
            else c.sendBroadcast(intent)
        }
    }

    fun disable(c: Context) {
        val distributor = prefs(c).getString("distributor", null) ?: return
        for (slot in slots(c)) {
            val token = prefs(c).getString("token$slot", null) ?: continue
            c.sendBroadcast(Intent("$DISTRIBUTOR.UNREGISTER").setPackage(distributor).putExtra("token", token))
            val endpoint = prefs(c).getString("endpoint$slot", null) ?: continue
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { Sessions.api(c, slot)("POST", "pushers/set", pusher(endpoint).put("kind", JSONObject.NULL)) }
            }
        }
        prefs(c).edit().clear().apply()
    }

    private fun pusher(endpoint: String) = JSONObject().put("pushkey", endpoint).put("app_id", "app.funke.android")

    suspend fun endpoint(c: Context, slot: String, endpoint: String) {
        val url = URL(endpoint)
        require(url.protocol == "https") { "Push-Adresse ohne HTTPS" }
        val gateway = "https://${url.authority}/_matrix/push/v1/notify"
        val check = URL(gateway).openConnection() as HttpURLConnection
        check.connectTimeout = 5000
        check.readTimeout = 5000
        val answer = JSONObject(check.inputStream.bufferedReader().use { it.readText() })
        require(answer.optJSONObject("unifiedpush")?.optString("gateway") == "matrix") { "Push-Server hat kein Matrix-Gateway" }
        Sessions.api(c, slot)("POST", "pushers/set", pusher(endpoint).put("kind", "http")
            .put("app_display_name", "Funke").put("device_display_name", "Android").put("lang", "de")
            .put("data", JSONObject().put("url", gateway).put("format", "event_id_only")))
        prefs(c).edit().putString("endpoint$slot", endpoint).apply()
    }

    fun slotFor(c: Context, token: String) = slots(c).firstOrNull { prefs(c).getString("token$it", null) == token }

    /* ---------- Klingeln ---------- */

    fun ring(c: Context, slot: String, room: String, name: String, remaining: Long) {
        val manager = c.getSystemService(NotificationManager::class.java)
        val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        manager.createNotificationChannel(NotificationChannel("call", "Anrufe", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(sound, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build())
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 800, 800)
        })
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).setAction("open")
            .setData(Uri.fromParts("funkecall", "$slot|$room", null)).putExtra("slot", slot).putExtra("room", room),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(c, "call").setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle(name).setContentText("Eingehender Anruf, zum Annehmen antippen")
            .setCategory(NotificationCompat.CATEGORY_CALL).setPriority(NotificationCompat.PRIORITY_MAX)
            .setContentIntent(open).setAutoCancel(true).setTimeoutAfter(remaining).build()
        n.flags = n.flags or Notification.FLAG_INSISTENT
        manager.notify("call|$slot|$room", 1, n)
    }

    fun stopRinging(c: Context, slot: String, room: String) =
        c.getSystemService(NotificationManager::class.java).cancel("call|$slot|$room", 1)
}

class PushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val token = intent.getStringExtra("token") ?: return
        val slot = Push.slotFor(app, token) ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action?.substringAfterLast('.')) {
                    "NEW_ENDPOINT" -> intent.getStringExtra("endpoint")?.let { runCatching { Push.endpoint(app, slot, it) } }
                    "MESSAGE" -> {
                        intent.getStringExtra("id")?.let { id ->
                            context.getSharedPreferences("push", 0).getString("distributor", null)?.let {
                                app.sendBroadcast(Intent("org.unifiedpush.android.distributor.MESSAGE_ACK")
                                    .setPackage(it).putExtra("token", token).putExtra("id", id))
                            }
                        }
                        // Der Inhalt ist nur ein Weckruf; die Nachrichten holen wir selbst.
                        Notify.checkAll(app)
                    }
                }
            } finally { pending.finish() }
        }
    }
}
