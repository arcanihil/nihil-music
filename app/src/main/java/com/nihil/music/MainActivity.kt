package com.nihil.music

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.nihil.music.core.settings.AppSettings
import com.nihil.music.core.theme.ArcaneAmethyst
import com.nihil.music.core.theme.ArcaneBackground
import com.nihil.music.core.theme.ArcaneGlassCard
import com.nihil.music.core.theme.BottomBarBackground
import com.nihil.music.core.theme.CelestialGold
import com.nihil.music.core.theme.DuskSlate
import com.nihil.music.core.theme.NihilMusicTheme
import com.nihil.music.feature.downloader.DownloaderScreen
import com.nihil.music.feature.downloader.DownloaderViewModel
import com.nihil.music.feature.library.LibraryRepository
import com.nihil.music.feature.library.LibraryScreen
import com.nihil.music.feature.player.AudioVisualizerManager
import com.nihil.music.feature.player.EqualizerManager
import com.nihil.music.feature.player.FullPlayerOverlay
import com.nihil.music.feature.player.MiniPlayerBar
import com.nihil.music.feature.player.PlayerController
import com.nihil.music.feature.settings.SettingsScreen
import com.nihil.music.feature.stats.StatsScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

private enum class AppDestination(val route: String, val label: String, val icon: ImageVector) {
    LIBRARY("library", "Медиатека", Icons.Rounded.LibraryMusic),
    DOWNLOADS("downloads", "Загрузки", Icons.Rounded.Download),
    STATS("stats", "Хроники", Icons.Rounded.AutoGraph),
    SETTINGS("settings", "Настройки", Icons.Rounded.Settings),
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var playerController: PlayerController

    @Inject
    lateinit var equalizerManager: EqualizerManager

    @Inject
    lateinit var visualizerManager: AudioVisualizerManager

    @Inject
    lateinit var appSettings: AppSettings

    @Inject
    lateinit var libraryRepository: LibraryRepository

