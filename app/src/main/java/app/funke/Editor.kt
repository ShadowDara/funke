@file:OptIn(ExperimentalMaterial3Api::class)
package app.funke

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import kotlin.math.roundToInt

/** Editor, wo er möglich ist (ab Android 9); sonst wird das Bild unverändert übernommen. */
@Composable
fun CropPicture(source: Uri, aspect: Float, round: Boolean = false, done: (Uri?) -> Unit) {
    val context = LocalContext.current
    // Bewegte GIFs würden beim Zuschneiden stehen bleiben.
    if (android.os.Build.VERSION.SDK_INT >= 28 && context.contentResolver.getType(source) != "image/gif")
        ImageEditor(source, aspect, round, done)
    else LaunchedEffect(source) { done(source) }
}

private val ratios = listOf("Frei" to null, "1:1" to 1f, "4:3" to 4f / 3, "3:4" to 3f / 4, "16:9" to 16f / 9)

/** Zuschneiden, Drehen, Spiegeln und Bemalen. Mit [fixed] ist das Seitenverhältnis vorgegeben. Ab Android 9. */
@androidx.annotation.RequiresApi(28)
@Composable
fun ImageEditor(source: Uri, fixed: Float? = null, round: Boolean = false, done: (Uri?) -> Unit) {
    val context = LocalContext.current
    fun load(): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, source)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.isMutableRequired = true
            val s = minOf(1f, 1600f / maxOf(info.size.width, info.size.height))
            d.setTargetSize(maxOf(1, (info.size.width * s).toInt()), maxOf(1, (info.size.height * s).toInt()))
        }
    }.getOrNull()
    var bitmap by remember(source) { mutableStateOf(load()) }
    var version by remember { mutableIntStateOf(0) }
    var cropping by remember(source) { mutableStateOf(fixed != null) }
    var aspect by remember(source) { mutableStateOf(fixed) }
    var frame by remember(source) { mutableStateOf<Frame?>(null) }
    var color by remember { mutableStateOf(Color.Red) }

    fun current(image: Bitmap) = frame ?: fullFrame(image.width.toFloat(), image.height.toFloat(), aspect)
    fun cut(image: Bitmap): Bitmap {
        val f = current(image)
        val x = f.left.roundToInt().coerceIn(0, image.width - 1)
        val y = f.top.roundToInt().coerceIn(0, image.height - 1)
        val w = f.width.roundToInt().coerceIn(1, image.width - x)
        val h = f.height.roundToInt().coerceIn(1, image.height - y)
        return Bitmap.createBitmap(image, x, y, w, h).copy(Bitmap.Config.ARGB_8888, true)
    }
    fun turn(image: Bitmap, change: android.graphics.Matrix.() -> Unit) {
        val matrix = android.graphics.Matrix().apply(change)
        bitmap = Bitmap.createBitmap(image, 0, 0, image.width, image.height, matrix, true).copy(Bitmap.Config.ARGB_8888, true)
        frame = null
    }

    Dialog({ done(null) }, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            val image = bitmap
            if (image == null) TextButton({ done(null) }) { Text("Bild kann nicht bearbeitet werden. Zurück") }
            else Column(Modifier.safeDrawingPadding().padding(12.dp)) {
                Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                    Canvas(Modifier.aspectRatio(image.width.toFloat() / image.height).pointerInput(image, cropping, color, aspect) {
                        var handle = Handle.MOVE
                        var last = Offset.Zero
                        detectDragGestures(onDragStart = { start ->
                            last = start
                            val s = image.width.toFloat() / size.width
                            handle = handleAt(current(image), start.x * s, start.y * s, 32.dp.toPx() * s)
                        }) { change, _ ->
                            val p = change.position
                            val s = image.width.toFloat() / size.width
                            if (cropping) frame = dragFrame(current(image), handle, (p.x - last.x) * s, (p.y - last.y) * s,
                                image.width.toFloat(), image.height.toFloat(), aspect)
                            else {
                                android.graphics.Canvas(image).drawLine(last.x * s, last.y * s, p.x * s, p.y * s,
                                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                        this.color = color.toArgb(); strokeWidth = image.width / 90f; strokeCap = Paint.Cap.ROUND
                                    })
                                version++
                            }
                            last = p
                        }
                    }) {
                        version // Neu zeichnen, wenn sich die Pixel ändern.
                        drawImage(image.asImageBitmap(), dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
                        if (cropping) {
                            val s = size.width / image.width
                            val f = current(image)
                            val at = Offset(f.left * s, f.top * s)
                            val box = Size(f.width * s, f.height * s)
                            val shade = Color.Black.copy(alpha = 0.55f)
                            drawRect(shade, Offset.Zero, Size(size.width, at.y))
                            drawRect(shade, Offset(0f, at.y + box.height), Size(size.width, maxOf(0f, size.height - at.y - box.height)))
                            drawRect(shade, Offset(0f, at.y), Size(at.x, box.height))
                            drawRect(shade, Offset(at.x + box.width, at.y), Size(maxOf(0f, size.width - at.x - box.width), box.height))
                            drawRect(Color.White, at, box, style = Stroke(2.dp.toPx()))
                            // Runde Vorschau, so wie das Profilbild später erscheint.
                            if (round) drawOval(Color.White, at, box, style = Stroke(1.dp.toPx()))
                            for (x in listOf(at.x, at.x + box.width)) for (y in listOf(at.y, at.y + box.height))
                                drawCircle(Color.White, 8.dp.toPx(), Offset(x, y))
                        }
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ turn(image) { postRotate(90f) } }) { Text("⟳ Drehen") }
                    TextButton({ turn(image) { postScale(-1f, 1f) } }) { Text("⇋ Spiegeln") }
                    if (fixed == null) {
                        TextButton({
                            if (cropping) { if (frame != null || aspect != null) bitmap = cut(image); frame = null; aspect = null }
                            cropping = !cropping
                        }) { Text(if (cropping) "✓ Zuschnitt übernehmen" else "✂️ Zuschneiden") }
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    if (cropping && fixed == null) ratios.forEach { (label, value) ->
                        FilterChip(aspect == value, { aspect = value; frame = null }, { Text(label) }, Modifier.padding(end = 6.dp))
                    }
                    if (!cropping) listOf(Color.Red, Color.Yellow, Color.Green, Color.Blue, Color.White, Color.Black).forEach { c ->
                        Surface(onClick = { color = c }, color = c, shape = androidx.compose.foundation.shape.CircleShape,
                            border = androidx.compose.foundation.BorderStroke(if (c == color) 3.dp else 1.dp, Color.Gray),
                            modifier = Modifier.padding(2.dp).size(26.dp)) {}
                    }
                }
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    TextButton({ done(null) }) { Text("Abbrechen") }
                    TextButton({ bitmap = load(); frame = null; aspect = fixed; cropping = fixed != null; version++ }) { Text("Zurücksetzen") }
                    Button({
                        // Ein noch offener Zuschnitt wird gleich mit übernommen.
                        val result = if (cropping) cut(image) else image
                        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
                        val file = File(dir, "Bild-${System.currentTimeMillis()}.jpg")
                        file.outputStream().use { result.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                        done(FileProvider.getUriForFile(context, "app.funke.files", file))
                    }) { Text("Fertig") }
                }
            }
        }
    }
}
