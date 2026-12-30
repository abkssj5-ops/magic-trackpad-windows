package com.magictrackpad.windows.bluetooth

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.magictrackpad.windows.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground service hosting the BluetoothHidDevice connection so Windows stays paired
 * and connected smoothly without Android background throttling.
 */
class TrackpadHidService : Service() {

    companion object {
        private const val CHANNEL_ID = "magic_trackpad_hid_channel"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.magictrackpad.windows.action.STOP"
    }

    inner class LocalBinder : Binder() {
        fun getController(): TrackpadHidController = controller
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    lateinit var controller: TrackpadHidController
        private set

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        controller = TrackpadHidController(applicationContext)
        startForegroundCompat("Ready — open Magic Trackpad to connect to Windows")

        serviceScope.launch {
            controller.state.collectLatest { state ->
                val text = when (state.stage) {
                    HidConnectionStage.CONNECTED -> {
                        val mode = if (state.inputMode.rawValue == 0x03.toByte()) {
                            "Precision Touchpad"
                        } else {
                            "Mouse Fallback"
                        }
                        "Connected to ${state.connectedHostName ?: "Windows"} ($mode)"
                    }
                    HidConnectionStage.CONNECTING -> state.lastStatusMessage
                    HidConnectionStage.READY_DISCONNECTED -> "Ready — tap a paired Windows PC to connect"
                    HidConnectionStage.BLUETOOTH_DISABLED -> "Bluetooth is disabled"
                    else -> state.lastStatusMessage
                }
                updateNotification(text)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        controller.start()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        serviceScope.cancel()
        controller.stop()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Magic Trackpad Connection",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps the Bluetooth Precision Touchpad link alive"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, TrackpadHidService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Magic Trackpad for Windows")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .build()
    }

    private fun startForegroundCompat(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }
}
