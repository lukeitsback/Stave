package com.stavemusic.player.playback

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.Uri
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.LibraryResult
import com.stavemusic.player.StaveApp
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.network.NetworkClient
import com.stavemusic.player.util.appGson
import android.os.Build
import android.os.Bundle
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionCommands
import androidx.media3.session.MediaSession.ConnectionResult
import com.stavemusic.player.account.Entitlements
import com.stavemusic.player.audiofx.EqualizerCoordinator
import com.stavemusic.player.auth.LicenseManager
import com.stavemusic.player.data.FtsQuerySanitizer
import com.stavemusic.player.data.StaveDatabase
import com.stavemusic.player.data.entities.TrackEntity
import com.stavemusic.player.data.entities.PlaylistEntity
import com.stavemusic.player.data.entities.DailyMixEntity
import com.stavemusic.player.download.DownloadStorage
import com.stavemusic.player.model.Track
import com.stavemusic.player.viewmodel.EqualizerUiState
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Owns Sonora's local player independently from the activity and its ViewModel.
 * MediaLibraryService promotes itself to a foreground service while audio is playing,
 * keeping playback, system controls, and Android Auto browsing alive.
 * Removing Sonora from Android's recent-apps screen stops this service and its audio.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class MusicPlaybackService : MediaLibraryService() {

    private lateinit var player: ExoPlayer
    private lateinit var mediaLibrarySession: MediaLibrarySession
    private val playbackStateMutex = Mutex()
    @Volatile private var lastSavedFingerprint: PersistedPlaybackState? = null
    @Volatile private var lastCommittedFingerprint: PersistedPlaybackState? = null
    @Volatile private var lastSavedTimestamp: Long = 0L
    private var asyncSaveJob: Job? = null
    private var becomingNoisyRegistered = false

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Main.immediate + serviceJob)

    private lateinit var serviceEqualizerCoordinator: EqualizerCoordinator
    private val reverbCoordinator = com.stavemusic.player.audio.ReverbCoordinator()
    private var currentModifier = com.stavemusic.player.audio.ModifierPreset.ORIGINAL

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                if (::player.isInitialized && player.isPlaying) {
                    player.pause()
                    AppDiagnostics.log("hardware", "Disconnessione cuffie/Bluetooth rilevata: riproduzione messa in pausa")
                }
            }
        }
    }

    /**
     * Keeps a warm copy of the queue on disk at every track change and pause (async apply),
     * so the synchronous save in onTaskRemoved/onDestroy usually finds nothing left to write.
     */
    private val persistenceListener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (audioSessionId > 0 && audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                if (::serviceEqualizerCoordinator.isInitialized) {
                    serviceEqualizerCoordinator.setupEqualizerEffects(audioSessionId)
                }
                reverbCoordinator.bindAudioSession(audioSessionId, player)
                reverbCoordinator.setReverbEnabled(currentModifier.reverbEnabled, player)
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            savePlaybackState(persistNow = false)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            isPlaybackActive = isPlaying
            if (!isPlaying) savePlaybackState(persistNow = false)
            updateBecomingNoisyListener(isPlaying)
        }
    }

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true

        initServiceOwnedDsp()

        player = PlaybackConnection.obtain(this)
        player.addListener(persistenceListener)
        val initialSessionId = player.audioSessionId
        if (initialSessionId > 0 && initialSessionId != C.AUDIO_SESSION_ID_UNSET) {
            serviceEqualizerCoordinator.setupEqualizerEffects(initialSessionId)
            reverbCoordinator.bindAudioSession(initialSessionId, player)
            reverbCoordinator.setReverbEnabled(currentModifier.reverbEnabled, player)
        }
        restorePlaybackState()

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val sessionActivity = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val sessionBuilder = MediaLibrarySession.Builder(this, player, object : MediaLibrarySession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult {
                    val isSelf = controller.packageName == packageName
                    val isAuto = session.isAutoCompanionController(controller) || session.isAutomotiveController(controller)
                    val isAssistant = controller.packageName == "com.google.android.googlequicksearchbox" ||
                        controller.packageName == "com.google.android.projection.gearhead"
                    return if (isSelf || controller.isTrusted || isAuto || isAssistant) {
                        val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                            .add(SessionCommand(COMMAND_GET_AUDIO_SESSION_ID, Bundle.EMPTY))
                            .add(SessionCommand(COMMAND_SET_AUDIO_DEVICE, Bundle.EMPTY))
                            .add(SessionCommand(COMMAND_RESET_PLAYBACK, Bundle.EMPTY))
                            .build()

                        MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                            .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                            .setAvailableSessionCommands(sessionCommands)
                            .build()
                    } else {
                        AppDiagnostics.log(
                            "media",
                            "Controller multimediale non attendibile rifiutato: ${controller.packageName}",
                        )
                        MediaSession.ConnectionResult.reject()
                    }
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: android.os.Bundle
                ): ListenableFuture<SessionResult> {
                    return when (customCommand.customAction) {
                        COMMAND_RESET_PLAYBACK -> {
                            runCatching {
                                // Sequenza di teardown Media3 per evitare notifiche fantasma:
                                // 1. player.pause()
                                // 2. player.clearMediaItems() (rimuove metadati prima di stopForeground)
                                // 3. player.stop()
                                // 4. stopForeground(STOP_FOREGROUND_REMOVE)
                                if (::player.isInitialized) {
                                    player.pause()
                                    player.clearMediaItems()
                                    player.stop()
                                }
                                stopForeground(STOP_FOREGROUND_REMOVE)
                                getSharedPreferences(PLAYBACK_PREFS, MODE_PRIVATE)
                                    .edit()
                                    .remove(PLAYBACK_STATE_KEY)
                                    .commit()
                                lastSavedFingerprint = null
                                lastCommittedFingerprint = null
                                PlaybackConnection.activePlaybackRequested = false
                                PlaybackConnection.activePlaybackTrackId = null
                                AppDiagnostics.log("media", "Stato di riproduzione e notifica azzerati per reset account")
                            }
                            Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        COMMAND_GET_AUDIO_SESSION_ID -> {
                            val extras = Bundle().apply {
                                putInt("audio_session_id", player.audioSessionId)
                            }
                            Futures.immediateFuture(
                                SessionResult(SessionResult.RESULT_SUCCESS, extras)
                            )
                        }
                        COMMAND_SET_AUDIO_DEVICE -> {
                            val deviceId = args.getInt("device_id", -1)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && deviceId != -1) {
                                val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                                val device = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                                    .firstOrNull { it.id == deviceId }
                                player.setPreferredAudioDevice(device)
                            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                player.setPreferredAudioDevice(null)
                            }
                            Futures.immediateFuture(
                                SessionResult(SessionResult.RESULT_SUCCESS)
                            )
                        }
                        else -> super.onCustomCommand(session, controller, customCommand, args)
                    }
                }

                override fun onSetMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                    startIndex: Int,
                    startPositionMs: Long
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    return runFuture {
                        val finalItems = withContext(Dispatchers.IO) {
                            val expandedItems = mutableListOf<MediaItem>()
                            val db = StaveDatabase.getActiveDatabase(this@MusicPlaybackService)
                            for (item in mediaItems) {
                                when {
                                    item.mediaId == CATEGORY_FAVORITES -> {
                                        val liked = db.trackDao().getLikedTracks()
                                        expandedItems.addAll(liked.map { resolvePlayableMediaItem(it.toMediaItem()) })
                                    }
                                    item.mediaId == CATEGORY_RECENT -> {
                                        val recent = db.historyDao().getRecentlyPlayedTracks(30)
                                        expandedItems.addAll(recent.map { resolvePlayableMediaItem(it.toMediaItem()) })
                                    }
                                    item.mediaId.startsWith("playlist_") -> {
                                        val playlistId = item.mediaId.removePrefix("playlist_")
                                        val pwTracks = db.playlistDao().getPlaylistWithTracks(playlistId)
                                        if (pwTracks != null) {
                                            val tracksMap = pwTracks.tracks.associateBy { it.id }
                                            val sortedTracks = pwTracks.crossRefs
                                                .sortedBy { it.position }
                                                .mapNotNull { ref -> tracksMap[ref.trackId] }
                                            expandedItems.addAll(sortedTracks.map { resolvePlayableMediaItem(it.toMediaItem()) })
                                        }
                                    }
                                    item.mediaId.startsWith("daily_mix_") -> {
                                        val mixId = item.mediaId.removePrefix("daily_mix_")
                                        val mix = db.dailyMixDao().getAllMixes().firstOrNull { it.id == mixId }
                                        val tracks = mix?.toDomainPlaylist(appGson)?.tracks.orEmpty()
                                        expandedItems.addAll(tracks.map { resolvePlayableMediaItem(it.toMediaItem()) })
                                    }
                                    else -> {
                                        expandedItems.add(resolvePlayableMediaItem(item))
                                    }
                                }
                            }
                            if (expandedItems.isEmpty()) mediaItems else expandedItems
                        }
                        val targetIndex = startIndex.coerceIn(0, (finalItems.size - 1).coerceAtLeast(0))
                        MediaSession.MediaItemsWithStartPosition(finalItems, targetIndex, startPositionMs)
                    }
                }

                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>
                ): ListenableFuture<MutableList<MediaItem>> {
                    return runFuture {
                        withContext(Dispatchers.IO) {
                            val expandedItems = mutableListOf<MediaItem>()
                            val db = StaveDatabase.getActiveDatabase(this@MusicPlaybackService)
                            for (item in mediaItems) {
                                when {
                                    item.mediaId == CATEGORY_FAVORITES -> {
                                        val liked = db.trackDao().getLikedTracks()
                                        expandedItems.addAll(liked.map { resolvePlayableMediaItem(it.toMediaItem()) })
                                    }
                                    item.mediaId == CATEGORY_RECENT -> {
                                        val recent = db.historyDao().getRecentlyPlayedTracks(30)
                                        expandedItems.addAll(recent.map { resolvePlayableMediaItem(it.toMediaItem()) })
                                    }
                                    item.mediaId.startsWith("playlist_") -> {
                                        val playlistId = item.mediaId.removePrefix("playlist_")
                                        val pwTracks = db.playlistDao().getPlaylistWithTracks(playlistId)
                                        if (pwTracks != null) {
                                            val tracksMap = pwTracks.tracks.associateBy { it.id }
                                            val sortedTracks = pwTracks.crossRefs
                                                .sortedBy { it.position }
                                                .mapNotNull { ref -> tracksMap[ref.trackId] }
                                            expandedItems.addAll(sortedTracks.map { resolvePlayableMediaItem(it.toMediaItem()) })
                                        }
                                    }
                                    item.mediaId.startsWith("daily_mix_") -> {
                                        val mixId = item.mediaId.removePrefix("daily_mix_")
                                        val mix = db.dailyMixDao().getAllMixes().firstOrNull { it.id == mixId }
                                        val tracks = mix?.toDomainPlaylist(appGson)?.tracks.orEmpty()
                                        expandedItems.addAll(tracks.map { resolvePlayableMediaItem(it.toMediaItem()) })
                                    }
                                    else -> {
                                        expandedItems.add(resolvePlayableMediaItem(item))
                                    }
                                }
                            }
                            if (expandedItems.isEmpty()) mediaItems else expandedItems
                        }
                    }
                }

                @Suppress("DEPRECATION")
                override fun onPlayerCommandRequest(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    playerCommand: Int,
                ): Int {
                    if (playerCommand == Player.COMMAND_PLAY_PAUSE) {
                        val isAtEnd = player.playbackState == Player.STATE_ENDED ||
                            (player.duration > 0L && player.currentPosition >= player.duration)
                        if (isAtEnd) {
                            player.seekTo(0L)
                            player.prepare()
                        }
                    } else if (playerCommand == Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM ||
                        playerCommand == Player.COMMAND_SEEK_TO_DEFAULT_POSITION
                    ) {
                        if (player.playbackState == Player.STATE_ENDED) {
                            player.prepare()
                        }
                    }
                    return super.onPlayerCommandRequest(session, controller, playerCommand)
                }

                override fun onMediaButtonEvent(
                    session: MediaSession,
                    controllerInfo: MediaSession.ControllerInfo,
                    intent: Intent,
                ): Boolean {
                    val keyEvent = androidx.core.content.IntentCompat.getParcelableExtra(
                        intent,
                        Intent.EXTRA_KEY_EVENT,
                        KeyEvent::class.java,
                    )
                    if (keyEvent != null && keyEvent.action == KeyEvent.ACTION_DOWN) {
                        when (keyEvent.keyCode) {
                            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                            KeyEvent.KEYCODE_HEADSETHOOK -> {
                                if (player.isPlaying) {
                                    player.pause()
                                } else {
                                    val isAtEnd = player.playbackState == Player.STATE_ENDED ||
                                        (player.duration > 0L && player.currentPosition >= player.duration)
                                    if (isAtEnd) {
                                        player.seekTo(0L)
                                        player.prepare()
                                    }
                                    player.play()
                                }
                                return true
                            }
                            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                                val isAtEnd = player.playbackState == Player.STATE_ENDED ||
                                    (player.duration > 0L && player.currentPosition >= player.duration)
                                if (isAtEnd) {
                                    player.seekTo(0L)
                                    player.prepare()
                                }
                                player.play()
                                return true
                            }
                            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                                player.pause()
                                return true
                            }
                            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                                if (player.hasNextMediaItem()) player.seekToNextMediaItem()
                                return true
                            }
                            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                                if (player.hasPreviousMediaItem()) player.seekToPreviousMediaItem()
                                return true
                            }
                        }
                    }
                    return super.onMediaButtonEvent(session, controllerInfo, intent)
                }

                override fun onGetLibraryRoot(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    params: MediaLibraryService.LibraryParams?
                ): ListenableFuture<LibraryResult<MediaItem>> {
                    val rootItem = MediaItem.Builder()
                        .setMediaId(ROOT_ID)
                        .setMediaMetadata(
                            MediaMetadata.Builder()
                                .setTitle("Stave")
                                .setIsBrowsable(true)
                                .setIsPlayable(false)
                                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                                .build()
                        )
                        .build()
                    return Futures.immediateFuture(LibraryResult.ofItem(rootItem, params))
                }

                override fun onGetChildren(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    parentId: String,
                    page: Int,
                    pageSize: Int,
                    params: MediaLibraryService.LibraryParams?
                ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
                    return runFuture {
                        withContext(Dispatchers.IO) {
                            val db = StaveDatabase.getActiveDatabase(this@MusicPlaybackService)
                            when {
                                parentId == ROOT_ID -> {
                                    val rootCategories = listOf(
                                        MediaItem.Builder()
                                            .setMediaId(CATEGORY_FAVORITES)
                                            .setMediaMetadata(
                                                MediaMetadata.Builder()
                                                    .setTitle("Brani Preferiti")
                                                    .setSubtitle("I tuoi brani con il cuoricino")
                                                    .setIsBrowsable(true)
                                                    .setIsPlayable(true)
                                                    .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                                                    .build()
                                            )
                                            .build(),
                                        MediaItem.Builder()
                                            .setMediaId(CATEGORY_PLAYLISTS)
                                            .setMediaMetadata(
                                                MediaMetadata.Builder()
                                                    .setTitle("Playlist")
                                                    .setSubtitle("Le tue raccolte personali")
                                                    .setIsBrowsable(true)
                                                    .setIsPlayable(false)
                                                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
                                                    .build()
                                            )
                                            .build(),
                                        MediaItem.Builder()
                                            .setMediaId(CATEGORY_DAILY_MIX)
                                            .setMediaMetadata(
                                                MediaMetadata.Builder()
                                                    .setTitle("Daily Mix")
                                                    .setSubtitle("Mix quotidiani personalizzati")
                                                    .setIsBrowsable(true)
                                                    .setIsPlayable(false)
                                                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS)
                                                    .build()
                                            )
                                            .build(),
                                        MediaItem.Builder()
                                            .setMediaId(CATEGORY_RECENT)
                                            .setMediaMetadata(
                                                MediaMetadata.Builder()
                                                    .setTitle("Ascoltati di recente")
                                                    .setSubtitle("Cronologia dei tuoi ascolti")
                                                    .setIsBrowsable(true)
                                                    .setIsPlayable(true)
                                                    .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                                                    .build()
                                            )
                                            .build()
                                    )
                                    LibraryResult.ofItemList(ImmutableList.copyOf(rootCategories), params)
                                }

                                parentId == CATEGORY_FAVORITES -> {
                                    val likedTracks = db.trackDao().getLikedTracks()
                                    val items = likedTracks.map { it.toMediaItem() }
                                    LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
                                }

                                parentId == CATEGORY_PLAYLISTS -> {
                                    val playlists = db.playlistDao().getAllPlaylists()
                                    val playlistItems = playlists.map { playlist ->
                                        MediaItem.Builder()
                                            .setMediaId("playlist_${playlist.id}")
                                            .setMediaMetadata(
                                                MediaMetadata.Builder()
                                                    .setTitle(playlist.title)
                                                    .setSubtitle("${playlist.trackCount} brani")
                                                    .apply {
                                                        if (playlist.coverUrl.isNotBlank()) {
                                                            setArtworkUri(Uri.parse(playlist.coverUrl))
                                                        }
                                                    }
                                                    .setIsBrowsable(true)
                                                    .setIsPlayable(true)
                                                    .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                                                    .build()
                                            )
                                            .build()
                                    }
                                    LibraryResult.ofItemList(ImmutableList.copyOf(playlistItems), params)
                                }

                                parentId.startsWith("playlist_") -> {
                                    val playlistId = parentId.removePrefix("playlist_")
                                    val playlistWithTracks = db.playlistDao().getPlaylistWithTracks(playlistId)
                                    if (playlistWithTracks != null) {
                                        val tracksMap = playlistWithTracks.tracks.associateBy { it.id }
                                        val sortedTracks = playlistWithTracks.crossRefs
                                            .sortedBy { it.position }
                                            .mapNotNull { ref -> tracksMap[ref.trackId] }
                                        val items = sortedTracks.map { it.toMediaItem() }
                                        LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
                                    } else {
                                        LibraryResult.ofItemList(ImmutableList.of(), params)
                                    }
                                }

                                parentId == CATEGORY_DAILY_MIX -> {
                                    val mixes = db.dailyMixDao().getAllMixes()
                                    val mixItems = mixes.map { mix ->
                                        MediaItem.Builder()
                                            .setMediaId("daily_mix_${mix.id}")
                                            .setMediaMetadata(
                                                MediaMetadata.Builder()
                                                    .setTitle(mix.title)
                                                    .setSubtitle(mix.description)
                                                    .apply {
                                                        if (mix.coverUrl.isNotBlank()) {
                                                            setArtworkUri(Uri.parse(mix.coverUrl))
                                                        }
                                                    }
                                                    .setIsBrowsable(true)
                                                    .setIsPlayable(true)
                                                    .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                                                    .build()
                                            )
                                            .build()
                                    }
                                    LibraryResult.ofItemList(ImmutableList.copyOf(mixItems), params)
                                }

                                parentId.startsWith("daily_mix_") -> {
                                    val mixId = parentId.removePrefix("daily_mix_")
                                    val mix = db.dailyMixDao().getAllMixes().firstOrNull { it.id == mixId }
                                    val tracks = mix?.toDomainPlaylist(appGson)?.tracks.orEmpty()
                                    val items = tracks.map { it.toMediaItem() }
                                    LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
                                }

                                parentId == CATEGORY_RECENT -> {
                                    val recentTracks = db.historyDao().getRecentlyPlayedTracks(30)
                                    val items = recentTracks.map { it.toMediaItem() }
                                    LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
                                }

                                else -> {
                                    LibraryResult.ofItemList(ImmutableList.of(), params)
                                }
                            }
                        }
                    }
                }

                override fun onGetItem(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    mediaId: String
                ): ListenableFuture<LibraryResult<MediaItem>> {
                    return runFuture {
                        withContext(Dispatchers.IO) {
                            when (mediaId) {
                                ROOT_ID -> {
                                    val root = MediaItem.Builder()
                                        .setMediaId(ROOT_ID)
                                        .setMediaMetadata(
                                            MediaMetadata.Builder()
                                                .setTitle("Stave")
                                                .setIsBrowsable(true)
                                                .setIsPlayable(false)
                                                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                                                .build()
                                        )
                                        .build()
                                    LibraryResult.ofItem(root, null)
                                }
                                CATEGORY_FAVORITES -> {
                                    val fav = MediaItem.Builder()
                                        .setMediaId(CATEGORY_FAVORITES)
                                        .setMediaMetadata(
                                            MediaMetadata.Builder()
                                                .setTitle("Brani Preferiti")
                                                .setIsBrowsable(true)
                                                .setIsPlayable(true)
                                                .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                                                .build()
                                        )
                                        .build()
                                    LibraryResult.ofItem(fav, null)
                                }
                                CATEGORY_PLAYLISTS -> {
                                    val pl = MediaItem.Builder()
                                        .setMediaId(CATEGORY_PLAYLISTS)
                                        .setMediaMetadata(
                                            MediaMetadata.Builder()
                                                .setTitle("Playlist")
                                                .setIsBrowsable(true)
                                                .setIsPlayable(false)
                                                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
                                                .build()
                                        )
                                        .build()
                                    LibraryResult.ofItem(pl, null)
                                }
                                CATEGORY_DAILY_MIX -> {
                                    val dm = MediaItem.Builder()
                                        .setMediaId(CATEGORY_DAILY_MIX)
                                        .setMediaMetadata(
                                            MediaMetadata.Builder()
                                                .setTitle("Daily Mix")
                                                .setIsBrowsable(true)
                                                .setIsPlayable(false)
                                                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS)
                                                .build()
                                        )
                                        .build()
                                    LibraryResult.ofItem(dm, null)
                                }
                                CATEGORY_RECENT -> {
                                    val rc = MediaItem.Builder()
                                        .setMediaId(CATEGORY_RECENT)
                                        .setMediaMetadata(
                                            MediaMetadata.Builder()
                                                .setTitle("Ascoltati di recente")
                                                .setIsBrowsable(true)
                                                .setIsPlayable(true)
                                                .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                                                .build()
                                        )
                                        .build()
                                    LibraryResult.ofItem(rc, null)
                                }
                                else -> {
                                    val db = StaveDatabase.getActiveDatabase(this@MusicPlaybackService)
                                    val track = db.trackDao().getTrackById(mediaId)
                                    if (track != null) {
                                        LibraryResult.ofItem(track.toMediaItem(), null)
                                    } else {
                                        LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                                    }
                                }
                            }
                        }
                    }
                }

                override fun onSubscribe(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    parentId: String,
                    params: MediaLibraryService.LibraryParams?
                ): ListenableFuture<LibraryResult<Void>> {
                    return Futures.immediateFuture(LibraryResult.ofVoid(params))
                }

                override fun onSearch(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    query: String,
                    params: MediaLibraryService.LibraryParams?
                ): ListenableFuture<LibraryResult<Void>> {
                    return runFuture {
                        val sanitized = FtsQuerySanitizer.sanitizeForFts4Match(query)
                        val count = if (sanitized.isNotEmpty()) {
                            withContext(Dispatchers.IO) {
                                val db = StaveDatabase.getActiveDatabase(this@MusicPlaybackService)
                                runCatching { db.trackDao().searchTracksFts(sanitized).size }.getOrDefault(0)
                            }
                        } else 0
                        session.notifySearchResultChanged(browser, query, count, params)
                        LibraryResult.ofVoid(params)
                    }
                }

                override fun onGetSearchResult(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    query: String,
                    page: Int,
                    pageSize: Int,
                    params: MediaLibraryService.LibraryParams?
                ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
                    return runFuture {
                        val items = withContext(Dispatchers.IO) {
                            val db = StaveDatabase.getActiveDatabase(this@MusicPlaybackService)
                            val sanitized = FtsQuerySanitizer.sanitizeForFts4Match(query)
                            val tracks = if (sanitized.isNotEmpty()) {
                                runCatching { db.trackDao().searchTracksFts(sanitized) }.getOrDefault(emptyList<TrackEntity>())
                            } else emptyList<TrackEntity>()
                            val start = (page * pageSize).coerceAtMost(tracks.size)
                            val end = ((page + 1) * pageSize).coerceAtMost(tracks.size)
                            val sublist = if (start < end) tracks.subList(start, end) else emptyList()
                            sublist.map { it.toMediaItem() }
                        }
                        LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
                    }
                }

                override fun onPlaybackResumption(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    isForPlayback: Boolean,
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    return runFuture {
                        withContext(Dispatchers.IO) {
                            val persisted = loadPersistedPlaybackForResumption(resolveStreams = isForPlayback)
                            if (persisted != null) {
                                persisted
                            } else {
                                val db = StaveDatabase.getActiveDatabase(this@MusicPlaybackService)
                                val fallbackTracks = db.historyDao().getRecentlyPlayedTracks(20)
                                    .ifEmpty { db.trackDao().getLikedTracks().take(20) }
                                val fallbackItems = fallbackTracks.map { entity ->
                                    val base = entity.toMediaItem()
                                    if (isForPlayback) resolvePlayableMediaItem(base) else base
                                }
                                if (fallbackItems.isEmpty()) {
                                    throw UnsupportedOperationException("Nessun contenuto precedente disponibile per la ripresa")
                                }
                                MediaSession.MediaItemsWithStartPosition(fallbackItems, 0, C.TIME_UNSET)
                            }
                        }
                    }
                }
            })
        sessionActivity?.let(sessionBuilder::setSessionActivity)
        mediaLibrarySession = sessionBuilder.build()

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setNotificationId(MEDIA_NOTIFICATION_ID)
                .setChannelId(StaveApp.MEDIA_CHANNEL_ID)
                .build(),
        )

        // Register session explicitly to activate notification updates and foreground promotion
        addSession(mediaLibrarySession)

        PlaybackConnection.attach(player)
        PlaybackConnection.attachService(this)
        AppDiagnostics.log("media", "Servizio musicale in background avviato con supporto MediaButton & AudioFocus")
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = mediaLibrarySession

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return try {
            when (intent?.action) {
                ACTION_TOGGLE_PLAY_PAUSE -> {
                    if (::player.isInitialized) {
                        if (player.isPlaying) {
                            player.pause()
                        } else {
                            val isAtEnd = player.playbackState == Player.STATE_ENDED ||
                                (player.duration > 0L && player.currentPosition >= player.duration)
                            if (isAtEnd) {
                                player.seekTo(0L)
                                player.prepare()
                            }
                            player.play()
                        }
                    }
                }
                ACTION_SKIP_NEXT -> {
                    if (::player.isInitialized && player.hasNextMediaItem()) {
                        player.seekToNextMediaItem()
                    }
                }
                ACTION_SKIP_PREV -> {
                    if (::player.isInitialized && player.hasPreviousMediaItem()) {
                        player.seekToPreviousMediaItem()
                    }
                }
            }
            super.onStartCommand(intent, flags, startId)
        } catch (e: Throwable) {
            AppDiagnostics.log("media", "Errore catturato in onStartCommand", e)
            // Su Android 14+ (API 34+) stopSelf() è necessario per evitare che il servizio
            // rimanga in stato zombie dopo ForegroundServiceStartNotAllowedException.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                stopSelf()
            }
            START_NOT_STICKY
        }
    }

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        try {
            super.onUpdateNotification(session, startInForegroundRequired)
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException (API 34+): l'app è in background senza
            // una valida esenzione. Media3 tenta startForeground() che l'AMS rifiuta.
            // Non è un errore recuperabile: fermiamo il player e il servizio ordinatamente.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                e is android.app.ForegroundServiceStartNotAllowedException
            ) {
                AppDiagnostics.log("media", "FGS non consentito da background su Android 14+: arresto servizio", e)
                if (::player.isInitialized) player.pause()
                stopSelf()
            } else {
                // Qualsiasi altra eccezione viene rilanciata per non mascherare errori imprevisti.
                throw e
            }
        }
    }

    private fun updateBecomingNoisyListener(isPlaying: Boolean) {
        if (isPlaying && !becomingNoisyRegistered) {
            ContextCompat.registerReceiver(
                this,
                becomingNoisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            becomingNoisyRegistered = true
        } else if (!isPlaying && becomingNoisyRegistered) {
            try {
                unregisterReceiver(becomingNoisyReceiver)
            } catch (_: Exception) {}
            becomingNoisyRegistered = false
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        savePlaybackState(persistNow = true)
        AppDiagnostics.log("media", "App rimossa dal drawer/recenti: arresto completo riproduzione e servizio")
        stopAfterTaskRemoval()
        super.onTaskRemoved(rootIntent)
    }

    private fun stopAfterTaskRemoval() {
        if (::player.isInitialized) {
            player.pause()
            player.stop()
            player.clearMediaItems()
        }
        updateBecomingNoisyListener(false)
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun initServiceOwnedDsp() {
        val eqPrefs = getSharedPreferences("stave_prefs", MODE_PRIVATE)
        serviceEqualizerCoordinator = EqualizerCoordinator(
            scope = serviceScope,
            onSavePreferences = { enabled, preset, gains, bass, virt ->
                eqPrefs.edit()
                    .putBoolean("eq_enabled", enabled)
                    .putString("eq_preset", preset)
                    .putString("eq_gains", gains)
                    .putInt("eq_bass", bass)
                    .putInt("eq_virtualizer", virt)
                    .apply()
            },
            canUseEqualizer = {
                Entitlements.isProEntitled(this, LicenseManager.isActivated(this))
            },
            attachHardwareLocally = true,
        )
        val pendingState = PlaybackConnection.pendingEqualizerState
        if (pendingState != null) {
            serviceEqualizerCoordinator.applyExternalState(pendingState)
        } else {
            val enabled = eqPrefs.getBoolean("eq_enabled", false)
            val preset = eqPrefs.getString("eq_preset", "Flat") ?: "Flat"
            val gainsStr = eqPrefs.getString("eq_gains", "0,0,0,0,0") ?: "0,0,0,0,0"
            val bass = eqPrefs.getInt("eq_bass", 0)
            val virtualizer = eqPrefs.getInt("eq_virtualizer", 0)
            val gains = gainsStr.split(",")
                .mapNotNull { it.trim().toIntOrNull() }
                .takeIf { it.size == 5 } ?: listOf(0, 0, 0, 0, 0)
            serviceEqualizerCoordinator.loadInitialSettings(enabled, preset, gains, bass, virtualizer)
        }
    }

    fun applyEqualizerState(state: EqualizerUiState) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                applyEqualizerState(state)
            }
            return
        }
        if (::serviceEqualizerCoordinator.isInitialized) {
            serviceEqualizerCoordinator.applyExternalState(state)
        }
    }

    fun applyModifierPreset(preset: com.stavemusic.player.audio.ModifierPreset) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                applyModifierPreset(preset)
            }
            return
        }
        currentModifier = preset
        player.playbackParameters = preset.toPlaybackParameters()
        reverbCoordinator.setReverbEnabled(preset.reverbEnabled, player)
        PlaybackConnection.notifyModifierChanged(preset)
    }

    override fun onDestroy() {
        isServiceRunning = false
        isPlaybackActive = false
        if (::serviceEqualizerCoordinator.isInitialized) {
            serviceEqualizerCoordinator.release()
        }
        reverbCoordinator.release(if (::player.isInitialized) player else null)
        AudioRouteManager.release()
        savePlaybackState()
        updateBecomingNoisyListener(false)
        player.removeListener(persistenceListener)
        PlaybackConnection.detach(player)
        PlaybackConnection.detachService(this)
        mediaLibrarySession.release()
        player.release()
        serviceJob.cancel()
        AppDiagnostics.log("media", "Servizio musicale terminato")
        super.onDestroy()
    }

    @SuppressLint("ApplySharedPref")
    private fun savePlaybackState(persistNow: Boolean = true) {
        if (!::player.isInitialized) return
        if (player.mediaItemCount == 0) {
            runCatching {
                getSharedPreferences(PLAYBACK_PREFS, MODE_PRIVATE)
                    .edit()
                    .remove(PLAYBACK_STATE_KEY)
                    .apply()
                lastSavedFingerprint = null
                lastCommittedFingerprint = null
            }
            return
        }
        val items = (0 until player.mediaItemCount).map { index ->
            val item = player.getMediaItemAt(index)
            val metadata = item.mediaMetadata
            PersistedMediaItem(
                id = item.mediaId,
                uri = (item.localConfiguration?.uri ?: item.requestMetadata.mediaUri)?.toString().orEmpty(),
                title = metadata.title?.toString().orEmpty(),
                artist = metadata.artist?.toString().orEmpty(),
                album = metadata.albumTitle?.toString().orEmpty(),
                artworkUri = metadata.artworkUri?.toString().orEmpty(),
                durationMs = metadata.durationMs ?: 0L,
            )
        }.filter { it.uri.isNotBlank() }
        if (items.isEmpty()) return

        val currentMediaId = player.currentMediaItem?.mediaId
        val currentIndex = if (currentMediaId != null) {
            val idx = items.indexOfFirst { it.id == currentMediaId }
            if (idx >= 0) idx else player.currentMediaItemIndex.coerceIn(0, items.lastIndex)
        } else {
            player.currentMediaItemIndex.coerceIn(0, items.lastIndex)
        }

        val state = PersistedPlaybackState(
            items = items,
            currentIndex = currentIndex,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            savedAt = System.currentTimeMillis(),
        )
        val fingerprint = state.copy(savedAt = 0L)

        if (persistNow) {
            if (fingerprint == lastCommittedFingerprint) return
            asyncSaveJob?.cancel()
            val json = appGson.toJson(state)
            lastSavedFingerprint = fingerprint
            lastCommittedFingerprint = fingerprint
            lastSavedTimestamp = state.savedAt
            getSharedPreferences(PLAYBACK_PREFS, MODE_PRIVATE)
                .edit()
                .putString(PLAYBACK_STATE_KEY, json)
                .commit()
        } else {
            if (fingerprint == lastSavedFingerprint) return
            asyncSaveJob?.cancel()
            asyncSaveJob = serviceScope.launch(Dispatchers.IO) {
                playbackStateMutex.withLock {
                    if (state.savedAt < lastSavedTimestamp) return@withLock
                    if (fingerprint == lastSavedFingerprint) return@withLock
                    lastSavedFingerprint = fingerprint
                    lastSavedTimestamp = state.savedAt
                    val json = appGson.toJson(state)
                    getSharedPreferences(PLAYBACK_PREFS, MODE_PRIVATE)
                        .edit()
                        .putString(PLAYBACK_STATE_KEY, json)
                        .apply()
                }
            }
        }
    }

    private fun restorePlaybackState() {
        if (!shouldRestorePersistedPlayback(player.mediaItemCount)) {
            AppDiagnostics.log(
                "media",
                "Ripristino coda saltato: è già in corso una nuova richiesta di riproduzione",
            )
            return
        }
        val json = getSharedPreferences(PLAYBACK_PREFS, MODE_PRIVATE)
            .getString(PLAYBACK_STATE_KEY, null)
            ?: return
        runCatching {
            val state = appGson.fromJson(json, PersistedPlaybackState::class.java) ?: return
            if (state.items.isEmpty() ||
                System.currentTimeMillis() - state.savedAt > PLAYBACK_STATE_MAX_AGE_MS
            ) {
                getSharedPreferences(PLAYBACK_PREFS, MODE_PRIVATE)
                    .edit()
                    .remove(PLAYBACK_STATE_KEY)
                    .apply()
                return
            }
            val restoredItems = state.items.map { saved ->
                MediaItem.Builder()
                    .setMediaId(saved.id)
                    .setUri(saved.uri)
                    .setCustomCacheKey(saved.id.ifBlank { saved.uri })
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(saved.title)
                            .setArtist(saved.artist)
                            .setAlbumTitle(saved.album)
                            .setDurationMs(saved.durationMs)
                            .apply {
                                if (saved.artworkUri.isNotBlank()) {
                                    setArtworkUri(Uri.parse(saved.artworkUri))
                                }
                            }
                            .build(),
                    )
                    .build()
            }
            val restoredIndex = state.currentIndex.coerceIn(0, restoredItems.lastIndex)
            player.setMediaItems(restoredItems, restoredIndex, state.positionMs.coerceAtLeast(0L))
            player.pause()
            AppDiagnostics.log("media", "Coda e posizione ripristinate in pausa senza connessione audio")
        }.onFailure { error ->
            AppDiagnostics.log("media", "Ripristino coda fallito", error)
        }
    }

    private suspend fun loadPersistedPlaybackForResumption(
        resolveStreams: Boolean,
    ): MediaSession.MediaItemsWithStartPosition? {
        val json = getSharedPreferences(PLAYBACK_PREFS, MODE_PRIVATE)
            .getString(PLAYBACK_STATE_KEY, null)
            ?: return null
        val state = runCatching { appGson.fromJson(json, PersistedPlaybackState::class.java) }.getOrNull()
            ?: return null
        if (state.items.isEmpty()) return null

        val restoredIndex = state.currentIndex.coerceIn(0, state.items.lastIndex)
        val items = state.items.mapIndexed { idx, saved ->
            val metadata = MediaMetadata.Builder()
                .setTitle(saved.title)
                .setArtist(saved.artist)
                .setAlbumTitle(saved.album)
                .setDurationMs(saved.durationMs)
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .apply {
                    if (saved.artworkUri.isNotBlank()) {
                        setArtworkUri(Uri.parse(saved.artworkUri))
                    }
                }
                .build()
            val resolvedLocalFile = (
                if (saved.uri.startsWith("file://")) {
                    DownloadStorage.resolvePlayableLocalFile(Uri.parse(saved.uri).path)
                } else {
                    null
                }
            ) ?: saved.id.takeIf { it.isNotBlank() }?.let { id ->
                DownloadStorage.findCompletedAudio(this@MusicPlaybackService, id)
            }
            val isRemoteExpirableUrl = saved.uri.startsWith("http://", ignoreCase = true) ||
                saved.uri.startsWith("https://", ignoreCase = true)
            // Non incorporare mai URL stream HTTP/HTTPS scadibili nei MediaItem di resumption:
            // preferisci sempre il file offline .enc.sonora oppure risolvi lazy solo al playback.
            val effectiveUri = when {
                resolvedLocalFile != null -> Uri.fromFile(resolvedLocalFile)
                isRemoteExpirableUrl -> null
                saved.uri.startsWith("content://", ignoreCase = true) -> Uri.parse(saved.uri)
                else -> null
            }
            val baseItem = MediaItem.Builder()
                .setMediaId(saved.id)
                .setMediaMetadata(metadata)
                .setCustomCacheKey(saved.id.ifBlank { saved.title })
                .apply {
                    if (effectiveUri != null) setUri(effectiveUri)
                }
                .build()
            // Se isForPlayback == true, risolvi subito solo l'elemento di partenza (gli altri restano lazy)
            if (resolveStreams && effectiveUri == null && idx == restoredIndex) {
                resolvePlayableMediaItem(baseItem, allowStaleStoredStreamUrl = false)
            } else {
                baseItem
            }
        }
        return MediaSession.MediaItemsWithStartPosition(
            items,
            restoredIndex,
            state.positionMs.coerceAtLeast(0L),
        )
    }

    private fun <T> runFuture(block: suspend () -> T): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        val job = serviceScope.launch {
            try {
                future.set(block())
            } catch (e: Throwable) {
                future.setException(e)
            }
        }
        future.addListener({
            if (future.isCancelled) {
                job.cancel()
            }
        }, ContextCompat.getMainExecutor(this))
        return future
    }

    private suspend fun resolvePlayableMediaItem(
        item: MediaItem,
        allowStaleStoredStreamUrl: Boolean = true,
    ): MediaItem = withContext(Dispatchers.IO) {
        val existingUri = item.localConfiguration?.uri ?: item.requestMetadata.mediaUri
        val incomingCacheKey = item.localConfiguration?.customCacheKey
            ?: item.requestMetadata.extras?.getString("custom_cache_key")
            ?: item.mediaMetadata.extras?.getString("custom_cache_key")
        val isCellular = AdaptiveLoadControlBuilder.isCellularConnection(this@MusicPlaybackService)
        val defaultQuality = if (isCellular) "high" else "lossless"
        val cacheKey = if (!incomingCacheKey.isNullOrBlank()) {
            incomingCacheKey
        } else if (item.mediaId.isNotBlank()) {
            SmartCacheManager.buildCacheKey(item.mediaId, defaultQuality, "aac", "mp4")
        } else {
            existingUri?.toString().orEmpty()
        }

        if (existingUri != null) {
            return@withContext item.buildUpon()
                .setUri(existingUri)
                .setCustomCacheKey(cacheKey)
                .build()
        }

        if (item.mediaId.isNotBlank()) {
            try {
                val db = StaveDatabase.getActiveDatabase(this@MusicPlaybackService)
                val track = db.trackDao().getTrackById(item.mediaId)
                if (track != null) {
                    val localFile = DownloadStorage.resolvePlayableLocalFile(track.localFilePath)
                        ?: DownloadStorage.findCompletedAudio(this@MusicPlaybackService, track.id)
                    if (localFile != null) {
                        return@withContext item.buildUpon()
                            .setUri(Uri.fromFile(localFile))
                            .setCustomCacheKey(cacheKey)
                            .build()
                    }
                    if (allowStaleStoredStreamUrl && !track.streamUrl.isNullOrBlank()) {
                        return@withContext item.buildUpon()
                            .setUri(Uri.parse(track.streamUrl))
                            .setCustomCacheKey(cacheKey)
                            .build()
                    }
                    val source = NetworkClient.resolveAudioSource(track.toDomainTrack())
                    val resolvedUrl = source?.primaryUrl ?: source?.fallbackUrl
                    if (!resolvedUrl.isNullOrBlank()) {
                        return@withContext item.buildUpon()
                            .setUri(Uri.parse(resolvedUrl))
                            .setCustomCacheKey(cacheKey)
                            .build()
                    }
                }
            } catch (e: Exception) {
                AppDiagnostics.log("media", "Impossibile risolvere stream per ${item.mediaId}", e)
            }
        }
        item
    }

    companion object {
        @Volatile var isServiceRunning: Boolean = false
        @Volatile var isPlaybackActive: Boolean = false

        const val ROOT_ID = "[STAVE_ROOT]"
        const val CATEGORY_FAVORITES = "[FAVORITES]"
        const val CATEGORY_PLAYLISTS = "[PLAYLISTS]"
        const val CATEGORY_DAILY_MIX = "[DAILY_MIX]"
        const val CATEGORY_RECENT = "[RECENT]"

        const val ACTION_TOGGLE_PLAY_PAUSE = "com.sonoramusic.player.playback.ACTION_TOGGLE_PLAY_PAUSE"
        const val ACTION_SKIP_NEXT = "com.sonoramusic.player.playback.ACTION_SKIP_NEXT"
        const val ACTION_SKIP_PREV = "com.sonoramusic.player.playback.ACTION_SKIP_PREV"
        const val COMMAND_GET_AUDIO_SESSION_ID = "com.sonoramusic.player.COMMAND_GET_AUDIO_SESSION_ID"
        const val COMMAND_SET_AUDIO_DEVICE = "com.sonoramusic.player.COMMAND_SET_AUDIO_DEVICE"
        const val COMMAND_RESET_PLAYBACK = "com.sonoramusic.player.COMMAND_RESET_PLAYBACK"
        const val MEDIA_NOTIFICATION_ID = 1001
        internal const val PLAYBACK_PREFS = "sonora_playback_state"
        internal const val PLAYBACK_STATE_KEY = "last_queue_v1"
        private const val PLAYBACK_STATE_MAX_AGE_MS = 3 * 60 * 60 * 1000L
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun TrackEntity.toMediaItem(): MediaItem {
    val durationMs = durationSeconds.coerceAtLeast(0) * 1000L
    val customKey = if (id.isNotBlank()) {
        SmartCacheManager.buildCacheKey(id, "high", "aac", "mp4")
    } else {
        streamUrl.orEmpty()
    }
    val localFile = DownloadStorage.resolvePlayableLocalFile(localFilePath)
    val uri = when {
        localFile != null -> Uri.fromFile(localFile)
        !streamUrl.isNullOrBlank() -> Uri.parse(streamUrl)
        else -> null
    }
    val metadataBuilder = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artist)
        .setAlbumTitle(album)
        .setDurationMs(durationMs)
        .setIsBrowsable(false)
        .setIsPlayable(true)
        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
    if (coverUrl.isNotBlank()) {
        metadataBuilder.setArtworkUri(Uri.parse(coverUrl))
    }
    metadataBuilder.setExtras(Bundle().apply {
        putString("custom_cache_key", customKey)
        putFloat("loudness_lufs", -14.0f)
        putFloat("album_loudness_lufs", -14.0f)
        putFloat("true_peak_dbtp", -0.5f)
    })

    val itemBuilder = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(metadataBuilder.build())
        .setCustomCacheKey(customKey)

    if (uri != null) {
        itemBuilder.setUri(uri)
        itemBuilder.setRequestMetadata(
            MediaItem.RequestMetadata.Builder()
                .setMediaUri(uri)
                .setExtras(Bundle().apply { putString("custom_cache_key", customKey) })
                .build()
        )
    }
    return itemBuilder.build()
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun Track.toMediaItem(): MediaItem {
    val durationMs = durationSeconds.coerceAtLeast(0) * 1000L
    val customKey = if (id.isNotBlank()) {
        SmartCacheManager.buildCacheKey(id, "high", "aac", "mp4")
    } else {
        streamUrl.orEmpty()
    }
    val uri = if (!streamUrl.isNullOrBlank()) Uri.parse(streamUrl) else null
    val metadataBuilder = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artist)
        .setAlbumTitle(album)
        .setDurationMs(durationMs)
        .setIsBrowsable(false)
        .setIsPlayable(true)
        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
    if (coverUrl.isNotBlank()) {
        metadataBuilder.setArtworkUri(Uri.parse(coverUrl))
    }
    metadataBuilder.setExtras(Bundle().apply {
        putString("custom_cache_key", customKey)
        putFloat("loudness_lufs", -14.0f)
        putFloat("album_loudness_lufs", -14.0f)
        putFloat("true_peak_dbtp", -0.5f)
    })

    val itemBuilder = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(metadataBuilder.build())
        .setCustomCacheKey(customKey)

    if (uri != null) {
        itemBuilder.setUri(uri)
        itemBuilder.setRequestMetadata(
            MediaItem.RequestMetadata.Builder()
                .setMediaUri(uri)
                .setExtras(Bundle().apply { putString("custom_cache_key", customKey) })
                .build()
        )
    }
    return itemBuilder.build()
}

