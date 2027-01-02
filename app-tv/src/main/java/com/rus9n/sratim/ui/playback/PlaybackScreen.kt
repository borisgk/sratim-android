package com.rus9n.sratim.ui.playback

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.ui.PlayerView
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.rus9n.sratim.core.playback.RobustSeekableFmp4Extractor
import com.rus9n.sratim.core.playback.WatchStateUtils
import com.rus9n.sratim.core.viewmodel.AudioTrackInfo
import com.rus9n.sratim.core.viewmodel.NextEpisodeUiModel
import com.rus9n.sratim.core.viewmodel.PlaybackViewModel
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield

fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun ViewGroup.containsDescendant(target: View?): Boolean {
    var current: View? = target
    while (current != null) {
        if (current === this) return true
        current = current.parent as? View
    }
    return false
}

private fun defaultPortForScheme(scheme: String): Int = when {
    scheme.equals("https", ignoreCase = true) -> 443
    scheme.equals("http", ignoreCase = true) -> 80
    else -> -1
}

private fun isSameOrigin(target: Uri, serverBaseUrl: String?): Boolean {
    if (serverBaseUrl.isNullOrBlank()) return false
    val expected = Uri.parse(serverBaseUrl)
    val expectedScheme = expected.scheme ?: return false
    val targetScheme = target.scheme ?: return false
    val expectedHost = expected.host ?: return false
    val targetHost = target.host ?: return false
    val expectedPort = if (expected.port != -1) expected.port else defaultPortForScheme(expectedScheme)
    val targetPort = if (target.port != -1) target.port else defaultPortForScheme(targetScheme)
    return expectedScheme.equals(targetScheme, ignoreCase = true) &&
        expectedHost.equals(targetHost, ignoreCase = true) &&
        expectedPort == targetPort
}

@OptIn(UnstableApi::class)
private fun isUnauthorizedHttpError(error: PlaybackException): Boolean {
    var cause: Throwable? = error.cause
    while (cause != null) {
        if (cause is HttpDataSource.InvalidResponseCodeException && cause.responseCode == 401) {
            return true
        }
        cause = cause.cause
    }
    return false
}

private fun requestFocusSafe(requester: FocusRequester) {
    try {
        requester.requestFocus()
    } catch (_: Exception) {
    }
}

