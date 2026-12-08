package io.kazutoiris.pure.shot.ui.settings

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * Deterministic avatar colors for apps that do not ship an application icon.
 *
 * The color depends only on the package name, so a row keeps the same color across refreshes and
 * while scrolling. The letter color is chosen from the background luminance rather than the theme
 * so it stays readable on every palette entry.
 */
internal object AppIconPalette {

    private val colors = listOf(
        Color(0xFF3949AB), // indigo
        Color(0xFF00796B), // teal
        Color(0xFFD84315), // deep orange
        Color(0xFF7B1FA2), // purple
        Color(0xFF2E7D32), // green
        Color(0xFF1565C0), // blue
        Color(0xFFC2185B), // pink
        Color(0xFF5D4037), // brown
    )

    /** Stable palette entry for [packageName]. */
    fun colorFor(packageName: String): Color {
        val index = (packageName.hashCode() and Int.MAX_VALUE) % colors.size
        return colors[index]
    }

    /** Black or white, whichever reads better on [background]. */
    fun contentColorFor(background: Color): Color =
        if (background.luminance() > 0.5f) Color.Black else Color.White
}
