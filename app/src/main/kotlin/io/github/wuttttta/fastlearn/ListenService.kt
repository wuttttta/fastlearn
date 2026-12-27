package io.github.wuttttta.fastlearn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder

/** Runs for as long as a hands-free session does. Android requires it for the sound, and it shows that the session is on. */
class ListenService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            AppState.endSession?.invoke()
            stopSelf()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Listening", NotificationManager.IMPORTANCE_LOW),
        )
        val stop = PendingIntent.getService(this, 0, Intent(this, ListenService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle(listOfNotNull("Fastlearn is listening", subject).joinToString(" · "))
            .setContentText("Just ask about what's on your screen.")
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_mark), "Stop", stop).build())
            .setOngoing(true)
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        val then = whenUp
        whenUp = null
        if (then == null) stopSelf() else then() // null: the session ended before this came up
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "listening"
        private const val STOP = "stop"

        private var whenUp: (() -> Unit)? = null
        private var subject: String? = null

        /** Calls [then] once Android lets the app use the microphone in the background. */
        fun start(context: Context, about: String?, then: () -> Unit) {
            subject = about
            whenUp = then
            context.startForegroundService(Intent(context, ListenService::class.java))
        }

        fun stop(context: Context) {
            // Stopping it before it has called startForeground would crash the app; it stops itself then.
            if (whenUp != null) whenUp = null else context.stopService(Intent(context, ListenService::class.java))
        }
    }
}
