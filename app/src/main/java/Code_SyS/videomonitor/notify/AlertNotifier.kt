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
        createChannel()
    }

    private fun createChannel() {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Тревоги",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Уведомления о громком звуке и движении на телефоне-наблюдателе"
        }
        nm.createNotificationChannel(channel)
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
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_radio)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(pending)
        if (!sound) builder.setSilent(true)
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
        const val ALERT_NOTIFICATION_ID = 2001
    }
}
