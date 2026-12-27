package com.rus9n.sratim.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.util.Log
import com.rus9n.sratim.core.data.Config
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object LanServerDiscovery {
    private const val TAG = "LanServerDiscovery"
    private const val DEFAULT_PORT = 8000
    private const val DEFAULT_USERNAME = "localtv"
    private const val DEFAULT_PASSWORD = "localtv"
    private const val TCP_CONNECT_TIMEOUT_MS = 350
    private const val MAX_CONCURRENT_PROBES = 48

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private data class LocalIpv4Subnet(
        val localIpInt: Int,
        val prefixLength: Int
    )

    /**
     * Scans the device's local IPv4 `/24` subnet(s) on port `8000` for a Sratim server
     * accepting the default `localtv:localtv` credentials, returning the ready-to-save [Config]
     * as soon as the first valid server responds, or `null` if none is found.
     */
    suspend fun discoverFirstServer(
        context: Context,
        onProgress: (checked: Int, total: Int) -> Unit = { _, _ -> }
    ): Config? = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val candidateIps = collectCandidateIps(appContext)
        if (candidateIps.isEmpty()) {
            Log.w(TAG, "No private LAN IPv4 interface detected for scanning")
            return@withContext null
        }

        val total = candidateIps.size
        onProgress(0, total)
        Log.i(TAG, "Scanning $total LAN addresses on port $DEFAULT_PORT...")

        val probeClient = NetworkClient.getSharedOkHttpClient(appContext).newBuilder()
            .apply { interceptors().clear() }
            .connectTimeout(1200, TimeUnit.MILLISECONDS)
            .readTimeout(2000, TimeUnit.MILLISECONDS)
            .writeTimeout(1200, TimeUnit.MILLISECONDS)
            .build()

        val loginPayload = NetworkClient.sharedGson.toJson(
            LoginRequest(username = DEFAULT_USERNAME, password = DEFAULT_PASSWORD)
        )

        val foundDeferred = CompletableDeferred<Config?>()
        val semaphore = Semaphore(MAX_CONCURRENT_PROBES)
        val completedCount = AtomicInteger(0)

        try {
            coroutineScope {
                val jobs = candidateIps.map { ip ->
                    launch {
                        if (foundDeferred.isCompleted) return@launch
                        semaphore.withPermit {
                            if (foundDeferred.isCompleted) return@withPermit
                            val discovered = probeHost(
                                ip = ip,
                                loginPayload = loginPayload,
                                probeClient = probeClient
                            )
                            val done = completedCount.incrementAndGet()
                            onProgress(done, total)
                            if (discovered != null && foundDeferred.complete(discovered)) {
                                Log.i(TAG, "Discovered local Sratim server at $ip:$DEFAULT_PORT")
                            }
                        }
                    }
                }

                launch {
                    jobs.joinAll()
                    foundDeferred.complete(null)
                }

                val result = foundDeferred.await()
                if (result != null) {
                    jobs.forEach { it.cancel() }
                }
                result
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "Error during LAN discovery", e)
            null
        }
    }

    private fun probeHost(
        ip: String,
        loginPayload: String,
        probeClient: okhttp3.OkHttpClient
    ): Config? {
        // Fast raw TCP check first so dead LAN IPs fail in <=350ms without HTTP overhead
        val portOpen = try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, DEFAULT_PORT), TCP_CONNECT_TIMEOUT_MS)
                true
            }
        } catch (_: Exception) {
            false
        }
        if (!portOpen) return null

        // Verify it's actually a Sratim server accepting localtv:localtv
        return try {
            val request = Request.Builder()
                .url("http://$ip:$DEFAULT_PORT/api/v1/login")
                .post(loginPayload.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            probeClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val bodyStr = response.body.string()
                val parsed = NetworkClient.sharedGson.fromJson(bodyStr, LoginResponse::class.java)
                val token = parsed?.token
                if (parsed?.success == true && !token.isNullOrBlank()) {
                    Config(
                        id = UUID.randomUUID().toString(),
                        name = "",
                        serverUrl = ip,
                        username = DEFAULT_USERNAME,
                        password = DEFAULT_PASSWORD,
                        token = token
                    )
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun collectCandidateIps(context: Context): List<String> {
        val subnets = mutableListOf<LocalIpv4Subnet>()

        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                @Suppress("DEPRECATION")
                val networks = cm.allNetworks
                for (network in networks) {
                    val caps = cm.getNetworkCapabilities(network) ?: continue
                    val isLanTransport = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    if (!isLanTransport) continue

                    val lp: LinkProperties = cm.getLinkProperties(network) ?: continue
                    for (la in lp.linkAddresses) {
                        val addr = la.address
                        if (addr is Inet4Address && addr.isSiteLocalAddress && !addr.isLoopbackAddress) {
                            subnets.add(LocalIpv4Subnet(bytesToInt(addr.address), la.prefixLength))
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        if (subnets.isEmpty()) {
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces()
                while (interfaces != null && interfaces.hasMoreElements()) {
                    val nif = interfaces.nextElement()
                    if (!nif.isUp || nif.isLoopback) continue
                    for (ia in nif.interfaceAddresses) {
                        val addr = ia.address
                        if (addr is Inet4Address && addr.isSiteLocalAddress && !addr.isLoopbackAddress) {
                            subnets.add(LocalIpv4Subnet(bytesToInt(addr.address), ia.networkPrefixLength.toInt()))
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        val candidates = LinkedHashSet<String>()
        for (subnet in subnets) {
            // Scan at most a /24 neighborhood around the device's IP (253 hosts) so wide /16 LANs stay instant
            val effectivePrefix = subnet.prefixLength.coerceIn(24, 30)
            val hostBits = 32 - effectivePrefix
            val mask = (-1 shl hostBits)
            val networkBase = subnet.localIpInt and mask
            val broadcast = networkBase or mask.inv()

            for (ipInt in (networkBase + 1) until broadcast) {
                if (ipInt == subnet.localIpInt) continue
                candidates.add(intToIpv4String(ipInt))
            }
        }
        return candidates.toList()
    }

    private fun bytesToInt(bytes: ByteArray): Int {
        return ((bytes[0].toInt() and 0xFF) shl 24) or
            ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or
            (bytes[3].toInt() and 0xFF)
    }

    private fun intToIpv4String(ip: Int): String {
        val b0 = (ip ushr 24) and 0xFF
        val b1 = (ip ushr 16) and 0xFF
        val b2 = (ip ushr 8) and 0xFF
        val b3 = ip and 0xFF
        return "$b0.$b1.$b2.$b3"
    }
}
