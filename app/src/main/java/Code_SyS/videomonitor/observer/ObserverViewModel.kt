package Code_SyS.videomonitor.observer

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import Code_SyS.videomonitor.RadioNannyApp
import Code_SyS.videomonitor.data.SettingsRepository
import Code_SyS.videomonitor.data.VideoQuality
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class ObserverViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = (app as RadioNannyApp).settings

    val sessionState: StateFlow<SessionState> = ObserverSessionManager.state

    /** Адрес клиента, ожидающего подтверждения подключения. */
    val pendingClient: StateFlow<String?> = ObserverSessionManager.pendingClient

    val thresholdPercent: StateFlow<Int> = settings.thresholdPercent.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = SettingsRepository.DEFAULT_THRESHOLD
    )

    val alertsEnabled: StateFlow<Boolean> = settings.alertsEnabled.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = true
    )

    val videoQuality: StateFlow<VideoQuality> = settings.videoQuality.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = SettingsRepository.DEFAULT_VIDEO_QUALITY
    )

    fun setThreshold(percent: Int) {
        viewModelScope.launch { settings.setThresholdPercent(percent) }
    }

    fun setAlertsEnabled(enabled: Boolean) {
        viewModelScope.launch { settings.setAlertsEnabled(enabled) }
    }

    fun selectCamera(id: String) {
        CameraControls.resetForCameraChange()
        viewModelScope.launch { settings.setObserverCameraId(id) }
    }

    fun setVideoQuality(quality: VideoQuality) {
        viewModelScope.launch { settings.setVideoQuality(quality) }
    }

    fun approvePendingClient() {
        ObserverSessionManager.approvePendingClient()
    }

    fun rejectPendingClient() {
        ObserverSessionManager.rejectPendingClient()
    }

    fun startService(context: Context) {
        val intent = Intent(context, ObserverForegroundService::class.java).apply {
            action = ObserverForegroundService.ACTION_START
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun stopService(context: Context) {
        val intent = Intent(context, ObserverForegroundService::class.java).apply {
            action = ObserverForegroundService.ACTION_STOP
        }
        context.startService(intent)
    }

    /** Явный сброс токена. Старый QR-код после этого перестанет работать. */
    fun resetToken(context: Context) {
        viewModelScope.launch {
            settings.resetObserverToken()
            val active = sessionState.value is SessionState.Waiting ||
                sessionState.value is SessionState.ClientConnected
            if (active) {
                stopService(context)
                withTimeoutOrNull(3000) {
                    sessionState.first { it is SessionState.Idle }
                }
                delay(300)
                startService(context)
            }
        }
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

}
