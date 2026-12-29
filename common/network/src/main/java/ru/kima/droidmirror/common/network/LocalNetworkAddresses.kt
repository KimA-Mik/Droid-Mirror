package ru.kima.droidmirror.common.network

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Helper for obtaining the local IPv4 address shown to the user for manual connections.
 */
object LocalNetworkAddresses {
    fun getLocalIpv4Addresses(): List<String> {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull()
            ?: return emptyList()

        val candidates = mutableListOf<Candidate>()
        while (interfaces.hasMoreElements()) {
            val networkInterface = interfaces.nextElement()
            val isUsable = runCatching {
                networkInterface.isUp && !networkInterface.isLoopback
            }.getOrDefault(false)
            if (!isUsable) continue

            val interfaceName = networkInterface.name.orEmpty()
            val addresses = networkInterface.inetAddresses
            while (addresses.hasMoreElements()) {
                val address = addresses.nextElement()
                if (address !is Inet4Address) continue
                if (address.isLoopbackAddress || address.isLinkLocalAddress) continue
                candidates += Candidate(interfaceName, address)
            }
        }

        return candidates
            .sortedWith(
                compareBy<Candidate>(
                    { interfacePriority(it.interfaceName) },
                    { if (it.address.isSiteLocalAddress) 0 else 1 },
                    { it.interfaceName },
                    { it.address.hostAddress.orEmpty() },
                ),
            )
            .mapNotNull { it.address.hostAddress }
            .distinct()
    }

    fun getPreferredLocalIpv4Address(): String? = getLocalIpv4Addresses().firstOrNull()

    private fun interfacePriority(interfaceName: String): Int = when {
        interfaceName.startsWith("wlan", ignoreCase = true) ||
                interfaceName.startsWith("wifi", ignoreCase = true) ||
                interfaceName.startsWith("eth", ignoreCase = true) -> 0

        interfaceName.startsWith("rmnet", ignoreCase = true) ||
                interfaceName.startsWith("ccmni", ignoreCase = true) ||
                interfaceName.startsWith("pdp", ignoreCase = true) ||
                interfaceName.startsWith("tun", ignoreCase = true) ||
                interfaceName.startsWith("ppp", ignoreCase = true) -> 2

        else -> 1
    }

    private data class Candidate(
        val interfaceName: String,
        val address: Inet4Address,
    )
}
