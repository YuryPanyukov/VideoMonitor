package Code_SyS.videomonitor.ui

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import Code_SyS.videomonitor.RadioNannyApp
import Code_SyS.videomonitor.data.SettingsRepository
import Code_SyS.videomonitor.data.VideoQuality
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AppSettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = (app as RadioNannyApp).settings

    val thresholdPercent: StateFlow<Int> = settings.thresholdPercent.stateIn(
        viewModelScope, SharingStarted.Eagerly, SettingsRepository.DEFAULT_THRESHOLD
    )
    val alertsEnabled: StateFlow<Boolean> = settings.alertsEnabled.stateIn(
        viewModelScope, SharingStarted.Eagerly, true
    )
    val alertSound: StateFlow<Boolean> = settings.alertSound.stateIn(
        viewModelScope, SharingStarted.Eagerly, true
    )
    val alertVibrate: StateFlow<Boolean> = settings.alertVibrate.stateIn(
        viewModelScope, SharingStarted.Eagerly, true
    )
    val videoQuality: StateFlow<VideoQuality> = settings.videoQuality.stateIn(
        viewModelScope, SharingStarted.Eagerly, SettingsRepository.DEFAULT_VIDEO_QUALITY
    )
    val audioOnly: StateFlow<Boolean> = settings.audioOnly.stateIn(
        viewModelScope, SharingStarted.Eagerly, false
    )
    val motionDetection: StateFlow<Boolean> = settings.motionDetection.stateIn(
        viewModelScope, SharingStarted.Eagerly, true
    )
    val eventRecording: StateFlow<Boolean> = settings.eventRecording.stateIn(
        viewModelScope, SharingStarted.Eagerly, true
    )

    fun setThreshold(percent: Int) {
        viewModelScope.launch { settings.setThresholdPercent(percent) }
    }

    fun setAlertsEnabled(enabled: Boolean) {
        viewModelScope.launch { settings.setAlertsEnabled(enabled) }
    }

    fun setAlertSound(enabled: Boolean) {
        viewModelScope.launch { settings.setAlertSound(enabled) }
    }

    fun setAlertVibrate(enabled: Boolean) {
        viewModelScope.launch { settings.setAlertVibrate(enabled) }
    }

    fun setVideoQuality(quality: VideoQuality) {
        viewModelScope.launch { settings.setVideoQuality(quality) }
    }

    fun setAudioOnly(enabled: Boolean) {
        viewModelScope.launch { settings.setAudioOnly(enabled) }
    }

    fun setMotionDetection(enabled: Boolean) {
        viewModelScope.launch { settings.setMotionDetection(enabled) }
    }

    fun setEventRecording(enabled: Boolean) {
        viewModelScope.launch { settings.setEventRecording(enabled) }
    }

    fun showOnboardingAgain() {
        viewModelScope.launch { settings.setOnboardingDone(false) }
    }
}

/**
 * Экран настроек. Для клиента [onVideoQualityChange] дополнительно отправляет
 * выбранное качество наблюдателю; если он не задан, настройка только сохраняется.
 * [onAudioOnlyChange] так же переключает режим «только звук» на активном клиенте.
 */
@Composable
fun SettingsScreen(
    role: String,
    onBack: () -> Unit,
    onVideoQualityChange: ((VideoQuality) -> Unit)? = null,
    onAudioOnlyChange: ((Boolean) -> Unit)? = null,
    viewModel: AppSettingsViewModel = viewModel()
) {
    val threshold by viewModel.thresholdPercent.collectAsStateWithLifecycle()
    val alertsEnabled by viewModel.alertsEnabled.collectAsStateWithLifecycle()
    val alertSound by viewModel.alertSound.collectAsStateWithLifecycle()
    val alertVibrate by viewModel.alertVibrate.collectAsStateWithLifecycle()
    val videoQuality by viewModel.videoQuality.collectAsStateWithLifecycle()
    val audioOnly by viewModel.audioOnly.collectAsStateWithLifecycle()
    val motionDetection by viewModel.motionDetection.collectAsStateWithLifecycle()
    val eventRecording by viewModel.eventRecording.collectAsStateWithLifecycle()

    BackHandler(onBack = onBack)

    Scaffold(modifier = Modifier.fillMaxSize()) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Настройки",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onBack) { Text("Готово") }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Качество видео", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Меньше качество — меньше трафик и нагрузка на батарею наблюдателя.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(8.dp))
                    VideoQuality.entries.forEach { quality ->
                        val selected = quality == videoQuality
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        if (onVideoQualityChange != null) {
                                            onVideoQualityChange(quality)
                                        } else {
                                            viewModel.setVideoQuality(quality)
                                        }
                                    }
                                )
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Column(Modifier.padding(start = 8.dp)) {
                                Text(quality.title)
                                Text(
                                    quality.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            if (role == "observer") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Предупреждения", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Уведомления клиенту о громком звуке и движении",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = alertsEnabled,
                                onCheckedChange = { viewModel.setAlertsEnabled(it) }
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text("Порог громкости", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Клиент получит уведомление, если сглаженный уровень звука выше $threshold%. " +
                                "Повысьте порог, чтобы предупреждений было меньше.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Slider(
                            value = threshold.toFloat(),
                            onValueChange = { viewModel.setThreshold(it.toInt()) },
                            valueRange = 1f..100f,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            if (role == "observer") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "Детекция движения и запись",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Детекция движения")
                                Text(
                                    "Работает, пока клиент смотрит видео.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = motionDetection,
                                onCheckedChange = { viewModel.setMotionDetection(it) }
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Запись по событию")
                                Text(
                                    "Короткие клипы (10 с) при движении или громком звуке. " +
                                        "Видео сохраняется в галерею, папка RadioNanny.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = eventRecording,
                                onCheckedChange = { viewModel.setEventRecording(it) }
                            )
                        }
                    }
                }
            }

            if (role == "client") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Только звук (ночной дозор)", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Видео не передаётся, камера наблюдателя не включается — " +
                                        "меньше расход батареи и трафика. Тревоги по громкому звуку работают.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = audioOnly,
                                onCheckedChange = {
                                    if (onAudioOnlyChange != null) {
                                        onAudioOnlyChange(it)
                                    } else {
                                        viewModel.setAudioOnly(it)
                                    }
                                }
                            )
                        }
                    }
                }
            }

            if (role == "client") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "Уведомления о громком звуке",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Предупреждения")
                                Text(
                                    "Получать уведомления о громком звуке и движении",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = alertsEnabled,
                                onCheckedChange = { viewModel.setAlertsEnabled(it) }
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Звук", modifier = Modifier.weight(1f))
                            Switch(
                                checked = alertSound,
                                onCheckedChange = { viewModel.setAlertSound(it) }
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Вибрация", modifier = Modifier.weight(1f))
                            Switch(
                                checked = alertVibrate,
                                onCheckedChange = { viewModel.setAlertVibrate(it) }
                            )
                        }
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Обучение", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Короткая инструкция по подключению и разрешениям.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { viewModel.showOnboardingAgain() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Показать обучение снова") }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}
