package Code_SyS.videomonitor

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import Code_SyS.videomonitor.data.SettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = (app as RadioNannyApp).settings

    val role: StateFlow<String> = settings.role.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = LOADING
    )

    /** null — ещё читаем настройки; false — обучение не пройдено. */
    val onboardingDone: StateFlow<Boolean?> = settings.onboardingDone.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    fun setRole(role: String) {
        viewModelScope.launch { settings.setRole(role) }
    }

    fun setOnboardingDone(done: Boolean) {
        viewModelScope.launch { settings.setOnboardingDone(done) }
    }

    companion object {
        const val LOADING = "__loading__"
    }
}
