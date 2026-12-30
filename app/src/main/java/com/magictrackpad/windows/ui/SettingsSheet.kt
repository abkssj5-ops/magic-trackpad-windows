package com.magictrackpad.windows.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magictrackpad.windows.hid.HapticIntensity
import com.magictrackpad.windows.hid.SmoothingLevel
import com.magictrackpad.windows.hid.SurfaceTheme
import com.magictrackpad.windows.hid.TrackpadSettings
import com.magictrackpad.windows.touch.HapticEngine
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsSheet(
    settings: TrackpadSettings,
    hapticEngine: HapticEngine,
    onSettingsChanged: (TrackpadSettings) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF13161E)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Magic Trackpad Tuning (v1.1)",
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold
            )

            // Taptic Haptics Strength + Live Test Button
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Taptic Feedback Strength",
                        color = Color(0xFFD1D5DB),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    OutlinedButton(
                        onClick = { hapticEngine.testTapticSample(settings.hapticIntensity) },
                        enabled = settings.hapticIntensity != HapticIntensity.OFF
                    ) {
                        Text("Test Taptic", fontSize = 12.sp)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HapticIntensity.entries.forEach { preset ->
                        FilterChip(
                            selected = settings.hapticIntensity == preset,
                            onClick = {
                                onSettingsChanged(settings.copy(hapticIntensity = preset))
                                hapticEngine.testTapticSample(preset)
                            },
                            label = { Text(preset.label, fontSize = 12.sp) }
                        )
                    }
                }
            }

            SettingToggleRow(
                title = "Tap Confirmation Haptics",
                subtitle = "Light tick on 1-finger tap, crisp double-tick on 2-finger right-click",
                checked = settings.tapHapticsEnabled,
                onCheckedChange = { onSettingsChanged(settings.copy(tapHapticsEnabled = it)) }
            )

            SettingToggleRow(
                title = "3- & 4-Finger Gesture Engage Pulse",
                subtitle = "Tactile confirmation thump when multi-finger Windows gestures lock in",
                checked = settings.gestureHapticsEnabled,
                onCheckedChange = { onSettingsChanged(settings.copy(gestureHapticsEnabled = it)) }
            )

            SettingToggleRow(
                title = "2-Finger Scroll Micro-Detents",
                subtitle = "Subtle mechanical scroll wheel ticks while smoothly scrolling with 2 fingers",
                checked = settings.scrollDetentsEnabled,
                onCheckedChange = { onSettingsChanged(settings.copy(scrollDetentsEnabled = it)) }
            )

            // Millimeter-Domain Adaptive Smoothing (One-Euro Filter)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Pointer & Scroll Smoothing (Millimeter One-Euro)",
                    color = Color(0xFFD1D5DB),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmoothingLevel.entries.forEach { level ->
                        FilterChip(
                            selected = settings.smoothing == level,
                            onClick = { onSettingsChanged(settings.copy(smoothing = level)) },
                            label = { Text(level.label, fontSize = 12.sp) }
                        )
                    }
                }
            }

            // Curved-Edge Guard Inset (crucial for Samsung S22 Ultra waterfall edges)
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Curved-Edge Guard (Anti-Accidental Touches)",
                        color = Color(0xFFD1D5DB),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "${(settings.edgeGuardPercent * 100f).roundToInt()}%",
                        color = Color(0xFF60A5FA),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Slider(
                    value = settings.edgeGuardPercent * 100f,
                    onValueChange = { pct ->
                        onSettingsChanged(settings.copy(edgeGuardPercent = (pct.roundToInt() / 100f).coerceIn(0f, 0.14f)))
                    },
                    valueRange = 0f..12f,
                    steps = 11
                )
            }

            // Target Bluetooth HID Report Rate
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Bluetooth HID Cadence (90 Hz = Smoothest ACL)",
                        color = Color(0xFFD1D5DB),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "${settings.maxReportHz} Hz",
                        color = Color(0xFF60A5FA),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Slider(
                    value = settings.maxReportHz.toFloat(),
                    onValueChange = { hz ->
                        onSettingsChanged(settings.copy(maxReportHz = (hz / 10f).roundToInt() * 10))
                    },
                    valueRange = 60f..120f,
                    steps = 5
                )
            }

            // Glass Finish
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Glass Surface Finish",
                    color = Color(0xFFD1D5DB),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SurfaceTheme.entries.forEach { theme ->
                        FilterChip(
                            selected = settings.surfaceTheme == theme,
                            onClick = { onSettingsChanged(settings.copy(surfaceTheme = theme)) },
                            label = { Text(theme.label, fontSize = 12.sp) }
                        )
                    }
                }
            }

            SettingToggleRow(
                title = "Native Palm Rejection",
                subtitle = "Flags wide palm contacts with HID Confidence = 0 for Windows suppression",
                checked = settings.palmRejectionEnabled,
                onCheckedChange = { onSettingsChanged(settings.copy(palmRejectionEnabled = it)) }
            )

            SettingToggleRow(
                title = "Show Active Glass Boundary",
                subtitle = "Subtle chamfer hairline showing the curved-edge guard boundary",
                checked = settings.showActiveBorder,
                onCheckedChange = { onSettingsChanged(settings.copy(showActiveBorder = it)) }
            )

            SettingToggleRow(
                title = "Touch Contact Ripples",
                subtitle = "Subtle halo glow under active fingers on glass",
                checked = settings.showTouchRipples,
                onCheckedChange = { onSettingsChanged(settings.copy(showTouchRipples = it)) }
            )

            SettingToggleRow(
                title = "Experimental Surface Force Press",
                subtitle = "Off by default to prevent accidental clicks when rolling your finger",
                checked = settings.forcePressEnabled,
                onCheckedChange = { onSettingsChanged(settings.copy(forcePressEnabled = it)) }
            )

            SettingToggleRow(
                title = "Auto-Reconnect to Last Windows PC",
                subtitle = "Automatically reconnects to your Windows host when opening Magic Trackpad",
                checked = settings.autoReconnect,
                onCheckedChange = { onSettingsChanged(settings.copy(autoReconnect = it)) }
            )

            // Recommended Windows 11 Settings for Maximum Magic Trackpad Feel
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF1A1F2B))
                    .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(14.dp))
                    .padding(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "RECOMMENDED WINDOWS 11 TOUCHPAD TUNING",
                        color = Color(0xFF6EE7B7),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = "In Windows Settings → Bluetooth & devices → Touchpad:\n" +
                            "• Cursor speed: 6 or 7\n" +
                            "• Taps → Touchpad sensitivity: Medium or Low sensitivity (eliminates stray taps)\n" +
                            "• Scroll & zoom: Enable Drag two fingers to scroll + Pinch to zoom",
                        color = Color(0xFFD1D5DB),
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                color = Color(0xFF9CA3AF),
                fontSize = 11.sp
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
