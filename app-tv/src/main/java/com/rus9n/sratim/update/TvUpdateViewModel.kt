package com.rus9n.sratim.update

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rus9n.sratim.BuildConfig
import com.rus9n.sratim.core.data.ConfigManager
import com.rus9n.sratim.core.update.AppVersionComparator
import com.rus9n.sratim.core.update.GitHubReleaseChecker
import com.rus9n.sratim.core.update.ReleaseCheckResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TvUpdateUiState(
    val availableVersion: String? = null,
    val isChecking: Boolean = false,
    val statusMessage: String? = null
)

class TvUpdateViewModel(
    application: Application,
    private val configManager: ConfigManager
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(TvUpdateUiState())
    val uiState: StateFlow<TvUpdateUiState> = _uiState.asStateFlow()

    private var checkInFlight: Boolean = false

    /**
     * Checks GitHub Releases for a newer version of Sratim.
     * - Automatic checks (`forceManual = false`) skip debug builds, enforce the 60-minute throttle,
     *   wait for the 30-minute TV propagation delay after `published_at`, respect the 12-hour snooze,
     *   and fail silently if GitHub is unreachable.
     * - Manual checks (`forceManual = true`) bypass throttle, delay, and snooze and show status text.
     */
    fun checkForUpdate(forceManual: Boolean = false) {
        if (checkInFlight) return
        if (!forceManual && BuildConfig.DEBUG) return

        viewModelScope.launch {
            checkInFlight = true
            try {
                if (forceManual) {
                    _uiState.update { it.copy(isChecking = true, statusMessage = "Checking for updates…") }
                }

                val result = GitHubReleaseChecker.checkLatestRelease(
                    context = getApplication(),
                    configManager = configManager,
                    currentVersionName = BuildConfig.VERSION_NAME,
                    forceManual = forceManual,
                    propagationDelayMs = AppVersionComparator.TV_PROPAGATION_DELAY_MS
                )

                when (result) {
                    is ReleaseCheckResult.UpdateAvailable -> {
                        if (forceManual) {
                            configManager.clearUpdateSnooze()
                        }
                        _uiState.update {
                            it.copy(
                                availableVersion = result.versionTag,
                                isChecking = false,
                                statusMessage = if (forceManual) {
                                    "Update available: ${result.versionTag}"
                                } else {
                                    null
                                }
                            )
                        }
                    }

                    ReleaseCheckResult.UpToDate -> {
                        _uiState.update {
                            it.copy(
                                availableVersion = null,
                                isChecking = false,
                                statusMessage = if (forceManual) {
                                    "You're up to date (v${BuildConfig.VERSION_NAME})"
                                } else {
                                    null
                                }
                            )
                        }
                    }

                    ReleaseCheckResult.Deferred -> {
                        _uiState.update { it.copy(isChecking = false) }
                    }

                    is ReleaseCheckResult.Error -> {
                        _uiState.update {
                            it.copy(
                                isChecking = false,
                                statusMessage = if (forceManual) result.message else null
                            )
                        }
                    }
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
     * Snoozes the currently prompted version for 12 hours. A newer version will override the snooze.
     */
    fun snoozeAvailableUpdate() {
        val version = _uiState.value.availableVersion ?: return
        val untilMs = System.currentTimeMillis() + AppVersionComparator.SNOOZE_DURATION_MS
        _uiState.update { it.copy(availableVersion = null, statusMessage = null) }
        viewModelScope.launch {
            configManager.snoozeUpdateVersion(version, untilMs)
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    companion object {
        private const val TAG = "TvUpdateVM"

        fun openPlayStoreForUpdate(context: Context) {
            // Always point to the real Google Play package ID even when testing from a .debug build
            val playPackageId = BuildConfig.APPLICATION_ID.removeSuffix(".debug")
            val marketIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("market://details?id=$playPackageId")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            try {
                context.startActivity(marketIntent)
            } catch (_: ActivityNotFoundException) {
                val webIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$playPackageId")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(webIntent)
                } catch (e: Exception) {
                    Log.w(TAG, "Unable to open Google Play Store: ${e.message}")
                }
            }
        }
    }
}
