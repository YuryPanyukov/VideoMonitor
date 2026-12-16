package Code_SyS.videomonitor.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import Code_SyS.videomonitor.protocol.ConnectionInfo
import Code_SyS.videomonitor.protocol.QrCodec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.dataStore by preferencesDataStore(name = "radio_nanny_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val ROLE = stringPreferencesKey("role")
        val THRESHOLD = intPreferencesKey("volume_threshold_percent")
        val ALERT_SOUND = booleanPreferencesKey("alert_sound")
        val ALERT_VIBRATE = booleanPreferencesKey("alert_vibrate")
        val OBSERVER_TOKEN = stringPreferencesKey("observer_token")
        val OBSERVER_PORT = intPreferencesKey("observer_port")
        val SAVED_CONNECTION = stringPreferencesKey("saved_connection")
    }

    /** "" — роль ещё не выбрана, "observer" / "client". */
    val role: Flow<String> = context.dataStore.data.map { it[Keys.ROLE] ?: "" }

    /** Порог громкости в процентах (1..100), по умолчанию 15. */
    val thresholdPercent: Flow<Int> = context.dataStore.data.map {
        (it[Keys.THRESHOLD] ?: DEFAULT_THRESHOLD).coerceIn(1, 100)
    }

    val alertSound: Flow<Boolean> = context.dataStore.data.map { it[Keys.ALERT_SOUND] ?: true }

    val alertVibrate: Flow<Boolean> = context.dataStore.data.map { it[Keys.ALERT_VIBRATE] ?: true }

    /** Последнее отсканированное подключение к камере. */
    val savedConnection: Flow<ConnectionInfo?> = context.dataStore.data.map { prefs ->
        prefs[Keys.SAVED_CONNECTION]?.let { QrCodec.parse(it) }
    }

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

    /** Токен наблюдателя. Создаётся один раз и хранится до явного сброса. */
    suspend fun getOrCreateObserverToken(): String {
        val prefs = context.dataStore.edit { p ->
            if (p[Keys.OBSERVER_TOKEN].isNullOrBlank()) {
                p[Keys.OBSERVER_TOKEN] = UUID.randomUUID().toString()
            }
        }
        return prefs[Keys.OBSERVER_TOKEN] ?: UUID.randomUUID().toString()
    }

    /** Явный сброс токена наблюдателя (только по кнопке на камере). */
    suspend fun resetObserverToken(): String {
        val created = UUID.randomUUID().toString()
        context.dataStore.edit { it[Keys.OBSERVER_TOKEN] = created }
        return created
    }

    suspend fun getObserverPort(): Int = context.dataStore.data.first()[Keys.OBSERVER_PORT] ?: 0

    suspend fun setObserverPort(port: Int) {
        context.dataStore.edit { it[Keys.OBSERVER_PORT] = port }
    }

    suspend fun saveConnection(info: ConnectionInfo) {
        context.dataStore.edit { it[Keys.SAVED_CONNECTION] = QrCodec.encode(info) }
    }

    companion object {
        const val DEFAULT_THRESHOLD = 15
    }
}
