package com.stavemusic.player.search

import android.util.Log
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.Album
import com.stavemusic.player.model.Artist
import com.stavemusic.player.model.Track
import com.stavemusic.player.network.DeezerApiService
import com.stavemusic.player.network.NetworkClient
import com.stavemusic.player.network.NetworkResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

private val REGEX_UNACCENT = "\\p{InCombiningDiacriticalMarks}+".toRegex()

fun String.toSearchNormalized(): String {
    val decomposed = Normalizer.normalize(this.trim().lowercase(), Normalizer.Form.NFD)
    return REGEX_UNACCENT.replace(decomposed, "")
        .replace("[^a-z0-9\\s]".toRegex(), " ")
        .replace("\\s+".toRegex(), " ")
        .trim()
}

fun rankDeezerArtists(
    query: String,
    candidates: List<Artist>
): List<Artist> {
    val normQuery = query.toSearchNormalized()
    if (normQuery.isBlank()) return candidates

    return candidates.sortedWith(
        compareByDescending<Artist> { artist ->
            val normName = artist.name.toSearchNormalized()
            when {
                // Tier 1: Match Esatto
                normName == normQuery -> 400
                // Tier 2: Prefisso (inizia con la query)
                normName.startsWith(normQuery) -> 300
                // Tier 3: Match parola intera (es. "Queen" dentro "The Queen")
                normName.split(" ").any { it == normQuery } -> 200
                // Tier 4: Contenimento generico
                normName.contains(normQuery) -> 100
                else -> 0
            }
        }.thenByDescending { it.fanCount } // Tra pari livello, prevale chi ha più fan
    )
}

