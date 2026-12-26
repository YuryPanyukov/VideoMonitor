package Code_SyS.videomonitor.client

import Code_SyS.videomonitor.network.ClientSession
import Code_SyS.videomonitor.network.SignalingClient
import Code_SyS.videomonitor.network.SignalingException
import Code_SyS.videomonitor.network.SignalingRejectedException
import Code_SyS.videomonitor.protocol.CloseReasons
import Code_SyS.videomonitor.protocol.ConnectionInfo
import Code_SyS.videomonitor.protocol.Envelope
import Code_SyS.videomonitor.protocol.MsgType
import Code_SyS.videomonitor.session.BackoffPolicy
import Code_SyS.videomonitor.session.PingTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface ClientState {
    data object Idle : ClientState
    data class Connecting(val info: ConnectionInfo) : ClientState
    data class Connected(
        val info: ConnectionInfo,
        val serverVersion: String,
        val deviceName: String
    ) : ClientState

    data class Reconnecting(
        val info: ConnectionInfo,
        val attempt: Int,
        val nextDelaySec: Long
    ) : ClientState

    data class Error(val info: ConnectionInfo?, val message: String) : ClientState
}

class ClientConnectionManager(
    private val scope: CoroutineScope,
    // Автопереподключение с ограниченным числом попыток: ждём до 10 с между попытками,
    // после 50 неудач останавливаемся с ошибкой.
    private val policyFactory: () -> BackoffPolicy = {
        BackoffPolicy(initialMs = 1_000, maxMs = 10_000, maxAttempts = 50)
    },
    private val pingIntervalMs: Long = PING_INTERVAL_MS,
    private val clientIdProvider: suspend () -> String = { "" }
) {
    private val _state = MutableStateFlow<ClientState>(ClientState.Idle)
    val state: StateFlow<ClientState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<Envelope>(extraBufferCapacity = 64)
    val messages: SharedFlow<Envelope> = _messages.asSharedFlow()

    private var job: Job? = null
    @Volatile
    private var session: ClientSession? = null
    @Volatile
    private var activeClient: SignalingClient? = null

    fun connect(info: ConnectionInfo) {
        val oldJob = job
        val oldClient = activeClient
        oldJob?.cancel()
        session = null
        activeClient = null
        job = scope.launch {
            oldClient?.let { runCatching { it.close() } }
            runLoop(info)
        }
    }

    fun disconnect() {
        job?.cancel()
        job = null
        val s = session
        val c = activeClient
        session = null
        activeClient = null
        _state.value = ClientState.Idle
        scope.launch {
            runCatching { s?.close() }
            runCatching { c?.close() }
        }
    }

    fun send(type: String, payload: Map<String, String> = emptyMap()) {
        val s = session ?: return
        scope.launch {
            runCatching { s.send(type, payload) }
        }
    }

    private suspend fun runLoop(info: ConnectionInfo) {
        val policy = policyFactory()
        val pingTracker = PingTracker(maxUnanswered = 2)
        var failures = 0

        while (scope.isActive) {
            _state.value = if (failures == 0) {
                ClientState.Connecting(info)
            } else {
                ClientState.Reconnecting(info, failures, policy.delayForFailure(failures) / 1000)
            }
            val client = SignalingClient()
            activeClient = client
            var connected = false
            try {
                val clientId = runCatching { clientIdProvider() }.getOrDefault("")
                val s = client.connect(info, clientId)
                session = s
                failures = 0
                connected = true
                pingTracker.reset()
                _state.value = ClientState.Connected(info, s.serverVersion, s.deviceName)

                val pingJob = scope.launch {
                    while (isActive) {
                        delay(pingIntervalMs)
                        val dead = pingTracker.onPingSent()
                        runCatching {
                            s.send(MsgType.PING, mapOf("ts" to System.currentTimeMillis().toString()))
                        }
                        if (dead) {
                            runCatching { s.close() }
                            break
                        }
                    }
                }

                try {
                    s.messages.collect { env ->
                        when (env.type) {
                            MsgType.PONG -> pingTracker.onPong()
                            MsgType.PING -> scope.launch {
                                runCatching { s.send(MsgType.PONG, env.payload) }
                            }
                            else -> _messages.emit(env)
                        }
                    }
                    throw SignalingException("Соединение закрыто наблюдателем")
                } finally {
                    pingJob.cancel()
                    runCatching { s.close() }
                    session = null
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                val permanentMessage = (t as? SignalingRejectedException)
                    ?.let { permanentErrorMessage(it.reason) }
                runCatching { client.close() }
                activeClient = null
                if (permanentMessage != null) {
                    _state.value = ClientState.Error(info, permanentMessage)
                    return
                }
                if (connected) failures = 0
                failures++
                if (!policy.canRetry(failures)) {
                    _state.value = ClientState.Error(
                        info,
                        "Не удалось подключиться. Проверьте, что наблюдатель запущен в той же Wi-Fi-сети."
                    )
                    return
                }
                val delayMs = policy.delayForFailure(failures)
                _state.value = ClientState.Reconnecting(info, failures, delayMs / 1000)
                delay(delayMs)
            } finally {
                if (activeClient === client) activeClient = null
                runCatching { client.close() }
            }
        }
    }

    private fun permanentErrorMessage(reason: String): String? = when (reason) {
        CloseReasons.BUSY -> "Наблюдатель занят другим клиентом. Попробуйте позже."
        CloseReasons.BAD_TOKEN, CloseReasons.HANDSHAKE_FAILED ->
            "QR-код устарел или не подходит. Отсканируйте новый QR-код наблюдателя."
        CloseReasons.INCOMPATIBLE_VERSION ->
            "Версии приложений несовместимы. Обновите приложение на обоих устройствах."
        CloseReasons.REJECTED -> "Наблюдатель отклонил подключение."
        else -> null
    }

    companion object {
        const val PING_INTERVAL_MS = 15_000L
    }
}
