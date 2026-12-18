package com.aegis.bastion.console

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.connectbot.terminal.ModifierManager

enum class ModState { OFF, ONCE, LOCKED }

/**
 * CTRL/ALT from the extra-keys row, shared with the soft keyboard: tap arms a
 * modifier for the next key, long-press locks it until tapped again. termlib's
 * keyboard handler reads this and calls [clearTransients] after each key.
 */
class StickyModifiers : ModifierManager {

    var ctrl by mutableStateOf(ModState.OFF)
        private set
    var alt by mutableStateOf(ModState.OFF)
        private set

    override fun isCtrlActive(): Boolean = ctrl != ModState.OFF
    override fun isAltActive(): Boolean = alt != ModState.OFF
    override fun isShiftActive(): Boolean = false

    override fun clearTransients() {
        if (ctrl == ModState.ONCE) ctrl = ModState.OFF
        if (alt == ModState.ONCE) alt = ModState.OFF
    }

    fun tapCtrl() { ctrl = if (ctrl == ModState.OFF) ModState.ONCE else ModState.OFF }
    fun tapAlt() { alt = if (alt == ModState.OFF) ModState.ONCE else ModState.OFF }
    fun lockCtrl() { ctrl = if (ctrl == ModState.LOCKED) ModState.OFF else ModState.LOCKED }
    fun lockAlt() { alt = if (alt == ModState.LOCKED) ModState.OFF else ModState.LOCKED }

    /** libvterm modifier bits (vterm_keycodes.h): SHIFT=1, ALT=2, CTRL=4. */
    fun vtermBits(): Int = (if (isAltActive()) 2 else 0) or (if (isCtrlActive()) 4 else 0)
}
