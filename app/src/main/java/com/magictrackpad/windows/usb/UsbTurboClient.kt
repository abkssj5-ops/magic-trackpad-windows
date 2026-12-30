package com.magictrackpad.windows.usb

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.magictrackpad.windows.touch.PointerEventKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class DiscoveredUsbHost(
    val hostName: String,
    val ipAddress: String,
    val port: Int,
    val lastSeenMs: Long
)

data class UsbTurboState(
    val isConnected: Boolean = false,
    val isConnecting: Boolean = false,
    val connectedHostName: String? = null,
    val connectedAddress: String? = null,
    val liveReportHz: Int = 0,
    val discoveredHosts: List<DiscoveredUsbHost> = emptyList(),
    val statusMessage: String = "Plug in USB cable + enable USB Tethering, then run MagicTrackpadReceiver.exe on Windows"
)

data class UsbContactMm(
    val contactId: Int,
    val confidence: Boolean,
    val tipSwitch: Boolean,
    val xMm: Float,
    val yMm: Float
)

data class UsbTouchFrame(
    val kind: PointerEventKind?, // null = click-only
    val leftButtonDown: Boolean,
    val rightButtonDown: Boolean,
    val timestampMs: Long,
    val contacts: List<UsbContactMm>
)

/**
 * Binary 48-byte MTP1 frame serializer matching Windows Receiver's MtpProtocol.cs byte-for-byte.
 * Delivers all 5 fingers at 0.01 mm precision (2,540 DPI) atomically in a single TCP_NODELAY packet.
 */
object UsbMtpProtocol {
    const val FRAME_SIZE = 48
    const val TCP_PORT = 39482
    const val DISCOVERY_UDP_PORT = 39483

    const val KEY_ACTION_UNICODE: Byte = 0
    const val KEY_ACTION_VIRTUAL_KEY: Byte = 1

    const val MOD_CTRL: Int = 0x01
    const val MOD_SHIFT: Int = 0x02
    const val MOD_ALT: Int = 0x04
    const val MOD_WIN: Int = 0x08

    fun encodeKeyFrame(
        action: Byte,
        modifierMask: Int,
        code: Int,
        timestampMs: Long,
        sequence: Int,
        out: ByteArray = ByteArray(FRAME_SIZE)
    ): ByteArray {
        require(out.size == FRAME_SIZE)
        out.fill(0)
        out[0] = 0x4D
        out[1] = 0x54
        out[2] = 0x50
        out[3] = 0x31
        out[4] = 8 // KeyEvent
        out[5] = action
        out[6] = (modifierMask and 0xFF).toByte()
        for (i in 0 until 8) {
            out[8 + i] = ((timestampMs ushr (8 * i)) and 0xFFL).toByte()
        }
        out[16] = (code and 0xFF).toByte()
        out[17] = ((code ushr 8) and 0xFF).toByte()
        out[46] = (sequence and 0xFF).toByte()
        out[47] = ((sequence ushr 8) and 0xFF).toByte()
        return out
    }

    fun encodeFrame(
        frame: UsbTouchFrame,
        sequence: Int,
        out: ByteArray = ByteArray(FRAME_SIZE)
    ): ByteArray {
        require(out.size == FRAME_SIZE)
        out.fill(0)

        // Magic "MTP1"
        out[0] = 0x4D
        out[1] = 0x54
        out[2] = 0x50
        out[3] = 0x31

        out[4] = when (frame.kind) {
            PointerEventKind.DOWN -> 0
            PointerEventKind.POINTER_DOWN -> 1
            PointerEventKind.MOVE -> 2
            PointerEventKind.POINTER_UP -> 3
            PointerEventKind.UP -> 4
            PointerEventKind.CANCEL -> 5
            null -> 6 // ClickOnly
        }.toByte()

        val count = frame.contacts.size.coerceAtMost(5)
        out[5] = count.toByte()

        var btnFlags = 0
        if (frame.leftButtonDown) btnFlags = btnFlags or 0x01
        if (frame.rightButtonDown) btnFlags = btnFlags or 0x02
        out[6] = btnFlags.toByte()
        out[7] = 0

        // timestampMs (int64 LE)
        val ts = frame.timestampMs
        for (i in 0 until 8) {
            out[8 + i] = ((ts ushr (8 * i)) and 0xFFL).toByte()
        }

        // 5 contact slots x 6 bytes
        for (i in 0 until count) {
            val c = frame.contacts[i]
            val offset = 16 + i * 6
            out[offset] = (c.contactId and 0x0F).toByte()
            var cFlags = 0
            if (c.confidence) cFlags = cFlags or 0x01
            if (c.tipSwitch) cFlags = cFlags or 0x02
            out[offset + 1] = cFlags.toByte()

            val xHundredthMm = (c.xMm * 100f).toInt().coerceIn(0, 65535)
            val yHundredthMm = (c.yMm * 100f).toInt().coerceIn(0, 65535)
            out[offset + 2] = (xHundredthMm and 0xFF).toByte()
            out[offset + 3] = ((xHundredthMm ushr 8) and 0xFF).toByte()
            out[offset + 4] = (yHundredthMm and 0xFF).toByte()
            out[offset + 5] = ((yHundredthMm ushr 8) and 0xFF).toByte()
        }

        out[46] = (sequence and 0xFF).toByte()
        out[47] = ((sequence ushr 8) and 0xFF).toByte()
        return out
    }
}

