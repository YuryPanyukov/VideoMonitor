Ниже представлен **единый systematзированный гайд** по реализации локальной радио няни на **Kotlin / Android**. В нём объединены все идеи из нашей переписки: архитектура по типу AlfredCamera, локальный режим без интернета, предпросмотр камеры при настройке сервера, обнаружение в сети, фоновая работа, аудиопоток и безопасность.

---

<details>
<summary>1. Концепция и общая архитектура</summary>

Ваше приложение — это **двухустройственная система**, работающая только внутри одной Wi-Fi сети:

| Роль | Устройство | Задача |
|------|-----------|--------|
| **Сервер / Няня** | Старый или выделенный смартфон в комнате ребёнка | Захватывает камеру и микрофон, поднимает локальный сервер, объявляет себя в сети |
| **Клиент / Родитель** | Основной смартфон родителя | Ищет няню в сети, подключается, воспроизводит аудио (и опционально видео), может отвечать (двусторонняя связь) |

**Ключевое отличие от AlfredCamera:** нет облака, нет интернет-серверов, нет push-уведомлений через FCM/APNs. Все соединения —straight через локальный Wi-Fi. Это убирает задержку на реле, но требует самостоятельного обнаружения устройств (mDNS/NsdManager) и обработки обрыва Wi-Fi.

### Схема потока данных

```
[Устройство-няня]                          [Устройство-родителя]
       │                                           │
       ▼                                           ▼
Камера → CameraX → Локальный сервер (8080)   mDNS-поиск _babymonitor._tcp.local
Микрофон → AudioRecord → Opus/RTP              Подключение к IP:8080
                                              → Аудиопоток в динамик
                                              → Голос родителя → микрофон няни
```

</details>

---

<details>
<summary>2. Технический стек и зависимости</summary>

### Рекомендуемый стек

* **Язык:** Kotlin
* **Камера:** `androidx.camera:camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-view`
* **Аудио:** нативный `AudioRecord` / `AudioTrack` + кодек **Opus** (через библиотеку, например `opus-android` или системный медиа-кодек)
* **Сеть:** `java.net.ServerSocket` / `Socket` для прототипа, позже можно перейти на **WebRTC** или **RTSP**
* **Обнаружение:** `android.net.nsd.NsdManager` (Android-аналог mDNS/Bonjour)
* **Фон:** `ForegroundService` с типом `microphone|mediaPlayback`
* **Шифрование:** `TLS 1.3` (самоподписанные сертификаты или локальный CA) для сигнализации, `SRTP/DTLS` для медиа (если WebRTC)

### build.gradle (модуль app)

```kotlin
android {
    compileSdk 34
    defaultConfig {
        minSdk 24
        targetSdk 34
    }
    compileOptions {
        sourceCompatibility JavaVersion.VERSION_1_8
        targetCompatibility JavaVersion.VERSION_1_8
    }
}

dependencies {
    // CameraX
    def camerax_version = "1.3.0"
    implementation "androidx.camera:camera-core:$camerax_version"
    implementation "androidx.camera:camera-camera2:$camerax_version"
    implementation "androidx.camera:camera-lifecycle:$camerax_version"
    implementation "androidx.camera:camera-view:$camerax_version"
    implementation "androidx.camera:camera-extensions:$camerax_version"

    // Опционально: Opus для сжатия аудио
    // implementation "org.breakingdots:opus-android:1.x.x"
}
```

</details>

---

<details>
<summary>3. Пошаговый план реализации</summary>

### Этап 1. Манифест и разрешения

Добавьте в `AndroidManifest.xml`:

```xml
<uses-permission android:name="android.permission.CAMERA" />
<uses-permission android:name="android.permission.RECORD_AUDIO" />
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
<uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" />
<uses-permission android:name="android.permission.WAKE_LOCK" />
<uses-permission android:name="android.permission.FLASHLIGHT" />

<uses-feature android:name="android.hardware.camera" android:required="true" />
<uses-feature android:name="android.hardware.microphone" android:required="true" />

<application ...>
    <service
        android:name=".BabyMonitorService"
        android:foregroundServiceType="microphone|mediaPlayback"
        android:exported="false" />
</application>
```

На Android 12+ при сканировании сети может потребоваться `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT` (если используется mDNS через ciertas реализации), а для мультикаста — `CHANGE_WIFI_MULTICAST_STATE`.

### Этап 2. Обнаружение устройств в локальной сети (mDNS / NsdManager)

Вместо центрального сервера каждое устройство-няня регистрирует службу в локальной сети:

