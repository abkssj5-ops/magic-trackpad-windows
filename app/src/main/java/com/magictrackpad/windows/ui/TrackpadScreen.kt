package com.magictrackpad.windows.ui

import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.magictrackpad.windows.bluetooth.HidConnectionStage
import com.magictrackpad.windows.bluetooth.HidControllerState
import com.magictrackpad.windows.bluetooth.TrackpadHidController
import com.magictrackpad.windows.hid.HidInputMode
import com.magictrackpad.windows.hid.SurfaceTheme
import com.magictrackpad.windows.hid.TrackpadSettings
import com.magictrackpad.windows.touch.HapticEngine
import com.magictrackpad.windows.touch.MagicTrackpadSurfaceView
import com.magictrackpad.windows.touch.VisualTouchPoint

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TrackpadScreen(
    hidController: TrackpadHidController,
    hidState: HidControllerState,
    settings: TrackpadSettings,
    hapticEngine: HapticEngine,
    permissionsGranted: Boolean,
    onRequestPermissions: () -> Unit,
    onOpenConnectSheet: () -> Unit,
    onOpenSettingsSheet: () -> Unit
) {
    var visualTouches by remember { mutableStateOf<List<VisualTouchPoint>>(emptyList()) }
    var surfaceViewRef by remember { mutableStateOf<MagicTrackpadSurfaceView?>(null) }
    var clickBarPressed by remember { mutableStateOf(false) }

    val isDarkSurface = settings.surfaceTheme == SurfaceTheme.SPACE_BLACK
    val outerBezelColor = if (isDarkSurface) Color(0xFF060709) else Color(0xFFBFC4CF)
    val glassGradient = if (isDarkSurface) {
        Brush.radialGradient(
            colors = listOf(Color(0xFF171A23), Color(0xFF0D0F15), Color(0xFF08090D))
        )
    } else {
        Brush.radialGradient(
            colors = listOf(Color(0xFFECEFF4), Color(0xFFE0E4EC), Color(0xFFD2D7E2))
        )
    }
    val glassBorderColor = if (isDarkSurface) Color(0x28FFFFFF) else Color(0x66FFFFFF)
    val subtleLabelColor = if (isDarkSurface) Color(0x44FFFFFF) else Color(0x55181C24)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(outerBezelColor)
            .padding(8.dp)
    ) {
        // Anodized Magic Trackpad Glass Deck
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(28.dp))
                .background(glassGradient)
                .border(1.5.dp, glassBorderColor, RoundedCornerShape(28.dp))
        ) {
            // Unbuffered 120Hz+ raw Android digitizer surface
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    MagicTrackpadSurfaceView(
                        context = ctx,
                        hidController = hidController,
                        hapticEngine = hapticEngine,
                        onVisualTouchesChanged = { points -> visualTouches = points }
                    ).also {
                        it.applySettings(settings)
                        surfaceViewRef = it
                    }
                },
                update = { view ->
                    view.applySettings(settings)
                }
            )

            // Subtle Apple-style glass contact glow overlay
            if (settings.showTouchRipples && visualTouches.isNotEmpty()) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    for (pt in visualTouches) {
                        val center = Offset(pt.xFraction * size.width, pt.yFraction * size.height)
                        val baseColor = when {
                            pt.isPalmRejected -> Color(0xFFF59E0B)
                            pt.isClicking -> Color(0xFF60A5FA)
                            isDarkSurface -> Color(0xFFE2E8F0)
                            else -> Color(0xFF3B82F6)
                        }
                        val outerRadius = if (pt.isClicking) 68.dp.toPx() else 52.dp.toPx()
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(baseColor.copy(alpha = 0.28f), Color.Transparent),
                                center = center,
                                radius = outerRadius
                            ),
                            radius = outerRadius,
                            center = center
                        )
                        drawCircle(
                            color = baseColor.copy(alpha = 0.55f),
                            radius = if (pt.isClicking) 10.dp.toPx() else 7.dp.toPx(),
                            center = center
                        )
                    }
                }
            }

            // Center watermark when disconnected
            if (hidState.stage != HidConnectionStage.CONNECTED) {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Rounded.TouchApp,
                        contentDescription = null,
                        tint = subtleLabelColor,
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = if (!permissionsGranted) {
                            "Grant Bluetooth access to activate Magic Trackpad"
                        } else {
                            "Magic Trackpad · Windows Precision Touchpad"
                        },
                        color = subtleLabelColor,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (!permissionsGranted) {
                            "Tap the Bluetooth pill above to grant permissions"
                        } else {
                            hidState.lastStatusMessage
                        },
                        color = subtleLabelColor.copy(alpha = 0.75f),
                        fontSize = 12.sp
                    )
                }
            }

            // Floating Top Control Pill (minimal footprint so entire glass surface stays usable)
            StatusControlPill(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp),
                hidState = hidState,
                permissionsGranted = permissionsGranted,
                onBluetoothClick = {
                    if (!permissionsGranted) onRequestPermissions() else onOpenConnectSheet()
                },
                onSettingsClick = onOpenSettingsSheet
            )

            // Subtle bottom physical Clickpad press bar for thumb click-and-drag
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp)
                    .width(210.dp)
                    .height(34.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        when {
                            clickBarPressed -> Color(0x444C9AFF)
                            isDarkSurface -> Color(0x18FFFFFF)
                            else -> Color(0x22181C24)
                        }
                    )
                    .border(
                        width = 1.dp,
                        color = if (clickBarPressed) Color(0x9960A5FA) else glassBorderColor,
                        shape = RoundedCornerShape(18.dp)
                    )
                    .pointerInteropFilter { motionEvent ->
                        when (motionEvent.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                clickBarPressed = true
                                surfaceViewRef?.setPhysicalClickButtonDown(true)
                                true
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                clickBarPressed = false
                                surfaceViewRef?.setPhysicalClickButtonDown(false)
                                true
                            }
                            else -> true
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (clickBarPressed) "CLICK HELD" else "CLICKPAD PRESS",
                    fontSize = 10.sp,
                    letterSpacing = 1.4.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (clickBarPressed) Color(0xFF93C5FD) else subtleLabelColor
                )
            }
        }
    }
}