    private var pendingSharedText = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        setContent {
            val prefs by appSettings.preferences.collectAsStateWithLifecycle(
                initialValue = com.nihil.music.core.settings.UserPreferences(),
            )
            NihilMusicTheme(appTheme = prefs.appTheme) {
                val playerState by playerController.state.collectAsStateWithLifecycle()
                val eqState by equalizerManager.state.collectAsStateWithLifecycle()
                val isVisualizerLive by visualizerManager.isLive.collectAsStateWithLifecycle()
                val navController = rememberNavController()
                val backStackEntry by navController.currentBackStackEntryAsState()
                val currentRoute = backStackEntry?.destination?.route ?: AppDestination.LIBRARY.route

                var askedAudioEffectPerm by remember { mutableStateOf(false) }
                var isForeground by remember { mutableStateOf(true) }
                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_START -> isForeground = true
                            Lifecycle.Event.ON_STOP -> isForeground = false
                            else -> Unit
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }
                val visualizerPermLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                ) { granted ->
                    if (granted) visualizerManager.onPermissionGranted()
                }
                LaunchedEffect(playerState.isPlaying, playerState.isFullPlayerVisible, isForeground) {
                    val active = playerState.isPlaying && playerState.isFullPlayerVisible && isForeground
                    visualizerManager.setCaptureActive(active)
                    if (active && !askedAudioEffectPerm &&
                        ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.RECORD_AUDIO,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        askedAudioEffectPerm = true
                        visualizerPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }

                val audioPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Manifest.permission.READ_MEDIA_AUDIO
                } else {
                    Manifest.permission.READ_EXTERNAL_STORAGE
                }
                var hasAudioPermission by remember {
                    mutableStateOf(
                        ContextCompat.checkSelfPermission(this, audioPermission) == PackageManager.PERMISSION_GRANTED,
                    )
                }

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions(),
                ) { results ->
                    hasAudioPermission = results[audioPermission] == true
                    if (hasAudioPermission) {
                        CoroutineScope(Dispatchers.IO).launch {
                            libraryRepository.migrateDownloadedFilesMetadata(
                                skipTrackId = playerController.state.value.currentTrack?.id,
                            )
                            libraryRepository.scanDeviceAudio()
                        }
                    }
                }

                LaunchedEffect(Unit) {
                    val toRequest = buildList {
                        if (!hasAudioPermission) add(audioPermission)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(
                                this@MainActivity,
                                Manifest.permission.POST_NOTIFICATIONS,
                            ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                    if (toRequest.isNotEmpty()) {
                        permissionLauncher.launch(toRequest.toTypedArray())
                    } else {
                        CoroutineScope(Dispatchers.IO).launch {
                            libraryRepository.migrateDownloadedFilesMetadata(
                                skipTrackId = playerController.state.value.currentTrack?.id,
                            )
                            libraryRepository.scanDeviceAudio()
                        }
                    }
                }

                val downloaderVm: DownloaderViewModel = hiltViewModel()
                val shared = pendingSharedText.value
                LaunchedEffect(shared) {
                    if (!shared.isNullOrBlank()) {
                        playerController.closeFullPlayer()
                        downloaderVm.submitSharedText(shared)
                        pendingSharedText.value = null
                        navController.navigate(AppDestination.DOWNLOADS.route) {
                            popUpTo(AppDestination.LIBRARY.route) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                }

                ArcaneBackground(
                    showStars = prefs.showStarsBackground && !playerState.isFullPlayerVisible,
                    appTheme = prefs.appTheme,
                ) {
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val isLandscape = maxWidth > maxHeight
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .navigationBarsPadding(),
                        ) {
                            NavHost(
                                navController = navController,
                                startDestination = AppDestination.LIBRARY.route,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                            ) {
                                composable(AppDestination.LIBRARY.route) {
                                    LibraryScreen(
                                        hasAudioPermission = hasAudioPermission,
                                        onRequestAudioPermission = {
                                            permissionLauncher.launch(arrayOf(audioPermission))
                                        },
                                    )
                                }
                                composable(AppDestination.DOWNLOADS.route) {
                                    DownloaderScreen(
                                        onOpenSettings = {
                                            navController.navigate(AppDestination.SETTINGS.route) {
                                                popUpTo(AppDestination.LIBRARY.route) { saveState = true }
                                                launchSingleTop = true
                                                restoreState = true
                                            }
                                        },
                                        viewModel = downloaderVm,
                                    )
                                }
                                composable(AppDestination.STATS.route) {
                                    StatsScreen()
                                }
                                composable(AppDestination.SETTINGS.route) {
                                    SettingsScreen()
                                }
                            }

                            if (isLandscape) {
                                // Compact side-by-side bottom bar in landscape to preserve vertical content room
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (playerState.currentTrack != null) {
                                        MiniPlayerBar(
                                            state = playerState,
                                            progressFlow = playerController.progress,
                                            appTheme = prefs.appTheme,
                                            isAnimationActive = !playerState.isFullPlayerVisible,
                                            compact = true,
                                            modifier = Modifier
                                                .weight(0.46f)
                                                .height(54.dp),
                                            onExpand = playerController::openFullPlayer,
                                            onTogglePlay = playerController::togglePlayPause,
                                            onNext = playerController::skipNext,
                                        )
                                    }
                                    ArcaneBottomNavBar(
                                        currentRoute = currentRoute,
                                        compact = true,
                                        modifier = (if (playerState.currentTrack != null) {
                                            Modifier.weight(0.54f)
                                        } else {
                                            Modifier.fillMaxWidth()
                                        }).height(54.dp),
                                        onSelect = { dest ->
                                            if (currentRoute != dest.route) {
                                                navController.navigate(dest.route) {
                                                    popUpTo(AppDestination.LIBRARY.route) { saveState = true }
                                                    launchSingleTop = true
                                                    restoreState = true
                                                }
                                            }
                                        },
                                    )
                                }
                            } else {
                                // Anchored bottom stack: MiniPlayer + Bottom Navigation (no overlap with content)
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp, bottom = 8.dp),
                                ) {
                                    if (playerState.currentTrack != null) {
                                        MiniPlayerBar(
                                            state = playerState,
                                            progressFlow = playerController.progress,
                                            appTheme = prefs.appTheme,
                                            isAnimationActive = !playerState.isFullPlayerVisible,
                                            onExpand = playerController::openFullPlayer,
                                            onTogglePlay = playerController::togglePlayPause,
                                            onNext = playerController::skipNext,
                                        )
                                    }
                                    ArcaneBottomNavBar(
                                        currentRoute = currentRoute,
                                        onSelect = { dest ->
                                            if (currentRoute != dest.route) {
                                                navController.navigate(dest.route) {
                                                    popUpTo(AppDestination.LIBRARY.route) { saveState = true }
                                                    launchSingleTop = true
                                                    restoreState = true
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }

                        // Full-screen animated magical player overlay
                        FullPlayerOverlay(
                            state = playerState,
                            progressFlow = playerController.progress,
                            eqState = eqState,
                            onSampleVisualizer = visualizerManager::copyBarsInto,
                            isVisualizerLive = isVisualizerLive,
                            showStars = prefs.showStarsBackground,
                            appTheme = prefs.appTheme,
                            onClose = playerController::closeFullPlayer,
                            onTogglePlay = playerController::togglePlayPause,
                            onNext = playerController::skipNext,
                            onPrevious = playerController::skipPrevious,
                            onSeekTo = playerController::seekTo,
                            onToggleShuffle = playerController::toggleShuffle,
                            onCycleRepeat = playerController::cycleRepeatMode,
                            onToggleFavorite = {
                                val track = playerState.currentTrack ?: return@FullPlayerOverlay
                                CoroutineScope(Dispatchers.IO).launch {
                                    libraryRepository.toggleFavorite(track.id, track.isFavorite)
                                    playerController.notifyTrackUpdated(track.copy(isFavorite = !track.isFavorite))
                                }
                            },
                            onSelectSpeed = playerController::setPlaybackSpeed,
                            onSelectSleepTimer = playerController::setSleepTimer,
                            onToggleEqEnabled = equalizerManager::setEnabled,
                            onSelectEqPreset = equalizerManager::applyPreset,
                            onChangeEqBand = equalizerManager::setBandLevel,
                            onChangeBassBoost = equalizerManager::setBassBoost,
                            onToggleAutoHeadroom = equalizerManager::setAutoHeadroom,
                            onPlayQueueIndex = { idx ->
                                playerState.queue.getOrNull(idx)?.let {
                                    playerController.playTrack(it, playerState.queue)
                                }
                            },
                            onMoveQueueItem = playerController::moveQueueItem,
                            onRemoveQueueItem = playerController::removeFromQueue,
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val shared = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!shared.isNullOrBlank()) {
                pendingSharedText.value = shared
            }
        }
    }
}

@Composable
private fun ArcaneBottomNavBar(
    currentRoute: String,
    onSelect: (AppDestination) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    ArcaneGlassCard(
        modifier = if (compact) {
            modifier
        } else {
            modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
        },
        shape = RoundedCornerShape(if (compact) 18.dp else 22.dp),
        backgroundColor = BottomBarBackground,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (compact) Modifier.fillMaxHeight() else Modifier)
                .padding(horizontal = if (compact) 4.dp else 8.dp, vertical = if (compact) 4.dp else 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppDestination.entries.forEach { dest ->
                val selected = currentRoute == dest.route
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(if (compact) 12.dp else 14.dp))
                        .background(if (selected) ArcaneAmethyst.copy(alpha = 0.25f) else Color.Transparent)
                        .clickable { onSelect(dest) }
                        .padding(vertical = if (compact) 4.dp else 7.dp, horizontal = if (compact) 2.dp else 0.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = dest.icon,
                        contentDescription = dest.label,
                        tint = if (selected) CelestialGold else DuskSlate,
                        modifier = Modifier.size(if (compact) 19.dp else 22.dp),
                    )
                    Spacer(Modifier.height(if (compact) 1.dp else 2.dp))
                    Text(
                        text = dest.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) CelestialGold else DuskSlate,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
