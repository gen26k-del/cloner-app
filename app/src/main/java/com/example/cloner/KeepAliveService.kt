package com.example.cloner

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import top.niunaijun.blackbox.core.HostForegroundNotification

// Keeps the virtual environment (and with it the clones' own
// notifications) alive as a foreground service.
// v1.0.176: posts the ONE shared host foreground notification
// (HostForegroundNotification) - same channel, same id, same content
// as DaemonService and the guest stub services - so the shade shows a
// single quiet "CloneMe is running" entry instead of three.
class KeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            startForeground(
                HostForegroundNotification.NOTIFICATION_ID,
                HostForegroundNotification.build(this, true)
            )
        } catch (e: Exception) {
            Log.e("KeepAlive", "startForeground failed", e)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }
}
