package com.rus9n.sratim.core.playback

import com.rus9n.sratim.core.network.Episode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchStateTest {

    @Test
    fun classifyWatchState_matchesServerThresholds() {
        // Brief opens <= 10s are unwatched
        assertEquals(WatchState.UNWATCHED, WatchStateUtils.classifyWatchState(0.0, 2700.0))
        assertEquals(WatchState.UNWATCHED, WatchStateUtils.classifyWatchState(8.0, 2700.0))
        assertEquals(WatchState.UNWATCHED, WatchStateUtils.classifyWatchState(10.0, 2700.0))
        assertEquals(WatchState.UNWATCHED, WatchStateUtils.classifyWatchState(-5.0, 2700.0))
        assertEquals(WatchState.UNWATCHED, WatchStateUtils.classifyWatchState(Double.NaN, 2700.0))

        // Mid-playback is in-progress
        assertEquals(WatchState.IN_PROGRESS, WatchStateUtils.classifyWatchState(10.1, 2700.0))
        assertEquals(WatchState.IN_PROGRESS, WatchStateUtils.classifyWatchState(872.0, 2700.0))
        assertEquals(WatchState.IN_PROGRESS, WatchStateUtils.classifyWatchState(2564.0, 2700.0))
        // Unknown duration with > 10s played is still in-progress
        assertEquals(WatchState.IN_PROGRESS, WatchStateUtils.classifyWatchState(120.0, 0.0))

        // >= 95% or within 3s of end is watched
        assertEquals(WatchState.WATCHED, WatchStateUtils.classifyWatchState(2565.0, 2700.0)) // 95.0%
        assertEquals(WatchState.WATCHED, WatchStateUtils.classifyWatchState(2697.0, 2700.0)) // 3s left
        assertEquals(WatchState.WATCHED, WatchStateUtils.classifyWatchState(57.5, 60.0)) // 2.5s left on short clip
    }

    @Test
    fun formatTimestamp_handlesMinutesAndHours() {
        assertEquals("0:00", WatchStateUtils.formatTimestamp(0.0))
        assertEquals("0:00", WatchStateUtils.formatTimestamp(-10.0))
        assertEquals("0:00", WatchStateUtils.formatTimestamp(Double.NaN))
        assertEquals("0:09", WatchStateUtils.formatTimestamp(9.9))
        assertEquals("14:32", WatchStateUtils.formatTimestamp(872.4))
        assertEquals("1:05:03", WatchStateUtils.formatTimestamp(3903.0))
    }

    @Test
    fun formatEpisodeCode_zeroPadsSeasonAndEpisode() {
        assertEquals("S01E03", WatchStateUtils.formatEpisodeCode(1, 3))
        assertEquals("S12E24", WatchStateUtils.formatEpisodeCode(12, 24))
    }

    @Test
    fun findNextEpisode_advancesAcrossSeasonsAndSkipsSpecials() {
        val episodes = listOf(
            Episode(id = 1, season = 0, episode = 1, title = "Special 1"),
            Episode(id = 2, season = 0, episode = 2, title = "Special 2"),
            Episode(id = 10, season = 1, episode = 1, title = "S1E1"),
            Episode(id = 11, season = 1, episode = 2, title = "S1E2"),
            Episode(id = 20, season = 2, episode = 1, title = "S2E1")
        )

        // Same season
        assertEquals(11, WatchStateUtils.findNextEpisode(episodes, 10)?.id)
        // Cross season
        assertEquals(20, WatchStateUtils.findNextEpisode(episodes, 11)?.id)
        // Series finale returns null (never jumps to Season 0 Specials)
        assertNull(WatchStateUtils.findNextEpisode(episodes, 20))
        // Specials stay within Season 0
        assertEquals(2, WatchStateUtils.findNextEpisode(episodes, 1)?.id)
        assertNull(WatchStateUtils.findNextEpisode(episodes, 2))
    }
}
