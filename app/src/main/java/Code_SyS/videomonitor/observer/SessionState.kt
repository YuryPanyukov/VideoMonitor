package Code_SyS.videomonitor.observer

import Code_SyS.videomonitor.protocol.ConnectionInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

sealed interface SessionState {
    data object Idle : SessionState
    data class Waiting(val info: ConnectionInfo) : SessionState
    data class ClientConnected(val info: ConnectionInfo, val remote: String) : SessionState
    data class Error(val reason: String) : SessionState
}

/** Единый канал состояния наблюдателя между сервисом и UI. */
object ObserverSessionManager {
    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    /** Адрес клиента, ожидающего подтверждения подключения (null — нет запроса). */
    private val _pendingClient = MutableStateFlow<String?>(null)
    val pendingClient: StateFlow<String?> = _pendingClient.asStateFlow()

    private val approvalLock = Any()
    private var approvalDecision: CompletableDeferred<Boolean>? = null

    fun onSessionStarted(info: ConnectionInfo) {
        _state.value = SessionState.Waiting(info)
    }

    fun onClientConnected(remote: String) {
        val current = _state.value
        if (current is SessionState.Waiting) {
            _state.value = SessionState.ClientConnected(current.info, remote)
        }
    }

    fun onClientDisconnected() {
        val current = _state.value
        if (current is SessionState.ClientConnected) {
            _state.value = SessionState.Waiting(current.info)
        }
    }

    fun onError(reason: String) {
        _state.value = SessionState.Error(reason)
    }

    fun onSessionStopped() {
        rejectPendingClient()
        _state.value = SessionState.Idle
    }

    /**
     * Запрашивает у пользователя подтверждение подключения нового клиента.
     * Возвращает true только при явном «Принять» в течение [timeoutMs].
     */
    suspend fun requestClientApproval(
        remote: String,
        timeoutMs: Long = APPROVAL_TIMEOUT_MS
    ): Boolean {
        val decision = CompletableDeferred<Boolean>()
        synchronized(approvalLock) {
            approvalDecision?.complete(false)
            approvalDecision = decision
            _pendingClient.value = remote
        }
        val result = withTimeoutOrNull(timeoutMs) { decision.await() } ?: false
        synchronized(approvalLock) {
            if (approvalDecision === decision) {
                approvalDecision = null
                _pendingClient.value = null
            }
        }
        return result
    }

    /** Пользователь нажал «Принять». */
    fun approvePendingClient() {
        synchronized(approvalLock) { approvalDecision?.complete(true) }
    }

    /** Пользователь нажал «Отклонить» или запрос устарел. */
    fun rejectPendingClient() {
        synchronized(approvalLock) { approvalDecision?.complete(false) }
    }

    /** Только для юнит-тестов. */
    internal fun resetForTest() {
        rejectPendingClient()
        synchronized(approvalLock) {
            approvalDecision = null
            _pendingClient.value = null
        }
        _state.value = SessionState.Idle
    }

    const val APPROVAL_TIMEOUT_MS = 60_000L
}
