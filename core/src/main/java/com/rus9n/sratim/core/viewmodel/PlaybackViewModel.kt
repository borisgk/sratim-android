package com.rus9n.sratim.core.viewmodel

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rus9n.sratim.core.data.Config
import com.rus9n.sratim.core.data.ConfigManager
import com.rus9n.sratim.core.data.SratimDataCache
import com.rus9n.sratim.core.network.AudioTrackDto
import com.rus9n.sratim.core.network.AuthSessionHelper
import com.rus9n.sratim.core.network.Episode
import com.rus9n.sratim.core.network.NetworkClient
import com.rus9n.sratim.core.network.NextEpisodeDto
import com.rus9n.sratim.core.network.ReauthResult
import com.rus9n.sratim.core.network.SratimApi
import com.rus9n.sratim.core.network.WatchEventRequest
import com.rus9n.sratim.core.playback.WatchState
import com.rus9n.sratim.core.playback.WatchStateUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AudioTrackInfo(
    val id: Int,
    val label: String,
    val codec: String? = null
)

data class NextEpisodeUiModel(
    val id: Int,
    val season: Int,
    val episode: Int,
    val title: String,
    val stillUrl: String = ""
) {
    val episodeCode: String
        get() = WatchStateUtils.formatEpisodeCode(season, episode)
}

data class PlaybackUiState(
    val baseStreamUrl: String? = null,
    val videoUrl: String? = null,
    val bearerToken: String? = null,
    val serverBaseUrl: String? = null,
    val playToken: String? = null,
    val fileSize: Long = 0L,
    val durationUs: Long = 0L,
    val resumePositionMs: Long = 0L,
    val resumedFromLabel: String? = null,
    val showResumeToast: Boolean = false,
    val audioTracks: List<AudioTrackInfo> = emptyList(),
    val selectedAudioTrackId: Int = -1,
    val currentEpisodeId: Int = -1,
    val currentSeason: Int? = null,
    val currentEpisodeTitle: String? = null,
    val nextEpisode: NextEpisodeUiModel? = null,
    val autoPlayNextEnabled: Boolean = true,
    val upNextDismissed: Boolean = false,
    val streamReloadNonce: Int = 0,
    val error: String? = null,
    val isLoading: Boolean = false
)

