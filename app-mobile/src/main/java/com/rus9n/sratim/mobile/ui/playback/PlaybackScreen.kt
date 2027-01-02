package com.rus9n.sratim.mobile.ui.playback

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.net.Uri
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.rus9n.sratim.core.playback.RobustSeekableFmp4Extractor
import com.rus9n.sratim.core.playback.WatchStateUtils
import com.rus9n.sratim.core.viewmodel.AudioTrackInfo
import com.rus9n.sratim.core.viewmodel.NextEpisodeUiModel
import com.rus9n.sratim.core.viewmodel.PlaybackViewModel
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay

fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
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

@OptIn(UnstableApi::class)
@Composable
fun PlaybackScreen(viewModel: PlaybackViewModel) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    var isControllerVisible by remember { mutableStateOf(true) }
    var showAudioDialog by remember { mutableStateOf(false) }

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
                    override fun onPlayerError(error: PlaybackException) {
                        if (isUnauthorizedHttpError(error)) {
                            android.util.Log.w("SratimPlayback", "Stream HTTP 401; requesting play_token refresh")
                            viewModel.onStreamUnauthorized(playerInstance.currentPosition)
                        }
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

    // Keep landscape, awake, and immersive across in-place episode switches
    DisposableEffect(Unit) {
        val activity = context.findActivity()
        val window = activity?.window
        val originalOrientation = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (window != null) {
            val insetsController = WindowInsetsControllerCompat(window, window.decorView)
            insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
        }

        onDispose {
            activity?.requestedOrientation = originalOrientation
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (window != null) {
                val insetsController = WindowInsetsControllerCompat(window, window.decorView)
                insetsController.show(WindowInsetsCompat.Type.systemBars())
            }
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

    // Issue #14: Auto-hide the Resume toast 8s after playback reaches READY
    LaunchedEffect(uiState.showResumeToast, playbackReachedReady) {
        if (uiState.showResumeToast && playbackReachedReady) {
            delay(WatchStateUtils.RESUME_TOAST_DURATION_MS)
            viewModel.dismissResumeToast()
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

    BackHandler(enabled = showAudioDialog) {
        showAudioDialog = false
    }

    val activeTrack = remember(uiState.audioTracks, uiState.selectedAudioTrackId) {
        uiState.audioTracks.find { it.id == uiState.selectedAudioTrackId }
            ?: uiState.audioTracks.firstOrNull()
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

    val showTopBar = isControllerVisible &&
        !showAudioDialog &&
        !uiState.isLoading &&
        (uiState.audioTracks.isNotEmpty() || uiState.nextEpisode != null)

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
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
                    .displayCutoutPadding()
                    .padding(top = 16.dp, start = 20.dp)
            ) {
                MobileResumeToast(
                    resumedFromLabel = uiState.resumedFromLabel ?: "",
                    onStartOver = {
                        viewModel.restartFromBeginning(exoPlayer.duration)
                    },
                    onDismiss = {
                        viewModel.dismissResumeToast()
                    }
                )
            }

            // Top-Right Bar: Next Episode Pill + Audio Track Pill
            AnimatedVisibility(
                visible = showTopBar,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .displayCutoutPadding()
                    .padding(top = 16.dp, end = 20.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    uiState.nextEpisode?.let { nextEp ->
                        MobileNextEpisodePill(
                            nextEpisode = nextEp,
                            onClick = { triggerAdvanceToNext() }
                        )
                    }
                    if (uiState.audioTracks.isNotEmpty()) {
                        MobileAudioTrackPill(
                            activeTrack = activeTrack,
                            totalTracks = uiState.audioTracks.size,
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
                    .displayCutoutPadding()
                    .padding(
                        end = 20.dp,
                        bottom = if (isControllerVisible && !hasEnded) 88.dp else 20.dp
                    )
            ) {
                uiState.nextEpisode?.let { nextEp ->
                    MobileUpNextCard(
                        nextEpisode = nextEp,
                        countdownSeconds = countdownSeconds,
                        autoPlayEnabled = uiState.autoPlayNextEnabled,
                        onPlayNow = { triggerAdvanceToNext() },
                        onCancel = { viewModel.dismissUpNext() },
                        onToggleAutoPlay = { viewModel.toggleAutoPlayNext() }
                    )
                }
            }

            if (showAudioDialog && uiState.audioTracks.isNotEmpty()) {
                MobileAudioTrackSheet(
                    tracks = uiState.audioTracks,
                    selectedTrackId = activeTrack?.id ?: uiState.selectedAudioTrackId,
                    onSelectTrack = { track ->
                        val currentPos = exoPlayer.currentPosition
                        showAudioDialog = false
                        viewModel.selectAudioTrack(track.id, currentPos)
                    },
                    onDismiss = { showAudioDialog = false }
                )
            }
        }
    }
}

@Composable
private fun MobileResumeToast(
    resumedFromLabel: String,
    onStartOver: () -> Unit,
    onDismiss: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xE616181E))
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)), RoundedCornerShape(50))
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
    ) {
        Text(
            text = "Resumed at $resumedFromLabel",
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.16f))
                .clickable(onClick = onStartOver)
                .padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Replay,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "Start over",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.size(26.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Dismiss",
                tint = Color.White.copy(alpha = 0.78f),
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

@Composable
private fun MobileNextEpisodePill(
    nextEpisode: NextEpisodeUiModel,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xD916181E))
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Icon(
            imageVector = Icons.Default.SkipNext,
            contentDescription = "Next Episode",
            tint = Color.White,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = "Next: ${nextEpisode.episodeCode}",
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun MobileUpNextCard(
    nextEpisode: NextEpisodeUiModel,
    countdownSeconds: Int,
    autoPlayEnabled: Boolean,
    onPlayNow: () -> Unit,
    onCancel: () -> Unit,
    onToggleAutoPlay: () -> Unit
) {
    Column(
        modifier = Modifier
            .widthIn(min = 280.dp, max = 340.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xEB14161C))
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.20f)), RoundedCornerShape(14.dp))
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .width(96.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(6.dp))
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
                        modifier = Modifier.align(Alignment.Center).size(24.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (countdownSeconds > 0) {
                        "Up Next · Playing in ${countdownSeconds}s"
                    } else {
                        "Up Next"
                    },
                    color = if (countdownSeconds > 0) Color(0xFFFF8A80) else Color.White.copy(alpha = 0.72f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${nextEpisode.episodeCode} · ${nextEpisode.title}",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (countdownSeconds > 0) {
            Spacer(modifier = Modifier.height(8.dp))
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

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFFE50914))
                    .clickable(onClick = onPlayNow)
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = "Play Now",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.14f))
                    .clickable(onClick = onCancel)
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            ) {
                Text(
                    text = "Cancel",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.10f))
                    .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)), RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleAutoPlay)
                    .padding(horizontal = 8.dp, vertical = 7.dp)
            ) {
                Text(
                    text = if (autoPlayEnabled) "Auto: On" else "Auto: Off",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun MobileAudioTrackPill(
    activeTrack: AudioTrackInfo?,
    totalTracks: Int,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xD916181E))
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
            contentDescription = "Audio Track",
            tint = Color.White,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = activeTrack?.label ?: "Audio",
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        val codec = activeTrack?.codec
        if (!codec.isNullOrEmpty()) {
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color.White.copy(alpha = 0.15f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = codec,
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
        if (totalTracks > 1) {
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = "• $totalTracks",
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun MobileAudioTrackSheet(
    tracks: List<AudioTrackInfo>,
    selectedTrackId: Int,
    onSelectTrack: (AudioTrackInfo) -> Unit,
    onDismiss: () -> Unit
) {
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
            .padding(horizontal = 24.dp, vertical = 16.dp)
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 400.dp)
                .fillMaxWidth()
                .heightIn(max = 320.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF181A20))
                .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)), RoundedCornerShape(16.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .padding(20.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Audio Track",
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = Color.White.copy(alpha = 0.75f),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(tracks, key = { it.id }) { track ->
                    val isSelected = track.id == selectedTrackId
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (isSelected) Color.White.copy(alpha = 0.16f)
                                else Color.White.copy(alpha = 0.05f)
                            )
                            .clickable { onSelectTrack(track) }
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(18.dp)
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = track.label,
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        val codec = track.codec
                        if (!codec.isNullOrEmpty()) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(Color.White.copy(alpha = 0.14f))
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = codec,
                                    color = Color.White,
                                    fontSize = 10.sp,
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
