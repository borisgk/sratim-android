package com.rus9n.sratim

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import com.rus9n.sratim.channel.TvHomeChannelPublisher
import com.rus9n.sratim.core.data.ConfigManager
import com.rus9n.sratim.core.viewmodel.*
import com.rus9n.sratim.ui.details.MovieDetailScreen
import com.rus9n.sratim.ui.details.ShowDetailScreen
import com.rus9n.sratim.ui.library.LibraryScreen
import com.rus9n.sratim.ui.main.MainScreen
import com.rus9n.sratim.ui.playback.PlaybackScreen
import com.rus9n.sratim.ui.setup.SetupScreen
import com.rus9n.sratim.ui.theme.SratimTheme
import com.rus9n.sratim.update.TvUpdateViewModel

class MainActivity : ComponentActivity() {
    private var deepLinkUri by mutableStateOf<Uri?>(null)

    @OptIn(ExperimentalTvMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val configManager = ConfigManager(applicationContext)
        deepLinkUri = intent?.data

        setContent {
            SratimTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    shape = RectangleShape,
                    colors = SurfaceDefaults.colors(
                        containerColor = Color.Black
                    )
                ) {
                    AppNavigation(
                        configManager = configManager,
                        pendingDeepLink = deepLinkUri,
                        onDeepLinkConsumed = { deepLinkUri = null }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        deepLinkUri = intent.data
    }
}

private fun parseDeepLinkRoute(uri: Uri?): String? {
    if (uri == null || uri.scheme != BuildConfig.DEEP_LINK_SCHEME) return null
    val host = uri.host ?: return null
    val segments = uri.pathSegments.orEmpty()
    if (host == "playback") {
        if (segments.size == 2 && segments[0] == "movie") {
            val movieId = segments[1].toIntOrNull() ?: return null
            return "playback/movie/$movieId"
        }
        if (segments.size == 4 && segments[0] == "show" && segments[2] == "episode") {
            val showId = segments[1].toIntOrNull() ?: return null
            val episodeId = segments[3].toIntOrNull() ?: return null
            return "playback/show/$showId/episode/$episodeId"
        }
    }
    return null
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun AppNavigation(
    configManager: ConfigManager,
    pendingDeepLink: Uri? = null,
    onDeepLinkConsumed: () -> Unit = {}
) {
    val config by configManager.configFlow.collectAsStateWithLifecycle(initialValue = null)
    val resolvedConfig = config

    // Wait until DataStore emits the initial configuration so SetupScreen never flashes on launch
    if (resolvedConfig == null) {
        Box(modifier = Modifier.fillMaxSize())
        return
    }

    val navController = rememberNavController()
    val context = LocalContext.current
    val updateVm: TvUpdateViewModel = viewModel {
        TvUpdateViewModel(context.applicationContext as Application, configManager)
    }
    val updateUiState by updateVm.uiState.collectAsStateWithLifecycle()
    val initialStartDestination = remember {
        if (resolvedConfig.isValid) "main" else "setup"
    }

    LaunchedEffect(resolvedConfig.isValid, pendingDeepLink) {
        val currentRoute = navController.currentDestination?.route

        if (!resolvedConfig.isValid) {
            TvHomeChannelPublisher.clearAllPrograms(context.applicationContext)
            if (currentRoute != "setup") {
                navController.navigate("setup") {
                    popUpTo(0) { inclusive = true }
                }
            }
        } else {
            val deepLinkRoute = parseDeepLinkRoute(pendingDeepLink)
            if (deepLinkRoute != null) {
                onDeepLinkConsumed()
                if (currentRoute == "setup") {
                    navController.navigate("main") {
                        popUpTo(0) { inclusive = true }
                    }
                }
                navController.navigate(deepLinkRoute)
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = initialStartDestination,
        modifier = Modifier.fillMaxSize(),
        enterTransition = { fadeIn(animationSpec = tween(150)) },
        exitTransition = { fadeOut(animationSpec = tween(150)) },
        popEnterTransition = { fadeIn(animationSpec = tween(150)) },
        popExitTransition = { fadeOut(animationSpec = tween(150)) }
    ) {
        composable("setup") {
            val vm: SetupViewModel = viewModel {
                SetupViewModel(
                    application = context.applicationContext as Application,
                    configManager = configManager,
                    preferQrForAdd = true
                )
            }
            SetupScreen(
                viewModel = vm,
                onComplete = {
                    navController.navigate("main") {
                        popUpTo("setup") { inclusive = true }
                    }
                }
            )
        }
        composable(
            route = "settings?add={add}",
            arguments = listOf(
                navArgument("add") {
                    type = NavType.BoolType
                    defaultValue = false
                }
            )
        ) { backStackEntry ->
            val startInAddMode = backStackEntry.arguments?.getBoolean("add") ?: false
            val vm: SetupViewModel = viewModel(key = "settings_add_$startInAddMode") {
                SetupViewModel(
                    application = context.applicationContext as Application,
                    configManager = configManager,
                    isSettings = true,
                    startInAddMode = startInAddMode,
                    preferQrForAdd = true
                )
            }
            SetupScreen(
                viewModel = vm,
                isSettings = true,
                updateUiState = updateUiState,
                onCheckForUpdates = { updateVm.checkForUpdate(forceManual = true) },
                onOpenPlayStoreUpdate = { TvUpdateViewModel.openPlayStoreForUpdate(context) },
                onCancel = {
                    updateVm.clearStatusMessage()
                    navController.popBackStack()
                },
                onComplete = {
                    updateVm.clearStatusMessage()
                    navController.navigate("main") {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }
        composable("main") {
            val vm: MainViewModel = viewModel {
                MainViewModel(context.applicationContext as Application, configManager)
            }
            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner, updateVm) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        vm.refreshRecentlyWatchedIfNeeded()
                        updateVm.checkForUpdate(forceManual = false)
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            val uiState by vm.uiState.collectAsState()
            LaunchedEffect(uiState.activeServerId, uiState.recentlyWatched, uiState.hasFetchedActiveServer) {
                if (
                    uiState.activeServerId.isNotEmpty() &&
                    (uiState.hasFetchedActiveServer || uiState.recentlyWatched.isNotEmpty())
                ) {
                    TvHomeChannelPublisher.publishRecentlyWatched(
                        context = context.applicationContext,
                        items = uiState.recentlyWatched,
                        serverId = uiState.activeServerId
                    )
                }
            }
            MainScreen(
                viewModel = vm,
                updateUiState = updateUiState,
                onUpdateClick = { TvUpdateViewModel.openPlayStoreForUpdate(context) },
                onSnoozeUpdateClick = updateVm::snoozeAvailableUpdate,
                onLibraryClick = { libraryId ->
                    navController.navigate("library/$libraryId")
                },
                onItemClick = { id, type, showId ->
                    if (type == "movie") {
                        navController.navigate("playback/movie/$id")
                    } else if (showId != null) {
                        navController.navigate("playback/show/$showId/episode/$id")
                    }
                },
                onSettingsClick = {
                    navController.navigate("settings?add=false")
                },
                onAddServerClick = {
                    navController.navigate("settings?add=true")
                }
            )
        }
        composable(
            route = "library/{libraryId}",
            arguments = listOf(navArgument("libraryId") { type = NavType.IntType })
        ) { backStackEntry ->
            val libraryId = backStackEntry.arguments?.getInt("libraryId") ?: 0
            val activeKey = resolvedConfig.id
            val vm: LibraryViewModel = viewModel(key = "library_${activeKey}_$libraryId") {
                LibraryViewModel(context.applicationContext as Application, configManager, libraryId)
            }
            LibraryScreen(
                viewModel = vm,
                onItemClick = { id, type ->
                    if (type == "movie") {
                        navController.navigate("movie/$id")
                    } else {
                        navController.navigate("show/$id")
                    }
                }
            )
        }
        composable(
            route = "show/{showId}",
            arguments = listOf(navArgument("showId") { type = NavType.IntType })
        ) { backStackEntry ->
            val showId = backStackEntry.arguments?.getInt("showId") ?: 0
            val activeKey = resolvedConfig.id
            val vm: ShowDetailViewModel = viewModel(key = "show_${activeKey}_$showId") {
                ShowDetailViewModel(context.applicationContext as Application, configManager, showId)
            }
            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner, vm) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        vm.refreshOnResume()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }
            ShowDetailScreen(
                viewModel = vm,
                onEpisodeClick = { episodeId, startFromBeginning ->
                    navController.navigate("playback/show/$showId/episode/$episodeId?startFromBeginning=$startFromBeginning")
                }
            )
        }
        composable(
            route = "movie/{movieId}",
            arguments = listOf(navArgument("movieId") { type = NavType.IntType })
        ) { backStackEntry ->
            val movieId = backStackEntry.arguments?.getInt("movieId") ?: 0
            val activeKey = resolvedConfig.id
            val vm: MovieDetailViewModel = viewModel(key = "movie_${activeKey}_$movieId") {
                MovieDetailViewModel(context.applicationContext as Application, configManager, movieId)
            }
            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner, vm) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        vm.refreshOnResume()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }
            MovieDetailScreen(
                viewModel = vm,
                onPlayClick = { id, startFromBeginning ->
                    navController.navigate("playback/movie/$id?startFromBeginning=$startFromBeginning")
                }
            )
        }
        composable(
            route = "playback/movie/{movieId}?startFromBeginning={startFromBeginning}",
            arguments = listOf(
                navArgument("movieId") { type = NavType.IntType },
                navArgument("startFromBeginning") {
                    type = NavType.BoolType
                    defaultValue = false
                }
            )
        ) { backStackEntry ->
            val movieId = backStackEntry.arguments?.getInt("movieId") ?: 0
            val startFromBeginning = backStackEntry.arguments?.getBoolean("startFromBeginning") ?: false
            val activeKey = resolvedConfig.id
            val vm: PlaybackViewModel = viewModel(key = "playback_movie_${activeKey}_${movieId}_$startFromBeginning") {
                PlaybackViewModel(
                    application = context.applicationContext as Application,
                    configManager = configManager,
                    movieId = movieId,
                    initialStartFromBeginning = startFromBeginning
                )
            }
            PlaybackScreen(viewModel = vm)
        }
        composable(
            route = "playback/show/{showId}/episode/{episodeId}?startFromBeginning={startFromBeginning}",
            arguments = listOf(
                navArgument("showId") { type = NavType.IntType },
                navArgument("episodeId") { type = NavType.IntType },
                navArgument("startFromBeginning") {
                    type = NavType.BoolType
                    defaultValue = false
                }
            )
        ) { backStackEntry ->
            val showId = backStackEntry.arguments?.getInt("showId") ?: 0
            val episodeId = backStackEntry.arguments?.getInt("episodeId") ?: 0
            val startFromBeginning = backStackEntry.arguments?.getBoolean("startFromBeginning") ?: false
            val activeKey = resolvedConfig.id
            val vm: PlaybackViewModel = viewModel(key = "playback_episode_${activeKey}_${episodeId}_$startFromBeginning") {
                PlaybackViewModel(
                    application = context.applicationContext as Application,
                    configManager = configManager,
                    showId = showId,
                    episodeId = episodeId,
                    initialStartFromBeginning = startFromBeginning
                )
            }
            PlaybackScreen(viewModel = vm)
        }
    }
}
