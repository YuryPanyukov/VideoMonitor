package Code_SyS.videomonitor.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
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
        val VIDEO_QUALITY = stringPreferencesKey("video_quality")
        val AUDIO_ONLY = booleanPreferencesKey("audio_only")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val MOTION_DETECTION = booleanPreferencesKey("motion_detection")
        val EVENT_RECORDING = booleanPreferencesKey("event_recording")
        val ALERTS_ENABLED = booleanPreferencesKey("alerts_enabled")
        val OBSERVER_CAMERA_ID = stringPreferencesKey("observer_camera_id")
        val CLIENT_ID = stringPreferencesKey("client_id")
        val APPROVED_CLIENTS = stringSetPreferencesKey("approved_clients")
    }

    /** "" — роль ещё не выбрана, "observer" / "client". */
    val role: Flow<String> = context.dataStore.data.map { it[Keys.ROLE] ?: "" }

    /** Порог громкости в процентах (1..100), по умолчанию 15. */
    val thresholdPercent: Flow<Int> = context.dataStore.data.map {
        (it[Keys.THRESHOLD] ?: DEFAULT_THRESHOLD).coerceIn(1, 100)
    }

    val alertSound: Flow<Boolean> = context.dataStore.data.map { it[Keys.ALERT_SOUND] ?: true }

    val alertVibrate: Flow<Boolean> = context.dataStore.data.map { it[Keys.ALERT_VIBRATE] ?: true }

    /** Качество видео, которое наблюдатель передаёт клиенту. */
    val videoQuality: Flow<VideoQuality> = context.dataStore.data.map {
        VideoQuality.fromKey(it[Keys.VIDEO_QUALITY]) ?: DEFAULT_VIDEO_QUALITY
    }

    /** Режим «только звук» (ночной дозор): без видео, тревоги по громкости работают. */
    val audioOnly: Flow<Boolean> = context.dataStore.data.map {
        it[Keys.AUDIO_ONLY] ?: false
    }

    /** Показывать ли обучение при старте (пока пользователь его не прошёл). */
    val onboardingDone: Flow<Boolean> = context.dataStore.data.map {
        it[Keys.ONBOARDING_DONE] ?: false
    }

    /** Детекция движения на наблюдателе. */
    val motionDetection: Flow<Boolean> = context.dataStore.data.map {
        it[Keys.MOTION_DETECTION] ?: true
    }

    /** Предупреждения о громком звуке и движении (главный переключатель). */
    val alertsEnabled: Flow<Boolean> = context.dataStore.data.map {
        it[Keys.ALERTS_ENABLED] ?: true
    }

    /** Выбранная камера наблюдателя (id из CameraManager). */
    val observerCameraId: Flow<String> = context.dataStore.data.map {
        it[Keys.OBSERVER_CAMERA_ID] ?: ""
    }

    /** Запись коротких клипов при движении или громком звуке. */
    val eventRecording: Flow<Boolean> = context.dataStore.data.map {
        it[Keys.EVENT_RECORDING] ?: true
    }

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

    suspend fun setVideoQuality(quality: VideoQuality) {
        context.dataStore.edit { it[Keys.VIDEO_QUALITY] = quality.key }
    }

    suspend fun setAudioOnly(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUDIO_ONLY] = enabled }
    }

    suspend fun setOnboardingDone(done: Boolean) {
        context.dataStore.edit { it[Keys.ONBOARDING_DONE] = done }
    }

    suspend fun setMotionDetection(enabled: Boolean) {
        context.dataStore.edit { it[Keys.MOTION_DETECTION] = enabled }
    }

    suspend fun setEventRecording(enabled: Boolean) {
        context.dataStore.edit { it[Keys.EVENT_RECORDING] = enabled }
    }

    suspend fun setAlertsEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.ALERTS_ENABLED] = enabled }
    }

    suspend fun setObserverCameraId(id: String) {
        context.dataStore.edit { it[Keys.OBSERVER_CAMERA_ID] = id }
    }

    /** Токен наблюдателя. Создаётся один раз и хранится до явного сброса. */
    suspend fun getOrCreateObserverToken(): String {
        val prefs = context.dataStore.edit { p ->
            if (p[Keys.OBSERVER_TOKEN].isNullOrBlank()) {
                p[Keys.OBSERVER_TOKEN] = UUID.randomUUID().toString()
            }
        }
        return requireNotNull(prefs[Keys.OBSERVER_TOKEN]) { "Токен наблюдателя не сохранён" }
    }

    /** Явный сброс токена наблюдателя (только по кнопке на камере). */
    suspend fun resetObserverToken(): String {
        val created = UUID.randomUUID().toString()
        context.dataStore.edit {
            it[Keys.OBSERVER_TOKEN] = created
            // Старые клиенты больше не смогут подключиться; подтверждения тоже сбрасываем.
            it.remove(Keys.APPROVED_CLIENTS)
        }
        return created
    }

    /** Постоянный ID клиента: позволяет наблюдателю запомнить подтверждение и не спрашивать снова. */
    suspend fun getOrCreateClientId(): String {
        val prefs = context.dataStore.edit { p ->
            if (p[Keys.CLIENT_ID].isNullOrBlank()) {
                p[Keys.CLIENT_ID] = UUID.randomUUID().toString()
            }
        }
        return requireNotNull(prefs[Keys.CLIENT_ID]) { "ID клиента не сохранён" }
    }

    /** Был ли этот клиент уже подтверждён на устройстве-наблюдателе. */
    suspend fun isClientApproved(clientKey: String): Boolean =
        context.dataStore.data.first()[Keys.APPROVED_CLIENTS]?.contains(clientKey) == true

    /** Запоминает подтверждённого клиента (ключ — client_id или адрес для старых клиентов). */
    suspend fun approveClient(clientKey: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.APPROVED_CLIENTS].orEmpty()
            if (clientKey !in current) {
                prefs[Keys.APPROVED_CLIENTS] = current + clientKey
            }
        }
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
        val DEFAULT_VIDEO_QUALITY = VideoQuality.MEDIUM
    }
}