```kotlin
// Регистрация няни (сервер)
val nsdManager = getSystemService(Context.NSD_SERVICE) as NsdManager
val serviceInfo = NsdServiceInfo().apply {
    serviceName = "Nursery-Camera"
    serviceType = "_babymonitor._tcp.local."
    port = 8080
}
nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, registrationListener)

// Поиск няни (родитель)
val discoveryListener = object : NsdManager.DiscoveryListener {
    override fun onServiceFound(service: NsdServiceInfo) {
        if (service.serviceType == "_babymonitor._tcp.local.") {
            nsdManager.resolveService(service, resolveListener)
        }
    }
    // ... остальные колбэки
}
nsdManager.discoverServices("_babymonitor._tcp.local.", NsdManager.PROTOCOL_DNS_SD, discoveryListener)
```

### Этап 3. Экран настройки сервера (предпросмотр камеры)

На устройстве-няни перед запуском сервера показывается **живой превью** с камеры (CameraX), чтобы пользователь отрегулировал угол, освещение и кадрирование.

* Используйте `PreviewView` + `ProcessCameraProvider`.
* Добавьте сетку 3×3 (`GridOverlayView`) для выравнивания.
* Кнопка «Готово» освобождает камеру (`unbindAll()`), сохраняет настройки в `SharedPreferences` и запускает сервер.
* Фонарик и переключение камеры — опциональные элементы управления.

### Этап 4. Локальный медиасервер (ForegroundService)

После настройки няня поднимает сервер в **ForegroundService**, иначе Android убьёт процесс через 30–60 минут работы в фоне.

```kotlin
class BabyMonitorService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, createNotification())
        // Запуск сервера в отдельном потоке
        Thread { startMediaServer() }.start()
        return START_STICKY
    }

    private fun startMediaServer() {
        val serverSocket = ServerSocket(8080)
        while (true) {
            val client = serverSocket.accept()
            // Обработка клиента: аудио, видео, сигнализация
        }
    }
}
```

### Этап 5. Аудиопоток и Voice Activity Detection (VAD)

* Захват: `AudioRecord` с `MediaRecorder.AudioSource.MIC`, частота `44100 Гц`, моно, 16-bit PCM.
* Сжатие: **Opus** (битрейт 16–64 кбит/с, низкая задержка).
* Передача: `RTP over UDP` или сырой сокет (для прототипа).
* VAD: если уровень звука ниже порога — не передаём поток или передаём с минимальным битрейтом. Это экономит батарею и трафик.

### Этап 6. Клиентская часть (родитель)

* Находит няню через mDNS.
* Подключается к `IP:8080`.
* Воспроизводит аудио через `AudioTrack` (`AudioManager.STREAM_MUSIC` или `AudioManager.STREAM_VOICE_CALL`).
* Отправляет голос обратно (двусторонняя связь) с эхо-подавлением (AEC).

### Этап 7. Безопасность в локальной сети

Даже без интернета трафик внутри Wi-Fi лучше шифровать:

* **Сигнализация (установка соединения):** TLS 1.3 с самоподписанным сертификатом.
* **Медиапоток:** SRTP / DTLS-SRTP (если используете WebRTC — шифрование по умолчанию).
* **Аутентификация:** простой пароль или PIN при первом подключении родительского устройства к няне.

</details>

---

<details>
<summary>4. Готовые фрагменты кода (все в одном)</summary>

### 4.1. AndroidManifest.xml (все разрешения)

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.example.babymonitor">

    <uses-permission android:name="android.permission.CAMERA" />
    <uses-permission android:name="android.permission.RECORD_AUDIO" />
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
    <uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" />
    <uses-permission android:name="android.permission.WAKE_LOCK" />
    <uses-permission android:name="android.permission.FLASHLIGHT" />

    <uses-feature android:name="android.hardware.camera" android:required="true" />
    <uses-feature android:name="android.hardware.microphone" android:required="true" />

    <application
        android:allowBackup="true"
        android:icon="@mipmap/ic_launcher"
        android:label="@string/app_name"
        android:theme="@style/Theme.AppCompat.Light.NoActionBar">

        <activity
            android:name=".CameraSetupActivity"
            android:exported="true"
            android:screenOrientation="locked">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

        <service
            android:name=".BabyMonitorService"
            android:foregroundServiceType="microphone|mediaPlayback"
            android:exported="false" />
    </application>
