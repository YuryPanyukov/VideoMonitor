package Code_SyS.videomonitor.client

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import Code_SyS.videomonitor.MainActivity
import Code_SyS.videomonitor.R

/**
 * Foreground-сервис клиента: держит процесс живым, пока идёт просмотр и прослушивание,
 * чтобы соединение и тревоги работали при выключенном экране и в фоне.
 */
class ClientForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return try {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
            START_NOT_STICKY
        } catch (t: Throwable) {
            // Нет разрешения на микрофон или система запретила запуск — просто закрываемся.
            Log.e(TAG, "startForeground failed", t)
            stopSelf()
            START_NOT_STICKY
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Радио няня — клиент",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setShowBadge(false)
            description = "Постоянное уведомление о работе клиента в фоне"
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_radio)
            .setContentTitle("Радио няня — клиент")
            .setContentText("Смотрим и слушаем наблюдателя")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pending)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        const val TAG = "RadioNanny/ClientService"
        const val NOTIFICATION_ID = 1002
        const val CHANNEL_ID = "client_session"

        /** Запускает сервис. Вызывать только когда приложение на переднем плане. */
        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, ClientForegroundService::class.java)
                )
            }.onFailure { Log.e(TAG, "Service start failed", it) }
        }

        /** Останавливает сервис и убирает уведомление. */
        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, ClientForegroundService::class.java))
            }.onFailure { Log.e(TAG, "Service stop failed", it) }
        }
    }
}
