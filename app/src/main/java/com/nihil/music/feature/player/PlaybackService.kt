package com.nihil.music.feature.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.nihil.music.MainActivity
import com.nihil.music.NihilMusicApp
import com.nihil.music.R
import com.nihil.music.core.database.TrackDao
import com.nihil.music.core.database.TrackEntity
import com.nihil.music.core.settings.AppSettings
import com.nihil.music.feature.stats.PlaybackTracker
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * MediaLibraryService (backwards-compatible with MediaBrowserService + legacy MediaSession)
 * so Huawei EMUI / HarmonyOS «Контроллер мультимедиа», Bluetooth headsets, lock screens,
 * and Android Auto detect Nihil Music cleanly even when idle.
 */
@AndroidEntryPoint
class PlaybackService : MediaLibraryService() {

    @Inject
    lateinit var playbackTracker: PlaybackTracker

    @Inject
    lateinit var appSettings: AppSettings

    @Inject
    lateinit var equalizerManager: EqualizerManager

    @Inject
    lateinit var visualizerManager: AudioVisualizerManager

    @Inject
    lateinit var trackDao: TrackDao

    private var mediaLibrarySession: MediaLibrarySession? = null
    private lateinit var player: ExoPlayer
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()

        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId(NihilMusicApp.CHANNEL_PLAYBACK)
            .setNotificationId(PLAYBACK_NOTIF_ID)
            .build()
            .apply {
                setSmallIcon(R.drawable.ic_stat_music)
            }
        setMediaNotificationProvider(notificationProvider)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)
            .setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS)

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this, extractorsFactory))
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
            .apply {
                // Loop playlists/Favorites cleanly after the last track by default
                repeatMode = Player.REPEAT_MODE_ALL
            }

        equalizerManager.attachToSession(player.audioSessionId)
        visualizerManager.attachToSession(player.audioSessionId)

        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                equalizerManager.attachToSession(audioSessionId)
                visualizerManager.attachToSession(audioSessionId)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val trackId = mediaItem?.mediaId?.toLongOrNull() ?: -1L
                val duration = player.duration.takeIf { it > 0L } ?: 0L
                playbackTracker.onTrackChanged(trackId, duration, player.isPlaying)
                refreshFavoriteButton(trackId)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                val trackId = player.currentMediaItem?.mediaId?.toLongOrNull() ?: -1L
                val duration = player.duration.takeIf { it > 0L } ?: 0L
                playbackTracker.onIsPlayingChanged(isPlaying, trackId, duration)
                if (!isPlaying && player.playbackState == Player.STATE_IDLE) {
                    playbackTracker.flush()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        val trackId = player.currentMediaItem?.mediaId?.toLongOrNull() ?: -1L
                        val duration = player.duration.takeIf { it > 0L } ?: 0L
                        playbackTracker.updateDuration(trackId, duration)
                    }
                    Player.STATE_ENDED -> {
                        playbackTracker.onTrackEnded()
                    }
                    else -> Unit
                }
            }
        })

        serviceScope.launch {
            appSettings.preferences
                .map { it.playbackSpeed }
                .distinctUntilChanged()
                .collect { speed ->
                    player.playbackParameters = PlaybackParameters(speed)
                }
        }

        val sessionActivityIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val libraryCallback = object : MediaLibrarySession.Callback {
            override fun onConnect(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
            ): MediaSession.ConnectionResult {
                val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                    .buildUpon()
                    .add(SessionCommand(CMD_TOGGLE_FAVORITE, Bundle.EMPTY))
                    .build()
                val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                    .buildUpon()
                    .add(Player.COMMAND_SET_REPEAT_MODE)
                    .add(Player.COMMAND_SET_SHUFFLE_MODE)
                    .build()
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(sessionCommands)
                    .setAvailablePlayerCommands(playerCommands)
                    .build()
            }

            override fun onCustomCommand(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                customCommand: SessionCommand,
                args: Bundle,
            ): ListenableFuture<SessionResult> {
                if (customCommand.customAction == CMD_TOGGLE_FAVORITE) {
                    val trackId = player.currentMediaItem?.mediaId?.toLongOrNull()
                    if (trackId != null && trackId > 0L) {
                        serviceScope.launch(Dispatchers.IO) {
                            val track = trackDao.getById(trackId)
                            if (track != null) {
                                trackDao.setFavorite(track.id, !track.isFavorite)
                                refreshFavoriteButton(track.id)
                            }
                        }
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                return super.onCustomCommand(session, controller, customCommand, args)
            }

            override fun onGetLibraryRoot(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                params: LibraryParams?,
            ): ListenableFuture<LibraryResult<MediaItem>> {
                val root = MediaItem.Builder()
                    .setMediaId(ROOT_ID)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle("Nihil Music")
                            .setIsBrowsable(true)
                            .setIsPlayable(false)
                            .build(),
                    )
                    .build()
                return Futures.immediateFuture(LibraryResult.ofItem(root, params))
            }

            override fun onGetChildren(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                parentId: String,
                page: Int,
                pageSize: Int,
                params: LibraryParams?,
            ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
                val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
                serviceScope.launch(Dispatchers.IO) {
                    val items = when (parentId) {
                        ROOT_ID -> {
                            val safePage = page.coerceAtLeast(0)
                            val safeSize = pageSize.coerceIn(1, 25)
                            trackDao.getAll()
                                .drop(safePage * safeSize)
                                .take(safeSize)
                                .map { it.toBrowseMediaItem() }
                        }
                        else -> emptyList()
                    }
                    future.set(LibraryResult.ofItemList(ImmutableList.copyOf(items), params))
                }
                return future
            }

            override fun onAddMediaItems(
                mediaSession: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>,
            ): ListenableFuture<MutableList<MediaItem>> {
                val future = SettableFuture.create<MutableList<MediaItem>>()
                serviceScope.launch(Dispatchers.IO) {
                    val resolved = mediaItems.map { item ->
                        if (item.localConfiguration != null) {
                            item
                        } else {
                            val id = item.mediaId.toLongOrNull()
                            val track = id?.let { trackDao.getById(it) }
                            track?.toBrowseMediaItem() ?: item
                        }
                    }.toMutableList()
                    future.set(resolved)
                }
                return future
            }
        }

        mediaLibrarySession = MediaLibrarySession.Builder(this, player, libraryCallback)
            .setSessionActivity(sessionActivityIntent)
            .setCustomLayout(listOf(buildFavoriteButton(isFavorite = false)))
            .build()
    }

    @OptIn(UnstableApi::class)
    private fun refreshFavoriteButton(trackId: Long) {
        if (trackId <= 0L) return
        serviceScope.launch(Dispatchers.IO) {
            val isFav = trackDao.getById(trackId)?.isFavorite == true
            serviceScope.launch(Dispatchers.Main.immediate) {
                mediaLibrarySession?.setCustomLayout(listOf(buildFavoriteButton(isFav)))
            }
        }
    }

    @OptIn(UnstableApi::class)
    private fun buildFavoriteButton(isFavorite: Boolean): CommandButton =
        CommandButton.Builder(
            if (isFavorite) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED,
        )
            .setDisplayName(if (isFavorite) "Убрать из избранного" else "В избранное")
            .setSessionCommand(SessionCommand(CMD_TOGGLE_FAVORITE, Bundle.EMPTY))
            .build()

    private fun TrackEntity.toBrowseMediaItem(): MediaItem {
        return MediaItem.Builder()
            .setMediaId(id.toString())
            .setUri(Uri.parse(uri))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist.ifBlank { "Неизвестный исполнитель" })
                    .setAlbumTitle(album.ifBlank { "Nihil Music" })
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .apply {
                        val artworkBytes = MediaArtworkHelper.loadCompressedArtworkBytes(this@PlaybackService, coverUri)
                        if (artworkBytes != null) {
                            setArtworkData(artworkBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                        } else {
                            coverUri?.takeIf { it.isNotBlank() }?.let { setArtworkUri(Uri.parse(it)) }
                        }
                    }
                    .build(),
            )
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    private fun savePlaybackPositionNow(currentPlayer: Player?) {
        currentPlayer ?: return
        val trackId = currentPlayer.currentMediaItem?.mediaId?.toLongOrNull() ?: return
        if (trackId <= 0L) return
        val pos = currentPlayer.currentPosition.coerceAtLeast(0L)
        val queueIds = (0 until currentPlayer.mediaItemCount)
            .mapNotNull { currentPlayer.getMediaItemAt(it).mediaId.toLongOrNull() }
            .take(250)
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { appSettings.saveLastPlayback(trackId, pos, queueIds.ifEmpty { null }) }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val currentPlayer = mediaLibrarySession?.player
        savePlaybackPositionNow(currentPlayer)
        if (currentPlayer == null || !currentPlayer.playWhenReady || currentPlayer.mediaItemCount == 0) {
            playbackTracker.flush()
            stopSelf()
        }
    }

    override fun onDestroy() {
        savePlaybackPositionNow(mediaLibrarySession?.player)
        playbackTracker.flush()
        equalizerManager.release()
        visualizerManager.release()
        serviceScope.cancel()
        mediaLibrarySession?.run {
            player.release()
            release()
        }
        mediaLibrarySession = null
        super.onDestroy()
    }

    companion object {
        private const val ROOT_ID = "nihil_root"
        private const val CMD_TOGGLE_FAVORITE = "com.nihil.music.TOGGLE_FAVORITE"
        private const val PLAYBACK_NOTIF_ID = 1001
    }
}