@Composable
private fun StatusControlPill(
    modifier: Modifier = Modifier,
    hidState: HidControllerState,
    permissionsGranted: Boolean,
    onBluetoothClick: () -> Unit,
    onSettingsClick: () -> Unit
) {
    val dotColor = when {
        !permissionsGranted -> Color(0xFFF59E0B)
        hidState.stage == HidConnectionStage.CONNECTED &&
            hidState.inputMode == HidInputMode.PRECISION_TOUCHPAD -> Color(0xFF34D399)
        hidState.stage == HidConnectionStage.CONNECTED -> Color(0xFF60A5FA)
        hidState.stage == HidConnectionStage.CONNECTING -> Color(0xFFFBBF24)
        else -> Color(0xFF6B7280)
    }

    val hostLabel = when {
        !permissionsGranted -> "Enable Bluetooth"
        hidState.stage == HidConnectionStage.CONNECTED -> hidState.connectedHostName ?: "Windows PC"
        hidState.stage == HidConnectionStage.CONNECTING -> "Connecting…"
        hidState.stage == HidConnectionStage.BLUETOOTH_DISABLED -> "Bluetooth Off"
        else -> "Connect PC"
    }

    val modeBadge = when {
        hidState.stage != HidConnectionStage.CONNECTED -> null
        hidState.inputMode == HidInputMode.PRECISION_TOUCHPAD -> "PTP"
        else -> "MOUSE"
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = Color(0xCC11141C),
        shadowElevation = 6.dp
    ) {
        Row(
            modifier = Modifier
                .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(999.dp))
                .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(onClick = onBluetoothClick)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Icon(
                    imageVector = if (hidState.stage == HidConnectionStage.CONNECTED) {
                        Icons.Rounded.BluetoothConnected
                    } else {
                        Icons.Rounded.Bluetooth
                    },
                    contentDescription = "Bluetooth Host",
                    tint = Color(0xFFE5E7EB),
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = hostLabel,
                    color = Color(0xFFF9FAFB),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                if (modeBadge != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (modeBadge == "PTP") Color(0x3334D399) else Color(0x3360A5FA)
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = modeBadge,
                            color = if (modeBadge == "PTP") Color(0xFF6EE7B7) else Color(0xFF93C5FD),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp
                        )
                    }
                }
                if (hidState.stage == HidConnectionStage.CONNECTED && hidState.liveReportHz > 0) {
                    Text(
                        text = "${hidState.liveReportHz} Hz",
                        color = Color(0xFF9CA3AF),
                        fontSize = 11.sp
                    )
                }
            }

            IconButton(
                onClick = onSettingsClick,
                modifier = Modifier.size(30.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "Trackpad Settings",
                    tint = Color(0xFFD1D5DB),
                    modifier = Modifier.size(17.dp)
                )
            }
        }
    }
}
