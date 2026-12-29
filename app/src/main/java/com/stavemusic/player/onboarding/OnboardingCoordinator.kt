package com.stavemusic.player.onboarding

import android.util.Log
import com.stavemusic.player.model.Artist
import com.stavemusic.player.network.DeezerArtistData
import com.stavemusic.player.network.NetworkClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class OnboardingCoordinator(
    private val scope: CoroutineScope,
    private val onOnboardingComplete: (name: String, avatarUrl: String, selectedArtists: List<Artist>) -> Unit,
) {
    private val _onboardingCompleted = MutableStateFlow<Boolean?>(null)
    val onboardingCompleted: StateFlow<Boolean?> = _onboardingCompleted.asStateFlow()

    // Popolato istantaneamente con gli artisti curati pre-risolti: zero attesa e zero thread bloccati
    private val _onboardingArtists = MutableStateFlow<List<Artist>>(DEFAULT_CURATED_ARTISTS)
    val onboardingArtists: StateFlow<List<Artist>> = _onboardingArtists.asStateFlow()

    private val _searchResults = MutableStateFlow<List<Artist>>(emptyList())
    val searchResults: StateFlow<List<Artist>> = _searchResults.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private var searchJob: Job? = null

    fun setInitialCompleted(completed: Boolean) {
        _onboardingCompleted.value = completed
    }

    fun loadOnboardingArtists() {
        if (_onboardingArtists.value.isEmpty()) {
            _onboardingArtists.value = DEFAULT_CURATED_ARTISTS
        }
    }

    private fun isValidPicture(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        if (url.contains("d41d8cd98f00b204e9800998ecf8427e", ignoreCase = true)) return false
        if (url.contains("/artist//")) return false
        return true
    }

    private fun extractDeezerPicture(item: DeezerArtistData?): String? {
        if (item == null) return null
        val candidates = listOfNotNull(item.picture_xl, item.picture_big, item.picture_medium, item.picture)
        return candidates.firstOrNull { isValidPicture(it) }
    }

    fun searchArtists(query: String) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            searchJob?.cancel()
            _searchResults.value = emptyList()
            _isSearching.value = false
            return
        }

        // 1. Risultati istantanei locali dagli artisti curati (zero latenza)
        val localMatches = DEFAULT_CURATED_ARTISTS.filter {
            it.name.contains(trimmed, ignoreCase = true)
        }
        if (localMatches.isNotEmpty()) {
            _searchResults.value = localMatches
        }

        searchJob?.cancel()
        searchJob = scope.launch(Dispatchers.IO) {
            _isSearching.value = true
            delay(250) // Debounce per evitare chiamate a raffica durante la digitazione
            try {
                val results = ArrayList(localMatches)

                // 2. Ricerca su Deezer API (singola query non bloccante)
                runCatching {
                    val res = NetworkClient.deezerApi.searchArtist(trimmed)
                    val candidates = res.data.orEmpty().sortedByDescending { it.nb_fan ?: 0 }
                    candidates.take(15).forEach { item ->
                        val img = extractDeezerPicture(item).orEmpty()
                        val artist = Artist(
                            id = item.id.toString(),
                            name = item.name,
                            imageUrl = img,
                            monthlyListeners = item.nb_fan?.let { "$it fan" }.orEmpty()
                        )
                        if (results.none { it.name.equals(artist.name, ignoreCase = true) }) {
                            results.add(artist)
                        }
                    }
                }.onFailure { Log.w("OnboardingCoordinator", "Deezer artist search failed: ${it.message}") }

                // 3. Fallback singolo su iTunes solo se non ci sono risultati
                if (results.isEmpty()) {
                    runCatching {
                        val itunesRes = NetworkClient.iTunesApi.searchAlbums(trimmed, limit = 8)
                        itunesRes.results.orEmpty().forEach { album ->
                            val artistName = album.artistName.orEmpty()
                            if (artistName.isNotBlank() && results.none { it.name.equals(artistName, ignoreCase = true) }) {
                                results.add(
                                    Artist(
                                        id = "itunes_${album.collectionId}_${artistName.lowercase().replace(' ', '_')}",
                                        name = artistName,
                                        imageUrl = album.artworkUrl100?.replace("100x100bb", "600x600bb").orEmpty(),
                                        monthlyListeners = ""
                                    )
                                )
                            }
                        }
                    }.onFailure { Log.w("OnboardingCoordinator", "iTunes artist search fallback failed: ${it.message}") }
                }

                _searchResults.value = results.distinctBy { it.name.lowercase().trim() }
            } catch (e: Exception) {
                Log.e("OnboardingCoordinator", "Error searching artists: ${e.message}")
            } finally {
                _isSearching.value = false
            }
        }
    }

    fun completeOnboarding(name: String, avatarUrl: String, selectedArtists: List<Artist>) {
        _onboardingCompleted.value = true
        onOnboardingComplete(name, avatarUrl, selectedArtists)
    }

    fun shutdown() {
        searchJob?.cancel()
        searchJob = null
    }

    companion object {
        val ONBOARDING_ARTIST_NAMES = listOf(
            "Sfera Ebbasta", "Lazza", "Geolier", "Annalisa", "Mahmood", "Elodie", "Marracash", "Ultimo",
            "Kid Yugi", "Tedua", "Tony Boy", "Capo Plaza", "Shiva", "Guè", "Rose Villain", "Blanco",
            "Billie Eilish", "Kendrick Lamar", "Sabrina Carpenter", "Bruno Mars", "Lady Gaga", "Ariana Grande", "Post Malone", "Travis Scott", "The Weeknd", "Drake", "Taylor Swift", "Eminem"
        )

        // Artisti curati pre-risolti con immagini CDN Deezer ad alta fedeltà e conteggio fan reale
        val DEFAULT_CURATED_ARTISTS = listOf(
            Artist(id = "7371074", name = "Sfera Ebbasta", imageUrl = "https://cdn-images.dzcdn.net/images/artist/75f3017d20017de3a022b3c02293ac75/250x250-000000-80-0-0.jpg", monthlyListeners = "201236 fan"),
            Artist(id = "1288678", name = "Lazza", imageUrl = "https://cdn-images.dzcdn.net/images/artist/4f8c16c79e657f37d547017120e21732/250x250-000000-80-0-0.jpg", monthlyListeners = "94409 fan"),
            Artist(id = "48975581", name = "Geolier", imageUrl = "https://cdn-images.dzcdn.net/images/artist/797851c7f80f9e118663e460d4525b36/250x250-000000-80-0-0.jpg", monthlyListeners = "72994 fan"),
            Artist(id = "245432", name = "Annalisa", imageUrl = "https://cdn-images.dzcdn.net/images/artist/8f252bcb095a6c5aa956d5c2ce1bf214/250x250-000000-80-0-0.jpg", monthlyListeners = "119906 fan"),
            Artist(id = "4446887", name = "Mahmood", imageUrl = "https://cdn-images.dzcdn.net/images/artist/250db37d6ab4242eaa21de5fdc308ced/250x250-000000-80-0-0.jpg", monthlyListeners = "75148 fan"),
            Artist(id = "145693", name = "ELODIE", imageUrl = "https://cdn-images.dzcdn.net/images/artist/3321bb134401072d3203b8fc66a8b69a/250x250-000000-80-0-0.jpg", monthlyListeners = "67288 fan"),
            Artist(id = "75618", name = "Marracash", imageUrl = "https://cdn-images.dzcdn.net/images/artist/1e89869c0db662b53cbecd2160db2021/250x250-000000-80-0-0.jpg", monthlyListeners = "314880 fan"),
            Artist(id = "1319138", name = "Ultimo", imageUrl = "https://cdn-images.dzcdn.net/images/artist/dc066fee1debf372c220a3540226d8b0/250x250-000000-80-0-0.jpg", monthlyListeners = "119538 fan"),
            Artist(id = "139795852", name = "Kid Yugi", imageUrl = "https://cdn-images.dzcdn.net/images/artist/c50aab919b3955fd6989a699fd024e04/250x250-000000-80-0-0.jpg", monthlyListeners = "14686 fan"),
            Artist(id = "10666539", name = "Tedua", imageUrl = "https://cdn-images.dzcdn.net/images/artist/59ddc7d648291539a72737cee984af39/250x250-000000-80-0-0.jpg", monthlyListeners = "66564 fan"),
            Artist(id = "3501141", name = "Tony Boy", imageUrl = "https://cdn-images.dzcdn.net/images/artist/4c4786268f4ec65aed6739b8523141b9/250x250-000000-80-0-0.jpg", monthlyListeners = "8704 fan"),
            Artist(id = "9375398", name = "Capo Plaza", imageUrl = "https://cdn-images.dzcdn.net/images/artist/7e53caad5d69e73742fbbb48533d73fe/250x250-000000-80-0-0.jpg", monthlyListeners = "116074 fan"),
            Artist(id = "2936", name = "Shiva", imageUrl = "https://cdn-images.dzcdn.net/images/artist/bbe67da019a27d5d106c809161bfe13f/250x250-000000-80-0-0.jpg", monthlyListeners = "91826 fan"),
            Artist(id = "5893334", name = "Guè", imageUrl = "https://cdn-images.dzcdn.net/images/artist/248dfd15b164cdb63d488392f6db4c78/250x250-000000-80-0-0.jpg", monthlyListeners = "48781 fan"),
            Artist(id = "10688385", name = "Rose Villain", imageUrl = "https://cdn-images.dzcdn.net/images/artist/22badaf605b38bbb9ee898046b6e386a/250x250-000000-80-0-0.jpg", monthlyListeners = "12071 fan"),
            Artist(id = "144139182", name = "Blanco", imageUrl = "https://cdn-images.dzcdn.net/images/artist/7187701aa7992fc770f66e9a5df741bf/250x250-000000-80-0-0.jpg", monthlyListeners = "48091 fan"),
            Artist(id = "9635624", name = "Billie Eilish", imageUrl = "https://cdn-images.dzcdn.net/images/artist/8eab1a9a644889aabaca1e193e05f984/250x250-000000-80-0-0.jpg", monthlyListeners = "9239507 fan"),
            Artist(id = "525046", name = "Kendrick Lamar", imageUrl = "https://cdn-images.dzcdn.net/images/artist/be0a7c550567f4af0ed202d7235b74d6/250x250-000000-80-0-0.jpg", monthlyListeners = "6162661 fan"),
            Artist(id = "1176900", name = "Sabrina Carpenter", imageUrl = "https://cdn-images.dzcdn.net/images/artist/4a9cdc7737e2a0e59b4917b47884b859/250x250-000000-80-0-0.jpg", monthlyListeners = "1806753 fan"),
            Artist(id = "429675", name = "Bruno Mars", imageUrl = "https://cdn-images.dzcdn.net/images/artist/90f0b5b11df4f87ee878f38569b5995b/250x250-000000-80-0-0.jpg", monthlyListeners = "12763164 fan"),
            Artist(id = "75491", name = "Lady Gaga", imageUrl = "https://cdn-images.dzcdn.net/images/artist/7565262f7661b0d762621a8d69ba6f49/250x250-000000-80-0-0.jpg", monthlyListeners = "9258208 fan"),
            Artist(id = "1562681", name = "Ariana Grande", imageUrl = "https://cdn-images.dzcdn.net/images/artist/721d8fab84b315502de422b8d0901509/250x250-000000-80-0-0.jpg", monthlyListeners = "13413850 fan"),
            Artist(id = "7543848", name = "Post Malone", imageUrl = "https://cdn-images.dzcdn.net/images/artist/a5a8cca44e7eab2db7d44e039bed2574/250x250-000000-80-0-0.jpg", monthlyListeners = "4196904 fan"),
            Artist(id = "4495513", name = "Travis Scott", imageUrl = "https://cdn-images.dzcdn.net/images/artist/8d8316146026d7e6ce377e314536df62/250x250-000000-80-0-0.jpg", monthlyListeners = "3133463 fan"),
            Artist(id = "4050205", name = "The Weeknd", imageUrl = "https://cdn-images.dzcdn.net/images/artist/581693b4724a7fcfa754455101e13a44/250x250-000000-80-0-0.jpg", monthlyListeners = "14658039 fan"),
            Artist(id = "246791", name = "Drake", imageUrl = "https://cdn-images.dzcdn.net/images/artist/eb0ed5b21d1ea5af021fc074ded0e91f/250x250-000000-80-0-0.jpg", monthlyListeners = "24071467 fan"),
            Artist(id = "12246", name = "Taylor Swift", imageUrl = "https://cdn-images.dzcdn.net/images/artist/e528e270424103b527f8a27ac625563b/250x250-000000-80-0-0.jpg", monthlyListeners = "12708389 fan"),
            Artist(id = "13", name = "Eminem", imageUrl = "https://cdn-images.dzcdn.net/images/artist/0f30bbd33a680030054af004d698d6ac/250x250-000000-80-0-0.jpg", monthlyListeners = "19093087 fan")
        )
    }
}