@OptIn(UnstableApi::class)
@Composable
fun PlaybackScreen(viewModel: PlaybackViewModel) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    var isControllerVisible by remember { mutableStateOf(true) }
    var showAudioDialog by remember { mutableStateOf(false) }

    var isAudioButtonFocused by remember { mutableStateOf(false) }
    var isNextButtonFocused by remember { mutableStateOf(false) }
    var isResumeStartOverFocused by remember { mutableStateOf(false) }
    var isResumeDismissFocused by remember { mutableStateOf(false) }
    var isUpNextPlayNowFocused by remember { mutableStateOf(false) }
    var isUpNextCancelFocused by remember { mutableStateOf(false) }
    var isUpNextAutoPlayFocused by remember { mutableStateOf(false) }

    val isTopBarFocused = isAudioButtonFocused || isNextButtonFocused
    val isResumeToastFocused = isResumeStartOverFocused || isResumeDismissFocused
    val isUpNextFocused = isUpNextPlayNowFocused || isUpNextCancelFocused || isUpNextAutoPlayFocused

    val audioButtonFocusRequester = remember { FocusRequester() }
    val nextButtonFocusRequester = remember { FocusRequester() }
    val resumeStartOverFocusRequester = remember { FocusRequester() }
    val resumeDismissFocusRequester = remember { FocusRequester() }
    val upNextPlayNowFocusRequester = remember { FocusRequester() }
    val upNextCancelFocusRequester = remember { FocusRequester() }
    val upNextAutoPlayFocusRequester = remember { FocusRequester() }

    val exoPlayer = remember(uiState.baseStreamUrl, uiState.durationUs, uiState.fileSize) {
        if (uiState.baseStreamUrl == null) return@remember null

        val baseDataSourceFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(false)

        val dataSourceFactory = ResolvingDataSource.Factory(baseDataSourceFactory) { dataSpec ->
            val resolvedSpec = if (dataSpec.position > 0 && uiState.durationUs > 0 && uiState.fileSize > 0) {
                val bitrate = (uiState.fileSize * 8L * 1_000_000L) / uiState.durationUs
                val startTimeSeconds = (dataSpec.position * 8) / bitrate

                android.util.Log.d("PlaybackScreen", "Translating seek: byte ${dataSpec.position} -> time ${startTimeSeconds}s")

                val cleanUriBuilder = dataSpec.uri.buildUpon().clearQuery()
                for (paramName in dataSpec.uri.queryParameterNames) {
                    if (paramName != "start") {
                        for (paramVal in dataSpec.uri.getQueryParameters(paramName)) {
                            cleanUriBuilder.appendQueryParameter(paramName, paramVal)
                        }
                    }
                }
                cleanUriBuilder.appendQueryParameter("start", startTimeSeconds.toString())

                dataSpec.buildUpon()
                    .setUri(cleanUriBuilder.build())
                    .setPosition(0)
                    .setLength(C.LENGTH_UNSET.toLong())
                    .build()
            } else {
                dataSpec
            }

            val latestState = viewModel.uiState.value
            val bearer = latestState.bearerToken
            if (!bearer.isNullOrBlank() && isSameOrigin(resolvedSpec.uri, latestState.serverBaseUrl)) {
                val headers = HashMap<String, String>(resolvedSpec.httpRequestHeaders)
                headers["Authorization"] = "Bearer $bearer"
                resolvedSpec.buildUpon()
                    .setHttpRequestHeaders(headers)
                    .build()
            } else {
                resolvedSpec
            }
        }

        val extractorsFactory = ExtractorsFactory {
            arrayOf(RobustSeekableFmp4Extractor(uiState.durationUs, uiState.fileSize))
        }

        val renderersFactory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)

        ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(context, extractorsFactory)
                    .setDataSourceFactory(dataSourceFactory)
            )
            .build().apply {
                playWhenReady = true
                setWakeMode(C.WAKE_MODE_NETWORK)

                val audioAttributes = AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build()
                setAudioAttributes(audioAttributes, true)

                val playerInstance = this
                addListener(object : Player.Listener {
                    override fun onTracksChanged(tracks: Tracks) {
                        val hasAudio = tracks.groups.any { group ->
                            group.type == C.TRACK_TYPE_AUDIO && group.isSelected
                        }
                        val hasVideo = tracks.groups.any { group ->
                            group.type == C.TRACK_TYPE_VIDEO && group.isSelected
                        }
                        android.util.Log.i("SratimPlayback", "Tracks changed: Audio=$hasAudio, Video=$hasVideo")
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (isUnauthorizedHttpError(error)) {
                            android.util.Log.w("SratimPlayback", "Stream HTTP 401; requesting play_token refresh")
                            viewModel.onStreamUnauthorized(playerInstance.currentPosition)
                            return
                        }
                        val cause = error.cause
                        val errorMessage = if (cause != null && cause.javaClass.name.contains("MediaCodec")) {
                            "Codec Error: ${cause.message}. Try a different device or video format."
                        } else {
                            error.message ?: "Unknown playback error"
                        }
                        android.util.Log.e("SratimPlayback", "Player Error: $errorMessage", error)
                    }
                })
            }
    }

    // Guards against duplicate stop reporting when advancing in-place to the next episode
    val advancedFlag = remember(exoPlayer) { AtomicBoolean(false) }

    var playbackReachedReady by remember(exoPlayer, uiState.streamReloadNonce) { mutableStateOf(false) }
    var isNearEnd by remember(exoPlayer, uiState.streamReloadNonce) { mutableStateOf(false) }
    var hasEnded by remember(exoPlayer, uiState.streamReloadNonce) { mutableStateOf(false) }
    var countdownSeconds by remember(exoPlayer, uiState.streamReloadNonce) { mutableIntStateOf(0) }

    fun triggerAdvanceToNext() {
        val player = exoPlayer ?: return
        if (uiState.nextEpisode == null) return
        if (!advancedFlag.compareAndSet(false, true)) return
        val pos = player.currentPosition
        val dur = player.duration
        player.pause()
        showAudioDialog = false
        viewModel.advanceToNextEpisode(pos, dur)
    }

    val showResumeToast = uiState.showResumeToast &&
        !uiState.resumedFromLabel.isNullOrBlank() &&
        !showAudioDialog &&
        !uiState.isLoading

    val showUpNextCard = uiState.nextEpisode != null &&
        !uiState.upNextDismissed &&
        !showAudioDialog &&
        !uiState.isLoading &&
        (isNearEnd || hasEnded)

    val hasTopBarActions = uiState.audioTracks.isNotEmpty() || uiState.nextEpisode != null
    val showTopBar = (isControllerVisible || isTopBarFocused) &&
        !showAudioDialog &&
        !uiState.isLoading &&
        hasTopBarActions

    // Keep screen awake for the entire playback session (including in-place episode switches)
    DisposableEffect(Unit) {
        val window = context.findActivity()?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Load initial stream, switch audio track, restart from 0, or reload with refreshed play_token
    LaunchedEffect(exoPlayer, uiState.videoUrl, uiState.streamReloadNonce) {
        val player = exoPlayer ?: return@LaunchedEffect
        val url = uiState.videoUrl ?: return@LaunchedEffect

        val mediaItem = MediaItem.Builder()
            .setUri(url)
            .setMimeType(MimeTypes.VIDEO_MP4)
            .build()
        if (uiState.resumePositionMs > 0) {
            android.util.Log.i("SratimPlayback", "Resuming/switching playback at ${uiState.resumePositionMs / 1000}s")
            player.setMediaItem(mediaItem, uiState.resumePositionMs)
        } else {
            player.setMediaItem(mediaItem)
        }
        player.playWhenReady = true
        player.prepare()
    }

    // Issue #14: Auto-hide the Resume toast 8s after playback reaches READY (paused while focused)
    LaunchedEffect(uiState.showResumeToast, playbackReachedReady, isResumeToastFocused) {
        if (uiState.showResumeToast && playbackReachedReady && !isResumeToastFocused) {
            delay(WatchStateUtils.RESUME_TOAST_DURATION_MS)
            viewModel.dismissResumeToast()
        }
    }

    // Auto-hide top bar if user stays idle on Next/Audio buttons without acting
    LaunchedEffect(isTopBarFocused, showAudioDialog) {
        if (isTopBarFocused && !showAudioDialog) {
            playerViewRef?.showController()
            delay(6_000)
            playerViewRef?.hideController()
            playerViewRef?.requestFocus()
        }
    }

    // Issue #16: Poll near-end threshold (<= 30s remaining or >= 95%) for Up Next preview
    LaunchedEffect(exoPlayer, uiState.nextEpisode, uiState.durationUs, uiState.streamReloadNonce) {
        val player = exoPlayer ?: return@LaunchedEffect
        if (uiState.nextEpisode == null) {
            isNearEnd = false
            return@LaunchedEffect
        }
        while (true) {
            if (advancedFlag.get()) break
            val durationMs = player.duration.takeIf { it > 0 }
                ?: (uiState.durationUs / 1_000L)
            val posMs = player.currentPosition.coerceAtLeast(0L)
            if (durationMs > 30_000L) {
                val remainingSec = (durationMs - posMs).coerceAtLeast(0L) / 1_000.0
                val ratio = posMs.toDouble() / durationMs.toDouble()
                val near = remainingSec <= WatchStateUtils.UP_NEXT_PREVIEW_REMAINING_SECS ||
                    ratio >= WatchStateUtils.UP_NEXT_PREVIEW_RATIO
                isNearEnd = near
                if (!near && hasEnded && player.playbackState != Player.STATE_ENDED) {
                    hasEnded = false
                }
            } else {
                isNearEnd = false
            }
            delay(1_000L)
        }
    }

    // Issue #16: Post-end 10-second auto-play countdown
    LaunchedEffect(hasEnded, uiState.nextEpisode, uiState.upNextDismissed, uiState.autoPlayNextEnabled) {
        if (hasEnded && uiState.nextEpisode != null && !uiState.upNextDismissed && uiState.autoPlayNextEnabled) {
            for (sec in WatchStateUtils.UP_NEXT_COUNTDOWN_SECS downTo 1) {
                countdownSeconds = sec
                delay(1_000L)
            }
            countdownSeconds = 0
            triggerAdvanceToNext()
        } else {
            countdownSeconds = 0
        }
    }

    // Auto-focus "Play Now" on TV when playback reaches STATE_ENDED so one OK press advances
    LaunchedEffect(hasEnded, showUpNextCard) {
        if (hasEnded && showUpNextCard) {
            playerViewRef?.hideController()
            yield()
            requestFocusSafe(upNextPlayNowFocusRequester)
        }
    }

    // Report playback progress periodically while playing (every 10s, matching desktop player.js)
    LaunchedEffect(exoPlayer) {
        val player = exoPlayer ?: return@LaunchedEffect
        var lastReportedSec = -1L
        while (true) {
            delay(5_000)
            if (advancedFlag.get()) break
            if (player.isPlaying) {
                val currentSec = player.currentPosition / 1000L
                if (lastReportedSec == -1L || kotlin.math.abs(currentSec - lastReportedSec) >= 10) {
                    lastReportedSec = currentSec
                    viewModel.reportWatchProgress(player.currentPosition, player.duration, "progress")
                }
            }
        }
    }

    // Manage ExoPlayer listener & release
    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (advancedFlag.get()) return
                if (playbackState == Player.STATE_READY) {
                    playbackReachedReady = true
                    hasEnded = false
                    viewModel.onPlaybackReady()
                } else if (playbackState == Player.STATE_ENDED) {
                    exoPlayer?.let { player ->
                        viewModel.reportWatchProgress(player.currentPosition, player.duration, "stop")
                    }
                    hasEnded = true
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (advancedFlag.get()) return
                exoPlayer?.let { player ->
                    if (isPlaying) {
                        viewModel.reportWatchProgress(player.currentPosition, player.duration, "start")
                    } else if (!player.playWhenReady && player.playbackState == Player.STATE_READY) {
                        viewModel.reportWatchProgress(player.currentPosition, player.duration, "pause")
                    }
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                if (advancedFlag.get()) return
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    viewModel.dismissResumeToast()
                    exoPlayer?.let { player ->
                        viewModel.reportWatchProgress(newPosition.positionMs, player.duration, "seek")
                    }
                }
            }
        }
        exoPlayer?.addListener(listener)

        onDispose {
            exoPlayer?.let { player ->
                if (!advancedFlag.get()) {
                    viewModel.reportWatchProgress(player.currentPosition, player.duration, "stop")
                }
                player.removeListener(listener)
                player.release()
            }
        }
    }

    // Handle Back priority: Audio modal -> Up Next -> Resume Toast -> Top Bar
    BackHandler(enabled = showAudioDialog) {
        showAudioDialog = false
        playerViewRef?.requestFocus()
    }

    BackHandler(enabled = !showAudioDialog && (isUpNextFocused || (showUpNextCard && hasEnded))) {
        viewModel.dismissUpNext()
        playerViewRef?.requestFocus()
    }

    BackHandler(enabled = !showAudioDialog && isResumeToastFocused) {
        viewModel.dismissResumeToast()
        playerViewRef?.requestFocus()
    }

    BackHandler(enabled = !showAudioDialog && isTopBarFocused) {
        playerViewRef?.hideController()
        playerViewRef?.requestFocus()
    }

    val activeTrack = remember(uiState.audioTracks, uiState.selectedAudioTrackId) {
        uiState.audioTracks.find { it.id == uiState.selectedAudioTrackId }
            ?: uiState.audioTracks.firstOrNull()
    }

    fun returnFocusToPlayer() {
        playerViewRef?.showController()
        playerViewRef?.requestFocus()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent { keyEvent ->
                val native = keyEvent.nativeKeyEvent
                if (exoPlayer == null) {
                    return@onPreviewKeyEvent false
                }

                // Dedicated remote Audio Track button opens/closes the track dialog directly
                if (native.keyCode == KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK && uiState.audioTracks.isNotEmpty()) {
                    if (native.action == KeyEvent.ACTION_DOWN) {
                        showAudioDialog = !showAudioDialog
                    }
                    return@onPreviewKeyEvent true
                }

                // Dedicated remote Next button advances immediately when a next episode exists
                if (native.keyCode == KeyEvent.KEYCODE_MEDIA_NEXT && uiState.nextEpisode != null && !showAudioDialog) {
                    if (native.action == KeyEvent.ACTION_DOWN) {
                        triggerAdvanceToNext()
                    }
                    return@onPreviewKeyEvent true
                }

                // When controller is visible and focus is at the top of PlayerView, DPAD_UP jumps to top overlays
                val hasAnyTopOverlay = hasTopBarActions || showResumeToast
                if (hasAnyTopOverlay &&
                    !showAudioDialog &&
                    !isTopBarFocused &&
                    !isResumeToastFocused &&
                    !isUpNextFocused &&
                    (isControllerVisible || showResumeToast) &&
                    native.keyCode == KeyEvent.KEYCODE_DPAD_UP
                ) {
                    val pv = playerViewRef
                    if (pv != null) {
                        val focused = pv.findFocus()
                        val nextUp = if (focused != null && focused !== pv) {
                            pv.focusSearch(focused, View.FOCUS_UP)
                        } else {
                            null
                        }
                        if (nextUp == null || !pv.containsDescendant(nextUp)) {
                            if (native.action == KeyEvent.ACTION_DOWN) {
                                if (hasTopBarActions) {
                                    pv.showController()
                                }
                                when {
                                    uiState.nextEpisode != null -> requestFocusSafe(nextButtonFocusRequester)
                                    uiState.audioTracks.isNotEmpty() -> requestFocusSafe(audioButtonFocusRequester)
                                    showResumeToast -> requestFocusSafe(resumeStartOverFocusRequester)
                                }
                            }
                            return@onPreviewKeyEvent true
                        }
                    }
                }
                false
            }
    ) {
        if (uiState.isLoading) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        } else if (uiState.error != null) {
            Text(
                text = uiState.error!!,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.align(Alignment.Center)
            )
        } else if (exoPlayer != null) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = exoPlayer
                        keepScreenOn = true
                        setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
                            isControllerVisible = (visibility == View.VISIBLE)
                        })
                        playerViewRef = this
                    }
                },
                update = { view ->
                    if (view.player !== exoPlayer) {
                        view.player = exoPlayer
                    }
                    playerViewRef = view
                },
                modifier = Modifier.fillMaxSize()
            )

            // Issue #14: Top-Left Auto-Hiding Resume Toast ("Resumed at M:SS · Start over")
            AnimatedVisibility(
                visible = showResumeToast,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 28.dp, start = 36.dp)
            ) {
                TvResumeToast(
                    resumedFromLabel = uiState.resumedFromLabel ?: "",
                    isStartOverFocused = isResumeStartOverFocused,
                    isDismissFocused = isResumeDismissFocused,
                    startOverFocusRequester = resumeStartOverFocusRequester,
                    dismissFocusRequester = resumeDismissFocusRequester,
                    onStartOverFocusChanged = { isResumeStartOverFocused = it },
                    onDismissFocusChanged = { isResumeDismissFocused = it },
                    onMoveRightFromDismiss = {
                        when {
                            uiState.nextEpisode != null -> {
                                playerViewRef?.showController()
                                requestFocusSafe(nextButtonFocusRequester)
                            }
                            uiState.audioTracks.isNotEmpty() -> {
                                playerViewRef?.showController()
                                requestFocusSafe(audioButtonFocusRequester)
                            }
                        }
                    },
                    onMoveDownToPlayer = { returnFocusToPlayer() },
                    onStartOver = {
                        val dur = exoPlayer.duration
                        viewModel.restartFromBeginning(dur)
                        playerViewRef?.requestFocus()
                    },
                    onDismiss = {
                        viewModel.dismissResumeToast()
                        playerViewRef?.requestFocus()
                    }
                )
            }

            // Top-Right Controls Bar: Next Episode Pill + Audio Track Pill
            AnimatedVisibility(
                visible = showTopBar,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 28.dp, end = 36.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val nextEp = uiState.nextEpisode
                    if (nextEp != null) {
                        TvNextEpisodePillButton(
                            nextEpisode = nextEp,
                            isFocused = isNextButtonFocused,
                            focusRequester = nextButtonFocusRequester,
                            onFocusChanged = { isNextButtonFocused = it },
                            onMoveLeft = {
                                if (showResumeToast) {
                                    requestFocusSafe(resumeDismissFocusRequester)
                                }
                            },
                            onMoveRight = {
                                if (uiState.audioTracks.isNotEmpty()) {
                                    requestFocusSafe(audioButtonFocusRequester)
                                }
                            },
                            onMoveDown = {
                                if (showUpNextCard) {
                                    requestFocusSafe(upNextPlayNowFocusRequester)
                                } else {
                                    returnFocusToPlayer()
                                }
                            },
                            onClick = { triggerAdvanceToNext() }
                        )
                    }

                    if (uiState.audioTracks.isNotEmpty()) {
                        TvAudioTrackPillButton(
                            activeTrack = activeTrack,
                            totalTracks = uiState.audioTracks.size,
                            isFocused = isAudioButtonFocused,
                            focusRequester = audioButtonFocusRequester,
                            onFocusChanged = { isAudioButtonFocused = it },
                            onMoveLeft = {
                                when {
                                    uiState.nextEpisode != null -> requestFocusSafe(nextButtonFocusRequester)
                                    showResumeToast -> requestFocusSafe(resumeDismissFocusRequester)
                                }
                            },
                            onMoveDown = {
                                if (showUpNextCard) {
                                    requestFocusSafe(upNextPlayNowFocusRequester)
                                } else {
                                    returnFocusToPlayer()
                                }
                            },
                            onClick = {
                                playerViewRef?.hideController()
                                showAudioDialog = true
                            }
                        )
                    }
                }
            }

            // Issue #16: Bottom-Right Up Next Overlay Card
            AnimatedVisibility(
                visible = showUpNextCard,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(
                        end = 36.dp,
                        bottom = if (isControllerVisible && !hasEnded) 108.dp else 32.dp
                    )
            ) {
                uiState.nextEpisode?.let { nextEp ->
                    TvUpNextCard(
                        nextEpisode = nextEp,
                        countdownSeconds = countdownSeconds,
                        autoPlayEnabled = uiState.autoPlayNextEnabled,
                        isPlayNowFocused = isUpNextPlayNowFocused,
                        isCancelFocused = isUpNextCancelFocused,
                        isAutoPlayFocused = isUpNextAutoPlayFocused,
                        playNowFocusRequester = upNextPlayNowFocusRequester,
                        cancelFocusRequester = upNextCancelFocusRequester,
                        autoPlayFocusRequester = upNextAutoPlayFocusRequester,
                        onPlayNowFocusChanged = { isUpNextPlayNowFocused = it },
                        onCancelFocusChanged = { isUpNextCancelFocused = it },
                        onAutoPlayFocusChanged = { isUpNextAutoPlayFocused = it },
                        onMoveOutToPlayer = {
                            if (!hasEnded) {
                                returnFocusToPlayer()
                            } else {
                                playerViewRef?.showController()
                                requestFocusSafe(nextButtonFocusRequester)
                            }
                        },
                        onPlayNow = { triggerAdvanceToNext() },
                        onCancel = {
                            viewModel.dismissUpNext()
                            playerViewRef?.requestFocus()
                        },
                        onToggleAutoPlay = { viewModel.toggleAutoPlayNext() }
                    )
                }
            }

            // TV Audio Track Selection Modal
            if (showAudioDialog && uiState.audioTracks.isNotEmpty()) {
                TvAudioTrackDialog(
                    tracks = uiState.audioTracks,
                    selectedTrackId = activeTrack?.id ?: uiState.selectedAudioTrackId,
                    onSelectTrack = { track ->
                        val currentPos = exoPlayer.currentPosition
                        showAudioDialog = false
                        playerViewRef?.hideController()
                        playerViewRef?.requestFocus()
                        viewModel.selectAudioTrack(track.id, currentPos)
                    },
                    onDismiss = {
                        showAudioDialog = false
                        playerViewRef?.requestFocus()
                    }
                )
            }
        }
    }
}

