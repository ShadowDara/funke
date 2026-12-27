package app.funke

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/** Fragt Mikrofon (und bei Video die Kamera) an und führt danach die Aktion aus. */
@Composable
fun withCallPermission(): (Boolean, () -> Unit) -> Unit {
    val context = LocalContext.current
    var action by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it.values.all { ok -> ok }) action?.invoke()
    }
    return { video, run ->
        val needed = listOfNotNull(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA.takeIf { video })
        if (needed.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) run()
        else { action = run; launcher.launch(needed.toTypedArray()) }
    }
}

@Composable
private fun Video(track: VideoTrack, modifier: Modifier, small: Boolean) = key(track) {
    val context = LocalContext.current
    val view = remember {
        SurfaceViewRenderer(context).apply {
            init(Calls.egl.eglBaseContext, null)
            setZOrderMediaOverlay(small)
            setMirror(small)
        }
    }
    DisposableEffect(view) {
        track.addSink(view)
        onDispose { runCatching { track.removeSink(view) }; view.release() }
    }
    AndroidView({ view }, modifier)
}

@Composable
fun CallScreen(call: Call) {
    val permit = withCallPermission()
    val view = LocalView.current
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    BackHandler {} // Verlassen nur über "Auflegen"
    Surface(Modifier.fillMaxSize(), color = Color(0xFF0B141A), contentColor = Color.White) {
        Box(Modifier.fillMaxSize()) {
            call.remoteVideo?.let { Video(it, Modifier.fillMaxSize(), false) }
            call.localVideo?.let { Video(it, Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(12.dp).size(110.dp, 160.dp), true) }
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (call.remoteVideo == null) { Spacer(Modifier.height(48.dp)); Avatar(call.title) }
                Text(call.title, style = MaterialTheme.typography.headlineMedium)
                Text(call.status)
                Spacer(Modifier.weight(1f))
                if (!call.ringing) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ call.toggleMute() }) { Text(if (call.muted) "🔇 Stumm" else "🎤 Mikro") }
                    FilledTonalButton({ call.toggleSpeaker() }) { Text(if (call.speaker) "🔊 Laut" else "📱 Hörer") }
                    if (call.video) FilledTonalButton({ call.switchCamera() }) { Text("🔄") }
                }
                Row(Modifier.padding(top = 16.dp), Arrangement.spacedBy(32.dp)) {
                    Button({ call.hangUp() }, colors = ButtonDefaults.buttonColors(Color(0xFFEA0038), Color.White)) {
                        Text(if (call.ringing) "Ablehnen" else "Auflegen")
                    }
                    if (call.ringing) Button({ permit(call.video) { call.accept() } },
                        colors = ButtonDefaults.buttonColors(Color(0xFF00A884), Color.White)) { Text("Annehmen") }
                }
            }
        }
    }
}
