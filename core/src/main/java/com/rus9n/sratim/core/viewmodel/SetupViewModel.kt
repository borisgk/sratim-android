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
import com.rus9n.sratim.core.network.LanServerDiscovery
import com.rus9n.sratim.core.network.LoginRequest
import com.rus9n.sratim.core.network.NetworkClient
import com.rus9n.sratim.core.pairing.LanPairingClient
import com.rus9n.sratim.core.pairing.LanPairingServer
import com.rus9n.sratim.core.pairing.PairingServerEntryDto
import com.rus9n.sratim.core.pairing.PairingSubmitResponseDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

enum class SetupMode {
    AUTO_DISCOVERY,
    QR_PAIRING,
    SERVER_LIST,
    WIZARD
}

data class SendToTvUiState(
    val isConnectingToTv: Boolean = false,
    val target: LanPairingClient.ParsedPairingTarget? = null,
    val tvDeviceName: String = "",
    val tvPublicKey: String = "",
    val selectedServerIds: Set<String> = emptySet(),
    val isSending: Boolean = false,
    val errorMessage: String? = null,
    val successMessage: String? = null,
    val showManualUrlDialog: Boolean = false
)

data class SetupUiState(
    val mode: SetupMode = SetupMode.AUTO_DISCOVERY,
    val servers: List<Config> = emptyList(),
    val serverLabels: Map<String, String> = emptyMap(),
    val activeServerId: String = "",
    val editingServerId: String? = null,
    val launchedDirectlyIntoWizard: Boolean = false,
    val wizardReturnMode: SetupMode? = null,
    val isScanningLan: Boolean = false,
    val scanCheckedHosts: Int = 0,
    val scanTotalHosts: Int = 0,
    val autoDiscoveryNotice: String? = null,
    val qrPairingUrl: String? = null,
    val qrLocalAddressLabel: String? = null,
    val qrExpiresAtEpochMs: Long = 0L,
    val qrPhoneConnected: Boolean = false,
    val qrIsVerifying: Boolean = false,
    val qrError: String? = null,
    val sendToTv: SendToTvUiState = SendToTvUiState(),
    val currentStep: Int = 0,
    val displayName: String = "",
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val token: String = "",
    val isSaving: Boolean = false,
    val isTesting: Boolean = false,
    val loginCooldownSeconds: Int = 0,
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
    private val startInAddMode: Boolean = false,
    private val preferQrForAdd: Boolean = false
) : AndroidViewModel(application) {

    private val defaultAddMode: SetupMode
        get() = if (preferQrForAdd) SetupMode.QR_PAIRING else SetupMode.WIZARD

    private val _uiState = MutableStateFlow(
        SetupUiState(
            mode = when {
                !isSettings -> SetupMode.AUTO_DISCOVERY
                !startInAddMode -> SetupMode.SERVER_LIST
                else -> if (preferQrForAdd) SetupMode.QR_PAIRING else SetupMode.WIZARD
            },
            launchedDirectlyIntoWizard = !isSettings || startInAddMode
        )
    )
    val uiState: StateFlow<SetupUiState> = _uiState.asStateFlow()

    private var hasInitializedMode = false
    private var scanJob: Job? = null
    private var cooldownJob: Job? = null
    private var pairingServer: LanPairingServer? = null

    init {
        if (isSettings && startInAddMode && preferQrForAdd) {
            startOrRefreshQrSession()
        }

        viewModelScope.launch {
            configManager.multiServerStateFlow.collect { state ->
                val labels = buildLabelMap(state)
                var enteredQrMode = false

                _uiState.update { current ->
                    val nextMode = when {
                        !hasInitializedMode -> {
                            hasInitializedMode = true
                            when {
                                !isSettings -> {
                                    if (state.servers.isEmpty()) SetupMode.AUTO_DISCOVERY else defaultAddMode
                                }
                                !startInAddMode && state.servers.isNotEmpty() -> SetupMode.SERVER_LIST
                                else -> defaultAddMode
                            }
                        }
                        current.mode == SetupMode.SERVER_LIST && state.servers.isEmpty() -> {
                            if (!isSettings) SetupMode.AUTO_DISCOVERY else defaultAddMode
                        }
                        else -> current.mode
                    }

                    if (nextMode == SetupMode.QR_PAIRING && current.mode != SetupMode.QR_PAIRING) {
                        enteredQrMode = true
                    }

                    current.copy(
                        mode = nextMode,
                        servers = state.servers,
                        serverLabels = labels,
                        activeServerId = state.activeConfig.id
                    )
                }

                if (enteredQrMode || (_uiState.value.mode == SetupMode.QR_PAIRING && pairingServer == null && _uiState.value.qrError == null)) {
                    startOrRefreshQrSession()
                }
            }
        }
    }

    override fun onCleared() {
        cooldownJob?.cancel()
        stopQrPairingServer()
    }

    private fun startLoginCooldown(seconds: Int) {
        val clamped = seconds.coerceAtLeast(1)
        cooldownJob?.cancel()
        _uiState.update { it.copy(loginCooldownSeconds = clamped) }
        cooldownJob = viewModelScope.launch {
            var remaining = clamped
            while (remaining > 0) {
                delay(1.seconds)
                remaining -= 1
                _uiState.update { state ->
                    if (remaining > 0) {
                        state.copy(loginCooldownSeconds = remaining)
                    } else {
                        state.copy(loginCooldownSeconds = 0)
                    }
                }
            }
        }
    }

    private fun clearLoginCooldown() {
        cooldownJob?.cancel()
        cooldownJob = null
        if (_uiState.value.loginCooldownSeconds != 0) {
            _uiState.update { it.copy(loginCooldownSeconds = 0) }
        }
    }

    private fun buildLabelMap(state: MultiServerState): Map<String, String> {
        return state.servers.associate { cfg -> cfg.id to state.displayLabel(cfg) }
    }

    /**
     * Initiates an automatic LAN scan on port 8000 using default `localtv:localtv` credentials.
     * If a server is discovered, saves and activates it immediately; otherwise falls back to
     * QR pairing (on TV) or the standard manual wizard (on mobile).
     */
    fun startLanScan() {
        if (_uiState.value.isScanningLan) return
        stopQrPairingServer()
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    mode = SetupMode.AUTO_DISCOVERY,
                    isScanningLan = true,
                    scanCheckedHosts = 0,
                    scanTotalHosts = 0,
                    autoDiscoveryNotice = null
                )
            }

            try {
                val discovered = LanServerDiscovery.discoverFirstServer(
                    context = application,
                    onProgress = { checked, total ->
                        _uiState.update { state ->
                            if (state.isScanningLan) {
                                state.copy(scanCheckedHosts = checked, scanTotalHosts = total)
                            } else {
                                state
                            }
                        }
                    }
                )

                if (discovered != null) {
                    SratimDataCache.ensureSession(discovered)
                    NetworkClient.invalidateCaches()
                    configManager.saveServer(discovered, setActive = true)
                    _uiState.update {
                        it.copy(
                            isScanningLan = false,
                            editingServerId = null,
                            isComplete = true
                        )
                    }
                } else if (preferQrForAdd) {
                    _uiState.update {
                        it.copy(
                            isScanningLan = false,
                            mode = SetupMode.QR_PAIRING,
                            autoDiscoveryNotice = "No default local server found. Scan the QR code with your phone, or enter details with your remote."
                        )
                    }
                    startOrRefreshQrSession()
                } else {
                    _uiState.update {
                        it.copy(
                            isScanningLan = false,
                            mode = SetupMode.WIZARD,
                            wizardReturnMode = SetupMode.AUTO_DISCOVERY,
                            currentStep = 0,
                            autoDiscoveryNotice = "No local server found on your network. Please enter your server details manually."
                        )
                    }
                }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(isScanningLan = false) }
                throw ce
            } catch (_: Exception) {
                if (preferQrForAdd) {
                    _uiState.update {
                        it.copy(
                            isScanningLan = false,
                            mode = SetupMode.QR_PAIRING,
                            autoDiscoveryNotice = "Could not find a local server automatically. Scan the QR code with your phone, or use your remote."
                        )
                    }
                    startOrRefreshQrSession()
                } else {
                    _uiState.update {
                        it.copy(
                            isScanningLan = false,
                            mode = SetupMode.WIZARD,
                            wizardReturnMode = SetupMode.AUTO_DISCOVERY,
                            currentStep = 0,
                            autoDiscoveryNotice = "Could not find a local server automatically. Please set up manually."
                        )
                    }
                }
            }
        }
    }

    fun cancelLanScan() {
        scanJob?.cancel()
        scanJob = null
        _uiState.update {
            it.copy(
                isScanningLan = false,
                scanCheckedHosts = 0,
                scanTotalHosts = 0
            )
        }
    }

    /**
     * Cancels any in-progress LAN scan (or declines the initial prompt) and enters the standard manual setup wizard.
     */
    fun skipAutoDiscoveryToManualSetup() {
        scanJob?.cancel()
        scanJob = null
        stopQrPairingServer()
        _uiState.update {
            it.copy(
                isScanningLan = false,
                mode = SetupMode.WIZARD,
                wizardReturnMode = SetupMode.AUTO_DISCOVERY,
                editingServerId = null,
                currentStep = 0,
                autoDiscoveryNotice = null
            )
        }
    }

    /**
     * Enters QR code pairing mode and starts (or refreshes) the ephemeral LAN pairing listener.
     */
    fun startQrPairing(clearNotice: Boolean = true) {
        scanJob?.cancel()
        scanJob = null
        _uiState.update {
            it.copy(
                isScanningLan = false,
                mode = SetupMode.QR_PAIRING,
                editingServerId = null,
                autoDiscoveryNotice = if (clearNotice) null else it.autoDiscoveryNotice
            )
        }
        startOrRefreshQrSession()
    }

    fun refreshQrPairing() {
        startOrRefreshQrSession()
    }

    fun switchFromQrToManualSetup() {
        stopQrPairingServer()
        _uiState.update {
            it.copy(
                mode = SetupMode.WIZARD,
                wizardReturnMode = SetupMode.QR_PAIRING,
                editingServerId = null,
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

    private fun startOrRefreshQrSession() {
        stopQrPairingServer()
        viewModelScope.launch(Dispatchers.IO) {
            val server = LanPairingServer.start(
                context = application,
                onClientConnected = {
                    _uiState.update { state ->
                        if (state.mode == SetupMode.QR_PAIRING) {
                            state.copy(qrPhoneConnected = true)
                        } else {
                            state
                        }
                    }
                },
                onVerifyingChanged = { verifying ->
                    _uiState.update { state ->
                        if (state.mode == SetupMode.QR_PAIRING) {
                            state.copy(qrIsVerifying = verifying)
                        } else {
                            state
                        }
                    }
                },
                onSubmitServers = { entries ->
                    validateAndSavePairedServers(entries)
                },
                onPairingCompleted = {
                    pairingServer = null
                    _uiState.update {
                        it.copy(
                            qrPairingUrl = null,
                            qrIsVerifying = false,
                            editingServerId = null,
                            isComplete = true
                        )
                    }
                },
                onExpired = {
                    pairingServer = null
                    _uiState.update { state ->
                        if (state.mode == SetupMode.QR_PAIRING) {
                            state.copy(
                                qrPairingUrl = null,
                                qrPhoneConnected = false,
                                qrIsVerifying = false,
                                qrError = "QR code expired after 5 minutes. Select Refresh QR Code to generate a new one."
                            )
                        } else {
                            state
                        }
                    }
                }
            )

            if (_uiState.value.mode != SetupMode.QR_PAIRING) {
                server?.stop()
                return@launch
            }

            if (server != null) {
                pairingServer = server
                _uiState.update {
                    it.copy(
                        qrPairingUrl = server.pairingUrl,
                        qrLocalAddressLabel = "${server.localIp}:${server.port}",
                        qrExpiresAtEpochMs = server.expiresAtEpochMs,
                        qrPhoneConnected = false,
                        qrIsVerifying = false,
                        qrError = null
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        qrPairingUrl = null,
                        qrLocalAddressLabel = null,
                        qrExpiresAtEpochMs = 0L,
                        qrPhoneConnected = false,
                        qrIsVerifying = false,
                        qrError = "No local Wi-Fi or Ethernet connection detected. Connect to your home network and press Refresh, or enter details using your remote."
                    )
                }
            }
        }
    }

    private fun stopQrPairingServer() {
        pairingServer?.stop()
        pairingServer = null
        _uiState.update {
            it.copy(
                qrPairingUrl = null,
                qrLocalAddressLabel = null,
                qrExpiresAtEpochMs = 0L,
                qrPhoneConnected = false,
                qrIsVerifying = false,
                qrError = null
            )
        }
    }

    private suspend fun validateAndSavePairedServers(
        entries: List<PairingServerEntryDto>
    ): PairingSubmitResponseDto {
        val verifiedEntries = ArrayList<ConfigManager.PairedServerUpsertEntry>(entries.size)

        for (entry in entries) {
            val rawUrl = entry.serverUrl.trim()
            val rawUser = entry.username.trim()
            val rawPass = entry.password
            val rawName = entry.name.trim()

            if (rawUrl.isEmpty() || rawUser.isEmpty() || rawPass.isEmpty()) {
                return PairingSubmitResponseDto(
                    ok = false,
                    error = "Server address, username, and password are required."
                )
            }

            val probeCfg = Config(serverUrl = rawUrl, username = rawUser, password = rawPass)
            val api = NetworkClient.createApi(application, rawUrl)
                ?: return PairingSubmitResponseDto(
                    ok = false,
                    error = "Invalid server URL: ${probeCfg.cleanHost}"
                )

            val loginResult = try {
                api.login(LoginRequest(rawUser, rawPass))
            } catch (_: Exception) {
                return PairingSubmitResponseDto(
                    ok = false,
                    error = "TV could not reach ${probeCfg.cleanHost}. Check the server address and network."
                )
            }

            val body = loginResult.body()
            val token = body?.token
            if (!loginResult.isSuccessful || body?.success != true || token.isNullOrBlank()) {
                val failure = AuthSessionHelper.parseLoginFailure(loginResult)
                return PairingSubmitResponseDto(
                    ok = false,
                    error = "${probeCfg.cleanHost}: ${failure.message}"
                )
            }

            verifiedEntries.add(
                ConfigManager.PairedServerUpsertEntry(
                    config = Config(
                        name = rawName,
                        serverUrl = rawUrl,
                        username = rawUser,
                        password = rawPass,
                        token = token.trim()
                    ),
                    makeActive = entry.makeActive
                )
            )
        }

        val upsertResult = configManager.upsertPairedServers(verifiedEntries)
        AuthSessionHelper.clearAllBackoffs()
        SratimDataCache.ensureSession(upsertResult.activeConfig)
        NetworkClient.invalidateCaches()

        return PairingSubmitResponseDto(
            ok = true,
            savedCount = verifiedEntries.size,
            activeLabel = upsertResult.activeDisplayLabel
        )
    }

    fun startAddServer() {
        clearLoginCooldown()
        if (preferQrForAdd) {
            _uiState.update {
                it.copy(
                    mode = SetupMode.QR_PAIRING,
                    editingServerId = null,
                    launchedDirectlyIntoWizard = false,
                    autoDiscoveryNotice = null,
                    testResult = null
                )
            }
            startOrRefreshQrSession()
        } else {
            stopQrPairingServer()
            _uiState.update {
                it.copy(
                    mode = SetupMode.WIZARD,
                    wizardReturnMode = SetupMode.SERVER_LIST,
                    editingServerId = null,
                    launchedDirectlyIntoWizard = false,
                    autoDiscoveryNotice = null,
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
    }

    fun startEditServer(serverId: String) {
        val target = _uiState.value.servers.firstOrNull { it.id == serverId } ?: return
        clearLoginCooldown()
        stopQrPairingServer()
        _uiState.update {
            it.copy(
                mode = SetupMode.WIZARD,
                wizardReturnMode = SetupMode.SERVER_LIST,
                editingServerId = target.id,
                launchedDirectlyIntoWizard = false,
                autoDiscoveryNotice = null,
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
        val targetServer = _uiState.value.servers.firstOrNull { it.id == serverId }
        val wasActive = _uiState.value.activeServerId == serverId
        viewModelScope.launch {
            AuthSessionHelper.clearBackoff(serverId)
            val hasRemaining = configManager.removeServer(serverId)
            if (wasActive || !hasRemaining) {
                SratimDataCache.clearAll()
                NetworkClient.invalidateCaches()
                withContext(Dispatchers.IO) {
                    NetworkClient.evictHttpCache()
                }
            }
            if (targetServer != null && targetServer.token.isNotBlank()) {
                AuthSessionHelper.logoutBestEffortAsync(application, targetServer)
            }
        }
    }

    // --- Mobile Companion: Send to TV ---

    fun onTvPairingUrlScanned(rawQrValue: String) {
        val parsed = LanPairingClient.parsePairingUrl(rawQrValue)
        parsed.onFailure { err ->
            _uiState.update {
                it.copy(
                    sendToTv = SendToTvUiState(
                        errorMessage = err.message ?: "Invalid TV pairing QR code."
                    )
                )
            }
            return
        }

        val target = parsed.getOrThrow()
        _uiState.update {
            it.copy(
                sendToTv = SendToTvUiState(
                    isConnectingToTv = true,
                    target = target
                )
            )
        }

        viewModelScope.launch {
            val infoResult = LanPairingClient.fetchPairingInfo(application, target)
            infoResult.fold(
                onSuccess = { info ->
                    val allIds = _uiState.value.servers.map { srv -> srv.id }.toSet()
                    _uiState.update { state ->
                        state.copy(
                            sendToTv = SendToTvUiState(
                                isConnectingToTv = false,
                                target = target,
                                tvDeviceName = info.deviceName.ifBlank { "Android TV" },
                                tvPublicKey = info.publicKey,
                                selectedServerIds = allIds
                            )
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update { state ->
                        state.copy(
                            sendToTv = SendToTvUiState(
                                isConnectingToTv = false,
                                errorMessage = err.message ?: "Could not connect to TV."
                            )
                        )
                    }
                }
            )
        }
    }

    fun openManualPairingUrlDialog() {
        _uiState.update {
            it.copy(
                sendToTv = SendToTvUiState(showManualUrlDialog = true)
            )
        }
    }

    fun onSendToTvScannerError(message: String) {
        _uiState.update {
            it.copy(
                sendToTv = SendToTvUiState(
                    showManualUrlDialog = true,
                    errorMessage = message
                )
            )
        }
    }

    fun toggleSendToTvServerSelection(serverId: String) {
        _uiState.update { state ->
            val currentIds = state.sendToTv.selectedServerIds
            val updatedIds = if (serverId in currentIds) {
                currentIds - serverId
            } else {
                currentIds + serverId
            }
            state.copy(
                sendToTv = state.sendToTv.copy(
                    selectedServerIds = updatedIds,
                    errorMessage = null
                )
            )
        }
    }

    fun confirmSendSelectedServersToTv() {
        val current = _uiState.value
        val sendState = current.sendToTv
        val target = sendState.target ?: return
        if (sendState.isSending || sendState.tvPublicKey.isBlank()) return

        val selectedServers = current.servers.filter { it.id in sendState.selectedServerIds }
        if (selectedServers.isEmpty()) {
            _uiState.update {
                it.copy(
                    sendToTv = it.sendToTv.copy(errorMessage = "Select at least one server to send.")
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                sendToTv = it.sendToTv.copy(
                    isSending = true,
                    errorMessage = null
                )
            )
        }

        viewModelScope.launch {
            val result = LanPairingClient.pushServersToTv(
                context = application,
                target = target,
                publicKeyBase64 = sendState.tvPublicKey,
                servers = selectedServers,
                preferredActiveServerId = current.activeServerId
            )

            result.fold(
                onSuccess = { resp ->
                    val countLabel = if (resp.savedCount == 1) "1 server" else "${resp.savedCount} servers"
                    _uiState.update { state ->
                        state.copy(
                            sendToTv = SendToTvUiState(
                                tvDeviceName = sendState.tvDeviceName,
                                successMessage = "Sent $countLabel to ${sendState.tvDeviceName}."
                            )
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update { state ->
                        state.copy(
                            sendToTv = state.sendToTv.copy(
                                isSending = false,
                                errorMessage = err.message ?: "Failed to configure TV."
                            )
                        )
                    }
                }
            )
        }
    }

    fun dismissSendToTvDialog() {
        _uiState.update { it.copy(sendToTv = SendToTvUiState()) }
    }

    // --- Manual Wizard Inputs ---

    fun onDisplayNameChange(value: String) {
        _uiState.update { it.copy(displayName = value) }
    }

    fun onServerUrlChange(value: String) {
        clearLoginCooldown()
        _uiState.update { it.copy(serverUrl = value, testResult = null, autoDiscoveryNotice = null) }
    }

    fun onUsernameChange(value: String) {
        clearLoginCooldown()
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
     * Handles system/UI Back from discovery, QR pairing, wizard, or server list.
     * Returns `true` if handled internally, or `false` if the caller should pop the route.
     */
    fun handleBack(): Boolean {
        val state = _uiState.value
        if (state.mode == SetupMode.AUTO_DISCOVERY && state.isScanningLan) {
            cancelLanScan()
            return true
        }

        if (state.mode == SetupMode.QR_PAIRING) {
            stopQrPairingServer()
            if (isSettings && !state.launchedDirectlyIntoWizard && state.servers.isNotEmpty()) {
                _uiState.update {
                    it.copy(
                        mode = SetupMode.SERVER_LIST,
                        editingServerId = null,
                        autoDiscoveryNotice = null
                    )
                }
                return true
            }
            if (!isSettings && state.servers.isEmpty()) {
                _uiState.update {
                    it.copy(
                        mode = SetupMode.AUTO_DISCOVERY,
                        autoDiscoveryNotice = null
                    )
                }
                return true
            }
            return false
        }

        if (state.mode == SetupMode.WIZARD) {
            if (state.currentStep > 0) {
                previousStep()
                return true
            }
            if (state.wizardReturnMode == SetupMode.QR_PAIRING) {
                startQrPairing(clearNotice = false)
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
            if (!isSettings && state.servers.isEmpty()) {
                _uiState.update {
                    it.copy(
                        mode = SetupMode.AUTO_DISCOVERY,
                        autoDiscoveryNotice = null,
                        testResult = null
                    )
                }
                return true
            }
        }
        return false
    }

    fun testConnection() {
        val current = _uiState.value
        val serverUrl = current.serverUrl
        val username = current.username
        val password = current.password

        if (serverUrl.isBlank() || current.isTesting || current.loginCooldownSeconds > 0) return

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
                    val token = loginResponse.token?.trim()
                    if (!token.isNullOrBlank()) {
                        clearLoginCooldown()
                        _uiState.update { it.copy(isTesting = false, testResult = ConnectionResult.Success, token = token) }
                    } else {
                        _uiState.update { it.copy(isTesting = false, testResult = ConnectionResult.Error("Server returned success but no session token")) }
                    }
                } else {
                    val failure = AuthSessionHelper.parseLoginFailure(response)
                    Log.w("SetupViewModel", "Login failed (HTTP ${response.code()}): ${failure.message}")
                    if (failure.isRateLimited) {
                        startLoginCooldown(failure.retryAfterSeconds)
                    }
                    _uiState.update { it.copy(isTesting = false, testResult = ConnectionResult.Error(failure.message)) }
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
            AuthSessionHelper.clearBackoff(configId)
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
