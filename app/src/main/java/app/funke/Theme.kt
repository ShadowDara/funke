package app.funke

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val light = lightColorScheme(
    primary = Color(0xFF008069), onPrimary = Color.White, primaryContainer = Color(0xFFD9FDD3), onPrimaryContainer = Color(0xFF111B21),
    background = Color.White, surface = Color.White, surfaceVariant = Color(0xFFF0F2F5), onSurface = Color(0xFF111B21),
    onSurfaceVariant = Color(0xFF54656F), secondaryContainer = Color(0xFFE7FCE3), tertiaryContainer = Color(0xFFB3E5FC),
    surfaceContainer = Color.White, surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFF0F2F5))
private val dark = darkColorScheme(
    primary = Color(0xFF00A884), onPrimary = Color(0xFF0B141A), primaryContainer = Color(0xFF005C4B), onPrimaryContainer = Color(0xFFE9EDEF),
    background = Color(0xFF111B21), surface = Color(0xFF111B21), surfaceVariant = Color(0xFF202C33), onSurface = Color(0xFFE9EDEF),
    onSurfaceVariant = Color(0xFF8696A0), secondaryContainer = Color(0xFF103D35), tertiaryContainer = Color(0xFF1D4E63),
    surfaceContainer = Color(0xFF202C33), surfaceContainerHigh = Color(0xFF202C33), surfaceContainerHighest = Color(0xFF2A3942))

@Composable
fun FunkeTheme(content: @Composable () -> Unit) = MaterialTheme(if (isSystemInDarkTheme()) dark else light, content = content)

val chatBackground: Color @Composable get() = if (isSystemInDarkTheme()) Color(0xFF0B141A) else Color(0xFFEFE7DE)
