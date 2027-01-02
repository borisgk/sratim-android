package com.rus9n.sratim.core.data

import com.rus9n.sratim.core.network.Episode
import com.rus9n.sratim.core.network.Library
import com.rus9n.sratim.core.network.MovieDetail
import com.rus9n.sratim.core.network.ShowDetail
import com.rus9n.sratim.core.playback.WatchState
import com.rus9n.sratim.core.playback.WatchStateUtils
import com.rus9n.sratim.core.viewmodel.AudioTrackInfo
import com.rus9n.sratim.core.viewmodel.LibraryItemUiModel
import com.rus9n.sratim.core.viewmodel.MovieDetailUiModel
import com.rus9n.sratim.core.viewmodel.RecentlyWatchedUiModel
import com.rus9n.sratim.core.viewmodel.ShowDetailUiModel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight, session-scoped in-memory cache enabling instant (`0ms`) UI hydration
 * when navigating across Home, Libraries, Detail screens, and Playback, paired with
 * background stale-while-revalidate refreshes.
 */
object SratimDataCache {
    private const val METADATA_FRESH_TTL_MS = 120_000L // 2 minutes
    private const val DEFAULT_PLAY_TOKEN_TTL_SECONDS = 21_600L // 6 hours
    const val PLAY_TOKEN_REFRESH_BUFFER_MS = 5L * 60_000L // 5 minutes

    data class Timestamped<T>(
        val value: T,
        val updatedAtMs: Long = System.currentTimeMillis()
    ) {
        fun isFresh(ttlMs: Long = METADATA_FRESH_TTL_MS): Boolean {
            return System.currentTimeMillis() - updatedAtMs <= ttlMs
        }
    }

    data class CachedPlayToken(
        val token: String,
        val expiresAtMs: Long
    ) {
        fun isFresh(minRemainingMs: Long = PLAY_TOKEN_REFRESH_BUFFER_MS): Boolean {
            return System.currentTimeMillis() + minRemainingMs < expiresAtMs
        }
    }

    @Volatile
    private var activeSessionKey: String = ""

    @Volatile
    private var libraries: List<Library>? = null

    @Volatile
    private var recentlyWatched: List<RecentlyWatchedUiModel>? = null

    private val recentlyWatchedDirty = AtomicBoolean(false)

    private val libraryItems = ConcurrentHashMap<Int, List<LibraryItemUiModel>>()
    private val movieUiModels = ConcurrentHashMap<Int, MovieDetailUiModel>()
    private val showUiModels = ConcurrentHashMap<Int, ShowDetailUiModel>()

    private val rawMovieDetails = ConcurrentHashMap<Int, Timestamped<MovieDetail>>()
    private val rawShowDetails = ConcurrentHashMap<Int, Timestamped<ShowDetail>>()
    private val rawEpisodeDetails = ConcurrentHashMap<Int, Timestamped<Episode>>()

    @Volatile
    var serverSupportsEpisodeEndpoint: Boolean = true

    private val movieAudioTracks = ConcurrentHashMap<Int, List<AudioTrackInfo>>()
    private val episodeAudioTracks = ConcurrentHashMap<Int, List<AudioTrackInfo>>()

    private val movieResumePositionsSec = ConcurrentHashMap<Int, Double>()
    private val episodeResumePositionsSec = ConcurrentHashMap<Int, Double>()
    private val movieDurationsSec = ConcurrentHashMap<Int, Double>()
    private val episodeDurationsSec = ConcurrentHashMap<Int, Double>()

    private val lastWatchedSeasonByShow = ConcurrentHashMap<Int, Int>()
    private val lastWatchedEpisodeByShow = ConcurrentHashMap<Int, Int>()
    private val dirtyShowIds = ConcurrentHashMap.newKeySet<Int>()
    private val dirtyMovieIds = ConcurrentHashMap.newKeySet<Int>()

    private val moviePlayTokens = ConcurrentHashMap<Int, CachedPlayToken>()
    private val episodePlayTokens = ConcurrentHashMap<Int, CachedPlayToken>()

    fun ensureSession(config: Config) {
        val key = "${config.id}|${config.serverUrl.trim()}|${config.username.trim()}"
        if (activeSessionKey != key) {
            synchronized(this) {
                if (activeSessionKey != key) {
                    clearAll()
                    activeSessionKey = key
                }
            }
        }
    }

