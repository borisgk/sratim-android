package com.rus9n.sratim.core.viewmodel

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rus9n.sratim.core.data.Config
import com.rus9n.sratim.core.data.ConfigManager
import com.rus9n.sratim.core.data.MultiServerState
import com.rus9n.sratim.core.data.SratimDataCache
import com.rus9n.sratim.core.network.AuthSessionHelper
import com.rus9n.sratim.core.network.Library
import com.rus9n.sratim.core.network.NetworkClient
import com.rus9n.sratim.core.network.ReauthResult
import com.rus9n.sratim.core.network.RecentlyWatchedItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class RecentlyWatchedUiModel(
    val id: Int,
    val type: String,
    val showId: Int? = null,
    val showTitle: String? = null,
    val title: String,
    val season: Int? = null,
    val episode: Int? = null,
    val posterUrl: String,
    val backdropUrl: String = "",
    val positionSeconds: Double,
    val durationSeconds: Double,
    val progressPercent: Float
)

data class ServerChipUiModel(
    val id: String,
    val label: String,
    val subtitle: String,
    val isActive: Boolean
)

data class MainUiState(
    val isLoading: Boolean = false,
    val libraries: List<Library> = emptyList(),
    val recentlyWatched: List<RecentlyWatchedUiModel> = emptyList(),
    val servers: List<ServerChipUiModel> = emptyList(),
    val activeServerId: String = "",
    val activeServerLabel: String = "Server",
    val hasFetchedActiveServer: Boolean = false,
    val error: String? = null
)

