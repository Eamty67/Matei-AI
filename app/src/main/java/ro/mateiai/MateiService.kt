package ro.mateiai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder

class MateiService : Service() {
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel("matei_alive", "Matei AI", NotificationManager.IMPORTANCE_LOW))
        }
        val notification: Notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, "matei_alive")
                .setContentTitle("Matei AI este activ")
                .setContentText("Serviciul de fundal este pornit.")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setOngoing(true).build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setContentTitle("Matei AI este activ")
                .setContentText("Serviciul de fundal este pornit.")
                .setSmallIcon(android.R.drawable.ic_dialog_info).setOngoing(true).build()
        }
        startForeground(17, notification)
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null
}
