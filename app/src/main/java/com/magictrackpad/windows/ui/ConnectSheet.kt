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
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectSheet(
    hidState: HidControllerState,
    onDismiss: () -> Unit,
    onRefreshHosts: () -> Unit,
    onMakeDiscoverable: () -> Unit,
    onConnectHost: (PairedHost) -> Unit,
    onDisconnect: () -> Unit,
    onForcePtpMode: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF13161E)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "Windows Bluetooth Connection",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = hidState.lastStatusMessage,
                        color = Color(0xFF9CA3AF),
                        fontSize = 12.sp
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onMakeDiscoverable) {
                        Icon(
                            imageVector = Icons.Rounded.BluetoothSearching,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("Make Discoverable", fontSize = 12.sp)
                    }
                    IconButton(onClick = onRefreshHosts) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh Paired Devices",
                            tint = Color(0xFFD1D5DB)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Quick setup guide banner
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF1B202C))
                    .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(14.dp))
                    .padding(12.dp)
            ) {
                Text(
                    text = "Driverless Setup: Tap \"Make Discoverable\", pair this Android phone in " +
                        "Windows Settings → Bluetooth & devices → Add device, then tap your PC below. " +
                        "Windows 10/11 automatically unlocks Settings → Bluetooth & devices → Touchpad.",
                    color = Color(0xFFD1D5DB),
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }

            if (hidState.stage == HidConnectionStage.CONNECTED) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (hidState.inputMode == HidInputMode.PRECISION_TOUCHPAD) {
                            "Mode: Windows Precision Touchpad (Native Multi-Touch)"
                        } else {
                            "Mode: Fallback Mouse (waiting for Windows PTP switch)"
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
                        Button(onClick = onDisconnect) {
                            Icon(
                                imageVector = Icons.Rounded.LinkOff,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("Disconnect", fontSize = 12.sp)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "PAIRED BLUETOOTH HOSTS",
                color = Color(0xFF9CA3AF),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )

            Spacer(modifier = Modifier.height(8.dp))

            if (hidState.pairedHosts.isEmpty()) {
                Text(
                    text = "No paired devices found yet. Pair your Windows PC via Android Bluetooth settings first.",
                    color = Color(0xFF9CA3AF),
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(hidState.pairedHosts, key = { it.address }) { host ->
                        val isThisConnected = hidState.stage == HidConnectionStage.CONNECTED &&
                            hidState.connectedHostAddress == host.address
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (isThisConnected) Color(0x2834D399) else Color(0xFF1A1F2B)
                                )
                                .border(
                                    1.dp,
                                    if (isThisConnected) Color(0x8834D399) else Color(0x18FFFFFF),
                                    RoundedCornerShape(14.dp)
                                )
                                .clickable {
                                    onConnectHost(host)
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
                                    Text(
                                        text = host.name,
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = host.address,
                                        color = Color(0xFF9CA3AF),
                                        fontSize = 11.sp
                                    )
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

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
