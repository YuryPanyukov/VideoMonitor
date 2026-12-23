package Code_SyS.videomonitor.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import Code_SyS.videomonitor.protocol.ConnectionInfo
import java.util.UUID

/** Тип службы mDNS для поиска наблюдателя в локальной сети. */
const val NSD_SERVICE_TYPE = "_radionanny._tcp."

private const val TAG = "RadioNanny/Nsd"
private const val SERVICE_PREFIX = "RadioNanny-"

/**
 * Имя службы для токена наблюдателя.
 * На Android 12–13 нельзя прочитать TXT-атрибуты найденной службы через публичный API,
 * поэтому токен передаётся в имени службы (UUID — 36 символов, вместе с префиксом 47 ≤ 63).
 */
fun serviceNameForToken(token: String): String = SERVICE_PREFIX + token

/** Обратная операция: вынимает токен из имени службы. null — имя не наше. */
fun tokenFromServiceName(name: String?): String? {
    val trimmed = name?.trim() ?: return null
    if (!trimmed.startsWith(SERVICE_PREFIX)) return null
    val token = trimmed.removePrefix(SERVICE_PREFIX).trim()
    return token.takeIf { runCatching { UUID.fromString(it) }.isSuccess }
}

/** Регистрирует наблюдателя в локальной сети через mDNS. */
class NsdRegistrar(context: Context) {
    private val nsdManager = context.applicationContext.getSystemService(NsdManager::class.java)
    private var listener: NsdManager.RegistrationListener? = null

    fun register(port: Int, token: String) {
        unregister()
        val manager = nsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = serviceNameForToken(token)
            serviceType = NSD_SERVICE_TYPE
            this.port = port
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                Log.i(TAG, "Registered ${serviceInfo.serviceName} port=$port")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "Registration failed: $errorCode")
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "Unregistration failed: $errorCode")
            }
        }
        listener = l
        runCatching { manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }
            .onFailure {
                Log.w(TAG, "registerService failed", it)
                listener = null
            }
    }

    fun unregister() {
        val l = listener ?: return
        listener = null
        runCatching { nsdManager?.unregisterService(l) }
            .onFailure { Log.w(TAG, "unregisterService failed", it) }
    }
}

/** Ищет наблюдателей в локальной сети через mDNS. */
class NsdDiscovery(context: Context) {
    private val nsdManager = context.applicationContext.getSystemService(NsdManager::class.java)
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val pending = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private val handler = Handler(Looper.getMainLooper())
    private val timeoutRunnable = Runnable {
        Log.i(TAG, "Discovery timeout")
        stop()
    }

    @Volatile
    private var stopped = true

    fun start(onFound: (ConnectionInfo) -> Unit, onError: (String) -> Unit = {}) {
        stop()
        val manager = nsdManager
        if (manager == null) {
            onError("Служба поиска в сети недоступна")
            return
        }
        stopped = false
        handler.postDelayed(timeoutRunnable, DISCOVERY_TIMEOUT_MS)
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "startDiscovery failed: $errorCode")
                onError("Не удалось начать поиск в сети (код $errorCode)")
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (stopped) return
                synchronized(pending) { pending.addLast(serviceInfo) }
                resolveNext(manager, onFound, onError)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "stopDiscovery failed: $errorCode")
            }
        }
        discoveryListener = l
        runCatching { manager.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }
            .onFailure { onError("Не удалось начать поиск в сети: ${it.message}") }
    }

    @Synchronized
    private fun resolveNext(
        manager: NsdManager,
        onFound: (ConnectionInfo) -> Unit,
        onError: (String) -> Unit
    ) {
        if (stopped || resolving) return
        val next = synchronized(pending) { pending.removeFirstOrNull() } ?: return
        resolving = true
        runCatching {
            manager.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    resolving = false
                    resolveNext(manager, onFound, onError)
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    resolving = false
                    val token = tokenFromServiceName(serviceInfo.serviceName)
                    val host = infoHost(serviceInfo)
                    if (!stopped && token != null && host != null && serviceInfo.port > 0) {
                        stop()
                        onFound(ConnectionInfo(host, serviceInfo.port, token))
                    } else {
                        resolveNext(manager, onFound, onError)
                    }
                }
            })
        }.onFailure {
            Log.w(TAG, "resolveService failed", it)
            resolving = false
        }
    }

    @Suppress("DEPRECATION")
    private fun infoHost(info: NsdServiceInfo): String? {
        // getHost() устарел на API 34, но работает на всех поддерживаемых версиях (minSdk 31).
        return info.host?.hostAddress?.takeIf { it.isNotBlank() }
    }

    fun stop() {
        handler.removeCallbacks(timeoutRunnable)
        stopped = true
        resolving = false
        synchronized(pending) { pending.clear() }
        val l = discoveryListener ?: return
        discoveryListener = null
        runCatching { nsdManager?.stopServiceDiscovery(l) }
            .onFailure { Log.w(TAG, "stopServiceDiscovery failed", it) }
    }

    private companion object {
        // Поиск не должен висеть бесконечно: через 10 с останавливаемся.
        const val DISCOVERY_TIMEOUT_MS = 10_000L
    }
}