/** A newly selected item always wins over an old queue saved when the service was stopped. */
internal fun shouldRestorePersistedPlayback(mediaItemCount: Int): Boolean =
    mediaItemCount == 0 && !PlaybackConnection.activePlaybackRequested

private data class PersistedPlaybackState(
    val items: List<PersistedMediaItem> = emptyList(),
    val currentIndex: Int = 0,
    val positionMs: Long = 0L,
    val savedAt: Long = 0L,
)

private data class PersistedMediaItem(
    val id: String = "",
    val uri: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val artworkUri: String = "",
    val durationMs: Long = 0L,
)

/** Same-process bridge used by the UI to control the player owned by the service. */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
object PlaybackConnection {
    @Volatile
    var activePlaybackRequested: Boolean = false
    @Volatile
    var activePlaybackTrackId: String? = null

    private val _player = MutableStateFlow<ExoPlayer?>(null)
    val player = _player.asStateFlow()

    private val _currentModifier = MutableStateFlow(com.stavemusic.player.audio.ModifierPreset.ORIGINAL)
    val currentModifier = _currentModifier.asStateFlow()

    @Volatile
    private var activeServiceRef: java.lang.ref.WeakReference<MusicPlaybackService>? = null

    @Volatile
    internal var pendingEqualizerState: EqualizerUiState? = null

