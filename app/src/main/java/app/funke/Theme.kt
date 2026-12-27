package app.funke

import android.app.Activity
import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Hell"),
    DARK("Dunkel")
}

enum class AccentStyle(
    val label: String,
    val lightPrimary: Color,
    val lightContainer: Color,
    val lightSecondaryContainer: Color,
    val lightChatBg: Color,
    val darkPrimary: Color,
    val darkContainer: Color,
    val darkSecondaryContainer: Color,
    val darkChatBg: Color
) {
    GREEN(
        "Funke Grün",
        lightPrimary = Color(0xFF008069),
        lightContainer = Color(0xFFD9FDD3),
        lightSecondaryContainer = Color(0xFFE7FCE3),
        lightChatBg = Color(0xFFEFE7DE),
        darkPrimary = Color(0xFF00A884),
        darkContainer = Color(0xFF005C4B),
        darkSecondaryContainer = Color(0xFF103D35),
        darkChatBg = Color(0xFF0B141A)
    ),
    BLUE(
        "Ozeanblau",
        lightPrimary = Color(0xFF1565C0),
        lightContainer = Color(0xFFD6E9FF),
        lightSecondaryContainer = Color(0xFFE8F2FF),
        lightChatBg = Color(0xFFEAF0F6),
        darkPrimary = Color(0xFF64B5F6),
        darkContainer = Color(0xFF0D47A1),
        darkSecondaryContainer = Color(0xFF16324F),
        darkChatBg = Color(0xFF0B121A)
    ),
    PURPLE(
        "Lavendel",
        lightPrimary = Color(0xFF6A3EA1),
        lightContainer = Color(0xFFEBDDFF),
        lightSecondaryContainer = Color(0xFFF4ECFF),
        lightChatBg = Color(0xFFF0ECF5),
        darkPrimary = Color(0xFFCBB2FF),
        darkContainer = Color(0xFF4C2A78),
        darkSecondaryContainer = Color(0xFF2E2240),
        darkChatBg = Color(0xFF110E18)
    ),
    ORANGE(
        "Bernstein",
        lightPrimary = Color(0xFFC45B00),
        lightContainer = Color(0xFFFFE5CC),
        lightSecondaryContainer = Color(0xFFFFF1E3),
        lightChatBg = Color(0xFFF5EEE6),
        darkPrimary = Color(0xFFFFB26B),
        darkContainer = Color(0xFF7D3A00),
        darkSecondaryContainer = Color(0xFF3D2714),
        darkChatBg = Color(0xFF17110C)
    ),
    ROSE(
        "Beere",
        lightPrimary = Color(0xFFB52B5A),
        lightContainer = Color(0xFFFFD9E6),
        lightSecondaryContainer = Color(0xFFFFECF2),
        lightChatBg = Color(0xFFF5ECEF),
        darkPrimary = Color(0xFFFF8DB0),
        darkContainer = Color(0xFF7A1C3D),
        darkSecondaryContainer = Color(0xFF3F1D29),
        darkChatBg = Color(0xFF170E12)
    )
}

object Appearance {
    private const val PREFS = "appearance"
    var mode by mutableStateOf(ThemeMode.SYSTEM); private set
    var accent by mutableStateOf(AccentStyle.GREEN); private set
    var dynamicColor by mutableStateOf(false); private set
    var fontScale by mutableStateOf(1.0f); private set

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, 0)

    fun load(c: Context) {
        val p = prefs(c)
        mode = ThemeMode.entries.firstOrNull { it.name == p.getString("mode", null) } ?: ThemeMode.SYSTEM
        accent = AccentStyle.entries.firstOrNull { it.name == p.getString("accent", null) } ?: AccentStyle.GREEN
        dynamicColor = p.getBoolean("dynamicColor", false)
        fontScale = p.getFloat("fontScale", 1.0f).coerceIn(0.85f, 1.3f)
    }

    fun updateMode(c: Context, value: ThemeMode) {
        mode = value
        prefs(c).edit().putString("mode", value.name).apply()
    }

    fun updateAccent(c: Context, value: AccentStyle) {
        accent = value
        prefs(c).edit().putString("accent", value.name).apply()
    }

    fun updateDynamicColor(c: Context, value: Boolean) {
        dynamicColor = value
        prefs(c).edit().putBoolean("dynamicColor", value).apply()
    }

    fun updateFontScale(c: Context, value: Float) {
        val clamped = value.coerceIn(0.85f, 1.3f)
        fontScale = clamped
        prefs(c).edit().putFloat("fontScale", clamped).apply()
    }

    fun reset(c: Context) {
        mode = ThemeMode.SYSTEM
        accent = AccentStyle.GREEN
        dynamicColor = false
        fontScale = 1.0f
        prefs(c).edit().clear().apply()
    }
}

private val LocalFunkeDark = compositionLocalOf { false }

val isAppDark: Boolean @Composable get() = LocalFunkeDark.current

private fun lightScheme(a: AccentStyle) = lightColorScheme(
    primary = a.lightPrimary,
    onPrimary = Color.White,
    primaryContainer = a.lightContainer,
    onPrimaryContainer = Color(0xFF111B21),
    background = Color.White,
    surface = Color.White,
    surfaceVariant = Color(0xFFF0F2F5),
    onSurface = Color(0xFF111B21),
    onSurfaceVariant = Color(0xFF54656F),
    secondaryContainer = a.lightSecondaryContainer,
    tertiaryContainer = Color(0xFFB3E5FC),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFF0F2F5)
)

private fun darkScheme(a: AccentStyle) = darkColorScheme(
    primary = a.darkPrimary,
    onPrimary = Color(0xFF0B141A),
    primaryContainer = a.darkContainer,
    onPrimaryContainer = Color(0xFFE9EDEF),
    background = Color(0xFF111B21),
    surface = Color(0xFF111B21),
    surfaceVariant = Color(0xFF202C33),
    onSurface = Color(0xFFE9EDEF),
    onSurfaceVariant = Color(0xFF8696A0),
    secondaryContainer = a.darkSecondaryContainer,
    tertiaryContainer = Color(0xFF1D4E63),
    surfaceContainer = Color(0xFF202C33),
    surfaceContainerHigh = Color(0xFF202C33),
    surfaceContainerHighest = Color(0xFF2A3942)
)

@Composable
fun FunkeTheme(content: @Composable () -> Unit) {
    val dark = when (Appearance.mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val view = LocalView.current
    val context = view.context
    val colors = if (Appearance.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (dark) darkScheme(Appearance.accent) else lightScheme(Appearance.accent)
    }
    if (!view.isInEditMode) {
        SideEffect {
            val window = (context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    val base = LocalDensity.current
    val scaled = Density(base.density, base.fontScale * Appearance.fontScale)
    CompositionLocalProvider(LocalFunkeDark provides dark, LocalDensity provides scaled) {
        MaterialTheme(colorScheme = colors, content = content)
    }
}

val chatBackground: Color
    @Composable get() = if (isAppDark) Appearance.accent.darkChatBg else Appearance.accent.lightChatBg