    fun clearAll() {
        libraries = null
        recentlyWatched = null
        recentlyWatchedDirty.set(false)
        serverSupportsEpisodeEndpoint = true
        libraryItems.clear()
        movieUiModels.clear()
        showUiModels.clear()
        rawMovieDetails.clear()
        rawShowDetails.clear()
        rawEpisodeDetails.clear()
        movieAudioTracks.clear()
        episodeAudioTracks.clear()
        movieResumePositionsSec.clear()
        episodeResumePositionsSec.clear()
        movieDurationsSec.clear()
        episodeDurationsSec.clear()
        lastWatchedSeasonByShow.clear()
        lastWatchedEpisodeByShow.clear()
        dirtyShowIds.clear()
        dirtyMovieIds.clear()
        moviePlayTokens.clear()
        episodePlayTokens.clear()
    }

    fun getLibraries(): List<Library>? = libraries

    fun putLibraries(items: List<Library>) {
        libraries = items
    }

    fun getRecentlyWatched(): List<RecentlyWatchedUiModel>? = recentlyWatched

    fun putRecentlyWatched(items: List<RecentlyWatchedUiModel>) {
        recentlyWatched = items
        recentlyWatchedDirty.set(false)
        for (item in items) {
            if (item.positionSeconds > 0.0) {
                if (item.type == "movie") {
                    movieResumePositionsSec[item.id] = item.positionSeconds
                } else if (item.type == "episode") {
                    episodeResumePositionsSec[item.id] = item.positionSeconds
                }
            }
        }
    }

    fun consumeRecentlyWatchedDirty(): Boolean = recentlyWatchedDirty.getAndSet(false)

    fun getLibraryItems(libraryId: Int): List<LibraryItemUiModel>? = libraryItems[libraryId]

    fun putLibraryItems(libraryId: Int, items: List<LibraryItemUiModel>) {
        libraryItems[libraryId] = items
    }

    fun getMovieUiModel(movieId: Int): MovieDetailUiModel? = movieUiModels[movieId]

    fun putMovieDetail(movieId: Int, raw: MovieDetail, uiModel: MovieDetailUiModel) {
        rawMovieDetails[movieId] = Timestamped(raw)
        movieUiModels[movieId] = uiModel
        val pos = raw.resumePosition ?: raw.position
        if (pos != null && pos >= 0.0) {
            movieResumePositionsSec[movieId] = pos
        }
        val dur = effectiveMovieDurationSec(raw)
        if (dur > 0.0) {
            movieDurationsSec[movieId] = dur
        }
    }

    fun getFreshRawMovieDetail(movieId: Int): MovieDetail? {
        return rawMovieDetails[movieId]?.takeIf { it.isFresh() }?.value
    }

    fun putRawMovieDetail(movieId: Int, raw: MovieDetail) {
        rawMovieDetails[movieId] = Timestamped(raw)
        val pos = raw.resumePosition ?: raw.position
        if (pos != null && pos >= 0.0) {
            movieResumePositionsSec[movieId] = pos
        }
        val dur = effectiveMovieDurationSec(raw)
        if (dur > 0.0) {
            movieDurationsSec[movieId] = dur
        }
    }

    fun getShowUiModel(showId: Int): ShowDetailUiModel? = showUiModels[showId]

    fun putShowDetail(showId: Int, raw: ShowDetail, uiModel: ShowDetailUiModel) {
        rawShowDetails[showId] = Timestamped(raw)
        showUiModels[showId] = uiModel
        raw.episodes?.forEach { ep ->
            val pos = ep.resumePosition ?: ep.position
            if (pos != null && pos >= 0.0) {
                episodeResumePositionsSec[ep.id] = pos
            }
            val dur = effectiveEpisodeDurationSec(ep)
            if (dur > 0.0) {
                episodeDurationsSec[ep.id] = dur
            }
        }
    }

    fun getFreshRawShowDetail(showId: Int): ShowDetail? {
        return rawShowDetails[showId]?.takeIf { it.isFresh() }?.value
    }

    fun getAnyRawShowDetail(showId: Int): ShowDetail? {
        return rawShowDetails[showId]?.value
    }

    fun putRawShowDetail(showId: Int, raw: ShowDetail) {
        rawShowDetails[showId] = Timestamped(raw)
        raw.episodes?.forEach { ep ->
            val pos = ep.resumePosition ?: ep.position
            if (pos != null && pos >= 0.0) {
                episodeResumePositionsSec[ep.id] = pos
            }
            val dur = effectiveEpisodeDurationSec(ep)
            if (dur > 0.0) {
                episodeDurationsSec[ep.id] = dur
            }
        }
    }

