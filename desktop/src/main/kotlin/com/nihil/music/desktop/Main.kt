package com.nihil.music.desktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPainter
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileLock
import javax.imageio.ImageIO
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter
import kotlin.concurrent.thread
import kotlin.system.exitProcess

private const val SINGLE_INSTANCE_PORT = 47621

private class SingleInstanceHandle(
    val server: ServerSocket,
    val lock: FileLock,
    val raf: RandomAccessFile,
) {
    fun close() {
        runCatching { server.close() }
        runCatching { lock.release() }
        runCatching { raf.close() }
    }
}

private fun acquireSingleInstanceOrSignalExisting(): SingleInstanceHandle? {
    val appData = System.getenv("APPDATA")
    val dir = if (!appData.isNullOrBlank()) File(appData, "NihilMusic") else File(System.getProperty("user.home"), ".nihil-music")
    dir.mkdirs()
    val lockFile = File(dir, "instance.lock")
    var raf: RandomAccessFile? = null
    val lock = runCatching {
        RandomAccessFile(lockFile, "rw").also { raf = it }.channel.tryLock()
    }.getOrNull()
    val openedRaf = raf

    if (lock == null || openedRaf == null) {
        runCatching { openedRaf?.close() }
        // Another instance holds the OS file lock — ask it to bring its window to the front and exit!
        runCatching {
            Socket(InetAddress.getLoopbackAddress(), SINGLE_INSTANCE_PORT).use { s ->
                s.soTimeout = 1000
                s.getOutputStream().write("SHOW\n".toByteArray())
                s.getOutputStream().flush()
            }
        }
        return null
    }

    val server = runCatching {
        ServerSocket(SINGLE_INSTANCE_PORT, 4, InetAddress.getLoopbackAddress())
    }.getOrNull()
    if (server == null) {
        runCatching { lock.release() }
        runCatching { openedRaf.close() }
        runCatching {
            Socket(InetAddress.getLoopbackAddress(), SINGLE_INSTANCE_PORT).use { s ->
                s.soTimeout = 1000
                s.getOutputStream().write("SHOW\n".toByteArray())
                s.getOutputStream().flush()
            }
        }
        return null
    }
    return SingleInstanceHandle(server, lock, openedRaf)
}

fun main() {
    // Atomic single-instance lock acquired synchronously BEFORE Compose starts (zero race condition!)
    val singleInstance = acquireSingleInstanceOrSignalExisting() ?: exitProcess(0)

    val controller = DesktopController()
    val trayImage = runCatching {
        val stream = DesktopController::class.java.getResourceAsStream("/nihil_music_tray.png")
        stream?.use { ImageIO.read(it) }
    }.getOrNull()
    val windowImage = runCatching {
        val stream = DesktopController::class.java.getResourceAsStream("/nihil_music.png")
        stream?.use { ImageIO.read(it) }
    }.getOrNull()

    application {
        var windowVisible by remember { mutableStateOf(true) }
        val windowState = rememberWindowState(size = DpSize(1120.dp, 740.dp))
        val trayState = rememberTrayState()
        val uiState by controller.state.collectAsState()

        // Listen for second-launch "SHOW" signal
        LaunchedEffect(Unit) {
            thread(name = "nihil-single-instance", isDaemon = true) {
                while (!singleInstance.server.isClosed) {
                    runCatching {
                        val client = singleInstance.server.accept()
                        val msg = client.getInputStream().bufferedReader().readLine()
                        client.close()
                        if (msg == "SHOW") {
                            SwingUtilities.invokeLater { windowVisible = true }
                        }
                    }
                }
            }
        }

        val exitCleanly: () -> Unit = {
            singleInstance.close()
            controller.shutdown()
            exitApplication()
        }

        // System tray icon in Windows notification area (next to clock)
        val iconPainter = remember(trayImage) { trayImage?.toPainter() }
        if (iconPainter != null) {
            Tray(
                state = trayState,
                icon = iconPainter,
                tooltip = buildString {
                    append("Nihil Music")
                    uiState.currentTrack?.let {
                        append(" — ")
                        append(it.title)
                        if (it.artist.isNotBlank()) append(" (${it.artist})")
                    }
                },
                onAction = { windowVisible = !windowVisible },
                menu = {
                    Item(
                        text = if (windowVisible) "Свернуть в трей" else "Открыть Nihil Music",
                        onClick = { windowVisible = !windowVisible },
                    )
                    Separator()
                    Item(
                        text = if (uiState.isPlaying) "Пауза" else "Воспроизвести",
                        onClick = controller::togglePlayPause,
                    )
                    Item(
                        text = "Следующий трек",
                        onClick = { controller.skipNext() },
                    )
                    Item(
                        text = "Предыдущий трек",
                        onClick = controller::skipPrevious,
                    )
                    Separator()
                    Item(
                        text = "Выход",
                        onClick = exitCleanly,
                    )
                },
            )
        }

        Window(
            visible = windowVisible,
            onCloseRequest = {
                if (uiState.settings.minimizeToTrayOnClose) {
                    windowVisible = false
                } else {
                    exitCleanly()
                }
            },
            title = "Nihil Music",
            icon = remember(windowImage) { windowImage?.toPainter() },
            state = windowState,
        ) {
            NihilDesktopTheme {
                DesktopAppRoot(
                    controller = controller,
                    state = uiState,
                )
            }
        }
    }
}

