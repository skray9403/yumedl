package dev.asfakul.yumedl.ui.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

enum class M3eSeed(val label: String, val swatch: Color) {
    COBALT_INDIGO("Cobalt Indigo", Color(0xFFA8C7FA)),
    SAGE_BOTANICAL("Sage Botanical", Color(0xFF9CD67D)),
    TERRACOTTA("Terracotta", Color(0xFFFFB59D)),
}

object M3eMotion {
    fun <T> spatialSpring() = spring<T>(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)
    fun <T> effectsSpring() = spring<T>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)
}

private fun cobaltDark(): ColorScheme = darkColorScheme(
    primary = Color(0xFFA8C7FA),
    onPrimary = Color(0xFF062E6F),
    primaryContainer = Color(0xFF1F4278),
    onPrimaryContainer = Color(0xFFD3E3FD),
    secondary = Color(0xFFC2C7D6),
    onSecondary = Color(0xFF2B313D),
    secondaryContainer = Color(0xFF343B4B),
    onSecondaryContainer = Color(0xFFDEE2F2),
    tertiary = Color(0xFFE0B8F6),
    onTertiary = Color(0xFF422257),
    tertiaryContainer = Color(0xFF5A396F),
    onTertiaryContainer = Color(0xFFF6D9FF),
    background = Color(0xFF111318),
    onBackground = Color(0xFFE2E2E9),
    surface = Color(0xFF111318),
    onSurface = Color(0xFFE2E2E9),
    surfaceVariant = Color(0xFF282B33),
    onSurfaceVariant = Color(0xFFC4C6D0),
    surfaceContainerLowest = Color(0xFF0C0E13),
    surfaceContainerLow = Color(0xFF191B22),
    surfaceContainer = Color(0xFF1E2028),
    surfaceContainerHigh = Color(0xFF282B34),
    surfaceContainerHighest = Color(0xFF333640),
)

private fun sageDark(): ColorScheme = darkColorScheme(
    primary = Color(0xFF9CD67D),
    onPrimary = Color(0xFF113804),
    primaryContainer = Color(0xFF255013),
    onPrimaryContainer = Color(0xFFB7F397),
    secondary = Color(0xFFBCCBB0),
    onSecondary = Color(0xFF273420),
    secondaryContainer = Color(0xFF37482E),
    onSecondaryContainer = Color(0xFFD8E7CB),
    tertiary = Color(0xFFA0CFD0),
    onTertiary = Color(0xFF003738),
    tertiaryContainer = Color(0xFF1E4E4F),
    onTertiaryContainer = Color(0xFFBCEBEC),
    background = Color(0xFF11140F),
    onBackground = Color(0xFFE1E4DB),
    surface = Color(0xFF11140F),
    onSurface = Color(0xFFE1E4DB),
    surfaceVariant = Color(0xFF282D24),
    onSurfaceVariant = Color(0xFFC2C9BC),
    surfaceContainerLowest = Color(0xFF0C0F0A),
    surfaceContainerLow = Color(0xFF191D17),
    surfaceContainer = Color(0xFF1D211B),
    surfaceContainerHigh = Color(0xFF272C25),
    surfaceContainerHighest = Color(0xFF323730),
)

private fun terracottaDark(): ColorScheme = darkColorScheme(
    primary = Color(0xFFFFB59D),
    onPrimary = Color(0xFF55200C),
    primaryContainer = Color(0xFF723520),
    onPrimaryContainer = Color(0xFFFFDBD0),
    secondary = Color(0xFFE7BDB0),
    onSecondary = Color(0xFF442A21),
    secondaryContainer = Color(0xFF5C4036),
    onSecondaryContainer = Color(0xFFFFDBD0),
    tertiary = Color(0xFFD7C68D),
    onTertiary = Color(0xFF3A3005),
    tertiaryContainer = Color(0xFF52461A),
    onTertiaryContainer = Color(0xFFF4E2A7),
    background = Color(0xFF161211),
    onBackground = Color(0xFFECE0DD),
    surface = Color(0xFF161211),
    onSurface = Color(0xFFECE0DD),
    surfaceVariant = Color(0xFF2F2826),
    onSurfaceVariant = Color(0xFFD7C2BC),
    surfaceContainerLowest = Color(0xFF100D0C),
    surfaceContainerLow = Color(0xFF1F1A18),
    surfaceContainer = Color(0xFF231E1C),
    surfaceContainerHigh = Color(0xFF2E2826),
    surfaceContainerHighest = Color(0xFF393331),
)

private fun lightSchemeFor(seed: M3eSeed): ColorScheme = when (seed) {
    M3eSeed.COBALT_INDIGO -> lightColorScheme(
        primary = Color(0xFF2D5DA8),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFD6E3FF),
        onPrimaryContainer = Color(0xFF001B3E),
        tertiary = Color(0xFF6B4EA2),
        tertiaryContainer = Color(0xFFECDCFF),
        background = Color(0xFFF8F9FF),
        surface = Color(0xFFF8F9FF),
        surfaceContainerLow = Color(0xFFF2F3FA),
        surfaceContainer = Color(0xFFECEEF6),
        surfaceContainerHigh = Color(0xFFE6E8F0),
        surfaceContainerHighest = Color(0xFFE0E2EC),
    )
    M3eSeed.SAGE_BOTANICAL -> lightColorScheme(
        primary = Color(0xFF3A6924),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFB7F397),
        onPrimaryContainer = Color(0xFF082100),
        background = Color(0xFFF7FBF1),
        surface = Color(0xFFF7FBF1),
        surfaceContainerLow = Color(0xFFF1F5EB),
        surfaceContainer = Color(0xFFEBEFE5),
        surfaceContainerHigh = Color(0xFFE5EAE0),
        surfaceContainerHighest = Color(0xFFDFE4DA),
    )
    M3eSeed.TERRACOTTA -> lightColorScheme(
        primary = Color(0xFF8F4C34),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFFFDBD0),
        onPrimaryContainer = Color(0xFF390C00),
        background = Color(0xFFFFF8F6),
        surface = Color(0xFFFFF8F6),
        surfaceContainerLow = Color(0xFFFCF1EE),
        surfaceContainer = Color(0xFFF6EBE8),
        surfaceContainerHigh = Color(0xFFF0E5E2),
        surfaceContainerHighest = Color(0xFFEAE0DD),
    )
}

@Composable
fun YumeDlTheme(
    seed: M3eSeed = M3eSeed.COBALT_INDIGO,
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val scheme = if (darkTheme) {
        when (seed) {
            M3eSeed.COBALT_INDIGO -> cobaltDark()
            M3eSeed.SAGE_BOTANICAL -> sageDark()
            M3eSeed.TERRACOTTA -> terracottaDark()
        }
    } else {
        lightSchemeFor(seed)
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
