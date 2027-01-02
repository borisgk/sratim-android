package com.rus9n.sratim.mobile

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import com.rus9n.sratim.core.data.ConfigManager
import com.rus9n.sratim.core.viewmodel.*
import com.rus9n.sratim.mobile.ui.details.MovieDetailScreen
import com.rus9n.sratim.mobile.ui.details.ShowDetailScreen
import com.rus9n.sratim.mobile.ui.library.LibraryScreen
import com.rus9n.sratim.mobile.ui.main.MainScreen
import com.rus9n.sratim.mobile.ui.playback.PlaybackScreen
import com.rus9n.sratim.mobile.ui.setup.SetupScreen
import com.rus9n.sratim.mobile.ui.theme.SratimTheme
import com.rus9n.sratim.mobile.update.MobileUpdateViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val configManager = ConfigManager(applicationContext)

        setContent {
            SratimTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color.Black
                ) {
                    AppNavigation(configManager)
                }
            }
        }
    }
}

@Composable
fun AppNavigation(configManager: ConfigManager) {
    val config by configManager.configFlow.collectAsStateWithLifecycle(initialValue = null)
    val resolvedConfig = config

    // Wait until DataStore emits the initial configuration so SetupScreen never flashes on launch
    if (resolvedConfig == null) {
        Box(modifier = Modifier.fillMaxSize())
        return
    }

    val navController = rememberNavController()
    val context = LocalContext.current
    val updateVm: MobileUpdateViewModel = viewModel {
        MobileUpdateViewModel(context.applicationContext as Application, configManager)
    }
    val updateUiState by updateVm.uiState.collectAsStateWithLifecycle()
    val updateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            updateVm.onUpdateFlowAccepted()
        } else {
            updateVm.onUpdateFlowDismissed()
        }
    }
    val initialStartDestination = remember {
        if (resolvedConfig.isValid) "main" else "setup"
    }

    LaunchedEffect(resolvedConfig.isValid) {
        val currentRoute = navController.currentDestination?.route
        if (!resolvedConfig.isValid && currentRoute != "setup") {
            navController.navigate("setup") {
                popUpTo(0) { inclusive = true }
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
                SetupViewModel(context.applicationContext as Application, configManager)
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
            route = "settings?add={add}&sendToTv={sendToTv}",
            arguments = listOf(
                navArgument("add") {
                    type = NavType.BoolType
                    defaultValue = false
                },
                navArgument("sendToTv") {
                    type = NavType.BoolType
                    defaultValue = false
                }
            )
        ) { backStackEntry ->
            val startInAddMode = backStackEntry.arguments?.getBoolean("add") ?: false
            val autoLaunchSendToTv = backStackEntry.arguments?.getBoolean("sendToTv") ?: false
            val vm: SetupViewModel = viewModel(key = "settings_add_${startInAddMode}_tv_$autoLaunchSendToTv") {
                SetupViewModel(
                    application = context.applicationContext as Application,
                    configManager = configManager,
                    isSettings = true,
                    startInAddMode = startInAddMode
                )
            }
            SetupScreen(
                viewModel = vm,
                isSettings = true,
                autoLaunchSendToTv = autoLaunchSendToTv,
                updateUiState = updateUiState,
                onCheckForUpdates = { updateVm.checkForUpdate(updateLauncher, forceManual = true) },
                onCompleteUpdate = updateVm::completeUpdate,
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
                        updateVm.checkForUpdate(updateLauncher, forceManual = false)
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }
            MainScreen(
                viewModel = vm,
                updateUiState = updateUiState,
                onCompleteUpdate = updateVm::completeUpdate,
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
                    navController.navigate("settings?add=false&sendToTv=false")
                },
                onAddServerClick = {
                    navController.navigate("settings?add=true&sendToTv=false")
                },
                onSendToTvClick = {
                    navController.navigate("settings?add=false&sendToTv=true")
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
                },
                onBack = { navController.popBackStack() }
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
                },
                onBack = { navController.popBackStack() }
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
                },
                onBack = { navController.popBackStack() }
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
