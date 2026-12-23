package Code_SyS.videomonitor

import android.app.Application
import Code_SyS.videomonitor.data.SettingsRepository

class RadioNannyApp : Application() {
    val settings: SettingsRepository by lazy { SettingsRepository(applicationContext) }
}
