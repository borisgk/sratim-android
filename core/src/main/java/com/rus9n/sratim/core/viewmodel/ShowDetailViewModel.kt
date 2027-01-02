package com.rus9n.sratim.core.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rus9n.sratim.core.data.ConfigManager
import com.rus9n.sratim.core.data.SratimDataCache
import com.rus9n.sratim.core.network.AuthSessionHelper
import com.rus9n.sratim.core.network.NetworkClient
import com.rus9n.sratim.core.network.ReauthResult
import com.rus9n.sratim.core.playback.WatchState
import com.rus9n.sratim.core.playback.WatchStateUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ShowDetailUiState(
    val isLoading: Boolean = false,
    val show: ShowDetailUiModel? = null,
    val selectedSeason: Int? = null,
    val scrollToEpisodeId: Int? = null,
    val error: String? = null
)

data class ShowDetailUiModel(
    val id: Int,
    val title: String,
    val overview: String,
    val posterUrl: String,
    val backdropUrl: String,
    val seasons: Map<Int, List<EpisodeUiModel>>
)

data class EpisodeUiModel(
    val id: Int,
    val season: Int,
    val episode: Int,
    val title: String,
    val overview: String,
    val stillUrl: String,
    val resumePositionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val progressPercent: Float = 0f,
    val watchState: WatchState = WatchState.UNWATCHED,
    val resumeLabel: String? = null
)

