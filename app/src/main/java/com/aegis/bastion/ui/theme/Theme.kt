package com.aegis.bastion.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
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

private val AegisColorScheme = darkColorScheme(
    primary = AegisCyan,
    onPrimary = Color(0xFF04212A),
    primaryContainer = Color(0xFF123544),
    onPrimaryContainer = AegisCyanBright,
    secondary = AegisBlue,
    onSecondary = Color(0xFF04172E),
    tertiary = AegisAmber,
    onTertiary = Color(0xFF2A1A00),
    error = AegisRed,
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
    @Suppress("UNUSED_PARAMETER") darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            // Dark is enforced; system bars always use light-on-dark icons.
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
    }

    MaterialTheme(
        colorScheme = AegisColorScheme,
        typography = Typography(),
        content = content,
    )
}
