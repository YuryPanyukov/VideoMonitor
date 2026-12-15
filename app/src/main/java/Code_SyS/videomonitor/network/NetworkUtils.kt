package Code_SyS.videomonitor.network

import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {
    /** Локальный IPv4 наблюдателя в Wi-Fi/LAN сети. */
    fun localWifiIpv4(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
        val wifi = interfaces.filter { iface ->
            val name = iface.name.lowercase()
            name.startsWith("wlan") || name.startsWith("wifi") || name.startsWith("ap")
        }
        val candidates = (wifi + interfaces).distinct()
        candidates
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .firstOrNull()
            ?.hostAddress
    }.getOrNull()
}
