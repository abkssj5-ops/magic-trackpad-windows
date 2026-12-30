package com.magictrackpad.windows.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magictrackpad.windows.bluetooth.HidConnectionStage
import com.magictrackpad.windows.bluetooth.HidControllerState
import com.magictrackpad.windows.bluetooth.PairedHost
import com.magictrackpad.windows.hid.HidInputMode
import com.magictrackpad.windows.hid.TransportMode
import com.magictrackpad.windows.usb.UsbTurboState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectSheet(
    transportMode: TransportMode,
    savedUsbAddress: String,
    hidState: HidControllerState,
    usbState: UsbTurboState,
    onSelectTransport: (TransportMode) -> Unit,
    onDismiss: () -> Unit,
    onRefreshHosts: () -> Unit,
    onMakeDiscoverable: () -> Unit,
    onConnectBtHost: (PairedHost) -> Unit,
    onDisconnectBt: () -> Unit,
    onForcePtpMode: () -> Unit,
    onConnectUsbHost: (String, String) -> Unit,
    onDisconnectUsb: () -> Unit
) {
    var manualIp by remember(savedUsbAddress) { mutableStateOf(savedUsbAddress) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF13161E)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Transport Mode Switcher: Bluetooth Driverless vs USB 120Hz Turbo
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = transportMode == TransportMode.BLUETOOTH_PTP,
                    onClick = { onSelectTransport(TransportMode.BLUETOOTH_PTP) },
                    leadingIcon = {
                        Icon(Icons.Rounded.Bluetooth, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    label = { Text("Bluetooth PTP (Driverless)", fontSize = 12.sp) }
                )
                FilterChip(
                    selected = transportMode == TransportMode.USB_TURBO,
                    onClick = { onSelectTransport(TransportMode.USB_TURBO) },
                    leadingIcon = {
                        Icon(Icons.Rounded.Usb, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    label = { Text("USB 120Hz Turbo (1 ms)", fontSize = 12.sp) }
                )
            }

            if (transportMode == TransportMode.USB_TURBO) {
                // =========================================================================
                // USB 120Hz–240Hz TURBO MODE PANEL
                // =========================================================================
                Text(
                    text = usbState.statusMessage,
                    color = if (usbState.isConnected) Color(0xFF38BDF8) else Color(0xFF9CA3AF),
                    fontSize = 12.sp
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF1B202C))
                        .border(1.dp, Color(0x2838BDF8), RoundedCornerShape(14.dp))
                        .padding(12.dp)
                ) {
                    Text(
                        text = "Wired 1 ms / 120Hz+ Setup:\n" +
                            "1. Plug USB cable into Windows PC and turn on Android USB Tethering (Settings → Connections → Mobile Hotspot & Tethering → USB tethering).\n" +
                            "2. Open MagicTrackpadReceiver.exe on Windows — your PC appears automatically below!\n" +
                            "3. Also supports ADB Reverse (127.0.0.1) or 5GHz Wi-Fi.",
                        color = Color(0xFFD1D5DB),
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }

                if (usbState.isConnected) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Active: ${usbState.connectedHostName} (${usbState.connectedAddress}) · ${usbState.liveReportHz} Hz",
                            color = Color(0xFF38BDF8),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Button(onClick = onDisconnectUsb) {
                            Icon(Icons.Rounded.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("Disconnect", fontSize = 12.sp)
                        }
                    }
                }

                // Auto-discovered Windows Receivers
                Text(
                    text = "AUTO-DISCOVERED WINDOWS RECEIVERS",
                    color = Color(0xFF9CA3AF),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )

                if (usbState.discoveredHosts.isEmpty()) {
                    Text(
                        text = "Listening for MagicTrackpadReceiver.exe on USB / LAN…",
                        color = Color(0xFF9CA3AF),
                        fontSize = 12.sp
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(usbState.discoveredHosts, key = { it.ipAddress }) { host ->
                            val isActive = usbState.isConnected && usbState.connectedAddress == host.ipAddress
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isActive) Color(0x2838BDF8) else Color(0xFF1A1F2B))
                                    .border(
                                        1.dp,
                                        if (isActive) Color(0x8838BDF8) else Color(0x18FFFFFF),
                                        RoundedCornerShape(14.dp)
                                    )
                                    .clickable {
                                        onConnectUsbHost(host.ipAddress, host.hostName)
                                        onDismiss()
                                    }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(Icons.Rounded.Computer, contentDescription = null, tint = Color(0xFF38BDF8))
                                    Column {
                                        Text(host.hostName, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                        Text(host.ipAddress, color = Color(0xFF9CA3AF), fontSize = 11.sp)
                                    }
                                }
                                Text(
                                    text = if (isActive) "CONNECTED" else "CONNECT",
                                    color = Color(0xFF38BDF8),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                // Manual IP / ADB Localhost fallback
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = manualIp,
                        onValueChange = { manualIp = it },
                        label = { Text("PC IP or 127.0.0.1 (ADB)", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            if (manualIp.isNotBlank()) {
                                onConnectUsbHost(manualIp.trim(), "Windows PC")
                                onDismiss()
                            }
                        }
                    ) {
                        Text("Connect", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            manualIp = "127.0.0.1"
                            onConnectUsbHost("127.0.0.1", "USB ADB PC")
                            onDismiss()
                        }
                    ) {
                        Text("ADB", fontSize = 12.sp)
                    }
                }
            } else {
                // =========================================================================
                // BLUETOOTH CLASSIC HID PRECISION TOUCHPAD PANEL
                // =========================================================================
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Bluetooth Precision Touchpad",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = hidState.lastStatusMessage,
                            color = Color(0xFF9CA3AF),
                            fontSize = 12.sp
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = onMakeDiscoverable) {
                            Icon(Icons.Rounded.BluetoothSearching, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("Discoverable", fontSize = 12.sp)
                        }
                        IconButton(onClick = onRefreshHosts) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = Color(0xFFD1D5DB))
                        }
                    }
                }

                if (hidState.stage == HidConnectionStage.CONNECTED) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (hidState.inputMode == HidInputMode.PRECISION_TOUCHPAD) {
                                "Windows Precision Touchpad Active"
                            } else {
                                "Fallback Mouse Mode"
                            },
                            color = if (hidState.inputMode == HidInputMode.PRECISION_TOUCHPAD) {
                                Color(0xFF6EE7B7)
                            } else {
                                Color(0xFF93C5FD)
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (hidState.inputMode != HidInputMode.PRECISION_TOUCHPAD) {
                                OutlinedButton(onClick = onForcePtpMode) {
                                    Text("Force PTP", fontSize = 12.sp)
                                }
                            }
                            Button(onClick = onDisconnectBt) {
                                Icon(Icons.Rounded.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.size(6.dp))
                                Text("Disconnect", fontSize = 12.sp)
                            }
                        }
                    }
                }

                Text(
                    text = "PAIRED BLUETOOTH HOSTS",
                    color = Color(0xFF9CA3AF),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )

                if (hidState.pairedHosts.isEmpty()) {
                    Text(
                        text = "No paired devices found yet. Pair your Windows PC in Bluetooth settings first.",
                        color = Color(0xFF9CA3AF),
                        fontSize = 13.sp
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(hidState.pairedHosts, key = { it.address }) { host ->
                            val isThisConnected = hidState.stage == HidConnectionStage.CONNECTED &&
                                hidState.connectedHostAddress == host.address
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isThisConnected) Color(0x2834D399) else Color(0xFF1A1F2B))
                                    .border(
                                        1.dp,
                                        if (isThisConnected) Color(0x8834D399) else Color(0x18FFFFFF),
                                        RoundedCornerShape(14.dp)
                                    )
                                    .clickable {
                                        onConnectBtHost(host)
                                        onDismiss()
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFF242B3A)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Computer,
                                            contentDescription = null,
                                            tint = Color(0xFF93C5FD),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Column {
                                        Text(host.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                        Text(host.address, color = Color(0xFF9CA3AF), fontSize = 11.sp)
                                    }
                                }
                                Text(
                                    text = if (isThisConnected) "CONNECTED" else "CONNECT",
                                    color = if (isThisConnected) Color(0xFF6EE7B7) else Color(0xFF60A5FA),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}