    fun getFreshRawEpisodeDetail(episodeId: Int): Episode? {
        return rawEpisodeDetails[episodeId]?.takeIf { it.isFresh() }?.value
    }

    fun putRawEpisodeDetail(episodeId: Int, raw: Episode) {
        rawEpisodeDetails[episodeId] = Timestamped(raw)
        val pos = raw.resumePosition ?: raw.position
        if (pos != null && pos >= 0.0) {
            episodeResumePositionsSec[episodeId] = pos
        }
        val dur = effectiveEpisodeDurationSec(raw)
        if (dur > 0.0) {
            episodeDurationsSec[episodeId] = dur
        }
    }

    fun getMovieAudioTracks(movieId: Int): List<AudioTrackInfo>? = movieAudioTracks[movieId]

    fun putMovieAudioTracks(movieId: Int, tracks: List<AudioTrackInfo>) {
        movieAudioTracks[movieId] = tracks
    }

    fun getEpisodeAudioTracks(episodeId: Int): List<AudioTrackInfo>? = episodeAudioTracks[episodeId]

    fun putEpisodeAudioTracks(episodeId: Int, tracks: List<AudioTrackInfo>) {
        episodeAudioTracks[episodeId] = tracks
    }

    fun getMovieResumePositionSec(movieId: Int): Double? = movieResumePositionsSec[movieId]

    fun getEpisodeResumePositionSec(episodeId: Int): Double? = episodeResumePositionsSec[episodeId]

    fun getMovieDurationSec(movieId: Int): Double? = movieDurationsSec[movieId]

    fun getEpisodeDurationSec(episodeId: Int): Double? = episodeDurationsSec[episodeId]

    fun recordLastWatchedEpisode(showId: Int, season: Int, episodeId: Int) {
        if (showId <= 0) return
        if (season >= 0) {
            lastWatchedSeasonByShow[showId] = season
        }
        if (episodeId > 0) {
            lastWatchedEpisodeByShow[showId] = episodeId
        }
        dirtyShowIds.add(showId)
    }

    fun getLastWatchedSeason(showId: Int): Int? = lastWatchedSeasonByShow[showId]

    fun getLastWatchedEpisode(showId: Int): Int? = lastWatchedEpisodeByShow[showId]

    fun consumeShowDirty(showId: Int): Boolean = dirtyShowIds.remove(showId)

    fun consumeMovieDirty(movieId: Int): Boolean = dirtyMovieIds.remove(movieId)

    private fun effectiveMovieDurationSec(movie: MovieDetail): Double {
        return when {
            movie.durationSec != null && movie.durationSec > 0.0 -> movie.durationSec
            (movie.runtime ?: movie.duration ?: 0) > 0 -> (movie.runtime ?: movie.duration ?: 0) * 60.0
            else -> 0.0
        }
    }

    private fun effectiveEpisodeDurationSec(ep: Episode): Double {
        return when {
            ep.durationSec != null && ep.durationSec > 0.0 -> ep.durationSec
            (ep.runtime ?: ep.duration ?: 0) > 0 -> (ep.runtime ?: ep.duration ?: 0) * 60.0
            else -> 0.0
        }
    }

    fun putMoviePlayToken(movieId: Int, token: String?, expiresInSeconds: Long?) {
        val clean = token?.trim()
        if (clean.isNullOrEmpty()) return
        val ttlSec = expiresInSeconds?.takeIf { it > 0L } ?: DEFAULT_PLAY_TOKEN_TTL_SECONDS
        moviePlayTokens[movieId] = CachedPlayToken(
            token = clean,
            expiresAtMs = System.currentTimeMillis() + ttlSec * 1000L
        )
    }

    fun getFreshMoviePlayToken(
        movieId: Int,
        minRemainingMs: Long = PLAY_TOKEN_REFRESH_BUFFER_MS
    ): String? {
        return moviePlayTokens[movieId]?.takeIf { it.isFresh(minRemainingMs) }?.token
    }

    fun invalidateMoviePlayToken(movieId: Int) {
        moviePlayTokens.remove(movieId)
    }

