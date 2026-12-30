package com.magictrackpad.windows.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import com.magictrackpad.windows.hid.SmoothingLevel
import com.magictrackpad.windows.hid.SurfaceTheme
import com.magictrackpad.windows.hid.TrackpadSettings
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    settings: TrackpadSettings,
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
                text = "Magic Trackpad Settings",
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold
            )

            // Adaptive Smoothing (One-Euro Filter)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Pointer & Scroll Smoothing (One-Euro Filter)",
                    color = Color(0xFFD1D5DB),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmoothingLevel.entries.forEach { level ->
                        FilterChip(
                            selected = settings.smoothing == level,
                            onClick = { onSettingsChanged(settings.copy(smoothing = level)) },
                            label = { Text(level.label, fontSize = 12.sp) }
                        )
                    }
                }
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

            // Target HID Report Rate
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Bluetooth HID Report Rate Cap",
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
                    valueRange = 60f..140f,
                    steps = 7
                )
            }

            SettingToggleRow(
                title = "Taptic Click Haptics",
                subtitle = "Crisp linear-motor feedback on Clickpad press & Force Click",
                checked = settings.hapticsEnabled,
                onCheckedChange = { onSettingsChanged(settings.copy(hapticsEnabled = it)) }
            )

            SettingToggleRow(
                title = "Full-Surface Force Press",
                subtitle = "Press firmly with one finger anywhere on glass to trigger physical click",
                checked = settings.forcePressEnabled,
                onCheckedChange = { onSettingsChanged(settings.copy(forcePressEnabled = it)) }
            )

            SettingToggleRow(
                title = "Native Palm & Edge Rejection",
                subtitle = "Flags palm touches with HID Confidence = 0 for Windows suppression",
                checked = settings.palmRejectionEnabled,
                onCheckedChange = { onSettingsChanged(settings.copy(palmRejectionEnabled = it)) }
            )

            SettingToggleRow(
                title = "Touch Contact Ripples",
                subtitle = "Subtle halo feedback under active fingers on glass",
                checked = settings.showTouchRipples,
                onCheckedChange = { onSettingsChanged(settings.copy(showTouchRipples = it)) }
            )

            // Native Windows PTP Gesture Parity Reference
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
                        text = "NATIVE WINDOWS PRECISION TOUCHPAD GESTURES",
                        color = Color(0xFF6EE7B7),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = "• 1 Finger: Move, Tap-to-Click, Double-Tap & Drag\n" +
                            "• 2 Fingers: Smooth Inertial Scroll, Pinch-to-Zoom, 2-Finger Tap Right-Click\n" +
                            "• 3 Fingers: Swipe Up (Task View), Down (Desktop), Left/Right (Switch Apps), Tap (Search)\n" +
                            "• 4 Fingers: Swipe Left/Right (Switch Virtual Desktops), Tap (Notification Center)\n" +
                            "Customize all gestures natively in Windows Settings → Bluetooth & devices → Touchpad.",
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
