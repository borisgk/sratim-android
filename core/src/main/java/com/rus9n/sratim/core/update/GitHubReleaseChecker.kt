package com.rus9n.sratim.core.update

import android.content.Context
import android.util.Log
import com.google.gson.annotations.SerializedName
import com.rus9n.sratim.core.data.ConfigManager
import com.rus9n.sratim.core.network.NetworkClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.concurrent.TimeUnit

sealed interface ReleaseCheckResult {
    data class UpdateAvailable(
        val versionTag: String,
        val publishedAtMs: Long?
    ) : ReleaseCheckResult

    data object UpToDate : ReleaseCheckResult
    data object Deferred : ReleaseCheckResult
    data class Error(val message: String) : ReleaseCheckResult
}

object GitHubReleaseChecker {
    private const val TAG = "GitHubReleaseChecker"
    private const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/borisgk/sratim-android/releases/latest"

    private data class GitHubReleaseDto(
        @SerializedName("tag_name") val tagName: String? = null,
        @SerializedName("draft") val draft: Boolean = false,
        @SerializedName("prerelease") val prerelease: Boolean = false,
        @SerializedName("published_at") val publishedAt: String? = null
    )

    suspend fun checkLatestRelease(
        context: Context,
        configManager: ConfigManager,
        currentVersionName: String,
        forceManual: Boolean = false,
        propagationDelayMs: Long = AppVersionComparator.TV_PROPAGATION_DELAY_MS,
        nowMs: Long = System.currentTimeMillis()
    ): ReleaseCheckResult = withContext(Dispatchers.IO) {
        val prefs = configManager.getUpdatePrefs()

        // If within the 60-min throttle window on automatic checks, reuse cached release metadata
        // locally so an already-known release can surface once its 30-min delay or 12-hr snooze expires.
        if (!forceManual && AppVersionComparator.shouldThrottleCheck(prefs.lastCheckMs, nowMs)) {
            return@withContext evaluateCandidate(
                candidateTag = prefs.cachedLatestTag,
                publishedAtMs = prefs.cachedPublishedAtMs.takeIf { it > 0L },
                currentVersionName = currentVersionName,
                prefs = prefs,
                forceManual = false,
                propagationDelayMs = propagationDelayMs,
                nowMs = nowMs,
                fallbackWhenNoUpdate = ReleaseCheckResult.Deferred
            )
        }

        val client = NetworkClient.getSharedOkHttpClient(context).newBuilder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()

        val requestBuilder = Request.Builder()
            .url(LATEST_RELEASE_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Sratim-Android/$currentVersionName")

        if (prefs.githubEtag.isNotBlank() && prefs.cachedLatestTag.isNotBlank()) {
            requestBuilder.header("If-None-Match", prefs.githubEtag)
        }

        try {
            client.newCall(requestBuilder.build()).execute().use { response ->
                when (response.code) {
                    304 -> {
                        configManager.recordUpdateCheckTime(nowMs)
                        evaluateCandidate(
                            candidateTag = prefs.cachedLatestTag,
                            publishedAtMs = prefs.cachedPublishedAtMs.takeIf { it > 0L },
                            currentVersionName = currentVersionName,
                            prefs = prefs,
                            forceManual = forceManual,
                            propagationDelayMs = propagationDelayMs,
                            nowMs = nowMs,
                            fallbackWhenNoUpdate = ReleaseCheckResult.UpToDate
                        )
                    }

                    in 200..299 -> {
                        val bodyStr = response.body.string()
                        configManager.recordUpdateCheckTime(nowMs)
                        val dto = try {
                            NetworkClient.sharedGson.fromJson(bodyStr, GitHubReleaseDto::class.java)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to parse GitHub release JSON: ${e.message}")
                            return@withContext ReleaseCheckResult.Error("Invalid release response")
                        }

                        val rawTag = dto?.tagName?.trim().orEmpty()
                        if (dto == null || dto.draft || dto.prerelease || rawTag.isEmpty()) {
                            return@withContext ReleaseCheckResult.UpToDate
                        }

                        val normalizedTag = AppVersionComparator.normalizeTag(rawTag)
                        val publishedAtMs = AppVersionComparator.parseIso8601EpochMillis(dto.publishedAt)
                        val etag = response.header("ETag").orEmpty()
                        configManager.saveGitHubReleaseCache(
                            etag = etag,
                            tagName = normalizedTag,
                            publishedAtMs = publishedAtMs ?: 0L
                        )

                        evaluateCandidate(
                            candidateTag = normalizedTag,
                            publishedAtMs = publishedAtMs,
                            currentVersionName = currentVersionName,
                            prefs = prefs,
                            forceManual = forceManual,
                            propagationDelayMs = propagationDelayMs,
                            nowMs = nowMs,
                            fallbackWhenNoUpdate = ReleaseCheckResult.UpToDate
                        )
                    }

                    else -> {
                        Log.d(TAG, "GitHub release check returned HTTP ${response.code}")
                        ReleaseCheckResult.Error("Update check failed (HTTP ${response.code})")
                    }
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "GitHub release check skipped: ${e.message}")
            ReleaseCheckResult.Error(e.message ?: "Unable to reach update server")
        }
    }

    private fun evaluateCandidate(
        candidateTag: String,
        publishedAtMs: Long?,
        currentVersionName: String,
        prefs: ConfigManager.UpdatePrefs,
        forceManual: Boolean,
        propagationDelayMs: Long,
        nowMs: Long,
        fallbackWhenNoUpdate: ReleaseCheckResult
    ): ReleaseCheckResult {
        if (candidateTag.isBlank()) return fallbackWhenNoUpdate
        if (!AppVersionComparator.isNewerVersion(candidateTag, currentVersionName)) {
            return fallbackWhenNoUpdate
        }

        val normalizedTag = AppVersionComparator.normalizeTag(candidateTag)
        if (!forceManual) {
            if (!AppVersionComparator.isPastPropagationDelay(publishedAtMs, nowMs, propagationDelayMs)) {
                return ReleaseCheckResult.Deferred
            }
            if (AppVersionComparator.isSnoozed(normalizedTag, prefs.snoozedVersion, prefs.snoozedUntilMs, nowMs)) {
                return ReleaseCheckResult.Deferred
            }
        }

        return ReleaseCheckResult.UpdateAvailable(
            versionTag = normalizedTag,
            publishedAtMs = publishedAtMs
        )
    }
}
