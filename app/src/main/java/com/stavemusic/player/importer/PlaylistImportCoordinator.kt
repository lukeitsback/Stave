package com.stavemusic.player.importer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.cleanThumbnailUrl
import com.stavemusic.player.network.NetworkClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class PlaylistImportCoordinator(
    private val scope: CoroutineScope,
    private val getUserPlaylists: () -> List<Playlist>,
    private val onSaveUserPlaylists: (List<Playlist>) -> Unit,
) {
    private var spotifyImportSource: SpotifyPlaylistImportSource? = null
    private var tidalImportSource: TidalPlaylistImportSource? = null

    private val _playlistImportState = MutableStateFlow(
        PlaylistImportUiState(
            service = MusicService.TIDAL,
            configured = com.stavemusic.player.BuildConfig.TIDAL_CLIENT_ID.isNotBlank() &&
                com.stavemusic.player.BuildConfig.TIDAL_REDIRECT_URI.isNotBlank(),
        )
    )
    val playlistImportState: StateFlow<PlaylistImportUiState> = _playlistImportState.asStateFlow()

    private fun importer(context: Context, service: MusicService = _playlistImportState.value.service): PlaylistImportSource =
        when (service) {
            MusicService.SPOTIFY -> spotifyImportSource ?: SpotifyPlaylistImportSource(context.applicationContext).also { spotifyImportSource = it }
            MusicService.TIDAL -> tidalImportSource ?: TidalPlaylistImportSource(context.applicationContext).also { tidalImportSource = it }
            MusicService.APPLE_MUSIC -> error("Apple Music non è ancora disponibile")
        }

    private fun isImportServiceConfigured(service: MusicService): Boolean = when (service) {
        MusicService.SPOTIFY -> com.stavemusic.player.BuildConfig.SPOTIFY_CLIENT_ID.isNotBlank() &&
            com.stavemusic.player.BuildConfig.SPOTIFY_REDIRECT_URI.isNotBlank()
        MusicService.TIDAL -> com.stavemusic.player.BuildConfig.TIDAL_CLIENT_ID.isNotBlank() &&
            com.stavemusic.player.BuildConfig.TIDAL_REDIRECT_URI.isNotBlank()
        MusicService.APPLE_MUSIC -> false
    }

    fun selectImportService(context: Context, service: MusicService) {
        val source = runCatching { importer(context, service) }.getOrNull()
        _playlistImportState.value = PlaylistImportUiState(
            service = service,
            configured = isImportServiceConfigured(service),
            connected = source?.isConnected() == true,
        )
        if (source?.isConnected() == true) loadImportPlaylists(context)
    }

    fun createImportAuthorizationUri(context: Context): Uri? = try {
        val source = importer(context)
        _playlistImportState.update { it.copy(error = null, message = null) }
        source.createAuthorizationUri()
    } catch (e: Exception) {
        _playlistImportState.update { it.copy(error = e.message ?: "Impossibile avviare il collegamento") }
        null
    }

    fun handleImportAuthorizationCallback(context: Context, uri: Uri?) {
        if (uri == null || uri.scheme?.lowercase() !in setOf("stave", "sonora")) return
        val matchingService = listOf(MusicService.TIDAL, MusicService.SPOTIFY).firstOrNull { candidate ->
            runCatching { importer(context, candidate).recognizesCallback(uri) }.getOrDefault(false)
        }
        val service = matchingService ?: when (uri.host) {
            "spotify-callback" -> MusicService.SPOTIFY
            "tidal-callback" -> MusicService.TIDAL
            else -> return
        }
        val source = importer(context, service)
        _playlistImportState.value = PlaylistImportUiState(
            service = service,
            configured = isImportServiceConfigured(service),
            connected = source.isConnected(),
            loading = true,
        )
        scope.launch(Dispatchers.IO) {
            try {
                source.completeAuthorization(uri)
                _playlistImportState.update { it.copy(connected = true) }
                loadImportPlaylists(context)
            } catch (e: Exception) {
                _playlistImportState.update {
                    it.copy(loading = false, error = e.message ?: "Accesso ${service.label} non riuscito")
                }
            }
        }
    }

    fun loadImportPlaylists(context: Context) {
        val source = runCatching { importer(context) }.getOrElse {
            _playlistImportState.update { state -> state.copy(error = it.message, loading = false) }
            return
        }
        if (!source.isConnected()) {
            _playlistImportState.update { it.copy(connected = false, loading = false) }
            return
        }
        scope.launch(Dispatchers.IO) {
            _playlistImportState.update { it.copy(loading = true, error = null, message = null) }
            try {
                val playlists = source.getPlaylists()
                _playlistImportState.update {
                    it.copy(connected = true, loading = false, playlists = playlists)
                }
            } catch (e: Exception) {
                _playlistImportState.update {
                    it.copy(loading = false, error = e.message ?: "Impossibile caricare le playlist ${source.service.label}")
                }
            }
        }
    }

    fun setImportPlaylistSelected(playlistId: String, selected: Boolean) {
        _playlistImportState.update { state ->
            val ids = state.selectedPlaylistIds.toMutableSet()
            if (selected) ids.add(playlistId) else ids.remove(playlistId)
            state.copy(selectedPlaylistIds = ids, message = null, error = null)
        }
    }

    fun importSelectedPlaylists(context: Context) {
        val selectedIds = _playlistImportState.value.selectedPlaylistIds
        if (selectedIds.isEmpty()) {
            _playlistImportState.update { it.copy(error = "Seleziona almeno una playlist") }
            return
        }
        val source = importer(context)
        scope.launch(Dispatchers.IO) {
            _playlistImportState.update { it.copy(loading = true, error = null, message = null) }
            try {
                com.stavemusic.player.diagnostics.AppDiagnostics.log(
                    "import",
                    "Avvio importazione di ${selectedIds.size} playlist da ${source.service.label}"
                )
                val imported = source.importPlaylists(selectedIds)
                val importedIds = imported.map { it.id }.toSet()
                val currentPlaylists = getUserPlaylists()
                val existingById = currentPlaylists.associateBy { it.id }
                val importedWithCovers = imported.map { playlist ->
                    playlist.copy(customCoverUrl = existingById[playlist.id]?.customCoverUrl)
                }
                val merged = importedWithCovers + currentPlaylists.filterNot { it.id in importedIds }
                onSaveUserPlaylists(merged)
                com.stavemusic.player.diagnostics.AppDiagnostics.log(
                    "import",
                    "Importazione completata con successo: ${imported.size} playlist (${imported.sumOf { it.trackCount }} brani)"
                )
                _playlistImportState.update {
                    it.copy(
                        loading = false,
                        selectedPlaylistIds = emptySet(),
                        message = "${imported.size} playlist importate in Stave",
                    )
                }
            } catch (e: Exception) {
                com.stavemusic.player.diagnostics.AppDiagnostics.log("import", "Errore importazione playlist", e)
                _playlistImportState.update {
                    it.copy(loading = false, error = e.message ?: "Importazione ${source.service.label} non riuscita")
                }
            }
        }
    }

    fun disconnectImportService() {
        when (_playlistImportState.value.service) {
            MusicService.SPOTIFY -> spotifyImportSource?.disconnect()
            MusicService.TIDAL -> tidalImportSource?.disconnect()
            MusicService.APPLE_MUSIC -> Unit
        }
        val service = _playlistImportState.value.service
        _playlistImportState.value = PlaylistImportUiState(
            service = service,
            configured = isImportServiceConfigured(service),
        )
    }

    fun analyzePlaylistUrl(rawUrl: String) {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) {
            _playlistImportState.update { it.copy(error = "Inserisci o incolla un link valido") }
            return
        }
        val lower = trimmed.lowercase()
        val provider = when {
            "spotify" in lower -> "Spotify"
            "apple" in lower -> "Apple Music"
            "deezer" in lower -> "Deezer"
            "youtube" in lower || "youtu.be" in lower -> "YouTube"
            else -> "Piattaforma musicale"
        }
        _playlistImportState.update {
            it.copy(
                urlLoading = true,
                error = null,
                message = null,
                urlPreview = null,
                detectedProvider = provider
            )
        }
        scope.launch(Dispatchers.IO) {
            try {
                val response = NetworkClient.importPlaylistFromUrl(trimmed)
                if (response.tracks.isEmpty() && response.trackCount == 0) {
                    _playlistImportState.update {
                        it.copy(
                            urlLoading = false,
                            error = "Nessun brano trovato nella playlist analizzata"
                        )
                    }
                } else {
                    _playlistImportState.update {
                        it.copy(
                            urlLoading = false,
                            urlPreview = response,
                            detectedProvider = provider,
                            error = null
                        )
                    }
                }
            } catch (e: Exception) {
                AppDiagnostics.log("import", "Errore analisi URL playlist", e)
                val errorMessage = if (e is retrofit2.HttpException) {
                    val detail = try {
                        val body = e.response()?.errorBody()?.string()
                        if (!body.isNullOrBlank()) {
                            org.json.JSONObject(body).optString("detail", "")
                        } else ""
                    } catch (_: Exception) {
                        ""
                    }
                    if (detail.isNotBlank()) {
                        detail
                    } else {
                        when (e.code()) {
                            400 -> "Link playlist non valido o non supportato"
                            404 -> "Playlist non trovata o impostata come privata"
                            502, 503 -> "Servizio momentaneamente non disponibile. Riprova tra poco."
                            else -> "Errore di connessione (${e.code()})"
                        }
                    }
                } else if (e is java.net.SocketTimeoutException || e is kotlinx.coroutines.TimeoutCancellationException || (e.message ?: "").contains("timeout", ignoreCase = true)) {
                    "Tempo scaduto per l'analisi della playlist. La playlist potrebbe contenere moltissimi brani o il server esterno è lento. Riprova."
                } else {
                    e.localizedMessage ?: e.message ?: "Impossibile analizzare il link della playlist"
                }
                _playlistImportState.update {
                    it.copy(
                        urlLoading = false,
                        error = errorMessage
                    )
                }
            }
        }
    }

    fun clearUrlPreview() {
        _playlistImportState.update {
            it.copy(
                urlPreview = null,
                urlLoading = false,
                detectedProvider = null,
                error = null
            )
        }
    }

    fun confirmImportPlaylist(customTitle: String? = null) {
        val preview = _playlistImportState.value.urlPreview ?: return
        val provider = _playlistImportState.value.detectedProvider ?: "link esterno"
        val playlistTitle = customTitle?.takeIf(String::isNotBlank) ?: preview.title.ifBlank { "Playlist importata" }
        val playlistId = "imported_${System.currentTimeMillis()}_${kotlin.math.abs(playlistTitle.hashCode().toLong())}"
        val fallbackCover = "https://images.unsplash.com/photo-1511671782779-c97d3d27a1d4?w=600&q=80"
        val cover = cleanThumbnailUrl(preview.coverUrl?.takeIf(String::isNotBlank) ?: fallbackCover)

        // CRITICAL: LAZY STREAM RESOLUTION!
        // Metadati grezzi salvati direttamente in Room. streamUrl = null, risolto on-demand via /api/stream al Play.
        val tracks = preview.tracks.mapIndexed { index, trackDto ->
            Track(
                id = "${playlistId}_$index",
                title = trackDto.title,
                artist = trackDto.artist,
                album = trackDto.album?.takeIf(String::isNotBlank) ?: playlistTitle,
                coverUrl = cleanThumbnailUrl(trackDto.coverUrl?.takeIf(String::isNotBlank) ?: cover),
                durationSeconds = trackDto.durationSeconds,
                streamUrl = null
            )
        }

        val currentPlaylists = getUserPlaylists()
        val playlist = Playlist(
            id = playlistId,
            title = playlistTitle,
            description = "Importata da $provider • ${tracks.size} brani",
            coverUrl = cover,
            trackCount = tracks.size,
            tracks = tracks,
            customCoverUrl = currentPlaylists.firstOrNull { it.id == playlistId }?.customCoverUrl,
        )
        val merged = listOf(playlist) + currentPlaylists.filterNot { it.id == playlistId }
        onSaveUserPlaylists(merged)

        _playlistImportState.update {
            it.copy(
                urlLoading = false,
                urlPreview = null,
                detectedProvider = null,
                message = "\"$playlistTitle\" importata con successo (${tracks.size} brani)!",
                error = null
            )
        }
        AppDiagnostics.log("import", "URL playlist importata: $playlistTitle (${tracks.size} brani da $provider)")
    }

    fun importPlaylistFile(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        scope.launch(Dispatchers.IO) {
            _playlistImportState.update { it.copy(loading = true, error = null, message = null) }
            try {
                val displayName = appContext.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                } ?: "Playlist importata.csv"
                val text = appContext.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("Impossibile leggere il file selezionato")
                val rows = parsePlaylistText(text)
                check(rows.isNotEmpty()) {
                    "Nessun brano riconosciuto. Il file deve contenere almeno titolo e artista."
                }
                val playlistTitle = displayName.substringBeforeLast('.').ifBlank { "Playlist importata" }
                val playlistId = "file_${displayName.lowercase().hashCode()}"
                val fallbackCover = "https://images.unsplash.com/photo-1511671782779-c97d3d27a1d4?w=600&q=80"
                val tracks = rows.mapIndexed { index, row ->
                    Track(
                        id = "${playlistId}_$index",
                        title = row.title,
                        artist = row.artist,
                        album = row.album,
                        coverUrl = fallbackCover,
                        durationSeconds = row.durationSeconds,
                        streamUrl = null
                    )
                }
                val currentPlaylists = getUserPlaylists()
                val playlist = Playlist(
                    id = playlistId,
                    title = playlistTitle,
                    description = "Importata da file • ${tracks.size} brani",
                    coverUrl = fallbackCover,
                    trackCount = tracks.size,
                    tracks = tracks,
                    customCoverUrl = currentPlaylists.firstOrNull { it.id == playlistId }?.customCoverUrl,
                )
                val merged = listOf(playlist) + currentPlaylists.filterNot { it.id == playlistId }
                onSaveUserPlaylists(merged)
                _playlistImportState.update {
                    it.copy(
                        loading = false,
                        message = "${tracks.size} brani importati. Recupero le copertine in corso..."
                    )
                }

                val coversByIsrcAlbum = findImportedIsrcCovers(rows)
                val rowsMissingIsrcCover = rows.filter {
                    importedAlbumKey(it) !in coversByIsrcAlbum
                }
                val tidalCoverUrls = runCatching {
                    val source = tidalImportSource
                        ?: TidalPlaylistImportSource(context.applicationContext).also { tidalImportSource = it }
                    if (source.isConnected() && rowsMissingIsrcCover.isNotEmpty()) {
                        source.getTrackCoverUrls(rowsMissingIsrcCover.map { it.tidalId })
                    } else {
                        emptyMap()
                    }
                }.onFailure { error ->
                    AppDiagnostics.log("import", "Recupero copertine TIDAL fallito", error)
                }.getOrDefault(emptyMap())
                val coversByAlbum = findImportedAlbumCovers(rows)
                val enrichedTracks = tracks.mapIndexed { index, track ->
                    val row = rows[index]
                    track.copy(
                        coverUrl = tidalCoverUrls[row.tidalId]
                            ?: coversByIsrcAlbum[importedAlbumKey(row)]
                            ?: coversByAlbum[importedAlbumKey(row)]
                            ?: fallbackCover
                    )
                }
                val realCoverCount = enrichedTracks.count { it.coverUrl != fallbackCover }
                if (realCoverCount > 0) {
                    val enrichedPlaylist = playlist.copy(
                        coverUrl = enrichedTracks.firstOrNull { it.coverUrl != fallbackCover }?.coverUrl ?: fallbackCover,
                        tracks = enrichedTracks
                    )
                    val enrichedPlaylists = getUserPlaylists().map { current ->
                        if (current.id == playlistId) enrichedPlaylist else current
                    }
                    onSaveUserPlaylists(enrichedPlaylists)
                }
                _playlistImportState.update {
                    it.copy(
                        loading = false,
                        message = "${tracks.size} brani importati in $playlistTitle - $realCoverCount copertine trovate"
                    )
                }
                AppDiagnostics.log(
                    "import",
                    "CSV importato: tracks=${tracks.size}, coverTidal=${tidalCoverUrls.size}, " +
                        "albumISRC=${coversByIsrcAlbum.size}, coverFinali=$realCoverCount"
                )
            } catch (error: Exception) {
                _playlistImportState.update {
                    it.copy(loading = false, error = error.message ?: "Importazione del file non riuscita")
                }
            }
        }
    }

    private suspend fun findImportedIsrcCovers(
        rows: List<PlaylistFileTrack>
    ): Map<String, String> {
        val albumSamples = rows
            .filter { it.isrc.isNotBlank() }
            .distinctBy(::importedAlbumKey)
        val covers = mutableMapOf<String, String>()
        albumSamples.chunked(6).forEach { batch ->
            val results = coroutineScope {
                batch.map { row ->
                    async(Dispatchers.IO) {
                        val cover = runCatching {
                            NetworkClient.deezerApi.getTrackByIsrc(row.isrc).album.let { album ->
                                album.cover_xl ?: album.cover_medium
                            }
                        }.getOrNull()
                        importedAlbumKey(row) to cover
                    }
                }.awaitAll()
            }
            results.forEach { (key, cover) ->
                if (!cover.isNullOrBlank()) covers[key] = cover
            }
        }
        return covers
    }

    private suspend fun findImportedAlbumCovers(
        rows: List<PlaylistFileTrack>
    ): Map<String, String> {
        val albums = rows
            .filter { it.album.isNotBlank() }
            .distinctBy(::importedAlbumKey)

        val covers = mutableMapOf<String, String>()
        albums.chunked(6).forEach { batch ->
            val results = coroutineScope {
                batch.map { row ->
                    async(Dispatchers.IO) {
                        val cover = runCatching {
                            val response = NetworkClient.iTunesApi.searchAlbums(
                                term = "${row.album} ${row.artist}",
                                limit = 8
                            )
                            val wantedAlbum = normalizeImportedMetadata(row.album)
                            val wantedArtist = normalizeImportedMetadata(row.artist.substringBefore(','))
                            response.results.orEmpty()
                                .mapNotNull { candidate ->
                                    val artwork = candidate.artworkUrl100 ?: return@mapNotNull null
                                    val candidateAlbum = normalizeImportedMetadata(candidate.collectionName.orEmpty())
                                    val candidateArtist = normalizeImportedMetadata(candidate.artistName.orEmpty())
                                    val albumScore = when {
                                        candidateAlbum == wantedAlbum -> 6
                                        candidateAlbum.contains(wantedAlbum) || wantedAlbum.contains(candidateAlbum) -> 3
                                        else -> 0
                                    }
                                    val artistScore = when {
                                        candidateArtist == wantedArtist -> 3
                                        candidateArtist.contains(wantedArtist) || wantedArtist.contains(candidateArtist) -> 1
                                        else -> 0
                                    }
                                    Triple(albumScore + artistScore, albumScore, artwork)
                                }
                                .filter { (_, albumScore, _) -> albumScore > 0 }
                                .maxByOrNull { (score, _, _) -> score }
                                ?.third
                                ?.replace("100x100bb", "600x600bb")
                        }.getOrNull()
                        importedAlbumKey(row) to cover
                    }
                }.awaitAll()
            }
            results.forEach { (key, cover) ->
                if (!cover.isNullOrBlank()) covers[key] = cover
            }
        }
        return covers
    }

    private fun importedAlbumKey(row: PlaylistFileTrack): String =
        "${normalizeImportedMetadata(row.album)}|${normalizeImportedMetadata(row.artist.substringBefore(','))}"

    private fun normalizeImportedMetadata(value: String): String =
        value.lowercase().filter(Char::isLetterOrDigit)
}
