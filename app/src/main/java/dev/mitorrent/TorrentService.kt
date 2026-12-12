package dev.mitorrent

import android.app.*
import android.content.Intent
import android.os.IBinder

/** Mantiene el proceso vivo para seguir descargando con la app en segundo plano. */
class TorrentService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("dl", "Descargas", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "dl")
            .setContentTitle("Mitorrent").setContentText("Descargas activas")
            .setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).build()
        startForeground(1, n)
        return START_STICKY
    }
}