@Composable
private fun DesktopAppRoot(
    controller: DesktopController,
    state: DesktopUiState,
) {
    var trackForPlaylist by remember { mutableStateOf<TrackEntity?>(null) }
    var trackToDelete by remember { mutableStateOf<TrackEntity?>(null) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var showMergeArtists by remember { mutableStateOf(false) }

    val cachedPlayCounts = remember(state.library.sessions) {
        controller.playCounts()
    }
    val cachedVisibleTracks = remember(
        state.library,
        state.page,
        state.selectedPlaylistId,
        state.searchQuery,
        state.sortMode,
    ) {
        controller.visibleTracks()
    }
    val localTrackCount = remember(state.library.tracks) {
        state.library.tracks.count { !it.uri.startsWith("remote://") }
    }

    ArcaneBackground(
        showStars = state.settings.showStarsBackground && !state.isFullPlayerVisible,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top body: Sidebar + Active Page
            Row(modifier = Modifier.fillMaxWidth().weight(1f)) {
                SidebarRail(
                    page = state.page,
                    trackCount = localTrackCount,
                    onSelectPage = controller::setPage,
                )

                Box(modifier = Modifier.fillMaxHeight().weight(1f).padding(16.dp)) {
                    when (state.page) {
                        DesktopPage.LIBRARY, DesktopPage.FAVORITES -> {
                            LibraryContent(
                                title = if (state.page == DesktopPage.FAVORITES) "Избранное" else "Медиатека",
                                state = state,
                                tracks = cachedVisibleTracks,
                                playCounts = cachedPlayCounts,
                                onSearch = controller::setSearchQuery,
                                onSort = controller::setSortMode,
                                onRescan = { controller.rescanFolders() },
                                onShuffleSmart = controller::playShuffledSmart,
                                onPlay = { t -> controller.playTrack(t, cachedVisibleTracks) },
                                onToggleFav = controller::toggleFavorite,
                                onAddToPlaylist = { t -> trackForPlaylist = t },
                                onRemoveFromList = { t -> controller.deleteTrack(t, fromDisk = false) },
                                onDeleteFromDisk = { t -> trackToDelete = t },
                                onAddFolder = {
                                    pickFolder()?.let { controller.addMusicFolder(it.absolutePath) }
                                },
                            )
                        }
                        DesktopPage.DOWNLOADS -> {
                            DownloadsContent(
                                state = state,
                                isVkConnected = controller.isVkConnected(),
                                downloadsDir = controller.downloader.downloadsDir.absolutePath,
                                onEnqueue = controller::enqueueDownload,
                                onRetry = controller::retryDownload,
                                onRetryAll = controller::retryAllFailedDownloads,
                                onCancel = controller::cancelDownload,
                                onCancelAll = controller::cancelAllActiveDownloads,
                                onOpenSettings = { controller.setPage(DesktopPage.SETTINGS) },
                                onOpenFolder = {
                                    runCatching { java.awt.Desktop.getDesktop().open(controller.downloader.downloadsDir) }
                                },
                            )
                        }
                        DesktopPage.PLAYLISTS -> {
                            PlaylistsContent(
                                state = state,
                                controller = controller,
                                onCreatePlaylist = { showCreatePlaylist = true },
                                onDeleteFromDisk = { t -> trackToDelete = t },
                            )
                        }
                        DesktopPage.STATS -> {
                            StatsContent(
                                state = state,
                                onPeriod = controller::setStatsPeriod,
                                onStep = controller::stepStatsPeriod,
                                onPlayTrack = { t -> controller.playTrack(t, listOf(t)) },
                                onOpenArtist = controller::openArtistTracks,
                            )
                        }
                        DesktopPage.SETTINGS -> {
                            SettingsContent(
                                state = state,
                                onAddFolder = { pickFolder()?.let { controller.addMusicFolder(it.absolutePath) } },
                                onRemoveFolder = controller::removeMusicFolder,
                                onRescan = { controller.rescanFolders() },
                                onRemoveDuplicates = controller::removeDuplicates,
                                onOpenMergeArtists = { showMergeArtists = true },
                                onToggleTray = controller::toggleMinimizeToTray,
                                onToggleStars = controller::toggleStarsBackground,
                                onImportBackup = {
                                    pickOpenJson()?.let { controller.importPhoneBackup(it) }
                                },
                                onExportBackup = {
                                    pickSaveFile(controller.storage.suggestBackupFileName(), "JSON бэкап", "json")
                                        ?.let { controller.exportBackup(it) }
                                },
                                onExportCsv = {
                                    pickSaveFile(controller.storage.suggestCsvFileName(), "CSV таблица", "csv")
                                        ?.let { controller.exportCsv(it) }
                                },
                                onUpdateYtDlp = controller::updateYtDlp,
                                isVkConnected = controller.isVkConnected(),
                                onSaveVkCookies = controller::saveVkCookies,
                                onImportVkCookiesFile = {
                                    pickOpenTextFile("Выберите cookies.txt для VK", "txt")
                                        ?.let { f -> controller.saveVkCookies(f.readText(Charsets.UTF_8)) }
                                },
                                onClearVkCookies = controller::clearVkCookies,
                                onImportVkFromBrowser = controller::importVkFromBrowser,
                            )
                        }
                    }
                }
            }

            // Bottom anchored status toast + player bar
            if (!state.statusMessage.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = state.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = AstralCyan,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(onClick = controller::clearStatus, modifier = Modifier.size(22.dp)) {
                        Icon(Icons.Rounded.Close, null, tint = DuskSlate, modifier = Modifier.size(14.dp))
                    }
                }
            }

            BottomPlayerBar(
                state = state,
                progressFlow = controller.progress,
                onTogglePlay = controller::togglePlayPause,
                onPrev = controller::skipPrevious,
                onNext = { controller.skipNext() },
                onSeek = controller::seekTo,
                onToggleShuffle = controller::toggleShuffle,
                onCycleRepeat = controller::cycleRepeatMode,
                onVolumeChange = controller::setVolume,
                onToggleFav = { state.currentTrack?.let(controller::toggleFavorite) },
                onOpenEq = { controller.setShowEqDialog(true) },
                onOpenQueue = { controller.setShowQueueDialog(true) },
                onExpand = { controller.setFullPlayerVisible(true) },
            )
        }

        // Fullscreen Visualizer Overlay
        AnimatedVisibility(visible = state.isFullPlayerVisible && state.currentTrack != null, enter = fadeIn(), exit = fadeOut()) {
            val cur = state.currentTrack ?: return@AnimatedVisibility
            FullPlayerOverlay(
                track = cur,
                state = state,
                progressFlow = controller.progress,
                onSampleBars = controller::copyVisualizerBars,
                onClose = { controller.setFullPlayerVisible(false) },
                onTogglePlay = controller::togglePlayPause,
                onPrev = controller::skipPrevious,
                onNext = { controller.skipNext() },
                onSeek = controller::seekTo,
                onToggleShuffle = controller::toggleShuffle,
                onCycleRepeat = controller::cycleRepeatMode,
                onToggleFav = { controller.toggleFavorite(cur) },
                onOpenEq = { controller.setShowEqDialog(true) },
            )
        }
    }

    // Dialogs
    if (showCreatePlaylist) {
        CreatePlaylistDialog(
            onDismiss = { showCreatePlaylist = false },
            onCreate = { name ->
                controller.createPlaylist(name)
                showCreatePlaylist = false
            },
        )
    }

    trackForPlaylist?.let { target ->
        AlertDialog(
            onDismissRequest = { trackForPlaylist = null },
            containerColor = MidnightIndigo,
            title = { Text("Добавить в плейлист", color = StarlightWhite) },
            text = {
                if (state.library.playlists.isEmpty()) {
                    Text("Сначала создайте плейлист во вкладке «Плейлисты».", color = MistLavender)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.library.playlists.forEach { pl ->
                            ArcaneGlassCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        controller.addTrackToPlaylist(pl.id, target.id)
                                        trackForPlaylist = null
                                    },
                            ) {
                                Text(pl.name, color = StarlightWhite, modifier = Modifier.padding(12.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { trackForPlaylist = null }) { Text("Закрыть", color = AstralCyan) }
            },
        )
    }

    trackToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { trackToDelete = null },
            containerColor = MidnightIndigo,
            title = { Text("Удалить файл с ПК?", color = StarlightWhite) },
            text = {
                Text(
                    "«${target.title}»${target.artist.takeIf(String::isNotBlank)?.let { " — $it" }.orEmpty()} будет перемещён в корзину Windows (или удалён с диска).",
                    color = MistLavender,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        controller.deleteTrack(target, fromDisk = true)
                        trackToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonAlert),
                ) { Text("Удалить", color = StarlightWhite) }
            },
            dismissButton = {
                TextButton(onClick = { trackToDelete = null }) { Text("Отмена", color = MistLavender) }
            },
        )
    }

    if (showMergeArtists) {
        MergeArtistsDialog(
            artists = controller.library.getArtistGroups(state.library),
            onDismiss = { showMergeArtists = false },
            onMerge = { sources, target ->
                controller.mergeArtists(sources, target)
                showMergeArtists = false
            },
        )
    }

    if (state.showEqDialog) {
        EqualizerDialog(
            eq = state.settings.eq,
            onUpdate = controller::updateEq,
            onDismiss = { controller.setShowEqDialog(false) },
        )
    }

    if (state.showQueueDialog) {
        AlertDialog(
            onDismissRequest = { controller.setShowQueueDialog(false) },
            containerColor = MidnightIndigo,
            title = { Text("Очередь (${state.queue.size})", color = StarlightWhite) },
            text = {
                LazyColumn(modifier = Modifier.width(420.dp).height(360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(state.queue, key = { it.id }) { t ->
                        val isCur = t.id == state.currentTrack?.id
                        ArcaneGlassCard(
                            accentBorder = isCur,
                            modifier = Modifier.fillMaxWidth().clickable { controller.playTrack(t, state.queue) },
                        ) {
                            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                DesktopCoverArt(t.coverUri, Modifier.size(36.dp), RoundedCornerShape(8.dp), 16.dp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(t.title, color = if (isCur) CelestialGold else StarlightWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(t.artist.ifBlank { "Неизвестный" }, style = MaterialTheme.typography.bodySmall, color = MistLavender, maxLines = 1)
                                }
                                Text(formatDurationMs(t.durationMs), style = MaterialTheme.typography.bodySmall, color = DuskSlate)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { controller.setShowQueueDialog(false) }) { Text("Закрыть", color = AstralCyan) }
            },
        )
    }

    state.selectedArtist?.let { artistName ->
        AlertDialog(
            onDismissRequest = controller::closeArtistTracks,
            containerColor = MidnightIndigo,
            title = {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(artistName, color = StarlightWhite)
                        Text("${state.selectedArtistTracks.size} ${pluralTracks(state.selectedArtistTracks.size)}", style = MaterialTheme.typography.bodySmall, color = MistLavender)
                    }
                }
            },
            text = {
                val tracks = state.selectedArtistTracks.map { it.track }.filter { !it.uri.startsWith("remote://") }
                Column(Modifier.width(460.dp)) {
                    if (tracks.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    controller.playTrack(tracks.first(), tracks)
                                    controller.closeArtistTracks()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                            ) { Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(4.dp)); Text("Играть") }
                            OutlinedButton(
                                onClick = {
                                    val sh = tracks.shuffled()
                                    controller.playTrack(sh.first(), sh)
                                    controller.closeArtistTracks()
                                },
                            ) { Icon(Icons.Rounded.Shuffle, null, tint = CelestialGold); Spacer(Modifier.width(4.dp)); Text("Перемешать", color = StarlightWhite) }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    LazyColumn(Modifier.height(340.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(state.selectedArtistTracks, key = { it.track.id }) { item ->
                            val isRemote = item.track.uri.startsWith("remote://")
                            ArcaneGlassCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !isRemote) {
                                        controller.playTrack(item.track, tracks.ifEmpty { listOf(item.track) })
                                        controller.closeArtistTracks()
                                    },
                            ) {
                                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    DesktopCoverArt(item.track.coverUri, Modifier.size(38.dp), RoundedCornerShape(8.dp), 16.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(item.track.title, color = if (isRemote) MistLavender else StarlightWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val sub = when {
                                            isRemote -> "Только статистика (нет файла на ПК)"
                                            item.playCount > 0 || item.totalListenedMs > 0L -> "${item.playCount}× • ${formatListeningDuration(item.totalListenedMs)}"
                                            else -> item.track.artist.ifBlank { "Неизвестный" }
                                        }
                                        Text(sub, style = MaterialTheme.typography.bodySmall, color = if (item.playCount > 0) AstralCyan else DuskSlate, maxLines = 1)
                                    }
                                    Text(formatDurationMs(item.track.durationMs), style = MaterialTheme.typography.bodySmall, color = MistLavender)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = controller::closeArtistTracks) { Text("Закрыть", color = AstralCyan) } },
        )
    }
}

@Composable
private fun SidebarRail(
    page: DesktopPage,
    trackCount: Int,
    onSelectPage: (DesktopPage) -> Unit,
) {
    Column(
        modifier = Modifier
            .width(210.dp)
            .fillMaxHeight()
            .background(Color(0xFF0A1315))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Brush.linearGradient(listOf(ArcaneAmethyst, AstralCyan))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.MusicNote, null, tint = VoidObsidian, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text("Nihil Music", style = MaterialTheme.typography.titleMedium, color = StarlightWhite)
                Text("$trackCount ${pluralTracks(trackCount)}", style = MaterialTheme.typography.labelSmall, color = MistLavender)
            }
        }
        Spacer(Modifier.height(16.dp))
        val navItems = listOf(
            DesktopPage.LIBRARY to Icons.Rounded.LibraryMusic,
            DesktopPage.FAVORITES to Icons.Rounded.Favorite,
            DesktopPage.DOWNLOADS to Icons.Rounded.Download,
            DesktopPage.PLAYLISTS to Icons.AutoMirrored.Rounded.QueueMusic,
            DesktopPage.STATS to Icons.Rounded.AutoGraph,
            DesktopPage.SETTINGS to Icons.Rounded.Settings,
        )
        navItems.forEach { (p, icon) ->
            val selected = page == p
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) ArcaneAmethyst.copy(alpha = 0.28f) else Color.Transparent)
                    .clickable { onSelectPage(p) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, null, tint = if (selected) CelestialGold else DuskSlate, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(p.label, style = MaterialTheme.typography.titleMedium, color = if (selected) StarlightWhite else MistLavender)
            }
        }
        Spacer(Modifier.weight(1f))
        Text("Desktop v1.0.0", style = MaterialTheme.typography.labelSmall, color = DuskSlate, modifier = Modifier.padding(horizontal = 8.dp))
    }
}

