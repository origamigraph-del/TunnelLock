package app.tunnellock.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import app.tunnellock.R
import app.tunnellock.vpn.Phase

/** The state a dark area is painted for: a working tunnel, a closed gate, or a lost connection. */
enum class Mood { ON, LOCK, WARN }

fun Phase.mood(): Mood = when (this) {
    Phase.CONNECTED -> Mood.ON
    Phase.RECONNECTING -> Mood.WARN
    else -> Mood.LOCK
}

/** A radial gradient from the light in the middle to the dark edge. */
@Immutable
class MoodColors(val center: Color, val middle: Color, val edge: Color)

/** The app's own colours; the Material scheme below is derived from them. */
@Immutable
class TunnelColors(
    val dark: Boolean,
    val bg: Color,
    val surface: Color,
    val ink: Color,
    val muted: Color,
    val line: Color,
    val brand: Color,
    val onBrand: Color,
    val soft: Color,
    val onSoft: Color,
    val amber: Color,
    val amberSoft: Color,
    val red: Color,
    val redSoft: Color,
    val track: Color,
    private val on: MoodColors,
    private val lock: MoodColors,
    private val warn: MoodColors,
) {
    fun mood(mood: Mood): MoodColors = when (mood) {
        Mood.ON -> on
        Mood.LOCK -> lock
        Mood.WARN -> warn
    }
}

private val Light = TunnelColors(
    dark = false,
    bg = Color(0xFFF1F4F2),
    surface = Color(0xFFFFFFFF),
    ink = Color(0xFF12211E),
    muted = Color(0xFF4F605B),
    line = Color(0xFFDBE3DF),
    brand = Color(0xFF0B5D54),
    onBrand = Color(0xFFFFFFFF),
    soft = Color(0xFFD6EAE4),
    onSoft = Color(0xFF0A453E),
    amber = Color(0xFF8F4700),
    amberSoft = Color(0xFFFBE7D1),
    red = Color(0xFFA8261C),
    redSoft = Color(0xFFFBE1DD),
    track = Color(0xFFC3CFCA),
    on = MoodColors(Color(0xFF23A892), Color(0xFF0B5D54), Color(0xFF04302B)),
    lock = MoodColors(Color(0xFF456270), Color(0xFF22323A), Color(0xFF0E171C)),
    warn = MoodColors(Color(0xFFE0801E), Color(0xFF8F4700), Color(0xFF3D1C00)),
)

private val Dark = TunnelColors(
    dark = true,
    bg = Color(0xFF0D1513),
    surface = Color(0xFF17211E),
    ink = Color(0xFFE6EFEC),
    muted = Color(0xFFA0B2AC),
    line = Color(0xFF2A3833),
    brand = Color(0xFF74CDBE),
    onBrand = Color(0xFF06231E),
    soft = Color(0xFF173F39),
    onSoft = Color(0xFFBFEAE0),
    amber = Color(0xFFF0B26E),
    amberSoft = Color(0xFF3A2710),
    red = Color(0xFFFFB0A6),
    redSoft = Color(0xFF42201C),
    track = Color(0xFF40504A),
    on = MoodColors(Color(0xFF1C8C7A), Color(0xFF0A4B44), Color(0xFF031F1C)),
    lock = MoodColors(Color(0xFF38515D), Color(0xFF1A272E), Color(0xFF090F13)),
    warn = MoodColors(Color(0xFFBD6812), Color(0xFF703800), Color(0xFF2C1400)),
)

private val LocalTunnelColors = staticCompositionLocalOf { Light }

/** Shorthand for the current colours. */
val tl: TunnelColors
    @Composable get() = LocalTunnelColors.current

@OptIn(ExperimentalTextApi::class)
private fun vazirmatn(weight: FontWeight) = Font(
    R.font.vazirmatn,
    weight = weight,
    variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
)

private val Vazirmatn = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold).map(::vazirmatn),
)

private fun style(size: Int, line: Int, weight: FontWeight) =
    TextStyle(fontFamily = Vazirmatn, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)

private val TunnelTypography = Typography(
    displayLarge = style(38, 52, FontWeight.ExtraBold),
    displayMedium = style(38, 52, FontWeight.ExtraBold),
    displaySmall = style(38, 52, FontWeight.ExtraBold),
    headlineLarge = style(28, 40, FontWeight.ExtraBold),
    headlineMedium = style(26, 38, FontWeight.ExtraBold),
    headlineSmall = style(21, 31, FontWeight.ExtraBold),
    titleLarge = style(20, 29, FontWeight.ExtraBold),
    titleMedium = style(16, 25, FontWeight.Bold),
    titleSmall = style(14, 22, FontWeight.Bold),
    bodyLarge = style(15, 26, FontWeight.Normal),
    bodyMedium = style(14, 24, FontWeight.Normal),
    bodySmall = style(13, 21, FontWeight.Normal),
    labelLarge = style(15, 23, FontWeight.Bold),
    labelMedium = style(13, 20, FontWeight.SemiBold),
    labelSmall = style(12, 18, FontWeight.SemiBold),
)

private val TunnelShapes = Shapes(
    extraSmall = RoundedCornerShape(14.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(26.dp),
)

@Composable
fun TunnelLockTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val c = if (dark) Dark else Light
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = c.brand,
        onPrimary = c.onBrand,
        primaryContainer = c.soft,
        onPrimaryContainer = c.onSoft,
        secondary = c.brand,
        onSecondary = c.onBrand,
        secondaryContainer = c.soft,
        onSecondaryContainer = c.onSoft,
        tertiary = c.amber,
        tertiaryContainer = c.amberSoft,
        onTertiaryContainer = c.ink,
        background = c.bg,
        onBackground = c.ink,
        surface = c.surface,
        onSurface = c.ink,
        surfaceVariant = c.line,
        onSurfaceVariant = c.muted,
        surfaceTint = c.surface,
        surfaceBright = c.surface,
        surfaceDim = c.bg,
        surfaceContainerLowest = c.surface,
        surfaceContainerLow = c.surface,
        surfaceContainer = c.surface,
        surfaceContainerHigh = c.surface,
        surfaceContainerHighest = c.surface,
        error = c.red,
        errorContainer = c.redSoft,
        onErrorContainer = c.ink,
        outline = c.muted,
        outlineVariant = c.line,
    )
    // Pages without a Surface or Scaffold around them would otherwise write in black, also in the dark theme.
    CompositionLocalProvider(LocalTunnelColors provides c, LocalContentColor provides c.ink) {
        MaterialTheme(colorScheme = scheme, typography = TunnelTypography, shapes = TunnelShapes, content = content)
    }
}

/** Status-bar icons for the screen's top: light ones over a dark header, dark ones over a light page. */
@Composable
fun StatusBarIcons(light: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        val window = view.context.activity()?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !light
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
