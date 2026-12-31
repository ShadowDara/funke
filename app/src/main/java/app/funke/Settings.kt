@file:OptIn(ExperimentalMaterial3Api::class)
package app.funke

import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
fun SettingsScreen(accounts: Accounts, close: () -> Unit) {
    val context = LocalContext.current
    val dark = isAppDark
    var pushUnified by remember { mutableStateOf(Push.enabled(context)) }
    val distributors = remember { Push.distributors(context) }
    var receipts by remember { mutableStateOf(Privacy.on(context, "receipts")) }
    var presence by remember { mutableStateOf(Privacy.on(context, "presence")) }
    var archive by remember { mutableStateOf(Privacy.archive(context)) }
    var deleting by remember { mutableStateOf(false) }
    fun switchArchive(on: Boolean) {
        archive = on
        Privacy.set(context, "archive", on)
        accounts.list.filter { it.loggedIn }.forEach { it.setArchive(on) }
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Gespeicherte Nachrichten löschen?") },
        text = { Text("Die lokale Kopie aller angemeldeten Konten wird endgültig entfernt, auch die verlassener Chats. " +
            "Das Speichern wird ausgeschaltet.") },
        confirmButton = { TextButton({
            deleting = false
            archive = false
            Privacy.set(context, "archive", false)
            accounts.list.filter { it.loggedIn }.forEach { account ->
                account.closeArchive(true)
                account.rooms.values.filter { it.left }.map { it.id }.forEach { account.deleteChat(it) }
            }
        }) { Text("Löschen") } },
        dismissButton = { TextButton({ deleting = false }) { Text("Abbrechen") } })

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Einstellungen") },
                navigationIcon = {
                    IconButton(onClick = close) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück")
                    }
                }
            )
        }
    ) { pad ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            if (accounts.current.loggedIn) {
                AccountSettings(accounts, close)
                HorizontalDivider()
            }

            SectionTitle("Darstellung")

            // Live-Vorschau
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = chatBackground,
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(2.dp, 12.dp, 12.dp, 12.dp),
                        color = if (dark) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
                        shadowElevation = 1.dp
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text("Alex", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                            Text("Wie gefällt dir das neue Design?", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp, 2.dp, 12.dp, 12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shadowElevation = 1.dp,
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text(
                            "Sieht richtig gut aus!",
                            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }

            // Hell / Dunkel / System
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Farbmodus", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = Appearance.mode == mode,
                            onClick = { Appearance.updateMode(context, mode) },
                            label = { Text(mode.label) }
                        )
                    }
                }
            }

            // Akzentfarben
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Farbstil", style = MaterialTheme.typography.titleSmall)
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AccentStyle.entries.forEach { style ->
                        val selected = !Appearance.dynamicColor && Appearance.accent == style
                        val swatch = if (dark) style.darkPrimary else style.lightPrimary
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    Appearance.updateDynamicColor(context, false)
                                    Appearance.updateAccent(context, style)
                                }
                                .padding(6.dp)
                        ) {
                            Box(
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(swatch)
                                    .then(
                                        if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                        else Modifier
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (selected) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "Ausgewählt",
                                        tint = if (dark) Color(0xFF0B141A) else Color.White
                                    )
                                }
                            }
                            Text(
                                style.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }
            }

            // Material You (ab Android 12)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SettingsToggle(
                    title = "Dynamische Systemfarben",
                    subtitle = "Farben vom Hintergrundbild übernehmen (Material You)",
                    checked = Appearance.dynamicColor,
                    onChange = { Appearance.updateDynamicColor(context, it) }
                )
            }

            // Schriftgröße
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Schriftgröße", style = MaterialTheme.typography.titleSmall)
                val sizes = listOf("Klein" to 0.9f, "Normal" to 1.0f, "Groß" to 1.15f)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    sizes.forEach { (label, scale) ->
                        FilterChip(
                            selected = kotlin.math.abs(Appearance.fontScale - scale) < 0.02f,
                            onClick = { Appearance.updateFontScale(context, scale) },
                            label = { Text(label) }
                        )
                    }
                }
            }

            OutlinedButton(
                onClick = { Appearance.reset(context) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Darstellung zurücksetzen")
            }

            HorizontalDivider()

            SectionTitle("Benachrichtigungen")
            SettingsToggle(
                title = "Sofort-Benachrichtigungen",
                subtitle = "Hält eine Verbindung für eingehende Nachrichten offen",
                checked = accounts.push,
                onChange = { accounts.togglePush() }
            )
            if (pushUnified) {
                SettingsToggle(
                    title = "UnifiedPush",
                    subtitle = "Aktiv",
                    checked = true,
                    onChange = {
                        Push.disable(context)
                        pushUnified = false
                    }
                )
            } else if (distributors.isEmpty()) {
                Text(
                    "Für UnifiedPush erst eine Verteiler-App (z. B. ntfy) installieren.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                distributors.forEach { app ->
                    OutlinedButton(
                        onClick = {
                            Push.register(context, app)
                            pushUnified = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("UnifiedPush über ${app.substringAfterLast('.')} aktivieren")
                    }
                }
            }

            HorizontalDivider()

            var wallpaper by remember { mutableStateOf(false) }
            TextButton({ wallpaper = true }) { Text("Chat-Hintergrund für alle Chats") }
            if (wallpaper) WallpaperDialog(Wallpaper.ALL) { wallpaper = false }

            SectionTitle("Speicher")
            SettingsToggle(
                title = "Alle Nachrichten lokal speichern",
                subtitle = "Lädt den gesamten Verlauf verschlüsselt auf dieses Gerät, für Suche und Lesen ohne Netz. " +
                    "Fotos sind enthalten, Videos und Dateien nicht. Ausschalten behält Gespeichertes.",
                checked = archive,
                onChange = { switchArchive(it) }
            )
            if (archive) {
                var mobile by remember { mutableStateOf(Privacy.archiveMobile(context)) }
                SettingsToggle(
                    title = "Auch über mobile Daten laden",
                    subtitle = "Sonst nur im WLAN. Kann viel Datenvolumen verbrauchen.",
                    checked = mobile,
                    onChange = { mobile = it; Privacy.set(context, "archiveMobile", it) }
                )
            }
            if (archive) accounts.list.filter { it.loggedIn }.forEach {
                Text("${it.me}: ${it.archiveStatus.ifEmpty { "wird vorbereitet" }}", style = MaterialTheme.typography.bodySmall)
            }
            if (archive) Text("Geladen wird, solange Funke läuft. Ältere verschlüsselte Nachrichten brauchen den " +
                "Wiederherstellungsschlüssel (Einstellungen → Sicherheit → Gerät verifizieren).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (accounts.list.any { it.archive != null }) TextButton({ deleting = true }) {
                Text("Gespeicherte Nachrichten löschen", color = MaterialTheme.colorScheme.error)
            }

            HorizontalDivider()

            SectionTitle("Datenschutz")
            SettingsToggle(
                title = "Lesebestätigungen",
                subtitle = "Anderen zeigen, wenn du Nachrichten gelesen hast",
                checked = receipts,
                onChange = { value ->
                    receipts = value
                    Privacy.set(context, "receipts", value)
                    accounts.list.filter { it.loggedIn }.forEach { it.pushSettings() }
                }
            )
            SettingsToggle(
                title = "Online-Status zeigen",
                subtitle = "Deinen Online-Status für Kontakte sichtbar machen",
                checked = presence,
                onChange = { value ->
                    presence = value
                    Privacy.set(context, "presence", value)
                    accounts.list.filter { it.loggedIn }.forEach { it.pushSettings() }
                    accounts.list.filter { it.loggedIn }.forEach { a ->
                        a.run {
                            a.call(
                                "PUT",
                                "presence/${Uri.encode(a.me)}/status",
                                JSONObject().put("presence", if (value) "online" else "offline")
                            )
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun AccountSettings(accounts: Accounts, close: () -> Unit) {
    val m = accounts.current
    var profile by remember { mutableStateOf(false) }
    var devices by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var recovery by remember { mutableStateOf<String?>(null) }
    var keyFile by remember { mutableStateOf<Uri?>(null) }
    var password by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { keyFile = it }

    if (profile) ProfileDialog(m) { profile = false }
    if (devices) DevicesDialog(m) { devices = false }
    if (leaving) AlertDialog(onDismissRequest = { leaving = false }, title = { Text("Abmelden") },
        text = { Text("Gespeicherte Nachrichten auf diesem Gerät behalten? Sie erscheinen wieder, " +
            "wenn du dich mit demselben Konto anmeldest.") },
        confirmButton = { TextButton({ leaving = false; close(); accounts.logout(m) }) { Text("Behalten") } },
        dismissButton = { TextButton({ leaving = false; close(); accounts.logout(m, true) }) { Text("Löschen") } })
    recovery?.let { value ->
        AlertDialog(
            onDismissRequest = { recovery = null },
            title = { Text("Wiederherstellungsschlüssel") },
            text = { OutlinedTextField(value, { recovery = it }) },
            confirmButton = { TextButton({ m.recover(value); recovery = null }) { Text("Verifizieren") } }
        )
    }
    keyFile?.let { file ->
        AlertDialog(
            onDismissRequest = { keyFile = null; password = "" },
            title = { Text("Passwort der Schlüsseldatei") },
            text = { OutlinedTextField(password, { password = it }, singleLine = true, visualTransformation = PasswordVisualTransformation()) },
            confirmButton = { TextButton({ m.importKeys(file, password); keyFile = null; password = "" }) { Text("Importieren") } }
        )
    }
    m.info?.let {
        AlertDialog(onDismissRequest = { m.info = null }, text = { Text(it) },
            confirmButton = { TextButton({ m.info = null }) { Text("OK") } })
    }

    SectionTitle("Konto")
    Text(m.me, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    m.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Column {
        SettingsItem("Profil bearbeiten") { profile = true }
        SettingsItem("Verknüpfte Geräte") { devices = true }
        SettingsItem("Abmelden", MaterialTheme.colorScheme.error) { leaving = true }
    }

    HorizontalDivider()

    SectionTitle("Sicherheit")
    Column {
        SettingsItem("Gerät verifizieren") { recovery = "" }
        SettingsItem("Per Emoji verifizieren") { m.verifyOwnDevice() }
        SettingsItem("Schlüssel importieren") { picker.launch("*/*") }
    }
}

@Composable
private fun SettingsItem(title: String, color: Color = Color.Unspecified, click: () -> Unit) {
    Text(title, Modifier.fillMaxWidth().clickable(onClick = click).padding(vertical = 12.dp),
        color = color, style = MaterialTheme.typography.bodyLarge)
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold
    )
}

@Composable
private fun SettingsToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