@Composable
private fun LibraryContent(
    title: String,
    state: DesktopUiState,
    tracks: List<TrackEntity>,
    playCounts: Map<Long, Int>,
    onSearch: (String) -> Unit,
    onSort: (SortMode) -> Unit,
    onRescan: () -> Unit,
    onShuffleSmart: () -> Unit,
    onPlay: (TrackEntity) -> Unit,
    onToggleFav: (TrackEntity) -> Unit,
    onAddToPlaylist: (TrackEntity) -> Unit,
    onRemoveFromList: (TrackEntity) -> Unit,
    onDeleteFromDisk: (TrackEntity) -> Unit,
    onAddFolder: () -> Unit,
) {
    var showSort by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.displayLarge, color = StarlightWhite)
                Text("${tracks.size} ${pluralTracks(tracks.size)}", style = MaterialTheme.typography.bodySmall, color = MistLavender)
            }
            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = onSearch,
                placeholder = { Text("Поиск...", color = DuskSlate) },
                leadingIcon = { Icon(Icons.Rounded.Search, null, tint = ArcaneAmethystGlow) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.width(260.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = ArcaneSurface.copy(alpha = 0.85f),
                    unfocusedContainerColor = ArcaneSurface.copy(alpha = 0.65f),
                    focusedBorderColor = ArcaneAmethystGlow,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.12f),
                    focusedTextColor = StarlightWhite,
                    unfocusedTextColor = StarlightWhite,
                ),
            )
            Spacer(Modifier.width(8.dp))
            Box {
                IconButton(onClick = { showSort = true }) { Icon(Icons.AutoMirrored.Rounded.Sort, "Сортировка", tint = MistLavender) }
                DropdownMenu(expanded = showSort, onDismissRequest = { showSort = false }, containerColor = MidnightIndigo) {
                    SortMode.entries.forEach { m ->
                        DropdownMenuItem(
                            text = { Text(m.label, color = if (state.sortMode == m) CelestialGold else StarlightWhite) },
                            onClick = { showSort = false; onSort(m) },
                        )
                    }
                }
            }
            IconButton(onClick = onShuffleSmart) { Icon(Icons.Rounded.Shuffle, "Умный микс", tint = CelestialGold) }
            IconButton(onClick = onRescan) {
                if (state.isScanning) CircularProgressIndicator(Modifier.size(18.dp), color = AstralCyan, strokeWidth = 2.dp)
                else Icon(Icons.Rounded.Refresh, "Обновить", tint = StarlightWhite)
            }
        }
        Spacer(Modifier.height(14.dp))
        if (tracks.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.MusicNote, null, tint = ArcaneAmethystGlow.copy(alpha = 0.6f), modifier = Modifier.size(56.dp))
                    Spacer(Modifier.height(12.dp))
                    Text("Музыки пока нет", style = MaterialTheme.typography.headlineMedium, color = StarlightWhite)
                    Spacer(Modifier.height(6.dp))
                    Text("Добавьте папку с музыкой (например, скопированную с телефона)", color = MistLavender)
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = onAddFolder, colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst)) {
                        Icon(Icons.Rounded.CreateNewFolder, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Добавить папку")
                    }
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
                items(tracks, key = { it.id }) { t ->
                    val isCur = state.currentTrack?.id == t.id
                    TrackRowDesktop(
                        track = t,
                        playCount = playCounts[t.id] ?: 0,
                        isCurrent = isCur,
                        isPlaying = isCur && state.isPlaying,
                        onPlay = { onPlay(t) },
                        onToggleFav = { onToggleFav(t) },
                        onAddToPlaylist = { onAddToPlaylist(t) },
                        onRemoveFromList = { onRemoveFromList(t) },
                        onDeleteFromDisk = { onDeleteFromDisk(t) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackRowDesktop(
    track: TrackEntity,
    playCount: Int,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onToggleFav: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onRemoveFromList: () -> Unit,
    onDeleteFromDisk: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    ArcaneGlassCard(
        accentBorder = isCurrent,
        backgroundColor = if (isCurrent) ArcaneAmethyst.copy(alpha = 0.22f) else ArcaneSurface.copy(alpha = 0.65f),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onPlay),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            DesktopCoverArt(track.coverUri, Modifier.size(44.dp), RoundedCornerShape(10.dp), 20.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(track.title, style = MaterialTheme.typography.titleMedium, color = if (isCurrent) CelestialGold else StarlightWhite, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (isCurrent) { Spacer(Modifier.width(8.dp)); MiniEqualizerBars(isPlaying) }
                }
                Text(
                    buildString {
                        append(track.artist.ifBlank { "Неизвестный исполнитель" })
                        if (track.album.isNotBlank()) append(" • ${track.album}")
                        if (playCount > 0) append(" • ${playCount}×")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MistLavender,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(formatDurationMs(track.durationMs), style = MaterialTheme.typography.bodySmall, color = DuskSlate, modifier = Modifier.padding(horizontal = 12.dp))
            IconButton(onClick = onToggleFav, modifier = Modifier.size(34.dp)) {
                Icon(if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, null, tint = if (track.isFavorite) CelestialGold else DuskSlate, modifier = Modifier.size(18.dp))
            }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.MoreVert, null, tint = MistLavender, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = MidnightIndigo) {
                    DropdownMenuItem(text = { Text("В плейлист") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null) }, onClick = { menu = false; onAddToPlaylist() })
                    DropdownMenuItem(text = { Text("Убрать из списка", color = MistLavender) }, leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = MistLavender) }, onClick = { menu = false; onRemoveFromList() })
                    DropdownMenuItem(text = { Text("Удалить с ПК (в корзину)", color = CrimsonAlert) }, leadingIcon = { Icon(Icons.Rounded.DeleteForever, null, tint = CrimsonAlert) }, onClick = { menu = false; onDeleteFromDisk() })
                }
            }
        }
    }
}

