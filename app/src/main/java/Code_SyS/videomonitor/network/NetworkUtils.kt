package Code_SyS.videomonitor.network

import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {
    /** Локальный IPv4 наблюдателя в Wi-Fi/LAN сети. null, если Wi-Fi не подключён. */
    fun localWifiIpv4(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .filter { iface ->
                val name = iface.name.lowercase()
                name.startsWith("wlan") || name.startsWith("wifi") || name.startsWith("ap")
            }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .firstOrNull()
            ?.hostAddress
    }.getOrNull()
}