    fun applyEqualizerState(state: EqualizerUiState) {
        pendingEqualizerState = state
        val service = activeServiceRef?.get() ?: return
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            service.applyEqualizerState(state)
        } else {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                service.applyEqualizerState(state)
            }
        }
    }

    fun setModifierPreset(preset: com.stavemusic.player.audio.ModifierPreset) {
        _currentModifier.value = preset
        val s = activeServiceRef?.get()
        if (s != null) {
            s.applyModifierPreset(preset)
        } else {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                _player.value?.playbackParameters = preset.toPlaybackParameters()
            } else {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    _player.value?.playbackParameters = preset.toPlaybackParameters()
                }
            }
        }
    }

    internal fun notifyModifierChanged(preset: com.stavemusic.player.audio.ModifierPreset) {
        _currentModifier.value = preset
    }

    internal fun attachService(service: MusicPlaybackService) {
        activeServiceRef = java.lang.ref.WeakReference(service)
    }

    internal fun detachService(service: MusicPlaybackService) {
        if (activeServiceRef?.get() === service) {
            activeServiceRef = null
        }
    }

    fun currentPlayer(): ExoPlayer? = _player.value

    @Synchronized
    fun obtain(context: Context): ExoPlayer {
        _player.value?.let { return it }

        val isCellular = AdaptiveLoadControlBuilder.isCellularConnection(context)
        val loadControl = AdaptiveLoadControlBuilder.build(isCellular)

        val httpDataSourceFactory = OkHttpDataSource.Factory(NetworkClient.playbackOkHttpClient)
        val upstreamDataSourceFactory = DefaultDataSource.Factory(
            context.applicationContext,
            httpDataSourceFactory,
        )
        val cachedDataSourceFactory = SmartCacheManager.createCacheDataSourceFactory(
            context = context.applicationContext,
            upstreamFactory = upstreamDataSourceFactory,
        )
        val sonoraDataSourceFactory = StaveDataSourceFactory(cachedDataSourceFactory)
        val mediaSourceFactory = DefaultMediaSourceFactory(context.applicationContext)
            .setDataSourceFactory(sonoraDataSourceFactory)

        val renderersFactory = object : androidx.media3.exoplayer.DefaultRenderersFactory(context.applicationContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): androidx.media3.exoplayer.audio.AudioSink {
                val audioTrackBufferSizeProvider = androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider.Builder()
                    .setMinPcmBufferDurationUs(250_000)
                    .setMaxPcmBufferDurationUs(750_000)
                    .setPcmBufferMultiplicationFactor(4)
                    .build()
                return androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(LoudnessLimiterManager.createAudioProcessor()))
                    .setEnableFloatOutput(true)
                    .setAudioTrackBufferSizeProvider(audioTrackBufferSizeProvider)
                    .build()
            }
        }.setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)

        LoudnessLimiterManager.initialize(context.applicationContext)
        AudioRouteManager.initialize(context.applicationContext)
        SpatialAudioManager.initialize(context.applicationContext)

        val exo = ExoPlayer.Builder(context.applicationContext)
            .setRenderersFactory(renderersFactory)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setSpatializationBehavior(C.SPATIALIZATION_BEHAVIOR_AUTO)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()

        exo.setWakeMode(C.WAKE_MODE_NETWORK)
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .setAudioOffloadPreferences(
                androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(
                        androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
                    )
                    .setIsGaplessSupportRequired(true)
                    .build()
            )
            .build()
        exo.pauseAtEndOfMediaItems = false

        exo.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val extras = mediaItem?.mediaMetadata?.extras
                val lufs = if (extras?.containsKey("loudness_lufs") == true) extras.getFloat("loudness_lufs") else null
                val albumLufs = if (extras?.containsKey("album_loudness_lufs") == true) extras.getFloat("album_loudness_lufs") else null
                val truePeak = if (extras?.containsKey("true_peak_dbtp") == true) extras.getFloat("true_peak_dbtp") else null
                LoudnessLimiterManager.onTrackChanged(lufs, albumLufs, truePeak)
            }
        })

        _player.value = exo
        return exo
    }

    @Synchronized
    fun stopAndClearAll(context: Context? = null) {
        val p = _player.value
        if (p != null) {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                runCatching {
                    // Sequenza corretta Media3: pause -> clearMediaItems -> stop
                    p.pause()
                    p.clearMediaItems()
                    p.stop()
                }
            } else {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    runCatching {
                        p.pause()
                        p.clearMediaItems()
                        p.stop()
                    }
                }
            }
        }
        activePlaybackRequested = false
        activePlaybackTrackId = null
        context?.applicationContext?.let { ctx ->
            runCatching {
                ctx.getSharedPreferences(MusicPlaybackService.PLAYBACK_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .remove(MusicPlaybackService.PLAYBACK_STATE_KEY)
                    .commit()
            }
        }
    }

    internal fun attach(player: ExoPlayer) {
        _player.value = player
    }

    @Synchronized
    internal fun detach(player: ExoPlayer) {
        if (_player.value === player) {
            runCatching {
                player.pause()
                player.clearMediaItems()
                player.stop()
            }
            _player.value = null
        }
    }
}
