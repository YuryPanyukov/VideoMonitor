package Code_SyS.videomonitor.observer

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

data class BatteryReading(val percent: Int, val charging: Boolean)

object BatteryReporter {
    fun read(context: Context): BatteryReading? {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val percent = BatteryInfo.percent(level, scale) ?: return null
        val charging = BatteryInfo.isCharging(
            intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        )
        return BatteryReading(percent, charging)
    }
}