@Composable
private fun PlaylistsContent(
    state: DesktopUiState,
    controller: DesktopController,
    onCreatePlaylist: () -> Unit,
    onDeleteFromDisk: (TrackEntity) -> Unit,
) {
    val selected = state.library.playlists.firstOrNull { it.id == state.selectedPlaylistId }
    var confirmDeletePl by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            if (selected != null) {
                IconButton(onClick = { controller.openPlaylist(null) }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, tint = StarlightWhite) }
            }
            Text(selected?.name ?: "Плейлисты", style = MaterialTheme.typography.displayLarge, color = StarlightWhite, modifier = Modifier.weight(1f))
            if (selected != null) {
                IconButton(onClick = { confirmDeletePl = true }) { Icon(Icons.Rounded.Delete, "Удалить плейлист", tint = CrimsonAlert) }
            } else {
                Button(onClick = onCreatePlaylist, colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst)) {
                    Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(6.dp)); Text("Новый плейлист")
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        if (selected == null) {
            if (state.library.playlists.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Плейлистов пока нет — создайте первый!", color = MistLavender)
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.library.playlists, key = { it.id }) { pl ->
                        val count = state.library.playlistTracks.count { it.playlistId == pl.id }
                        ArcaneGlassCard(modifier = Modifier.fillMaxWidth().clickable { controller.openPlaylist(pl.id) }) {
                            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(Brush.linearGradient(listOf(ArcaneAmethyst, AstralCyan))), contentAlignment = Alignment.Center) {
                                    Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = VoidObsidian)
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(pl.name, style = MaterialTheme.typography.titleMedium, color = StarlightWhite)
                                    Text("$count ${pluralTracks(count)}", style = MaterialTheme.typography.bodySmall, color = MistLavender)
                                }
                                Icon(Icons.Rounded.ChevronRight, null, tint = DuskSlate)
                            }
                        }
                    }
                }
            }
        } else {
            val tracks = remember(state.library, state.selectedPlaylistId, state.searchQuery, state.sortMode) {
                controller.visibleTracks()
            }
            val counts = remember(state.library.sessions) { controller.playCounts() }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(tracks, key = { it.id }) { t ->
                    val isCur = state.currentTrack?.id == t.id
                    TrackRowDesktop(
                        track = t,
                        playCount = counts[t.id] ?: 0,
                        isCurrent = isCur,
                        isPlaying = isCur && state.isPlaying,
                        onPlay = { controller.playTrack(t, tracks) },
                        onToggleFav = { controller.toggleFavorite(t) },
                        onAddToPlaylist = {},
                        onRemoveFromList = { controller.removeTrackFromPlaylist(selected.id, t.id) },
                        onDeleteFromDisk = { onDeleteFromDisk(t) },
                    )
                }
            }
        }
    }

    if (confirmDeletePl && selected != null) {
        AlertDialog(
            onDismissRequest = { confirmDeletePl = false },
            containerColor = MidnightIndigo,
            title = { Text("Удалить плейлист?", color = StarlightWhite) },
            text = { Text("Плейлист «${selected.name}» будет удалён. Треки останутся в медиатеке.", color = MistLavender) },
            confirmButton = {
                Button(onClick = { controller.deletePlaylist(selected.id); confirmDeletePl = false }, colors = ButtonDefaults.buttonColors(containerColor = CrimsonAlert)) {
                    Text("Удалить", color = StarlightWhite)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDeletePl = false }) { Text("Отмена", color = MistLavender) } },
        )
    }
}

