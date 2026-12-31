@file:OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package app.funke

import android.os.Bundle
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.Date

class MainActivity : ComponentActivity() {
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleSso(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: android.content.Intent) {
        val accounts = androidx.lifecycle.ViewModelProvider(this)[Accounts::class.java]
        shared(intent)?.let { accounts.share = it }
        if (intent.action != "open") return
        val m = accounts.list.firstOrNull { it.slot == intent.getStringExtra("slot") } ?: return
        accounts.current = m
        accounts.target = intent.getStringExtra("room")?.let { m.slot to it }
    }

    override fun onStart() { super.onStart(); visible = true }
    override fun onStop() { visible = false; super.onStop() }

    companion object {
        @Volatile var visible = false
    }

    override fun onDestroy() {
        if (isFinishing) Calls.active?.hangUp()
        super.onDestroy()
    }

    private fun handleSso(intent: android.content.Intent) {
        val data = intent.data?.takeIf { it.scheme == "app.funke" } ?: return
        val accounts = androidx.lifecycle.ViewModelProvider(this)[Accounts::class.java]
        accounts.list.firstOrNull { it.finishSso(data) }?.let { accounts.current = it }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge()
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        handleSso(intent)
        // Nach Drehen oder aus der App-Übersicht nicht erneut teilen.
        if (state == null && intent.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) handleIntent(intent)
        if (PushService.enabled(this)) PushService.set(this, true)
        Push.register(this)
        Appearance.load(this)
        setContent {
            FunkeTheme {
                Surface(Modifier.fillMaxSize()) {
                    val accounts: Accounts = viewModel()
                    val m = accounts.current
                    Box {
                    key(m.slot) {
                        if (m.loggedIn) VerificationDialog(m)
                        var open by rememberSaveable { mutableStateOf<String?>(null) }
                        var start by remember { mutableStateOf<String?>(null) }
                        LaunchedEffect(accounts.target) {
                            accounts.target?.takeIf { it.first == m.slot }?.let { start = null; open = it.second; accounts.target = null }
                        }
                        val room = open?.let { m.rooms[it] }
                        val share = accounts.share
                        when {
                            accounts.showSettings -> {
                                BackHandler { accounts.showSettings = false }
                                SettingsScreen(accounts) { accounts.showSettings = false }
                            }
                            !m.loggedIn -> {
                                BackHandler(accounts.list.size > 1) { accounts.remove(m) }
                                Login(m) { accounts.showSettings = true }
                            }
                            share != null -> ShareScreen(m, share) { accounts.share = null }
                            room != null -> { BackHandler { start = null; open = null }; Chat(m, room, start) { start = null; open = null } }
                            else -> ChatList(m, accounts) { id, event -> start = event; open = id }
                        }
                    }
                    Calls.active?.let { CallScreen(it) }
                    }
                }
            }
        }
    }
}

@Composable
fun Login(m: Matrix, openSettings: () -> Unit) {
    var server by rememberSaveable { mutableStateOf("matrix.org") }
    var user by rememberSaveable { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Bei Funke anmelden", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            IconButton(openSettings) {
                Icon(Icons.Filled.Settings, contentDescription = "Einstellungen")
            }
        }
        OutlinedTextField(server, { server = it }, Modifier.fillMaxWidth(), label = { Text("Homeserver") }, singleLine = true)
        OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text("Benutzername") }, singleLine = true)
        OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth(), label = { Text("Passwort") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation())
        Button({ m.login(server, user, pass) }, Modifier.fillMaxWidth(), enabled = !m.loggingIn) {
            if (m.loggingIn) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("Wird angemeldet…")
            } else {
                Text("Anmelden")
            }
        }
        val context = LocalContext.current
        OutlinedButton({
            m.startSso(server) { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, it)) }
        }, Modifier.fillMaxWidth(), enabled = !m.loggingIn) { Text("Im Browser anmelden") }
        m.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
fun time(t: Long): String = DateFormat.getTimeFormat(LocalContext.current).format(Date(t))

