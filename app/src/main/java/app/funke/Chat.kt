@file:OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package app.funke

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.filled.KeyboardArrowDown

@Composable
fun Chat(m: Matrix, room: Room, start: String? = null, back: () -> Unit) {
    var text by rememberSaveable(room.id) { mutableStateOf(m.drafts[room.id].orEmpty()) }
    var reply by remember { mutableStateOf<Msg?>(null) }
    var edit by remember { mutableStateOf<Msg?>(null) }
    var selected by remember { mutableStateOf<Msg?>(null) }
    var info by remember { mutableStateOf(false) }
    var marked by remember { mutableStateOf(emptySet<String>()) }
    var forwarding by remember { mutableStateOf(false) }
    var pins by remember { mutableStateOf(false) }
    var wanted by rememberSaveable { mutableStateOf("") }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        it?.let { target -> m.save(wanted, target) }
    }
    var thread by remember(room.id) { mutableStateOf<String?>(null) }
    val appContext = androidx.compose.ui.platform.LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(10_000); now = System.currentTimeMillis() } }
    val expiry = Expiry.get(appContext, m.slot, room.id)
    val everything = visible(room.msgs).filter { (msg, _) ->
        msg.sender !in m.ignored && (expiry == null || msg.time < expiry.second || msg.time + expiry.first > now)
    }
    val shown = everything.filter { (msg, _) -> thread.let { t -> if (t == null) msg.thread.isEmpty() else msg.id == t || msg.thread == t } }
    val pending = m.outbox.filter { p -> p.room == room.id && thread.let { t -> if (t == null) "m.thread" !in p.content else t in p.content } }
    BackHandler(thread != null) { thread = null; reply = null; edit = null }
    LaunchedEffect(room.id) { runCatching { m.loadRules(room.id) } }
    var report by remember { mutableStateOf<Msg?>(null) }
    var browsing by remember { mutableStateOf(false) }
    var readBy by remember { mutableStateOf<Msg?>(null) }
    var reacted by remember { mutableStateOf<Msg?>(null) }
    var recording by remember(room.id) { mutableStateOf(false) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    // Stand beim Öffnen merken, bevor die Lesebestätigung den Zähler zurücksetzt.
    val firstUnread = remember(room.id) {
        if (room.unread == 0) null else shown.map { it.first }.filter { it.sender != m.me }.takeLast(room.unread).firstOrNull()?.id
    }
    // Liegt im Speicher noch Älteres als das Angezeigte?
    val more by produceState(false, room.id, room.msgs.size, m.archive, m.archiveStatus) {
        val first = room.msgs.minOfOrNull { it.time }
        value = first != null && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            (m.archive?.oldest(room.id) ?: Long.MAX_VALUE) < first
        }
    }
    val away by remember { derivedStateOf { list.firstVisibleItemIndex > 2 } }
    // Sprungziel: eine Nachricht oder ein Datum. Fehlt es noch, wird der Verlauf nachgeladen.
    var goal by remember(room.id, start) { mutableStateOf(start) }
    var date by remember(room.id) { mutableStateOf<Long?>(null) }
    var pages by remember(room.id) { mutableIntStateOf(0) }
    var notice by remember(room.id) { mutableStateOf("") }
    fun jump(id: String) { goal = id; date = null; pages = 0; notice = "" }
    var query by rememberSaveable(room.id) { mutableStateOf<String?>(null) }
    var current by remember(room.id) { mutableStateOf("") }
    val words = words(query.orEmpty())
    val stored by produceState(emptyList<Msg>(), room.id, query, m.archive) {
        val wanted = words(query.orEmpty())
        value = if (wanted.isEmpty()) emptyList() else m.archived(room.id).filter { matches(searchable(it), wanted) }
    }
    val hits = if (words.isEmpty()) emptyList() else (everything.map { it.first } + stored)
        .filter { matches(searchable(it), words) }.distinctBy { it.id }.sortedByDescending { it.time }
    val position = hits.indexOfFirst { it.id == current }
    fun show(i: Int) { hits.getOrNull(i)?.let { current = it.id; jump(it.id) } }
    LaunchedEffect(query) { current = "" }
    // Auch wenn die Treffer aus dem Speicher erst später eintreffen.
    LaunchedEffect(query, hits.isNotEmpty()) { if (current.isEmpty()) show(0) }
    BackHandler(query != null) { query = null }
    LaunchedEffect(goal, date, thread, room.msgs.size, room.prev) {
        val wanted = goal
        val since = date
        if (wanted == null && since == null) return@LaunchedEffect
        // Beim Datum erst springen, wenn der geladene Verlauf weit genug zurückreicht.
        val target = if (wanted != null) everything.firstOrNull { it.first.id == wanted }?.first
            else if (room.prev == null || (everything.firstOrNull()?.first?.time ?: Long.MAX_VALUE) < since!!)
                everything.firstOrNull { it.first.time >= since!! }?.first ?: everything.lastOrNull()?.first
            else null
        if (target != null) {
            if (shown.none { it.first.id == target.id }) { thread = target.thread.ifEmpty { null }; return@LaunchedEffect }
            val i = shown.asReversed().indexOfFirst { it.first.id == target.id }
            list.scrollToItem(i + pending.size + if (m.error != null) 1 else 0)
            goal = null; date = null; notice = ""
        } else if (m.showFromArchive(room.id, wanted, since)) {
            return@LaunchedEffect
        } else if (room.prev != null && pages < 30) {
            notice = "Älterer Verlauf wird geladen …"
            try { pages++; m.loadOlder(room.id, 100) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { notice = "Verlauf konnte nicht geladen werden"; goal = null; date = null }
        } else if (room.msgs.isNotEmpty()) {
            notice = "Nachricht nicht gefunden"; goal = null; date = null
        }
    }
    fun day(t: Long) = java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG).format(java.util.Date(t))
    val permit = withCallPermission()
    var waiting by remember { mutableStateOf<Pending?>(null) }
    LaunchedEffect(room.id) { m.loadRoom(room.id); if (room.id in m.marks) m.markUnread(room.id, false) }
    val draft by rememberUpdatedState(if (edit == null) text else null)
    LaunchedEffect(text) { delay(2000); draft?.let { m.saveDraft(room.id, it) } }
    DisposableEffect(room.id) { onDispose { draft?.let { m.saveDraft(room.id, it) } } }
    var viewing by remember { mutableStateOf<Msg?>(null) }
    var emojiFor by remember { mutableStateOf<String?>(null) }
    var people by remember(room.id) { mutableStateOf<Map<String, Pair<String, String>>>(emptyMap()) } // "@name" -> (Kennung, Anzeigename)
    val typed = Regex("(?<!\\S)@([\\w.=\\-/]*)$").find(text)
    LaunchedEffect(room.id, typed != null || edit != null) {
        if ((typed != null || edit != null) && people.isEmpty()) runCatching {
            val joined = m.call("GET", "rooms/${android.net.Uri.encode(room.id)}/joined_members").getJSONObject("joined")
            val ids = joined.keys().asSequence().toList()
            val short = ids.groupingBy { it.substringBefore(':') }.eachCount()
            people = ids.associate { id ->
                val name = id.substringBefore(':')
                (if (short[name] == 1) name else id) to (id to joined.getJSONObject(id).optString("display_name"))
            }
        }
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(room.id, room.msgs.lastOrNull()?.id) { Notes.cancel(context, m.slot, room.id) }
    LaunchedEffect(room.msgs.lastOrNull()?.id) { if (!room.left) room.msgs.lastOrNull()?.let { m.markRead(room.id, it.id) } }
    LaunchedEffect(text.isNotBlank()) {
        while (text.isNotBlank()) { m.setTyping(room.id, true); delay(8000) }
    }
    val chosen = shown.map { it.first }.filter { it.id in marked }
    BackHandler(marked.isNotEmpty()) { marked = emptySet() }
    Scaffold(
        containerColor = chatBackground,
        topBar = {
            if (query != null) Surface {
                Column(Modifier.statusBarsPadding().padding(horizontal = 8.dp)) {
                    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ query = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Suche schließen") }
                        TextField(query.orEmpty(), { query = it }, Modifier.weight(1f).focusRequester(focus),
                            placeholder = { Text("Im Chat suchen") }, singleLine = true)
                        // Hoch geht zu älteren Treffern, runter zu neueren.
                        TextButton({ show(position + 1) }, enabled = position + 1 < hits.size) { Text("▲") }
                        TextButton({ show(position - 1) }, enabled = position > 0) { Text("▼") }
                    }
                    if (words.isNotEmpty()) Text(if (hits.isEmpty()) (if (m.archive != null) "Keine Treffer" else "Keine Treffer im geladenen Verlauf")
                        else "${position + 1} von ${hits.size}", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        val app = androidx.compose.ui.platform.LocalContext.current
                        TextButton({
                            val now = java.util.Calendar.getInstance()
                            android.app.DatePickerDialog(app, { _, y, mo, d ->
                                date = java.util.Calendar.getInstance().apply { clear(); set(y, mo, d) }.timeInMillis
                                goal = null; pages = 0; notice = ""
                            }, now.get(java.util.Calendar.YEAR), now.get(java.util.Calendar.MONTH), now.get(java.util.Calendar.DAY_OF_MONTH))
                                .apply { datePicker.maxDate = now.timeInMillis }.show()
                        }) { Text("📅 Datum") }
                        TextButton({ browsing = true }) { Text("🖼 Medien") }
                        if (room.prev != null && m.archive == null) TextButton({ m.run { m.loadOlder(room.id, 100) } }) { Text("Ältere durchsuchen") }
                    }
                }
            }
            else TopAppBar({
                Row(Modifier.clickable { browsing = true }, verticalAlignment = Alignment.CenterVertically) { Avatar(m.title(room), m, m.avatars[room.id].orEmpty()); Column(Modifier.padding(start = 10.dp)) {
                    Text(if (thread == null) m.title(room) else "Thread", maxLines = 1)
                    val typing = m.typing[room.id].orEmpty()
                    if (expiry != null) Text("⏱ selbstlöschend", style = MaterialTheme.typography.labelSmall)
                    if (typing.isEmpty()) PresenceLine(m, room.id)
                    if (typing.isNotEmpty()) Text(typing.joinToString { m.name(it) } + " schreibt …",
                        style = MaterialTheme.typography.labelMedium)
                } }
            }, navigationIcon = { IconButton({ if (thread == null) back() else { thread = null; reply = null; edit = null } }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                actions = {
                    val app = androidx.compose.ui.platform.LocalContext.current
                    if (!room.left) TextButton({ permit(true) { Calls.start(app, m, room, true) } }) { Text("📹") }
                    if (!room.left) TextButton({ permit(false) { Calls.start(app, m, room, false) } }) { Text("📞") }
                    TextButton({ query = "" }) { Text("🔍") }
                    TextButton({ info = true }) { Text("Info") } })
        },
        bottomBar = {
            Column(Modifier.navigationBarsPadding().imePadding().padding(8.dp)) {
                if (chosen.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    Text("${chosen.size} gewählt")
                    TextButton({ forwarding = true }, enabled = chosen.all { it.type != "encrypted" && it.type != "poll" }) { Text("Weiterleiten") }
                    TextButton({ m.star(chosen.map { it.id }); marked = emptySet() }) { Text("⭐ Markieren") }
                    if (chosen.all { it.sender == m.me })
                        TextButton({ chosen.forEach { m.delete(room.id, it.id) }; marked = emptySet() }) { Text("Löschen") }
                    TextButton({ marked = emptySet() }) { Text("Abbrechen") }
                }
                if (room.pinned.isNotEmpty()) TextButton({ pins = true }) { Text("📌 ${room.pinned.size} angeheftet") }
                ScheduledBar(m, room.id)
                if (m.liveRoom == room.id) TextButton({ m.live?.cancel() }) { Text("📡 Live-Standort wird geteilt · Beenden") }
                (edit ?: reply)?.let {
                    TextButton({ if (edit != null) text = ""; edit = null; reply = null }) {
                        Text((if (edit != null) "Bearbeiten: " else "Antwort auf: ") + it.body.take(30) + "  ✕")
                    }
                }
                if (typed != null) {
                    val query = typed.groupValues[1]
                    Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
                        people.filter { (key, p) -> p.first != m.me && (key.contains(query, true) || p.second.contains(query, true)) }
                            .entries.take(8).forEach { (key, p) ->
                                TextButton({ text = text.substring(0, typed.range.first) + key + " " }) { Text("${p.second} $key") }
                            }
                    }
                }
                if (room.left) {
                    Text("Du bist nicht mehr in diesem Chat.", Modifier.fillMaxWidth().padding(8.dp))
                    var sure by remember { mutableStateOf(false) }
                    TextButton({ sure = true }) { Text("Chat löschen", color = MaterialTheme.colorScheme.error) }
                    if (sure) AlertDialog(onDismissRequest = { sure = false }, title = { Text("Chat löschen?") },
                        text = { Text("Die gespeicherten Nachrichten dieses Chats werden endgültig entfernt.") },
                        confirmButton = { TextButton({ sure = false; back(); m.deleteChat(room.id) }) { Text("Löschen") } },
                        dismissButton = { TextButton({ sure = false }) { Text("Abbrechen") } })
                }
                else if (room.successor.isNotEmpty()) {
                    val next = room.successor.substringBefore('?')
                    Text("Diese Gruppe wurde aktualisiert.", Modifier.fillMaxWidth().padding(8.dp))
                    if (m.rooms[next]?.invite == false) Text("Die neue Gruppe findest du in der Chatliste.", Modifier.padding(horizontal = 8.dp))
                    else TextButton({ m.join(room.successor) }) { Text("Neuer Gruppe beitreten") }
                }
                else if (!m.may(room.id, "send", 0)) Text("Nur Admins können hier schreiben", Modifier.fillMaxWidth().padding(8.dp))
                else Row(verticalAlignment = Alignment.Bottom) {
                    if (!recording) TextField(text, { text = it }, Modifier.weight(1f), placeholder = { Text("Nachricht") },
                        trailingIcon = { if (thread == null) Row {
                            AttachMenu(m, room.id, text, people.mapValues { it.value.first }) { text = ""; reply = null }
                            CameraButton(m, room.id)
                        } },
                        shape = RoundedCornerShape(28.dp), maxLines = 5,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surface, unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                            focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                            unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent))
                    if (thread == null && text.isBlank() && edit == null) VoiceButton(m, room.id) { recording = it }
                    else FilledIconButton({
                        m.sendText(room.id, text.trim(), reply?.id, edit?.id, people.mapValues { it.value.first }, thread, shown.lastOrNull()?.first?.id)
                        m.setTyping(room.id, false)
                        text = ""; reply = null; edit = null
                    }, Modifier.padding(start = 8.dp).size(56.dp), enabled = text.isNotBlank()) {
                        Icon(Icons.AutoMirrored.Filled.Send, "Senden")
                    }
                }
            }
        }
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
        WallpaperLayer(room.id)
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), state = list, reverseLayout = true) {
            m.error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            // Noch nicht gesendete Nachrichten stehen ganz unten.
            items(pending.asReversed(), key = { it.txn }) { p ->
                Box(Modifier.fillMaxWidth().padding(vertical = 3.dp), Alignment.CenterEnd) {
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.widthIn(max = 300.dp).clickable { waiting = p }) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                            Text(p.label)
                            Text(if (p.failed.isEmpty()) "🕒" else "⚠️ Nicht gesendet", Modifier.align(Alignment.End),
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            itemsIndexed(shown.asReversed(), key = { _, it -> it.first.id }) { index, (msg, reactions) ->
                Column {
                val older = shown.getOrNull(shown.size - 2 - index)?.first
                if (older == null || day(older.time) != day(msg.time))
                    Text(day(msg.time), Modifier.fillMaxWidth().padding(8.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        style = MaterialTheme.typography.labelMedium)
                if (msg.id == firstUnread)
                    Text("Ungelesene Nachrichten", Modifier.fillMaxWidth().padding(6.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                val mine = msg.sender == m.me
                var drag by remember { mutableFloatStateOf(0f) }
                val threshold = with(androidx.compose.ui.platform.LocalDensity.current) { 64.dp.toPx() }
                val swipe = Modifier.offset { androidx.compose.ui.unit.IntOffset(drag.toInt(), 0) }.pointerInput(msg) {
                    detectHorizontalDragGestures(
                        onDragEnd = { if (drag >= threshold) { reply = msg; edit = null }; drag = 0f },
                        onDragCancel = { drag = 0f }
                    ) { _, d -> drag = (drag + d).coerceIn(0f, threshold * 1.3f) }
                }
                Box(swipe.fillMaxWidth().padding(vertical = 3.dp), if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
                    Surface(shape = RoundedCornerShape(if (mine) 12.dp else 2.dp, if (mine) 2.dp else 12.dp, 12.dp, 12.dp), shadowElevation = 1.dp,
                        modifier = Modifier.widthIn(max = 300.dp).combinedClickable(
                            onClick = { if (marked.isNotEmpty()) marked = if (msg.id in marked) marked - msg.id else marked + msg.id },
                            onLongClick = { selected = msg }),
                        color = if (msg.id in marked || (query != null && msg.id == current)) MaterialTheme.colorScheme.tertiaryContainer
                            else if (mine) MaterialTheme.colorScheme.primaryContainer else if (isAppDark) MaterialTheme.colorScheme.surfaceVariant
                            else MaterialTheme.colorScheme.surface) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                            if (!mine) Text(m.name(msg.sender), color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelMedium)
                            shown.firstOrNull { it.first.id == msg.ref }?.let {
                                Text("↪ " + it.first.body.take(60), Modifier.clickable { jump(msg.ref) }, style = MaterialTheme.typography.bodySmall)
                            }
                            val media = msg.url.isNotEmpty() && (msg.type == "m.image" || msg.type == "m.video")
                            val open = { if (marked.isEmpty()) viewing = msg else marked = if (msg.id in marked) marked - msg.id else marked + msg.id }
                            if (msg.type == "m.image" && media) Picture(m, msg.url, open) { selected = msg }
                            if (msg.type == "m.video" && media) {
                                if (msg.body.startsWith("Videonachricht"))
                                    Surface(onClick = open, shape = androidx.compose.foundation.shape.CircleShape,
                                        color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.size(160.dp)) {
                                        Box(contentAlignment = Alignment.Center) { Text("▶", style = MaterialTheme.typography.displayMedium) }
                                    }
                                else FilledTonalButton(open) { Text("▶ Video abspielen") }
                            }
                            if (msg.type == "m.audio" && msg.url.isNotEmpty()) PlayButton(m, msg.url, msg.data)
                            if (media && msg.data.isNotEmpty()) Text(highlight(rich(msg.data, MaterialTheme.colorScheme.primary), words,
                                MaterialTheme.colorScheme.inversePrimary))
                            if (msg.type == "poll") PollView(m, room, msg)
                            else if (msg.type == "m.location") LocationView(msg)
                            else if (msg.type == "m.sticker" && msg.url.isNotEmpty())
                                Box(Modifier.size(160.dp)) { Picture(m, msg.url, {}) { selected = msg } }
                            else if (msg.url.isNotEmpty()) {
                                if (!media) TextButton({ wanted = msg.url; saver.launch(msg.body) }) { Text("${msg.body} speichern") }
                            } else {
                                val prefix = if (msg.type == "m.emote") "* ${m.name(msg.sender)} " else ""
                                val source = remember(msg.data, msg.type) { if (msg.type in textTypes) parseHtml(msg.data) else null }
                                var revealed by remember(msg.id, msg.data) { mutableStateOf(emptySet<Int>()) }
                                val accent = MaterialTheme.colorScheme.primary
                                val cover = MaterialTheme.colorScheme.outline
                                val content = if (source != null) buildAnnotatedString {
                                    append(prefix)
                                    append(formatted(source, accent, cover, revealed) { revealed = revealed + it })
                                } else rich(prefix + if (msg.ref.isEmpty()) msg.body else
                                    msg.body.lines().dropWhile { it.startsWith("> ") }.joinToString("\n").trim(), accent)
                                Text(highlight(content, words, MaterialTheme.colorScheme.inversePrimary))
                            }
                            if (msg.body.startsWith("👤 ")) Regex("matrix\\.to/#/(@\\S+)").find(msg.body)?.let { hit ->
                                TextButton({ m.create("", hit.groupValues[1], true) }) { Text("Chat starten") }
                            }
                            if (msg.type == "m.text" && !room.encrypted) LinkPreview(m, msg.body)
                            val answers = if (thread == null) everything.count { it.first.thread == msg.id } else 0
                            if (answers > 0) TextButton({ thread = msg.id; reply = null; edit = null }) { Text("🧵 $answers im Thread") }
                            if (reactions.isNotEmpty()) Text(reactions.entries.joinToString("  ") { "${it.key} ${it.value}" },
                                Modifier.clickable { reacted = msg })
                            val seen = if (mine) readers(room, msg, m.me) else 0
                            Row(Modifier.align(Alignment.End), Arrangement.spacedBy(4.dp)) {
                                Text((if (msg.id in m.stars) "⭐ " else "") + time(msg.time), style = MaterialTheme.typography.labelSmall)
                                if (mine) Text(if (seen == 0) "✓" else if (seen == 1) "✓✓" else "✓✓ $seen",
                                    color = if (seen > 0) androidx.compose.ui.graphics.Color(0xFF34B7F1) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                }
            }
            if (room.prev != null || more) item { TextButton({ m.older(room.id) }, Modifier.fillMaxWidth()) { Text("Ältere Nachrichten laden") } }
        }
        if (notice.isNotEmpty()) Surface(Modifier.align(Alignment.TopCenter).padding(8.dp).clickable { goal = null; date = null; notice = "" },
            shape = RoundedCornerShape(16.dp), shadowElevation = 2.dp) { Text("$notice  ✕", Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) }
        if (away) SmallFloatingActionButton({ scope.launch { list.animateScrollToItem(0) } }, Modifier.align(Alignment.BottomEnd).padding(12.dp)) {
            Icon(Icons.Filled.KeyboardArrowDown, "Nach unten")
        }
        }
    }
    selected?.let { msg ->
        AlertDialog(onDismissRequest = { selected = null }, confirmButton = {}, text = {
            Column {
                Row(Modifier.horizontalScroll(rememberScrollState())) { listOf("👍", "❤️", "😂", "😮").forEach { key -> TextButton({ m.react(room.id, msg.id, key); selected = null }) { Text(key) } }
                    TextButton({ emojiFor = msg.id; selected = null }) { Text("➕") } }
                TextButton({ reply = msg; edit = null; selected = null }) { Text("Antworten") }
                if (thread == null) TextButton({ thread = msg.id; reply = null; edit = null; selected = null }) { Text("Im Thread antworten") }
                if (msg.sender != m.me && m.may(room.id, "redact", 50)) TextButton({ m.delete(room.id, msg.id); selected = null }) { Text("Für alle löschen") }
                if (msg.type != "encrypted") TextButton({ clipboard.setText(androidx.compose.ui.text.AnnotatedString(if (msg.ref.isEmpty()) msg.body else msg.body.lines().dropWhile { it.startsWith("> ") }.joinToString("\n").trim())); selected = null }) { Text("Kopieren") }
                if (msg.sender != m.me) TextButton({ report = msg; selected = null }) { Text("Melden") }
                if (msg.sender == m.me) TextButton({ readBy = msg; selected = null }) { Text("Gelesen von") }
                TextButton({ marked = marked + msg.id; selected = null }) { Text("Auswählen") }
                TextButton({ m.togglePin(room.id, msg.id); selected = null }) {
                    Text(if (msg.id in room.pinned) "Nicht mehr anheften" else "Für alle anheften")
                }
                if (msg.sender == m.me) {
                    // Spoiler kann Funke nicht senden; Bearbeiten würde sie zerstören.
                    if (msg.type == "m.text" && parseHtml(msg.data)?.hasSpoiler != true) TextButton({ edit = msg; reply = null; text = msg.body; selected = null }) { Text("Bearbeiten") }
                    TextButton({ m.delete(room.id, msg.id); selected = null }) { Text("Löschen") }
                }
            }
        })
    }
    waiting?.let { p ->
        AlertDialog(onDismissRequest = { waiting = null },
            title = { Text(if (p.failed.isEmpty()) "Wartet auf Versand" else "Nicht gesendet") },
            text = { Text(p.failed.ifEmpty { "Wird gesendet, sobald eine Verbindung besteht." }) },
            confirmButton = { TextButton({ m.retry(p); waiting = null }) { Text("Erneut senden") } },
            dismissButton = { TextButton({ m.discard(p); waiting = null }) { Text("Verwerfen") } })
    }
    viewing?.let { msg ->
        MediaViewer(m, msg, { wanted = msg.url; saver.launch(msg.body) }) { viewing = null }
    }
    emojiFor?.let { target ->
        androidx.compose.ui.window.Dialog({ emojiFor = null }) {
            Surface(shape = RoundedCornerShape(16.dp), color = androidx.compose.ui.graphics.Color.White) {
            androidx.compose.ui.viewinterop.AndroidView({ c ->
                androidx.emoji2.emojipicker.EmojiPickerView(c).apply {
                    setOnEmojiPickedListener { m.react(room.id, target, it.emoji); emojiFor = null }
                }
            }, Modifier.fillMaxWidth().height(360.dp))
            }
        }
    }
    if (forwarding) PickDialog("Weiterleiten an",
        m.rooms.values.filter { !it.invite && !it.space && !it.left && it.status.isEmpty() && (!room.encrypted || it.encrypted) }.map { it.id to it.title },
        { m.forward(it, chosen); forwarding = false; marked = emptySet() }) { forwarding = false }
    if (pins) PickDialog("Angeheftet", room.pinned.map { id ->
        id to (shown.firstOrNull { it.first.id == id }?.first?.body ?: "Ältere Nachricht, erst Verlauf laden")
    }, { pins = false; selected = shown.firstOrNull { s -> s.first.id == it }?.first }) { pins = false }
    if (info) RoomInfo(m, room) { info = false }
    if (browsing) ChatBrowser(m, room, { viewing = it; browsing = false },
        { wanted = it.url; saver.launch(it.body) }) { browsing = false }
    readBy?.let { msg ->
        val readers = readerIds(room, msg, m.me)
        AlertDialog(onDismissRequest = { readBy = null }, title = { Text("Gelesen von") },
            text = { Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                if (readers.isEmpty()) Text("Noch von niemandem")
                readers.forEach { Text(m.name(it), Modifier.padding(vertical = 4.dp)) }
            } },
            confirmButton = { TextButton({ readBy = null }) { Text("Schließen") } })
    }
    reacted?.let { msg -> ReactionsDialog(m, room, msg.id) { reacted = null } }
    report?.let { msg ->
        var reason by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { report = null }, title = { Text("Nachricht melden") },
            text = { OutlinedTextField(reason, { reason = it }, label = { Text("Grund") }) },
            confirmButton = { TextButton({ m.report(room.id, msg.id, reason); report = null }) { Text("Melden") } },
            dismissButton = { TextButton({ report = null }) { Text("Abbrechen") } })
    }
}

@Composable
private fun ReactionsDialog(m: Matrix, room: Room, event: String, close: () -> Unit) {
    val gone = room.msgs.filter { it.type == "redaction" }.map { it.ref }.toSet()
    val list = room.msgs.filter { it.type == "reaction" && it.ref == event && it.id !in gone }
        .distinctBy { it.sender to it.body }.sortedByDescending { it.sender == m.me }
    AlertDialog(onDismissRequest = close, title = { Text("Reaktionen") },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                if (list.isEmpty()) Text("Keine Reaktionen")
                list.forEach {
                    val own = it.sender == m.me
                    Text("${it.body}  " + if (own) "Du · zum Entfernen tippen" else m.name(it.sender),
                        Modifier.fillMaxWidth().clickable(enabled = own) { m.react(room.id, event, it.body); close() }
                            .padding(vertical = 10.dp))
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Schließen") } })
}

@Composable
fun NewChat(m: Matrix, close: () -> Unit) {
    var input by remember { mutableStateOf("") }
    var secure by remember { mutableStateOf(true) }
    var found by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    AlertDialog(onDismissRequest = close, title = { Text("Neuer Chat") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(input, {
                    input = if ("matrix.to/#/" in it) android.net.Uri.decode(it.substringAfter("matrix.to/#/").trim()) else it
                }, label = { Text("Person, Raumname, #adresse oder Link") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(secure, { secure = it }); Text("Verschlüsselt") }
                TextButton({ m.search(input) { found = it } }) { Text("Personen suchen") }
                found.forEach { (id, name) -> TextButton({ m.create("", id, secure); close() }) { Text("$name $id") } }
                if (input.startsWith("@")) TextButton({ m.create("", input.trim(), secure); close() }) { Text("Direktchat starten") }
                else if (input.startsWith("#") || input.startsWith("!")) Row {
                    TextButton({ m.join(input); close() }) { Text("Beitreten") }
                    TextButton({ m.knock(input); close() }) { Text("Beitritt anfragen") }
                }
                else if (input.isNotBlank()) TextButton({ m.create(input, null, secure); close() }) { Text("Raum erstellen") }
            }
        },
        confirmButton = { TextButton(close) { Text("Schließen") } })
}
