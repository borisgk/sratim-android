package com.rus9n.sratim.core.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVersionComparatorTest {

    @Test
    fun parseVersion_handlesPrefixesSuffixesAndInvalidStrings() {
        assertEquals(SemVer(1, 10, 0), AppVersionComparator.parseVersion("v1.10.0"))
        assertEquals(SemVer(1, 10, 2), AppVersionComparator.parseVersion("V1.10.2"))
        assertEquals(SemVer(1, 4, 0), AppVersionComparator.parseVersion("1.4.0-debug"))
        assertEquals(SemVer(2, 1, 0), AppVersionComparator.parseVersion("2.1"))
        assertNull(AppVersionComparator.parseVersion(""))
        assertNull(AppVersionComparator.parseVersion("latest"))
        assertNull(AppVersionComparator.parseVersion("1.2.3.4"))
    }

    @Test
    fun isNewerVersion_comparesNumericComponentsProperly() {
        assertTrue(AppVersionComparator.isNewerVersion("v1.10.0", "1.9.9"))
        assertTrue(AppVersionComparator.isNewerVersion("v2.0.0", "1.99.99"))
        assertTrue(AppVersionComparator.isNewerVersion("v1.10.1", "1.10.0-debug"))
        assertFalse(AppVersionComparator.isNewerVersion("v1.10.0", "1.10.0"))
        assertFalse(AppVersionComparator.isNewerVersion("v1.9.5", "1.10.0"))
        assertFalse(AppVersionComparator.isNewerVersion("invalid", "1.10.0"))
    }

    @Test
    fun propagationDelay_enforces30MinuteTvBuffer() {
        val publishedMs = AppVersionComparator.parseIso8601EpochMillis("2027-01-02T12:00:00Z")
        assertNotNull(publishedMs)
        val pub = publishedMs!!

        // 29m59s after publish -> still inside 30-minute delay
        assertFalse(
            AppVersionComparator.isPastPropagationDelay(
                publishedAtMillis = pub,
                nowMillis = pub + (29L * 60_000L) + 59_000L
            )
        )
        // Exactly 30m after publish -> eligible
        assertTrue(
            AppVersionComparator.isPastPropagationDelay(
                publishedAtMillis = pub,
                nowMillis = pub + AppVersionComparator.TV_PROPAGATION_DELAY_MS
            )
        )
        // Missing timestamp -> allowed gracefully
        assertTrue(AppVersionComparator.isPastPropagationDelay(null, pub))
    }

    @Test
    fun snooze_respects12HoursAndOverridesOnNewerVersion() {
        val now = 1_700_000_000_000L
        val snoozedUntil = now + AppVersionComparator.SNOOZE_DURATION_MS

        // Same version inside 12-hour window -> snoozed
        assertTrue(
            AppVersionComparator.isSnoozed(
                versionKey = "v1.10.0",
                snoozedVersion = "v1.10.0",
                snoozedUntilMs = snoozedUntil,
                nowMillis = now + 11L * 60L * 60L * 1000L
            )
        )
        // Same version after 12-hour window expires -> remind again
        assertFalse(
            AppVersionComparator.isSnoozed(
                versionKey = "v1.10.0",
                snoozedVersion = "v1.10.0",
                snoozedUntilMs = snoozedUntil,
                nowMillis = snoozedUntil
            )
        )
        // Newer version published while old version is snoozed -> surface immediately
        assertFalse(
            AppVersionComparator.isSnoozed(
                versionKey = "v1.10.1",
                snoozedVersion = "v1.10.0",
                snoozedUntilMs = snoozedUntil,
                nowMillis = now + 1_000L
            )
        )
    }

    @Test
    fun throttleCheck_enforces60MinuteInterval() {
        val now = 1_700_000_000_000L
        assertFalse(AppVersionComparator.shouldThrottleCheck(0L, now))
        assertTrue(AppVersionComparator.shouldThrottleCheck(now - 59L * 60_000L, now))
        assertFalse(AppVersionComparator.shouldThrottleCheck(now - 60L * 60_000L, now))
    }
}
