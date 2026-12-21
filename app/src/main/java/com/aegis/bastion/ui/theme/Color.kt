package com.aegis.bastion.ui.theme

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color

// Command-deck palette. Dark is the default; Light swaps the accents for
// darker shades that stay readable on white. AegisTheme sets the flag; it is
// Compose state, so everything that reads an accent redraws on a switch.
internal val aegisLightPalette = mutableStateOf(false)

private fun pick(dark: Long, light: Long) = Color(if (aegisLightPalette.value) light else dark)

// Surfaces of the dark scheme. The terminal and its key rows always use these.
val AegisBackground = Color(0xFF0B1220)
val AegisSurface = Color(0xFF111B2E)
val AegisSurfaceVariant = Color(0xFF16233A)
val AegisOutline = Color(0xFF27364F)
val AegisOnDark = Color(0xFFE6EDF7)
val AegisOnDarkMuted = Color(0xFF93A4BF)
/** Accent for text on the always-dark terminal area. */
val AegisCyanOnDark = Color(0xFF22D3EE)

val AegisCyan: Color get() = pick(0xFF22D3EE, 0xFF0E7490)
val AegisCyanBright: Color get() = pick(0xFF67E8F9, 0xFF155E75)
val AegisBlue: Color get() = pick(0xFF3B82F6, 0xFF1D4ED8)
val AegisAmber: Color get() = pick(0xFFF59E0B, 0xFFB45309)
val AegisRed: Color get() = pick(0xFFEF4444, 0xFFB91C1C)
val AegisGreen: Color get() = pick(0xFF22C55E, 0xFF15803D)
val AegisSlate: Color get() = pick(0xFF64748B, 0xFF64748B)
