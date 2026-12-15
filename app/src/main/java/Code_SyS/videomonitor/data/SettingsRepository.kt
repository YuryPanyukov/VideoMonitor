package Code_SyS.videomonitor.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "radio_nanny_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val ROLE = stringPreferencesKey("role")
        val THRESHOLD = intPreferencesKey("volume_threshold_percent")
        val ALERT_SOUND = booleanPreferencesKey("alert_sound")
        val ALERT_VIBRATE = booleanPreferencesKey("alert_vibrate")
    }

    /** "" — роль ещё не выбрана, "observer" / "client". */
    val role: Flow<String> = context.dataStore.data.map { it[Keys.ROLE] ?: "" }

    /** Порог громкости в процентах (1..100), по умолчанию 15. */
    val thresholdPercent: Flow<Int> = context.dataStore.data.map {
        (it[Keys.THRESHOLD] ?: DEFAULT_THRESHOLD).coerceIn(1, 100)
    }

    val alertSound: Flow<Boolean> = context.dataStore.data.map { it[Keys.ALERT_SOUND] ?: true }

    val alertVibrate: Flow<Boolean> = context.dataStore.data.map { it[Keys.ALERT_VIBRATE] ?: true }

    suspend fun setRole(role: String) {
        context.dataStore.edit { it[Keys.ROLE] = role }
    }

    suspend fun setThresholdPercent(percent: Int) {
        context.dataStore.edit { it[Keys.THRESHOLD] = percent.coerceIn(1, 100) }
    }

    suspend fun setAlertSound(enabled: Boolean) {
        context.dataStore.edit { it[Keys.ALERT_SOUND] = enabled }
    }

    suspend fun setAlertVibrate(enabled: Boolean) {
        context.dataStore.edit { it[Keys.ALERT_VIBRATE] = enabled }
    }

    companion object {
        const val DEFAULT_THRESHOLD = 15
    }
}