@Composable
private fun StatsContent(
    state: DesktopUiState,
    onPeriod: (StatsPeriod) -> Unit,
    onStep: (Int) -> Unit,
    onPlayTrack: (TrackEntity) -> Unit,
    onOpenArtist: (String) -> Unit,
) {
    val snap = remember(state.library, state.statsPeriod, state.statsOffset) {
        DesktopStats.compute(state.library, state.statsPeriod, state.statsOffset)
    }
    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Хроники", style = MaterialTheme.typography.displayLarge, color = StarlightWhite)
                    Text("Ежедневная, недельная и месячная статистика", style = MaterialTheme.typography.bodySmall, color = MistLavender)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatsPeriod.entries.forEach { p ->
                        FilterChip(
                            selected = state.statsPeriod == p,
                            onClick = { onPeriod(p) },
                            label = { Text(p.label) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = ArcaneAmethyst, selectedLabelColor = StarlightWhite),
                        )
                    }
                }
            }
        }
        item {
            ArcaneGlassCard(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onStep(-1) }, enabled = state.statsPeriod != StatsPeriod.ALL) {
                        Icon(Icons.Rounded.ChevronLeft, null, tint = if (state.statsPeriod != StatsPeriod.ALL) StarlightWhite else DuskSlate)
                    }
                    Text(snap.periodTitle, style = MaterialTheme.typography.titleMedium, color = CelestialGold, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                    IconButton(onClick = { onStep(+1) }, enabled = state.statsPeriod != StatsPeriod.ALL && state.statsOffset < 0) {
                        Icon(Icons.Rounded.ChevronRight, null, tint = if (state.statsPeriod != StatsPeriod.ALL && state.statsOffset < 0) StarlightWhite else DuskSlate)
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricBox(Icons.Rounded.Schedule, "Время", formatListeningDuration(snap.totalListenedMs), snap.deltaPercent?.let { "${if (it >= 0) "+" else ""}$it%" }, AstralCyan, Modifier.weight(1f))
                MetricBox(Icons.Rounded.MusicNote, "Прослушиваний", snap.totalPlays.toString(), "${snap.uniqueTracks} уник.", ArcaneAmethystGlow, Modifier.weight(1f))
                MetricBox(Icons.Rounded.LocalFireDepartment, "Стрик", "${snap.streakDays} дн.", "подряд", CelestialGold, Modifier.weight(1f))
                MetricBox(Icons.Rounded.AutoGraph, "Дослушано", "${snap.completionRatePercent}%", "скипов: ${snap.skippedEarlyCount}", EmeraldRune, Modifier.weight(1f))
            }
        }
        item {
            ArcaneGlassCard(accentBorder = true, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Активность", style = MaterialTheme.typography.titleMedium, color = StarlightWhite)
                    Spacer(Modifier.height(10.dp))
                    val buckets = snap.chartBuckets
                    val maxVal = buckets.maxOfOrNull { it.listenedMinutes }?.coerceAtLeast(1f) ?: 1f
                    Canvas(Modifier.fillMaxWidth().height(130.dp)) {
                        if (buckets.isEmpty()) return@Canvas
                        val gap = (size.width / buckets.size) * 0.28f
                        val barW = (size.width - gap * (buckets.size - 1)) / buckets.size
                        val peak = buckets.indices.maxByOrNull { buckets[it].listenedMinutes } ?: -1
                        buckets.forEachIndexed { idx, b ->
                            val h = (size.height * (b.listenedMinutes / maxVal)).coerceAtLeast(if (b.listenedMinutes > 0f) 6f else 2f)
                            val brush = when {
                                b.listenedMinutes <= 0f -> Brush.verticalGradient(listOf(Color.White.copy(0.08f), Color.White.copy(0.04f)))
                                idx == peak -> Brush.verticalGradient(listOf(CelestialGold, ArcaneAmethystGlow))
                                else -> Brush.verticalGradient(listOf(AstralCyan, ArcaneAmethyst))
                            }
                            drawRoundRect(brush, Offset(idx * (barW + gap), size.height - h), Size(barW, h), CornerRadius(6f, 6f))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth()) {
                        buckets.forEach { b -> Text(b.label, style = MaterialTheme.typography.labelSmall, color = MistLavender, textAlign = TextAlign.Center, modifier = Modifier.weight(1f)) }
                    }
                }
            }
        }
        if (snap.topTracks.isNotEmpty()) {
            item { Text("Топ треки", style = MaterialTheme.typography.titleLarge, color = StarlightWhite) }
            val maxMs = snap.topTracks.maxOf { it.totalListenedMs }.coerceAtLeast(1L)
            items(snap.topTracks, key = { "tr_${it.track.id}" }) { item ->
                val isRemote = item.track.uri.startsWith("remote://")
                ArcaneGlassCard(Modifier.fillMaxWidth().clickable(enabled = !isRemote) { onPlayTrack(item.track) }) {
                    Column(Modifier.padding(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            DesktopCoverArt(item.track.coverUri, Modifier.size(38.dp), RoundedCornerShape(8.dp), 16.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.track.title, color = StarlightWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.track.artist.ifBlank { "Неизвестный" } + if (isRemote) " • с телефона" else "", style = MaterialTheme.typography.bodySmall, color = MistLavender, maxLines = 1)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(formatListeningDuration(item.totalListenedMs), style = MaterialTheme.typography.labelLarge, color = AstralCyan)
                                Text("${item.playCount}×", style = MaterialTheme.typography.labelSmall, color = DuskSlate)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(0.06f))) {
                            Box(Modifier.fillMaxWidth((item.totalListenedMs.toFloat() / maxMs).coerceIn(0.04f, 1f)).height(3.dp).background(Brush.horizontalGradient(listOf(ArcaneAmethyst, AstralCyan))))
                        }
                    }
                }
            }
        }
        if (snap.topArtists.isNotEmpty()) {
            item { Text("Топ исполнители", style = MaterialTheme.typography.titleLarge, color = StarlightWhite) }
            val maxAMs = snap.topArtists.maxOf { it.totalListenedMs }.coerceAtLeast(1L)
            items(snap.topArtists, key = { "ar_${it.artist}" }) { item ->
                ArcaneGlassCard(Modifier.fillMaxWidth().clickable { onOpenArtist(item.artist) }) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(item.artist, style = MaterialTheme.typography.titleMedium, color = StarlightWhite)
                                Text("${item.uniqueTracks} ${pluralTracks(item.uniqueTracks)} • ${item.playCount} прослуш.", style = MaterialTheme.typography.bodySmall, color = DuskSlate)
                            }
                            Text(formatListeningDuration(item.totalListenedMs), style = MaterialTheme.typography.labelLarge, color = CelestialGold)
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.Rounded.ChevronRight, null, tint = DuskSlate, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.height(6.dp))
                        Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(0.06f))) {
                            Box(Modifier.fillMaxWidth((item.totalListenedMs.toFloat() / maxAMs).coerceIn(0.04f, 1f)).height(3.dp).background(Brush.horizontalGradient(listOf(CelestialGold, ArcaneAmethystGlow))))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricBox(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String,
    sub: String?,
    accent: Color,
    modifier: Modifier,
) {
    ArcaneGlassCard(modifier = modifier) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(label, style = MaterialTheme.typography.bodySmall, color = MistLavender)
            }
            Spacer(Modifier.height(6.dp))
            Text(value, style = MaterialTheme.typography.headlineMedium, color = StarlightWhite, maxLines = 1)
            if (sub != null) Text(sub, style = MaterialTheme.typography.labelSmall, color = accent)
        }
    }
}