@Composable
fun ChatList(m: Matrix, accounts: Accounts, open: (String, String?) -> Unit) {
    var keyFile by remember { mutableStateOf<android.net.Uri?>(null) }
    var password by remember { mutableStateOf("") }
    var recovery by remember { mutableStateOf<String?>(null) }
    recovery?.let { value ->
        AlertDialog(
            onDismissRequest = { recovery = null },
            title = { Text("Wiederherstellungsschlüssel") },
            text = { OutlinedTextField(value, { recovery = it }) },
            confirmButton = { TextButton({ m.recover(value); recovery = null }) { Text("Verifizieren") } }
        )
    }
    m.info?.let {
        AlertDialog(onDismissRequest = { m.info = null }, text = { Text(it) },
            confirmButton = { TextButton({ m.info = null }) { Text("OK") } })
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { keyFile = it }
    keyFile?.let { file ->
        AlertDialog(
            onDismissRequest = { keyFile = null; password = "" },
            title = { Text("Passwort der Schlüsseldatei") },
            text = { OutlinedTextField(password, { password = it }, singleLine = true, visualTransformation = PasswordVisualTransformation()) },
            confirmButton = { TextButton({ m.importKeys(file, password); keyFile = null; password = "" }) { Text("Importieren") } }
        )
    }
    if (accounts.editProfile) ProfileDialog(m) { accounts.editProfile = false }
    var joining by remember { mutableStateOf(false) }
    var spaces by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(false) }
    var discover by remember { mutableStateOf(false) }
    if (status) StatusDialog(m) { status = false }
    if (discover) DiscoverDialog(m) { discover = false }
    val context = androidx.compose.ui.platform.LocalContext.current
    if (spaces) SpacesDialog(m, { open(it, null) }) { spaces = false }
    var searching by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<String?>(null) }
    var archive by remember { mutableStateOf(false) }
    var starred by remember { mutableStateOf(false) }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    if (starred) PickDialog("Markierte Nachrichten", m.rooms.values.flatMap { r ->
        visible(r.msgs).filter { it.first.id in m.stars }.map { "${r.id} ${it.first.id}" to "${m.title(r)}: ${it.first.body}" }
    }, { starred = false; open(it.substringBefore(' '), it.substringAfter(' ')) }) { starred = false }
    m.rooms[menu]?.let { r ->
        AlertDialog(onDismissRequest = { menu = null }, confirmButton = {}, title = { Text(r.title) }, text = {
            Column {
                TextButton({ m.toggleTag(r.id, PINNED); menu = null }) { Text(if (PINNED in r.tags) "Lösen" else "Anpinnen") }
                TextButton({ m.toggleMute(r.id); menu = null }) { Text(if (r.id in m.muted) "Stummschaltung aufheben" else "Stummschalten") }
                TextButton({ m.muteAll(r.id); menu = null }) { Text("Auch Erwähnungen stumm") }
                TextButton({ openSound(context, m.slot, r.id, m.title(r)); menu = null }) { Text("Benachrichtigungston") }
                TextButton({ m.markUnread(r.id, true); menu = null }) { Text("Als ungelesen markieren") }
                TextButton({ m.toggleTag(r.id, ARCHIVED); menu = null }) { Text(if (ARCHIVED in r.tags) "Aus dem Archiv holen" else "Archivieren") }
            }
        })
    }
    BackHandler(archive) { archive = false }
    if (searching) SearchDialog(m, open) { searching = false }
    Scaffold(
        topBar = { TopAppBar({ Text("Funke", color = MaterialTheme.colorScheme.primary, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) }, actions = { TextButton({ starred = true }) { Text("⭐") }; TextButton({ searching = true }) { Text("Suche") }; AccountMenu(accounts, { recovery = "" }) { picker.launch("*/*") } }) },
        floatingActionButton = { FloatingActionButton({ joining = true }, containerColor = MaterialTheme.colorScheme.primary) { Icon(Icons.Filled.Add, "Neuer Chat") } }
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            m.error?.let { item { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) } }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton({ archive = !archive }) { Text(if (archive) "← Zurück zu den Chats" else "Archiv") }
                    TextButton({ spaces = true }) { Text("Communities") }
                    TextButton({ status = true }) { Text("Status") }
                    TextButton({ discover = true }) { Text("Entdecken") }
                }
            }
            item {
                Row(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp)) {
                    listOf("Alle", "Ungelesen", "Gruppen").forEachIndexed { i, label ->
                        FilterChip(filter == i, { filter = i }, { Text(label) })
                    }
                }
            }
            items(m.rooms.values.filter { (ARCHIVED in it.tags) == archive && (!it.space || it.invite) && (it.status.isEmpty() || it.invite) }
                // Ersetzte Gruppen verschwinden, sobald man der neuen beigetreten ist.
                .filter { it.successor.isEmpty() || m.rooms[it.successor.substringBefore('?')]?.invite != false }
                .filter { it.invite || when (filter) {
                    1 -> it.unread > 0 || it.id in m.marks
                    2 -> m.isGroup(it.id)
                    else -> true
                } }.sortedWith(
                compareByDescending<Room> { PINNED in it.tags }.thenByDescending { it.msgs.lastOrNull()?.time ?: 0L }),
                key = { it.id }) { r ->
                val last = r.msgs.lastOrNull { it.type !in hidden }
                ListItem(
                    headlineContent = { Text((if (r.left) "🚪 " else "") + (if (PINNED in r.tags) "📌 " else "") + m.title(r) + (if (r.id in m.muted) " 🔇" else ""),
                        maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        if (r.invite) Row {
                            TextButton({
                                m.join(r.id).invokeOnCompletion { if (r.status.isNotEmpty()) m.toggleMute(r.id) }
                            }) { Text("Annehmen") }
                            TextButton({ m.leave(r.id) }) { Text("Ablehnen") }
                        } else Text(m.drafts[r.id]?.let { "Entwurf: $it" } ?: last?.body ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    leadingContent = { LaunchedEffect(r.id) { if (!r.invite) m.loadRoom(r.id) }; Avatar(m.title(r), m, m.avatars[r.id].orEmpty()) },
                    trailingContent = {
                        Column(horizontalAlignment = Alignment.End) {
                            last?.let { Text(time(it.time), color = if (r.unread > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) }
                            if (r.unread > 0 || r.id in m.marks) Badge(containerColor = MaterialTheme.colorScheme.primary) { Text(if (r.unread > 0) "${r.unread}" else " ") }
                        }
                    },
                    modifier = Modifier.combinedClickable(enabled = !r.invite, onClick = { open(r.id, null) }, onLongClick = { menu = r.id })
                )
            }
        }
    }
    if (joining) NewChat(m) { joining = false }
}

@Composable
fun Picture(m: Matrix, url: String, click: () -> Unit, longClick: () -> Unit) {
    var animated by remember(url) { mutableStateOf<android.graphics.drawable.Drawable?>(null) }
    val bitmap by produceState<ImageBitmap?>(null, url) {
        value = runCatching {
            val bytes = m.download(url)
            if (android.os.Build.VERSION.SDK_INT >= 28 && bytes.size > 4 && String(bytes, 0, 4) == "GIF8") {
                animated = android.graphics.ImageDecoder.decodeDrawable(
                    android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { d, info, _ ->
                    d.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 800))
                }
                return@runCatching null
            }
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            o.inSampleSize = maxOf(1, maxOf(o.outWidth, o.outHeight) / 800)
            o.inJustDecodeBounds = false
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)?.asImageBitmap()
        }.getOrNull()
    }
    animated?.let { gif ->
        androidx.compose.ui.viewinterop.AndroidView({ c -> android.widget.ImageView(c).apply { adjustViewBounds = true } },
            Modifier.fillMaxWidth().heightIn(max = 300.dp).combinedClickable(onClick = click, onLongClick = longClick),
            update = { it.setImageDrawable(gif); (gif as? android.graphics.drawable.Animatable)?.start() })
    }
    bitmap?.let { Image(it, "Bild", Modifier.fillMaxWidth().heightIn(max = 300.dp).combinedClickable(onClick = click, onLongClick = longClick)) }
}
