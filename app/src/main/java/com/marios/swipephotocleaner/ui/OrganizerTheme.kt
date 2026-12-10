package com.marios.swipephotocleaner.ui

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.compose.ui.unit.dp

/** Appearance is independent of all media, Room decisions and sorting scopes. */
enum class Appearance(val label: String) {
    SYSTEM("System"), LIGHT("Light"), DARK("Dark");

    companion object {
        internal fun fromPreference(value: String?): Appearance =
            entries.firstOrNull { it.name == value } ?: SYSTEM
    }
}

internal object AppearancePreferences {
    private const val FILE = "appearance"
    private const val KEY = "theme"
    fun read(context: Context): Appearance = Appearance.fromPreference(
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null))
    fun write(context: Context, appearance: Appearance) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY, appearance.name).apply()
    }

    /** Explicit configuration import checks durable preference persistence on IO. */
    fun writeChecked(context: Context, appearance: Appearance): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY, appearance.name).commit()
}

internal val LocalOrganizerDark = staticCompositionLocalOf { false }

internal val OrganizerLightColors = lightColorScheme(
    primary = Color(0xFF5B4299), onPrimary = Color.White,
    primaryContainer = Color(0xFFE9E0FF), onPrimaryContainer = Color(0xFF392469),
    secondary = Color(0xFF605674), onSecondary = Color.White,
    secondaryContainer = Color(0xFFEFE9F7), onSecondaryContainer = Color(0xFF453759),
    tertiary = Color(0xFF28654B), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD2EBDD), onTertiaryContainer = Color(0xFF16432E),
    background = Color(0xFFF3F2F6), onBackground = Color(0xFF1C1B20),
    surface = Color.White, onSurface = Color(0xFF1C1B20),
    surfaceVariant = Color(0xFFE4E2EB), onSurfaceVariant = Color(0xFF595560),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF3F2F6),
    surfaceContainer = Color(0xFFECEAF1), surfaceContainerHigh = Color(0xFFE4E2EB),
    surfaceContainerHighest = Color(0xFFE1DDE7),
    outline = Color(0xFF77717E), outlineVariant = Color(0xFFD4CFDC),
    error = Color(0xFFA32843), onError = Color.White,
    errorContainer = Color(0xFFFFDFE4), onErrorContainer = Color(0xFF711629),
    inverseSurface = Color(0xFF28262D), inverseOnSurface = Color(0xFFF7F6FA),
    inversePrimary = Color(0xFFC9B8FF), surfaceTint = Color(0xFF5B4299)
)

internal val OrganizerDarkColors = darkColorScheme(
    primary = Color(0xFFC7B6FF), onPrimary = Color(0xFF25164B),
    primaryContainer = Color(0xFF36304B), onPrimaryContainer = Color(0xFFE6DAFF),
    secondary = Color(0xFFC8BBDD), onSecondary = Color(0xFF322743),
    secondaryContainer = Color(0xFF2A2538), onSecondaryContainer = Color(0xFFD9CBF7),
    tertiary = Color(0xFF8BD4AD), onTertiary = Color(0xFF103925),
    tertiaryContainer = Color(0xFF214B35), onTertiaryContainer = Color(0xFFB2E8C8),
    background = Color(0xFF101113), onBackground = Color(0xFFF4F1F7),
    surface = Color(0xFF202126), onSurface = Color(0xFFF4F1F7),
    surfaceVariant = Color(0xFF2F3037), onSurfaceVariant = Color(0xFFC4BEC9),
    surfaceContainerLowest = Color(0xFF101113), surfaceContainerLow = Color(0xFF19191D),
    surfaceContainer = Color(0xFF28292F), surfaceContainerHigh = Color(0xFF2F3037),
    surfaceContainerHighest = Color(0xFF34323A),
    outline = Color(0xFF938D9C), outlineVariant = Color(0xFF45424B),
    error = Color(0xFFFFADB9), onError = Color(0xFF4B1021),
    errorContainer = Color(0xFF46242E), onErrorContainer = Color(0xFFFFD5DC),
    inverseSurface = Color(0xFFE8E4ED), inverseOnSurface = Color(0xFF29262F),
    inversePrimary = Color(0xFF5B4299), surfaceTint = Color(0xFFC7B6FF)
)

/** Data-only colors: never repurpose Keep/success or Trash/error for categories. */
internal val OrganizerStorageLight = listOf(
    OrganizerLightColors.primary, Color(0xFF236D89), Color(0xFF9D6418),
    Color(0xFF71717E), Color(0xFFE0E2E8)
)
internal val OrganizerStorageDark = listOf(
    OrganizerDarkColors.primary, Color(0xFF6BCBE2), Color(0xFFD9AC68),
    Color(0xFF797E8A), Color(0xFF34363F)
)
internal val PairDestinationTint = Color(0xFF5B4299)

internal val OrganizerShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

/** Photos always have a neutral, un-tinted stage, not a theme-dependent filter. */
internal val PhotoStage = Color(0xFF0D0E10)

/** Temporary backing for a light-theme native-to-app system-bar handoff.
 * Nominal pure white/black contrast is >=4.5:1 for either polarity. Actual
 * composited glyphs must be verified independently on the device. */
internal val OrganizerLaunchHandoffBars = Color(0xFF767676)

@Composable
internal fun OrganizerTheme(appearance: Appearance, content: @Composable () -> Unit) {
    val dark = when (appearance) {
        Appearance.SYSTEM -> isSystemInDarkTheme()
        Appearance.LIGHT -> false
        Appearance.DARK -> true
    }
    CompositionLocalProvider(LocalOrganizerDark provides dark) {
        MaterialTheme(
            colorScheme = if (dark) OrganizerDarkColors else OrganizerLightColors,
            shapes = OrganizerShapes,
            content = content
        )
    }
}

/** A Compose Dialog owns its own Window; the Activity's appearance does not
 * propagate reliably to edge-to-edge dialog bars (notably explicit Light/Dark
 * when the Android system uses the opposite appearance). */
@Composable
internal fun OrganizerFullscreenDialogBars() {
    val view = LocalView.current
    val dark = LocalOrganizerDark.current
    val window = (view.parent as? DialogWindowProvider)?.window
    SideEffect {
        window?.let {
            val bars = WindowCompat.getInsetsController(it, it.decorView)
            bars.isAppearanceLightStatusBars = !dark
            bars.isAppearanceLightNavigationBars = !dark
            it.isStatusBarContrastEnforced = false
            it.isNavigationBarContrastEnforced = false
        }
    }
}

/** The covered status strip sits above theme chrome, not above the photo.
 * At this scrim opacity dark glyphs remain legible on the light backdrop;
 * dark mode uses light glyphs. Native Android consent windows are untouched. */
internal val OrganizerPhotoSheetScrim = Color.Black.copy(alpha = .32f)
