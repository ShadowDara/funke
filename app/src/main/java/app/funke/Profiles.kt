@file:OptIn(ExperimentalMaterial3Api::class)
package app.funke

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import org.json.JSONObject

private val pictures = LruCache<String, ImageBitmap>(100)

@Composable
fun Avatar(name: String, m: Matrix? = null, mxc: String = "") {
    val bitmap by produceState<ImageBitmap?>(pictures.get(mxc), mxc) {
        value = pictures.get(mxc)
        if (value == null && m != null && mxc.startsWith("mxc://")) value = runCatching {
            val bytes = m.thumbnail(mxc)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()?.also { pictures.put(mxc, it) }
        }.getOrNull()
    }
    Box(Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), Alignment.Center) {
        bitmap?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            ?: Text(name.trimStart('#', '@', '!').take(1).uppercase(), style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
fun ProfileDialog(m: Matrix, close: () -> Unit) {
    var name by remember { mutableStateOf(m.profiles[m.me]?.first.orEmpty()) }
    var picture by remember { mutableStateOf<Uri?>(null) }
    LaunchedEffect(m.me) {
        runCatching { m.call("GET", "profile/${Uri.encode(m.me)}") }.getOrNull()?.let {
            m.profiles[m.me] = it.optString("displayname") to it.optString("avatar_url")
            if (name.isEmpty()) name = it.optString("displayname")
        }
    }
    var cropping by remember { mutableStateOf<Uri?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { cropping = it }
    cropping?.let { source -> CropPicture(source, 1f, round = true) { if (it != null) picture = it; cropping = null } }
    AlertDialog(onDismissRequest = close, title = { Text("Profil") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(name.ifEmpty { m.me }, m, m.profiles[m.me]?.second.orEmpty())
                TextButton({ pick.launch("image/*") }) { Text(if (picture == null) "Profilbild wählen" else "Bild ausgewählt ✓") }
                OutlinedTextField(name, { name = it }, label = { Text("Anzeigename") }, singleLine = true)
            }
        },
        confirmButton = { TextButton({
            val newName = name.trim()
            val image = picture
            m.run {
                val path = "profile/${Uri.encode(m.me)}"
                m.call("PUT", "$path/displayname", JSONObject().put("displayname", newName))
                var avatar = m.profiles[m.me]?.second.orEmpty()
                if (image != null) {
                    avatar = m.uploadAvatar(image)
                    m.call("PUT", "$path/avatar_url", JSONObject().put("avatar_url", avatar))
                }
                m.profiles[m.me] = newName to avatar
            }
            close()
        }) { Text("Speichern") } },
        dismissButton = { TextButton(close) { Text("Abbrechen") } })
}
