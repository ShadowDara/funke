package app.funke

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val link = Regex("""https?://[^\s<>"]*[^\s<>".,;:!?)\]]""")

@Composable
fun ChatBrowser(m: Matrix, room: Room, view: (Msg) -> Unit, save: (Msg) -> Unit, close: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    val all = visible(room.msgs).map { it.first }.filter { it.sender !in m.ignored }.asReversed()
    val uri = LocalUriHandler.current
    AlertDialog(onDismissRequest = close, title = { Text(m.title(room)) },
        text = {
            Column(Modifier.height(440.dp)) {
                ScrollableTabRow(tab, edgePadding = 0.dp) {
                    listOf("Medien", "Links", "Dokumente").forEachIndexed { i, label ->
                        Tab(tab == i, { tab = i }, text = { Text(label) })
                    }
                }
                Box(Modifier.weight(1f)) {
                    if (tab == 0) LazyVerticalGrid(GridCells.Fixed(3), horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        items(all.filter { (it.type == "m.image" || it.type == "m.video") && it.url.isNotEmpty() }, key = { it.id }) { msg ->
                            Box(Modifier.aspectRatio(1f).clickable { view(msg) }) {
                                if (msg.type == "m.image") Picture(m, msg.url, { view(msg) }) {} else Text("▶ Video", Modifier.padding(8.dp))
                            }
                        }
                    } else LazyColumn(Modifier.fillMaxSize()) {
                        val hits: List<Pair<Msg, String>> = when (tab) {
                            1 -> all.flatMap { msg -> link.findAll(msg.body).map { msg to it.value }.toList() }
                            else -> all.filter { it.type == "m.file" }.map { it to it.body }
                        }
                        items(hits) { (msg, label) ->
                            Column(Modifier.fillMaxWidth().clickable {
                                if (tab == 1) runCatching { uri.openUri(label) } else save(msg)
                            }.padding(vertical = 8.dp)) {
                                Text(m.name(msg.sender) + " · " + time(msg.time), style = MaterialTheme.typography.labelMedium)
                                Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                // Zeigt nur den geladenen Verlauf.
                if (room.prev != null) TextButton({ m.older(room.id) }) { Text("Ältere Nachrichten einbeziehen") }
            }
        },
        confirmButton = { TextButton(close) { Text("Schließen") } })
}

/** Nur für unverschlüsselte Chats: der Server erfährt dabei die Adresse. */
@Composable
fun LinkPreview(m: Matrix, body: String) {
    val url = remember(body) { link.find(body)?.value } ?: return
    val data by produceState<org.json.JSONObject?>(null, url) {
        value = runCatching { m.call("GET", "/v1/media/preview_url?url=${Uri.encode(url)}") }.getOrNull()
    }
    val d = data ?: return
    val title = d.optString("og:title")
    if (title.isEmpty()) return
    val uri = LocalUriHandler.current
    val open = { runCatching { uri.openUri(url) }; Unit }
    Column(Modifier.clickable(onClick = open).padding(vertical = 4.dp)) {
        val image = d.optString("og:image")
        if (image.startsWith("mxc://")) Picture(m, image, open) {}
        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(d.optString("og:description"), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