class MainViewModel(
    private val application: Application,
    private val configManager: ConfigManager
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(
        MainUiState(
            libraries = SratimDataCache.getLibraries().orEmpty(),
            recentlyWatched = SratimDataCache.getRecentlyWatched().orEmpty()
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var fetchJob: Job? = null
    private var observedSessionIdentity: String? = null

    init {
        observeServerState()
    }

    private fun observeServerState() {
        viewModelScope.launch {
            configManager.multiServerStateFlow.collect { state ->
                val validServers = state.servers.filter { it.isValid }
                val active = state.activeConfig
                val chips = mapServerChips(state, validServers)
                val activeLabel = if (active.isValid) state.displayLabel(active) else "Server"

                _uiState.update {
                    it.copy(
                        servers = chips,
                        activeServerId = active.id,
                        activeServerLabel = activeLabel
                    )
                }

                if (!active.isValid) {
                    observedSessionIdentity = null
                    fetchJob?.cancel()
                    return@collect
                }

                val nextIdentity = "${active.id}|${active.serverUrl.trim()}|${active.username.trim()}"
                val isInitial = observedSessionIdentity == null
                if (observedSessionIdentity != nextIdentity) {
                    observedSessionIdentity = nextIdentity
                    SratimDataCache.ensureSession(active)
                    if (!isInitial) {
                        _uiState.update {
                            it.copy(
                                isLoading = true,
                                libraries = emptyList(),
                                recentlyWatched = emptyList(),
                                hasFetchedActiveServer = false,
                                error = null
                            )
                        }
                    }
                    fetchLibrariesForConfig(active)
                }
            }
        }
    }

    private fun mapServerChips(
        state: MultiServerState,
        validServers: List<Config>
    ): List<ServerChipUiModel> {
        val activeId = state.activeConfig.id
        return validServers.map { cfg ->
            val label = state.displayLabel(cfg)
            val subtitle = if (cfg.username.isNotBlank()) {
                "${cfg.username.trim()} • ${cfg.cleanHost}"
            } else {
                cfg.cleanHost
            }
            ServerChipUiModel(
                id = cfg.id,
                label = label,
                subtitle = subtitle,
                isActive = cfg.id == activeId
            )
        }
    }

    fun switchServer(serverId: String) {
        if (serverId.isBlank() || serverId == _uiState.value.activeServerId) return
        viewModelScope.launch {
            configManager.setActiveServer(serverId)
        }
    }

    fun fetchLibraries() {
        viewModelScope.launch {
            val config = withContext(Dispatchers.IO) {
                configManager.configFlow.filter { it.isValid }.first()
            }
            fetchLibrariesForConfig(config)
        }
    }

    private fun fetchLibrariesForConfig(config: Config) {
        fetchJob?.cancel()
        fetchJob = viewModelScope.launch {
            SratimDataCache.ensureSession(config)
            val cachedLibraries = SratimDataCache.getLibraries().orEmpty()
            val cachedRecent = SratimDataCache.getRecentlyWatched().orEmpty()
            val hasCachedData = cachedLibraries.isNotEmpty()

            _uiState.update {
                it.copy(
                    isLoading = !hasCachedData,
                    libraries = cachedLibraries,
                    recentlyWatched = cachedRecent,
                    error = null
                )
            }

            val api = withContext(Dispatchers.IO) {
                NetworkClient.createApi(application, config.serverUrl, config.token)
            }
            if (api == null) {
                _uiState.update { it.copy(isLoading = false, error = "Network client failed") }
                return@launch
            }

            try {
                // Fetch libraries and recently-watched concurrently over shared HTTP/2 pool
                val (response, recentResponse) = withContext(Dispatchers.IO) {
                    coroutineScope {
                        val libsDeferred = async { api.getLibraries() }
                        val recentDeferred = async {
                            runCatching { api.getRecentlyWatched() }.getOrNull()
                        }
                        libsDeferred.await() to recentDeferred.await()
                    }
                }

                // Ignore stale results if user switched away while request was in flight
                if (_uiState.value.activeServerId.isNotEmpty() && _uiState.value.activeServerId != config.id) {
                    return@launch
                }

                if (AuthSessionHelper.isAuthFailureCode(response.code())) {
                    Log.w("SratimNet", "Session expired (${response.code()}), attempting auto-login")
                    performAutoLogin(config)
                    return@launch
                }

                val body = response.body()
                if (response.isSuccessful && body?.success == true) {
                    val fetchedLibraries = body.libraries.orEmpty()
                    val serverBaseUrl = withContext(Dispatchers.IO) {
                        NetworkClient.getBaseUrl(application, config.serverUrl)
                    }

                    val fetchedRecent = if (recentResponse?.isSuccessful == true && recentResponse.body()?.success == true) {
                        val rawItems = recentResponse.body()?.items.orEmpty()
                        withContext(Dispatchers.Default) {
                            mapRecentlyWatchedItems(rawItems, serverBaseUrl)
                        }
                    } else {
                        _uiState.value.recentlyWatched
                    }

                    SratimDataCache.putLibraries(fetchedLibraries)
                    val recentSucceeded = recentResponse?.isSuccessful == true && recentResponse.body()?.success == true
                    if (recentSucceeded) {
                        SratimDataCache.putRecentlyWatched(fetchedRecent)
                    }

                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            libraries = fetchedLibraries,
                            recentlyWatched = fetchedRecent,
                            hasFetchedActiveServer = recentSucceeded || it.hasFetchedActiveServer,
                            error = null
                        )
                    }
                } else if (!hasCachedData) {
                    val serverError = body?.error ?: "No response body"
                    val tokenStatus = if (config.token.isEmpty()) "Empty" else "Len: ${config.token.length}"
                    Log.e("SratimNet", "Fetch failed: ${response.code()}, Token: $tokenStatus, Server Error: $serverError")
                    _uiState.update { it.copy(isLoading = false, error = "Error ${response.code()}: $serverError ($tokenStatus)") }
                } else {
                    _uiState.update { it.copy(isLoading = false) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e("SratimNet", "Exception fetching libraries", e)
                if (!hasCachedData) {
                    _uiState.update { it.copy(isLoading = false, error = e.message ?: "Unknown error") }
                } else {
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    /**
     * Immediately applies any in-memory watch progress updates recorded during playback
     * and triggers a silent background sync if playback occurred.
     */
    fun refreshRecentlyWatchedIfNeeded() {
        if (!SratimDataCache.consumeRecentlyWatchedDirty()) return

        SratimDataCache.getRecentlyWatched()?.let { cached ->
            _uiState.update { it.copy(recentlyWatched = cached) }
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val config = configManager.configFlow.first()
                if (!config.isValid) return@launch
                var activeConfig = config
                var api = NetworkClient.createApi(application, activeConfig.serverUrl, activeConfig.token) ?: return@launch
                var recentResponse = api.getRecentlyWatched()
                if (AuthSessionHelper.isAuthFailureCode(recentResponse.code())) {
                    val reauth = AuthSessionHelper.reauthenticate(application, configManager, activeConfig)
                    if (reauth is ReauthResult.Success) {
                        activeConfig = reauth.updatedConfig
                        api = NetworkClient.createApi(application, activeConfig.serverUrl, activeConfig.token) ?: return@launch
                        recentResponse = api.getRecentlyWatched()
                    }
                }
                if (_uiState.value.activeServerId.isNotEmpty() && _uiState.value.activeServerId != activeConfig.id) {
                    return@launch
                }
                if (recentResponse.isSuccessful && recentResponse.body()?.success == true) {
                    val serverBaseUrl = NetworkClient.getBaseUrl(application, activeConfig.serverUrl)
                    val mapped = withContext(Dispatchers.Default) {
                        mapRecentlyWatchedItems(recentResponse.body()?.items.orEmpty(), serverBaseUrl)
                    }
                    SratimDataCache.putRecentlyWatched(mapped)
                    _uiState.update { it.copy(recentlyWatched = mapped, hasFetchedActiveServer = true) }
                }
            } catch (e: Exception) {
                Log.d("SratimNet", "Silent recently-watched refresh skipped: ${e.message}")
            }
        }
    }

    private fun mapRecentlyWatchedItems(
        items: List<RecentlyWatchedItem>,
        serverBaseUrl: String
    ): List<RecentlyWatchedUiModel> {
        return items.map { item ->
            val effectivePoster = if (item.type == "episode") {
                item.showPosterPath?.takeIf { it.isNotEmpty() } ?: item.posterPath
            } else {
                item.posterPath
            }
            val posterUrl = if (!effectivePoster.isNullOrEmpty()) {
                "${serverBaseUrl}images/posters/w185/${effectivePoster.removePrefix("/")}"
            } else ""
            val backdropUrl = if (!item.backdropPath.isNullOrEmpty()) {
                "${serverBaseUrl}images/backdrops/w780/${item.backdropPath.removePrefix("/")}"
            } else ""
            val dur = item.duration ?: 0.0
            val pos = item.position ?: 0.0
            val progress = item.progressPercent?.toFloat() ?: if (dur > 0.0 && pos > 0.0) {
                ((pos / dur) * 100.0).toFloat().coerceIn(0f, 100f)
            } else 0f
            RecentlyWatchedUiModel(
                id = item.id,
                type = item.type,
                showId = item.showId,
                showTitle = item.showTitle,
                title = item.title,
                season = item.season,
                episode = item.episode,
                posterUrl = posterUrl,
                backdropUrl = backdropUrl,
                positionSeconds = pos,
                durationSeconds = dur,
                progressPercent = progress
            )
        }
    }

    private suspend fun performAutoLogin(config: Config) {
        when (val reauth = AuthSessionHelper.reauthenticate(application, configManager, config)) {
            is ReauthResult.Success -> {
                Log.i("SratimNet", "Auto-login successful, updating token for server ${config.id}")
                if (_uiState.value.activeServerId == config.id) {
                    fetchLibrariesForConfig(reauth.updatedConfig)
                }
            }
            is ReauthResult.RateLimited -> {
                Log.w("SratimNet", "Auto-login rate-limited: ${reauth.message}")
                handleAuthFailure(reauth.message)
            }
            is ReauthResult.Failed -> {
                Log.e("SratimNet", "Auto-login failed: ${reauth.message}")
                handleAuthFailure("Session expired and re-login failed: ${reauth.message}")
            }
        }
    }

    private fun handleAuthFailure(message: String) {
        _uiState.update { it.copy(isLoading = false, error = message) }
    }
}
