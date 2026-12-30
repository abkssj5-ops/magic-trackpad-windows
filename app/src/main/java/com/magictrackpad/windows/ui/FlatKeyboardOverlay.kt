package com.magictrackpad.windows.ui

import android.view.MotionEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magictrackpad.windows.hid.SurfaceTheme
import com.magictrackpad.windows.usb.UsbMtpProtocol

enum class KeyboardLayer {
    ALPHA,      // Layer 1: Minimal, ultra-flat core typing only (letters + Shift + Backspace + Space + Enter)
    NUM_NAV,    // Layer 2: Numbers, core punctuation, sticky Ctrl/Alt/Win, Esc/Tab/Del, Arrows
    SYMBOLS_FN  // Layer 2b: Brackets, math/code symbols, F1–F10
}

/**
 * Windows Virtual Key constants matching Win32Input.cs.
 */
object WinVk {
    const val BACK = 0x08
    const val TAB = 0x09
    const val RETURN = 0x0D
    const val ESCAPE = 0x1B
    const val SPACE = 0x20
    const val LEFT = 0x25
    const val UP = 0x26
    const val RIGHT = 0x27
    const val DOWN = 0x28
    const val DELETE = 0x2E
    const val F1 = 0x70
}

/**
 * Ultra-flat, minimal 2-Layer Apple Magic Keyboard prototype summoned/dismissed with a 3-finger tap.
 *
 * Design principles:
 *  - Occupies only the lower ~56% of landscape height so the upper ~44% stays a LIVE trackpad!
 *  - Ultra-flat chiclet keys (34dp height, crisp 1dp hairline border, zero chunky bevels).
 *  - Layer 1 has ZERO clutter (no number row, no F-keys, no arrow cluster) for huge comfortable hit targets.
 *  - Layer 2 holds numbers, symbols, sticky Ctrl/Alt/Win modifiers, Esc/Tab/Del, and arrows cleanly.
 */