class ShowDetailViewModel(
    private val application: Application,
    private val configManager: ConfigManager,
    private val showId: Int
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(initialUiState())
    val uiState: StateFlow<ShowDetailUiState> = _uiState.asStateFlow()

    init {
        fetchShowDetails()
    }

    private fun initialUiState(): ShowDetailUiState {
        val cachedShow = SratimDataCache.getShowUiModel(showId)?.let { applyCachedEpisodeProgress(it) }
        val lastSeason = SratimDataCache.getLastWatchedSeason(showId)
        val initialSeason = cachedShow?.let { resolveSeason(it.seasons, null, lastSeason) }
        return ShowDetailUiState(
            show = cachedShow,
            selectedSeason = initialSeason
        )
    }

    private fun resolveSeason(
        seasons: Map<Int, List<EpisodeUiModel>>,
        currentSelected: Int?,
        preferredSeason: Int?
    ): Int? {
        if (seasons.isEmpty()) return null
        if (preferredSeason != null && preferredSeason in seasons) return preferredSeason
        if (currentSelected != null && currentSelected in seasons) return currentSelected
        return seasons.keys.firstOrNull { it > 0 } ?: seasons.keys.firstOrNull()
    }

    fun selectSeason(season: Int) {
        _uiState.update { state ->
            if (state.selectedSeason == season) state
            else state.copy(selectedSeason = season, scrollToEpisodeId = null)
        }
    }

    fun consumeScrollToEpisode() {
        _uiState.update { state ->
            if (state.scrollToEpisodeId == null) state
            else state.copy(scrollToEpisodeId = null)
        }
    }

    /**
     * Called when returning from episode playback (`ON_RESUME`). Immediately syncs the active season
     * (including cross-season Up Next advances), updates episode progress bars & Watched badges from
     * in-memory cache, and triggers a silent server refresh if playback occurred.
     */
    fun refreshOnResume() {
        val isDirty = SratimDataCache.consumeShowDirty(showId)
        val lastSeason = SratimDataCache.getLastWatchedSeason(showId)
        val lastEpisodeId = SratimDataCache.getLastWatchedEpisode(showId)

        if (isDirty) {
            _uiState.update { state ->
                val updatedShow = state.show?.let { applyCachedEpisodeProgress(it) }
                val nextSeason = updatedShow?.let {
                    resolveSeason(it.seasons, state.selectedSeason, lastSeason)
                } ?: state.selectedSeason
                state.copy(
                    show = updatedShow,
                    selectedSeason = nextSeason,
                    scrollToEpisodeId = lastEpisodeId
                )
            }
            fetchShowDetails(preferLastWatchedSeason = true)
        }
    }

    private fun applyCachedEpisodeProgress(show: ShowDetailUiModel): ShowDetailUiModel {
        val updatedSeasons = LinkedHashMap<Int, List<EpisodeUiModel>>(show.seasons.size)
        for ((season, episodes) in show.seasons) {
            updatedSeasons[season] = episodes.map { ep ->
                val cachedPos = SratimDataCache.getEpisodeResumePositionSec(ep.id)
                val cachedDur = SratimDataCache.getEpisodeDurationSec(ep.id)
                if (cachedPos == null && cachedDur == null) {
                    ep
                } else {
                    val pos = cachedPos ?: ep.resumePositionSec
                    val dur = cachedDur?.takeIf { it > 0.0 } ?: ep.durationSec
                    val state = WatchStateUtils.classifyWatchState(pos, dur)
                    val pct = if (dur > 0.0) {
                        WatchStateUtils.computeProgressPercent(pos, dur)
                    } else {
                        ep.progressPercent
                    }
                    ep.copy(
                        resumePositionSec = pos,
                        durationSec = dur,
                        progressPercent = pct,
                        watchState = state,
                        resumeLabel = if (state == WatchState.IN_PROGRESS) {
                            WatchStateUtils.formatTimestamp(pos)
                        } else {
                            null
                        }
                    )
                }
            }
        }
        return show.copy(seasons = updatedSeasons)
    }

    fun fetchShowDetails(preferLastWatchedSeason: Boolean = false) {
        viewModelScope.launch {
            val hasCachedShow = _uiState.value.show != null
            _uiState.update { it.copy(isLoading = !hasCachedShow, error = null) }

            val config = withContext(Dispatchers.IO) { configManager.configFlow.first() }
            SratimDataCache.ensureSession(config)

            val api = withContext(Dispatchers.IO) {
                NetworkClient.createApi(application, config.serverUrl, config.token)
            }
            if (api == null) {
                if (!hasCachedShow) {
                    _uiState.update { it.copy(isLoading = false, error = "Network error") }
                } else {
                    _uiState.update { it.copy(isLoading = false) }
                }
                return@launch
            }

            try {
                var activeConfig = config
                var response = withContext(Dispatchers.IO) {
                    api.getShowDetails(showId)
                }
                if (AuthSessionHelper.isAuthFailureCode(response.code())) {
                    when (val reauth = AuthSessionHelper.reauthenticate(application, configManager, activeConfig)) {
                        is ReauthResult.Success -> {
                            activeConfig = reauth.updatedConfig
                            val retryApi = withContext(Dispatchers.IO) {
                                NetworkClient.createApi(application, activeConfig.serverUrl, activeConfig.token)
                            }
                            if (retryApi != null) {
                                response = withContext(Dispatchers.IO) { retryApi.getShowDetails(showId) }
                            }
                        }
                        is ReauthResult.RateLimited -> {
                            if (!hasCachedShow) {
                                _uiState.update { it.copy(isLoading = false, error = reauth.message) }
                            } else {
                                _uiState.update { it.copy(isLoading = false) }
                            }
                            return@launch
                        }
                        is ReauthResult.Failed -> {
                            if (!hasCachedShow) {
                                _uiState.update { it.copy(isLoading = false, error = reauth.message) }
                            } else {
                                _uiState.update { it.copy(isLoading = false) }
                            }
                            return@launch
                        }
                    }
                }
                val body = response.body()
                val show = body?.show

                if (response.isSuccessful && body?.success == true && show != null) {
                    val serverBaseUrl = withContext(Dispatchers.IO) {
                        NetworkClient.getBaseUrl(application, activeConfig.serverUrl)
                    }

                    val uiModel = withContext(Dispatchers.Default) {
                        val posterUrl = if (show.posterPath.isNotBlank()) {
                            "${serverBaseUrl}images/posters/w500/${show.posterPath.removePrefix("/")}"
                        } else ""

                        val backdropUrl = if (show.backdropPath.isNotBlank()) {
                            "${serverBaseUrl}images/backdrops/w1280/${show.backdropPath.removePrefix("/")}"
                        } else ""

                        val episodes = show.episodes ?: emptyList()
                        val seasonsMap = LinkedHashMap<Int, List<EpisodeUiModel>>()
                        episodes
                            .map { ep ->
                                val stillUrl = when {
                                    !ep.stillPath.isNullOrBlank() -> {
                                        "${serverBaseUrl}images/backdrops/w300/${ep.stillPath.removePrefix("/")}"
                                    }
                                    !ep.posterPath.isNullOrBlank() -> {
                                        "${serverBaseUrl}images/posters/w185/${ep.posterPath.removePrefix("/")}"
                                    }
                                    else -> ""
                                }

                                val pos = ep.resumePosition ?: ep.position ?: 0.0
                                val dur = when {
                                    ep.durationSec != null && ep.durationSec > 0.0 -> ep.durationSec
                                    (ep.runtime ?: ep.duration ?: 0) > 0 -> (ep.runtime ?: ep.duration ?: 0) * 60.0
                                    else -> SratimDataCache.getEpisodeDurationSec(ep.id) ?: 0.0
                                }
                                val watchState = when {
                                    ep.watched == true -> WatchState.WATCHED
                                    else -> WatchStateUtils.classifyWatchState(pos, dur)
                                }
                                val progressPct = when {
                                    dur > 0.0 -> WatchStateUtils.computeProgressPercent(pos, dur)
                                    ep.progressPercent != null -> ep.progressPercent.toFloat().coerceIn(0f, 100f)
                                    else -> 0f
                                }
                                val resumeLabel = if (watchState == WatchState.IN_PROGRESS) {
                                    WatchStateUtils.formatTimestamp(pos)
                                } else {
                                    null
                                }

                                EpisodeUiModel(
                                    id = ep.id,
                                    season = ep.season,
                                    episode = ep.episode,
                                    title = ep.title,
                                    overview = ep.overview,
                                    stillUrl = stillUrl,
                                    resumePositionSec = pos,
                                    durationSec = dur,
                                    progressPercent = progressPct,
                                    watchState = watchState,
                                    resumeLabel = resumeLabel
                                )
                            }
                            .groupBy { it.season }
                            .toSortedMap()
                            .forEach { (season, epList) ->
                                seasonsMap[season] = epList.sortedBy { it.episode }
                            }

                        ShowDetailUiModel(
                            id = show.id,
                            title = show.title,
                            overview = show.overview,
                            posterUrl = posterUrl,
                            backdropUrl = backdropUrl,
                            seasons = seasonsMap
                        )
                    }

                    SratimDataCache.putShowDetail(showId, show, uiModel)
                    val lastSeason = SratimDataCache.getLastWatchedSeason(showId)
                    _uiState.update { current ->
                        val preferred = if (preferLastWatchedSeason || current.selectedSeason == null) {
                            lastSeason
                        } else {
                            null
                        }
                        val nextSeason = resolveSeason(
                            seasons = uiModel.seasons,
                            currentSelected = current.selectedSeason,
                            preferredSeason = preferred
                        )
                        current.copy(
                            isLoading = false,
                            show = uiModel,
                            selectedSeason = nextSeason,
                            error = null
                        )
                    }
                } else if (!hasCachedShow) {
                    _uiState.update { it.copy(isLoading = false, error = body?.error ?: "Error ${response.code()}") }
                } else {
                    _uiState.update { it.copy(isLoading = false) }
                }
            } catch (e: Exception) {
                if (!hasCachedShow) {
                    _uiState.update { it.copy(isLoading = false, error = e.message ?: "Unknown error") }
                } else {
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }
}
