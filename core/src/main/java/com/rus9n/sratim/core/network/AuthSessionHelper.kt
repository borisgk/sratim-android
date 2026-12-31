package com.rus9n.sratim.core.network

import android.content.Context
import android.util.Log
import com.rus9n.sratim.core.data.Config
import com.rus9n.sratim.core.data.ConfigManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

data class LoginFailureInfo(
    val isRateLimited: Boolean,
    val retryAfterSeconds: Int,
    val message: String
)

sealed class ReauthResult {
    data class Success(val updatedConfig: Config) : ReauthResult()
    data class RateLimited(val retryAfterSeconds: Int, val message: String) : ReauthResult()
    data class Failed(val message: String) : ReauthResult()
}

object AuthSessionHelper {
    private const val TAG = "AuthSessionHelper"
    private const val DEFAULT_RETRY_AFTER_SECONDS = 60
    private const val SILENT_FAILURE_COOLDOWN_MS = 30_000L
    private const val LOGOUT_TIMEOUT_SECONDS = 3L

    private val serverMutexes = ConcurrentHashMap<String, Mutex>()
    private val rateLimitedUntilMs = ConcurrentHashMap<String, Long>()
    private val silentFailureUntilMs = ConcurrentHashMap<String, Long>()
    private val logoutScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun isAuthFailureCode(code: Int): Boolean = code == 401 || code == 302

    fun clearBackoff(serverId: String) {
        if (serverId.isBlank()) return
        rateLimitedUntilMs.remove(serverId)
        silentFailureUntilMs.remove(serverId)
    }

    fun clearAllBackoffs() {
        rateLimitedUntilMs.clear()
        silentFailureUntilMs.clear()
    }

