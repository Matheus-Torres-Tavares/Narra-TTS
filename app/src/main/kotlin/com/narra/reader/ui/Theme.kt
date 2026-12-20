package com.narra.reader.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private val DarkColors = darkColorScheme(
    primary = Color(0xFFF2B56B),
    onPrimary = Color(0xFF2B1A04),
    primaryContainer = Color(0xFF3A2A12),
    onPrimaryContainer = Color(0xFFFFDDB0),
    secondary = Color(0xFF9DB7E8),
    onSecondary = Color(0xFF0E1A30),
    secondaryContainer = Color(0xFF232A3A),
    onSecondaryContainer = Color(0xFFD7E2F8),
    background = Color(0xFF0D0E12),
    onBackground = Color(0xFFEDEAE4),
    surface = Color(0xFF0D0E12),
    onSurface = Color(0xFFEDEAE4),
    surfaceVariant = Color(0xFF1E2129),
    onSurfaceVariant = Color(0xFFA9A8A4),
    outline = Color(0xFF3A3D47),
    outlineVariant = Color(0xFF262932),
    surfaceContainerLowest = Color(0xFF0A0B0E),
    surfaceContainerLow = Color(0xFF14161C),
    surfaceContainer = Color(0xFF171920),
    surfaceContainerHigh = Color(0xFF1D2028),
    surfaceContainerHighest = Color(0xFF262A34),
    error = Color(0xFFFFB4A9),
    onError = Color(0xFF5A1A12)
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF9A5A12),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFE3C2),
    onPrimaryContainer = Color(0xFF3A2000),
    secondary = Color(0xFF41608F),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDDE6F7),
    onSecondaryContainer = Color(0xFF12233D),
    background = Color(0xFFFAF6F0),
    onBackground = Color(0xFF1C1A17),
    surface = Color(0xFFFAF6F0),
    onSurface = Color(0xFF1C1A17),
    surfaceVariant = Color(0xFFECE6DC),
    onSurfaceVariant = Color(0xFF615C54),
    outline = Color(0xFFB9B1A5),
    outlineVariant = Color(0xFFDDD6CA),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF5F0E8),
    surfaceContainer = Color(0xFFF1EBE2),
    surfaceContainerHigh = Color(0xFFEBE5DB),
    surfaceContainerHighest = Color(0xFFE4DDD2),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF)
)

private val Base = Typography()

private val NarraTypography = Base.copy(
    displaySmall = Base.displaySmall.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold),
    headlineMedium = Base.headlineMedium.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold),
    headlineSmall = Base.headlineSmall.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold),
    titleLarge = Base.titleLarge.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold)
)

@Composable
fun NarraTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        typography = NarraTypography,
        content = content
    )
}

/** The handful of icons the app needs, drawn from path data to keep the download small. */
object NarraIcons {
    private fun icon(name: String, path: String): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black)).build()

    val Play: ImageVector by lazy { icon("Play", "M8,5v14l11,-7z") }
    val Pause: ImageVector by lazy { icon("Pause", "M6,19h4V5H6v14zM14,5v14h4V5h-4z") }
    val NextChapter: ImageVector by lazy { icon("NextChapter", "M6,18l8.5,-6L6,6v12zM16,6v12h2V6h-2z") }
    val PreviousChapter: ImageVector by lazy { icon("PreviousChapter", "M6,6h2v12H6zM9.5,12l8.5,6V6z") }
    val Rewind: ImageVector by lazy { icon("Rewind", "M11,18V6l-8.5,6 8.5,6zM11.5,12l8.5,6V6l-8.5,6z") }
    val Forward: ImageVector by lazy { icon("Forward", "M4,18l8.5,-6L4,6v12zM13,6v12l8.5,-6L13,6z") }
    val Back: ImageVector by lazy { icon("Back", "M20,11H7.83l5.59,-5.59L12,4l-8,8 8,8 1.41,-1.41L7.83,13H20v-2z") }
    val Add: ImageVector by lazy { icon("Add", "M19,13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z") }
    val Delete: ImageVector by lazy {
        icon("Delete", "M6,19c0,1.1 0.9,2 2,2h8c1.1,0 2,-0.9 2,-2V7H6v12zM19,4h-3.5l-1,-1h-5l-1,1H5v2h14V4z")
    }
    val Chapters: ImageVector by lazy {
        icon("Chapters", "M3,13h2v-2H3v2zM3,17h2v-2H3v2zM3,9h2V7H3v2zM7,13h14v-2H7v2zM7,17h14v-2H7v2zM7,7v2h14V7H7z")
    }
    val Moon: ImageVector by lazy {
        icon(
            "Moon",
            "M12,3c-4.97,0 -9,4.03 -9,9s4.03,9 9,9 9,-4.03 9,-9c0,-0.46 -0.04,-0.92 -0.1,-1.36 " +
                "-0.98,1.37 -2.58,2.26 -4.4,2.26 -2.98,0 -5.4,-2.42 -5.4,-5.4 0,-1.81 0.89,-3.42 2.26,-4.4" +
                "C12.92,3.04 12.46,3 12,3z"
        )
    }
    val Waves: ImageVector by lazy {
        icon("Waves", "M7,18h2V6H7v12zM11,22h2V2h-2v20zM3,14h2v-4H3v4zM15,18h2V6h-2v12zM19,10v4h2v-4h-2z")
    }
    val Check: ImageVector by lazy { icon("Check", "M9,16.17L4.83,12l-1.41,1.41L9,19 21,7l-1.41,-1.41z") }
    val Book: ImageVector by lazy {
        icon(
            "Book",
            "M18,2H6c-1.1,0 -2,0.9 -2,2v16c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2z" +
                "M6,4h5v8l-2.5,-1.5L6,12V4z"
        )
    }
    val ArrowDown: ImageVector by lazy {
        icon("ArrowDown", "M20,12l-1.41,-1.41L13,16.17V4h-2v12.17l-5.58,-5.59L4,12l8,8 8,-8z")
    }
}