@Composable
private fun SettingsContent(
    state: DesktopUiState,
    onAddFolder: () -> Unit,
    onRemoveFolder: (String) -> Unit,
    onRescan: () -> Unit,
    onRemoveDuplicates: () -> Unit,
    onOpenMergeArtists: () -> Unit,
    onToggleTray: (Boolean) -> Unit,
    onToggleStars: (Boolean) -> Unit,
    onImportBackup: () -> Unit,
    onExportBackup: () -> Unit,
    onExportCsv: () -> Unit,
    onUpdateYtDlp: () -> Unit,
    isVkConnected: Boolean,
    onSaveVkCookies: (String) -> Unit,
    onImportVkCookiesFile: () -> Unit,
    onClearVkCookies: () -> Unit,
    onImportVkFromBrowser: (String) -> Unit,
) {
    var vkInput by remember { mutableStateOf("") }
    var showBrowserMenu by remember { mutableStateOf(false) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        item { Text("Настройки", style = MaterialTheme.typography.displayLarge, color = StarlightWhite) }

        item {
            ArcaneGlassCard(accentBorder = true, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Папки с музыкой", style = MaterialTheme.typography.titleLarge, color = StarlightWhite, modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = onRescan) { Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("Обновить") }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = onAddFolder, colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst)) {
                            Icon(Icons.Rounded.FolderOpen, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Добавить")
                        }
                    }
                    if (state.settings.musicFolders.isEmpty()) {
                        Text("Нет выбранных папок. Добавьте папку с музыкой с ПК или скопированную с телефона.", color = MistLavender, style = MaterialTheme.typography.bodySmall)
                    } else {
                        state.settings.musicFolders.forEach { folder ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(ArcaneSurface).padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(folder, color = StarlightWhite, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                IconButton(onClick = { onRemoveFolder(folder) }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Rounded.Close, null, tint = DuskSlate, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onRemoveDuplicates) { Text("Удалить копии", color = StarlightWhite) }
                        OutlinedButton(onClick = onOpenMergeArtists) { Text("Объединить авторов", color = StarlightWhite) }
                    }
                }
            }
        }

        item {
            ArcaneGlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("VK Музыка (треки и плейлисты)", style = MaterialTheme.typography.titleLarge, color = StarlightWhite, modifier = Modifier.weight(1f))
                        Text(
                            text = if (isVkConnected) "Подключено ✓" else "Не подключено",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isVkConnected) EmeraldRune else CelestialGold,
                        )
                    }
                    Text(
                        "Быстрый способ: нажмите «Авто-вход из браузера». Если браузер заблокирует cookies — откройте vk.ru → F12 → Сеть → Fetch/XHR → F5 → кликните любой запрос к vk.ru → прокрутите вниз до «Заголовки запросов» → скопируйте значение Cookie.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MistLavender,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            Button(
                                onClick = { showBrowserMenu = true },
                                colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                            ) { Text("Авто-вход из браузера") }
                            DropdownMenu(
                                expanded = showBrowserMenu,
                                onDismissRequest = { showBrowserMenu = false },
                                containerColor = MidnightIndigo,
                            ) {
                                listOf(
                                    "chrome" to "Google Chrome",
                                    "edge" to "Microsoft Edge",
                                    "firefox" to "Mozilla Firefox",
                                    "opera" to "Opera",
                                    "vivaldi" to "Vivaldi",
                                    "brave" to "Brave",
                                ).forEach { (id, label) ->
                                    DropdownMenuItem(
                                        text = { Text(label, color = StarlightWhite) },
                                        onClick = {
                                            showBrowserMenu = false
                                            onImportVkFromBrowser(id)
                                        },
                                    )
                                }
                            }
                        }
                        OutlinedButton(onClick = onImportVkCookiesFile) { Text("Импорт cookies.txt", color = StarlightWhite) }
                        if (isVkConnected) {
                            TextButton(onClick = onClearVkCookies) { Text("Отключить", color = CrimsonAlert) }
                        }
                    }
                    OutlinedTextField(
                        value = vkInput,
                        onValueChange = { vkInput = it },
                        placeholder = { Text("Или вставьте строку Cookie вручную (remixsid=...)", color = DuskSlate) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = ArcaneSurface.copy(alpha = 0.85f),
                            unfocusedContainerColor = ArcaneSurface.copy(alpha = 0.65f),
                            focusedBorderColor = ArcaneAmethystGlow,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.14f),
                            focusedTextColor = StarlightWhite,
                            unfocusedTextColor = StarlightWhite,
                        ),
                    )
                    if (vkInput.isNotBlank()) {
                        Button(
                            onClick = {
                                onSaveVkCookies(vkInput)
                                vkInput = ""
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                        ) { Text("Сохранить Cookie") }
                    }
                }
            }
        }

        item {
            ArcaneGlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Синхронизация с телефоном (единая статистика)", style = MaterialTheme.typography.titleLarge, color = StarlightWhite)
                    Text(
                        "Экспортируйте JSON-бэкап в Android-версии Nihil Music (Настройки → Резервная копия) и импортируйте сюда. Статистика сольётся автоматически без дублей!",
                        style = MaterialTheme.typography.bodySmall,
                        color = MistLavender,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onImportBackup, colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst)) {
                            Text("Импорт / слить с телефона")
                        }
                        OutlinedButton(onClick = onExportBackup) { Text("Экспорт JSON", color = StarlightWhite) }
                        OutlinedButton(onClick = onExportCsv) { Text("Экспорт CSV", color = StarlightWhite) }
                    }
                }
            }
        }

        item {
            ArcaneGlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Поведение и внешний вид", style = MaterialTheme.typography.titleLarge, color = StarlightWhite)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Сворачивать в трей при закрытии", color = StarlightWhite)
                            Text("Музыка продолжает играть, иконка остаётся рядом с часами", style = MaterialTheme.typography.bodySmall, color = MistLavender)
                        }
                        Switch(checked = state.settings.minimizeToTrayOnClose, onCheckedChange = onToggleTray, colors = SwitchDefaults.colors(checkedTrackColor = ArcaneAmethyst))
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Звёздные частицы на фоне", color = StarlightWhite, modifier = Modifier.weight(1f))
                        Switch(checked = state.settings.showStarsBackground, onCheckedChange = onToggleStars, colors = SwitchDefaults.colors(checkedTrackColor = ArcaneAmethyst))
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Движок загрузок yt-dlp", color = StarlightWhite)
                            Text("Версия: ${state.ytDlpVersion}", style = MaterialTheme.typography.bodySmall, color = MistLavender)
                        }
                        OutlinedButton(onClick = onUpdateYtDlp) { Text("Обновить yt-dlp", color = StarlightWhite) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadsContent(
    state: DesktopUiState,
    isVkConnected: Boolean,
    downloadsDir: String,
    onEnqueue: (String, DownloadFormat) -> Unit,
    onRetry: (Long) -> Unit,
    onRetryAll: () -> Unit,
    onCancel: (Long) -> Unit,
    onCancelAll: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenFolder: () -> Unit,
) {
    var urlInput by remember { mutableStateOf("") }
    var selectedFormat by remember { mutableStateOf(DownloadFormat.M4A) }
    val failed = state.downloads.filter { it.status == DownloadStatus.FAILED }
    val active = state.downloads.filter { it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.RUNNING }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 16.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Загрузки", style = MaterialTheme.typography.displayLarge, color = StarlightWhite)
                    Text("Скачивание аудио по ссылкам через локальный yt-dlp + ffmpeg", style = MaterialTheme.typography.bodySmall, color = MistLavender)
                }
                OutlinedButton(onClick = onOpenFolder) {
                    Icon(Icons.Rounded.FolderOpen, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Папка загрузок", color = StarlightWhite)
                }
            }
        }

        item {
            ArcaneGlassCard(accentBorder = true, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        placeholder = { Text("Вставьте ссылку (YouTube, YouTube Music, SoundCloud, TikTok, VK...)", color = DuskSlate) },
                        trailingIcon = {
                            IconButton(onClick = {
                                runCatching {
                                    val cb = java.awt.Toolkit.getDefaultToolkit().systemClipboard
                                    val text = cb.getData(java.awt.datatransfer.DataFlavor.stringFlavor) as? String
                                    if (!text.isNullOrBlank()) urlInput = text.trim()
                                }
                            }) {
                                Icon(Icons.Rounded.ContentPaste, "Вставить", tint = CelestialGold)
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = ArcaneSurface.copy(alpha = 0.85f),
                            unfocusedContainerColor = ArcaneSurface.copy(alpha = 0.65f),
                            focusedBorderColor = ArcaneAmethystGlow,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.14f),
                            focusedTextColor = StarlightWhite,
                            unfocusedTextColor = StarlightWhite,
                        ),
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DownloadFormat.entries.forEach { fmt ->
                            FilterChip(
                                selected = selectedFormat == fmt,
                                onClick = { selectedFormat = fmt },
                                label = { Text(fmt.label) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = ArcaneAmethyst, selectedLabelColor = StarlightWhite),
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Button(
                            onClick = {
                                if (urlInput.isNotBlank()) {
                                    onEnqueue(urlInput, selectedFormat)
                                    urlInput = ""
                                }
                            },
                            enabled = urlInput.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                        ) {
                            Icon(Icons.Rounded.Download, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Скачать аудио")
                        }
                    }
                    Text("Сохраняется в: $downloadsDir", style = MaterialTheme.typography.labelSmall, color = DuskSlate, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!isVkConnected) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Для скачивания плейлистов и треков VK нужно добавить cookies в ", style = MaterialTheme.typography.labelSmall, color = MistLavender)
                            Text("Настройках", style = MaterialTheme.typography.labelSmall, color = CelestialGold, modifier = Modifier.clickable(onClick = onOpenSettings))
                        }
                    }
                }
            }
        }

        // Errors section (top)
        if (failed.isNotEmpty()) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Ошибки (${failed.size})", style = MaterialTheme.typography.titleLarge, color = CrimsonAlert, modifier = Modifier.weight(1f))
                    TextButton(onClick = onRetryAll) { Text("Повторить все", color = CelestialGold) }
                }
            }
            items(failed, key = { "err_${it.id}" }) { job ->
                var showRaw by remember(job.id) { mutableStateOf(false) }
                ArcaneGlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.ErrorOutline, null, tint = CrimsonAlert, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(job.url, color = StarlightWhite, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${job.sourceLabel} • ${job.format.label}", style = MaterialTheme.typography.bodySmall, color = MistLavender)
                            }
                            TextButton(onClick = { onRetry(job.id) }) { Text("Повторить", color = CelestialGold) }
                            IconButton(onClick = { onCancel(job.id) }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Rounded.Close, "Убрать", tint = DuskSlate, modifier = Modifier.size(16.dp))
                            }
                        }
                        if (!job.friendlyError.isNullOrBlank()) {
                            Text(job.friendlyError, color = CrimsonAlert, style = MaterialTheme.typography.bodySmall)
                        }
                        if (!job.rawError.isNullOrBlank()) {
                            Text(
                                text = if (showRaw) "Скрыть подробности" else "Подробнее",
                                color = AstralCyan,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.clickable { showRaw = !showRaw },
                            )
                            if (showRaw) {
                                Text(job.rawError, color = DuskSlate, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }

        // Active queue section
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Очередь (${active.size})", style = MaterialTheme.typography.titleLarge, color = StarlightWhite, modifier = Modifier.weight(1f))
                if (active.isNotEmpty()) {
                    TextButton(onClick = onCancelAll) { Text("Отменить все", color = CrimsonAlert) }
                }
            }
        }
        if (active.isEmpty()) {
            item {
                ArcaneGlassCard(Modifier.fillMaxWidth()) {
                    Text("Активных загрузок нет. Вставьте ссылку выше, чтобы скачать трек прямо в медиатеку.", color = MistLavender, modifier = Modifier.padding(16.dp))
                }
            }
        } else {
            items(active, key = { "act_${it.id}" }) { job ->
                ArcaneGlassCard(accentBorder = true, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(job.title?.takeIf { it.isNotBlank() }?.let { if (!job.artist.isNullOrBlank()) "${job.artist} — $it" else it } ?: job.url, color = StarlightWhite, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${job.sourceLabel} • ${job.format.label} • ${job.statusMessage}", style = MaterialTheme.typography.bodySmall, color = AstralCyan)
                            }
                            IconButton(onClick = { onCancel(job.id) }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Rounded.Close, "Отменить", tint = MistLavender, modifier = Modifier.size(18.dp))
                            }
                        }
                        LinearProgressIndicator(
                            progress = { job.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                            color = AstralCyan,
                            trackColor = Color.White.copy(alpha = 0.08f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BottomPlayerBar(
    state: DesktopUiState,
    progressFlow: StateFlow<DesktopPlaybackProgress>,
    onTogglePlay: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onToggleFav: () -> Unit,
    onOpenEq: () -> Unit,
    onOpenQueue: () -> Unit,
    onExpand: () -> Unit,
) {
    val cur = state.currentTrack

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF0A1315))
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        DesktopProgressBarLeaf(progressFlow = progressFlow, onSeek = onSeek)
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // Left: Track info
            Row(Modifier.weight(1f).clickable(enabled = cur != null, onClick = onExpand), verticalAlignment = Alignment.CenterVertically) {
                DesktopCoverArt(cur?.coverUri, Modifier.size(46.dp), RoundedCornerShape(10.dp), 20.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(cur?.title ?: "Ничего не играет", style = MaterialTheme.typography.titleMedium, color = StarlightWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    DesktopBottomSubtitleLeaf(track = cur, progressFlow = progressFlow)
                }
                if (cur != null) {
                    IconButton(onClick = onToggleFav) {
                        Icon(if (cur.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, null, tint = if (cur.isFavorite) CelestialGold else DuskSlate)
                    }
                }
            }

            // Center: Transport
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = onToggleShuffle) { Icon(Icons.Rounded.Shuffle, null, tint = if (state.settings.shuffleEnabled) CelestialGold else DuskSlate) }
                IconButton(onClick = onPrev) { Icon(Icons.Rounded.SkipPrevious, null, tint = StarlightWhite, modifier = Modifier.size(26.dp)) }
                Box(
                    modifier = Modifier.size(46.dp).clip(CircleShape).background(Brush.linearGradient(listOf(ArcaneAmethyst, AstralCyan))).clickable(onClick = onTogglePlay),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, tint = VoidObsidian, modifier = Modifier.size(28.dp))
                }
                IconButton(onClick = onNext) { Icon(Icons.Rounded.SkipNext, null, tint = StarlightWhite, modifier = Modifier.size(26.dp)) }
                IconButton(onClick = onCycleRepeat) {
                    val (icon, tint) = when (state.settings.repeatMode) {
                        RepeatMode.ONE -> Icons.Rounded.RepeatOne to CelestialGold
                        RepeatMode.ALL -> Icons.Rounded.Repeat to AstralCyan
                        RepeatMode.OFF -> Icons.Rounded.Repeat to DuskSlate
                    }
                    Icon(icon, null, tint = tint)
                }
            }

            // Right: EQ, Queue, Volume, Expand
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                IconButton(onClick = onOpenEq) { Icon(Icons.Rounded.GraphicEq, "Эквалайзер", tint = if (state.settings.eq.enabled) AstralCyan else MistLavender) }
                IconButton(onClick = onOpenQueue) { Icon(Icons.AutoMirrored.Rounded.QueueMusic, "Очередь", tint = MistLavender) }
                Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, tint = MistLavender, modifier = Modifier.size(18.dp))
                Slider(
                    value = state.settings.volume,
                    onValueChange = onVolumeChange,
                    modifier = Modifier.width(100.dp),
                    colors = SliderDefaults.colors(thumbColor = CelestialGold, activeTrackColor = AstralCyan),
                )
                IconButton(onClick = onExpand, enabled = cur != null) { Icon(Icons.Rounded.OpenInFull, "Визуализатор", tint = MistLavender, modifier = Modifier.size(18.dp)) }
            }
        }
    }
}

