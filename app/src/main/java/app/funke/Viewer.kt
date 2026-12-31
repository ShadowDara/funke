package app.funke

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun MediaViewer(m: Matrix, msg: Msg, save: () -> Unit, close: () -> Unit) {
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black), Alignment.Center) {
            if (msg.type == "m.video") VideoPlayer(m, msg.url) else ZoomImage(m, msg.url)
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().safeDrawingPadding(), Arrangement.SpaceBetween) {
                TextButton(close) { Text("✕ Schließen", color = Color.White) }
                TextButton(save) { Text("Speichern", color = Color.White) }
            }
        }
    }
}

@Composable
private fun ZoomImage(m: Matrix, url: String) {
    var failed by remember { mutableStateOf(false) }
    val bitmap by produceState<ImageBitmap?>(null, url) {
        value = runCatching {
            val bytes = m.download(url)
            withContext(Dispatchers.Default) {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                while (maxOf(o.outWidth, o.outHeight) / o.inSampleSize > 2560) o.inSampleSize *= 2
                o.inJustDecodeBounds = false
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)!!.asImageBitmap()
            }
        }.onFailure { failed = true }.getOrNull()
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    bitmap?.let {
        Image(it, "Bild", Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 6f)
                    offset = if (scale == 1f) Offset.Zero else offset + pan
                }
            }
            .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y))
    } ?: if (failed) Text("Laden fehlgeschlagen", color = Color.White) else CircularProgressIndicator()
}

@Composable
private fun VideoPlayer(m: Matrix, url: String) {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    val file by produceState<File?>(null, url) {
        val target = File.createTempFile("video", ".mp4", context.cacheDir)
        try {
            val bytes = m.download(url)
            withContext(Dispatchers.IO) { target.writeBytes(bytes) }
            value = target
            awaitDispose { target.delete() }
        } catch (e: kotlinx.coroutines.CancellationException) { target.delete(); throw e }
        catch (e: Exception) { target.delete(); failed = true }
    }
    file?.let { f ->
        AndroidView({ c ->
            VideoView(c).apply {
                setMediaController(MediaController(c).also { it.setAnchorView(this) })
                setOnErrorListener { _, _, _ -> failed = true; true }
                setVideoPath(f.path)
                start()
            }
        }, Modifier.fillMaxSize().wrapContentSize())
    }
    if (failed) Text("Video kann nicht abgespielt werden", color = Color.White)
    else if (file == null) CircularProgressIndicator()
}

private class Capture(val video: Boolean) : ActivityResultContracts.TakePicture() {
    override fun createIntent(context: Context, input: Uri): Intent {
        if (!video) return super.createIntent(context, input)
        return Intent(MediaStore.ACTION_VIDEO_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, input)
            .putExtra(MediaStore.EXTRA_SIZE_LIMIT, 19_000_000L)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }
}

@Composable
fun CameraButton(m: Matrix, room: String) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var path by rememberSaveable { mutableStateOf("") }
    var video by rememberSaveable { mutableStateOf(false) }

    fun uri(f: File) = FileProvider.getUriForFile(context, "app.funke.files", f)
    var shot by remember { mutableStateOf<Uri?>(null) }
    shot?.let { SendPreview(m, room, listOf(it)) { shot = null } }
    fun done(ok: Boolean) {
        val f = File(path)
        if (!video) {
            if (ok && f.length() > 0) shot = uri(f) else f.delete()
            return
        }
        // Manche Kamera-Apps melden bei Videos keinen Erfolg, obwohl die Datei da ist.
        if ((ok || video) && f.length() > 0) m.upload(room, uri(f)).invokeOnCompletion { f.delete() } else f.delete()
    }
    val photo = rememberLauncherForActivityResult(Capture(false)) { done(it) }
    val film = rememberLauncherForActivityResult(Capture(true)) { done(it) }
    fun launch() {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        // Alte Aufnahmen aufräumen, die nach der Vorschau liegen geblieben sind.
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() }
        val f = File(dir, (if (video) "Video-" else "Foto-") + System.currentTimeMillis() + if (video) ".mp4" else ".jpg")
        path = f.path
        runCatching { (if (video) film else photo).launch(uri(f)) }.onFailure { m.error = "Keine Kamera-App gefunden" }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) launch() }
    fun pick(asVideo: Boolean) {
        menu = false
        video = asVideo
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) launch()
        else permission.launch(Manifest.permission.CAMERA)
    }
    Box {
        IconButton({ menu = true }) { Text("📷") }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("Foto") }, { pick(false) })
            DropdownMenuItem({ Text("Video") }, { pick(true) })
        }
    }
}
