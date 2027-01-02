package com.rus9n.sratim.core.update

import java.time.Instant

data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int
) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        return patch.compareTo(other.patch)
    }

    override fun toString(): String = "v$major.$minor.$patch"
}

object AppVersionComparator {
    const val CHECK_INTERVAL_MS: Long = 60L * 60L * 1000L // 60 minutes
    const val SNOOZE_DURATION_MS: Long = 12L * 60L * 60L * 1000L // 12 hours
    const val TV_PROPAGATION_DELAY_MS: Long = 30L * 60L * 1000L // 30 minutes

    /**
     * Parses a version string like `v1.10.0`, `1.10.0`, or `1.10.0-debug` into a [SemVer].
     * Returns `null` if the string cannot be parsed as a valid numeric version.
     */
    fun parseVersion(raw: String?): SemVer? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
            .trim()
        if (cleaned.isEmpty()) return null

        val parts = cleaned.split('.')
        if (parts.size < 2 || parts.size > 3) return null

        val major = parts[0].toIntOrNull() ?: return null
        val minor = parts[1].toIntOrNull() ?: return null
        val patch = if (parts.size == 3) parts[2].toIntOrNull() ?: return null else 0
        if (major < 0 || minor < 0 || patch < 0) return null
        return SemVer(major, minor, patch)
    }

    fun normalizeTag(raw: String): String {
        return parseVersion(raw)?.toString() ?: raw.trim()
    }

    fun isNewerVersion(remoteVersion: String?, currentVersion: String?): Boolean {
        val remote = parseVersion(remoteVersion) ?: return false
        val current = parseVersion(currentVersion) ?: return false
        return remote > current
    }

    fun parseIso8601EpochMillis(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        return try {
            Instant.parse(iso.trim()).toEpochMilli()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Returns `true` when enough time has elapsed since [publishedAtMillis] for Google Play
     * processing/rollout to catch up with the GitHub Release.
     */
    fun isPastPropagationDelay(
        publishedAtMillis: Long?,
        nowMillis: Long,
        delayMillis: Long = TV_PROPAGATION_DELAY_MS
    ): Boolean {
        if (publishedAtMillis == null || publishedAtMillis <= 0L) return true
        return (nowMillis - publishedAtMillis) >= delayMillis
    }

    /**
     * Returns `true` when [versionKey] matches the currently snoozed version and the snooze window
     * has not yet expired. A newer version with a different [versionKey] bypasses the snooze.
     */
    fun isSnoozed(
        versionKey: String,
        snoozedVersion: String?,
        snoozedUntilMs: Long,
        nowMillis: Long
    ): Boolean {
        if (versionKey.isBlank() || snoozedVersion.isNullOrBlank()) return false
        if (snoozedUntilMs <= nowMillis) return false
        return snoozedVersion == versionKey
    }

    fun shouldThrottleCheck(
        lastCheckMs: Long,
        nowMillis: Long,
        intervalMs: Long = CHECK_INTERVAL_MS
    ): Boolean {
        if (lastCheckMs <= 0L) return false
        val elapsed = nowMillis - lastCheckMs
        return elapsed in 0L until intervalMs
    }
}
