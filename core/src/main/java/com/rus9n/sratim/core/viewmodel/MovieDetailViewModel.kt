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

data class MovieDetailUiState(
    val isLoading: Boolean = false,
    val movie: MovieDetailUiModel? = null,
    val error: String? = null
)

data class MovieDetailUiModel(
    val id: Int,
    val title: String,
    val overview: String,
    val releaseDate: String,
    val posterUrl: String,
    val backdropUrl: String,
    val resumePositionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val progressPercent: Float = 0f,
    val watchState: WatchState = WatchState.UNWATCHED,
    val resumeLabel: String? = null
)

class MovieDetailViewModel(
    private val application: Application,
    private val configManager: ConfigManager,
    private val movieId: Int
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(
        MovieDetailUiState(
            movie = SratimDataCache.getMovieUiModel(movieId)?.let { applyCachedProgress(it) }
        )
    )
    val uiState: StateFlow<MovieDetailUiState> = _uiState.asStateFlow()

    init {
        fetchMovieDetails()
    }

    fun refreshOnResume() {
        val isDirty = SratimDataCache.consumeMovieDirty(movieId)
        if (isDirty) {
            _uiState.update { state ->
                state.copy(movie = state.movie?.let { applyCachedProgress(it) })
            }
            fetchMovieDetails()
        }
    }

    private fun applyCachedProgress(movie: MovieDetailUiModel): MovieDetailUiModel {
        val cachedPos = SratimDataCache.getMovieResumePositionSec(movieId)
        val cachedDur = SratimDataCache.getMovieDurationSec(movieId)
        if (cachedPos == null && cachedDur == null) return movie

        val pos = cachedPos ?: movie.resumePositionSec
        val dur = cachedDur?.takeIf { it > 0.0 } ?: movie.durationSec
        val state = WatchStateUtils.classifyWatchState(pos, dur)
        val pct = if (dur > 0.0) WatchStateUtils.computeProgressPercent(pos, dur) else movie.progressPercent
        return movie.copy(
            resumePositionSec = pos,
            durationSec = dur,
            progressPercent = pct,
            watchState = state,
            resumeLabel = if (state == WatchState.IN_PROGRESS) WatchStateUtils.formatTimestamp(pos) else null
        )
    }

    fun fetchMovieDetails() {
        viewModelScope.launch {
            val hasCachedMovie = _uiState.value.movie != null
            _uiState.update { it.copy(isLoading = !hasCachedMovie, error = null) }

            val config = withContext(Dispatchers.IO) { configManager.configFlow.first() }
            SratimDataCache.ensureSession(config)

            val api = withContext(Dispatchers.IO) {
                NetworkClient.createApi(application, config.serverUrl, config.token)
            }
            if (api == null) {
                if (!hasCachedMovie) {
                    _uiState.update { it.copy(isLoading = false, error = "Network error") }
                } else {
                    _uiState.update { it.copy(isLoading = false) }
                }
                return@launch
            }

            try {
                var activeConfig = config
                var response = withContext(Dispatchers.IO) {
                    api.getMovieDetails(movieId)
                }
                if (AuthSessionHelper.isAuthFailureCode(response.code())) {
                    when (val reauth = AuthSessionHelper.reauthenticate(application, configManager, activeConfig)) {
                        is ReauthResult.Success -> {
                            activeConfig = reauth.updatedConfig
                            val retryApi = withContext(Dispatchers.IO) {
                                NetworkClient.createApi(application, activeConfig.serverUrl, activeConfig.token)
                            }
                            if (retryApi != null) {
                                response = withContext(Dispatchers.IO) { retryApi.getMovieDetails(movieId) }
                            }
                        }
                        is ReauthResult.RateLimited -> {
                            if (!hasCachedMovie) {
                                _uiState.update { it.copy(isLoading = false, error = reauth.message) }
                            } else {
                                _uiState.update { it.copy(isLoading = false) }
                            }
                            return@launch
                        }
                        is ReauthResult.Failed -> {
                            if (!hasCachedMovie) {
                                _uiState.update { it.copy(isLoading = false, error = reauth.message) }
                            } else {
                                _uiState.update { it.copy(isLoading = false) }
                            }
                            return@launch
                        }
                    }
                }
                val body = response.body()
                val movie = body?.movie

                if (response.isSuccessful && body?.success == true && movie != null) {
                    SratimDataCache.putMoviePlayToken(movieId, body.playToken, body.playTokenExpiresIn)

                    val serverBaseUrl = withContext(Dispatchers.IO) {
                        NetworkClient.getBaseUrl(application, activeConfig.serverUrl)
                    }

                    val uiModel = withContext(Dispatchers.Default) {
                        val posterUrl = if (movie.posterPath.isNotBlank()) {
                            "${serverBaseUrl}images/posters/w500/${movie.posterPath.removePrefix("/")}"
                        } else ""

                        val backdropUrl = if (movie.backdropPath.isNotBlank()) {
                            "${serverBaseUrl}images/backdrops/w1280/${movie.backdropPath.removePrefix("/")}"
                        } else ""

                        val pos = movie.resumePosition ?: movie.position ?: 0.0
                        val dur = when {
                            movie.durationSec != null && movie.durationSec > 0.0 -> movie.durationSec
                            (movie.runtime ?: movie.duration ?: 0) > 0 -> (movie.runtime ?: movie.duration ?: 0) * 60.0
                            else -> SratimDataCache.getMovieDurationSec(movieId) ?: 0.0
                        }
                        val watchState = WatchStateUtils.classifyWatchState(pos, dur)
                        val progressPct = WatchStateUtils.computeProgressPercent(pos, dur)
                        val resumeLabel = if (watchState == WatchState.IN_PROGRESS) {
                            WatchStateUtils.formatTimestamp(pos)
                        } else {
                            null
                        }

                        MovieDetailUiModel(
                            id = movie.id,
                            title = movie.title,
                            overview = movie.overview,
                            releaseDate = movie.releaseDate,
                            posterUrl = posterUrl,
                            backdropUrl = backdropUrl,
                            resumePositionSec = pos,
                            durationSec = dur,
                            progressPercent = progressPct,
                            watchState = watchState,
                            resumeLabel = resumeLabel
                        )
                    }

                    SratimDataCache.putMovieDetail(movieId, movie, uiModel)
                    _uiState.update { it.copy(isLoading = false, movie = uiModel, error = null) }
                } else if (!hasCachedMovie) {
                    _uiState.update { it.copy(isLoading = false, error = body?.error ?: "Error ${response.code()}") }
                } else {
                    _uiState.update { it.copy(isLoading = false) }
                }
            } catch (e: Exception) {
                if (!hasCachedMovie) {
                    _uiState.update { it.copy(isLoading = false, error = e.message ?: "Unknown error") }
                } else {
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }
}
