package com.davex.movies.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Design tokens mirrored from the website (src/index.css):
 *   --background  hsl(0 0% 5%)   #0D0D0D   (body renders #141414 via --card rails)
 *   --foreground  hsl(0 0% 95%)  #F2F2F2
 *   --card        hsl(0 0% 8%)   #141414
 *   --primary     hsl(0 79% 50%) #E41B1B   (vivid crimson)
 *   --secondary   hsl(0 0% 12%)  #1F1F1F
 *   --muted       hsl(0 0% 15%)  #262626
 *   --muted-fg    hsl(0 0% 55%)  #8C8C8C
 *   --border      hsl(0 0% 15%)  #262626
 *   --radius      0.5rem = 8dp
 * The emerald lives only in the launcher icon mark, exactly like the web
 * brand; every app surface follows the site's crimson-on-charcoal theme.
 */
val DavexBackground = Color(0xFF0D0D0D)
val DavexCard = Color(0xFF141414)
val DavexSecondary = Color(0xFF1F1F1F)
val DavexMuted = Color(0xFF262626)
val DavexMutedForeground = Color(0xFF8C8C8C)
val DavexForeground = Color(0xFFF2F2F2)
val DavexPrimary = Color(0xFFE41B1B)
val DavexBorder = Color(0xFF262626)

private val DavexDarkColors = darkColorScheme(
    primary = DavexPrimary,
    onPrimary = Color.White,
    secondary = DavexSecondary,
    onSecondary = DavexForeground,
    background = DavexBackground,
    onBackground = DavexForeground,
    surface = DavexCard,
    onSurface = DavexForeground,
    surfaceVariant = DavexMuted,
    onSurfaceVariant = DavexMutedForeground,
    outline = DavexBorder,
    error = Color(0xFF7F1D1D),
    onError = Color(0xFFFAFAFA),
)

@Composable
fun DavexTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DavexDarkColors,
        typography = DavexTypography,
        content = content,
    )
}
