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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Usb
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.magictrackpad.windows.hid.TransportMode
import com.magictrackpad.windows.touch.ActiveGestureHint
import com.magictrackpad.windows.touch.HapticEngine
import com.magictrackpad.windows.touch.HapticEvent
import com.magictrackpad.windows.touch.MagicTrackpadSurfaceView
import com.magictrackpad.windows.touch.VisualTouchPoint
import com.magictrackpad.windows.usb.UsbMtpProtocol
import com.magictrackpad.windows.usb.UsbTurboClient
import com.magictrackpad.windows.usb.UsbTurboState

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TrackpadScreen(
    hidController: TrackpadHidController,
    hidState: HidControllerState,
    usbTurboClient: UsbTurboClient,
    usbState: UsbTurboState,
    settings: TrackpadSettings,
    hapticEngine: HapticEngine,
    permissionsGranted: Boolean,
    onRequestPermissions: () -> Unit,
    onOpenConnectSheet: () -> Unit,
    onOpenSettingsSheet: () -> Unit
) {
    var visualTouches by remember { mutableStateOf<List<VisualTouchPoint>>(emptyList()) }
    var gestureHint by remember { mutableStateOf(ActiveGestureHint.IDLE) }
    var leftClickPressed by remember { mutableStateOf(false) }
    var rightClickPressed by remember { mutableStateOf(false) }
    var keyboardVisible by remember { mutableStateOf(false) }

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
            // Unbuffered high-frequency digitizer surface (handles glass + bottom Clickpad bar in ONE unified touch stream!)
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    MagicTrackpadSurfaceView(
                        context = ctx,
                        hidController = hidController,
                        usbTurboClient = usbTurboClient,
                        hapticEngine = hapticEngine,
                        onVisualTouchesChanged = { points -> visualTouches = points },
                        onGestureHintChanged = { hint -> gestureHint = hint },
                        onClickBarStateChanged = { left, right ->
                            leftClickPressed = left
                            rightClickPressed = right
                        },
                        onToggleKeyboard = {
                            keyboardVisible = !keyboardVisible
                        }
                    ).also {
                        it.applySettings(settings)
                    }
                },
                update = { view ->
                    view.applySettings(settings)
                }
            )

            // Active Glass Chamfer Border + Finger Contact Ripples
            Canvas(modifier = Modifier.fillMaxSize()) {
                if (settings.showActiveBorder && settings.edgeGuardPercent > 0.005f) {
                    val mx = size.width * settings.edgeGuardPercent
                    val my = size.height * settings.edgeGuardPercent
                    val activeBorderColor = if (gestureHint == ActiveGestureHint.EDGE_GUARD) {
                        Color(0x88F59E0B)
                    } else if (isDarkSurface) {
                        Color(0x18FFFFFF)
                    } else {
                        Color(0x26181C24)
                    }
                    drawRoundRect(
                        color = activeBorderColor,
                        topLeft = Offset(mx, my),
                        size = Size(size.width - 2f * mx, size.height - 2f * my),
                        cornerRadius = CornerRadius(20.dp.toPx(), 20.dp.toPx()),
                        style = Stroke(width = 1.dp.toPx())
                    )
                }

                if (settings.showTouchRipples && visualTouches.isNotEmpty()) {
                    for (pt in visualTouches) {
                        val center = Offset(pt.xFraction * size.width, pt.yFraction * size.height)
                        val baseColor = when {
                            pt.isPalmRejected -> Color(0xFFF59E0B)
                            pt.isClicking -> Color(0xFF60A5FA)
                            isDarkSurface -> Color(0xFFE2E8F0)
                            else -> Color(0xFF3B82F6)
                        }
                        val outerRadius = if (pt.isClicking) 68.dp.toPx() else 50.dp.toPx()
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
                            radius = if (pt.isClicking) 10.dp.toPx() else 6.5.dp.toPx(),
                            center = center
                        )
                    }
                }
            }

            // Center watermark when disconnected
            val isAnyConnected = if (settings.transportMode == TransportMode.USB_TURBO) {
                usbState.isConnected
            } else {
                hidState.stage == HidConnectionStage.CONNECTED
            }
            if (!isAnyConnected) {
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
                        text = if (settings.transportMode == TransportMode.USB_TURBO) {
                            "Magic Trackpad · USB 120Hz Turbo"
                        } else if (!permissionsGranted) {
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
                        text = if (settings.transportMode == TransportMode.USB_TURBO) {
                            usbState.statusMessage
                        } else if (!permissionsGranted) {
                            "Tap the Bluetooth pill above to grant permissions"
                        } else {
                            hidState.lastStatusMessage
                        },
                        color = subtleLabelColor.copy(alpha = 0.75f),
                        fontSize = 12.sp
                    )
                }
            }

            // Floating Top Control & Live Gesture Pill
            StatusControlPill(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp),
                transportMode = settings.transportMode,
                hidState = hidState,
                usbState = usbState,
                gestureHint = gestureHint,
                permissionsGranted = permissionsGranted,
                onBluetoothClick = {
                    if (settings.transportMode == TransportMode.BLUETOOTH_PTP && !permissionsGranted) {
                        onRequestPermissions()
                    } else {
                        onOpenConnectSheet()
                    }
                },
                keyboardVisible = keyboardVisible,
                onKeyboardToggle = { keyboardVisible = !keyboardVisible },
                onSettingsClick = onOpenSettingsSheet
            )

            // Passive visual Split Clickpad Bar (hidden while Flat Keyboard is open)
            if (!keyboardVisible) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp)
                        .width(290.dp)
                        .height(34.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (isDarkSurface) Color(0x16FFFFFF) else Color(0x20181C24))
                        .border(1.dp, glassBorderColor, RoundedCornerShape(18.dp)),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1.35f)
                            .fillMaxHeight()
                            .background(if (leftClickPressed) Color(0x444C9AFF) else Color.Transparent),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (leftClickPressed) "CLICK HELD" else "LEFT CLICK",
                            fontSize = 10.sp,
                            letterSpacing = 1.2.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (leftClickPressed) Color(0xFF93C5FD) else subtleLabelColor
                        )
                    }

                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(18.dp)
                            .background(glassBorderColor)
                    )

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(if (rightClickPressed) Color(0x444C9AFF) else Color.Transparent),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (rightClickPressed) "RIGHT HELD" else "RIGHT CLICK",
                            fontSize = 10.sp,
                            letterSpacing = 1.1.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (rightClickPressed) Color(0xFF93C5FD) else subtleLabelColor
                        )
                    }
                }
            }

            // Ultra-Flat 2-Layer Minimal Keyboard Prototype (summoned/dismissed by 3-finger tap!)
            FlatKeyboardOverlay(
                visible = keyboardVisible,
                theme = settings.surfaceTheme,
                isUsbConnected = usbState.isConnected,
                onDismiss = { keyboardVisible = false },
                onKeyChar = { ch, modMask ->
                    usbTurboClient.sendKeyEvent(UsbMtpProtocol.KEY_ACTION_UNICODE, modMask, ch.code)
                },
                onVirtualKey = { vk, modMask ->
                    usbTurboClient.sendKeyEvent(UsbMtpProtocol.KEY_ACTION_VIRTUAL_KEY, modMask, vk)
                },
                onKeyHaptic = {
                    hapticEngine.play(HapticEvent.TAP_1_FINGER, settings.hapticIntensity)
                },
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }
}

