@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.funke

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** Halten zum Aufnehmen: nach links wischen verwirft, nach oben sperrt. */
@Composable
fun RowScope.VoiceButton(m: Matrix, room: String, onRecording: (Boolean) -> Unit) {
    val context = LocalContext.current
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var file by remember { mutableStateOf<File?>(null) }
    var started by remember { mutableLongStateOf(0L) }
    var recorded by remember { mutableLongStateOf(0L) } // Zeit vor der letzten Pause
    var millis by remember { mutableLongStateOf(0L) }
    var locked by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    val levels = remember { mutableStateListOf<Int>() }
    val opus = Build.VERSION.SDK_INT >= 29

    fun elapsed() = recorded + if (paused) 0L else SystemClock.elapsedRealtime() - started

    fun finish(send: Boolean) {
        val r = recorder ?: return
        val length = elapsed()
        recorder = null
        onRecording(false)
        val ok = runCatching { r.stop() }.isSuccess // schlägt bei sehr kurzen Aufnahmen fehl
        r.release()
        val f = file ?: return
        if (send && ok && length >= 700) {
            // Auf höchstens 50 Balken im Bereich 0..1024 verdichten.
            val wave = levels.chunked(maxOf(1, (levels.size + 49) / 50)).map { (it.max() / 32).coerceIn(0, 1024) }
            m.upload(room, Uri.fromFile(f), if (opus) "audio/ogg" else "audio/mp4", length, wave)
                .invokeOnCompletion { f.delete() }
        } else f.delete()
    }

    fun start() {
        val f = File.createTempFile("voice", if (opus) ".ogg" else ".m4a", context.cacheDir)
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        runCatching {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(if (opus) MediaRecorder.OutputFormat.OGG else MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(if (opus) MediaRecorder.AudioEncoder.OPUS else MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(48000)
            r.setAudioEncodingBitRate(32000)
            r.setOutputFile(f.path)
            r.prepare()
            r.start()
            file = f
            started = SystemClock.elapsedRealtime()
            recorded = 0; millis = 0; locked = false; paused = false; levels.clear()
            recorder = r
            onRecording(true)
        }.onFailure { r.release(); f.delete(); m.error = "Aufnahme nicht möglich" }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    DisposableEffect(room) { onDispose { finish(false) } }
    LaunchedEffect(recorder) {
        while (recorder != null) {
            if (!paused) { millis = elapsed(); recorder?.let { levels.add(it.maxAmplitude) } }
            delay(100)
        }
    }

    if (recorder != null) Column(Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("● ${millis / 60000}:${(millis / 1000 % 60).toString().padStart(2, '0')}  ", color = MaterialTheme.colorScheme.error)
            Waveform(levels.takeLast(40).map { it / 32 }, 1f, Modifier.weight(1f).height(32.dp))
        }
        if (locked) Row {
            TextButton({ finish(false) }) { Text("Verwerfen") }
            TextButton({
                runCatching {
                    if (paused) { recorder?.resume(); started = SystemClock.elapsedRealtime() }
                    else { recorder?.pause(); recorded = elapsed() }
                    paused = !paused
                }
            }) { Text(if (paused) "Fortsetzen" else "Pause") }
        } else Text("‹ wischen: verwerfen · ︿ sperren", style = MaterialTheme.typography.labelSmall)
    }

    val button = Modifier.padding(start = 8.dp).size(56.dp)
    if (locked && recorder != null) FilledIconButton({ finish(true) }, button) { Text("➤") }
    else Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = button.pointerInput(room) {
        awaitEachGesture {
            val down = awaitFirstDown()
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                permission.launch(Manifest.permission.RECORD_AUDIO)
                return@awaitEachGesture
            }
            start()
            while (recorder != null) {
                val change = awaitPointerEvent().changes.first()
                val d = change.position - down.position
                change.consume()
                if (d.x < -100.dp.toPx()) finish(false)
                else if (d.y < -80.dp.toPx()) { locked = true; break }
                else if (!change.pressed) finish(true)
            }
        }
    }) { Box(contentAlignment = Alignment.Center) { Text("🎤") } }
}

@Composable
fun Waveform(levels: List<Int>, progress: Float, modifier: Modifier) {
    val active = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        val step = size.width / maxOf(levels.size, 1)
        levels.forEachIndexed { i, level ->
            val h = maxOf(2.dp.toPx(), size.height * (level / 1024f).coerceIn(0f, 1f))
            drawRect(if (i < progress * levels.size) active else active.copy(alpha = 0.35f),
                Offset(i * step, (size.height - h) / 2), Size(step * 0.6f, h))
        }
    }
}

@Composable
fun PlayButton(m: Matrix, url: String, wave: String = "") {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var loading by remember { mutableStateOf(false) }
    var temp by remember { mutableStateOf<File?>(null) }
    var speed by remember { mutableFloatStateOf(1f) }

    fun stop() {
        player?.release()
        player = null
        temp?.delete()
    }
    DisposableEffect(url) { onDispose { stop() } }
    var progress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(player) {
        progress = 0f
        while (player != null) {
            runCatching { player?.let { progress = it.currentPosition.toFloat() / maxOf(1, it.duration) } }
            delay(100)
        }
    }
    val bars = wave.split(',').mapNotNull { it.toIntOrNull() }
    if (bars.isNotEmpty()) Waveform(bars, progress, Modifier.width(220.dp).height(32.dp))

    TextButton({
        if (player != null) stop() else scope.launch {
            loading = true
            runCatching {
                val f = File.createTempFile("play", null, context.cacheDir).also { temp = it }
                f.writeBytes(m.download(url))
                player = MediaPlayer().apply {
                    setDataSource(f.path)
                    setOnCompletionListener { stop() }
                    prepare()
                    start()
                    playbackParams = playbackParams.setSpeed(speed)
                }
            }.onFailure { stop(); m.error = "Wiedergabe nicht möglich" }
            loading = false
        }
    }, enabled = !loading) { Text(if (player != null) "⏹ Stopp" else "▶ Abspielen") }
    TextButton({
        speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; 2f -> 0.5f; else -> 1f }
        player?.let { it.playbackParams = it.playbackParams.setSpeed(speed) }
    }) { Text(mapOf(0.5f to "0,5×", 1f to "1×", 1.5f to "1,5×", 2f to "2×").getValue(speed)) }
}
