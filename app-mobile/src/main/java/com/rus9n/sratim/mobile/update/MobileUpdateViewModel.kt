package com.rus9n.sratim.mobile.update

import android.app.Application
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallErrorCode
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import com.google.android.play.core.install.InstallException
import com.google.android.play.core.ktx.requestAppUpdateInfo
import com.rus9n.sratim.core.data.ConfigManager
import com.rus9n.sratim.core.update.AppVersionComparator
import com.rus9n.sratim.mobile.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MobileUpdateUiState(
    val isChecking: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadProgress: Float? = null,
    val isDownloaded: Boolean = false,
    val statusMessage: String? = null
)

class MobileUpdateViewModel(
    application: Application,
    private val configManager: ConfigManager
) : AndroidViewModel(application) {

    private val appUpdateManager: AppUpdateManager = AppUpdateManagerFactory.create(application)

    private val _uiState = MutableStateFlow(MobileUpdateUiState())
    val uiState: StateFlow<MobileUpdateUiState> = _uiState.asStateFlow()

    private var activePromptVersionCode: Int? = null
    private var checkInFlight: Boolean = false

    private val installStateListener = InstallStateUpdatedListener { state ->
        when (state.installStatus()) {
            InstallStatus.DOWNLOADING -> {
                val total = state.totalBytesToDownload()
                val progress = if (total > 0L) {
                    (state.bytesDownloaded().toFloat() / total.toFloat()).coerceIn(0f, 1f)
                } else {
                    null
                }
                _uiState.update {
                    it.copy(
                        isDownloading = true,
                        downloadProgress = progress,
                        isDownloaded = false,
                        statusMessage = "Downloading update…"
                    )
                }
            }

            InstallStatus.DOWNLOADED -> {
                _uiState.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = 1f,
                        isDownloaded = true,
                        statusMessage = "Update ready to install"
                    )
                }
            }

            InstallStatus.INSTALLED -> {
                _uiState.update {
                    MobileUpdateUiState()
                }
            }

            InstallStatus.FAILED, InstallStatus.CANCELED -> {
                _uiState.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = null,
                        statusMessage = if (state.installStatus() == InstallStatus.FAILED) {
                            "Update download failed"
                        } else {
                            null
                        }
                    )
                }
            }

            else -> Unit
        }
    }

    init {
        appUpdateManager.registerListener(installStateListener)
    }

    override fun onCleared() {
        appUpdateManager.unregisterListener(installStateListener)
    }

    /**
     * Checks Google Play for a Flexible update.
     * - Always detects an already-downloaded update so a pending restart banner is never lost.
     * - Automatic checks (`forceManual = false`) skip debug builds, throttle to once per 60 minutes,
     *   and respect the 12-hour snooze window per version code.
     * - Manual checks (`forceManual = true`) bypass throttle and snooze and surface clear status feedback.
     */
    fun checkForUpdate(
        launcher: ActivityResultLauncher<IntentSenderRequest>,
        forceManual: Boolean = false
    ) {
        if (checkInFlight) return
        if (!forceManual && BuildConfig.DEBUG) return

        viewModelScope.launch {
            checkInFlight = true
            try {
                val nowMs = System.currentTimeMillis()
                val prefs = configManager.getUpdatePrefs()

                if (forceManual) {
                    _uiState.update { it.copy(isChecking = true, statusMessage = "Checking Google Play…") }
                }

                // Always query Play if a download might already be waiting, or if manual / throttle elapsed.
                val throttled = !forceManual && AppVersionComparator.shouldThrottleCheck(prefs.lastCheckMs, nowMs)
                val info: AppUpdateInfo = try {
                    appUpdateManager.requestAppUpdateInfo()
                } catch (e: Exception) {
                    Log.d(TAG, "Play update check unavailable: ${e.message}")
                    if (forceManual) {
                        val friendly = when {
                            e is InstallException && e.errorCode == InstallErrorCode.ERROR_APP_NOT_OWNED ->
                                "Updates require a Google Play install"
                            e is InstallException && e.errorCode == InstallErrorCode.ERROR_API_NOT_AVAILABLE ->
                                "Google Play updates unavailable on this device"
                            else -> "Unable to check Google Play right now"
                        }
                        _uiState.update { it.copy(isChecking = false, statusMessage = friendly) }
                    }
                    return@launch
                }

                // Always surface a downloaded update immediately, regardless of throttle or snooze.
                if (info.installStatus() == InstallStatus.DOWNLOADED) {
                    _uiState.update {
                        it.copy(
                            isChecking = false,
                            isDownloading = false,
                            isDownloaded = true,
                            statusMessage = "Update ready to install"
                        )
                    }
                    return@launch
                }

                if (throttled) {
                    return@launch
                }

                configManager.recordUpdateCheckTime(nowMs)

                val available = info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE &&
                    info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)

                if (!available) {
                    if (forceManual) {
                        _uiState.update { it.copy(isChecking = false, statusMessage = "You're up to date") }
                    }
                    return@launch
                }

                val versionCode = info.availableVersionCode()
                val versionKey = "play_$versionCode"
                if (!forceManual && AppVersionComparator.isSnoozed(versionKey, prefs.snoozedVersion, prefs.snoozedUntilMs, nowMs)) {
                    return@launch
                }

                activePromptVersionCode = versionCode
                if (forceManual) {
                    configManager.clearUpdateSnooze()
                    _uiState.update { it.copy(isChecking = false, statusMessage = "Starting update…") }
                }

                val started = appUpdateManager.startUpdateFlowForResult(
                    info,
                    launcher,
                    AppUpdateOptions.defaultOptions(AppUpdateType.FLEXIBLE)
                )
                if (!started && forceManual) {
                    _uiState.update { it.copy(isChecking = false, statusMessage = "Unable to launch Play update") }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Flexible update flow error: ${e.message}")
                if (forceManual) {
                    _uiState.update { it.copy(isChecking = false, statusMessage = "Update check failed") }
                }
            } finally {
                checkInFlight = false
                if (_uiState.value.isChecking) {
                    _uiState.update { it.copy(isChecking = false) }
                }
            }
        }
    }

    /**
     * Called when the user dismisses Google Play's update bottom sheet (`RESULT_CANCELED`).
     * Snoozes this version for 12 hours; any newer Play version code overrides the snooze.
     */
    fun onUpdateFlowDismissed() {
        val code = activePromptVersionCode ?: return
        activePromptVersionCode = null
        val versionKey = "play_$code"
        val untilMs = System.currentTimeMillis() + AppVersionComparator.SNOOZE_DURATION_MS
        viewModelScope.launch {
            configManager.snoozeUpdateVersion(versionKey, untilMs)
        }
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun onUpdateFlowAccepted() {
        activePromptVersionCode = null
    }

    fun completeUpdate() {
        appUpdateManager.completeUpdate()
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    companion object {
        private const val TAG = "MobileUpdateVM"
    }
}