    /**
     * Parses error details from a `POST /api/v1/login` response, handling both 2xx `{success: false}`
     * bodies and non-2xx (`401`, `429`, etc.) JSON `errorBody()` payloads + `Retry-After` headers.
     */
    fun parseLoginFailure(response: Response<LoginResponse>): LoginFailureInfo {
        val code = response.code()
        val parsedBody: LoginResponse? = response.body() ?: run {
            val rawError = try {
                response.errorBody()?.string()
            } catch (_: Exception) {
                null
            }
            if (!rawError.isNullOrBlank()) {
                try {
                    NetworkClient.sharedGson.fromJson(rawError, LoginResponse::class.java)
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }
        }

        if (code == 429) {
            val headerRetry = response.headers()["Retry-After"]?.trim()?.toIntOrNull()
            val retryAfter = when {
                (parsedBody?.retryAfter ?: 0) > 0 -> parsedBody!!.retryAfter!!
                (headerRetry ?: 0) > 0 -> headerRetry!!
                else -> DEFAULT_RETRY_AFTER_SECONDS
            }
            val msg = parsedBody?.error?.takeIf { it.isNotBlank() }
                ?: "Too many failed login attempts. Try again in ${retryAfter}s."
            return LoginFailureInfo(
                isRateLimited = true,
                retryAfterSeconds = retryAfter,
                message = msg
            )
        }

        val serverError = parsedBody?.error?.takeIf { it.isNotBlank() }
        val message = when {
            serverError != null -> serverError
            code == 401 -> "Invalid username or password"
            else -> "Login failed (HTTP $code)"
        }
        return LoginFailureInfo(
            isRateLimited = false,
            retryAfterSeconds = 0,
            message = message
        )
    }

    /**
     * Single-flight silent re-authentication for an expired session token.
     *
     * Concurrent `401` callers for the same server coalesce behind a per-server [Mutex]:
     * if another caller already refreshed the token, the updated [Config] is returned without
     * issuing a duplicate `/api/v1/login` request. Respects server `429` cooldown windows and
     * backs off briefly after failed silent attempts so background retries never trip the server's
     * login rate limiter.
     */
    suspend fun reauthenticate(
        context: Context,
        configManager: ConfigManager,
        failedConfig: Config
    ): ReauthResult {
        val serverKey = failedConfig.id.ifBlank {
            "${failedConfig.serverUrl.trim().lowercase()}|${failedConfig.username.trim().lowercase()}"
        }
        val mutex = serverMutexes.computeIfAbsent(serverKey) { Mutex() }

        return mutex.withLock {
            val now = System.currentTimeMillis()

            // If another coroutine already refreshed this server's token, reuse it immediately.
            val latestConfig = try {
                if (failedConfig.id.isNotBlank()) {
                    configManager.multiServerStateFlow.first().servers.find { it.id == failedConfig.id }
                } else {
                    configManager.configFlow.first().takeIf {
                        it.serverUrl == failedConfig.serverUrl && it.username == failedConfig.username
                    }
                }
            } catch (_: Exception) {
                null
            }

            if (latestConfig != null &&
                latestConfig.token.isNotBlank() &&
                latestConfig.token.trim() != failedConfig.token.trim()
            ) {
                Log.d(TAG, "Reusing freshly rotated token for server ${latestConfig.id}")
                return@withLock ReauthResult.Success(latestConfig)
            }

            val rateUntil = rateLimitedUntilMs[serverKey] ?: 0L
            if (now < rateUntil) {
                val remaining = ((rateUntil - now + 999L) / 1000L).toInt().coerceAtLeast(1)
                return@withLock ReauthResult.RateLimited(
                    retryAfterSeconds = remaining,
                    message = "Too many login attempts. Try again in ${remaining}s."
                )
            }

            val failUntil = silentFailureUntilMs[serverKey] ?: 0L
            if (now < failUntil) {
                return@withLock ReauthResult.Failed(
                    "Session expired. Please check your credentials in Settings."
                )
            }

            val target = latestConfig ?: failedConfig
            if (target.serverUrl.isBlank() || target.username.isBlank() || target.password.isBlank()) {
                return@withLock ReauthResult.Failed("Session expired. Please sign in again in Settings.")
            }

            val loginApi = NetworkClient.createApi(context.applicationContext, target.serverUrl)
                ?: return@withLock ReauthResult.Failed("Invalid server URL")

            try {
                val response = loginApi.login(LoginRequest(target.username, target.password))
                val body = response.body()
                if (response.isSuccessful && body?.success == true && !body.token.isNullOrBlank()) {
                    val newToken = body.token.trim()
                    rateLimitedUntilMs.remove(serverKey)
                    silentFailureUntilMs.remove(serverKey)

                    configManager.updateToken(newToken, target.id.takeIf { it.isNotBlank() })
                    val updated = target.copy(token = newToken)
                    Log.d(TAG, "Silent re-authentication succeeded for ${target.serverUrl}")
                    return@withLock ReauthResult.Success(updated)
                }

                val failure = parseLoginFailure(response)
                if (failure.isRateLimited) {
                    rateLimitedUntilMs[serverKey] = System.currentTimeMillis() + failure.retryAfterSeconds * 1000L
                    Log.w(TAG, "Silent re-authentication rate-limited (${failure.retryAfterSeconds}s)")
                    return@withLock ReauthResult.RateLimited(failure.retryAfterSeconds, failure.message)
                }

                if (response.code() == 401) {
                    silentFailureUntilMs[serverKey] = System.currentTimeMillis() + SILENT_FAILURE_COOLDOWN_MS
                }
                Log.w(TAG, "Silent re-authentication failed: ${failure.message}")
                ReauthResult.Failed(failure.message)
            } catch (e: Exception) {
                Log.w(TAG, "Silent re-authentication network error: ${e.message}")
                ReauthResult.Failed("Re-authentication error: ${e.message}")
            }
        }
    }

    /**
     * Launches [logoutBestEffort] on an application-scoped IO dispatcher so it completes cleanly
     * even if the calling ViewModel is immediately cleared after deleting a server.
     */
    fun logoutBestEffortAsync(context: Context, config: Config) {
        val appContext = context.applicationContext
        logoutScope.launch {
            logoutBestEffort(appContext, config)
        }
    }

    /**
     * Best-effort server-side session revocation (`POST /logout` with `Authorization: Bearer`)
     * invoked when a user deletes a server profile. Uses a short timeout, disables redirects and
     * cookies, does not populate [NetworkClient] caches, and swallows all network/HTTP errors.
     */
    suspend fun logoutBestEffort(context: Context, config: Config) {
        val cleanToken = config.token.trim()
        val host = config.serverUrl.trim()
        if (host.isEmpty() || cleanToken.isEmpty()) return

        withContext(Dispatchers.IO) {
            withTimeoutOrNull(LOGOUT_TIMEOUT_SECONDS.seconds) {
                try {
                    val appContext = context.applicationContext
                    val baseUrl = NetworkClient.getBaseUrl(appContext, host)
                    val expectedOrigin = baseUrl.toHttpUrlOrNull() ?: return@withTimeoutOrNull
                    val bearerHeader = "Bearer $cleanToken"

                    val client = NetworkClient.getSharedOkHttpClient(appContext)
                        .newBuilder()
                        .cookieJar(CookieJar.NO_COOKIES)
                        .followRedirects(false)
                        .followSslRedirects(false)
                        .connectTimeout(LOGOUT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        .readTimeout(LOGOUT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        .writeTimeout(LOGOUT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        .addInterceptor { chain ->
                            val req = chain.request()
                            val sameOrigin = req.url.scheme.equals(expectedOrigin.scheme, ignoreCase = true) &&
                                req.url.host.equals(expectedOrigin.host, ignoreCase = true) &&
                                req.url.port == expectedOrigin.port
                            val next = if (sameOrigin) {
                                req.newBuilder().header("Authorization", bearerHeader).build()
                            } else {
                                req
                            }
                            chain.proceed(next)
                        }
                        .build()

                    val api = Retrofit.Builder()
                        .baseUrl(baseUrl)
                        .client(client)
                        .addConverterFactory(GsonConverterFactory.create(NetworkClient.sharedGson))
                        .build()
                        .create(SratimApi::class.java)

                    val response = api.logout()
                    Log.d(TAG, "Best-effort logout for $host completed with HTTP ${response.code()}")
                } catch (e: Exception) {
                    Log.d(TAG, "Best-effort logout for $host ignored error: ${e.message}")
                }
            }
        }
    }
}
