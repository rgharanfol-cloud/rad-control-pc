package com.radcontrol.watch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder

/** Keeps the PC link alive when the app is in the background (for auto-lock). */
class PresenceService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Hub.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("presence", "Rad Control link", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "presence")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Rad Control")
            .setContentText("Linked to PC")
            .build()
        startForeground(1, n)
        Hub.link.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        super.onDestroy()
        if (!Hub.foreground) Hub.link.stop()
    }
}
