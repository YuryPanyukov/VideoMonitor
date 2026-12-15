package Code_SyS.videomonitor.observer

import android.os.BatteryManager

object BatteryInfo {
    fun percent(level: Int, scale: Int): Int? {
        if (scale <= 0 || level < 0) return null
        return ((level * 100.0) / scale).toInt().coerceIn(0, 100)
    }

    fun isCharging(status: Int): Boolean =
        status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
}
