package com.aegis.bastion.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.aegis.bastion.model.NodeState

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF22D3EE),
    onPrimary = Color(0xFF04212A),
    primaryContainer = Color(0xFF123544),
    onPrimaryContainer = Color(0xFF67E8F9),
    secondary = Color(0xFF3B82F6),
    onSecondary = Color(0xFF04172E),
    tertiary = Color(0xFFF59E0B),
    onTertiary = Color(0xFF2A1A00),
    error = Color(0xFFEF4444),
    onError = Color(0xFF2B0909),
    errorContainer = Color(0xFF3B1414),
    onErrorContainer = Color(0xFFFFB4AB),
    background = AegisBackground,
    onBackground = AegisOnDark,
    surface = AegisSurface,
    onSurface = AegisOnDark,
    surfaceVariant = AegisSurfaceVariant,
    onSurfaceVariant = AegisOnDarkMuted,
    outline = AegisOutline,
    outlineVariant = Color(0xFF1E2C44),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF0E7490),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCFF4FB),
    onPrimaryContainer = Color(0xFF083344),
    secondary = Color(0xFF1D4ED8),
    onSecondary = Color.White,
    tertiary = Color(0xFFB45309),
    onTertiary = Color.White,
    error = Color(0xFFB91C1C),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
    background = Color(0xFFF4F7FB),
    onBackground = Color(0xFF0F172A),
    surface = Color.White,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE6ECF4),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFE2E8F0),
)

/** Tabular figures for telemetry so numbers do not jitter between polls. */
val MetricTextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Medium,
    fontSize = 15.sp,
)

val MetricCaptionStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 12.sp,
)

/** Colour for a Slurm node state pill. */
fun colorForState(state: NodeState): Color = when (state) {
    NodeState.IDLE -> AegisGreen
    NodeState.ALLOCATED, NodeState.MIXED -> AegisBlue
    NodeState.DRAIN -> AegisAmber
    NodeState.DOWN -> AegisRed
    NodeState.UNKNOWN -> AegisSlate
}

@Composable
fun AegisTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    aegisLightPalette.value = !darkTheme
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        typography = Typography(),
        content = content,
    )
}