/**
 * Ultra-low-latency (~1 ms) wired USB 120Hz–240Hz TCP_NODELAY client + UDP auto-discovery listener.
 * Works over Android USB Tethering (RNDIS), ADB reverse (127.0.0.1:39482), or local 5GHz Wi-Fi.
 */
class UsbTurboClient {

    companion object {
        private const val TAG = "UsbTurboClient"
    }

    private val txThread = HandlerThread(
        "MagicTrackpad-USB-TX",
        Process.THREAD_PRIORITY_URGENT_DISPLAY
    ).apply { start() }
    private val txHandler = Handler(txThread.looper)

    private val txBuffer = ByteArray(UsbMtpProtocol.FRAME_SIZE)
    private val seqCounter = AtomicInteger(0)
    private val running = AtomicBoolean(false)

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var outputStream: OutputStream? = null

    @Volatile
    private var discoverySocket: DatagramSocket? = null

    private val framesInWindow = AtomicInteger(0)
    private var windowStartMs = SystemClock.elapsedRealtime()

    private val _state = MutableStateFlow(UsbTurboState())
    val state: StateFlow<UsbTurboState> = _state.asStateFlow()

    fun startDiscovery(autoConnectSavedAddress: String? = null) {
        if (!running.compareAndSet(false, true)) return

        // Background UDP beacon listener (receives "MTP_HOST|<name>|39482" from Windows Receiver)
        Thread({
            try {
                val udp = DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(UsbMtpProtocol.DISCOVERY_UDP_PORT))
                    soTimeout = 1500
                }
                discoverySocket = udp
                val recvBuf = ByteArray(256)
                val packet = DatagramPacket(recvBuf, recvBuf.size)
                var autoConnected = false

                // Quick probe for adb reverse (127.0.0.1:39482)
                if (!autoConnectSavedAddress.isNullOrBlank()) {
                    connect(autoConnectSavedAddress, "Saved Windows PC")
                    autoConnected = true
                }

                while (running.get()) {
                    try {
                        udp.receive(packet)
                        val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                        if (msg.startsWith("MTP_HOST|")) {
                            val parts = msg.split('|')
                            val hostName = parts.getOrNull(1)?.ifBlank { "Windows PC" } ?: "Windows PC"
                            val port = parts.getOrNull(2)?.toIntOrNull() ?: UsbMtpProtocol.TCP_PORT
                            val ip = packet.address.hostAddress ?: continue
                            val now = SystemClock.elapsedRealtime()

                            val entry = DiscoveredUsbHost(hostName, ip, port, now)
                            _state.update { s ->
                                val filtered = s.discoveredHosts
                                    .filterNot { it.ipAddress == ip || (now - it.lastSeenMs) > 10_000L }
                                s.copy(discoveredHosts = (listOf(entry) + filtered).sortedBy { it.hostName })
                            }

                            if (!autoConnected && !_state.value.isConnected && !_state.value.isConnecting) {
                                autoConnected = true
                                connect(ip, hostName, port)
                            }
                        }
                    } catch (_: Exception) {
                        // Timeout — prune stale hosts
                        val now = SystemClock.elapsedRealtime()
                        _state.update { s ->
                            s.copy(discoveredHosts = s.discoveredHosts.filter { (now - it.lastSeenMs) <= 10_000L })
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Discovery listener stopped: ${e.message}")
            }
        }, "MagicTrackpad-USB-Discovery").start()
    }

    fun connect(ipAddress: String, hostName: String = ipAddress, port: Int = UsbMtpProtocol.TCP_PORT) {
        val cleanIp = ipAddress.trim()
        if (cleanIp.isEmpty()) return

        txHandler.post {
            closeSocketInternal()
            _state.update {
                it.copy(
                    isConnecting = true,
                    isConnected = false,
                    statusMessage = "Connecting to $hostName ($cleanIp:$port)…"
                )
            }
            try {
                val sock = Socket()
                sock.tcpNoDelay = true
                sock.sendBufferSize = 4096
                sock.connect(InetSocketAddress(cleanIp, port), 2500)
                socket = sock
                outputStream = sock.getOutputStream()
                _state.update {
                    it.copy(
                        isConnected = true,
                        isConnecting = false,
                        connectedHostName = hostName,
                        connectedAddress = cleanIp,
                        statusMessage = "USB 120Hz Turbo connected to $hostName"
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Connect failed to $cleanIp:$port: ${e.message}")
                closeSocketInternal()
                _state.update {
                    it.copy(
                        isConnected = false,
                        isConnecting = false,
                        connectedHostName = null,
                        connectedAddress = null,
                        liveReportHz = 0,
                        statusMessage = "Could not reach $cleanIp:$port — verify MagicTrackpadReceiver.exe is open"
                    )
                }
            }
        }
    }

    fun disconnect() {
        txHandler.post {
            closeSocketInternal()
            _state.update {
                it.copy(
                    isConnected = false,
                    isConnecting = false,
                    connectedHostName = null,
                    connectedAddress = null,
                    liveReportHz = 0,
                    statusMessage = "USB Turbo disconnected"
                )
            }
        }
    }

    fun isConnected(): Boolean = outputStream != null && socket?.isConnected == true

    fun sendKeyEvent(action: Byte, modifierMask: Int, code: Int) {
        if (outputStream == null) return
        val nowMs = SystemClock.uptimeMillis()
        txHandler.post {
            val out = outputStream ?: return@post
            try {
                val seq = seqCounter.incrementAndGet() and 0xFFFF
                val bytes = UsbMtpProtocol.encodeKeyFrame(action, modifierMask, code, nowMs, seq, txBuffer)
                out.write(bytes)
                out.flush()
            } catch (e: Exception) {
                Log.w(TAG, "USB key stream error: ${e.message}")
            }
        }
    }

    fun sendTouchFrame(frame: UsbTouchFrame) {
        if (outputStream == null) return
        txHandler.post {
            val out = outputStream ?: return@post
            try {
                val seq = seqCounter.incrementAndGet() and 0xFFFF
                val bytes = UsbMtpProtocol.encodeFrame(frame, seq, txBuffer)
                out.write(bytes)
                out.flush()
                recordSentFrame()
            } catch (e: Exception) {
                Log.w(TAG, "USB stream error: ${e.message}")
                closeSocketInternal()
                _state.update {
                    it.copy(
                        isConnected = false,
                        liveReportHz = 0,
                        statusMessage = "USB link lost — tap PC to reconnect"
                    )
                }
            }
        }
    }

    fun stop() {
        running.set(false)
        runCatching { discoverySocket?.close() }
        txHandler.post { closeSocketInternal() }
        txThread.quitSafely()
    }

    private fun closeSocketInternal() {
        runCatching { outputStream?.close() }
        runCatching { socket?.close() }
        outputStream = null
        socket = null
    }

    private fun recordSentFrame() {
        val count = framesInWindow.incrementAndGet()
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - windowStartMs
        if (elapsed >= 500L) {
            val hz = ((count * 1000L) / elapsed).toInt()
            framesInWindow.set(0)
            windowStartMs = now
            _state.update { it.copy(liveReportHz = hz) }
        }
    }
}
