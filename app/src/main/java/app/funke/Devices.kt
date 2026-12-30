package app.funke

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

private data class Device(val id: String, val name: String, val seen: Long)

/** Meldet ein Gerät ab. Der Server verlangt dafür meist noch einmal das Passwort. */
private suspend fun Matrix.removeDevice(id: String, password: String) {
    val path = "devices/${Uri.encode(id)}"
    try { call("DELETE", path, JSONObject()) }
    catch (e: ApiError) {
        val session = e.reply.optString("session")
        if (session.isEmpty()) throw e
        call("DELETE", path, JSONObject().put("auth", JSONObject()
            .put("type", "m.login.password")
            .put("identifier", JSONObject().put("type", "m.id.user").put("user", me))
            .put("password", password)
            .put("session", session)))
    }
}

@Composable
fun DevicesDialog(m: Matrix, close: () -> Unit) {
    var list by remember { mutableStateOf(emptyList<Device>()) }
    var current by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    var removing by remember { mutableStateOf<Device?>(null) }
    LaunchedEffect(reload) {
        m.run {
            current = m.call("GET", "account/whoami").optString("device_id")
            val a = m.call("GET", "devices").getJSONArray("devices")
            list = (0 until a.length()).map { a.getJSONObject(it) }.map {
                Device(it.getString("device_id"), if (it.isNull("display_name")) "" else it.optString("display_name"),
                    it.optLong("last_seen_ts"))
            }.sortedByDescending { it.seen }
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text("Verknüpfte Geräte") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                m.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                list.forEach { d ->
                    Text(d.name.ifEmpty { d.id } + if (d.id == current) " · dieses Gerät" else "",
                        Modifier.padding(top = 12.dp))
                    Text(d.id + if (d.seen > 0) " · zuletzt aktiv " +
                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(d.seen)) else "",
                        style = MaterialTheme.typography.bodySmall)
                    // Das eigene Gerät wird über "Abmelden" entfernt.
                    if (d.id != current) TextButton({ removing = d }) { Text("Abmelden") }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Schließen") } })
    removing?.let { d ->
        var password by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("${d.name.ifEmpty { d.id }} abmelden?") },
            text = {
                OutlinedTextField(password, { password = it }, label = { Text("Passwort") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
            },
            confirmButton = { TextButton({
                val secret = password
                removing = null
                m.run { m.removeDevice(d.id, secret); reload++ }
            }) { Text("Abmelden") } },
            dismissButton = { TextButton({ removing = null }) { Text("Abbrechen") } })
    }
}