class PlaybackViewModel(
    private val application: Application,
    private val configManager: ConfigManager,
    private val movieId: Int = -1,
    showId: Int = -1,
    episodeId: Int = -1,
    initialStartFromBeginning: Boolean = false
) : AndroidViewModel(application) {

    private data class PlayerPageMetadata(
        val durationSec: Double? = null,
        val startPositionSec: Double? = null,
        val audioTracks: List<AudioTrackDto>? = null
    )

    private data class PlayTokenFetchResult(
        val config: Config,
        val playToken: String? = null,
        val errorMessage: String? = null
    )

    private val _uiState = MutableStateFlow(
        PlaybackUiState(currentEpisodeId = episodeId)
    )
    val uiState: StateFlow<PlaybackUiState> = _uiState.asStateFlow()

    @Volatile
    private var currentShowId: Int = showId

    @Volatile
    private var currentEpisodeId: Int = episodeId

    @Volatile
    private var explicitAudioTrackId: Int? = null

    @Volatile
    private var preferredAudioLabel: String? = null

    @Volatile
    private var streamRefreshInFlight: Boolean = false

    @Volatile
    private var hasAttemptedStreamRefreshSinceReady: Boolean = false

    private var prepareJob: Job? = null

    init {
        viewModelScope.launch {
            configManager.autoPlayNextFlow.collect { enabled ->
                _uiState.update { it.copy(autoPlayNextEnabled = enabled) }
            }
        }
        preparePlayback(startFromBeginning = initialStartFromBeginning)
    }

    private fun preparePlayback(startFromBeginning: Boolean) {
        prepareJob?.cancel()
        prepareJob = viewModelScope.launch {
            val targetEpisodeId = currentEpisodeId
            val currentAutoPlay = _uiState.value.autoPlayNextEnabled
            explicitAudioTrackId = null
            hasAttemptedStreamRefreshSinceReady = false
            lastReportedEvent = null
            lastReportedPositionSec = -100.0
            lastReportedTimeMs = 0L

            _uiState.update {
                it.copy(
                    isLoading = true,
                    error = null,
                    showResumeToast = false,
                    resumedFromLabel = null,
                    upNextDismissed = false,
                    currentEpisodeId = targetEpisodeId
                )
            }

            val initialConfig = withContext(Dispatchers.IO) { configManager.configFlow.first() }
            if (!initialConfig.isValid) {
                _uiState.value = PlaybackUiState(
                    error = "Not configured",
                    isLoading = false,
                    autoPlayNextEnabled = currentAutoPlay
                )
                return@launch
            }

            SratimDataCache.ensureSession(initialConfig)

            try {
                val preparedState = withContext(Dispatchers.IO) {
                    var activeConfig = initialConfig
                    var api = NetworkClient.createApi(application, activeConfig.serverUrl, activeConfig.token)
                        ?: return@withContext PlaybackUiState(
                            error = "Failed to create API",
                            isLoading = false,
                            autoPlayNextEnabled = currentAutoPlay
                        )

                    val serverBaseUrl = NetworkClient.getBaseUrl(application, activeConfig.serverUrl)

                    var baseStreamUrl = ""
                    var fileSize = 0L
                    var durationUs = 0L
                    var resumeSec: Double? = null
                    var rawAudioTracks: List<AudioTrackDto>? = null
                    var playerPageMetadata: PlayerPageMetadata? = null
                    var resolvedSeason: Int? = null
                    var resolvedEpisodeTitle: String? = null
                    var nextEpisodeUi: NextEpisodeUiModel? = null

                    if (movieId != -1) {
                        var movie = SratimDataCache.getFreshRawMovieDetail(movieId)
                        if (movie == null) {
                            var response = api.getMovieDetails(movieId)
                            if (AuthSessionHelper.isAuthFailureCode(response.code())) {
                                when (val reauth = AuthSessionHelper.reauthenticate(application, configManager, activeConfig)) {
                                    is ReauthResult.Success -> {
                                        activeConfig = reauth.updatedConfig
                                        api = NetworkClient.createApi(application, activeConfig.serverUrl, activeConfig.token) ?: api
                                        response = api.getMovieDetails(movieId)
                                    }
                                    is ReauthResult.RateLimited -> {
                                        return@withContext PlaybackUiState(
                                            error = reauth.message,
                                            isLoading = false,
                                            autoPlayNextEnabled = currentAutoPlay
                                        )
                                    }
                                    is ReauthResult.Failed -> {
                                        return@withContext PlaybackUiState(
                                            error = reauth.message,
                                            isLoading = false,
                                            autoPlayNextEnabled = currentAutoPlay
                                        )
                                    }
                                }
                            }
                            if (response.isSuccessful) {
                                val body = response.body()
                                SratimDataCache.putMoviePlayToken(movieId, body?.playToken, body?.playTokenExpiresIn)
                                movie = body?.movie?.also { SratimDataCache.putRawMovieDetail(movieId, it) }
                            } else {
                                Log.e(TAG, "API Error: ${response.code()} ${response.message()}")
                            }
                        }
                        if (movie != null) {
                            baseStreamUrl = "${serverBaseUrl}stream?id=$movieId"
                            fileSize = movie.fileSize ?: movie.filesize ?: 0L
                            durationUs = when {
                                movie.durationSec != null && movie.durationSec > 0.0 ->
                                    (movie.durationSec * 1_000_000.0).toLong()
                                else -> {
                                    val runtimeMins = movie.runtime ?: movie.duration ?: 0
                                    runtimeMins.toLong() * 60 * 1_000_000L
                                }
                            }
                            resumeSec = SratimDataCache.getMovieResumePositionSec(movieId)
                                ?: movie.resumePosition
                                ?: movie.position
                            rawAudioTracks = movie.audioTracks
                        }
                    } else if (targetEpisodeId != -1) {
                        baseStreamUrl = "${serverBaseUrl}stream?episode_id=$targetEpisodeId"

                        val cachedShow = if (currentShowId > 0) {
                            SratimDataCache.getAnyRawShowDetail(currentShowId)
                        } else {
                            null
                        }
                        val cachedShowEpisode = cachedShow?.episodes?.find { it.id == targetEpisodeId }
                        var episode = SratimDataCache.getFreshRawEpisodeDetail(targetEpisodeId)

                        // Fetch /api/v1/episode when not cached or missing duration/audio tracks
                        val needsEpisodeProbe = episode == null && (
                            cachedShowEpisode == null ||
                                ((cachedShowEpisode.durationSec ?: 0.0) <= 0.0 && (cachedShowEpisode.runtime ?: cachedShowEpisode.duration ?: 0) <= 0) ||
                                (cachedShowEpisode.audioTracks == null && SratimDataCache.getEpisodeAudioTracks(targetEpisodeId) == null)
                            )

                        if (needsEpisodeProbe && SratimDataCache.serverSupportsEpisodeEndpoint) {
                            try {
                                var epResponse = api.getEpisodeDetails(targetEpisodeId)
                                if (AuthSessionHelper.isAuthFailureCode(epResponse.code())) {
                                    when (val reauth = AuthSessionHelper.reauthenticate(application, configManager, activeConfig)) {
                                        is ReauthResult.Success -> {
                                            activeConfig = reauth.updatedConfig
                                            api = NetworkClient.createApi(application, activeConfig.serverUrl, activeConfig.token) ?: api
                                            epResponse = api.getEpisodeDetails(targetEpisodeId)
                                        }
                                        is ReauthResult.RateLimited -> {
                                            return@withContext PlaybackUiState(
                                                error = reauth.message,
                                                isLoading = false,
                                                autoPlayNextEnabled = currentAutoPlay
                                            )
                                        }
                                        is ReauthResult.Failed -> {
                                            return@withContext PlaybackUiState(
                                                error = reauth.message,
                                                isLoading = false,
                                                autoPlayNextEnabled = currentAutoPlay
                                            )
                                        }
                                    }
                                }
                                if (epResponse.isSuccessful) {
                                    val epBody = epResponse.body()
                                    SratimDataCache.putEpisodePlayToken(targetEpisodeId, epBody?.playToken, epBody?.playTokenExpiresIn)
                                    epBody?.episode?.let { fetched ->
                                        SratimDataCache.putRawEpisodeDetail(targetEpisodeId, fetched)
                                        episode = fetched
                                    }
                                } else if (epResponse.code() == 404) {
                                    SratimDataCache.serverSupportsEpisodeEndpoint = false
                                }
                            } catch (e: Exception) {
                                Log.d(TAG, "Single-episode endpoint unavailable: ${e.message}")
                            }
                        }

                        val effectiveEp = episode ?: cachedShowEpisode
                        if (effectiveEp != null) {
                            if (currentShowId <= 0 && (effectiveEp.showId ?: 0) > 0) {
                                currentShowId = effectiveEp.showId!!
                            }
                            resolvedSeason = effectiveEp.season
                            resolvedEpisodeTitle = buildEpisodeDisplayTitle(effectiveEp)

                            // Record last watched season/episode immediately for Issue #15
                            if (currentShowId > 0) {
                                SratimDataCache.recordLastWatchedEpisode(
                                    showId = currentShowId,
                                    season = effectiveEp.season,
                                    episodeId = targetEpisodeId
                                )
                            }

                            fileSize = effectiveEp.fileSize ?: effectiveEp.filesize
                                ?: cachedShowEpisode?.fileSize ?: cachedShowEpisode?.filesize ?: 0L
                            durationUs = when {
                                effectiveEp.durationSec != null && effectiveEp.durationSec > 0.0 ->
                                    (effectiveEp.durationSec * 1_000_000.0).toLong()
                                else -> {
                                    val runtimeMins = effectiveEp.runtime ?: effectiveEp.duration
                                        ?: cachedShowEpisode?.runtime ?: cachedShowEpisode?.duration ?: 0
                                    runtimeMins.toLong() * 60 * 1_000_000L
                                }
                            }
                            resumeSec = SratimDataCache.getEpisodeResumePositionSec(targetEpisodeId)
                                ?: effectiveEp.resumePosition
                                ?: effectiveEp.position
                                ?: cachedShowEpisode?.resumePosition
                                ?: cachedShowEpisode?.position
                            rawAudioTracks = effectiveEp.audioTracks ?: cachedShowEpisode?.audioTracks

                            // Resolve Up Next: prefer server-supplied next_episode, fall back to cached show episodes
                            nextEpisodeUi = effectiveEp.nextEpisode?.let { dto ->
                                mapNextEpisodeDto(dto, serverBaseUrl)
                            } ?: cachedShow?.episodes?.let { allEps ->
                                WatchStateUtils.findNextEpisode(allEps, targetEpisodeId)?.let { nextEp ->
                                    mapEpisodeToNextUi(nextEp, serverBaseUrl)
                                }
                            }
                        }

                        // Single-episode /player fallback: probes ONLY this 1 episode on pre-upgrade servers
                        if (durationUs <= 0L || (rawAudioTracks == null && SratimDataCache.getEpisodeAudioTracks(targetEpisodeId) == null)) {
                            playerPageMetadata = fetchPlayerPageMetadata(api, targetEpisodeId)
                            if (durationUs <= 0L && playerPageMetadata?.durationSec != null && playerPageMetadata.durationSec > 0.0) {
                                durationUs = (playerPageMetadata.durationSec * 1_000_000.0).toLong()
                            }
                            if ((resumeSec == null || resumeSec <= 0.0) && playerPageMetadata?.startPositionSec != null && playerPageMetadata.startPositionSec > 0.0) {
                                resumeSec = playerPageMetadata.startPositionSec
                            }
                            if (rawAudioTracks == null && playerPageMetadata?.audioTracks != null) {
                                rawAudioTracks = playerPageMetadata.audioTracks
                            }
                        }
                    }

                    if (baseStreamUrl.isEmpty()) {
                        return@withContext PlaybackUiState(
                            error = "Failed to load media metadata (Server Error 502?)",
                            isLoading = false,
                            autoPlayNextEnabled = currentAutoPlay
                        )
                    }

                    // Ensure we have a fresh scoped play_token
                    val tokenResult = ensureFreshPlayToken(activeConfig, targetEpisodeId, forceRefresh = false)
                    activeConfig = tokenResult.config
                    api = NetworkClient.createApi(application, activeConfig.serverUrl, activeConfig.token) ?: api
                    val playToken = tokenResult.playToken

                    // Ensure synthetic byte-to-time mapping works for seeking even if file_size wasn't cached yet
                    if (fileSize <= 0L && durationUs > 0L) {
                        fileSize = (durationUs / 1_000_000L).coerceAtLeast(1L) * 1_000_000L
                    }

                    val cachedAudioTracks = if (movieId != -1) {
                        SratimDataCache.getMovieAudioTracks(movieId)
                    } else {
                        SratimDataCache.getEpisodeAudioTracks(targetEpisodeId)
                    }

                    val audioTracks = cachedAudioTracks ?: run {
                        val dtos = rawAudioTracks ?: (playerPageMetadata ?: fetchPlayerPageMetadata(api, targetEpisodeId))?.audioTracks
                        val mapped = dtos.orEmpty().mapIndexed { index, dto ->
                            val cleanLabel = dto.label?.trim().takeUnless { it.isNullOrEmpty() } ?: "Track ${index + 1}"
                            val cleanCodec = dto.codec?.trim()?.uppercase()?.takeIf {
                                it.isNotEmpty() && !it.equals("UNKNOWN", ignoreCase = true)
                            }
                            AudioTrackInfo(
                                id = dto.id,
                                label = cleanLabel,
                                codec = cleanCodec
                            )
                        }
                        if (movieId != -1) {
                            SratimDataCache.putMovieAudioTracks(movieId, mapped)
                        } else if (targetEpisodeId != -1) {
                            SratimDataCache.putEpisodeAudioTracks(targetEpisodeId, mapped)
                        }
                        mapped
                    }

                    // Preserve user's previously chosen audio language/label across Up Next episode transitions
                    val preferredMatch = preferredAudioLabel?.let { wanted ->
                        audioTracks.firstOrNull { it.label.equals(wanted, ignoreCase = true) }
                    }
                    val initialAudioTrackId = preferredMatch?.id ?: audioTracks.firstOrNull()?.id ?: -1
                    if (preferredMatch != null && preferredMatch.id != audioTracks.firstOrNull()?.id) {
                        explicitAudioTrackId = preferredMatch.id
                    }

                    // Fallback: check cached recentlyWatched first, then network if needed
                    if (!startFromBeginning && (resumeSec == null || resumeSec <= 0.0)) {
                        val cachedRecent = SratimDataCache.getRecentlyWatched()
                        if (cachedRecent != null) {
                            val cachedMatch = if (movieId != -1) {
                                cachedRecent.find { it.type == "movie" && it.id == movieId }
                            } else {
                                cachedRecent.find { it.type == "episode" && it.id == targetEpisodeId }
                            }
                            if (cachedMatch != null && cachedMatch.positionSeconds > 0.0) {
                                resumeSec = cachedMatch.positionSeconds
                            }
                        } else {
                            try {
                                val recentResponse = api.getRecentlyWatched()
                                if (recentResponse.isSuccessful) {
                                    val items = recentResponse.body()?.items.orEmpty()
                                    val match = if (movieId != -1) {
                                        items.find { it.type == "movie" && it.id == movieId }
                                    } else {
                                        items.find { it.type == "episode" && it.id == targetEpisodeId }
                                    }
                                    if (match != null && match.position != null && match.position > 0) {
                                        resumeSec = match.position
                                    }
                                }
                            } catch (e: Exception) {
                                Log.d(TAG, "Fallback check for resume failed: ${e.message}")
                            }
                        }
                    }

                    // Issue #14: Match server watch-state thresholds (> 10s floor, < 95% / < duration - 3s)
                    val effectiveDurationSec = if (durationUs > 0) durationUs / 1_000_000.0 else 0.0
                    val candidateResumeSec = if (startFromBeginning) 0.0 else (resumeSec ?: 0.0)
                    val shouldResume = WatchStateUtils.classifyWatchState(candidateResumeSec, effectiveDurationSec) == WatchState.IN_PROGRESS
                    val finalResumeSec = if (shouldResume) candidateResumeSec else 0.0
                    val resumePositionMs = (finalResumeSec * 1000.0).toLong()
                    val resumedLabel = if (shouldResume) WatchStateUtils.formatTimestamp(finalResumeSec) else null

                    val initialVideoUrl = buildStreamUrl(
                        baseStreamUrl = baseStreamUrl,
                        playToken = playToken,
                        audioTrackId = explicitAudioTrackId
                    )

                    PlaybackUiState(
                        baseStreamUrl = baseStreamUrl,
                        videoUrl = initialVideoUrl,
                        bearerToken = activeConfig.token.trim().takeIf { it.isNotEmpty() },
                        serverBaseUrl = serverBaseUrl,
                        playToken = playToken,
                        fileSize = fileSize,
                        durationUs = durationUs,
                        resumePositionMs = resumePositionMs,
                        resumedFromLabel = resumedLabel,
                        showResumeToast = shouldResume,
                        audioTracks = audioTracks,
                        selectedAudioTrackId = initialAudioTrackId,
                        currentEpisodeId = targetEpisodeId,
                        currentSeason = resolvedSeason,
                        currentEpisodeTitle = resolvedEpisodeTitle,
                        nextEpisode = nextEpisodeUi,
                        autoPlayNextEnabled = currentAutoPlay,
                        upNextDismissed = false,
                        streamReloadNonce = _uiState.value.streamReloadNonce + 1,
                        isLoading = false
                    )
                }

                _uiState.value = preparedState
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "Playback Error", e)
                _uiState.value = PlaybackUiState(
                    error = e.message,
                    isLoading = false,
                    autoPlayNextEnabled = _uiState.value.autoPlayNextEnabled
                )
            }
        }
    }

    private fun buildEpisodeDisplayTitle(ep: Episode): String {
        val code = WatchStateUtils.formatEpisodeCode(ep.season, ep.episode)
        val cleanTitle = ep.title.trim()
        return if (cleanTitle.isNotEmpty()) "$code • $cleanTitle" else code
    }

    private fun mapNextEpisodeDto(dto: NextEpisodeDto, serverBaseUrl: String): NextEpisodeUiModel {
        val stillUrl = if (!dto.stillPath.isNullOrBlank()) {
            "${serverBaseUrl}images/backdrops/w300/${dto.stillPath.removePrefix("/")}"
        } else ""
        return NextEpisodeUiModel(
            id = dto.id,
            season = dto.season,
            episode = dto.episode,
            title = dto.title.ifBlank { "Episode ${dto.episode}" },
            stillUrl = stillUrl
        )
    }

    private fun mapEpisodeToNextUi(ep: Episode, serverBaseUrl: String): NextEpisodeUiModel {
        val stillUrl = when {
            !ep.stillPath.isNullOrBlank() -> "${serverBaseUrl}images/backdrops/w300/${ep.stillPath.removePrefix("/")}"
            !ep.posterPath.isNullOrBlank() -> "${serverBaseUrl}images/posters/w185/${ep.posterPath.removePrefix("/")}"
            else -> ""
        }
        return NextEpisodeUiModel(
            id = ep.id,
            season = ep.season,
            episode = ep.episode,
            title = ep.title.ifBlank { "Episode ${ep.episode}" },
            stillUrl = stillUrl
        )
    }

    private suspend fun ensureFreshPlayToken(
        config: Config,
        targetEpisodeId: Int,
        forceRefresh: Boolean
    ): PlayTokenFetchResult {
        if (!forceRefresh) {
            val cached = when {
                movieId != -1 -> SratimDataCache.getFreshMoviePlayToken(movieId)
                targetEpisodeId != -1 -> SratimDataCache.getFreshEpisodePlayToken(targetEpisodeId)
                else -> null
            }
            if (!cached.isNullOrBlank()) {
                return PlayTokenFetchResult(config = config, playToken = cached)
            }
        }

        var activeConfig = config
        var api = NetworkClient.createApi(application, activeConfig.serverUrl, activeConfig.token)
            ?: return PlayTokenFetchResult(config = activeConfig, errorMessage = "Invalid server URL")

        suspend fun requestToken(client: SratimApi) = when {
            movieId != -1 -> client.getPlaybackToken(movieId = movieId)
            targetEpisodeId != -1 -> client.getPlaybackToken(episodeId = targetEpisodeId)
            else -> null
        }

        return try {
            var response = requestToken(api)
                ?: return PlayTokenFetchResult(config = activeConfig, errorMessage = "Missing media ID")

            if (AuthSessionHelper.isAuthFailureCode(response.code())) {
                when (val reauth = AuthSessionHelper.reauthenticate(application, configManager, activeConfig)) {
                    is ReauthResult.Success -> {
                        activeConfig = reauth.updatedConfig
                        api = NetworkClient.createApi(application, activeConfig.serverUrl, activeConfig.token)
                            ?: return PlayTokenFetchResult(config = activeConfig, errorMessage = "Invalid server URL")
                        response = requestToken(api)
                            ?: return PlayTokenFetchResult(config = activeConfig, errorMessage = "Missing media ID")
                    }
                    is ReauthResult.RateLimited -> {
                        return PlayTokenFetchResult(config = activeConfig, errorMessage = reauth.message)
                    }
                    is ReauthResult.Failed -> {
                        return PlayTokenFetchResult(config = activeConfig, errorMessage = reauth.message)
                    }
                }
            }

            val body = response.body()
            if (response.isSuccessful && body?.success == true && !body.playToken.isNullOrBlank()) {
                val cleanToken = body.playToken.trim()
                if (movieId != -1) {
                    SratimDataCache.putMoviePlayToken(movieId, cleanToken, body.playTokenExpiresIn)
                } else if (targetEpisodeId != -1) {
                    SratimDataCache.putEpisodePlayToken(targetEpisodeId, cleanToken, body.playTokenExpiresIn)
                }
                PlayTokenFetchResult(config = activeConfig, playToken = cleanToken)
            } else if (response.code() == 404) {
                Log.d(TAG, "Playback token endpoint returned 404; continuing without scoped play_token")
                PlayTokenFetchResult(config = activeConfig, playToken = null)
            } else {
                val err = body?.error ?: "Failed to refresh playback token (HTTP ${response.code()})"
                Log.w(TAG, err)
                PlayTokenFetchResult(config = activeConfig, errorMessage = err)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to fetch playback token: ${e.message}")
            PlayTokenFetchResult(config = activeConfig, errorMessage = e.message ?: "Network error")
        }
    }

    private fun buildStreamUrl(
        baseStreamUrl: String,
        playToken: String?,
        audioTrackId: Int?
    ): String {
        val sb = StringBuilder(baseStreamUrl)
        var hasQuery = baseStreamUrl.contains("?")
        if (!playToken.isNullOrBlank()) {
            sb.append(if (hasQuery) "&" else "?")
            sb.append("token=").append(Uri.encode(playToken))
            hasQuery = true
        }
        if (audioTrackId != null && audioTrackId >= 0) {
            sb.append(if (hasQuery) "&" else "?")
            sb.append("audio=").append(audioTrackId)
        }
        return sb.toString()
    }

    private suspend fun fetchPlayerPageMetadata(api: SratimApi, targetEpisodeId: Int): PlayerPageMetadata? {
        return withContext(Dispatchers.IO) {
            try {
                val response = when {
                    movieId != -1 -> api.getPlayerHtml(movieId = movieId)
                    targetEpisodeId != -1 -> api.getPlayerHtml(episodeId = targetEpisodeId)
                    else -> null
                } ?: return@withContext null

                if (!response.isSuccessful) return@withContext null
                val html = response.body()?.use { it.string() } ?: return@withContext null

                val durationSec = DURATION_REGEX.find(html)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                val startPositionSec = START_POSITION_REGEX.find(html)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                val tracksJson = AUDIO_TRACKS_REGEX.find(html)?.groupValues?.getOrNull(1)
                val audioTracks = tracksJson?.let {
                    NetworkClient.sharedGson.fromJson(it, Array<AudioTrackDto>::class.java)?.toList()
                }

                Log.d(TAG, "Parsed /player metadata: duration=${durationSec}s, tracks=${audioTracks?.size ?: 0}")
                PlayerPageMetadata(
                    durationSec = durationSec,
                    startPositionSec = startPositionSec,
                    audioTracks = audioTracks
                )
            } catch (e: Exception) {
                Log.d(TAG, "Player metadata fallback skipped: ${e.message}")
                null
            }
        }
    }

    fun selectAudioTrack(trackId: Int, currentPositionMs: Long) {
        val current = _uiState.value
        val base = current.baseStreamUrl ?: return
        if (current.selectedAudioTrackId == trackId) return

        explicitAudioTrackId = trackId
        preferredAudioLabel = current.audioTracks.firstOrNull { it.id == trackId }?.label
        val safePositionMs = currentPositionMs.coerceAtLeast(0L)
        val newUrl = buildStreamUrl(
            baseStreamUrl = base,
            playToken = current.playToken,
            audioTrackId = trackId
        )

        Log.i(TAG, "Switching audio track to id=$trackId at ${safePositionMs / 1000}s")

        _uiState.value = current.copy(
            videoUrl = newUrl,
            selectedAudioTrackId = trackId,
            resumePositionMs = safePositionMs,
            streamReloadNonce = current.streamReloadNonce + 1
        )
    }

    /**
     * Issue #14: Restarts the current movie or episode cleanly from `0:00` and logs a `seek` to `0`.
     */
    fun restartFromBeginning(currentDurationMs: Long) {
        val current = _uiState.value
        if (current.videoUrl == null) return

        reportWatchProgress(positionMs = 0L, durationMs = currentDurationMs, event = "seek")
        _uiState.value = current.copy(
            resumePositionMs = 0L,
            resumedFromLabel = null,
            showResumeToast = false,
            upNextDismissed = false,
            streamReloadNonce = current.streamReloadNonce + 1
        )
    }

    fun dismissResumeToast() {
        _uiState.update { state ->
            if (!state.showResumeToast) state
            else state.copy(showResumeToast = false)
        }
    }

    fun dismissUpNext() {
        _uiState.update { state ->
            if (state.upNextDismissed) state
            else state.copy(upNextDismissed = true)
        }
    }

    fun toggleAutoPlayNext() {
        val nextValue = !_uiState.value.autoPlayNextEnabled
        _uiState.update { it.copy(autoPlayNextEnabled = nextValue) }
        viewModelScope.launch(Dispatchers.IO) {
            configManager.setAutoPlayNext(nextValue)
        }
    }

    /**
     * Issue #16: Flushes a `stop` watch event for the current episode, records the new season/episode
     * for Issue #15 return navigation, and transitions in-place to the next episode at `0:00`.
     */
    fun advanceToNextEpisode(currentPositionMs: Long, durationMs: Long) {
        val next = _uiState.value.nextEpisode ?: return
        val effectivePosMs = if (currentPositionMs >= 0L) currentPositionMs else 0L
        reportWatchProgress(positionMs = effectivePosMs, durationMs = durationMs, event = "stop")

        currentEpisodeId = next.id
        if (currentShowId > 0) {
            SratimDataCache.recordLastWatchedEpisode(
                showId = currentShowId,
                season = next.season,
                episodeId = next.id
            )
        }
        Log.i(TAG, "Advancing in-place to next episode ${next.episodeCode} (id=${next.id})")
        preparePlayback(startFromBeginning = true)
    }

    /**
     * Resets the single-attempt mid-playback 401 refresh guard once playback reaches `STATE_READY`,
     * allowing marathon (6h+) sessions to refresh their scoped playback token again later.
     */
    fun onPlaybackReady() {
        hasAttemptedStreamRefreshSinceReady = false
    }

    /**
     * Handles HTTP 401 from ExoPlayer on `/stream` (e.g., after a 6-hour play_token expiry or session
     * revocation). Bounded to at most one refresh attempt per failure so it never loops infinitely.
     */
    fun onStreamUnauthorized(currentPositionMs: Long) {
        val current = _uiState.value
        val base = current.baseStreamUrl ?: return
        val targetEpisodeId = currentEpisodeId

        if (streamRefreshInFlight) return
        if (hasAttemptedStreamRefreshSinceReady) {
            _uiState.value = current.copy(
                error = "Playback session expired. Please return and try playing again."
            )
            return
        }

        streamRefreshInFlight = true
        hasAttemptedStreamRefreshSinceReady = true
        val safePositionMs = currentPositionMs.coerceAtLeast(0L)

        viewModelScope.launch {
            try {
                if (movieId != -1) {
                    SratimDataCache.invalidateMoviePlayToken(movieId)
                } else if (targetEpisodeId != -1) {
                    SratimDataCache.invalidateEpisodePlayToken(targetEpisodeId)
                }

                val config = withContext(Dispatchers.IO) { configManager.configFlow.first() }
                if (!config.isValid) {
                    _uiState.value = _uiState.value.copy(error = "Session expired. Please sign in again.")
                    return@launch
                }

                val result = withContext(Dispatchers.IO) {
                    ensureFreshPlayToken(config, targetEpisodeId, forceRefresh = true)
                }

                val refreshedToken = result.playToken
                if (!refreshedToken.isNullOrBlank()) {
                    val refreshedUrl = buildStreamUrl(
                        baseStreamUrl = base,
                        playToken = refreshedToken,
                        audioTrackId = explicitAudioTrackId
                    )
                    Log.i(TAG, "Recovered from HTTP 401 with refreshed play_token; resuming at ${safePositionMs / 1000}s")
                    _uiState.value = _uiState.value.copy(
                        bearerToken = result.config.token.trim().takeIf { it.isNotEmpty() },
                        playToken = refreshedToken,
                        videoUrl = refreshedUrl,
                        resumePositionMs = safePositionMs,
                        streamReloadNonce = _uiState.value.streamReloadNonce + 1,
                        error = null
                    )
                } else {
                    val msg = result.errorMessage
                        ?: "Playback authorization expired. Please return and try again."
                    Log.w(TAG, "Failed to recover from stream HTTP 401: $msg")
                    _uiState.value = _uiState.value.copy(error = msg)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error during stream HTTP 401 recovery: ${e.message}")
                _uiState.value = _uiState.value.copy(
                    error = e.message ?: "Playback authorization failed."
                )
            } finally {
                streamRefreshInFlight = false
            }
        }
    }

    private var lastReportedEvent: String? = null
    private var lastReportedPositionSec: Double = -100.0
    private var lastReportedTimeMs: Long = 0L

    fun reportWatchProgress(positionMs: Long, durationMs: Long, event: String = "progress") {
        // Snapshot IDs synchronously so episode advances report stop against the finished episode
        val snapshotMovieId = movieId
        val snapshotEpisodeId = currentEpisodeId
        val snapshotShowId = currentShowId
        val snapshotDurationUs = _uiState.value.durationUs

        viewModelScope.launch(Dispatchers.IO) {
            withContext(NonCancellable) {
                if (positionMs < 0) return@withContext
                val positionSec = (positionMs / 1000.0).coerceAtLeast(0.0)
                val now = System.currentTimeMillis()

                // Deduplicate rapid or redundant events (never dedupe explicit seek-to-0 restart or stop)
                if (event == "progress" && Math.abs(positionSec - lastReportedPositionSec) < 8.0 && (now - lastReportedTimeMs) < 8_000) {
                    return@withContext
                }
                if (event != "stop" && event == lastReportedEvent && Math.abs(positionSec - lastReportedPositionSec) < 1.0 && (now - lastReportedTimeMs) < 2_000) {
                    return@withContext
                }

                lastReportedEvent = event
                lastReportedPositionSec = positionSec
                lastReportedTimeMs = now

                val durationSec = if (durationMs > 0) {
                    durationMs / 1000.0
                } else if (snapshotDurationUs > 0) {
                    snapshotDurationUs / 1_000_000.0
                } else {
                    0.0
                }

                // Propagate immediately to in-memory cache so Back -> Show/Movie/Home is instant
                SratimDataCache.recordWatchProgress(
                    movieId = snapshotMovieId,
                    episodeId = snapshotEpisodeId,
                    showId = snapshotShowId,
                    positionSec = positionSec,
                    durationSec = durationSec
                )

                val config = configManager.configFlow.first()
                if (!config.isValid) return@withContext

                val api = NetworkClient.createApi(application, config.serverUrl, config.token) ?: return@withContext
                try {
                    val request = if (snapshotMovieId != -1) {
                        WatchEventRequest(movieId = snapshotMovieId, event = event, position = positionSec, duration = durationSec)
                    } else if (snapshotEpisodeId != -1) {
                        WatchEventRequest(episodeId = snapshotEpisodeId, event = event, position = positionSec, duration = durationSec)
                    } else null

                    if (request != null) {
                        Log.d(TAG, "Reporting watch event: $event at $positionSec / $durationSec")
                        val response = api.postWatchEvent(request)
                        if (AuthSessionHelper.isAuthFailureCode(response.code())) {
                            val reauth = AuthSessionHelper.reauthenticate(application, configManager, config)
                            if (reauth is ReauthResult.Success) {
                                val retryApi = NetworkClient.createApi(
                                    application,
                                    reauth.updatedConfig.serverUrl,
                                    reauth.updatedConfig.token
                                )
                                retryApi?.postWatchEvent(request)
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "Watch event report skipped: ${e.message}")
                }
            }
        }
    }

    companion object {
        private const val TAG = "PlaybackVM"
        private val DURATION_REGEX = Regex("""const\s+DURATION\s*=\s*([0-9]+(?:\.[0-9]+)?)\s*;""")
        private val START_POSITION_REGEX = Regex("""const\s+START_POSITION\s*=\s*(-?[0-9]+(?:\.[0-9]+)?)\s*;""")
        private val AUDIO_TRACKS_REGEX = Regex("""const\s+AUDIO_TRACKS\s*=\s*(\[[\s\S]*?]);""")
    }
}
