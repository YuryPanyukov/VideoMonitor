package Code_SyS.videomonitor

import android.app.Application
import Code_SyS.videomonitor.data.SettingsRepository

class RadioNannyApp : Application() {
    lateinit var settings: SettingsRepository
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsRepository(applicationContext)
    }
}