@Composable
fun FlatKeyboardOverlay(
    visible: Boolean,
    theme: SurfaceTheme,
    isUsbConnected: Boolean,
    onDismiss: () -> Unit,
    onKeyChar: (char: Char, modifierMask: Int) -> Unit,
    onVirtualKey: (vk: Int, modifierMask: Int) -> Unit,
    onKeyHaptic: () -> Unit,
    modifier: Modifier = Modifier
) {
    var layer by remember { mutableStateOf(KeyboardLayer.ALPHA) }
    var shiftActive by remember { mutableStateOf(false) }
    var capsLock by remember { mutableStateOf(false) }
    var ctrlSticky by remember { mutableStateOf(false) }
    var altSticky by remember { mutableStateOf(false) }
    var winSticky by remember { mutableStateOf(false) }

    val isDark = theme == SurfaceTheme.SPACE_BLACK
    val deckBg = if (isDark) Color(0xEB0E1017) else Color(0xEBDCE0E9)
    val keyBg = if (isDark) Color(0xFF1A1E29) else Color(0xFFF6F8FC)
    val keyFnBg = if (isDark) Color(0xFF131620) else Color(0xFFE5E9F2)
    val keyPressedBg = Color(0xFF3B82F6)
    val keyActiveBg = Color(0xFF2563EB)
    val keyBorder = if (isDark) Color(0x24FFFFFF) else Color(0x30181C24)
    val keyText = if (isDark) Color(0xFFF3F4F6) else Color(0xFF111827)
    val keySubText = if (isDark) Color(0xFF9CA3AF) else Color(0xFF4B5563)

    fun currentModMask(): Int {
        var mask = 0
        if (ctrlSticky) mask = mask or UsbMtpProtocol.MOD_CTRL
        if (shiftActive || capsLock) mask = mask or UsbMtpProtocol.MOD_SHIFT
        if (altSticky) mask = mask or UsbMtpProtocol.MOD_ALT
        if (winSticky) mask = mask or UsbMtpProtocol.MOD_WIN
        return mask
    }

    fun consumeOneShotMods() {
        if (shiftActive && !capsLock) shiftActive = false
        ctrlSticky = false
        altSticky = false
        winSticky = false
    }

    fun emitChar(base: String) {
        onKeyHaptic()
        val mod = currentModMask()
        val effectiveChar = if (layer == KeyboardLayer.ALPHA && (shiftActive || capsLock)) {
            base.uppercase()[0]
        } else {
            base[0]
        }
        // Only pass non-shift modifiers for plain chars (Shift is already baked into uppercase char unless Ctrl/Alt/Win is held)
        val wireMods = if ((mod and (UsbMtpProtocol.MOD_CTRL or UsbMtpProtocol.MOD_ALT or UsbMtpProtocol.MOD_WIN)) != 0) {
            mod
        } else {
            0
        }
        onKeyChar(effectiveChar, wireMods)
        consumeOneShotMods()
    }

    fun emitVk(vk: Int) {
        onKeyHaptic()
        onVirtualKey(vk, currentModMask())
        consumeOneShotMods()
    }

    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .background(deckBg)
                .border(1.dp, keyBorder, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            // Ultra-slim header bar: layer indicator + quick Hide (or 3-finger tap anywhere above)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = when (layer) {
                        KeyboardLayer.ALPHA -> "FLAT KEYS · LAYER 1"
                        KeyboardLayer.NUM_NAV -> "NUMBERS & NAV · LAYER 2"
                        KeyboardLayer.SYMBOLS_FN -> "SYMBOLS & FN · LAYER 2B"
                    } + if (!isUsbConnected) "  (Switch to USB 120Hz Turbo to type on PC)" else "",
                    color = keySubText,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (ctrlSticky || altSticky || winSticky) {
                        val activeMods = buildList {
                            if (ctrlSticky) add("CTRL")
                            if (altSticky) add("ALT")
                            if (winSticky) add("WIN")
                        }.joinToString("+")
                        Text(
                            text = activeMods,
                            color = Color(0xFF60A5FA),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "3F TAP OR HIDE ⌄",
                        color = keySubText,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onDismiss() }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            when (layer) {
                KeyboardLayer.ALPHA -> {
                    // ROW 1: Q W E R T Y U I O P (10 flat, wide keys — zero clutter!)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p").forEach { k ->
                            val label = if (shiftActive || capsLock) k.uppercase() else k
                            FlatKey(label, 1f, keyBg, keyPressedBg, keyBorder, keyText) { emitChar(k) }
                        }
                    }

                    // ROW 2: A S D F G H J K L (natural Apple stagger)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Spacer(modifier = Modifier.width(16.dp))
                        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l").forEach { k ->
                            val label = if (shiftActive || capsLock) k.uppercase() else k
                            FlatKey(label, 1f, keyBg, keyPressedBg, keyBorder, keyText) { emitChar(k) }
                        }
                        Spacer(modifier = Modifier.width(16.dp))
                    }

                    // ROW 3: Shift · Z X C V B N M · Backspace
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FlatKey(
                            label = if (capsLock) "⇪" else "⇧",
                            weight = 1.45f,
                            bg = if (shiftActive || capsLock) keyActiveBg else keyFnBg,
                            pressedBg = keyPressedBg,
                            border = keyBorder,
                            textColor = if (shiftActive || capsLock) Color.White else keyText
                        ) {
                            onKeyHaptic()
                            if (shiftActive && !capsLock) {
                                capsLock = true
                            } else if (capsLock) {
                                capsLock = false
                                shiftActive = false
                            } else {
                                shiftActive = true
                            }
                        }
                        listOf("z", "x", "c", "v", "b", "n", "m").forEach { k ->
                            val label = if (shiftActive || capsLock) k.uppercase() else k
                            FlatKey(label, 1f, keyBg, keyPressedBg, keyBorder, keyText) { emitChar(k) }
                        }
                        FlatKey("⌫", 1.45f, keyFnBg, keyPressedBg, keyBorder, keyText) { emitVk(WinVk.BACK) }
                    }

                    // ROW 4: 123/⌘ (Layer 2) · , · Extra-Wide Space · . · Enter
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FlatKey("123 ⌘", 1.6f, keyFnBg, keyPressedBg, keyBorder, Color(0xFF60A5FA)) {
                            onKeyHaptic()
                            layer = KeyboardLayer.NUM_NAV
                        }
                        FlatKey(",", 0.9f, keyBg, keyPressedBg, keyBorder, keyText) { emitChar(",") }
                        FlatKey("space", 4.6f, keyBg, keyPressedBg, keyBorder, keySubText) { emitVk(WinVk.SPACE) }
                        FlatKey(".", 0.9f, keyBg, keyPressedBg, keyBorder, keyText) { emitChar(".") }
                        FlatKey("↵", 1.6f, keyActiveBg, keyPressedBg, keyBorder, Color.White) { emitVk(WinVk.RETURN) }
                    }
                }

                KeyboardLayer.NUM_NAV -> {
                    // ROW 1: 1 2 3 4 5 6 7 8 9 0
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").forEach { k ->
                            FlatKey(k, 1f, keyBg, keyPressedBg, keyBorder, keyText) { emitChar(k) }
                        }
                    }

                    // ROW 2: Core punctuation + quick clipboard shortcuts
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf("-", "/", ":", ";", "(", ")", "?", "!", "'", "\"").forEach { k ->
                            FlatKey(k, 1f, keyBg, keyPressedBg, keyBorder, keyText) { emitChar(k) }
                        }
                    }

                    // ROW 3: Sticky Modifiers + Esc / Tab / Arrows / Del
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FlatKey(
                            "Ctrl", 1.15f,
                            if (ctrlSticky) keyActiveBg else keyFnBg,
                            keyPressedBg, keyBorder,
                            if (ctrlSticky) Color.White else keyText
                        ) { onKeyHaptic(); ctrlSticky = !ctrlSticky }

                        FlatKey(
                            "Alt", 1.0f,
                            if (altSticky) keyActiveBg else keyFnBg,
                            keyPressedBg, keyBorder,
                            if (altSticky) Color.White else keyText
                        ) { onKeyHaptic(); altSticky = !altSticky }

                        FlatKey(
                            "Win", 1.0f,
                            if (winSticky) keyActiveBg else keyFnBg,
                            keyPressedBg, keyBorder,
                            if (winSticky) Color.White else keyText
                        ) { onKeyHaptic(); winSticky = !winSticky }

                        FlatKey("Esc", 1.0f, keyFnBg, keyPressedBg, keyBorder, keyText) { emitVk(WinVk.ESCAPE) }
                        FlatKey("Tab", 1.0f, keyFnBg, keyPressedBg, keyBorder, keyText) { emitVk(WinVk.TAB) }
                        FlatKey("←", 0.9f, keyBg, keyPressedBg, keyBorder, keyText) { emitVk(WinVk.LEFT) }
                        FlatKey("↑", 0.9f, keyBg, keyPressedBg, keyBorder, keyText) { emitVk(WinVk.UP) }
                        FlatKey("↓", 0.9f, keyBg, keyPressedBg, keyBorder, keyText) { emitVk(WinVk.DOWN) }
                        FlatKey("→", 0.9f, keyBg, keyPressedBg, keyBorder, keyText) { emitVk(WinVk.RIGHT) }
                        FlatKey("Del", 1.0f, keyFnBg, keyPressedBg, keyBorder, keyText) { emitVk(WinVk.DELETE) }
                    }

                    // ROW 4: ABC · #+= · Copy/Paste/Undo · Backspace · Enter
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FlatKey("ABC", 1.4f, keyFnBg, keyPressedBg, keyBorder, Color(0xFF60A5FA)) {
                            onKeyHaptic()
                            layer = KeyboardLayer.ALPHA
                        }
                        FlatKey("#+=", 1.2f, keyFnBg, keyPressedBg, keyBorder, keyText) {
                            onKeyHaptic()
                            layer = KeyboardLayer.SYMBOLS_FN
                        }
                        FlatKey("Copy", 1.15f, keyFnBg, keyPressedBg, keyBorder, keyText) {
                            onKeyHaptic(); onKeyChar('c', UsbMtpProtocol.MOD_CTRL)
                        }
                        FlatKey("Paste", 1.2f, keyFnBg, keyPressedBg, keyBorder, keyText) {
                            onKeyHaptic(); onKeyChar('v', UsbMtpProtocol.MOD_CTRL)
                        }
                        FlatKey("Undo", 1.15f, keyFnBg, keyPressedBg, keyBorder, keyText) {
                            onKeyHaptic(); onKeyChar('z', UsbMtpProtocol.MOD_CTRL)
                        }
                        FlatKey("⌫", 1.2f, keyFnBg, keyPressedBg, keyBorder, keyText) { emitVk(WinVk.BACK) }
                        FlatKey("↵", 1.3f, keyActiveBg, keyPressedBg, keyBorder, Color.White) { emitVk(WinVk.RETURN) }
                    }
                }

                KeyboardLayer.SYMBOLS_FN -> {
                    // ROW 1: Code & Math Symbols
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf("[", "]", "{", "}", "#", "%", "^", "*", "+", "=").forEach { k ->
                            FlatKey(k, 1f, keyBg, keyPressedBg, keyBorder, keyText) { emitChar(k) }
                        }
                    }

                    // ROW 2: Extra Symbols
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf("_", "\\", "|", "~", "<", ">", "@", "$", "&", "`").forEach { k ->
                            FlatKey(k, 1f, keyBg, keyPressedBg, keyBorder, keyText) { emitChar(k) }
                        }
                    }

                    // ROW 3: Function Keys F1..F10
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        for (n in 1..10) {
                            FlatKey("F$n", 1f, keyFnBg, keyPressedBg, keyBorder, keySubText) {
                                emitVk(WinVk.F1 + (n - 1))
                            }
                        }
                    }

                    // ROW 4: ABC · 123 · Space · Backspace · Enter
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FlatKey("ABC", 1.5f, keyFnBg, keyPressedBg, keyBorder, Color(0xFF60A5FA)) {
                            onKeyHaptic()
                            layer = KeyboardLayer.ALPHA
                        }
                        FlatKey("123", 1.3f, keyFnBg, keyPressedBg, keyBorder, keyText) {
                            onKeyHaptic()
                            layer = KeyboardLayer.NUM_NAV
                        }
                        FlatKey("space", 4.0f, keyBg, keyPressedBg, keyBorder, keySubText) { emitVk(WinVk.SPACE) }
                        FlatKey("⌫", 1.4f, keyFnBg, keyPressedBg, keyBorder, keyText) { emitVk(WinVk.BACK) }
                        FlatKey("↵", 1.4f, keyActiveBg, keyPressedBg, keyBorder, Color.White) { emitVk(WinVk.RETURN) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun RowScope.FlatKey(
    label: String,
    weight: Float,
    bg: Color,
    pressedBg: Color,
    border: Color,
    textColor: Color,
    onPress: () -> Unit
) {
    var pressed by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .weight(weight)
            .height(34.dp) // Ultra-flat low-profile Apple Magic Keyboard chiclet height
            .clip(RoundedCornerShape(6.dp))
            .background(if (pressed) pressedBg else bg)
            .border(0.75.dp, border, RoundedCornerShape(6.dp))
            .pointerInteropFilter { event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        pressed = true
                        onPress()
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        pressed = false
                        true
                    }
                    else -> true
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (pressed) Color.White else textColor,
            fontSize = if (label.length > 2) 11.sp else 14.sp,
            fontWeight = if (label.length > 2) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1
        )
    }
}