@OptIn(FlowPreview::class)
class SearchCoordinator(
    private val scope: CoroutineScope,
    private val getLocalTracks: () -> List<Track>,
    private val getLocalAlbums: () -> List<Album>,
    private val isAlbumSaved: (Album) -> Boolean,
    private val onAlbumSavedUpdated: (Album) -> Unit,
    private val prewarmTracks: (String, List<Track>) -> Unit,
    private val isOnWifi: () -> Boolean = { true },
    private val onSaveRecentSearchTracks: ((List<Track>) -> Unit)? = null,
    private val onDeleteRecentSearchTrack: ((String) -> Unit)? = null,
    private val onClearRecentSearchTracks: (() -> Unit)? = null,
    private val onRecordRecentSearchTrack: ((Track) -> Unit)? = null,
    private val onSaveRecentSearchesMixed: ((List<com.stavemusic.player.model.RecentSearchItem>) -> Unit)? = null,
    private val debounceMs: Long = SEARCH_DEBOUNCE_MS,
    private val remoteSearchHandler: (suspend (query: String, generation: Long) -> Unit)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val albumDetailsFetcher: (suspend (albumId: String) -> Album?)? = null,
) {
    private val searchResponseCache = SearchResponseCache()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchResults = MutableStateFlow<List<Track>>(emptyList())
    val searchResults: StateFlow<List<Track>> = _searchResults.asStateFlow()

    private val _searchAlbumResults = MutableStateFlow<List<Album>>(emptyList())
    val searchAlbumResults: StateFlow<List<Album>> = _searchAlbumResults.asStateFlow()

    private val _searchArtistResults = MutableStateFlow<List<Artist>>(emptyList())
    val searchArtistResults: StateFlow<List<Artist>> = _searchArtistResults.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val _recentSearches = MutableStateFlow<List<com.stavemusic.player.model.RecentSearchItem>>(emptyList())
    val recentSearches: StateFlow<List<com.stavemusic.player.model.RecentSearchItem>> = _recentSearches.asStateFlow()

    private val _selectedAlbumDetails = MutableStateFlow<Album?>(null)
    val selectedAlbumDetails: StateFlow<Album?> = _selectedAlbumDetails.asStateFlow()

    private val _selectedArtistDetails = MutableStateFlow<Artist?>(null)
    val selectedArtistDetails: StateFlow<Artist?> = _selectedArtistDetails.asStateFlow()

    private val _artistTracks = MutableStateFlow<List<Track>>(emptyList())
    val artistTracks: StateFlow<List<Track>> = _artistTracks.asStateFlow()

    private val _featuringTracks = MutableStateFlow<List<Track>>(emptyList())
    val featuringTracks: StateFlow<List<Track>> = _featuringTracks.asStateFlow()

    private val _artistAlbums = MutableStateFlow<List<Album>>(emptyList())
    val artistAlbums: StateFlow<List<Album>> = _artistAlbums.asStateFlow()

    private val _albumDetailsLoading = MutableStateFlow(false)
    val albumDetailsLoading: StateFlow<Boolean> = _albumDetailsLoading.asStateFlow()

    private val _albumDetailsError = MutableStateFlow<String?>(null)
    val albumDetailsError: StateFlow<String?> = _albumDetailsError.asStateFlow()

    private var selectedAlbumRequestId: String? = null
    private var albumDetailsJob: Job? = null
    private var executeSearchJob: Job? = null
    private var searchJob: Job? = null
    private var searchPrewarmJob: Job? = null
    private var localSearchJob: Job? = null
    private val _queryDebounceFlow = MutableStateFlow("")
    // Generazione di ricerca: solo l'ultima può pubblicare risultati o azzerare _isSearching nel
    // proprio finally, evitando che una ricerca obsoleta sovrascriva o spenga quella corrente.
    private val searchGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    init {
        scope.launch {
            _queryDebounceFlow
                .debounce(debounceMs)
                .distinctUntilChanged()
                .collectLatest { query ->
                    if (query.isNotBlank()) {
                        performSearch(query, addToRecent = false)
                    }
                }
        }
    }

    fun setQueryText(query: String) {
        _searchQuery.value = query
        executeSearchJob?.cancel()
        executeSearchJob = null
        if (query.isBlank()) {
            searchGeneration.incrementAndGet()
            _queryDebounceFlow.value = ""
            localSearchJob?.cancel()
            searchJob?.cancel()
            searchPrewarmJob?.cancel()
            _searchResults.value = emptyList()
            _searchAlbumResults.value = emptyList()
            _searchArtistResults.value = emptyList()
            _isSearching.value = false
        } else {
            _queryDebounceFlow.value = query
        }
    }

    fun executeSearch(query: String = _searchQuery.value, addToRecent: Boolean = false) {
        _searchQuery.value = query
        if (query.isBlank()) {
            setQueryText("")
            return
        }
        // Azzera il debounce di digitazione e cancella eventuali submit precedenti per evitare
        // doppio dispatch o race condition tra ricerche ravvicinate.
        _queryDebounceFlow.value = ""
        executeSearchJob?.cancel()
        localSearchJob?.cancel()
        searchJob?.cancel()
        searchPrewarmJob?.cancel()
        if (addToRecent) {
            recordRecentSearch(com.stavemusic.player.model.RecentSearchItem.Query(query.trim()))
        }
        executeSearchJob = scope.launch {
            performSearch(query, addToRecent = addToRecent)
        }
    }

    private suspend fun performSearch(query: String, addToRecent: Boolean) {
        localSearchJob?.cancel()
        searchJob?.cancel()
        searchPrewarmJob?.cancel()
        if (query.isBlank()) return

        val q = query.trim().lowercase()
        val generation = searchGeneration.incrementAndGet()

        // 1. Offload elaborazione CPU su defaultDispatcher (filtri, regex, O(N) deduplicazione con HashSet)
        localSearchJob = scope.launch(defaultDispatcher) {
            val allTracks = getLocalTracks()
            val allAlbums = getLocalAlbums()

            val localTracks = allTracks.filter {
                it.title.contains(q, ignoreCase = true) ||
                it.artist.contains(q, ignoreCase = true) ||
                it.album.contains(q, ignoreCase = true)
            }
            val localAlbums = allAlbums.filter {
                it.title.contains(q, ignoreCase = true) ||
                it.artist.contains(q, ignoreCase = true)
            }

            val seenArtists = HashSet<String>()
            val initialArtists = mutableListOf<Artist>()
            for (track in allTracks) {
                val artistKey = track.artist.lowercase()
                if (artistKey.contains(q) && seenArtists.add(artistKey)) {
                    initialArtists.add(
                        Artist(
                            id = artistKey.replace(" ", "_"),
                            name = track.artist,
                            imageUrl = track.coverUrl,
                            monthlyListeners = "",
                            fanCount = 0
                        )
                    )
                }
            }

            val rankedArtists = rankDeezerArtists(query, initialArtists)

            if (isCurrentSearch(query) && searchGeneration.get() == generation) {
                _searchResults.value = localTracks.distinctBy { it.id }
                _searchAlbumResults.value = localAlbums.distinctBy { it.id }
                _searchArtistResults.value = rankedArtists.distinctBy { it.id }

                searchResponseCache.get(q)?.let { cached ->
                    _searchResults.value = cached.tracks.distinctBy { it.id }
                    _searchAlbumResults.value = cached.albums.distinctBy { it.id }
                    _searchArtistResults.value = rankDeezerArtists(query, cached.artists).distinctBy { it.id }
                    schedulePrefetch(query, cached.tracks)
                }
            }
        }

        // 2. Ricerca remota asincrona su ioDispatcher (debounce 450ms già applicato a monte)
        searchJob = scope.launch(ioDispatcher) {
            _isSearching.value = true
            try {
                val customRemote = remoteSearchHandler
                if (customRemote != null) {
                    customRemote(query, generation)
                    return@launch
                }
                val authoritativeTracksPublished = AtomicBoolean(false)
                coroutineScope {
                    launch {
                        val startedAt = android.os.SystemClock.elapsedRealtime()
                        try {
                            val deezerTracks = com.stavemusic.player.network.DeezerApiService.searchTracks(query, limit = 30)
                            if (
                                deezerTracks.isNotEmpty() &&
                                !authoritativeTracksPublished.get() &&
                                isCurrentSearch(query) &&
                                searchGeneration.get() == generation
                            ) {
                                val dedupedDeezer = deezerTracks.distinctBy { it.id }
                                _searchResults.value = dedupedDeezer
                                mergeSearchArtistsFromTracks(dedupedDeezer, query)
                                cacheCurrentSearch(q)
                                schedulePrefetch(query, dedupedDeezer)
                            }
                            AppDiagnostics.log("performance", "Ricerca Deezer brani ${android.os.SystemClock.elapsedRealtime() - startedAt}ms (${deezerTracks.size} brani)")
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            AppDiagnostics.log("search", "Deezer tracks unavailable: ${error.message}")
                        }
                    }

                    launch {
                        val startedAt = android.os.SystemClock.elapsedRealtime()
                        // Album: iTunes come primaria, Deezer come fallback se iTunes è
                        // irraggiungibile o non restituisce risultati.
                        var albums = runCatching { NetworkClient.iTunesApi.searchAlbums(query, limit = 12) }
                            .getOrNull()
                            ?.results
                            ?.mapNotNull { album ->
                                if (album.collectionName.isNullOrBlank() || album.artistName.isNullOrBlank()) null
                                else Album(
                                    id = album.collectionId.toString(),
                                    title = album.collectionName,
                                    artist = album.artistName,
                                    coverUrl = album.artworkUrl100?.replace("100x100bb", "600x600bb").orEmpty(),
                                    releaseYear = album.releaseDate?.take(4).orEmpty(),
                                )
                            }
                            .orEmpty()
                        if (albums.isEmpty()) {
                            albums = runCatching {
                                com.stavemusic.player.network.DeezerApiService.searchAlbums(query, limit = 12)
                            }.getOrDefault(emptyList())
                        }
                        if (isCurrentSearch(query) && searchGeneration.get() == generation && albums.isNotEmpty()) {
                            _searchAlbumResults.value = albums.distinctBy { it.id }
                            cacheCurrentSearch(q)
                        }
                        AppDiagnostics.log(
                            "performance",
                            "Ricerca album ${android.os.SystemClock.elapsedRealtime() - startedAt}ms (${albums.size} risultati)}",
                        )
                    }

                    launch {
                        val startedAt = android.os.SystemClock.elapsedRealtime()
                        runCatching { NetworkClient.deezerApi.searchArtist(query, limit = 30) }
                            .onSuccess { response ->
                                val rawArtists = response.data.orEmpty()
                                val artists = rawArtists.map { artist ->
                                    Artist(
                                        id = artist.id.toString(),
                                        name = artist.name,
                                        imageUrl = artist.picture_xl ?: artist.picture_big ?: artist.picture_medium ?: artist.picture.orEmpty(),
                                        monthlyListeners = artist.nb_fan?.takeIf { it > 0 }
                                            ?.let { "${String.format(Locale.ITALY, "%,d", it)} fan" }
                                            .orEmpty(),
                                        fanCount = artist.nb_fan ?: 0
                                    )
                                }
                                val rankedArtists = rankDeezerArtists(query, artists)
                                if (isCurrentSearch(query) && searchGeneration.get() == generation) {
                                    _searchArtistResults.value = rankedArtists.distinctBy { it.id }
                                    cacheCurrentSearch(q)
                                }
                                AppDiagnostics.log("performance", "Ricerca Deezer artisti ${android.os.SystemClock.elapsedRealtime() - startedAt}ms (${rankedArtists.size} trovati)")
                            }
                    }

                    // Standalone 100% locale: ricerca brani/album/artisti diretta tramite Deezer e iTunes
                }
            } finally {
                if (searchGeneration.get() == generation) _isSearching.value = false
            }
        }
    }

    private fun isCurrentSearch(query: String): Boolean =
        _searchQuery.value.trim().equals(query.trim(), ignoreCase = true)

    private fun mergeSearchArtistsFromTracks(tracks: List<Track>, query: String) {
        // Se la ricerca artisti Deezer ha già prodotto risultati validi,
        // NON inquiniamo la lista con i featuring dei singoli brani!
        val current = _searchArtistResults.value
        if (current.isNotEmpty()) return

        val extracted = tracks.mapNotNull { track ->
            if (track.artist.isBlank() || current.any { it.name.equals(track.artist, ignoreCase = true) }) {
                null
            } else {
                Artist(
                    id = track.artist.lowercase().replace(" ", "_"),
                    name = track.artist,
                    imageUrl = track.coverUrl,
                    monthlyListeners = "",
                    fanCount = 0
                )
            }
        }.distinctBy { it.name.toSearchNormalized() }

        if (extracted.isNotEmpty()) {
            _searchArtistResults.value = rankDeezerArtists(query, extracted)
        }
    }

    private fun cacheCurrentSearch(cacheKey: String) {
        searchResponseCache.store(
            cacheKey,
            _searchResults.value,
            _searchAlbumResults.value,
            _searchArtistResults.value,
        )
    }

    private fun schedulePrefetch(query: String, tracks: List<Track>) {
        searchPrewarmJob?.cancel()
        if (tracks.isEmpty()) return
        val maxCandidates = if (isOnWifi()) 2 else 1
        val candidates = tracks.take(maxCandidates)
        searchPrewarmJob = scope.launch(Dispatchers.IO) {
            delay(450L) // Debounce rigido a 450ms durante la digitazione
            if (isCurrentSearch(query)) {
                prewarmTracks(query, candidates)
            }
        }
    }

    fun clearQuery() = setQueryText("")

    // Mixed Entity Recent Searches
    fun loadInitialHistory(items: List<com.stavemusic.player.model.RecentSearchItem>) {
        _recentSearches.value = items
    }

    fun recordRecentSearch(item: com.stavemusic.player.model.RecentSearchItem) {
        val currentList = _recentSearches.value.toMutableList()
        currentList.removeAll { it.id == item.id }
        currentList.add(0, item)
        val updated = currentList.take(20)
        _recentSearches.value = updated
        onSaveRecentSearchTracks?.invoke(updated.mapNotNull { if (it is com.stavemusic.player.model.RecentSearchItem.TrackItem) it.track else null }) // Fallback to Room DB if needed
        onSaveRecentSearchesMixed?.invoke(updated)
    }

    fun removeRecentSearch(itemId: String) {
        val currentList = _recentSearches.value.toMutableList()
        val removed = currentList.removeAll { it.id == itemId }
        if (!removed) return
        _recentSearches.value = currentList
        onSaveRecentSearchesMixed?.invoke(currentList)
        onDeleteRecentSearchTrack?.invoke(itemId) // Legacy room cleanup if it was a track
    }

    fun removeRecentSearchTrack(track: Track) = removeRecentSearch("track_${track.id}")

    fun clearRecentSearches() {
        _recentSearches.value = emptyList()
        onClearRecentSearchTracks?.invoke()
        onSaveRecentSearchesMixed?.invoke(emptyList())
    }

    fun openSavedAlbum(album: Album) {
        _selectedAlbumDetails.value = album
        _albumDetailsError.value = null
        if (album.tracks.isNotEmpty()) {
            _albumDetailsLoading.value = false
            return
        }
        val isNumericId = album.id.isNotBlank() && album.id.all { it.isDigit() }
        if (isNumericId) {
            fetchAlbumDetails(album.id)
        } else if (album.title.isNotBlank()) {
            _albumDetailsLoading.value = true
            openAlbumForTrack(album.title, null, album.artist) {
                _albumDetailsLoading.value = false
            }
        } else {
            _albumDetailsLoading.value = false
        }
    }

    fun fetchAlbumDetails(albumId: String, force: Boolean = false) {
        if (albumId.isBlank()) {
            _albumDetailsError.value = "Album non valido."
            _albumDetailsLoading.value = false
            return
        }
        if (!force && selectedAlbumRequestId == albumId && albumDetailsJob?.isActive == true) {
            return
        }
        selectedAlbumRequestId = albumId
        albumDetailsJob?.cancel()
        val current = _selectedAlbumDetails.value
        val hasMatchingDetails = current != null && (current.id == albumId || (current.tracks.isNotEmpty() && (albumId.startsWith("album_") || albumId == "saved")))
        if (!hasMatchingDetails) {
            _selectedAlbumDetails.value = null
        }
        _albumDetailsError.value = null
        _albumDetailsLoading.value = true
        albumDetailsJob = scope.launch(ioDispatcher) {
            try {
                var album: Album? = null

                if (albumId.startsWith("single_") || albumId.startsWith("dl_album_") || albumId.startsWith("album_") || albumId == "saved") {
                    _albumDetailsLoading.value = false
                    return@launch
                }

                if (albumDetailsFetcher != null) {
                    album = albumDetailsFetcher.invoke(albumId)
                } else {
                    // 1. Direct Deezer album API (primary music source for numeric/dz_ IDs)
                    if (album == null || album.tracks.isEmpty()) {
                        try {
                            val dzAlbum = DeezerApiService.getAlbumDetails(albumId)
                            if (dzAlbum != null && dzAlbum.tracks.isNotEmpty()) {
                                album = dzAlbum
                            }
                        } catch (e: Exception) {
                            Log.w("SearchCoordinator", "Deezer album error for $albumId: ${e.message}")
                        }
                    }

                    // 3. Direct iTunes Lookup fallback (only for genuine collections matching numeric ID)
                    if (album == null || album.tracks.isEmpty()) {
                        val numericId = albumId.filter { it.isDigit() }
                        if (numericId.isNotBlank() && !albumId.startsWith("dz_")) {
                            try {
                                val itunesResp = NetworkClient.iTunesApi.lookupAlbum(numericId, country = "IT")
                                val results = itunesResp.results.orEmpty()
                                val collection = results.firstOrNull { it.wrapperType == "collection" && it.collectionId?.toString() == numericId }
                                val trackResults = results.filter { it.wrapperType == "track" && it.collectionId?.toString() == numericId }

                                if (collection != null && trackResults.isNotEmpty()) {
                                    val albumTitle = collection.collectionName ?: trackResults.firstOrNull()?.collectionName.orEmpty()
                                    val artistName = collection.artistName ?: trackResults.firstOrNull()?.artistName.orEmpty()
                                    val cover = collection.artworkUrl100?.replace("100x100bb", "600x600bb") ?: ""
                                    val releaseYear = collection.releaseDate?.take(4).orEmpty()

                                    val tracks = trackResults.map { tr ->
                                        Track(
                                            id = "itunes_${tr.trackId ?: tr.trackNumber ?: System.currentTimeMillis()}",
                                            title = tr.trackName.orEmpty(),
                                            artist = tr.artistName ?: artistName,
                                            album = albumTitle,
                                            coverUrl = cover,
                                            durationSeconds = ((tr.trackTimeMillis ?: 180000L) / 1000).toInt(),
                                            streamUrl = tr.previewUrl
                                        )
                                    }

                                    val rawType = collection.collectionType.orEmpty().lowercase()
                                    val recordType = when {
                                        rawType.contains("single") -> "single"
                                        rawType.contains("ep") -> "ep"
                                        rawType.contains("compilation") -> "compilation"
                                        else -> "album"
                                    }

                                    album = Album(
                                        id = albumId,
                                        title = albumTitle,
                                        artist = artistName,
                                        coverUrl = cover,
                                        releaseYear = releaseYear,
                                        recordType = recordType,
                                        tracks = tracks
                                    )
                                }
                            } catch (e: Exception) {
                                Log.w("SearchCoordinator", "iTunes lookup error for $albumId: ${e.message}")
                            }
                        }
                    }

                    // 4. Guaranteed Search Fallback: if we have title & artist, search tracks strictly matching this album
                    if (album == null || album.tracks.isEmpty()) {
                        val currentMeta = _selectedAlbumDetails.value
                        val searchQuery = if (currentMeta != null && currentMeta.title.isNotBlank()) {
                            val t = currentMeta.title.trim()
                            if (t.equals(albumId, ignoreCase = true) || t.all { it.isDigit() } || t.startsWith("MPREb_")) {
                                null
                            } else {
                                "${currentMeta.artist} $t".trim()
                            }
                        } else {
                            null
                        }
                        if (!searchQuery.isNullOrBlank() && currentMeta != null) {
                            try {
                                val searchedTracks = DeezerApiService.searchTracks(searchQuery, limit = 25)
                                val matchingTracks = searchedTracks.filter { tr ->
                                    val artistMatches = currentMeta.artist.isNotBlank() &&
                                        (tr.artist.contains(currentMeta.artist, ignoreCase = true) ||
                                         currentMeta.artist.contains(tr.artist, ignoreCase = true))
                                    val albumMatches = currentMeta.title.isNotBlank() &&
                                        (tr.album.equals(currentMeta.title, ignoreCase = true) ||
                                         tr.album.contains(currentMeta.title, ignoreCase = true) ||
                                         currentMeta.title.contains(tr.album, ignoreCase = true))
                                    artistMatches && albumMatches
                                }
                                if (matchingTracks.isNotEmpty()) {
                                    album = Album(
                                        id = albumId,
                                        title = currentMeta.title,
                                        artist = currentMeta.artist,
                                        coverUrl = currentMeta.coverUrl.ifBlank { matchingTracks.firstOrNull()?.coverUrl.orEmpty() },
                                        releaseYear = currentMeta.releaseYear,
                                        tracks = matchingTracks
                                    )
                                }
                            } catch (e: Exception) {
                                Log.w("SearchCoordinator", "Search fallback for album failed: ${e.message}")
                            }
                        }
                    }
                }

                if (selectedAlbumRequestId != albumId) return@launch

                if (album != null && album.tracks.isNotEmpty()) {
                    _selectedAlbumDetails.value = album
                    if (isAlbumSaved(album)) {
                        onAlbumSavedUpdated(album)
                    }
                } else if (_selectedAlbumDetails.value == null || _selectedAlbumDetails.value?.tracks.isNullOrEmpty()) {
                    _albumDetailsError.value = "Nessun brano trovato per questo album."
                }
            } catch (e: Exception) {
                Log.e("SearchCoordinator", "Error fetching album details: ${e.message}")
                if (e !is CancellationException && selectedAlbumRequestId == albumId) {
                    _albumDetailsError.value = "Impossibile caricare l'album. Controlla la connessione e riprova."
                }
            } finally {
                if (selectedAlbumRequestId == albumId) _albumDetailsLoading.value = false
            }
        }
    }

    private var selectArtistJob: kotlinx.coroutines.Job? = null

    fun selectArtist(artist: Artist) {
        // Race Condition Guard: cancella qualsiasi richiesta in volo del profilo precedente
        selectArtistJob?.cancel()

        val incomingId = artist.id.trim()
        val incomingName = artist.name.trim()
        val cleanName = cleanArtistName(
            if (incomingName.isNotBlank() && incomingName != incomingId) incomingName else incomingId
        )
        val nameIsUnknown = incomingName.isBlank() || incomingName == incomingId

        _selectedArtistDetails.value = if (nameIsUnknown) {
            artist.copy(name = cleanName.ifBlank { "Caricamento…" })
        } else {
            artist.copy(name = cleanName)
        }
        _artistTracks.value = emptyList()
        _featuringTracks.value = emptyList()
        _artistAlbums.value = emptyList()

        selectArtistJob = scope.launch(Dispatchers.IO) {
            // 1. Id Deezer numerico → endpoint dedicati (discografia completa e corretta).
            val deezerId = incomingId.toLongOrNull()
            if (deezerId != null && deezerId > 0L) {
                // Recupera profilo ufficiale direttamente dall'endpoint /artist/{id} di Deezer
                val artistInfo = DeezerApiService.getArtistDetails(deezerId).getOrNull()
                val top = DeezerApiService.getArtistTopTracks(deezerId, limit = 50).getOrNull().orEmpty()
                val albums = DeezerApiService.getArtistAlbums(deezerId, limit = 50).getOrNull().orEmpty()
                if (artistInfo != null || top.isNotEmpty() || albums.isNotEmpty()) {
                    // CRITICO: Il nome e l'immagine provengono SEMPRE dal profilo Deezer dell'artista
                    // o dal nome pulito, MAI da top.firstOrNull()?.artist che potrebbe essere un collaboratore
                    // (es. Kid Yugi il cui brano #1 su Deezer è "Babyface" di Shiva)!
                    val resolvedName = artistInfo?.name?.takeIf { it.isNotBlank() }
                        ?: cleanName.ifBlank { incomingId }
                    val resolvedPicture = artistInfo?.pictureXl
                        ?: artistInfo?.pictureBig
                        ?: artistInfo?.pictureMedium
                        ?: artist.imageUrl.ifBlank { top.firstOrNull { it.artistId == incomingId }?.coverUrl.orEmpty() }
                    val resolvedListeners = artistInfo?.nbFan?.takeIf { it > 0 }
                        ?.let { "${String.format(java.util.Locale.ITALY, "%,d", it)} fan" }
                        ?: artist.monthlyListeners

                    _selectedArtistDetails.value = Artist(
                        id = incomingId,
                        name = resolvedName,
                        imageUrl = resolvedPicture,
                        monthlyListeners = resolvedListeners,
                    )

                    // Partiziona i brani: brani primari dell'artista vs brani in collaborazione/featuring
                    val normTarget = DeezerApiService.normalizeArtistName(resolvedName)
                    val ownTracks = mutableListOf<Track>()
                    val featTracks = mutableListOf<Track>()
                    for (t in top) {
                        val trackArtistNorm = DeezerApiService.normalizeArtistName(t.artist)
                        val isOwn = (t.artistId?.isNotBlank() == true && t.artistId == incomingId) ||
                            trackArtistNorm == normTarget ||
                            trackArtistNorm.startsWith(normTarget)
                        if (isOwn) {
                            ownTracks.add(t)
                        } else {
                            featTracks.add(t)
                        }
                    }

                    _artistTracks.value = if (ownTracks.isNotEmpty()) ownTracks else top
                    _featuringTracks.value = featTracks
                    _artistAlbums.value = albums.map { it.copy(artist = resolvedName) }
                    return@launch
                }
            }

            // 2. Risoluzione per nome: prima Deezer (discografia completa), poi fallback backend/iTunes.
            val nameForSearch = cleanName
            if (nameForSearch.isNotBlank()) {
                val deezerNameId = runCatching { DeezerApiService.searchArtistId(nameForSearch) }.getOrNull()
                if (deezerNameId != null && deezerNameId > 0L) {
                    val artistInfo = DeezerApiService.getArtistDetails(deezerNameId).getOrNull()
                    val top = DeezerApiService.getArtistTopTracks(deezerNameId, limit = 50).getOrNull().orEmpty()
                    val albums = DeezerApiService.getArtistAlbums(deezerNameId, limit = 50).getOrNull().orEmpty()
                    if (artistInfo != null || top.isNotEmpty() || albums.isNotEmpty()) {
                        val resolvedName = artistInfo?.name?.takeIf { it.isNotBlank() }
                            ?: nameForSearch
                        val resolvedPicture = artistInfo?.pictureXl
                            ?: artistInfo?.pictureBig
                            ?: artistInfo?.pictureMedium
                            ?: artist.imageUrl.ifBlank { top.firstOrNull { it.artistId == deezerNameId.toString() }?.coverUrl.orEmpty() }
                        val resolvedListeners = artistInfo?.nbFan?.takeIf { it > 0 }
                            ?.let { "${String.format(java.util.Locale.ITALY, "%,d", it)} fan" }
                            ?: artist.monthlyListeners

                        _selectedArtistDetails.value = Artist(
                            id = deezerNameId.toString(),
                            name = resolvedName,
                            imageUrl = resolvedPicture,
                            monthlyListeners = resolvedListeners,
                        )

                        val normTarget = DeezerApiService.normalizeArtistName(resolvedName)
                        val ownTracks = mutableListOf<Track>()
                        val featTracks = mutableListOf<Track>()
                        for (t in top) {
                            val trackArtistNorm = DeezerApiService.normalizeArtistName(t.artist)
                            val isOwn = (t.artistId?.isNotBlank() == true && t.artistId == deezerNameId.toString()) ||
                                trackArtistNorm == normTarget ||
                                trackArtistNorm.startsWith(normTarget)
                            if (isOwn) {
                                ownTracks.add(t)
                            } else {
                                featTracks.add(t)
                            }
                        }

                        _artistTracks.value = if (ownTracks.isNotEmpty()) ownTracks else top
                        _featuringTracks.value = featTracks
                        _artistAlbums.value = albums.map { it.copy(artist = resolvedName) }
                        return@launch
                    }
                }
            }

            // 3. Fallback: Deezer tracks + iTunes albums per nome (validato e filtrato per artista).
            val tracks = runCatching {
                DeezerApiService.searchTracks(nameForSearch, limit = 30)
            }.getOrDefault(emptyList())
            _artistTracks.value = tracks
            val albums = runCatching {
                NetworkClient.iTunesApi.searchAlbums(
                    term = nameForSearch,
                    limit = 25,
                    attribute = "artistTerm"
                ).results.orEmpty()
                    .filter { result ->
                        val itunesArtist = result.artistName.orEmpty().trim()
                        itunesArtist.equals(nameForSearch, ignoreCase = true) ||
                            itunesArtist.startsWith(nameForSearch, ignoreCase = true) ||
                            nameForSearch.startsWith(itunesArtist, ignoreCase = true)
                    }
                    .map {
                        Album(
                            id = it.collectionId.toString(),
                            title = it.collectionName.orEmpty(),
                            artist = it.artistName.orEmpty(),
                            coverUrl = it.artworkUrl100?.replace("100x100bb", "600x600bb").orEmpty(),
                            releaseYear = it.releaseDate?.take(4).orEmpty(),
                        )
                    }
            }.getOrDefault(emptyList())
            _artistAlbums.value = albums
        }
    }

    private fun levenshteinDistance(s1: String, s2: String): Int {
        val dp = IntArray(s2.length + 1) { it }
        for (i in 1..s1.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..s2.length) {
                val temp = dp[j]
                dp[j] = if (s1[i - 1] == s2[j - 1]) prev else 1 + minOf(prev, minOf(dp[j], dp[j - 1]))
                prev = temp
            }
        }
        return dp[s2.length]
    }

    private fun titleSimilarity(s1: String, s2: String): Double {
        val a = s1.trim().lowercase()
        val b = s2.trim().lowercase()
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a.contains(b) || b.contains(a)) {
            val ratio = minOf(a.length, b.length).toDouble() / maxOf(a.length, b.length).toDouble()
            return maxOf(ratio, 0.5)
        }
        val wordsA = a.split(Regex("\\W+")).filter { it.isNotBlank() }.toSet()
        val wordsB = b.split(Regex("\\W+")).filter { it.isNotBlank() }.toSet()
        val overlap = if (wordsA.isNotEmpty() && wordsB.isNotEmpty()) {
            wordsA.intersect(wordsB).size.toDouble() / wordsA.union(wordsB).size.toDouble()
        } else 0.0
        val maxLen = maxOf(a.length, b.length)
        val levSim = 1.0 - (levenshteinDistance(a, b).toDouble() / maxLen.toDouble())
        return maxOf(overlap, levSim)
    }

    fun openAlbumForTrack(track: Track, onAlbumFound: (albumId: String) -> Unit) {
        val directAlbumId = track.albumId?.takeIf { it.isNotBlank() }
        if (directAlbumId != null && !directAlbumId.startsWith("single_")) {
            fetchAlbumDetails(directAlbumId)
            onAlbumFound(directAlbumId)
            return
        }

        val isSingle = track.album.isBlank() ||
            track.album.equals("Single", ignoreCase = true) ||
            track.album.equals("Brano Singolo", ignoreCase = true) ||
            track.album.equals(track.title, ignoreCase = true) ||
            track.album.startsWith("${track.title} - Single", ignoreCase = true)

        // Fast-path rimosso per permettere la ricerca di singoli/album ufficiali su Deezer/YouTube
        // (Risolve il bug: l'album sfaciolate mixtape, al suo interno c'e l'album sfaciolate mixtape)

        scope.launch {
            try {
                var foundAlbumId: String? = null
                val cleanArtist = cleanArtistName(track.artist)
                val targetAlbumName = if (isSingle || track.album.isBlank()) track.title else track.album
                val query = "$cleanArtist ${track.title}".trim()

                // 1. First attempt: search track in Deezer to find authentic album release ID
                try {
                    val dzTracks = DeezerApiService.searchTracks(query, limit = 5)
                    val matchedTrack = dzTracks.firstOrNull {
                        val titleSim = titleSimilarity(it.title, track.title)
                        val artistMatches = it.artist.contains(cleanArtist, ignoreCase = true) ||
                            cleanArtist.contains(it.artist, ignoreCase = true)
                        (titleSim >= 0.55 || it.title.equals(track.title, ignoreCase = true)) && artistMatches
                    }
                    if (matchedTrack != null && !matchedTrack.albumId.isNullOrBlank()) {
                        foundAlbumId = matchedTrack.albumId
                    }
                } catch (e: Exception) {
                    Log.w("SearchCoordinator", "Deezer track search in openAlbumForTrack failed: ${e.message}")
                }

                // 2. Direct Deezer album search (fast and exact for Deezer catalog)
                if (foundAlbumId == null) {
                    try {
                        val dzAlbums = DeezerApiService.searchAlbums("$cleanArtist $targetAlbumName", limit = 10)
                        val matchedDzAlbum = pickBestAlbumMatch(dzAlbums, targetAlbumName, cleanArtist)
                        if (matchedDzAlbum != null && matchedDzAlbum.id.isNotBlank()) {
                            foundAlbumId = matchedDzAlbum.id
                        }
                    } catch (e: Exception) {
                        Log.w("SearchCoordinator", "Deezer album search in openAlbumForTrack failed: ${e.message}")
                    }
                }

                // 3. iTunes search fallback
                if (foundAlbumId == null) {
                    val albumQuery = "$cleanArtist $targetAlbumName".trim()
                    val itunesResults = runCatching {
                        NetworkClient.iTunesApi.searchAlbums(albumQuery, limit = 10).results.orEmpty()
                    }.getOrDefault(emptyList())
                    val itunesAlbums = itunesResults.map {
                        Album(
                            id = it.collectionId.toString(),
                            title = it.collectionName.orEmpty(),
                            artist = it.artistName.orEmpty(),
                            coverUrl = it.artworkUrl100?.replace("100x100bb", "600x600bb").orEmpty(),
                            releaseYear = it.releaseDate?.take(4).orEmpty()
                        )
                    }
                    foundAlbumId = pickBestAlbumMatch(itunesAlbums, targetAlbumName, cleanArtist)?.id
                }

                // 3. If verified album exists, load it
                if (foundAlbumId != null) {
                    fetchAlbumDetails(foundAlbumId)
                    withContext(Dispatchers.Main) {
                        onAlbumFound(foundAlbumId)
                    }
                } else {
                    // 4. Album Fallback: synthesize clean album with genuine track metadata
                    val fallbackTitle = track.album.ifBlank { track.title }
                    val fallbackAlbum = Album(
                        id = "single_${track.id}",
                        title = fallbackTitle,
                        artist = track.artist,
                        coverUrl = track.coverUrl,
                        releaseYear = "",
                        recordType = "album",
                        tracks = listOf(track)
                    )
                    withContext(Dispatchers.Main) {
                        _selectedAlbumDetails.value = fallbackAlbum
                        _albumDetailsLoading.value = false
                        _albumDetailsError.value = null
                        onAlbumFound(fallbackAlbum.id)
                    }
                }
            } catch (e: Exception) {
                Log.e("SearchCoordinator", "Error opening album for track: ${e.message}", e)
                val fallbackAlbum = Album(
                    id = "single_${track.id}",
                    title = track.album.ifBlank { track.title },
                    artist = track.artist,
                    coverUrl = track.coverUrl,
                    releaseYear = "",
                    recordType = "album",
                    tracks = listOf(track)
                )
                withContext(Dispatchers.Main) {
                    _selectedAlbumDetails.value = fallbackAlbum
                    _albumDetailsLoading.value = false
                    _albumDetailsError.value = null
                    onAlbumFound(fallbackAlbum.id)
                }
            }
        }
    }

    private fun pickBestAlbumMatch(albums: List<Album>, targetAlbum: String, expectedArtist: String): Album? {
        if (albums.isEmpty()) return null
        val target = targetAlbum.trim().lowercase()
        val expected = expectedArtist.trim().lowercase()

        val artistMatchingAlbums = albums.filter {
            val a = it.artist.trim().lowercase()
            a.contains(expected) || expected.contains(a) || expected.split(Regex("[,&]")).any { part -> a.contains(part.trim()) }
        }.ifEmpty { albums }

        return artistMatchingAlbums.firstOrNull { it.title.trim().equals(target, ignoreCase = true) }
            ?: artistMatchingAlbums.firstOrNull { it.title.trim().lowercase().startsWith(target) }
            ?: artistMatchingAlbums.map { it to titleSimilarity(it.title, targetAlbum) }
                .filter { it.second >= 0.55 }
                .maxByOrNull { it.second }
                ?.first
    }

    fun openAlbumForTrack(albumName: String, fallbackTrackAlbum: String? = null, artistName: String? = null, onAlbumFound: (albumId: String) -> Unit) {
        val albumClean = albumName.ifBlank { fallbackTrackAlbum ?: return }
        val isSingle = albumClean.equals("Single", ignoreCase = true)
        val targetTitle = if (isSingle && !fallbackTrackAlbum.isNullOrBlank() && !fallbackTrackAlbum.equals("Single", ignoreCase = true)) {
            fallbackTrackAlbum
        } else {
            albumClean
        }
        val syntheticTrack = Track(
            id = "synth_${System.currentTimeMillis()}",
            title = targetTitle,
            artist = artistName.orEmpty(),
            album = albumClean,
            coverUrl = "",
            durationSeconds = 0
        )
        openAlbumForTrack(syntheticTrack, onAlbumFound)
    }

    fun retryAlbumDetails() {
        selectedAlbumRequestId?.let { fetchAlbumDetails(it, force = true) }
    }

    fun shutdown() {
        executeSearchJob?.cancel()
        localSearchJob?.cancel()
        searchJob?.cancel()
        searchPrewarmJob?.cancel()
        albumDetailsJob?.cancel()
        selectArtistJob?.cancel()
    }

    companion object {
        const val SEARCH_DEBOUNCE_MS = 450L

        fun cleanArtistName(rawName: String): String = DeezerApiService.cleanArtistName(rawName)
    }
}
