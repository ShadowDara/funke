@file:OptIn(ExperimentalMaterial3Api::class)
package app.funke

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

data class Shared(val text: String, val files: List<Uri>)

@Suppress("DEPRECATION")
fun shared(intent: Intent): Shared? {
    val files = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        else -> return null
    // Nur fremde content://-Adressen: sonst ließen sich eigene App-Dateien verschicken.
    }.filter { it.scheme == "content" && it.authority?.substringAfter('@')?.startsWith("app.funke") != true }
    val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
    return if (files.isEmpty() && text.isBlank()) null else Shared(text, files)
}

@Composable
fun ShareScreen(m: Matrix, content: Shared, close: () -> Unit) {
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    var text by remember(content) { mutableStateOf(content.text) }
    BackHandler(onBack = close)
    Scaffold(
        topBar = {
            TopAppBar({ Column {
                Text("Senden an …")
                Text(if (chosen.isEmpty()) m.me else "${chosen.size} ausgewählt", style = MaterialTheme.typography.labelMedium)
            } }, navigationIcon = { IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Abbrechen") } })
        },
        bottomBar = {
            Column(Modifier.navigationBarsPadding().imePadding().padding(8.dp)) {
                if (content.files.isNotEmpty()) Text("${content.files.size} Datei(en)", Modifier.padding(8.dp))
                Row {
                    OutlinedTextField(text, { text = it }, Modifier.weight(1f), placeholder = { Text("Nachricht hinzufügen") }, maxLines = 4)
                    FilledIconButton({
                        val targets = chosen.toList()
                        val message = text.trim()
                        m.run {
                            for (room in targets) {
                                content.files.forEach { m.queueFile(room, it, compress = true) }
                                if (message.isNotEmpty()) m.queue(room, message, org.json.JSONObject().put("msgtype", "m.text").put("body", message))
                            }
                            m.info = "Wird gesendet"
                        }
                        close()
                    }, Modifier.padding(start = 8.dp).size(56.dp),
                        enabled = chosen.isNotEmpty() && (content.files.isNotEmpty() || text.isNotBlank())) {
                        Icon(Icons.AutoMirrored.Filled.Send, "Senden")
                    }
                }
            }
        }
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            items(m.rooms.values.filter { !it.invite }.sortedByDescending { it.msgs.lastOrNull()?.time ?: 0L }, key = { it.id }) { r ->
                val on = r.id in chosen
                ListItem(headlineContent = { Text(m.title(r), maxLines = 1) }, leadingContent = { LaunchedEffect(r.id) { m.loadRoom(r.id) }; Avatar(m.title(r), m, m.avatars[r.id].orEmpty()) },
                    trailingContent = { Checkbox(on, null) },
                    modifier = Modifier.clickable { chosen = if (on) chosen - r.id else chosen + r.id })
            }
        }
    }
}
