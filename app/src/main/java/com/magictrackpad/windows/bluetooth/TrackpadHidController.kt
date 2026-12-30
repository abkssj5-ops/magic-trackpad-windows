package com.magictrackpad.windows.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.magictrackpad.windows.hid.HidInputMode
import com.magictrackpad.windows.hid.PtpFrame
import com.magictrackpad.windows.hid.PtpHidDescriptor
import com.magictrackpad.windows.hid.PtpReportEncoder
import com.magictrackpad.windows.hid.SelectiveReportingState
import com.magictrackpad.windows.ui.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

data class PairedHost(
    val name: String,
    val address: String,
    val device: BluetoothDevice
)

enum class HidConnectionStage {
    IDLE,
    BLUETOOTH_DISABLED,
    REGISTERING_PROFILE,
    READY_DISCONNECTED,
    CONNECTING,
    CONNECTED
}

data class HidControllerState(
    val stage: HidConnectionStage = HidConnectionStage.IDLE,
    val connectedHostName: String? = null,
    val connectedHostAddress: String? = null,
    val inputMode: HidInputMode = HidInputMode.MOUSE,
    val selectiveReporting: SelectiveReportingState = SelectiveReportingState(),
    val pairedHosts: List<PairedHost> = emptyList(),
    val liveReportHz: Int = 0,
    val totalPacketsSent: Long = 0L,
    val lastStatusMessage: String = "Pair your Windows PC in Bluetooth settings, then tap Connect"
)

/**
 * Controls Android's BluetoothHidDevice profile to expose this device as a native
 * Windows Precision Touchpad over Bluetooth Classic HID.
 *
 * v1.1.0 Zero-Jitter TX Scheduler:
 *  - Critical transitions (DOWN/UP/CANCEL/CLICK) are dispatched immediately in order and clear
 *    any stale pending MOVE frame.
 *  - MOVE frames coalesce into a single-slot AtomicReference mailbox so Bluetooth ACL stalls
 *    NEVER build a backlog or cause jerky burst-flushes on Windows.
 */
@SuppressLint("MissingPermission")
class TrackpadHidController(private val context: Context) {

    companion object {
        private const val TAG = "TrackpadHidController"
        private const val SDP_NAME = "Magic Trackpad"
        private const val SDP_DESCRIPTION = "Windows Precision Touchpad"
        private const val SDP_PROVIDER = "MagicTrackpad"
    }

    private val settingsStore = SettingsStore(context)
    private val bluetoothManager: BluetoothManager? =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter

    private val callbackExecutor = Executors.newSingleThreadExecutor()

    private val txThread = HandlerThread(
        "MagicTrackpad-HID-TX",
        Process.THREAD_PRIORITY_URGENT_DISPLAY
    ).apply { start() }
    private val txHandler = Handler(txThread.looper)

    // Single-slot latest-frame coalescing mailbox for smooth zero-backlog MOVE frames
    private val pendingMoveFrame = AtomicReference<PtpFrame?>(null)
    private val moveTxScheduled = AtomicBoolean(false)

    private val moveFlushRunnable: Runnable = object : Runnable {
        override fun run() {
            moveTxScheduled.set(false)
            val frame = pendingMoveFrame.getAndSet(null) ?: return
            transmitTouchpadFrameNow(frame)
            // If another move arrived while transmitting, schedule one clean follow-up
            if (pendingMoveFrame.get() != null && moveTxScheduled.compareAndSet(false, true)) {
                txHandler.post(this)
            }
        }
    }

    @Volatile
    private var hidDevice: BluetoothHidDevice? = null

    @Volatile
    private var connectedHost: BluetoothDevice? = null

    @Volatile
    private var isAppRegistered: Boolean = false

    @Volatile
    private var currentInputMode: HidInputMode = HidInputMode.MOUSE

    @Volatile
    private var currentSelectiveReporting: SelectiveReportingState = SelectiveReportingState()