@Composable
private fun TvResumeToast(
    resumedFromLabel: String,
    isStartOverFocused: Boolean,
    isDismissFocused: Boolean,
    startOverFocusRequester: FocusRequester,
    dismissFocusRequester: FocusRequester,
    onStartOverFocusChanged: (Boolean) -> Unit,
    onDismissFocusChanged: (Boolean) -> Unit,
    onMoveRightFromDismiss: () -> Unit,
    onMoveDownToPlayer: () -> Unit,
    onStartOver: () -> Unit,
    onDismiss: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xE616181E))
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)), RoundedCornerShape(50))
            .padding(start = 16.dp, end = 8.dp, top = 7.dp, bottom = 7.dp)
    ) {
        Text(
            text = "Resumed at $resumedFromLabel",
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )

        // Start Over button
        val startBg = if (isStartOverFocused) Color.White else Color.White.copy(alpha = 0.16f)
        val startFg = if (isStartOverFocused) Color(0xFF101216) else Color.White
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .focusRequester(startOverFocusRequester)
                .onFocusChanged { onStartOverFocusChanged(it.isFocused) }
                .onPreviewKeyEvent { event ->
                    val native = event.nativeKeyEvent
                    when (native.keyCode) {
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            if (native.action == KeyEvent.ACTION_DOWN) onMoveDownToPlayer()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (native.action == KeyEvent.ACTION_DOWN) requestFocusSafe(dismissFocusRequester)
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_UP,
                        KeyEvent.KEYCODE_DPAD_LEFT -> true
                        KeyEvent.KEYCODE_DPAD_CENTER,
                        KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            if (native.action == KeyEvent.ACTION_UP) onStartOver()
                            true
                        }
                        else -> false
                    }
                }
                .focusable()
                .clip(RoundedCornerShape(50))
                .background(startBg)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onStartOver
                )
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = null,
                tint = startFg,
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Start over",
                color = startFg,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        // Dismiss X button
        val dismissBg = if (isDismissFocused) Color.White else Color.Transparent
        val dismissFg = if (isDismissFocused) Color(0xFF101216) else Color.White.copy(alpha = 0.78f)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(28.dp)
                .focusRequester(dismissFocusRequester)
                .onFocusChanged { onDismissFocusChanged(it.isFocused) }
                .onPreviewKeyEvent { event ->
                    val native = event.nativeKeyEvent
                    when (native.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            if (native.action == KeyEvent.ACTION_DOWN) requestFocusSafe(startOverFocusRequester)
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (native.action == KeyEvent.ACTION_DOWN) onMoveRightFromDismiss()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            if (native.action == KeyEvent.ACTION_DOWN) onMoveDownToPlayer()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_UP -> true
                        KeyEvent.KEYCODE_DPAD_CENTER,
                        KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            if (native.action == KeyEvent.ACTION_UP) onDismiss()
                            true
                        }
                        else -> false
                    }
                }
                .focusable()
                .clip(RoundedCornerShape(50))
                .background(dismissBg)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Dismiss",
                tint = dismissFg,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun TvNextEpisodePillButton(
    nextEpisode: NextEpisodeUiModel,
    isFocused: Boolean,
    focusRequester: FocusRequester,
    onFocusChanged: (Boolean) -> Unit,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    onMoveDown: () -> Unit,
    onClick: () -> Unit
) {
    val bgColor = if (isFocused) Color.White else Color(0xD916181E)
    val contentColor = if (isFocused) Color(0xFF101216) else Color.White
    val borderColor = if (isFocused) Color.White else Color.White.copy(alpha = 0.28f)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .focusRequester(focusRequester)
            .onFocusChanged { onFocusChanged(it.isFocused) }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                when (native.keyCode) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (native.action == KeyEvent.ACTION_DOWN) onMoveDown()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (native.action == KeyEvent.ACTION_DOWN) onMoveLeft()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (native.action == KeyEvent.ACTION_DOWN) onMoveRight()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> true
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (native.action == KeyEvent.ACTION_UP) onClick()
                        true
                    }
                    else -> false
                }
            }
            .focusable()
            .clip(RoundedCornerShape(50))
            .background(bgColor)
            .border(BorderStroke(1.5.dp, borderColor), RoundedCornerShape(50))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 18.dp, vertical = 10.dp)
    ) {
        SkipNextIcon(
            tint = contentColor,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = "Next: ${nextEpisode.episodeCode}",
            color = contentColor,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun TvUpNextCard(
    nextEpisode: NextEpisodeUiModel,
    countdownSeconds: Int,
    autoPlayEnabled: Boolean,
    isPlayNowFocused: Boolean,
    isCancelFocused: Boolean,
    isAutoPlayFocused: Boolean,
    playNowFocusRequester: FocusRequester,
    cancelFocusRequester: FocusRequester,
    autoPlayFocusRequester: FocusRequester,
    onPlayNowFocusChanged: (Boolean) -> Unit,
    onCancelFocusChanged: (Boolean) -> Unit,
    onAutoPlayFocusChanged: (Boolean) -> Unit,
    onMoveOutToPlayer: () -> Unit,
    onPlayNow: () -> Unit,
    onCancel: () -> Unit,
    onToggleAutoPlay: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(380.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xEB14161C))
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.20f)), RoundedCornerShape(14.dp))
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .width(112.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF252832))
            ) {
                if (nextEpisode.stillUrl.isNotBlank()) {
                    AsyncImage(
                        model = nextEpisode.stillUrl,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.6f),
                        modifier = Modifier.align(Alignment.Center).size(28.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (countdownSeconds > 0) {
                        "Up Next · Playing in ${countdownSeconds}s"
                    } else {
                        "Up Next"
                    },
                    color = if (countdownSeconds > 0) Color(0xFFFF8A80) else Color.White.copy(alpha = 0.72f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = "${nextEpisode.episodeCode} · ${nextEpisode.title}",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (countdownSeconds > 0) {
            Spacer(modifier = Modifier.height(10.dp))
            val fraction = ((WatchStateUtils.UP_NEXT_COUNTDOWN_SECS - countdownSeconds + 1).toFloat() /
                WatchStateUtils.UP_NEXT_COUNTDOWN_SECS.toFloat()).coerceIn(0.05f, 1f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.18f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(fraction)
                        .background(Color(0xFFE50914))
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Primary Play Now button
            val playBg = if (isPlayNowFocused) Color.White else Color(0xFFE50914)
            val playFg = if (isPlayNowFocused) Color(0xFF101216) else Color.White
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .focusRequester(playNowFocusRequester)
                    .onFocusChanged { onPlayNowFocusChanged(it.isFocused) }
                    .onPreviewKeyEvent { event ->
                        val native = event.nativeKeyEvent
                        when (native.keyCode) {
                            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                if (native.action == KeyEvent.ACTION_DOWN) requestFocusSafe(cancelFocusRequester)
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_UP,
                            KeyEvent.KEYCODE_DPAD_DOWN -> {
                                if (native.action == KeyEvent.ACTION_DOWN) onMoveOutToPlayer()
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_LEFT -> true
                            KeyEvent.KEYCODE_DPAD_CENTER,
                            KeyEvent.KEYCODE_ENTER,
                            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                                if (native.action == KeyEvent.ACTION_UP) onPlayNow()
                                true
                            }
                            else -> false
                        }
                    }
                    .focusable()
                    .clip(RoundedCornerShape(8.dp))
                    .background(playBg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onPlayNow
                    )
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = playFg,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Play Now",
                    color = playFg,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            // Cancel button
            val cancelBg = if (isCancelFocused) Color.White else Color.White.copy(alpha = 0.14f)
            val cancelFg = if (isCancelFocused) Color(0xFF101216) else Color.White
            Box(
                modifier = Modifier
                    .focusRequester(cancelFocusRequester)
                    .onFocusChanged { onCancelFocusChanged(it.isFocused) }
                    .onPreviewKeyEvent { event ->
                        val native = event.nativeKeyEvent
                        when (native.keyCode) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> {
                                if (native.action == KeyEvent.ACTION_DOWN) requestFocusSafe(playNowFocusRequester)
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                if (native.action == KeyEvent.ACTION_DOWN) requestFocusSafe(autoPlayFocusRequester)
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_UP,
                            KeyEvent.KEYCODE_DPAD_DOWN -> {
                                if (native.action == KeyEvent.ACTION_DOWN) onMoveOutToPlayer()
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_CENTER,
                            KeyEvent.KEYCODE_ENTER,
                            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                                if (native.action == KeyEvent.ACTION_UP) onCancel()
                                true
                            }
                            else -> false
                        }
                    }
                    .focusable()
                    .clip(RoundedCornerShape(8.dp))
                    .background(cancelBg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onCancel
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "Cancel",
                    color = cancelFg,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            // Auto-play toggle button
            val autoBg = if (isAutoPlayFocused) Color.White else Color.White.copy(alpha = 0.10f)
            val autoFg = if (isAutoPlayFocused) Color(0xFF101216) else Color.White.copy(alpha = 0.85f)
            Box(
                modifier = Modifier
                    .focusRequester(autoPlayFocusRequester)
                    .onFocusChanged { onAutoPlayFocusChanged(it.isFocused) }
                    .onPreviewKeyEvent { event ->
                        val native = event.nativeKeyEvent
                        when (native.keyCode) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> {
                                if (native.action == KeyEvent.ACTION_DOWN) requestFocusSafe(cancelFocusRequester)
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_UP,
                            KeyEvent.KEYCODE_DPAD_DOWN -> {
                                if (native.action == KeyEvent.ACTION_DOWN) onMoveOutToPlayer()
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_RIGHT -> true
                            KeyEvent.KEYCODE_DPAD_CENTER,
                            KeyEvent.KEYCODE_ENTER,
                            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                                if (native.action == KeyEvent.ACTION_UP) onToggleAutoPlay()
                                true
                            }
                            else -> false
                        }
                    }
                    .focusable()
                    .clip(RoundedCornerShape(8.dp))
                    .background(autoBg)
                    .border(
                        BorderStroke(1.dp, if (isAutoPlayFocused) Color.White else Color.White.copy(alpha = 0.22f)),
                        RoundedCornerShape(8.dp)
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onToggleAutoPlay
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Text(
                    text = if (autoPlayEnabled) "Auto-play: On" else "Auto-play: Off",
                    color = autoFg,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun TvAudioTrackPillButton(
    activeTrack: AudioTrackInfo?,
    totalTracks: Int,
    isFocused: Boolean,
    focusRequester: FocusRequester,
    onFocusChanged: (Boolean) -> Unit,
    onMoveLeft: () -> Unit,
    onMoveDown: () -> Unit,
    onClick: () -> Unit
) {
    val bgColor = if (isFocused) Color.White else Color(0xD916181E)
    val contentColor = if (isFocused) Color(0xFF101216) else Color.White
    val borderColor = if (isFocused) Color.White else Color.White.copy(alpha = 0.28f)
    val badgeBg = if (isFocused) Color(0xFF101216).copy(alpha = 0.12f) else Color.White.copy(alpha = 0.14f)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .focusRequester(focusRequester)
            .onFocusChanged { onFocusChanged(it.isFocused) }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                when (native.keyCode) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (native.action == KeyEvent.ACTION_DOWN) {
                            onMoveDown()
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (native.action == KeyEvent.ACTION_DOWN) {
                            onMoveLeft()
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_RIGHT -> true
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (native.action == KeyEvent.ACTION_UP) {
                            onClick()
                        }
                        true
                    }
                    else -> false
                }
            }
            .focusable()
            .clip(RoundedCornerShape(50))
            .background(bgColor)
            .border(BorderStroke(1.5.dp, borderColor), RoundedCornerShape(50))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 18.dp, vertical = 10.dp)
    ) {
        SpeakerWaveIcon(
            tint = contentColor,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = activeTrack?.label ?: "Audio",
            color = contentColor,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        val codec = activeTrack?.codec
        if (!codec.isNullOrEmpty()) {
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(badgeBg)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = codec,
                    color = contentColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
        if (totalTracks > 1) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "• $totalTracks",
                color = contentColor.copy(alpha = 0.72f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun TvAudioTrackDialog(
    tracks: List<AudioTrackInfo>,
    selectedTrackId: Int,
    onSelectTrack: (AudioTrackInfo) -> Unit,
    onDismiss: () -> Unit
) {
    val itemFocusRequesters = remember(tracks.size) {
        List(tracks.size) { FocusRequester() }
    }

    LaunchedEffect(tracks, selectedTrackId) {
        yield()
        val targetIdx = tracks.indexOfFirst { it.id == selectedTrackId }.coerceAtLeast(0)
        if (targetIdx in itemFocusRequesters.indices) {
            requestFocusSafe(itemFocusRequesters[targetIdx])
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            )
            .onPreviewKeyEvent { event ->
                val code = event.nativeKeyEvent.keyCode
                // Keep D-pad events inside the modal so they never leak to PlayerView
                code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
            }
    ) {
        Column(
            modifier = Modifier
                .width(440.dp)
                .heightIn(max = 420.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF181A20))
                .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)), RoundedCornerShape(18.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .padding(24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SpeakerWaveIcon(
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Audio Track",
                        color = Color.White,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (tracks.size > 1) {
                            "${tracks.size} audio tracks available"
                        } else {
                            "1 audio track available"
                        },
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 13.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                itemsIndexed(tracks, key = { _, t -> t.id }) { index, track ->
                    var isRowFocused by remember { mutableStateOf(false) }
                    val isSelected = track.id == selectedTrackId

                    val rowBg = when {
                        isRowFocused -> Color.White
                        isSelected -> Color.White.copy(alpha = 0.14f)
                        else -> Color.White.copy(alpha = 0.05f)
                    }
                    val textColor = if (isRowFocused) Color(0xFF101216) else Color.White
                    val badgeBg = if (isRowFocused) {
                        Color(0xFF101216).copy(alpha = 0.12f)
                    } else {
                        Color.White.copy(alpha = 0.14f)
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(itemFocusRequesters[index])
                            .onFocusChanged { isRowFocused = it.isFocused }
                            .onKeyEvent { event ->
                                val native = event.nativeKeyEvent
                                when (native.keyCode) {
                                    KeyEvent.KEYCODE_DPAD_CENTER,
                                    KeyEvent.KEYCODE_ENTER,
                                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                                        if (native.action == KeyEvent.ACTION_UP) {
                                            onSelectTrack(track)
                                        }
                                        true
                                    }
                                    KeyEvent.KEYCODE_DPAD_UP -> index == 0
                                    KeyEvent.KEYCODE_DPAD_DOWN -> index == tracks.lastIndex
                                    else -> false
                                }
                            }
                            .focusable()
                            .clip(RoundedCornerShape(12.dp))
                            .background(rowBg)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onSelectTrack(track) }
                            )
                            .padding(horizontal = 16.dp, vertical = 13.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(20.dp)
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = textColor,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Text(
                            text = track.label,
                            color = textColor,
                            fontSize = 15.sp,
                            fontWeight = if (isSelected || isRowFocused) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )

                        val codec = track.codec
                        if (!codec.isNullOrEmpty()) {
                            Spacer(modifier = Modifier.width(10.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(badgeBg)
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = codec,
                                    color = textColor,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SkipNextIcon(
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val sx = size.width / 24f
        val sy = size.height / 24f

        val triangle = Path().apply {
            moveTo(6f * sx, 6f * sy)
            lineTo(14.5f * sx, 12f * sy)
            lineTo(6f * sx, 18f * sy)
            close()
        }
        drawPath(triangle, color = tint)
        drawRect(
            color = tint,
            topLeft = Offset(16f * sx, 6f * sy),
            size = Size(2.5f * sx, 12f * sy)
        )
    }
}

@Composable
private fun SpeakerWaveIcon(
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val sx = size.width / 24f
        val sy = size.height / 24f

        val speakerPath = Path().apply {
            moveTo(3f * sx, 9f * sy)
            lineTo(3f * sx, 15f * sy)
            lineTo(7f * sx, 15f * sy)
            lineTo(12f * sx, 20f * sy)
            lineTo(12f * sx, 4f * sy)
            lineTo(7f * sx, 9f * sy)
            close()
        }
        drawPath(speakerPath, color = tint)

        val innerWave = Path().apply {
            moveTo(14f * sx, 7.97f * sy)
            lineTo(14f * sx, 16.02f * sy)
            cubicTo(15.48f * sx, 15.29f * sy, 16.5f * sx, 13.77f * sy, 16.5f * sx, 12f * sy)
            cubicTo(16.5f * sx, 10.23f * sy, 15.48f * sx, 8.71f * sy, 14f * sx, 7.97f * sy)
            close()
        }
        drawPath(innerWave, color = tint)

        val outerWave = Path().apply {
            moveTo(14f * sx, 3.23f * sy)
            lineTo(14f * sx, 5.29f * sy)
            cubicTo(16.89f * sx, 6.15f * sy, 19f * sx, 8.83f * sy, 19f * sx, 12f * sy)
            cubicTo(19f * sx, 15.17f * sy, 16.89f * sx, 17.85f * sy, 14f * sx, 18.71f * sy)
            lineTo(14f * sx, 20.77f * sy)
            cubicTo(18.01f * sx, 19.86f * sy, 21f * sx, 16.28f * sy, 21f * sx, 12f * sy)
            cubicTo(21f * sx, 7.72f * sy, 18.01f * sx, 4.14f * sy, 14f * sx, 3.23f * sy)
            close()
        }
        drawPath(outerWave, color = tint)
    }
}
