package com.rus9n.sratim.core.viewmodel

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rus9n.sratim.core.data.Config
import com.rus9n.sratim.core.data.ConfigManager
import com.rus9n.sratim.core.data.MultiServerState
import com.rus9n.sratim.core.data.SratimDataCache
import com.rus9n.sratim.core.network.LoginRequest
import com.rus9n.sratim.core.network.NetworkClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

enum class SetupMode {
    SERVER_LIST,
    WIZARD
}

data class SetupUiState(
    val mode: SetupMode = SetupMode.WIZARD,
    val servers: List<Config> = emptyList(),
    val serverLabels: Map<String, String> = emptyMap(),
    val activeServerId: String = "",
    val editingServerId: String? = null,
    val launchedDirectlyIntoWizard: Boolean = false,
    val currentStep: Int = 0,
    val displayName: String = "",
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val token: String = "",
    val isSaving: Boolean = false,
    val isTesting: Boolean = false,
    val testResult: ConnectionResult? = null,
    val isComplete: Boolean = false
)

sealed class ConnectionResult {
    object Success : ConnectionResult()
    data class Error(val message: String) : ConnectionResult()
}

class SetupViewModel(
    private val application: Application,
    private val configManager: ConfigManager,
    private val isSettings: Boolean = false,
    private val startInAddMode: Boolean = false
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(
        SetupUiState(
            mode = if (isSettings && !startInAddMode) SetupMode.SERVER_LIST else SetupMode.WIZARD,
            launchedDirectlyIntoWizard = !isSettings || startInAddMode
        )
    )
    val uiState: StateFlow<SetupUiState> = _uiState.asStateFlow()

    private var hasInitializedMode = false

    init {
        viewModelScope.launch {
            configManager.multiServerStateFlow.collect { state ->
                val labels = buildLabelMap(state)
                _uiState.update { current ->
                    val nextMode = when {
                        !hasInitializedMode -> {
                            hasInitializedMode = true
                            if (isSettings && !startInAddMode && state.servers.isNotEmpty()) {
                                SetupMode.SERVER_LIST
                            } else {
                                SetupMode.WIZARD
                            }
                        }
                        current.mode == SetupMode.SERVER_LIST && state.servers.isEmpty() -> {
                            SetupMode.WIZARD
                        }
                        else -> current.mode
                    }
                    current.copy(
                        mode = nextMode,
                        servers = state.servers,
                        serverLabels = labels,
                        activeServerId = state.activeConfig.id
                    )
                }
            }
        }
    }

    private fun buildLabelMap(state: MultiServerState): Map<String, String> {
        return state.servers.associate { cfg -> cfg.id to state.displayLabel(cfg) }
    }

    fun startAddServer() {
        _uiState.update {
            it.copy(
                mode = SetupMode.WIZARD,
                editingServerId = null,
                launchedDirectlyIntoWizard = false,
                currentStep = 0,
                displayName = "",
                serverUrl = "",
                username = "",
                password = "",
                token = "",
                testResult = null
            )
        }
    }

    fun startEditServer(serverId: String) {
        val target = _uiState.value.servers.firstOrNull { it.id == serverId } ?: return
        _uiState.update {
            it.copy(
                mode = SetupMode.WIZARD,
                editingServerId = target.id,
                launchedDirectlyIntoWizard = false,
                currentStep = 0,
                displayName = target.name,
                serverUrl = target.serverUrl,
                username = target.username,
                password = target.password,
                token = target.token,
                testResult = null
            )
        }
    }

    fun selectActiveServer(serverId: String) {
        if (serverId.isBlank()) return
        viewModelScope.launch {
            configManager.setActiveServer(serverId)
        }
    }

    fun deleteServer(serverId: String) {
        if (serverId.isBlank()) return
        viewModelScope.launch {
            val wasActive = _uiState.value.activeServerId == serverId
            val hasRemaining = configManager.removeServer(serverId)
            if (wasActive || !hasRemaining) {
                if (!hasRemaining) {
                    SratimDataCache.clearAll()
                }
                NetworkClient.invalidateCaches()
            }
        }
    }

    fun onDisplayNameChange(value: String) {
        _uiState.update { it.copy(displayName = value) }
    }

    fun onServerUrlChange(value: String) {
        _uiState.update { it.copy(serverUrl = value, testResult = null) }
    }

    fun onUsernameChange(value: String) {
        _uiState.update { it.copy(username = value, testResult = null) }
    }

    fun onPasswordChange(value: String) {
        _uiState.update { it.copy(password = value, testResult = null) }
    }

    fun nextStep() {
        if (_uiState.value.currentStep < 2) {
            _uiState.update { it.copy(currentStep = it.currentStep + 1) }
        } else {
            saveConfig()
        }
    }

    fun previousStep() {
        if (_uiState.value.currentStep > 0) {
            _uiState.update { it.copy(currentStep = it.currentStep - 1, testResult = null) }
        }
    }

    /**
     * Handles system/UI Back from the wizard or list. Returns `true` if handled internally
     * (e.g. stepping back in wizard or returning from wizard to the Settings server list),
     * or `false` if the caller should pop the Settings route.
     */
    fun handleBack(): Boolean {
        val state = _uiState.value
        if (state.mode == SetupMode.WIZARD) {
            if (state.currentStep > 0) {
                previousStep()
                return true
            }
            if (isSettings && !state.launchedDirectlyIntoWizard && state.servers.isNotEmpty()) {
                _uiState.update {
                    it.copy(
                        mode = SetupMode.SERVER_LIST,
                        editingServerId = null,
                        testResult = null
                    )
                }
                return true
            }
        }
        return false
    }

    fun testConnection() {
        val serverUrl = _uiState.value.serverUrl
        val username = _uiState.value.username
        val password = _uiState.value.password

        if (serverUrl.isBlank()) return

        viewModelScope.launch {
            _uiState.update { it.copy(isTesting = true, testResult = null) }
            val api = withContext(Dispatchers.IO) {
                NetworkClient.invalidateCaches()
                NetworkClient.createApi(application, serverUrl)
            }
            if (api == null) {
                _uiState.update { it.copy(isTesting = false, testResult = ConnectionResult.Error("Invalid URL")) }
                return@launch
            }

            try {
                val response = withContext(Dispatchers.IO) {
                    api.login(LoginRequest(username, password))
                }
                val loginResponse = response.body()

                if (response.isSuccessful && loginResponse?.success == true) {
                    val token = loginResponse.token
                    if (!token.isNullOrBlank()) {
                        _uiState.update { it.copy(isTesting = false, testResult = ConnectionResult.Success, token = token) }
                    } else {
                        _uiState.update { it.copy(isTesting = false, testResult = ConnectionResult.Error("Server returned success but no session token")) }
                    }
                } else {
                    val errorMsg = loginResponse?.error ?: loginResponse?.token ?: "Invalid credentials"
                    Log.w("SetupViewModel", "Login failed: $errorMsg")
                    _uiState.update { it.copy(isTesting = false, testResult = ConnectionResult.Error(errorMsg)) }
                }
            } catch (_: Exception) {
                _uiState.update { it.copy(isTesting = false, testResult = ConnectionResult.Error("Connection failed")) }
            }
        }
    }

    private fun saveConfig() {
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            val state = _uiState.value
            val configId = state.editingServerId ?: UUID.randomUUID().toString()
            val config = Config(
                id = configId,
                name = state.displayName.trim(),
                serverUrl = state.serverUrl.trim(),
                username = state.username.trim(),
                password = state.password,
                token = state.token
            )
            SratimDataCache.ensureSession(config)
            NetworkClient.invalidateCaches()
            configManager.saveServer(config, setActive = true)
            _uiState.update {
                it.copy(
                    isSaving = false,
                    editingServerId = null,
                    isComplete = true
                )
            }
        }
    }
}