@Composable
private fun StatusControlPill(
    modifier: Modifier = Modifier,
    transportMode: TransportMode,
    hidState: HidControllerState,
    usbState: UsbTurboState,
    gestureHint: ActiveGestureHint,
    permissionsGranted: Boolean,
    onBluetoothClick: () -> Unit,
    keyboardVisible: Boolean,
    onKeyboardToggle: () -> Unit,
    onSettingsClick: () -> Unit
) {
    val isUsb = transportMode == TransportMode.USB_TURBO

    val dotColor = if (isUsb) {
        when {
            usbState.isConnected -> Color(0xFF38BDF8)
            usbState.isConnecting -> Color(0xFFFBBF24)
            else -> Color(0xFF6B7280)
        }
    } else {
        when {
            !permissionsGranted -> Color(0xFFF59E0B)
            hidState.stage == HidConnectionStage.CONNECTED &&
                hidState.inputMode == HidInputMode.PRECISION_TOUCHPAD -> Color(0xFF34D399)
            hidState.stage == HidConnectionStage.CONNECTED -> Color(0xFF60A5FA)
            hidState.stage == HidConnectionStage.CONNECTING -> Color(0xFFFBBF24)
            else -> Color(0xFF6B7280)
        }
    }

    val hostLabel = if (isUsb) {
        when {
            usbState.isConnected -> usbState.connectedHostName ?: "Windows USB"
            usbState.isConnecting -> "Connecting USB…"
            else -> "Connect USB"
        }
    } else {
        when {
            !permissionsGranted -> "Enable Bluetooth"
            hidState.stage == HidConnectionStage.CONNECTED -> hidState.connectedHostName ?: "Windows PC"
            hidState.stage == HidConnectionStage.CONNECTING -> "Connecting…"
            hidState.stage == HidConnectionStage.BLUETOOTH_DISABLED -> "Bluetooth Off"
            else -> "Connect PC"
        }
    }

    val modeBadge = if (isUsb) {
        if (usbState.isConnected) "USB 120Hz" else "USB"
    } else {
        when {
            hidState.stage != HidConnectionStage.CONNECTED -> null
            hidState.inputMode == HidInputMode.PRECISION_TOUCHPAD -> "PTP"
            else -> "MOUSE"
        }
    }

    val liveHz = if (isUsb) usbState.liveReportHz else hidState.liveReportHz
    val isConnected = if (isUsb) usbState.isConnected else hidState.stage == HidConnectionStage.CONNECTED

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
                    imageVector = when {
                        isUsb -> Icons.Rounded.Usb
                        hidState.stage == HidConnectionStage.CONNECTED -> Icons.Rounded.BluetoothConnected
                        else -> Icons.Rounded.Bluetooth
                    },
                    contentDescription = "Connection",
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
                    val badgeBg = when {
                        isUsb -> Color(0x3338BDF8)
                        modeBadge == "PTP" -> Color(0x3334D399)
                        else -> Color(0x3360A5FA)
                    }
                    val badgeFg = when {
                        isUsb -> Color(0xFF7DD3FC)
                        modeBadge == "PTP" -> Color(0xFF6EE7B7)
                        else -> Color(0xFF93C5FD)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(badgeBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = modeBadge,
                            color = badgeFg,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp
                        )
                    }
                }
                if (gestureHint.badge.isNotEmpty()) {
                    val isGuard = gestureHint == ActiveGestureHint.EDGE_GUARD
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (isGuard) Color(0x33F59E0B) else Color(0x28FFFFFF))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = gestureHint.badge,
                            color = if (isGuard) Color(0xFFFBBF24) else Color(0xFFE5E7EB),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.5.sp
                        )
                    }
                }
                if (isConnected && liveHz > 0) {
                    Text(
                        text = "$liveHz Hz",
                        color = Color(0xFF9CA3AF),
                        fontSize = 11.sp
                    )
                }
            }

            IconButton(
                onClick = onKeyboardToggle,
                modifier = Modifier.size(30.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Keyboard,
                    contentDescription = "Toggle Flat Keyboard (or 3-finger tap)",
                    tint = if (keyboardVisible) Color(0xFF60A5FA) else Color(0xFFD1D5DB),
                    modifier = Modifier.size(17.dp)
                )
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
