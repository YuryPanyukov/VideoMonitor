package Code_SyS.videomonitor.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import Code_SyS.videomonitor.MainActivity
import Code_SyS.videomonitor.R

class AlertNotifier(private val context: Context) {

    init {
        createChannels()
    }

    private fun createChannels() {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val soundChannel = NotificationChannel(
            CHANNEL_ID,
            "Тревоги (со звуком)",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Уведомления о громком звуке и движении на телефоне-наблюдателе"
            // Вибрация управляется приложением вручную (настройка «Вибрация»).
            enableVibration(false)
        }
        nm.createNotificationChannel(soundChannel)

        val silentChannel = NotificationChannel(
            SILENT_CHANNEL_ID,
            "Тревоги (без звука)",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Тихие уведомления о громком звуке и движении (без звука)"
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(silentChannel)
    }

    fun notifyVolumeAlert(levelPercent: Int, sound: Boolean, vibrate: Boolean) {
        notifyAlert(
            title = "Радио няня: громкий звук",
            text = "Уровень звука у наблюдателя: $levelPercent%",
            sound = sound,
            vibrate = vibrate
        )
    }

    fun notifyMotionAlert(sound: Boolean, vibrate: Boolean) {
        notifyAlert(
            title = "Радио няня: движение",
            text = "В кадре камеры обнаружено движение",
            sound = sound,
            vibrate = vibrate
        )
    }

    private fun notifyAlert(title: String, text: String, sound: Boolean, vibrate: Boolean) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val channelId = if (sound) CHANNEL_ID else SILENT_CHANNEL_ID
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat_radio)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(if (sound) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(if (sound) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(pending)
        nm.notify(ALERT_NOTIFICATION_ID, builder.build())
        if (vibrate) vibrate()
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        vibrator?.vibrate(VibrationEffect.createOneShot(600, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    fun cancel() {
        context.getSystemService(NotificationManager::class.java)?.cancel(ALERT_NOTIFICATION_ID)
    }

    companion object {
        const val CHANNEL_ID = "volume_alerts"
        const val SILENT_CHANNEL_ID = "volume_alerts_silent"
        const val ALERT_NOTIFICATION_ID = 2001
    }
}