@Composable
private fun DesktopProgressBarLeaf(
    progressFlow: StateFlow<DesktopPlaybackProgress>,
    onSeek: (Long) -> Unit,
) {
    val prog by progressFlow.collectAsState()
    val frac = if (prog.durationMs > 0L) (prog.positionMs.toFloat() / prog.durationMs).coerceIn(0f, 1f) else 0f
    ArcaneSeekBar(
        fraction = frac,
        onSeek = { f -> onSeek((f * prog.durationMs).toLong()) },
    )
}

@Composable
private fun DesktopBottomSubtitleLeaf(
    track: TrackEntity?,
    progressFlow: StateFlow<DesktopPlaybackProgress>,
) {
    val prog by progressFlow.collectAsState()
    Text(
        track?.let { "${it.artist.ifBlank { "Неизвестный" }} • ${formatDurationMs(prog.positionMs)} / ${formatDurationMs(prog.durationMs)}" } ?: "Выберите трек",
        style = MaterialTheme.typography.bodySmall,
        color = MistLavender,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun FullPlayerOverlay(
    track: TrackEntity,
    state: DesktopUiState,
    progressFlow: StateFlow<DesktopPlaybackProgress>,
    onSampleBars: (FloatArray) -> Unit,
    onClose: () -> Unit,
    onTogglePlay: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleFav: () -> Unit,
    onOpenEq: () -> Unit,
) {
    ArcaneBackground(showStars = state.settings.showStarsBackground, modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("СЕЙЧАС ЗВУЧИТ", style = MaterialTheme.typography.labelSmall, color = CelestialGold)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onOpenEq) { Icon(Icons.Rounded.GraphicEq, null, tint = if (state.settings.eq.enabled) AstralCyan else MistLavender) }
                IconButton(onClick = onToggleFav) { Icon(if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, null, tint = if (track.isFavorite) CelestialGold else MistLavender) }
                IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Закрыть", tint = StarlightWhite) }
            }
            Spacer(Modifier.weight(0.6f))
            DesktopCoverVisualizer(
                coverPath = track.coverUri,
                isPlaying = state.isPlaying,
                onSampleBars = onSampleBars,
                primaryGlow = ArcaneAmethystGlow,
                secondaryGlow = AstralCyan,
                modifier = Modifier.size(340.dp),
            )
            Spacer(Modifier.height(24.dp))
            Text(track.title, style = MaterialTheme.typography.displayLarge, color = StarlightWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist.ifBlank { "Неизвестный исполнитель" }, style = MaterialTheme.typography.titleMedium, color = MistLavender)
            Spacer(Modifier.height(24.dp))
            DesktopFullSeekLeaf(progressFlow = progressFlow, onSeek = onSeek)
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                IconButton(onClick = onToggleShuffle) { Icon(Icons.Rounded.Shuffle, null, tint = if (state.settings.shuffleEnabled) CelestialGold else DuskSlate) }
                IconButton(onClick = onPrev) { Icon(Icons.Rounded.SkipPrevious, null, tint = StarlightWhite, modifier = Modifier.size(34.dp)) }
                Box(
                    modifier = Modifier.size(68.dp).clip(CircleShape).background(Brush.linearGradient(listOf(ArcaneAmethyst, AstralCyan))).clickable(onClick = onTogglePlay),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, tint = VoidObsidian, modifier = Modifier.size(38.dp))
                }
                IconButton(onClick = onNext) { Icon(Icons.Rounded.SkipNext, null, tint = StarlightWhite, modifier = Modifier.size(34.dp)) }
                IconButton(onClick = onCycleRepeat) {
                    val (icon, tint) = when (state.settings.repeatMode) {
                        RepeatMode.ONE -> Icons.Rounded.RepeatOne to CelestialGold
                        RepeatMode.ALL -> Icons.Rounded.Repeat to AstralCyan
                        RepeatMode.OFF -> Icons.Rounded.Repeat to DuskSlate
                    }
                    Icon(icon, null, tint = tint)
                }
            }
            Spacer(Modifier.weight(0.6f))
        }
    }
}

