package com.rus9n.sratim.core.pairing

import android.content.Context
import com.rus9n.sratim.core.data.Config
import com.rus9n.sratim.core.network.NetworkClient
import com.rus9n.sratim.core.network.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

object LanPairingClient {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val HEX_TOKEN_REGEX = Regex("^[0-9a-fA-F]{32}$")

    data class ParsedPairingTarget(
        val rawUrl: String,
        val host: String,
        val port: Int,
        val token: String
    ) {
        val infoUrl: String
            get() = "http://$host:$port/pair/info?t=$token"

        val submitUrl: String
            get() = "http://$host:$port/pair/submit?t=$token"
    }

    /**
     * Validates a scanned QR payload (`http://<lan-ip>:<port>/pair?t=<32-hex-token>`).
     * Rejects non-HTTP schemes and non-private/non-LAN hosts so credentials are never sent off-LAN.
     */
    fun parsePairingUrl(rawInput: String): Result<ParsedPairingTarget> {
        val trimmed = rawInput.trim()
        val httpUrl = trimmed.toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("Not a valid Sratim TV pairing QR code."))

        if (httpUrl.scheme != "http") {
            return Result.failure(IllegalArgumentException("Invalid pairing QR scheme."))
        }
        if (!NetworkUtils.isPrivateOrLocalNetIpv4(httpUrl.host)) {
            return Result.failure(
                IllegalArgumentException("Pairing QR must point to a local network TV address.")
            )
        }
        if (httpUrl.port !in 1024..65535) {
            return Result.failure(IllegalArgumentException("Invalid pairing port in QR code."))
        }
        if (httpUrl.encodedPath != "/pair") {
            return Result.failure(IllegalArgumentException("Unrecognized pairing QR path."))
        }
        val token = httpUrl.queryParameter("t").orEmpty()
        if (!HEX_TOKEN_REGEX.matches(token)) {
            return Result.failure(IllegalArgumentException("Invalid pairing token in QR code."))
        }

        return Result.success(
            ParsedPairingTarget(
                rawUrl = trimmed,
                host = httpUrl.host,
                port = httpUrl.port,
                token = token
            )
        )
    }

    suspend fun fetchPairingInfo(
        context: Context,
        target: ParsedPairingTarget
    ): Result<PairingInfoResponseDto> = withContext(Dispatchers.IO) {
        try {
            val client = NetworkClient.getSharedOkHttpClient(context).newBuilder()
                .apply { interceptors().clear() }
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .writeTimeout(4, TimeUnit.SECONDS)
                .build()

            val request = Request.Builder()
                .url(target.infoUrl)
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                val bodyStr = response.body.string()
                if (!response.isSuccessful) {
                    val errDto = try {
                        NetworkClient.sharedGson.fromJson(bodyStr, PairingSubmitResponseDto::class.java)
                    } catch (_: Exception) {
                        null
                    }
                    val msg = errDto?.error ?: "TV pairing session expired or rejected (HTTP ${response.code})."
                    return@withContext Result.failure(IllegalStateException(msg))
                }

                val info = NetworkClient.sharedGson.fromJson(bodyStr, PairingInfoResponseDto::class.java)
                if (info == null || !info.ok || info.publicKey.isBlank()) {
                    return@withContext Result.failure(IllegalStateException("Invalid handshake response from TV."))
                }
                Result.success(info)
            }
        } catch (_: Exception) {
            Result.failure(
                IllegalStateException(
                    "Could not reach TV at ${target.host}:${target.port}. Make sure your phone is on the same Wi-Fi network and the QR screen is still open."
                )
            )
        }
    }

    suspend fun pushServersToTv(
        context: Context,
        target: ParsedPairingTarget,
        publicKeyBase64: String,
        servers: List<Config>,
        preferredActiveServerId: String
    ): Result<PairingSubmitResponseDto> = withContext(Dispatchers.IO) {
        if (servers.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Select at least one server to send."))
        }

        try {
            val activeTargetId = servers.firstOrNull { it.id == preferredActiveServerId }?.id
                ?: servers.first().id

            val entries = servers.map { cfg ->
                PairingServerEntryDto(
                    name = cfg.name.trim(),
                    serverUrl = cfg.serverUrl.trim(),
                    username = cfg.username.trim(),
                    password = cfg.password,
                    makeActive = (cfg.id == activeTargetId)
                )
            }

            val plaintextJson = NetworkClient.sharedGson.toJson(
                PairingPlaintextPayloadDto(
                    token = target.token,
                    servers = entries
                )
            )
            val chunks = QrPairingCrypto.encryptPayload(plaintextJson, publicKeyBase64)
            val requestBodyJson = NetworkClient.sharedGson.toJson(PairingEncryptedRequestDto(chunks))

            val client = NetworkClient.getSharedOkHttpClient(context).newBuilder()
                .apply { interceptors().clear() }
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .build()

            val request = Request.Builder()
                .url(target.submitUrl)
                .post(requestBodyJson.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                val bodyStr = response.body.string()
                val parsed = try {
                    NetworkClient.sharedGson.fromJson(bodyStr, PairingSubmitResponseDto::class.java)
                } catch (_: Exception) {
                    null
                }

                if (response.isSuccessful && parsed?.ok == true) {
                    Result.success(parsed)
                } else {
                    val msg = parsed?.error ?: "TV rejected the server configuration (HTTP ${response.code})."
                    Result.failure(IllegalStateException(msg))
                }
            }
        } catch (e: Exception) {
            Result.failure(
                IllegalStateException(
                    e.message?.takeIf { it.isNotBlank() }
                        ?: "Lost connection to TV while verifying server."
                )
            )
        }
    }
}