    fun putEpisodePlayToken(episodeId: Int, token: String?, expiresInSeconds: Long?) {
        val clean = token?.trim()
        if (clean.isNullOrEmpty()) return
        val ttlSec = expiresInSeconds?.takeIf { it > 0L } ?: DEFAULT_PLAY_TOKEN_TTL_SECONDS
        episodePlayTokens[episodeId] = CachedPlayToken(
            token = clean,
            expiresAtMs = System.currentTimeMillis() + ttlSec * 1000L
        )
    }

    fun getFreshEpisodePlayToken(
        episodeId: Int,
        minRemainingMs: Long = PLAY_TOKEN_REFRESH_BUFFER_MS
    ): String? {
        return episodePlayTokens[episodeId]?.takeIf { it.isFresh(minRemainingMs) }?.token
    }

    fun invalidateEpisodePlayToken(episodeId: Int) {
        episodePlayTokens.remove(episodeId)
    }

    fun recordWatchProgress(
        movieId: Int = -1,
        episodeId: Int = -1,
        showId: Int = -1,
        positionSec: Double,
        durationSec: Double
    ) {
        if (movieId != -1) {
            movieResumePositionsSec[movieId] = positionSec
            if (durationSec > 0.0) {
                movieDurationsSec[movieId] = durationSec
            }
            rawMovieDetails[movieId]?.let { entry ->
                val effectiveDur = if (durationSec > 0.0) durationSec else (entry.value.durationSec ?: 0.0)
                rawMovieDetails[movieId] = Timestamped(
                    entry.value.copy(
                        resumePosition = positionSec,
                        position = positionSec,
                        durationSec = if (effectiveDur > 0.0) effectiveDur else entry.value.durationSec
                    ),
                    entry.updatedAtMs
                )
            }
            dirtyMovieIds.add(movieId)
        } else if (episodeId != -1) {
            episodeResumePositionsSec[episodeId] = positionSec
            if (durationSec > 0.0) {
                episodeDurationsSec[episodeId] = durationSec
            }
            val effectiveDur = if (durationSec > 0.0) durationSec else (episodeDurationsSec[episodeId] ?: 0.0)
            val pct = WatchStateUtils.computeProgressPercent(positionSec, effectiveDur).toDouble()
            val watched = WatchStateUtils.classifyWatchState(positionSec, effectiveDur) == WatchState.WATCHED

            rawEpisodeDetails[episodeId]?.let { entry ->
                rawEpisodeDetails[episodeId] = Timestamped(
                    entry.value.copy(
                        resumePosition = positionSec,
                        position = positionSec,
                        durationSec = if (effectiveDur > 0.0) effectiveDur else entry.value.durationSec,
                        progressPercent = pct,
                        watched = watched
                    ),
                    entry.updatedAtMs
                )
            }

            if (showId > 0) {
                rawShowDetails[showId]?.let { entry ->
                    val updatedEpisodes = entry.value.episodes?.map { ep ->
                        if (ep.id == episodeId) {
                            ep.copy(
                                resumePosition = positionSec,
                                position = positionSec,
                                durationSec = if (effectiveDur > 0.0) effectiveDur else ep.durationSec,
                                progressPercent = pct,
                                watched = watched
                            )
                        } else {
                            ep
                        }
                    }
                    rawShowDetails[showId] = Timestamped(
                        entry.value.copy(episodes = updatedEpisodes),
                        entry.updatedAtMs
                    )
                }
                dirtyShowIds.add(showId)
            }
        }

        // Update in-memory recentlyWatched progress immediately and mark dirty for silent refresh
        recentlyWatched?.let { currentList ->
            val targetType = if (movieId != -1) "movie" else "episode"
            val targetId = if (movieId != -1) movieId else episodeId
            val idx = currentList.indexOfFirst { it.type == targetType && it.id == targetId }
            if (idx != -1) {
                val existing = currentList[idx]
                val effectiveDur = if (durationSec > 0.0) durationSec else existing.durationSeconds
                val pct = if (effectiveDur > 0.0) {
                    ((positionSec / effectiveDur) * 100.0).toFloat().coerceIn(0f, 100f)
                } else existing.progressPercent
                val updatedItem = existing.copy(
                    positionSeconds = positionSec,
                    durationSeconds = effectiveDur,
                    progressPercent = pct
                )
                val reordered = buildList(currentList.size) {
                    add(updatedItem)
                    currentList.forEachIndexed { i, item ->
                        if (i != idx) add(item)
                    }
                }
                recentlyWatched = reordered
            }
        }
        recentlyWatchedDirty.set(true)
    }
}
