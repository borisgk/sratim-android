package com.rus9n.sratim.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {

    fun isInSameSubnet(context: Context, targetHost: String): Boolean {
        val targetBytes = parseIpv4Bytes(targetHost) ?: return false
        return try {
            val connectivityManager =
                context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return false
            val activeNetwork = connectivityManager.activeNetwork ?: return false
            val linkProperties: LinkProperties =
                connectivityManager.getLinkProperties(activeNetwork) ?: return false

            for (linkAddress in linkProperties.linkAddresses) {
                val localAddress = linkAddress.address
                if (localAddress is Inet4Address) {
                    val localBytes = localAddress.address
                    if (isSameSubnet(localBytes, targetBytes, linkAddress.prefixLength)) {
                        return true
                    }
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Finds the device's primary private LAN IPv4 address on Wi-Fi or Ethernet
     * (e.g. `10.0.0.8` or `192.168.1.50`), ignoring loopback and VPN tunnel interfaces.
     */
    fun findLocalLanIpv4(context: Context): String? {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                cm.activeNetwork?.let { active ->
                    extractLanIpv4FromNetwork(cm, active)?.let { return it }
                }
                @Suppress("DEPRECATION")
                for (network in cm.allNetworks) {
                    extractLanIpv4FromNetwork(cm, network)?.let { return it }
                }
            }
        } catch (_: Exception) {
        }

        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                val name = nif.name.orEmpty().lowercase()
                if (!nif.isUp || nif.isLoopback) continue
                if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("rmnet")) continue
                val addresses = nif.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet4Address && addr.isSiteLocalAddress && !addr.isLoopbackAddress) {
                        return addr.hostAddress
                    }
                }
            }
        } catch (_: Exception) {
        }

        return null
    }

    private fun extractLanIpv4FromNetwork(cm: ConnectivityManager, network: Network): String? {
        val caps = cm.getNetworkCapabilities(network) ?: return null
        val isLanTransport = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        if (!isLanTransport) return null

        val lp = cm.getLinkProperties(network) ?: return null
        for (la in lp.linkAddresses) {
            val addr = la.address
            if (addr is Inet4Address && addr.isSiteLocalAddress && !addr.isLoopbackAddress) {
                return addr.hostAddress
            }
        }
        return null
    }

    /**
     * Returns `true` if [host] is a literal RFC-1918 private IPv4 address
     * (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`) or RFC-6598 CGNAT/Tailnet (`100.64.0.0/10`).
     */
    fun isPrivateOrLocalNetIpv4(host: String): Boolean {
        val bytes = parseIpv4Bytes(host) ?: return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return when {
            b0 == 10 -> true
            b0 == 172 && b1 in 16..31 -> true
            b0 == 192 && b1 == 168 -> true
            b0 == 100 && b1 in 64..127 -> true
            else -> false
        }
    }

    /**
     * Parses a dotted IPv4 literal ("192.168.1.10") directly into 4 bytes
     * without invoking InetAddress / DNS resolution.
     */
    internal fun parseIpv4Bytes(host: String): ByteArray? {
        val parts = host.trim().split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3) return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            bytes[i] = value.toByte()
        }
        return bytes
    }

    private fun isSameSubnet(b1: ByteArray, b2: ByteArray, prefixLength: Int): Boolean {
        if (b1.size != b2.size) return false
        val clampedPrefix = prefixLength.coerceIn(0, b1.size * 8)
        val fullBytes = clampedPrefix / 8
        val remainingBits = clampedPrefix % 8

        for (i in 0 until fullBytes) {
            if (b1[i] != b2[i]) return false
        }

        if (remainingBits > 0) {
            val mask = (0xFF shl (8 - remainingBits)) and 0xFF
            if ((b1[fullBytes].toInt() and mask) != (b2[fullBytes].toInt() and mask)) {
                return false
            }
        }

        return true
    }
}
