package com.a0soft.gphone.om7ctl.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object Om7Colors {
    val Background = Color(0xFF0B1016)
    val Surface = Color(0xFF141C26)
    val SurfaceElevated = Color(0xFF1E2937)
    val Primary = Color(0xFF38BDF8)
    val Secondary = Color(0xFF818CF8)
    val OnSurface = Color(0xFFE2E8F0)
    val OnSurfaceMuted = Color(0xFF94A3B8)
    val StopRed = Color(0xFFDC2626)
    val ConnectedGreen = Color(0xFF22C55E)
    val WarnAmber = Color(0xFFF59E0B)
    val ErrorRed = Color(0xFFEF4444)
    val InfoBlue = Color(0xFF60A5FA)
    val DebugMuted = Color(0xFF64748B)
    val YawAccent = Color(0xFF38BDF8)
    val PitchAccent = Color(0xFF34D399)
    val RollAccent = Color(0xFFA78BFA)
}

private val DarkScheme = darkColorScheme(
    primary = Om7Colors.Primary,
    secondary = Om7Colors.Secondary,
    background = Om7Colors.Background,
    surface = Om7Colors.Surface,
    surfaceVariant = Om7Colors.SurfaceElevated,
    onBackground = Om7Colors.OnSurface,
    onSurface = Om7Colors.OnSurface,
    onSurfaceVariant = Om7Colors.OnSurfaceMuted,
    error = Om7Colors.ErrorRed,
)

@Composable
fun Om7CtlTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        content = content,
    )
}
