package Code_SyS.videomonitor.observer

import Code_SyS.videomonitor.protocol.ConnectionInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
        _state.value = SessionState.Idle
    }

    /** Только для юнит-тестов. */
    internal fun resetForTest() {
        _state.value = SessionState.Idle
    }
}
