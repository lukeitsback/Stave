package com.stavemusic.player.library

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.stavemusic.player.account.AuthManager
import com.stavemusic.player.data.LibrarySnapshot
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.Album
import com.stavemusic.player.model.Artist
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.UserProfile
import com.stavemusic.player.util.appGson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class UserLibraryCoordinator(
    private val scope: CoroutineScope,
    private val prefsProvider: () -> SharedPreferences?,
    private val libraryStoreProvider: () -> LibraryStore?,
    private val onNotificationMessage: (String) -> Unit = {},
    private val onTrackLikeStateChangedInPlayer: (trackId: String, isLiked: Boolean) -> Unit = { _, _ -> },
    private val onAllTracksUpdated: (List<Track>) -> Unit = {},
) {
    private val gson = appGson

    private val _userProfile = MutableStateFlow(UserProfile())
    val userProfile: StateFlow<UserProfile> = _userProfile.asStateFlow()

    private val _likedTracksList = MutableStateFlow<List<Track>>(emptyList())
    val likedTracksList: StateFlow<List<Track>> = _likedTracksList.asStateFlow()

    private val _likedTrackIds = MutableStateFlow<Set<String>>(emptySet())
    val likedTrackIds: StateFlow<Set<String>> = _likedTrackIds.asStateFlow()

    private val _userPlaylists = MutableStateFlow<List<Playlist>>(emptyList())
    val userPlaylists: StateFlow<List<Playlist>> = _userPlaylists.asStateFlow()

    private val _savedAlbums = MutableStateFlow<List<Album>>(emptyList())
    val savedAlbums: StateFlow<List<Album>> = _savedAlbums.asStateFlow()
    private val savedAlbumsLock = Any()
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val savedAlbumsDbDispatcher = com.stavemusic.player.core.dispatchers.StaveDispatchers.Database.limitedParallelism(1)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val defaultLikeDbDispatcher = com.stavemusic.player.core.dispatchers.StaveDispatchers.Database.limitedParallelism(1)
    @Volatile
    internal var likeDbDispatcherForTesting: kotlinx.coroutines.CoroutineDispatcher? = null
    @Volatile
    internal var mainDispatcherForTesting: kotlinx.coroutines.CoroutineDispatcher? = null
    @Volatile
    internal var ioDispatcherForTesting: kotlinx.coroutines.CoroutineDispatcher? = null

    private fun likeDbDispatcher(): kotlinx.coroutines.CoroutineDispatcher =
        likeDbDispatcherForTesting ?: defaultLikeDbDispatcher

    private fun mainDispatcher(): kotlinx.coroutines.CoroutineDispatcher =
        mainDispatcherForTesting ?: Dispatchers.Main.immediate

    private fun ioDispatcher(): kotlinx.coroutines.CoroutineDispatcher =
        ioDispatcherForTesting ?: Dispatchers.IO

    private data class PendingLikeOp(
        val gen: Long,
        val isLiked: Boolean,
        val track: Track?,
    )
    private val likeMutationGen = AtomicLong(0L)
    private val pendingLikeOps = java.util.concurrent.ConcurrentHashMap<String, PendingLikeOp>()

    private val _followedArtists = MutableStateFlow<List<Artist>>(emptyList())
    val followedArtists: StateFlow<List<Artist>> = _followedArtists.asStateFlow()

    private val _isLibraryRefreshing = MutableStateFlow(false)
    val isLibraryRefreshing: StateFlow<Boolean> = _isLibraryRefreshing.asStateFlow()

    private val _mediaStoreItems = MutableStateFlow<List<OnDeviceAudioItem>>(emptyList())

    private val _onDeviceTracks = MutableStateFlow<List<OnDeviceAudioItem>>(emptyList())
    val onDeviceTracks: StateFlow<List<OnDeviceAudioItem>> = _onDeviceTracks.asStateFlow()

    private val _isScanningOnDevice = MutableStateFlow(false)
    val isScanningOnDevice: StateFlow<Boolean> = _isScanningOnDevice.asStateFlow()

    @Volatile
    private var onDeviceAppContext: Context? = null

    private val onDeviceMutex = Mutex()
    private val onDeviceScanGeneration = AtomicLong(0L)
    private val onDeviceMergeGeneration = AtomicLong(0L)
    private val activeOnDeviceScans = AtomicInteger(0)

    private var roomObserverJob: kotlinx.coroutines.Job? = null

    private suspend fun mergeAndPublishOnDeviceTracks(
        mediaStoreSnapshot: List<OnDeviceAudioItem>,
        ctx: Context?,
    ) {
        val safTracksSnapshot = _userPlaylists.value
            .firstOrNull { it.id == LOCAL_AUDIO_PLAYLIST_ID }
            ?.tracks
            .orEmpty()
        val safItems = buildSafItems(safTracksSnapshot)
        val merged = mergeOnDeviceTracks(
            mediaStoreItems = mediaStoreSnapshot,
            safItems = safItems,
            hashProvider = { item -> ctx?.let { computeSha256(it, item) } },
        )
        _onDeviceTracks.value = merged
    }

    private fun recomputeOnDeviceTracks() {
        val mergeGen = onDeviceMergeGeneration.incrementAndGet()
        val ctx = onDeviceAppContext
        scope.launch(Dispatchers.IO) {
            onDeviceMutex.withLock {
                if (mergeGen != onDeviceMergeGeneration.get()) return@withLock
                mergeAndPublishOnDeviceTracks(
                    mediaStoreSnapshot = _mediaStoreItems.value,
                    ctx = ctx,
                )
            }
        }
    }

    fun refreshOnDeviceAudio(context: Context) {
        val appContext = context.applicationContext
        onDeviceAppContext = appContext
        val scanGen = onDeviceScanGeneration.incrementAndGet()
        activeOnDeviceScans.incrementAndGet()
        _isScanningOnDevice.value = true
        scope.launch(Dispatchers.IO) {
            try {
                onDeviceMutex.withLock {
                    if (scanGen != onDeviceScanGeneration.get()) return@withLock
                    val scanned = if (hasAudioReadPermission(appContext)) {
                        scanMediaStore(appContext)
                    } else {
                        emptyList()
                    }
                    if (scanGen != onDeviceScanGeneration.get()) return@withLock
                    _mediaStoreItems.value = scanned
                    mergeAndPublishOnDeviceTracks(
                        mediaStoreSnapshot = scanned,
                        ctx = appContext,
                    )
                }
            } finally {
                if (activeOnDeviceScans.decrementAndGet() <= 0) {
                    _isScanningOnDevice.value = false
                }
            }
        }
    }

    fun startObservingRoomDatabase(repository: com.stavemusic.player.data.LibraryRepository) {
        roomObserverJob?.cancel()
        roomObserverJob = scope.launch(com.stavemusic.player.core.dispatchers.StaveDispatchers.Database) {
            launch {
                repository.likedTracksFlow.collect { tracks ->
                    withContext(Dispatchers.Main.immediate) {
                        val merged = overlayPendingLikes(tracks)
                        _likedTracksList.value = merged
                        _likedTrackIds.value = merged.map { it.id }.toSet()
                    }
                }
            }
            launch {
                repository.userPlaylistsFlow.collect { playlists ->
                    val mapped = playlists.map { pl ->
                        if (pl.id == "user_local_audio_playlist") pl.copy(id = LOCAL_AUDIO_PLAYLIST_ID) else pl
                    }
                    withContext(Dispatchers.Main.immediate) {
                        _userPlaylists.value = mapped
                    }
                    recomputeOnDeviceTracks()
                }
            }
            launch {
                repository.savedAlbumsFlow.collect { albums ->
                    withContext(Dispatchers.Main.immediate) {
                        synchronized(savedAlbumsLock) {
                            _savedAlbums.value = albums
                        }
                    }
                }
            }
            launch {
                repository.followedArtistsFlow.collect { artists ->
                    withContext(Dispatchers.Main.immediate) {
                        _followedArtists.value = artists
                    }
                }
            }
        }
    }

    internal fun overlayPendingLikes(base: List<Track>): List<Track> {
        if (pendingLikeOps.isEmpty()) return base
        val snapshotOps = pendingLikeOps.entries.toList()
        val result = base.filterNot { track ->
            val op = snapshotOps.firstOrNull { it.key == track.id }?.value
            op != null && !op.isLiked
        }.toMutableList()
        val existingIds = result.mapTo(HashSet()) { it.id }
        val toPrepend = snapshotOps
            .filter { (key, op) -> op.isLiked && op.track != null && key !in existingIds }
            .sortedByDescending { (_, op) -> op.gen }
            .mapNotNull { (_, op) -> op.track?.copy(isLiked = true) }
        if (toPrepend.isNotEmpty()) {
            result.addAll(0, toPrepend)
        }
        return result
    }

    fun isLiked(trackId: String): Boolean = _likedTrackIds.value.contains(trackId)
    fun toggleLike(track: Track) = toggleLike(track.id) { track }

    fun toggleLike(trackId: String, resolveFallbackTrack: (String) -> Track?) {
        try {
            val currentSet = HashSet(_likedTrackIds.value)
            val currentList = ArrayList(_likedTracksList.value)
            val existingTrack = currentList.firstOrNull { it.id == trackId }

            if (currentSet.contains(trackId)) {
                currentSet.remove(trackId)
                currentList.removeAll { it.id == trackId }
                onTrackLikeStateChangedInPlayer(trackId, false)
            } else {
                currentSet.add(trackId)
                val trackObj = existingTrack ?: resolveFallbackTrack(trackId)
                val likedVersion = trackObj?.copy(isLiked = true) ?: Track(id = trackId, title = "", artist = "", isLiked = true)
                if (currentList.none { item -> item.id == trackId }) {
                    currentList.add(0, likedVersion)
                }
                onTrackLikeStateChangedInPlayer(trackId, true)
            }

            val isNowLiked = currentSet.contains(trackId)
            val trackForRepo = if (isNowLiked) {
                currentList.firstOrNull { it.id == trackId } ?: existingTrack ?: resolveFallbackTrack(trackId)
            } else {
                existingTrack ?: resolveFallbackTrack(trackId)?.takeIf { it.id == trackId }
            }
            val op = PendingLikeOp(
                gen = likeMutationGen.incrementAndGet(),
                isLiked = isNowLiked,
                track = trackForRepo,
            )
            pendingLikeOps[trackId] = op

            scope.launch(likeDbDispatcher()) {
                try {
                    runCatching {
                        val repo = libraryStoreProvider()?.repository
                        if (isNowLiked) {
                            if (trackForRepo != null) {
                                repo?.setTrackLiked(trackForRepo, true)
                            } else {
                                repo?.setTrackLiked(trackId, true)
                            }
                        } else {
                            repo?.setTrackLiked(trackId, false)
                        }
                    }.onFailure { error ->
                        AppDiagnostics.log("library", "Errore salvataggio preferito $trackId", error)
                    }
                } finally {
                    pendingLikeOps.remove(trackId, op)
                }
            }

            _likedTrackIds.value = HashSet(currentSet)
            val updatedList = ArrayList(currentList)
            _likedTracksList.value = updatedList
            saveLikedTracksToStorage(updatedList)
            AppDiagnostics.log("library", "Track $trackId like toggled. Total: ${currentSet.size}")
        } catch (e: Exception) {
            Log.e("UserLibraryCoordinator", "Error in toggleLike: ${e.message}")
        }
    }

    fun createPlaylist(title: String, description: String = "", isPublic: Boolean = true) {
        try {
            val newPlaylist = Playlist(
                id = UUID.randomUUID().toString(),
                title = title,
                coverUrl = "https://images.unsplash.com/photo-1511671782779-c97d3d27a1d4?w=600&q=80",
                trackCount = 0,
                description = description,
                isPublic = isPublic,
                tracks = emptyList(),
            )
            val currentList = ArrayList(_userPlaylists.value)
            currentList.add(0, newPlaylist)
            _userPlaylists.value = currentList
            scope.launch(com.stavemusic.player.core.dispatchers.StaveDispatchers.Database) {
                runCatching {
                    libraryStoreProvider()?.repository?.createPlaylist(
                        title = newPlaylist.title,
                        description = newPlaylist.description,
                        coverUrl = newPlaylist.coverUrl,
                        isPublic = newPlaylist.isPublic,
                        id = newPlaylist.id,
                    )
                }
            }
            saveUserPlaylistsToStorage(currentList)
            AppDiagnostics.log("library", "Created playlist: ${newPlaylist.title} (isPublic=$isPublic)")
        } catch (e: Exception) {
            Log.e("UserLibraryCoordinator", "Error creating playlist: ${e.message}")
        }
    }

    fun togglePlaylistPrivacy(playlistId: String) {
        try {
            val currentList = _userPlaylists.value.map { playlist ->
                if (playlist.id == playlistId) {
                    playlist.copy(isPublic = !playlist.isPublic)
                } else {
                    playlist
                }
            }
            _userPlaylists.value = currentList
            val updated = currentList.firstOrNull { it.id == playlistId }
            if (updated != null) {
                scope.launch(com.stavemusic.player.core.dispatchers.StaveDispatchers.Database) {
                    runCatching {
                        libraryStoreProvider()?.repository?.setPlaylistPrivacy(playlistId, updated.isPublic)
                    }
                }
            }
            saveUserPlaylistsToStorage(currentList)
            AppDiagnostics.log("library", "Toggled privacy for playlist $playlistId")
        } catch (e: Exception) {
            Log.e("UserLibraryCoordinator", "Error toggling playlist privacy: ${e.message}")
        }
    }

    fun importCuratedPlaylist(playlist: Playlist) {
        try {
            val newPlaylist = Playlist(
                id = UUID.randomUUID().toString(),
                title = playlist.title,
                description = playlist.description.ifBlank { "Salvata da Stave" },
                coverUrl = playlist.coverUrl,
                customCoverUrl = playlist.customCoverUrl,
                trackCount = playlist.tracks.size,
                tracks = playlist.tracks,
            )
            val currentList = ArrayList(_userPlaylists.value)
            val existingIndex = currentList.indexOfFirst { it.title.equals(playlist.title, ignoreCase = true) }
            val finalPlaylist = if (existingIndex != -1) {
                newPlaylist.copy(id = currentList[existingIndex].id).also {
                    currentList[existingIndex] = it
                }
            } else {
                newPlaylist.also { currentList.add(0, it) }
            }
            _userPlaylists.value = currentList
            scope.launch(com.stavemusic.player.core.dispatchers.StaveDispatchers.Database) {
                runCatching {
                    libraryStoreProvider()?.repository?.createPlaylist(
                        title = finalPlaylist.title,
                        description = finalPlaylist.description,
                        coverUrl = finalPlaylist.coverUrl,
                        customCoverUrl = finalPlaylist.customCoverUrl,
                        isPublic = finalPlaylist.isPublic,
                        initialTracks = finalPlaylist.tracks,
                        id = finalPlaylist.id,
                    )
                }
            }
            saveUserPlaylistsToStorage(currentList)
            AppDiagnostics.log("library", "Imported curated playlist: ${finalPlaylist.title} with ${finalPlaylist.tracks.size} tracks")
        } catch (e: Exception) {
            Log.e("UserLibraryCoordinator", "Error importing curated playlist: ${e.message}")
        }
    }

    fun deletePlaylist(playlistId: String) {
        val currentList = ArrayList(_userPlaylists.value)
        currentList.removeAll { it.id == playlistId }
        _userPlaylists.value = currentList
        scope.launch(com.stavemusic.player.core.dispatchers.StaveDispatchers.Database) {
            runCatching {
                libraryStoreProvider()?.repository?.deletePlaylist(playlistId)
            }
        }
        saveUserPlaylistsToStorage(currentList)
    }

    fun addTrackToPlaylist(playlistId: String, track: Track) {
        try {
            val currentList = ArrayList(_userPlaylists.value)
            val index = currentList.indexOfFirst { it.id == playlistId }
            if (index != -1) {
                val targetPlaylist = currentList[index]
                val existingTracks = ArrayList(targetPlaylist.tracks)
                if (existingTracks.none { it.id == track.id }) {
                    existingTracks.add(track)
                    val cover = if (existingTracks.isNotEmpty()) existingTracks[0].coverUrl else targetPlaylist.coverUrl
                    val now = System.currentTimeMillis()
                    val updatedPlaylist = targetPlaylist.copy(
                        tracks = existingTracks,
                        trackCount = existingTracks.size,
                        coverUrl = cover,
                        updatedAt = now,
                    )
                    currentList[index] = updatedPlaylist
                    _userPlaylists.value = currentList
                    scope.launch(com.stavemusic.player.core.dispatchers.StaveDispatchers.Database) {
                        runCatching {
                            libraryStoreProvider()?.repository?.addTrackToPlaylist(playlistId, track)
                        }
                    }
                    saveUserPlaylistsToStorage(currentList)
                    AppDiagnostics.log("library", "Added ${track.title} to playlist ${targetPlaylist.title}")
                }
            }
        } catch (e: Exception) {
            Log.e("UserLibraryCoordinator", "Error adding to playlist: ${e.message}")
        }
    }

    fun addTracksToPlaylist(playlistId: String, tracks: List<Track>) {
        if (tracks.isEmpty()) return
        try {
            val currentList = ArrayList(_userPlaylists.value)
            val index = currentList.indexOfFirst { it.id == playlistId }
            if (index != -1) {
                val targetPlaylist = currentList[index]
                val now = System.currentTimeMillis()
                val existingTracks = ArrayList(targetPlaylist.tracks)
                val existingIds = existingTracks.map { it.id }.toSet()
                val newTracks = tracks.filterNot { it.id in existingIds }
                if (newTracks.isEmpty()) return
                existingTracks.addAll(newTracks)
                val cover = if (existingTracks.isNotEmpty()) existingTracks[0].coverUrl else targetPlaylist.coverUrl
                val updatedPlaylist = targetPlaylist.copy(
                    tracks = existingTracks,
                    trackCount = existingTracks.size,
                    coverUrl = cover,
                    updatedAt = now,
                )
                currentList[index] = updatedPlaylist
                _userPlaylists.value = currentList
                scope.launch(com.stavemusic.player.core.dispatchers.StaveDispatchers.Database) {
                    runCatching {
                        libraryStoreProvider()?.repository?.addTracksToPlaylist(playlistId, newTracks)
                    }
                }
                saveUserPlaylistsToStorage(currentList)
                AppDiagnostics.log("library", "Aggiunti ${newTracks.size} brani a playlist ${targetPlaylist.title}")
            }
        } catch (e: Exception) {
            Log.e("UserLibraryCoordinator", "Error adding tracks to playlist: ${e.message}")
        }
    }

    fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        val currentList = ArrayList(_userPlaylists.value)
        val index = currentList.indexOfFirst { it.id == playlistId }
        if (index != -1) {
            val targetPlaylist = currentList[index]
            val updatedTracks = targetPlaylist.tracks.filterNot { it.id == trackId }
            val updatedPlaylist = targetPlaylist.copy(
                tracks = updatedTracks,
                trackCount = updatedTracks.size,
                coverUrl = updatedTracks.firstOrNull()?.coverUrl ?: targetPlaylist.coverUrl,
                updatedAt = System.currentTimeMillis(),
            )
            currentList[index] = updatedPlaylist
            _userPlaylists.value = currentList
            scope.launch(com.stavemusic.player.core.dispatchers.StaveDispatchers.Database) {
                runCatching {
                    libraryStoreProvider()?.repository?.removeTrackFromPlaylist(playlistId, trackId)
                }
            }
            saveUserPlaylistsToStorage(currentList)
        }
    }

    fun renamePlaylist(playlistId: String, requestedName: String) {
        val name = requestedName.trim()
        if (name.isBlank()) {
            onNotificationMessage("Il nome della playlist non può essere vuoto.")
            return
        }
        val currentList = ArrayList(_userPlaylists.value)
        val index = currentList.indexOfFirst { it.id == playlistId }
        if (index != -1) {
            val trimmedName = name.take(60)
            currentList[index] = currentList[index].copy(title = trimmedName)
            _userPlaylists.value = currentList
            scope.launch(com.stavemusic.player.core.dispatchers.StaveDispatchers.Database) {
                runCatching {
                    libraryStoreProvider()?.repository?.updatePlaylistMetadata(playlistId, title = trimmedName)
                }
            }
            saveUserPlaylistsToStorage(currentList)
            onNotificationMessage("Playlist rinominata.")
        }
    }

    fun duplicatePlaylist(playlistId: String) {
        val target = _userPlaylists.value.find { it.id == playlistId } ?: return
        val duplicate = Playlist(
            id = UUID.randomUUID().toString(),
            title = "${target.title} (Copia)",
            description = target.description,
            coverUrl = target.coverUrl,
            trackCount = target.trackCount,
            tracks = ArrayList(target.tracks),
            customCoverUrl = null,
        )
        val currentList = ArrayList(_userPlaylists.value)
        val index = currentList.indexOfFirst { it.id == playlistId }
        if (index != -1) {
            currentList.add(index + 1, duplicate)
        } else {
            currentList.add(0, duplicate)
        }
        _userPlaylists.value = currentList
        scope.launch(com.stavemusic.player.core.dispatchers.StaveDispatchers.Database) {
            runCatching {
                libraryStoreProvider()?.repository?.createPlaylist(
                    title = duplicate.title,
                    description = duplicate.description,
                    coverUrl = duplicate.coverUrl,
                    customCoverUrl = duplicate.customCoverUrl,
                    isPublic = duplicate.isPublic,
                    initialTracks = duplicate.tracks,
                    id = duplicate.id,
                )
            }
        }
        saveUserPlaylistsToStorage(currentList)
        AppDiagnostics.log("library", "Duplicated playlist: ${duplicate.title}")
    }

    fun resetPlaylistCustomCover(playlistId: String) {
        val currentList = ArrayList(_userPlaylists.value)
        val index = currentList.indexOfFirst { it.id == playlistId }
        if (index != -1) {
            val customCover = currentList[index].customCoverUrl
            currentList[index] = currentList[index].copy(customCoverUrl = null)
            _userPlaylists.value = currentList
            saveUserPlaylistsToStorage(currentList)
            customCover?.let { url ->
                runCatching {
                    val file = File(Uri.parse(url).path ?: "")
                    if (file.exists()) file.delete()
                }
            }
            onNotificationMessage("Copertina automatica ripristinata.")
        }
    }

    fun reorderPlaylistTracks(playlistId: String, fromIndex: Int, toIndex: Int) {
        val currentList = ArrayList(_userPlaylists.value)
        val index = currentList.indexOfFirst { it.id == playlistId }
        if (index != -1) {
            val targetPlaylist = currentList[index]
            val tracks = ArrayList(targetPlaylist.tracks)
            if (fromIndex in tracks.indices && toIndex in tracks.indices && fromIndex != toIndex) {
                val moved = tracks.removeAt(fromIndex)
                tracks.add(toIndex, moved)
                val updatedPlaylist = targetPlaylist.copy(
                    tracks = tracks,
                    trackCount = tracks.size,
                    coverUrl = tracks.firstOrNull()?.coverUrl ?: targetPlaylist.coverUrl,
                    updatedAt = System.currentTimeMillis(),
                )
                currentList[index] = updatedPlaylist
                _userPlaylists.value = currentList
                saveUserPlaylistsToStorage(currentList)
                // Persistenza Room: replacePlaylistTracks salva con position=index
                scope.launch(com.stavemusic.player.core.dispatchers.StaveDispatchers.Database) {
                    runCatching {
                        libraryStoreProvider()?.repository?.reorderPlaylistTracks(playlistId, tracks)
                    }
                }
            }
        }
    }

    private fun matchesSavedAlbum(a: Album, b: Album): Boolean =
        (a.id.isNotBlank() && a.id == b.id) ||
            (a.title.equals(b.title, ignoreCase = true) && a.artist.equals(b.artist, ignoreCase = true))

    private fun isSyntheticAlbumId(id: String): Boolean =
        id.isBlank() ||
            id == "saved" ||
            id.startsWith("album_") ||
            id.startsWith("dl_album_") ||
            id.startsWith("single_")

    private fun normalizeAlbumId(album: Album): Album =
        if (album.id.isNotBlank()) {
            album
        } else {
            album.copy(
                id = "album_${album.title.trim().lowercase().hashCode()}_${album.artist.trim().lowercase().hashCode()}"
            )
        }

    fun toggleSavedAlbum(album: Album) {
        val updatedList: List<Album>
        val albumToSave: Album?
        val idsToDelete: List<String>
        synchronized(savedAlbumsLock) {
            val current = ArrayList(_savedAlbums.value)
            val index = current.indexOfFirst { matchesSavedAlbum(it, album) }
            if (index >= 0) {
                val removed = current.removeAt(index)
                albumToSave = null
                idsToDelete = listOf(removed.id, album.id).filter { it.isNotBlank() }.distinct()
            } else {
                val normalized = normalizeAlbumId(album)
                current.add(0, normalized)
                albumToSave = normalized
                idsToDelete = emptyList()
            }
            _savedAlbums.value = current
            updatedList = current
        }
        scope.launch(savedAlbumsDbDispatcher) {
            runCatching {
                val repo = libraryStoreProvider()?.repository ?: return@runCatching
                if (albumToSave != null) {
                    repo.setAlbumSaved(albumToSave, true)
                } else if (idsToDelete.isNotEmpty()) {
                    repo.removeSavedAlbums(idsToDelete)
                }
            }.onFailure { err ->
                AppDiagnostics.log("library", "Errore salvataggio album in Room", err)
            }
        }
        saveSavedAlbumsToStorage(updatedList)
    }

    fun saveAlbum(album: Album) {
        val updatedList: List<Album>
        val toSave: Album
        synchronized(savedAlbumsLock) {
            val current = ArrayList(_savedAlbums.value)
            if (current.any { matchesSavedAlbum(it, album) }) return
            toSave = normalizeAlbumId(album)
            current.add(0, toSave)
            _savedAlbums.value = current
            updatedList = current
        }
        scope.launch(savedAlbumsDbDispatcher) {
            runCatching {
                libraryStoreProvider()?.repository?.setAlbumSaved(toSave, true)
            }.onFailure { err ->
                AppDiagnostics.log("library", "Errore salvataggio album in Room", err)
            }
        }
        saveSavedAlbumsToStorage(updatedList)
    }

    fun updateSavedAlbum(album: Album) {
        val previousId: String
        val merged: Album
        val updatedList: List<Album>
        synchronized(savedAlbumsLock) {
            val current = ArrayList(_savedAlbums.value)
            val index = current.indexOfFirst { matchesSavedAlbum(it, album) }
            if (index < 0) return
            val existing = current[index]
            previousId = existing.id
            val resolvedId = when {
                !isSyntheticAlbumId(album.id) -> album.id
                !isSyntheticAlbumId(existing.id) -> existing.id
                else -> normalizeAlbumId(existing).id
            }
            merged = existing.copy(
                id = resolvedId,
                title = album.title.ifBlank { existing.title },
                artist = album.artist.ifBlank { existing.artist },
                coverUrl = album.coverUrl.ifBlank { existing.coverUrl },
                releaseYear = album.releaseYear.ifBlank { existing.releaseYear },
                recordType = album.recordType.ifBlank { existing.recordType },
                tracks = album.tracks.ifEmpty { existing.tracks },
            )
            current[index] = merged
            _savedAlbums.value = current
            updatedList = current
        }
        scope.launch(savedAlbumsDbDispatcher) {
            runCatching {
                libraryStoreProvider()?.repository?.updateSavedAlbum(
                    previousId = previousId,
                    updated = merged,
                )
            }.onFailure { err ->
                AppDiagnostics.log("library", "Errore aggiornamento album salvato in Room", err)
            }
        }
        saveSavedAlbumsToStorage(updatedList)
    }

    fun toggleFollowArtist(artist: Artist) {
        val current = ArrayList(_followedArtists.value)
        val index = current.indexOfFirst {
            (it.id.isNotBlank() && it.id == artist.id) || it.name.equals(artist.name, ignoreCase = true)
        }
        val isNowFollowed = index < 0
        if (index >= 0) {
            current.removeAt(index)
        } else {
            current.add(0, artist)
        }
        _followedArtists.value = current
        scope.launch(com.stavemusic.player.core.dispatchers.StaveDispatchers.Database) {
            runCatching {
                libraryStoreProvider()?.repository?.setArtistFollowed(artist, isNowFollowed)
            }
        }
        saveFollowedArtistsToStorage(current)
    }

    fun isAlbumSaved(album: Album): Boolean = synchronized(savedAlbumsLock) {
        _savedAlbums.value.any { matchesSavedAlbum(it, album) }
    }

    fun isArtistFollowed(artist: Artist): Boolean = _followedArtists.value.any {
        (it.id.isNotBlank() && it.id == artist.id) || it.name.equals(artist.name, ignoreCase = true)
    }

    fun refreshLibrary(
        onDownloadedTracksRefresh: (List<Track>) -> Unit = {},
        onRecentlyPlayedRefresh: (List<Track>) -> Unit = {},
    ) {
        if (_isLibraryRefreshing.value) return
        _isLibraryRefreshing.value = true
        scope.launch(Dispatchers.IO) {
            try {
                // Carica istantaneamente i dati dal database Room locale
                val initialSnapshot = runCatching {
                    libraryStoreProvider()?.loadSnapshotForRefresh()
                }.getOrNull()

                if (initialSnapshot != null) {
                    withContext(Dispatchers.Main.immediate) {
                        val mergedLikes = overlayPendingLikes(initialSnapshot.likedTracks)
                        _userProfile.value = initialSnapshot.profile
                        _likedTracksList.value = mergedLikes
                        _likedTrackIds.value = mergedLikes.map { it.id }.toSet()
                        onDownloadedTracksRefresh(initialSnapshot.downloadedTracks)
                        _userPlaylists.value = initialSnapshot.playlists
                        synchronized(savedAlbumsLock) {
                            _savedAlbums.value = initialSnapshot.savedAlbums
                        }
                        _followedArtists.value = initialSnapshot.followedArtists
                        onRecentlyPlayedRefresh(initialSnapshot.recentlyPlayedTracks)
                    }
                } else {
                    loadFromStorage()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (error: Exception) {
                AppDiagnostics.log("library", "Aggiornamento libreria fallito", error)
                withContext(Dispatchers.Main.immediate) {
                    onNotificationMessage("Impossibile aggiornare la libreria.")
                }
            } finally {
                _isLibraryRefreshing.value = false
            }
        }
    }

    fun updateUserProfile(name: String, avatarUrl: String, bio: String = "") {
        _userProfile.value = _userProfile.value.copy(name = name, avatarUrl = avatarUrl, bio = bio)
        saveUserProfileToStorage(_userProfile.value)
    }

    fun updateUserProfile(name: String, avatarUrl: String) {
        updateUserProfile(name, avatarUrl, _userProfile.value.bio)
    }

    fun setPlaylistCustomCover(context: Context, playlistId: String, uri: Uri) {
        val appContext = context.applicationContext
        scope.launch(Dispatchers.IO) {
            try {
                val coversDir = File(appContext.filesDir, "playlist_covers").apply { mkdirs() }
                val safeId = playlistId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
                val targetFile = File(coversDir, "cover_${safeId}.jpg")
                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(targetFile).use { output -> input.copyTo(output) }
                } ?: error("Impossibile leggere l'immagine")

                val persistentUri = Uri.fromFile(targetFile).toString()
                withContext(Dispatchers.Main.immediate) {
                    val playlists = ArrayList(_userPlaylists.value)
                    val index = playlists.indexOfFirst { it.id == playlistId }
                    if (index >= 0) {
                        playlists[index] = playlists[index].copy(customCoverUrl = persistentUri)
                        _userPlaylists.value = playlists
                        saveUserPlaylistsToStorage(playlists)
                    }
                }
            } catch (e: Exception) {
                Log.e("UserLibraryCoordinator", "Error setting custom cover: ${e.message}")
            }
        }
    }

    fun importLocalAudioFiles(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val appContext = context.applicationContext
        scope.launch(Dispatchers.IO) {
            val resolver = appContext.contentResolver
            val audioDirectory = File(appContext.filesDir, "local_audio").apply { mkdirs() }
            val artworkDirectory = File(appContext.filesDir, "local_audio_artwork").apply { mkdirs() }

            // Elaborazione parallela concorrente per importazioni istantanee multi-file
            val imported = coroutineScope {
                uris.map { uri ->
                    async(Dispatchers.IO) {
                        runCatching {
                            val displayName = resolver.query(
                                uri,
                                arrayOf(OpenableColumns.DISPLAY_NAME),
                                null,
                                null,
                                null,
                            )?.use { cursor ->
                                if (cursor.moveToFirst()) cursor.getString(0) else null
                            }.orEmpty().ifBlank { "Brano locale" }

                            val rawExtension = displayName.substringAfterLast('.', "")
                                .lowercase()
                                .filter(Char::isLetterOrDigit)

                            // Verifica che il formato sia supportato nativamente da Android / ExoPlayer
                            if (rawExtension.isBlank() || rawExtension in REJECTED_NON_AUDIO_EXTENSIONS || rawExtension !in SUPPORTED_LOCAL_AUDIO_EXTENSIONS) {
                                AppDiagnostics.log("library", "File scartato perché non audio supportato: $displayName ($rawExtension)")
                                return@async null
                            }

                            // Controllo MIME type esplicito
                            val mimeType = resolver.getType(uri)?.lowercase()
                            if (mimeType != null && !mimeType.startsWith("audio/") && mimeType != "application/ogg") {
                                AppDiagnostics.log("library", "MIME type non audio scartato: $displayName ($mimeType)")
                                return@async null
                            }

                            val extension = rawExtension.take(8)
                            val stableId = LOCAL_AUDIO_TRACK_PREFIX + Integer.toUnsignedString(
                                "${uri}|$displayName".hashCode(),
                                16,
                            )
                            val audioFile = File(audioDirectory, "$stableId.$extension")
                            if (!audioFile.isFile || audioFile.length() == 0L) {
                                resolver.openInputStream(uri)?.use { input ->
                                    audioFile.outputStream().use { output ->
                                        input.copyTo(output, bufferSize = 64 * 1024)
                                    }
                                } ?: error("File non leggibile")
                            }

                            val retriever = MediaMetadataRetriever()
                            try {
                                retriever.setDataSource(audioFile.absolutePath)
                                val hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                                val durationMs = retriever
                                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                    ?.toLongOrNull() ?: 0L

                                // Se il file non ha stream audio o la durata è <= 0, non è un file musicale valido
                                if (hasAudio == null && durationMs <= 0L) {
                                    audioFile.delete()
                                    error("Il file non contiene una traccia audio valida")
                                }

                                val artworkFile = File(artworkDirectory, "$stableId.jpg")
                                val artworkUri = if (artworkFile.isFile && artworkFile.length() > 0L) {
                                    Uri.fromFile(artworkFile).toString()
                                } else {
                                    val embeddedArtwork = retriever.embeddedPicture
                                    embeddedArtwork?.let { bytes ->
                                        artworkFile.outputStream().use { it.write(bytes) }
                                        Uri.fromFile(artworkFile).toString()
                                    }.orEmpty()
                                }

                                Track(
                                    id = stableId,
                                    title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                                        ?.takeIf { it.isNotBlank() }
                                        ?: displayName.substringBeforeLast('.'),
                                    artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                                        ?.takeIf { it.isNotBlank() }
                                        ?: "File locale",
                                    album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                                        ?.takeIf { it.isNotBlank() }
                                        ?: "File locali",
                                    coverUrl = artworkUri,
                                    durationSeconds = (durationMs / 1000L).toInt(),
                                    streamUrl = Uri.fromFile(audioFile).toString(),
                                )
                            } finally {
                                retriever.release()
                            }
                        }.onFailure { error ->
                            AppDiagnostics.log("library", "Importazione file audio locale fallita: ${error.message}")
                        }.getOrNull()
                    }
                }.awaitAll().filterNotNull()
            }

            withContext(Dispatchers.Main.immediate) {
                if (imported.isEmpty()) {
                    onNotificationMessage("Nessun file audio compatibile importato (immagini e formati non supportati scartati).")
                    return@withContext
                }
                val playlists = ArrayList(_userPlaylists.value)
                val existingIndex = playlists.indexOfFirst { it.id == LOCAL_AUDIO_PLAYLIST_ID || it.id == "user_local_audio_playlist" }
                val existingTracks = playlists.getOrNull(existingIndex)?.tracks.orEmpty()
                // Pulizia preventiva da eventuali file non audio / foto importati precedentemente per errore
                val validExistingTracks = existingTracks.filter { track ->
                    val fileUri = runCatching { Uri.parse(track.streamUrl ?: "") }.getOrNull()
                    val localPath = fileUri?.path.orEmpty()
                    val file = File(localPath)
                    val ext = file.extension.lowercase()
                    file.exists() && file.length() > 0L && ext in SUPPORTED_LOCAL_AUDIO_EXTENSIONS
                }
                val mergedTracks = (validExistingTracks + imported).distinctBy { it.id }
                val localPlaylist = Playlist(
                    id = LOCAL_AUDIO_PLAYLIST_ID,
                    title = "File locali",
                    description = "Audio importato dal dispositivo · disponibile offline",
                    coverUrl = mergedTracks.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty(),
                    trackCount = mergedTracks.size,
                    tracks = mergedTracks,
                    customCoverUrl = playlists.getOrNull(existingIndex)?.customCoverUrl,
                )
                if (existingIndex >= 0) playlists[existingIndex] = localPlaylist else playlists.add(0, localPlaylist)
                onDeviceAppContext = appContext
                _userPlaylists.value = playlists
                recomputeOnDeviceTracks()
                onAllTracksUpdated(imported)
                saveUserPlaylistsToStorage(playlists)
                scope.launch(com.stavemusic.player.core.dispatchers.StaveDispatchers.Database) {
                    runCatching {
                        libraryStoreProvider()?.repository?.upsertLocalAudioPlaylist(localPlaylist)
                    }
                }
                flushLibraryPersistence()
                onNotificationMessage("${imported.size} brani locali importati con successo.")
            }
        }
    }

    suspend fun clearUserDataOnLogout(context: Context) {
        pendingLikeOps.clear()
        withContext(Dispatchers.Main.immediate) {
            _userPlaylists.value = emptyList()
            _likedTracksList.value = emptyList()
            _likedTrackIds.value = emptySet()
            synchronized(savedAlbumsLock) {
                _savedAlbums.value = emptyList()
            }
            _followedArtists.value = emptyList()
            _userProfile.value = UserProfile()
        }

        withContext(com.stavemusic.player.core.dispatchers.StaveDispatchers.Database) {
            runCatching {
                libraryStoreProvider()?.repository?.clearUserLibraryOnLogout()
            }
        }

        withContext(Dispatchers.IO) {
            // Rimozione chiavi cache SharedPreferences
            prefsProvider()?.edit()?.apply {
                remove(USER_PLAYLISTS_PREFS_KEY)
                remove(LIKED_TRACKS_PREFS_KEY)
                remove(SAVED_ALBUMS_PREFS_KEY)
                remove(FOLLOWED_ARTISTS_PREFS_KEY)
                remove(USER_PROFILE_PREFS_KEY)
                remove("library_snapshot_v2")
                remove("library_snapshot_updated_at_v2")
                apply()
            }

            // Rimozione download offline cifrati legati all'account Pro
            runCatching {
                com.stavemusic.player.download.DownloadStorage.clearAllDownloads(context)
            }
        }
        AppDiagnostics.log("library", "Dati utente e download ripuliti per logout")
    }

    suspend fun clearLocalLibraryForNewAccount(context: Context) {
        pendingLikeOps.clear()
        withContext(Dispatchers.Main.immediate) {
            _userPlaylists.value = emptyList()
            _likedTracksList.value = emptyList()
            _likedTrackIds.value = emptySet()
            synchronized(savedAlbumsLock) {
                _savedAlbums.value = emptyList()
            }
            _followedArtists.value = emptyList()
            _userProfile.value = UserProfile()
        }

        withContext(com.stavemusic.player.core.dispatchers.StaveDispatchers.Database) {
            runCatching {
                libraryStoreProvider()?.repository?.clearLocalLibraryForNewAccount()
            }
        }

        withContext(Dispatchers.IO) {
            prefsProvider()?.edit()?.apply {
                remove(USER_PLAYLISTS_PREFS_KEY)
                remove(LIKED_TRACKS_PREFS_KEY)
                remove(SAVED_ALBUMS_PREFS_KEY)
                remove(FOLLOWED_ARTISTS_PREFS_KEY)
                remove(USER_PROFILE_PREFS_KEY)
                remove("library_snapshot_v2")
                remove("library_snapshot_updated_at_v2")
                apply()
            }

            runCatching {
                com.stavemusic.player.download.DownloadStorage.clearAllDownloads(context)
            }
        }
        AppDiagnostics.log("library", "Dati locali azzerati per nuovo account pulito")
    }

    fun loadFromStorage() {
        val prefs = prefsProvider() ?: return
        // User Profile
        prefs.getString(USER_PROFILE_PREFS_KEY, null)?.let { json ->
            runCatching {
                val profile = gson.fromJson(json, UserProfile::class.java)
                if (profile != null) _userProfile.value = profile
            }
        }
        // Liked Tracks
        prefs.getString(LIKED_TRACKS_PREFS_KEY, null)?.let { json ->
            runCatching {
                val type = object : TypeToken<List<Track>>() {}.type
                val list = gson.fromJson<List<Track>>(json, type).orEmpty()
                _likedTracksList.value = list
                _likedTrackIds.value = list.map { it.id }.toSet()
            }
        }
        // User Playlists
        prefs.getString(USER_PLAYLISTS_PREFS_KEY, null)?.let { json ->
            runCatching {
                val type = object : TypeToken<List<Playlist>>() {}.type
                val list = gson.fromJson<List<Playlist>>(json, type).orEmpty()
                val mapped = list.map { playlist ->
                    if (playlist.id == "user_local_audio_playlist") playlist.copy(id = LOCAL_AUDIO_PLAYLIST_ID) else playlist
                }
                _userPlaylists.value = mapped
                val localTracks = mapped.firstOrNull { it.id == LOCAL_AUDIO_PLAYLIST_ID }?.tracks.orEmpty()
                if (localTracks.isNotEmpty()) {
                    scope.launch {
                        val available = filterAvailableLocalFiles(localTracks)
                        val availableIds = available.map { it.id }.toSet()
                        val ghostIds = localTracks.map { it.id }.filterNot { it in availableIds }
                        if (ghostIds.isNotEmpty()) {
                            withContext(Dispatchers.Main.immediate) {
                                val current = _userPlaylists.value
                                val idx = current.indexOfFirst { it.id == LOCAL_AUDIO_PLAYLIST_ID }
                                if (idx >= 0) {
                                    val pl = current[idx]
                                    val cleaned = pl.copy(
                                        tracks = pl.tracks.filterNot { it.id in ghostIds },
                                        trackCount = pl.tracks.count { it.id in availableIds },
                                    )
                                    _userPlaylists.value = current.toMutableList().apply { set(idx, cleaned) }
                                }
                            }
                        }
                        if (available.isNotEmpty()) onAllTracksUpdated(available)
                    }
                }
            }
        }
        // Saved Albums
        prefs.getString(SAVED_ALBUMS_PREFS_KEY, null)?.let { json ->
            runCatching {
                val type = object : TypeToken<List<Album>>() {}.type
                val loaded = gson.fromJson<List<Album>>(json, type).orEmpty()
                synchronized(savedAlbumsLock) {
                    _savedAlbums.value = loaded
                }
            }
        }
        // Followed Artists
        prefs.getString(FOLLOWED_ARTISTS_PREFS_KEY, null)?.let { json ->
            runCatching {
                val type = object : TypeToken<List<Artist>>() {}.type
                _followedArtists.value = gson.fromJson<List<Artist>>(json, type).orEmpty()
            }
        }
    }

    fun persistLibrary(snapshot: LibrarySnapshot? = null) {
        libraryStoreProvider()?.schedulePersist()
    }

    fun flushLibraryPersistence() {
        libraryStoreProvider()?.flush()
    }

    fun resetInMemoryState() {
        pendingLikeOps.clear()
        _likedTracksList.value = emptyList()
        _likedTrackIds.value = emptySet()
        _userPlaylists.value = emptyList()
        synchronized(savedAlbumsLock) {
            _savedAlbums.value = emptyList()
        }
        _followedArtists.value = emptyList()
        _userProfile.value = UserProfile()
    }

    fun applySnapshot(snapshot: LibrarySnapshot) {
        val mappedPlaylists = snapshot.playlists.map { playlist ->
            if (playlist.id == "user_local_audio_playlist") playlist.copy(id = LOCAL_AUDIO_PLAYLIST_ID) else playlist
        }
        val mergedLikes = overlayPendingLikes(snapshot.likedTracks)
        _userPlaylists.value = mappedPlaylists
        _likedTracksList.value = mergedLikes
        _likedTrackIds.value = mergedLikes.map { it.id }.toSet()
        synchronized(savedAlbumsLock) {
            _savedAlbums.value = snapshot.savedAlbums
        }
        _followedArtists.value = snapshot.followedArtists
        _userProfile.value = snapshot.profile

        // Verifica asincrona dell'esistenza fisica dei file locali su questo dispositivo
        // senza mai sovrascrivere i like o le playlist modificati nel frattempo.
        scope.launch {
            val availableLikes = filterAvailableLocalFiles(snapshot.likedTracks)
            val availableLikeIds = availableLikes.mapTo(HashSet()) { it.id }
            val deadLikeIds = snapshot.likedTracks.mapNotNull { t -> t.id.takeIf { it !in availableLikeIds } }.toSet()
            val deadByPlaylist = mappedPlaylists.associate { pl ->
                val availableIds = filterAvailableLocalFiles(pl.tracks).mapTo(HashSet()) { it.id }
                pl.id to pl.tracks.mapNotNull { t -> t.id.takeIf { it !in availableIds } }.toSet()
            }.filterValues { it.isNotEmpty() }

            if (deadLikeIds.isNotEmpty() || deadByPlaylist.isNotEmpty()) {
                withContext(mainDispatcher()) {
                    if (deadLikeIds.isNotEmpty()) {
                        val currentLikes = _likedTracksList.value
                        val cleanedLikes = currentLikes.filterNot { it.id in deadLikeIds }
                        if (cleanedLikes.size != currentLikes.size) {
                            _likedTracksList.value = cleanedLikes
                            _likedTrackIds.value = cleanedLikes.map { it.id }.toSet()
                        }
                    }
                    if (deadByPlaylist.isNotEmpty()) {
                        val currentPlaylists = _userPlaylists.value
                        val cleanedPlaylists = currentPlaylists.map { pl ->
                            val deadIds = deadByPlaylist[pl.id]
                            if (deadIds.isNullOrEmpty()) {
                                pl
                            } else {
                                val remaining = pl.tracks.filterNot { it.id in deadIds }
                                pl.copy(tracks = remaining, trackCount = remaining.size)
                            }
                        }
                        _userPlaylists.value = cleanedPlaylists
                    }
                }
            }
            val localTracks = _userPlaylists.value.firstOrNull { it.id == LOCAL_AUDIO_PLAYLIST_ID }?.tracks.orEmpty()
            if (localTracks.isNotEmpty()) onAllTracksUpdated(localTracks)
        }
    }

    /**
     * Esclude le tracce locali il cui file audio non è più presente su questo dispositivo
     * (es. libreria riportata da un altro device). Il controllo di esistenza su disco
     * gira interamente su worker thread per non bloccare la UI.
     */
    suspend fun filterAvailableLocalFiles(tracks: List<Track>): List<Track> = withContext(ioDispatcher()) {
        tracks.filter { track ->
            val streamUrl = track.streamUrl
            if (streamUrl?.startsWith("content:", ignoreCase = true) == true) {
                return@filter true
            }
            val isLocal = track.id.startsWith(LOCAL_AUDIO_TRACK_PREFIX) ||
                streamUrl?.startsWith("file:", ignoreCase = true) == true
            if (!isLocal) {
                true
            } else {
                val path = resolveLocalFilePath(streamUrl)
                path != null && runCatching {
                    val f = File(path)
                    f.exists() && f.isFile && f.length() > 0L
                }.getOrDefault(false)
            }
        }
    }

    private fun resolveLocalFilePath(streamUrl: String?): String? {
        if (streamUrl.isNullOrBlank()) return null
        // Se è già un path diretto (no schema), restituiscilo com'è
        if (!streamUrl.contains("://")) return streamUrl
        val scheme = streamUrl.substringBefore("://", "").lowercase()
        if (scheme != "file") return null
        val rawFromUri = runCatching { Uri.parse(streamUrl).path }.getOrNull()
        val resolvedRaw = if (!rawFromUri.isNullOrBlank()) {
            rawFromUri
        } else {
            streamUrl.substringAfter("://").substringBefore('?').takeIf { it.isNotBlank() }
        }
        if (resolvedRaw.isNullOrBlank()) return null
        val withSlash = resolvedRaw
        val withoutSlash = resolvedRaw.removePrefix("/")
        return when {
            runCatching { File(withSlash).exists() }.getOrDefault(false) -> withSlash
            runCatching { File(withoutSlash).exists() }.getOrDefault(false) -> withoutSlash
            else -> withSlash
        }
    }

    fun restore(snapshot: LibrarySnapshot) {
        applySnapshot(snapshot)
        saveLikedTracksToStorage(_likedTracksList.value)
        saveUserPlaylistsToStorage(_userPlaylists.value)
        saveSavedAlbumsToStorage(_savedAlbums.value)
        saveFollowedArtistsToStorage(_followedArtists.value)
        saveUserProfileToStorage(_userProfile.value)
        persistLibrary()
    }

    private fun saveLikedTracksToStorage(tracks: List<Track>) {
        persistLibrary()
    }

    private fun saveUserPlaylistsToStorage(playlists: List<Playlist>) {
        persistLibrary()
    }

    private fun saveSavedAlbumsToStorage(albums: List<Album>) {
        persistLibrary()
    }

    private fun saveFollowedArtistsToStorage(artists: List<Artist>) {
        persistLibrary()
    }

    private fun saveUserProfileToStorage(profile: UserProfile) {
        persistLibrary()
    }

    companion object {
        const val LIKED_TRACKS_PREFS_KEY = "liked_tracks_v1"
        const val USER_PLAYLISTS_PREFS_KEY = "user_playlists_v1"
        const val SAVED_ALBUMS_PREFS_KEY = "saved_albums_v1"
        const val FOLLOWED_ARTISTS_PREFS_KEY = "followed_artists_v1"
        const val USER_PROFILE_PREFS_KEY = "user_profile_v1"
        const val LOCAL_AUDIO_PLAYLIST_ID = "stave_local_audio"
        const val LOCAL_AUDIO_TRACK_PREFIX = "local_audio_"

        val SUPPORTED_LOCAL_AUDIO_EXTENSIONS = setOf(
            "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus"
        )
        val REJECTED_NON_AUDIO_EXTENSIONS = setOf(
            "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "svg", "tiff", "ico",
            "mp4", "mkv", "avi", "mov", "webm", "pdf", "txt", "zip", "doc", "docx"
        )

        /** Id tombstone composito per la rimozione di [trackId] dalla playlist [playlistId]. */
        @JvmStatic
        fun playlistTrackTombstoneId(playlistId: String, trackId: String): String =
            "plrem:$playlistId:$trackId"
    }
}
