package com.rus9n.sratim.core.playback

import com.rus9n.sratim.core.network.Episode
import java.util.Locale
import kotlin.math.floor

enum class WatchState {
    UNWATCHED,
    IN_PROGRESS,
    WATCHED
}

object WatchStateUtils {
    /** Floor below which brief accidental opens are treated as unwatched. */
    const val RESUME_MIN_SECS: Double = 10.0

    /** Completion fraction at or above which an item is considered watched. */
    const val WATCHED_RATIO: Double = 0.95

    /** Margin from end of media within which an item is considered watched. */
    const val WATCHED_END_MARGIN_SECS: Double = 3.0

    /** Near-end Up Next preview triggers within the last 30s or at >= 95% progress. */
    const val UP_NEXT_PREVIEW_REMAINING_SECS: Double = 30.0
    const val UP_NEXT_PREVIEW_RATIO: Double = 0.95

    /** Post-end Up Next auto-play countdown duration in seconds. */
    const val UP_NEXT_COUNTDOWN_SECS: Int = 10

    /** Auto-hide delay for the in-player Resume toast in milliseconds. */
    const val RESUME_TOAST_DURATION_MS: Long = 8_000L

    /**
     * Classifies playback progress matching Sratim server's `classifyWatchState`:
     * - `positionSec <= 10.0` (or non-finite) -> [WatchState.UNWATCHED]
     * - `durationSec > 0` and (`positionSec >= durationSec * 0.95` or `positionSec >= durationSec - 3.0`) -> [WatchState.WATCHED]
     * - otherwise -> [WatchState.IN_PROGRESS]
     */
    fun classifyWatchState(positionSec: Double, durationSec: Double): WatchState {
        if (!positionSec.isFinite() || positionSec <= RESUME_MIN_SECS) {
            return WatchState.UNWATCHED
        }
        if (durationSec.isFinite() && durationSec > 0.0 &&
            (positionSec >= durationSec * WATCHED_RATIO || positionSec >= durationSec - WATCHED_END_MARGIN_SECS)
        ) {
            return WatchState.WATCHED
        }
        return WatchState.IN_PROGRESS
    }

    fun computeProgressPercent(positionSec: Double, durationSec: Double): Float {
        if (!positionSec.isFinite() || !durationSec.isFinite() || positionSec <= 0.0 || durationSec <= 0.0) {
            return 0f
        }
        return ((positionSec / durationSec) * 100.0).toFloat().coerceIn(0f, 100f)
    }

    /**
     * Formats seconds as `M:SS` (or `H:MM:SS` when >= 1 hour), matching server `formatTimestamp`.
     */
    fun formatTimestamp(seconds: Double): String {
        if (!seconds.isFinite() || seconds <= 0.0) return "0:00"
        val totalSecs = floor(seconds).toLong().coerceAtLeast(0L)
        val hours = totalSecs / 3600L
        val mins = (totalSecs % 3600L) / 60L
        val secs = totalSecs % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%d:%02d", mins, secs)
        }
    }

    fun formatEpisodeCode(season: Int, episode: Int): String {
        return String.format(Locale.US, "S%02dE%02d", season.coerceAtLeast(0), episode.coerceAtLeast(0))
    }

    /**
     * Deterministic client-side fallback for resolving the next episode in a show when the server
     * does not supply `next_episode` (e.g. cached show metadata or pre-upgrade servers).
     *
     * Regular seasons (`season > 0`) advance strictly in `(season, episode)` order and never
     * auto-jump into `season == 0` Specials. Specials only advance within `season == 0`.
     */
    fun findNextEpisode(episodes: List<Episode>, currentEpisodeId: Int): Episode? {
        val current = episodes.firstOrNull { it.id == currentEpisodeId } ?: return null
        val ordered = if (current.season == 0) {
            episodes
                .filter { it.season == 0 }
                .sortedWith(compareBy<Episode>({ it.episode }, { it.id }))
        } else {
            episodes
                .filter { it.season > 0 }
                .sortedWith(compareBy<Episode>({ it.season }, { it.episode }, { it.id }))
        }
        val idx = ordered.indexOfFirst { it.id == currentEpisodeId }
        if (idx < 0 || idx + 1 >= ordered.size) return null
        return ordered[idx + 1]
    }
}