</manifest>
```

### 4.2. CameraSetupActivity — экран настройки с предпросмотром

```kotlin
package com.example.babymonitor

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.Size
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class CameraSetupActivity : AppCompatActivity() {

    private companion object {
        private const val TAG = "CameraSetupActivity"
        private const val REQUEST_CODE_PERMISSIONS = 10
        private val REQUIRED_PERMISSIONS = arrayOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )
    }

    private lateinit var previewView: PreviewView
    private lateinit var gridOverlay: GridOverlayView
    private lateinit var btnSwitchCamera: Button
    private lateinit var btnTorch: Button
    private lateinit var btnDone: Button
    private lateinit var tvStatus: TextView

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: androidx.camera.core.Camera? = null
    private var cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
    private var isTorchOn = false
    private var isSetupFinished = false

    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_camera_setup)

        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        previewView = findViewById(R.id.previewView)
        gridOverlay = findViewById(R.id.gridOverlay)
        btnSwitchCamera = findViewById(R.id.btnSwitchCamera)
        btnTorch = findViewById(R.id.btnTorch)
        btnDone = findViewById(R.id.btnDone)
        tvStatus = findViewById(R.id.tvStatus)

        btnSwitchCamera.setOnClickListener { switchCamera() }
        btnTorch.setOnClickListener { toggleTorch() }
        btnDone.setOnClickListener { finishSetup() }

        updateCameraSwitchVisibility()

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, REQUIRED_PERMISSIONS, REQUEST_CODE_PERMISSIONS)
        }
    }

    private fun updateCameraSwitchVisibility() {
        val cameraManager = getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
        btnSwitchCamera.visibility = if (cameraManager.cameraIdList.size > 1) Button.VISIBLE else Button.GONE
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_PERMISSIONS && allPermissionsGranted()) {
            startCamera()
        } else {
            Toast.makeText(this, "Требуются разрешения на камеру и микрофон", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun allPermissionsGranted(): Boolean =
        REQUIRED_PERMISSIONS.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            try {
                cameraProvider = cameraProviderFuture.get()
                bindCameraUseCases()
                tvStatus.text = "Камера активна"
            } catch (exc: Exception) {
                Log.e(TAG, "ProcessCameraProvider failed", exc)
                tvStatus.text = "Ошибка камеры: ${exc.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraUseCases() {
        val preview = Preview.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_16_9)
            .setTargetResolution(Size(1280, 720))
            .build()
        preview.setSurfaceProvider(previewView.surfaceProvider)

        cameraProvider?.unbindAll()

        try {
            camera = cameraProvider?.bindToLifecycle(this, cameraSelector, preview)
            updateTorchButton()
            tvStatus.text = if (cameraSelector == CameraSelector.DEFAULT_BACK_CAMERA) "Задняя камера" else "Фронтальная камера"
        } catch (exc: Exception) {
            Log.e(TAG, "bindToLifecycle failed", exc)
            tvStatus.text = "Ошибка привязки камеры"
        }
    }

    private fun switchCamera() {
        cameraSelector = if (cameraSelector == CameraSelector.DEFAULT_BACK_CAMERA) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        bindCameraUseCases()
    }

    private fun toggleTorch() {
        isTorchOn = !isTorchOn
        camera?.cameraControl?.enableTorch(isTorchOn)
        updateTorchButton()
    }

    private fun updateTorchButton() {
        btnTorch.text = if (isTorchOn) "🔦 Фонарик: ВКЛ" else "🔦 Фонарик: ВЫКЛ"
    }

    private fun finishSetup() {
        if (isSetupFinished) return
        isSetupFinished = true
        btnDone.isEnabled = false

        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        cameraProvider?.unbindAll()
        camera = null
        cameraExecutor.shutdown()

        val prefs: SharedPreferences = getSharedPreferences("baby_monitor_config", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("camera_lens", if (cameraSelector == CameraSelector.DEFAULT_BACK_CAMERA) "back" else "front")
            .putBoolean("torch_enabled", isTorchOn)
            .putLong("setup_completed_at", System.currentTimeMillis())
            .apply()

        startBabyMonitorServer()

        val intent = Intent(this, ServerReadyActivity::class.java)
        startActivity(intent)
        finish()
    }

    private fun startBabyMonitorServer() {
        Thread({
            try {
                Log.d(TAG, "Запуск сервера няни на порту 8080...")
                // Вставьте ваш существующий сервер:
                // val serverSocket = java.net.ServerSocket(8080)
                // while (true) { val client = serverSocket.accept(); ... }
            } catch (e: Exception) {
                Log.e(TAG, "Ошибка сервера", e)
                runOnUiThread { Toast.makeText(this, "Не удалось запустить сервер", Toast.LENGTH_LONG).show() }
            }
        }, "BabyMonitor-Server").start()
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}
```

### 4.3. GridOverlayView — сетка 3×3 для кадрирования

```kotlin
package com.example.babymonitor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

class GridOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val gridPaint = Paint().apply {
        color = 0x99FFFFFF.toInt()
        strokeWidth = 2f
        style = Paint.Style.STROKE
        isAntiAlias = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawLine(w / 3f, 0f, w / 3f, h, gridPaint)
        canvas.drawLine(2f * w / 3f, 0f, 2f * w / 3f, h, gridPaint)
        canvas.drawLine(0f, h / 3f, w, h / 3f, gridPaint)
        canvas.drawLine(0f, 2f * h / 3f, w, 2f * h / 3f, gridPaint)
    }
}
```

### 4.4. Аудиомониторинг (уровень звука для настройки)

```kotlin
private var audioRecord: AudioRecord? = null
private var isAudioMonitoring = false
private val audioExecutor = Executors.newSingleThreadExecutor()

private fun startAudioLevelMonitoring() {
    val sampleRate = 44100
    val bufferSize = AudioRecord.getMinBufferSize(
        sampleRate,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT
    ).coerceAtLeast(1024)

    audioRecord = AudioRecord(
        MediaRecorder.AudioSource.MIC,
        sampleRate,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
        bufferSize
    )
    audioRecord?.startRecording()
    isAudioMonitoring = true

    audioExecutor.execute {
        val buffer = ShortArray(bufferSize / 2)
        while (isAudioMonitoring) {
            val read = audioRecord?.read(buffer, 0, buffer.size) ?: 0
            if (read > 0) {
                val amplitude = calculateAmplitude(buffer, read)
                runOnUiThread {
                    // Обновите ProgressBar или кастомную View уровня звука
                    Log.d("Audio", "Амплитуда: $amplitude")
                }
            }
        }
    }
}

private fun calculateAmplitude(buffer: ShortArray, length: Int): Int {
    var sum = 0L
    for (i in 0 until length) {
        sum += buffer[i].toLong() * buffer[i]
    }
    return Math.sqrt(sum / length).toInt().coerceIn(0, 32767)
}

private fun stopAudioLevelMonitoring() {
    isAudioMonitoring = false
    audioRecord?.stop()
    audioRecord?.release()
    audioRecord = null
}
```

### 4.5. BabyMonitorService — фоновый сервер няни

```kotlin
package com.example.babymonitor

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

class BabyMonitorService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, createNotification())
        Thread { runServer() }.start()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotification(): Notification {
        val channelId = "baby_monitor_channel"
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val channel = android.app.NotificationChannel(
                channelId,
                "Радио нянь",
                android.app.NotificationManager.IMPORTANCE_LOW
            )
            (getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager).createNotificationChannel(channel)
        }

        val intent = Intent(this, ServerReadyActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Радио нянь")
            .setContentText("Сервер работает. Порт 8080.")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun runServer() {
        try {
            val serverSocket = java.net.ServerSocket(8080)
            while (true) {
                val client = serverSocket.accept()
                // Обработка клиента: аудио, сигнализация, соединение
            }
        } catch (e: Exception) {
            // Логирование ошибки
        }
    }
}
```

### 4.6. NsdDiscovery — поиск няни в сети (клиент)

```kotlin
class NsdDiscovery(private val context: Context) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as android.net.nsd.NsdManager

    fun startDiscovery(onFound: (ip: String, port: Int) -> Unit) {
        val listener = object : android.net.nsd.NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onServiceFound(service: android.net.nsd.NsdServiceInfo) {
                if (service.serviceType == "_babymonitor._tcp.local.") {
                    nsdManager.resolveService(service, object : android.net.nsd.NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: android.net.nsd.NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(serviceInfo: android.net.nsd.NsdServiceInfo) {
                            onFound(serviceInfo.host.hostAddress, serviceInfo.port)
                        }
                    })
                }
            }
            override fun onServiceLost(service: android.net.nsd.NsdServiceInfo) {}
        }
        nsdManager.discoverServices("_babymonitor._tcp.local.", android.net.nsd.NsdManager.PROTOCOL_DNS_SD, listener)
    }

    fun stopDiscovery() {
        // nsdManager.stopServiceDiscovery(listener)
    }
}
```

</details>

---

<details>
<summary>5. Таблица принятия решений (кодеки, протоколы, буферы)</summary>

| Компонент | Рекомендация | Почему |
|-----------|--------------|--------|
| Аудиокодек | **Opus** | Низкая задержка, адаптивный битрейт, устойчивость к потерям |
| Битрейт аудио | 16–64 кбит/с | Достаточно для речи и плача, не нагружает Wi-Fi |
| Частота дискретизации | 44 100 Гц (захват), 16–48 кц (кодек) | Стандарт для микрофонов Android |
| Протокол медиа | **RTP over UDP** (прототип) → **WebRTC** (продакшен) | WebRTC даёт шифрование, P2P, адаптивный битрейт из коробки |
| Протокол сигнализации | TCP сокет на порту 8080 (или WebSocket) | Простота реализации в локальной сети |
| Буфер аудио | 20–100 мс | Минимальная задержка для реального времени |
| Обнаружение | **NsdManager / mDNS** | Работает без интернета и центрального сервера |
| Фоновый режим | `ForegroundService` + уведомление | Предотвращает убийство процесса Android |
| Шифрование медиа | SRTP / DTLS-SRTP | Защита от перехвата в локальной Wi-Fi сети |

### Формула аудиотрафика (сырой PCM)

$$ B_{raw} = f_s \times b \times c $$

где:
* $f_s$ — частота дискретизации (например, $44\,100$ Гц)
* $b$ — глубина квантования ($16$ бит)
* $c$ — количество каналов ($1$ для моно)

Для сжатого Opus этот показатель падает до **16–64 кбит/с**, что незаметно для любого современного Wi-Fi роутера.

</details>

---

<details>
<summary>6. Чеклист доработки существующего приложения</summary>

Если у вас уже есть рабочее приложение, проверьте следующие пункты:

- [ ] **Задержка:** измерьте время от звука в комнате до появления в динамике родителя. Если > 300–500 мс — уменьшайте аудиобуфер и переходите на Opus.
- [ ] **Автоподключение:** при выходе из зоны Wi-Fi и возвращении приложение должно samoстоятельно восстанавливать соединение через mDNS.
- [ ] **Уведомления о звуке:** даже свёрнутое приложение должно показывать локальное уведомление при срабатывании VAD (плач/шум).
- [ ] **Стабильность в фоне:** сервер обёрнут в `ForegroundService` с типом `microphone|mediaPlayback`.
- [ ] **Качество звука:** добавлен фильтр низких частот или эквалайзер, чтобы шум вентилятора не маскировал плач.
- [ ] **Видео как опция:** если видео нужно — сделайте его опциональным, чтобы не нагружать канал при чистом аудиomonitoring.
- [ ] **Предпросмотр при настройке:** на устройстве-няни есть экран с живой картинкой камеры перед запуском сервера.
- [ ] **Безопасность:** медиапоток зашифрован (хотя бы TLS/SRTP), подключение требует пароля или подтверждения на няне.
- [ ] **Энергопотребление:** после настройки экран няньки выключен, камера и микрофон работают в фоне, но не разряжают аккумулятор за 1–2 часа.

</details>

---

<details>
<summary>7. Частые проблемы и решения</summary>

| Проблема | Причина | Решение |
|----------|---------|---------|
| **Чёрный экран в `PreviewView`** | `setSurfaceProvider` вызван до инициализации или камера занята | Вызывайте после `bindToLifecycle`, проверяйте `unbindAll()` перед повторной привязкой |
| **Камера занята другим приложением** | Конфликт доступа к оборудованию | Ловите исключение в `bindToLifecycle`, показывайте понятную ошибку |
| **Приложение убивается через 30 мин в фоне** | Нет foreground-сервиса | Оберните сервер в `ForegroundService` с постоянным уведомлением |
| **Экран гаснет во время настройки** | Нет флага keepScreenOn | `window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)` в `onCreate`, снимите перед `finish()` |
| **Не переключается на фронтальную камеру** | Только одна камера на устройстве | Проверяйте `cameraManager.cameraIdList.size > 1`, скрывайте кнопку, если камера одна |
| **Не находит няню в сети** | mDNS заблокирован роутером или отсутствует разрешение | Добавьте `CHANGE_WIFI_MULTICAST_STATE`, проверьте, что оба устройства в одной Wi-Fi сети |
| **Эхо при разговоре** | Микрофон няньки слышит динамик няньки | Включите акoustic echo cancellation (AEC) на стороне няньки |

</details>

---

<details>
<summary>8. Дальнейшие шаги</summary>

1. **Интегрируйте код выше** в ваш существующий проект: начните с `CameraSetupActivity` и `BabyMonitorService`.
2. **Добавьте WebRTC** (если нужен видеопоток и встроенное шифрование) вместо сырого `ServerSocket`.
3. **Реализуйте VAD** на основе `AudioRecord` + порог амплитуды, чтобы няня не передавала тишину constantly.
4. **Добавьте экран «Готово»** (`ServerReadyActivity`), показывающий IP и порт няни, а также кнопку «Подключиться» на родительском устройстве.
5. **Протестируйте на разных устройствах** — особенно на старых Android-смартфонах, которые планируете использовать в качестве няни.

