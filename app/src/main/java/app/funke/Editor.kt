package app.funke

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Zuschneiden und Bemalen. Ab Android 9. */
@androidx.annotation.RequiresApi(28)
@Composable
fun ImageEditor(source: Uri, done: (Uri?) -> Unit) {
    val context = LocalContext.current
    fun load(): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, source)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.isMutableRequired = true
            val s = minOf(1f, 1600f / maxOf(info.size.width, info.size.height))
            d.setTargetSize(maxOf(1, (info.size.width * s).toInt()), maxOf(1, (info.size.height * s).toInt()))
        }
    }.getOrNull()
    var bitmap by remember { mutableStateOf(load()) }
    var version by remember { mutableIntStateOf(0) }
    var cropping by remember { mutableStateOf(false) }
    var color by remember { mutableStateOf(Color.Red) }
    var from by remember { mutableStateOf(Offset.Zero) }
    var to by remember { mutableStateOf(Offset.Zero) }
    var view by remember { mutableStateOf(Size(1f, 1f)) }
    Dialog({ done(null) }, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            val image = bitmap
            if (image == null) TextButton({ done(null) }) { Text("Bild kann nicht bearbeitet werden. Zurück") }
            else Column(Modifier.safeDrawingPadding().padding(12.dp)) {
                Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                    Canvas(Modifier.aspectRatio(image.width.toFloat() / image.height).pointerInput(image, cropping, color) {
                        detectDragGestures(onDragStart = { from = it; to = it }) { change, _ ->
                            val p = change.position
                            if (!cropping) {
                                val s = image.width.toFloat() / size.width
                                android.graphics.Canvas(image).drawLine(to.x * s, to.y * s, p.x * s, p.y * s, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                    this.color = color.toArgb(); strokeWidth = image.width / 90f; strokeCap = Paint.Cap.ROUND
                                })
                                version++
                            }
                            to = p
                        }
                    }) {
                        version // Neu zeichnen, wenn sich die Pixel ändern.
                        view = size
                        drawImage(image.asImageBitmap(), dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
                        if (cropping) drawRect(Color.White, Offset(minOf(from.x, to.x), minOf(from.y, to.y)),
                            Size(abs(to.x - from.x), abs(to.y - from.y)), style = Stroke(3.dp.toPx()))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ cropping = !cropping; from = Offset.Zero; to = Offset.Zero }) { Text(if (cropping) "✏️ Malen" else "✂️ Zuschneiden") }
                    if (cropping) TextButton({
                        val s = image.width / view.width
                        val x = (minOf(from.x, to.x) * s).toInt().coerceIn(0, image.width - 1)
                        val y = (minOf(from.y, to.y) * s).toInt().coerceIn(0, image.height - 1)
                        val w = (abs(to.x - from.x) * s).toInt().coerceAtMost(image.width - x)
                        val h = (abs(to.y - from.y) * s).toInt().coerceAtMost(image.height - y)
                        if (w > 20 && h > 20) {
                            bitmap = Bitmap.createBitmap(image, x, y, w, h).copy(Bitmap.Config.ARGB_8888, true)
                            cropping = false
                        }
                    }) { Text("Übernehmen") }
                    else listOf(Color.Red, Color.Yellow, Color.Green, Color.Blue, Color.White, Color.Black).forEach { c ->
                        Surface(onClick = { color = c }, color = c, shape = androidx.compose.foundation.shape.CircleShape,
                            border = androidx.compose.foundation.BorderStroke(if (c == color) 3.dp else 1.dp, Color.Gray),
                            modifier = Modifier.padding(2.dp).size(26.dp)) {}
                    }
                }
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    TextButton({ done(null) }) { Text("Abbrechen") }
                    TextButton({ bitmap = load(); version++ }) { Text("Zurücksetzen") }
                    Button({
                        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
                        val file = File(dir, "Bild-${System.currentTimeMillis()}.jpg")
                        file.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                        done(FileProvider.getUriForFile(context, "app.funke.files", file))
                    }) { Text("Fertig") }
                }
            }
        }
    }
}
