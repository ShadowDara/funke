@file:OptIn(ExperimentalMaterial3Api::class)
package app.funke

import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Vorschau für mehrere Anhänge mit je eigener Bildunterschrift. */
@Composable
fun SendPreview(m: Matrix, room: String, files: List<Uri>, close: () -> Unit) {
    val context = LocalContext.current
    val captions = remember(files) { mutableStateMapOf<Uri, String>() }
    var compress by remember { mutableStateOf(true) }
    val edited = remember(files) { mutableStateMapOf<Uri, Uri>() }
    var editing by remember { mutableStateOf<Uri?>(null) }
    editing?.let { original ->
        if (Build.VERSION.SDK_INT >= 28) ImageEditor(edited[original] ?: original) { result ->
            if (result != null) edited[original] = result
            editing = null
        }
    }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(12.dp)) {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(files) { original ->
                        val uri = edited[original] ?: original
                        val preview by produceState<Pair<String, ImageBitmap?>>("Datei" to null, uri) {
                            value = withContext(Dispatchers.IO) {
                                val name = runCatching {
                                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                                }.getOrNull() ?: "Datei"
                                val image = if (Build.VERSION.SDK_INT < 28) null else runCatching {
                                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
                                        d.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 600))
                                    }.asImageBitmap()
                                }.getOrNull()
                                name to image
                            }
                        }
                        preview.second?.let { Image(it, preview.first, Modifier.fillMaxWidth().height(200.dp)) } ?: Text("📄 ${preview.first}")
                        val mime = context.contentResolver.getType(uri).orEmpty()
                        if (Build.VERSION.SDK_INT >= 28 && mime.startsWith("image/") && mime != "image/gif")
                            TextButton({ editing = original }) { Text("✂️ Zuschneiden & bearbeiten") }
                        OutlinedTextField(captions[original].orEmpty(), { captions[original] = it }, Modifier.fillMaxWidth(),
                            placeholder = { Text("Bildunterschrift") })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(compress, { compress = it })
                    Text("Bilder komprimieren", Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    TextButton(close) { Text("Abbrechen") }
                    Button({
                        val small = compress
                        m.run { files.forEach { m.queueFile(room, edited[it] ?: it, caption = captions[it].orEmpty().trim(), compress = small) } }
                        close()
                    }) { Text("${files.size} senden") }
                }
            }
        }
    }
}
