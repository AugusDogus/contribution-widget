package dev.augie.contributions

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock

/**
 * Runs a tap's refresh as a short foreground service.
 *
 * Holding the widget's broadcast open for the animation (goAsync) made
 * Android queue every later tap behind it, so taps made mid-animation each
 * replayed a whole animation afterwards. Here the broadcast returns at once,
 * a tap during a refresh is dropped, and the process runs at foreground
 * priority so it isn't throttled or frozen mid-animation. The service's
 * notification is normally never seen: Android holds those back for about
 * 10 seconds, and the app doesn't ask for notification permission.
 */
class TapService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val log = AnimationLog(intent?.getLongExtra(EXTRA_TAPPED_AT, 0L)?.takeIf { it > 0 } ?: SystemClock.elapsedRealtime())
        log.mark("service started")
        startForeground()
        val tap = TapPoint(intent?.getFloatExtra(EXTRA_X, 0.5f) ?: 0.5f, intent?.getFloatExtra(EXTRA_Y, 0.5f) ?: 0.5f)
        // An ignored tap leaves the service alone: the refresh already playing stops it when it ends.
        TapRefresh.start(applicationContext, tap, log) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Android 14+ ends a short service after about three minutes; the refresh gives up well before that. */
    override fun onTimeout(startId: Int) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    private fun startForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.refresh_channel), NotificationManager.IMPORTANCE_MIN),
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.refresh_action))
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL = "refresh"
        private const val NOTIFICATION_ID = 1
        private const val EXTRA_X = "x"
        private const val EXTRA_Y = "y"
        private const val EXTRA_TAPPED_AT = "tappedAt"

        fun intent(context: Context, tap: TapPoint, tappedAt: Long): Intent =
            Intent(context, TapService::class.java)
                .putExtra(EXTRA_X, tap.x)
                .putExtra(EXTRA_Y, tap.y)
                .putExtra(EXTRA_TAPPED_AT, tappedAt)
    }
}