@Composable
private fun DesktopFullSeekLeaf(
    progressFlow: StateFlow<DesktopPlaybackProgress>,
    onSeek: (Long) -> Unit,
) {
    val prog by progressFlow.collectAsState()
    val frac = if (prog.durationMs > 0L) (prog.positionMs.toFloat() / prog.durationMs).coerceIn(0f, 1f) else 0f
    Box(Modifier.width(560.dp)) {
        ArcaneSeekBar(frac, onSeek = { f -> onSeek((f * prog.durationMs).toLong()) })
    }
    Row(Modifier.width(560.dp)) {
        Text(formatDurationMs(prog.positionMs), style = MaterialTheme.typography.bodySmall, color = MistLavender)
        Spacer(Modifier.weight(1f))
        Text(formatDurationMs(prog.durationMs), style = MaterialTheme.typography.bodySmall, color = MistLavender)
    }
}

@Composable
private fun EqualizerDialog(eq: EqSettings, onUpdate: (EqSettings) -> Unit, onDismiss: () -> Unit) {
    val labels = listOf("60 Гц", "230 Гц", "910 Гц", "3.6 кГц", "14 кГц")
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Эквалайзер", color = StarlightWhite, modifier = Modifier.weight(1f))
                Switch(checked = eq.enabled, onCheckedChange = { onUpdate(eq.copy(enabled = it)) }, colors = SwitchDefaults.colors(checkedTrackColor = ArcaneAmethyst))
            }
        },
        text = {
            Column(Modifier.width(460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    EqPreset.entries.take(4).forEach { p ->
                        FilterChip(
                            selected = eq.preset == p,
                            onClick = { onUpdate(eq.copy(enabled = true, preset = p, bandLevelsDb = p.bandsDb, bassBoost = p.bassBoost)) },
                            label = { Text(p.label, maxLines = 1) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = ArcaneAmethyst),
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    EqPreset.entries.drop(4).forEach { p ->
                        FilterChip(
                            selected = eq.preset == p,
                            onClick = { onUpdate(eq.copy(enabled = true, preset = p, bandLevelsDb = p.bandsDb, bassBoost = p.bassBoost)) },
                            label = { Text(p.label, maxLines = 1) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = ArcaneAmethyst),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                labels.forEachIndexed { idx, lbl ->
                    val valDb = eq.bandLevelsDb.getOrElse(idx) { 0f }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(lbl, color = MistLavender, modifier = Modifier.width(64.dp), style = MaterialTheme.typography.bodySmall)
                        Slider(
                            value = valDb,
                            onValueChange = { nv ->
                                val next = eq.bandLevelsDb.toMutableList()
                                while (next.size < 5) next.add(0f)
                                next[idx] = nv
                                onUpdate(eq.copy(enabled = true, preset = EqPreset.CUSTOM, bandLevelsDb = next))
                            },
                            valueRange = -10f..10f,
                            modifier = Modifier.weight(1f),
                            colors = SliderDefaults.colors(thumbColor = CelestialGold, activeTrackColor = AstralCyan),
                        )
                        Text("${if (valDb >= 0) "+" else ""}${valDb.toInt()} дБ", color = StarlightWhite, modifier = Modifier.width(52.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Бас", color = CelestialGold, modifier = Modifier.width(64.dp), style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = eq.bassBoost,
                        onValueChange = { onUpdate(eq.copy(enabled = true, bassBoost = it)) },
                        valueRange = 0f..1f,
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(thumbColor = CelestialGold, activeTrackColor = CelestialGold),
                    )
                    Text("${(eq.bassBoost * 100).toInt()}%", color = StarlightWhite, modifier = Modifier.width(52.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Анти-клип (авто-запас)", color = MistLavender, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(checked = eq.autoHeadroom, onCheckedChange = { onUpdate(eq.copy(autoHeadroom = it)) }, colors = SwitchDefaults.colors(checkedTrackColor = ArcaneAmethyst))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Готово", color = AstralCyan) } },
    )
}

@Composable
private fun CreatePlaylistDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = { Text("Новый плейлист", color = StarlightWhite) },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Название") }, singleLine = true)
        },
        confirmButton = {
            Button(onClick = { onCreate(name) }, enabled = name.isNotBlank(), colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst)) { Text("Создать") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена", color = MistLavender) } },
    )
}

@Composable
private fun MergeArtistsDialog(
    artists: List<Pair<String, Int>>,
    onDismiss: () -> Unit,
    onMerge: (Set<String>, String) -> Unit,
) {
    var selected by remember { mutableStateOf(setOf<String>()) }
    var target by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = { Text("Объединить авторов", color = StarlightWhite) },
        text = {
            Column(Modifier.width(420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = target, onValueChange = { target = it }, label = { Text("Итоговое имя") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                LazyColumn(Modifier.height(260.dp)) {
                    items(artists, key = { it.first }) { (name, cnt) ->
                        val checked = name in selected
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                selected = if (checked) selected - name else selected + name
                                if (target.isBlank()) target = name
                            }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = {
                                selected = if (it) selected + name else selected - name
                                if (it && target.isBlank()) target = name
                            }, colors = CheckboxDefaults.colors(checkedColor = ArcaneAmethyst))
                            Text(name, color = StarlightWhite, modifier = Modifier.weight(1f))
                            Text("$cnt", color = DuskSlate)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onMerge(selected, target) }, enabled = selected.size >= 1 && target.isNotBlank(), colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst)) { Text("Объединить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена", color = MistLavender) } },
    )
}

private fun pickFolder(): File? = JFileChooser().apply {
    dialogTitle = "Выберите папку с музыкой"
    fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
}.let { ch -> if (ch.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) ch.selectedFile else null }

private fun pickOpenJson(): File? = JFileChooser().apply {
    dialogTitle = "Выберите JSON-бэкап с телефона"
    fileFilter = FileNameExtensionFilter("JSON бэкап Nihil Music", "json")
}.let { ch -> if (ch.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) ch.selectedFile else null }

private fun pickSaveFile(defaultName: String, desc: String, ext: String): File? = JFileChooser().apply {
    dialogTitle = "Сохранить $desc"
    selectedFile = File(defaultName)
    fileFilter = FileNameExtensionFilter(desc, ext)
}.let { ch -> if (ch.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) ch.selectedFile else null }

private fun pickOpenTextFile(title: String, ext: String): File? = JFileChooser().apply {
    dialogTitle = title
    fileFilter = FileNameExtensionFilter(ext.uppercase(), ext)
}.let { ch -> if (ch.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) ch.selectedFile else null }