    @Volatile
    private var autoReconnectAttempted: Boolean = false

    private val mouseTxBuffer = ByteArray(PtpHidDescriptor.MOUSE_INPUT_REPORT_BYTES)

    // Report-rate telemetry
    private val packetsInWindow = AtomicInteger(0)
    private var windowStartMs = SystemClock.elapsedRealtime()
    private var totalPackets = 0L

    private val _state = MutableStateFlow(HidControllerState())
    val state: StateFlow<HidControllerState> = _state.asStateFlow()

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            val hid = proxy as BluetoothHidDevice
            hidDevice = hid
            registerHidApp(hid)
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            hidDevice = null
            connectedHost = null
            isAppRegistered = false
            pendingMoveFrame.set(null)
            _state.update {
                it.copy(
                    stage = HidConnectionStage.IDLE,
                    connectedHostName = null,
                    connectedHostAddress = null,
                    inputMode = HidInputMode.MOUSE,
                    liveReportHz = 0,
                    lastStatusMessage = "Bluetooth HID service disconnected"
                )
            }
        }
    }

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            Log.i(TAG, "onAppStatusChanged: registered=$registered plugged=${pluggedDevice?.address}")
            isAppRegistered = registered
            if (registered) {
                refreshPairedHosts()
                _state.update {
                    it.copy(
                        stage = if (connectedHost != null) HidConnectionStage.CONNECTED else HidConnectionStage.READY_DISCONNECTED,
                        lastStatusMessage = "Precision Touchpad HID profile active"
                    )
                }
                if (pluggedDevice != null) {
                    connectToDevice(pluggedDevice)
                } else {
                    tryAutoReconnectLastHost()
                }
            } else {
                connectedHost = null
                pendingMoveFrame.set(null)
                _state.update {
                    it.copy(
                        stage = HidConnectionStage.IDLE,
                        connectedHostName = null,
                        connectedHostAddress = null,
                        inputMode = HidInputMode.MOUSE,
                        lastStatusMessage = "HID profile unregistered"
                    )
                }
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            Log.i(TAG, "onConnectionStateChanged: device=${device?.address} state=$state")
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connectedHost = device
                    pendingMoveFrame.set(null)
                    if (device?.address != null) {
                        settingsStore.saveLastHostAddress(device.address)
                    }
                    currentInputMode = HidInputMode.MOUSE
                    currentSelectiveReporting = SelectiveReportingState()
                    _state.update {
                        it.copy(
                            stage = HidConnectionStage.CONNECTED,
                            connectedHostName = safeDeviceName(device),
                            connectedHostAddress = device?.address,
                            inputMode = HidInputMode.MOUSE,
                            selectiveReporting = currentSelectiveReporting,
                            lastStatusMessage = "Connected to ${safeDeviceName(device)} — awaiting Windows PTP handshake"
                        )
                    }
                }

                BluetoothProfile.STATE_CONNECTING -> {
                    _state.update {
                        it.copy(
                            stage = HidConnectionStage.CONNECTING,
                            lastStatusMessage = "Connecting to ${safeDeviceName(device)}…"
                        )
                    }
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (connectedHost?.address == device?.address) {
                        connectedHost = null
                    }
                    pendingMoveFrame.set(null)
                    currentInputMode = HidInputMode.MOUSE
                    _state.update {
                        it.copy(
                            stage = if (isAppRegistered) HidConnectionStage.READY_DISCONNECTED else HidConnectionStage.IDLE,
                            connectedHostName = null,
                            connectedHostAddress = null,
                            inputMode = HidInputMode.MOUSE,
                            liveReportHz = 0,
                            lastStatusMessage = "Disconnected from ${safeDeviceName(device)}"
                        )
                    }
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice?, type: Byte, id: Byte, bufferSize: Int) {
            val hid = hidDevice ?: return
            val target = device ?: connectedHost ?: return
            Log.d(TAG, "onGetReport: type=$type id=$id bufferSize=$bufferSize")

            if (type == BluetoothHidDevice.REPORT_TYPE_FEATURE) {
                val payload: ByteArray? = when (id) {
                    PtpHidDescriptor.REPORT_ID_CAPABILITIES ->
                        PtpReportEncoder.encodeCapabilitiesFeatureReport()

                    PtpHidDescriptor.REPORT_ID_PTPHQA ->
                        PtpReportEncoder.encodePtphqaFeatureReport()

                    PtpHidDescriptor.REPORT_ID_INPUT_MODE ->
                        PtpReportEncoder.encodeInputModeFeatureReport(currentInputMode)

                    PtpHidDescriptor.REPORT_ID_SELECTIVE_REPORTING ->
                        PtpReportEncoder.encodeSelectiveReportingFeatureReport(currentSelectiveReporting)

                    else -> null
                }

                if (payload != null) {
                    val replyData = if (bufferSize in 1 until payload.size) {
                        payload.copyOf(bufferSize)
                    } else {
                        payload
                    }
                    val ok = hid.replyReport(target, type, id, replyData)
                    Log.i(TAG, "Replied Feature Report id=$id (${replyData.size} bytes) ok=$ok")
                    return
                }
            } else if (type == BluetoothHidDevice.REPORT_TYPE_INPUT) {
                when (id) {
                    PtpHidDescriptor.REPORT_ID_TOUCHPAD -> {
                        hid.replyReport(
                            target,
                            type,
                            id,
                            ByteArray(PtpHidDescriptor.TOUCHPAD_INPUT_REPORT_BYTES)
                        )
                        return
                    }

                    PtpHidDescriptor.REPORT_ID_MOUSE -> {
                        hid.replyReport(
                            target,
                            type,
                            id,
                            ByteArray(PtpHidDescriptor.MOUSE_INPUT_REPORT_BYTES)
                        )
                        return
                    }
                }
            }

            hid.reportError(target, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID)
        }

        override fun onSetReport(device: BluetoothDevice?, type: Byte, id: Byte, data: ByteArray?) {
            val hid = hidDevice ?: return
            val target = device ?: connectedHost ?: return
            Log.i(TAG, "onSetReport: type=$type id=$id data=${data?.joinToString { "%02X".format(it) }}")

            if (type == BluetoothHidDevice.REPORT_TYPE_FEATURE && data != null && data.isNotEmpty()) {
                when (id) {
                    PtpHidDescriptor.REPORT_ID_INPUT_MODE -> {
                        val mode = HidInputMode.fromByte(data[0])
                        currentInputMode = mode
                        hid.reportError(target, BluetoothHidDevice.ERROR_RSP_SUCCESS)
                        _state.update {
                            it.copy(
                                inputMode = mode,
                                lastStatusMessage = if (mode == HidInputMode.PRECISION_TOUCHPAD) {
                                    "Windows Precision Touchpad active"
                                } else {
                                    "Host switched to basic Mouse mode"
                                }
                            )
                        }
                        return
                    }

                    PtpHidDescriptor.REPORT_ID_SELECTIVE_REPORTING -> {
                        val selective = SelectiveReportingState.fromByte(data[0])
                        currentSelectiveReporting = selective
                        hid.reportError(target, BluetoothHidDevice.ERROR_RSP_SUCCESS)
                        _state.update { it.copy(selectiveReporting = selective) }
                        return
                    }
                }
            }

            hid.reportError(target, BluetoothHidDevice.ERROR_RSP_INVALID_PARAM)
        }

        override fun onSetProtocol(device: BluetoothDevice?, protocol: Byte) {
            if (protocol == BluetoothHidDevice.PROTOCOL_BOOT_MODE) {
                currentInputMode = HidInputMode.MOUSE
                _state.update { it.copy(inputMode = HidInputMode.MOUSE) }
            }
        }

        override fun onVirtualCableUnplug(device: BluetoothDevice?) {
            connectedHost = null
            pendingMoveFrame.set(null)
            currentInputMode = HidInputMode.MOUSE
            _state.update {
                it.copy(
                    stage = if (isAppRegistered) HidConnectionStage.READY_DISCONNECTED else HidConnectionStage.IDLE,
                    connectedHostName = null,
                    connectedHostAddress = null,
                    inputMode = HidInputMode.MOUSE,
                    lastStatusMessage = "Host unplugged virtual HID cable"
                )
            }
        }
    }

    fun start() {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            _state.update {
                it.copy(
                    stage = HidConnectionStage.BLUETOOTH_DISABLED,
                    lastStatusMessage = "Enable Bluetooth on your Android phone to connect"
                )
            }
            return
        }

        refreshPairedHosts()

        if (hidDevice != null && isAppRegistered) {
            return
        }

        _state.update {
            it.copy(
                stage = HidConnectionStage.REGISTERING_PROFILE,
                lastStatusMessage = "Registering Windows Precision Touchpad HID profile…"
            )
        }

        adapter.getProfileProxy(context, profileListener, BluetoothProfile.HID_DEVICE)
    }

    fun stop() {
        val hid = hidDevice
        val host = connectedHost
        pendingMoveFrame.set(null)
        if (hid != null) {
            if (host != null) {
                runCatching { hid.disconnect(host) }
            }
            if (isAppRegistered) {
                runCatching { hid.unregisterApp() }
            }
            runCatching { bluetoothAdapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid) }
        }
        hidDevice = null
        connectedHost = null
        isAppRegistered = false
        txThread.quitSafely()
        callbackExecutor.shutdownNow()
    }

    fun refreshPairedHosts() {
        val bonded = runCatching { bluetoothAdapter?.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        val hosts = bonded
            .map { device ->
                PairedHost(
                    name = safeDeviceName(device),
                    address = device.address,
                    device = device
                )
            }
            .sortedBy { it.name.lowercase() }
        _state.update { it.copy(pairedHosts = hosts) }
    }

    fun connectToDevice(device: BluetoothDevice) {
        val hid = hidDevice
        if (hid == null || !isAppRegistered) {
            _state.update { it.copy(lastStatusMessage = "HID profile is still initializing…") }
            return
        }
        _state.update {
            it.copy(
                stage = HidConnectionStage.CONNECTING,
                lastStatusMessage = "Connecting to ${safeDeviceName(device)}…"
            )
        }
        val initiated = hid.connect(device)
        if (!initiated) {
            _state.update {
                it.copy(
                    stage = HidConnectionStage.READY_DISCONNECTED,
                    lastStatusMessage = "Could not connect to ${safeDeviceName(device)} — ensure PC Bluetooth is on"
                )
            }
        }
    }

    fun disconnect() {
        val hid = hidDevice ?: return
        val host = connectedHost ?: return
        pendingMoveFrame.set(null)
        hid.disconnect(host)
    }

    fun forceInputMode(mode: HidInputMode) {
        currentInputMode = mode
        _state.update {
            it.copy(
                inputMode = mode,
                lastStatusMessage = "Manual override: ${mode.name}"
            )
        }
    }

    fun isPrecisionTouchpadMode(): Boolean = currentInputMode == HidInputMode.PRECISION_TOUCHPAD

    fun isConnected(): Boolean = connectedHost != null && hidDevice != null

    /**
     * Dispatches a Windows Precision Touchpad frame.
     *
     * @param isCritical True for DOWN/UP/CANCEL/CLICK transitions (sent immediately, never dropped).
     *                   False for MOVE updates (coalesced to single latest frame to eliminate BT stutter).
     */
    fun sendTouchpadFrame(frame: PtpFrame, isCritical: Boolean = false) {
        if (hidDevice == null || connectedHost == null) return

        if (isCritical) {
            // Drop any stale intermediate move so critical lift/down/click arrives cleanly in order
            pendingMoveFrame.set(null)
            txHandler.post {
                transmitTouchpadFrameNow(frame)
            }
        } else {
            // Single-slot latest-frame coalescing: always deliver the freshest coordinates
            pendingMoveFrame.set(frame)
            if (moveTxScheduled.compareAndSet(false, true)) {
                txHandler.post(moveFlushRunnable)
            }
        }
    }

    fun sendFallbackMouseReport(
        leftButton: Boolean,
        rightButton: Boolean,
        middleButton: Boolean = false,
        deltaX: Int = 0,
        deltaY: Int = 0,
        wheel: Int = 0
    ) {
        val hid = hidDevice ?: return
        val host = connectedHost ?: return
        txHandler.post {
            val payload = PtpReportEncoder.encodeMouseInputReport(
                leftButton = leftButton,
                rightButton = rightButton,
                middleButton = middleButton,
                deltaX = deltaX,
                deltaY = deltaY,
                wheel = wheel,
                outBuffer = mouseTxBuffer
            )
            if (hid.sendReport(host, PtpHidDescriptor.REPORT_ID_MOUSE.toInt(), payload)) {
                recordSentPacket()
            }
        }
    }

    private fun transmitTouchpadFrameNow(frame: PtpFrame) {
        val hid = hidDevice ?: return
        val host = connectedHost ?: return
        val packets = PtpReportEncoder.encodeTouchpadHybridReports(
            frame = frame,
            selectiveReporting = currentSelectiveReporting
        )
        var sentAny = false
        for (payload in packets) {
            if (hid.sendReport(host, PtpHidDescriptor.REPORT_ID_TOUCHPAD.toInt(), payload)) {
                sentAny = true
            }
        }
        if (sentAny) {
            recordSentPacket()
        }
    }

    private fun tryAutoReconnectLastHost() {
        if (autoReconnectAttempted || connectedHost != null) return
        val settings = settingsStore.loadSettings()
        if (!settings.autoReconnect) return
        val lastAddr = settingsStore.loadLastHostAddress() ?: return
        val match = _state.value.pairedHosts.firstOrNull { it.address == lastAddr } ?: return
        autoReconnectAttempted = true
        connectToDevice(match.device)
    }

    private fun registerHidApp(hid: BluetoothHidDevice) {
        val sdp = BluetoothHidDeviceAppSdpSettings(
            SDP_NAME,
            SDP_DESCRIPTION,
            SDP_PROVIDER,
            BluetoothHidDevice.SUBCLASS1_MOUSE,
            PtpHidDescriptor.DESCRIPTOR
        )

        // Default L2CAP QoS (null, null) for maximum Windows HidBth + Samsung Galaxy stability
        val ok = hid.registerApp(sdp, null, null, callbackExecutor, hidCallback)
        Log.i(TAG, "registerApp(descriptor=${PtpHidDescriptor.DESCRIPTOR.size} bytes) -> $ok")
        if (!ok) {
            _state.update {
                it.copy(
                    stage = HidConnectionStage.IDLE,
                    lastStatusMessage = "Failed to register Bluetooth HID app on this device"
                )
            }
        }
    }

    private fun recordSentPacket() {
        totalPackets++
        val count = packetsInWindow.incrementAndGet()
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - windowStartMs
        if (elapsed >= 500L) {
            val hz = ((count * 1000L) / elapsed).toInt()
            packetsInWindow.set(0)
            windowStartMs = now
            _state.update {
                it.copy(liveReportHz = hz, totalPacketsSent = totalPackets)
            }
        }
    }

    private fun safeDeviceName(device: BluetoothDevice?): String {
        if (device == null) return "Windows PC"
        return runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: device.address
            ?: "Windows PC"
    }
}
