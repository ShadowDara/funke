package app.funke

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Chat-Hintergrund: ein Standard für alle Chats, je Chat überschreibbar. Gilt nur auf diesem Gerät. */
object Wallpaper {
    const val ALL = "all"
    private var version by mutableIntStateOf(0)
    private fun prefs(c: Context) = c.getSharedPreferences("wallpaper", 0)
    private fun file(c: Context, scope: String) = File(c.filesDir, "wallpaper/${scope.hashCode()}-${scope.length}.img")

    /** "#rrggbb", "image:<Zeit>" oder null. */
    fun value(c: Context, scope: String): String? { version; return prefs(c).getString(scope, null) }

    fun set(c: Context, scope: String, value: String?) {
        prefs(c).edit().putString(scope, value).apply()
        if (value == null || !value.startsWith("image")) file(c, scope).delete()
        version++
    }

    suspend fun setImage(c: Context, scope: String, source: Uri) {
        withContext(Dispatchers.IO) {
            val target = file(c, scope).apply { parentFile!!.mkdirs() }
            c.contentResolver.openInputStream(source)!!.use { input -> target.outputStream().use { input.copyTo(it) } }
        }
        set(c, scope, "image:${System.currentTimeMillis()}")
    }

    fun load(c: Context, scope: String): ImageBitmap? {
        val path = file(c, scope).path
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        o.inSampleSize = 1
        while (maxOf(o.outWidth, o.outHeight) / o.inSampleSize > 2000) o.inSampleSize *= 2
        o.inJustDecodeBounds = false
        return BitmapFactory.decodeFile(path, o)?.asImageBitmap()
    }
}

private fun parse(hex: String) = Color(0xFF000000 or hex.substring(1).toLong(16))

/** Liegt hinter den Nachrichten; ohne Auswahl bleibt die Farbe des Designs sichtbar. */
@Composable
fun WallpaperLayer(room: String) {
    val context = LocalContext.current
    val scope = if (Wallpaper.value(context, room) != null) room else Wallpaper.ALL
    val value = Wallpaper.value(context, scope) ?: return
    if (value.startsWith("#")) Box(Modifier.fillMaxSize().background(parse(value)))
    else {
        val image by produceState<ImageBitmap?>(null, scope, value) {
            this.value = withContext(Dispatchers.IO) { Wallpaper.load(context, scope) }
        }
        image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

private val colours = listOf("#efe7de", "#d6e9ff", "#e3f4e1", "#f8e1e7", "#0b141a", "#1f2a36", "#2b1f36")

@Composable
fun WallpaperDialog(scope: String, close: () -> Unit) {
    val context = LocalContext.current
    val work = rememberCoroutineScope()
    var error by remember { mutableStateOf("") }
    var cropping by remember { mutableStateOf<Uri?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { cropping = it }
    // Zuschnitt im Format des Bildschirms, damit hinterher nichts abgeschnitten wird.
    val screen = context.resources.displayMetrics
    cropping?.let { source ->
        CropPicture(source, screen.widthPixels.toFloat() / screen.heightPixels) { result ->
            cropping = null
            if (result != null) work.launch {
                try { Wallpaper.setImage(context, scope, result); close() }
                catch (e: java.io.IOException) { error = "Bild konnte nicht geladen werden" }
            }
        }
    }
    AlertDialog(onDismissRequest = close,
        title = { Text(if (scope == Wallpaper.ALL) "Hintergrund für alle Chats" else "Hintergrund dieses Chats") },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    colours.forEach {
                        Box(Modifier.size(32.dp).background(parse(it), CircleShape)
                            .clickable { Wallpaper.set(context, scope, it); close() })
                    }
                }
                TextButton({ pick.launch("image/*") }) { Text("Foto aus der Galerie") }
                TextButton({ Wallpaper.set(context, scope, null); close() }) {
                    Text(if (scope == Wallpaper.ALL) "Standard" else "Wie alle Chats")
                }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(close) { Text("Schließen") } })
}
