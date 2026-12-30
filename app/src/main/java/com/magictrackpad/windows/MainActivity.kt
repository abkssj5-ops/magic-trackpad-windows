package com.magictrackpad.windows

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magictrackpad.windows.bluetooth.HidControllerState
import com.magictrackpad.windows.bluetooth.TrackpadHidController
import com.magictrackpad.windows.bluetooth.TrackpadHidService
import com.magictrackpad.windows.hid.HidInputMode
import com.magictrackpad.windows.hid.TrackpadSettings
import com.magictrackpad.windows.hid.TransportMode
import com.magictrackpad.windows.touch.HapticEngine
import com.magictrackpad.windows.ui.ConnectSheet
import com.magictrackpad.windows.ui.MagicTrackpadTheme
import com.magictrackpad.windows.ui.SettingsSheet
import com.magictrackpad.windows.ui.SettingsStore
import com.magictrackpad.windows.ui.TrackpadScreen
import com.magictrackpad.windows.usb.UsbTurboClient
import com.magictrackpad.windows.usb.UsbTurboState

class MainActivity : ComponentActivity() {

    private val boundController = mutableStateOf<TrackpadHidController?>(null)
    private val permissionsGrantedState = mutableStateOf(false)
    private var isServiceBound = false
    private lateinit var usbTurboClient: UsbTurboClient

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? TrackpadHidService.LocalBinder ?: return
            val controller = binder.getController()
            boundController.value = controller
            isServiceBound = true
            if (hasRequiredBluetoothPermissions()) {
                controller.start()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            boundController.value = null
            isServiceBound = false
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val granted = hasRequiredBluetoothPermissions()
        permissionsGrantedState.value = granted
        if (granted) {
            startAndBindHidService()
            boundController.value?.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        configureImmersiveTrackpadWindow()

        val hapticEngine = HapticEngine(applicationContext)
        val settingsStore = SettingsStore(applicationContext)
        val initialSettings = settingsStore.loadSettings()
        usbTurboClient = UsbTurboClient().also { client ->
            if (initialSettings.transportMode == TransportMode.USB_TURBO) {
                client.startDiscovery(initialSettings.usbHostAddress)
            } else {
                client.startDiscovery(null)
            }
        }
        permissionsGrantedState.value = hasRequiredBluetoothPermissions()

        if (permissionsGrantedState.value) {
            startAndBindHidService()
        } else {
            requestBluetoothPermissions()
        }

        setContent {
            MagicTrackpadTheme {
                val controller = boundController.value
                val permissionsGranted by permissionsGrantedState
                var settings by remember { mutableStateOf(initialSettings) }
                var showConnectSheet by remember { mutableStateOf(false) }
                var showSettingsSheet by remember { mutableStateOf(false) }
                val usbState by usbTurboClient.state.collectAsStateWithLifecycle(
                    initialValue = UsbTurboState()
                )

                if (controller != null) {
                    val hidState by controller.state.collectAsStateWithLifecycle(
                        initialValue = HidControllerState()
                    )

                    LaunchedEffect(permissionsGranted) {
                        if (permissionsGranted) {
                            controller.start()
                        }
                    }

                    TrackpadScreen(
                        hidController = controller,
                        hidState = hidState,
                        usbTurboClient = usbTurboClient,
                        usbState = usbState,
                        settings = settings,
                        hapticEngine = hapticEngine,
                        permissionsGranted = permissionsGranted,
                        onRequestPermissions = { requestBluetoothPermissions() },
                        onOpenConnectSheet = {
                            controller.refreshPairedHosts()
                            showConnectSheet = true
                        },
                        onOpenSettingsSheet = { showSettingsSheet = true }
                    )

                    if (showConnectSheet) {
                        ConnectSheet(
                            transportMode = settings.transportMode,
                            savedUsbAddress = settings.usbHostAddress,
                            hidState = hidState,
                            usbState = usbState,
                            onSelectTransport = { mode ->
                                val updated = settings.copy(transportMode = mode)
                                settings = updated
                                settingsStore.saveSettings(updated)
                            },
                            onDismiss = { showConnectSheet = false },
                            onRefreshHosts = { controller.refreshPairedHosts() },
                            onMakeDiscoverable = { requestBluetoothDiscoverable() },
                            onConnectBtHost = { host -> controller.connectToDevice(host.device) },
                            onDisconnectBt = { controller.disconnect() },
                            onForcePtpMode = {
                                controller.forceInputMode(HidInputMode.PRECISION_TOUCHPAD)
                            },
                            onConnectUsbHost = { ip, name ->
                                val updated = settings.copy(
                                    transportMode = TransportMode.USB_TURBO,
                                    usbHostAddress = ip
                                )
                                settings = updated
                                settingsStore.saveSettings(updated)
                                usbTurboClient.connect(ip, name)
                            },
                            onDisconnectUsb = { usbTurboClient.disconnect() }
                        )
                    }

                    if (showSettingsSheet) {
                        SettingsSheet(
                            settings = settings,
                            hapticEngine = hapticEngine,
                            onSettingsChanged = { updated ->
                                settings = updated
                                settingsStore.saveSettings(updated)
                            },
                            onDismiss = { showSettingsSheet = false }
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF090A0D))
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = "Magic Trackpad for Windows",
                                color = Color.White,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = if (permissionsGranted) {
                                    "Starting Bluetooth HID Precision Touchpad service…"
                                } else {
                                    "Bluetooth permission is required to advertise this device as a Windows Precision Touchpad."
                                },
                                color = Color(0xFF9CA3AF),
                                fontSize = 13.sp
                            )
                            if (!permissionsGranted) {
                                Spacer(modifier = Modifier.height(16.dp))
                                Button(onClick = { requestBluetoothPermissions() }) {
                                    Text("Grant Bluetooth Permission")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        if (::usbTurboClient.isInitialized) {
            usbTurboClient.stop()
        }
        if (isServiceBound) {
            runCatching { unbindService(serviceConnection) }
            isServiceBound = false
        }
        super.onDestroy()
    }

    private fun configureImmersiveTrackpadWindow() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val insetsController = WindowInsetsControllerCompat(window, window.decorView)
        insetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun startAndBindHidService() {
        val intent = Intent(this, TrackpadHidService::class.java)
        ContextCompat.startForegroundService(this, intent)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun requiredPermissions(): Array<String> {
        val list = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            list.add(Manifest.permission.BLUETOOTH_CONNECT)
            list.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            list.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return list.toTypedArray()
    }

    private fun hasRequiredBluetoothPermissions(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val connectOk = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
        val advertiseOk = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_ADVERTISE
        ) == PackageManager.PERMISSION_GRANTED
        return connectOk && advertiseOk
    }

    private fun requestBluetoothPermissions() {
        val perms = requiredPermissions()
        if (perms.isNotEmpty()) {
            permissionLauncher.launch(perms)
        }
    }

    private fun requestBluetoothDiscoverable() {
        val discoverableIntent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
            putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 180)
        }
        runCatching { startActivity(discoverableIntent) }
    }
}
