package com.stavemusic.player.explore

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.CuratedPlaylist
import com.stavemusic.player.model.CuratedSection
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.network.DeezerApiService
import com.stavemusic.player.network.NetworkClient
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

class ExploreCoordinator(
    private val scope: CoroutineScope,
    private val context: Context,
    private val prefs: SharedPreferences? = null,
    private val gson: Gson = Gson()
) {
    companion object {
        private const val TAG = "ExploreCoordinator"
        private const val PREFS_CHARTS_IT = "explore_charts_it_v8"
        private const val PREFS_CHARTS_GLOBAL = "explore_charts_global_v8"
        private const val PREFS_CURATED_SECTIONS = "explore_curated_sections_v8"

        // SWR timestamp keys — age > 15m triggers a silent background refresh, TTL 1h
        private const val PREFS_CHARTS_IT_TS = "explore_charts_it_v8_ts"
        private const val PREFS_CHARTS_GLOBAL_TS = "explore_charts_global_v8_ts"
        private const val PREFS_CURATED_TS = "explore_curated_v8_ts"
        private const val CACHE_TTL_MS = 60 * 60 * 1000L // 1 hour
        private const val BACKGROUND_REVALIDATE_THRESHOLD_MS = 15 * 60 * 1000L // 15 minutes

        private const val LEGACY_PREFS_CHARTS_IT_V7 = "explore_charts_it_v7"
        private const val LEGACY_PREFS_CHARTS_GLOBAL_V7 = "explore_charts_global_v7"
        private const val LEGACY_PREFS_CURATED_SECTIONS_V7 = "explore_curated_sections_v7"
        private const val LEGACY_PREFS_CHARTS_IT_V7_TS = "explore_charts_it_v7_ts"
        private const val LEGACY_PREFS_CHARTS_GLOBAL_V7_TS = "explore_charts_global_v7_ts"
        private const val LEGACY_PREFS_CURATED_V7_TS = "explore_curated_v7_ts"

        private const val LEGACY_PREFS_CHARTS_IT_V6 = "explore_charts_it_v6"
        private const val LEGACY_PREFS_CHARTS_GLOBAL_V6 = "explore_charts_global_v6"
        private const val LEGACY_PREFS_CURATED_SECTIONS_V6 = "explore_curated_sections_v6"
        private const val LEGACY_PREFS_CHARTS_IT_V6_TS = "explore_charts_it_v6_ts"
        private const val LEGACY_PREFS_CHARTS_GLOBAL_V6_TS = "explore_charts_global_v6_ts"
        private const val LEGACY_PREFS_CURATED_V6_TS = "explore_curated_v6_ts"

        private const val LEGACY_PREFS_CHARTS_IT_V5 = "explore_charts_it_v5"
        private const val LEGACY_PREFS_CHARTS_GLOBAL_V5 = "explore_charts_global_v5"
        private const val LEGACY_PREFS_CURATED_SECTIONS_V5 = "explore_curated_sections_v5"
        private const val LEGACY_PREFS_CHARTS_IT_V5_TS = "explore_charts_it_v5_ts"
        private const val LEGACY_PREFS_CHARTS_GLOBAL_V5_TS = "explore_charts_global_v5_ts"
        private const val LEGACY_PREFS_CURATED_V5_TS = "explore_curated_v5_ts"

        private const val LEGACY_PREFS_CHARTS_IT_V4 = "explore_charts_it_v4"
        private const val LEGACY_PREFS_CHARTS_GLOBAL_V4 = "explore_charts_global_v4"
        private const val LEGACY_PREFS_CURATED_SECTIONS_V4 = "explore_curated_sections_v4"

        private const val LEGACY_PREFS_CHARTS_IT_V3 = "explore_charts_it_v3"
        private const val LEGACY_PREFS_CHARTS_GLOBAL_V3 = "explore_charts_global_v3"
        private const val LEGACY_PREFS_CURATED_SECTIONS_V3 = "explore_curated_sections_v3"

        private const val LEGACY_PREFS_CHARTS_IT = "explore_charts_it_v2"
        private const val LEGACY_PREFS_CHARTS_GLOBAL = "explore_charts_global_v2"
        private const val LEGACY_PREFS_CURATED_SECTIONS = "explore_curated_sections_v2"

        val DEFAULT_CURATED_SECTIONS = listOf(
            CuratedSection(
                id = "sec_charts",
                title = "🏆 Classifiche Top",
                subtitle = "I brani più ascoltati del momento in Italia e nel mondo",
                playlists = listOf(
                    CuratedPlaylist(
                        id = "chart_it",
                        title = "Top 50 Italia",
                        description = "I 50 brani più ascoltati in Italia oggi · Classifica Ufficiale",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/99a09b06bcabba31bafbe095740085c4/1000x1000-000000-80-0-0.jpg",
                        category = "Classifiche",
                        trackCount = 50,
                        source = "deezer_playlist_1116187241",
                        featuredArtists = "Drake, STELLA LEFTY, Taylor Swift, Tame Impala, Olivia Dean"
                    ),
                    CuratedPlaylist(
                        id = "chart_global",
                        title = "Top 50 Global",
                        description = "Le hit planetarie più ascoltate al mondo",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/0b92c2f9e94a1a3650f0de769c4fc07c/1000x1000-000000-80-0-0.jpg",
                        category = "Classifiche",
                        trackCount = 100,
                        source = "deezer_playlist_3155776842",
                        featuredArtists = "STELLA LEFTY, Ella Langley, Taylor Swift, Drake, Tame Impala"
                    ),
                    CuratedPlaylist(
                        id = "curated_viral",
                        title = "Viral Hits 2026",
                        description = "I trend più virali e le canzoni più condivise sui social",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/fe9d6edfc5f831a0c18d753e2cfb9390/1000x1000-000000-80-0-0.jpg",
                        category = "Classifiche",
                        trackCount = 80,
                        source = "deezer_playlist_4403076402",
                        featuredArtists = "Dua Lipa, Tame Impala, KAROL G, Steve Lacy, Elderbrook"
                    ),
                    CuratedPlaylist(
                        id = "curated_top_hits",
                        title = "Hit del Momento",
                        description = "I brani più trasmessi in radio e più in voga",
                        coverUrl = "https://cdn-images.dzcdn.net/images/cover/a9ad758d4dfec10eb063838b653622e4-e72bc579cfd37561e5c157b07584c86c-4dda41bda4b7bef0bdef9acd9973338d-51b6ef1d918a9a0dced1e7bccb7bb741/1000x1000-000000-80-0-0.jpg",
                        category = "Classifiche",
                        trackCount = 100,
                        source = "deezer_playlist_14788549583",
                        featuredArtists = "Olly, ANNA, Ernia, Alfa, Pinguini Tattici Nucleari"
                    )
                )
            ),
            CuratedSection(
                id = "sec_moods",
                title = "🎧 Playlist per ogni Mood",
                subtitle = "Colonna sonora perfetta per qualsiasi tua attività",
                playlists = listOf(
                    CuratedPlaylist(
                        id = "curated_gym",
                        title = "Allenamento & Gym Beast",
                        description = "BPM alti, carica pura ed energia per spingere in palestra",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/3bcf495599eea31b5386ae8bddec066c/1000x1000-000000-80-0-0.jpg",
                        category = "Mood",
                        trackCount = 196,
                        source = "deezer_playlist_155017031",
                        featuredArtists = "Marnik, Dimitri Vegas & Like Mike, Creeds, Gabry Ponte, Matway"
                    ),
                    CuratedPlaylist(
                        id = "curated_focus",
                        title = "Deep Focus & Lo-Fi Studio",
                        description = "Beats rilassanti e melodie calme per studiare e lavorare",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/3454d699c85c769bbbcf0958fff6340d/1000x1000-000000-80-0-0.jpg",
                        category = "Mood",
                        trackCount = 92,
                        source = "deezer_playlist_8749345882",
                        featuredArtists = "Erwin Do, Prospective, Gianni, sloh rou, Sineg"
                    ),
                    CuratedPlaylist(
                        id = "curated_chill",
                        title = "Chillout & Relax",
                        description = "Atmosfere soffuse e vibrazioni per staccare la spina",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/9ddf74ad4c404dfde3169ce37cd961ca/1000x1000-000000-80-0-0.jpg",
                        category = "Mood",
                        trackCount = 80,
                        source = "deezer_playlist_3526107782",
                        featuredArtists = "Blood Orange, Dave, Daniel Caesar, Destin Conrad, Thee Sacred Souls"
                    ),
                    CuratedPlaylist(
                        id = "curated_party",
                        title = "Party Night & Festa",
                        description = "Hit travolgenti per scatenarsi e cantare in compagnia",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/54adc6bb1646eb2ec1373c0d14e45f2b/1000x1000-000000-80-0-0.jpg",
                        category = "Mood",
                        trackCount = 50,
                        source = "deezer_playlist_2097558104",
                        featuredArtists = "Tiësto, Bakermat, Post Malone, Cyril, Tommy Richman"
                    ),
                    CuratedPlaylist(
                        id = "curated_roadtrip",
                        title = "In Viaggio (Roadtrip)",
                        description = "Canzoni iconiche da cantare a squarcia gola in macchina",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/be59974d4f20e810827c83ad79685dbc/1000x1000-000000-80-0-0.jpg",
                        category = "Mood",
                        trackCount = 70,
                        source = "deezer_playlist_2251726662",
                        featuredArtists = "sombr, Ella Langley, Temper City, Charli xcx, Jungle"
                    ),
                    CuratedPlaylist(
                        id = "curated_sleep",
                        title = "Notte & Sonno Profondo",
                        description = "Melodie morbide e suoni pacifici per un riposo perfetto",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/e5cb42bc10fc42808a742251c82c00d2/1000x1000-000000-80-0-0.jpg",
                        category = "Mood",
                        trackCount = 60,
                        source = "deezer_playlist_1673882381",
                        featuredArtists = "Olivia Belli, Alban Claudin, RIOPY, Eydís Evensen, Luca D'Alberto"
                    )
                )
            ),
            CuratedSection(
                id = "sec_genres",
                title = "🔥 Generi & Tendenze",
                subtitle = "I suoni e i ritmi che definiscono la musica di oggi",
                playlists = listOf(
                    CuratedPlaylist(
                        id = "curated_trap_it",
                        title = "Trap & Rap Italia",
                        description = "Le barre più potenti e i beat più pesanti della scena urban",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/ab1e0b63ad7e37103c6ddf1890dd52f0/1000x1000-000000-80-0-0.jpg",
                        category = "Generi",
                        trackCount = 174,
                        source = "deezer_playlist_3428621262",
                        featuredArtists = "Shiva, Le-one, Salmo, Finesse, Capo Plaza, Lazza"
                    ),
                    CuratedPlaylist(
                        id = "curated_rock",
                        title = "Rock Anthems & Classics",
                        description = "I più grandi capolavori del rock, grunge e alternative di sempre",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/e17f63541e66d8f110ae90207b6c6007/1000x1000-000000-80-0-0.jpg",
                        category = "Generi",
                        trackCount = 100,
                        source = "deezer_playlist_1306931615",
                        featuredArtists = "AC/DC, Oasis, David Bowie, Pink Floyd, The Beatles"
                    ),
                    CuratedPlaylist(
                        id = "curated_pop",
                        title = "Pop International",
                        description = "Le hit pop più cantate e trasmesse del pianeta",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/9fef85288f23b0f2754b305c9cdf1234/1000x1000-000000-80-0-0.jpg",
                        category = "Generi",
                        trackCount = 100,
                        source = "deezer_playlist_2251932286",
                        featuredArtists = "Dua Lipa, Ariana Grande, Taylor Swift, Billie Eilish, Sabrina Carpenter"
                    ),
                    CuratedPlaylist(
                        id = "curated_dance",
                        title = "Dance & Club Hits",
                        description = "EDM, house e bassline per riempire la pista da ballo",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/daece3156e2ecddfbc9acd5dfa486a8d/1000x1000-000000-80-0-0.jpg",
                        category = "Generi",
                        trackCount = 99,
                        source = "deezer_playlist_1902101402",
                        featuredArtists = "David Guetta, Calvin Harris, Tiësto, HUGEL, James Hype, Kygo"
                    ),
                    CuratedPlaylist(
                        id = "curated_latin",
                        title = "Reggaeton & Fiesta Latina",
                        description = "Calore, ritmo e i migliori successi latin urban",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/a0b09c1e7c0f55bbcb20e948d1c26ba7/1000x1000-000000-80-0-0.jpg",
                        category = "Generi",
                        trackCount = 100,
                        source = "deezer_playlist_178699142",
                        featuredArtists = "KAROL G, Shakira, Don Miguelo, HUGEL, Quevedo"
                    ),
                    CuratedPlaylist(
                        id = "curated_rnb",
                        title = "R&B Soul",
                        description = "Atmosfere vellutate, groove caldi e grandi voci soulful",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/5ea463bf0fe57eb98e8bcd3ed4a37a3d/1000x1000-000000-80-0-0.jpg",
                        category = "Generi",
                        trackCount = 50,
                        source = "deezer_playlist_1257789321",
                        featuredArtists = "Nina Simone, Ray Charles, Etta James, Bill Withers, Aretha Franklin"
                    ),
                    CuratedPlaylist(
                        id = "curated_metal",
                        title = "Metal",
                        description = "Riff infuocati, doppia cassa e adrenalina metal pura",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/7f61fc6bf48a8d9a30e1c1f49c5527b9/1000x1000-000000-80-0-0.jpg",
                        category = "Generi",
                        trackCount = 100,
                        source = "deezer_playlist_2655390504",
                        featuredArtists = "Avenged Sevenfold, Pantera, Sepultura, Megadeth, System of a Down"
                    ),
                    CuratedPlaylist(
                        id = "curated_jazz",
                        title = "Jazz Classics",
                        description = "I grandi maestri del jazz, trombe storiche e relax raffinato",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/cc8067c8528f163ae218b3e4d22815d3/1000x1000-000000-80-0-0.jpg",
                        category = "Generi",
                        trackCount = 80,
                        source = "deezer_playlist_1615514485",
                        featuredArtists = "Louis Armstrong, Dave Brubeck, Nina Simone, Herbie Hancock, Stan Getz"
                    ),
                    CuratedPlaylist(
                        id = "curated_classical",
                        title = "Classica",
                        description = "Pianoforte, orchestre e melodie eterne senza tempo",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/879109cc08d2e4edd03faedd8b738521/1000x1000-000000-80-0-0.jpg",
                        category = "Generi",
                        trackCount = 50,
                        source = "deezer_playlist_747148961",
                        featuredArtists = "Khatia Buniatishvili, Rostropovich, Capuçon, Engerer, Barenboim"
                    )
                )
            ),
            CuratedSection(
                id = "sec_decades",
                title = "📻 Decenni d'Oro",
                subtitle = "Un tuffo nei ricordi con le hit che hanno fatto la storia",
                playlists = listOf(
                    CuratedPlaylist(
                        id = "curated_70s",
                        title = "70s Hits",
                        description = "I vinili leggendari, la nascita della disco e il classic rock",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/1fc61478fd3a36a77b558bca5c489f70/1000x1000-000000-80-0-0.jpg",
                        category = "Decenni",
                        trackCount = 146,
                        source = "deezer_playlist_1319793647",
                        featuredArtists = "Queen, ABBA, Earth, Wind & Fire, Eagles, Fleetwood Mac, Elton John"
                    ),
                    CuratedPlaylist(
                        id = "curated_80s",
                        title = "80s Hits",
                        description = "I synth iconici, la New Wave e le hit immortali degli anni 80",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/9103f288c270025230263354f24bfd0d/1000x1000-000000-80-0-0.jpg",
                        category = "Decenni",
                        trackCount = 100,
                        source = "deezer_playlist_867825522",
                        featuredArtists = "Toto, Eurythmics, Whitney Houston, The Police, Journey"
                    ),
                    CuratedPlaylist(
                        id = "curated_90s",
                        title = "Hit Anni 90",
                        description = "La dance, il pop e il rock indimenticabile dei favolosi 90",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/2a49b51da3274d054f112cf06de50ffe/1000x1000-000000-80-0-0.jpg",
                        category = "Decenni",
                        trackCount = 100,
                        source = "deezer_playlist_878989033",
                        featuredArtists = "Nirvana, Oasis, Radiohead, Coolio, AC/DC"
                    ),
                    CuratedPlaylist(
                        id = "curated_2000s",
                        title = "00s Hits",
                        description = "I successi che ascoltavamo in radio e con l'MP3 nei 2000",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/3e4cdc7e18c4ac1163bc7247f151731c/1000x1000-000000-80-0-0.jpg",
                        category = "Decenni",
                        trackCount = 100,
                        source = "deezer_playlist_248297032",
                        featuredArtists = "Coldplay, Eminem, Linkin Park, Jason Mraz, Keane"
                    ),
                    CuratedPlaylist(
                        id = "curated_2010s",
                        title = "10s Hits",
                        description = "Le grandi hit dell'era dello streaming",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/7b49d2e7feeb3c90a458707703e2f7cb/1000x1000-000000-80-0-0.jpg",
                        category = "Decenni",
                        trackCount = 100,
                        source = "deezer_playlist_14917741483",
                        featuredArtists = "Post Malone, The Neighbourhood, Lewis Capaldi, Vance Joy, The Chainsmokers"
                    ),
                    CuratedPlaylist(
                        id = "curated_2020s",
                        title = "20s Hits",
                        description = "I nuovi trend, le tracce virali e il sound di oggi",
                        coverUrl = "https://cdn-images.dzcdn.net/images/playlist/7b3bc79a4f45a3962669c03660ccb7f3/1000x1000-000000-80-0-0.jpg",
                        category = "Decenni",
                        trackCount = 80,
                        source = "deezer_playlist_13650084141",
                        featuredArtists = "Harry Styles, The Kid Laroi, Glass Animals, Billie Eilish, Lady Gaga"
                    )
                )
            )
        )

        private val COLLAB_SPLIT_REGEX = Regex("""\s*(?:,|&|\bfeat\.?|\bft\.?|\bwith\b|\s+/\s+)\s*""", RegexOption.IGNORE_CASE)
        private val TITLE_FEAT_REGEX = Regex("""\((?:feat\.?|ft\.?|with)\s+([^)]+)\)""", RegexOption.IGNORE_CASE)

        fun extractDistinctArtists(tracks: List<Track>, maxArtists: Int = 5): String {
            val seen = mutableSetOf<String>()
            val artists = mutableListOf<String>()
            for (t in tracks) {
                val candidates = mutableListOf<String>()
                candidates.addAll(t.artist.split(COLLAB_SPLIT_REGEX))
                val titleMatch = TITLE_FEAT_REGEX.find(t.title)
                if (titleMatch != null) {
                    val featGroup = titleMatch.groupValues.getOrNull(1).orEmpty()
                    candidates.addAll(featGroup.split(COLLAB_SPLIT_REGEX))
                }
                for (cand in candidates) {
                    val clean = cand.trim()
                    if (clean.length < 2 || clean.equals("Various Artists", ignoreCase = true) || clean.equals("Various", ignoreCase = true)) {
                        continue
                    }
                    val lower = clean.lowercase()
                    if (seen.add(lower)) {
                        artists.add(clean)
                        if (artists.size >= maxArtists) {
                            return artists.joinToString(", ")
                        }
                    }
                }
            }
            return artists.joinToString(", ")
        }
    }

    private val _topChartsItalia = MutableStateFlow<List<Track>>(emptyList())
    val topChartsItalia: StateFlow<List<Track>> = _topChartsItalia.asStateFlow()

    private val _topChartsGlobal = MutableStateFlow<List<Track>>(emptyList())
    val topChartsGlobal: StateFlow<List<Track>> = _topChartsGlobal.asStateFlow()

    private val _curatedSections = MutableStateFlow<List<CuratedSection>>(DEFAULT_CURATED_SECTIONS)
    val curatedSections: StateFlow<List<CuratedSection>> = _curatedSections.asStateFlow()

    private val _isExploreLoading = MutableStateFlow(false)
    val isExploreLoading: StateFlow<Boolean> = _isExploreLoading.asStateFlow()

    private val _loadedPlaylistTracksCache = ConcurrentHashMap<String, List<Track>>()
    private val _inFlightPrewarmIds = ConcurrentHashMap.newKeySet<String>()

    private val _editorialPlaylists = MutableStateFlow<List<CuratedPlaylist>>(emptyList())
    val editorialPlaylists: StateFlow<List<CuratedPlaylist>> = _editorialPlaylists.asStateFlow()

    fun getCachedTracksForPlaylist(playlistId: String): List<Track>? {
        if (playlistId == "chart_it") return _topChartsItalia.value.ifEmpty { null }
        if (playlistId == "chart_global") return _topChartsGlobal.value.ifEmpty { null }
        return _loadedPlaylistTracksCache[playlistId]?.ifEmpty { null }
    }

    fun registerLoadedPlaylistTracks(playlistId: String, tracks: List<Track>) {
        if (playlistId.isNotBlank() && tracks.isNotEmpty()) {
            _loadedPlaylistTracksCache[playlistId] = tracks
        }
    }

    fun prewarmPlaylist(playlistId: String, source: String? = null) {
        if (_loadedPlaylistTracksCache.containsKey(playlistId)) return
        if (!_inFlightPrewarmIds.add(playlistId)) return
        scope.launch(Dispatchers.IO) {
            try {
                loadCuratedPlaylist(playlistId, source)
            } finally {
                _inFlightPrewarmIds.remove(playlistId)
            }
        }
    }

    init {
        loadCachedExploreData()
        // SWR: serve stale cache immediately, then refresh in background only if age > 15m
        if (isCacheStale()) {
            scope.launch(Dispatchers.IO) { refreshExploreData() }
        }
    }

    /** Returns true if ANY of the three cache entries is older than BACKGROUND_REVALIDATE_THRESHOLD_MS (15m) or absent. */
    private fun isCacheStale(): Boolean {
        if (prefs == null) return true
        val now = System.currentTimeMillis()
        val tsIt = prefs.getLong(PREFS_CHARTS_IT_TS, 0L)
        val tsGlobal = prefs.getLong(PREFS_CHARTS_GLOBAL_TS, 0L)
        val tsCurated = prefs.getLong(PREFS_CURATED_TS, 0L)
        return (now - tsIt) > BACKGROUND_REVALIDATE_THRESHOLD_MS ||
               (now - tsGlobal) > BACKGROUND_REVALIDATE_THRESHOLD_MS ||
               (now - tsCurated) > BACKGROUND_REVALIDATE_THRESHOLD_MS
    }

    private fun loadCachedExploreData() {
        if (prefs == null) return
        try {
            // Purge legacy v2, v3, v4, v5, v6 and v7 cache if present
            if (prefs.contains(LEGACY_PREFS_CURATED_SECTIONS_V7) || prefs.contains(LEGACY_PREFS_CHARTS_IT_V7) || prefs.contains(LEGACY_PREFS_CHARTS_GLOBAL_V7) ||
                prefs.contains(LEGACY_PREFS_CHARTS_IT_V7_TS) || prefs.contains(LEGACY_PREFS_CHARTS_GLOBAL_V7_TS) || prefs.contains(LEGACY_PREFS_CURATED_V7_TS) ||
                prefs.contains(LEGACY_PREFS_CURATED_SECTIONS_V6) || prefs.contains(LEGACY_PREFS_CHARTS_IT_V6) || prefs.contains(LEGACY_PREFS_CHARTS_GLOBAL_V6) ||
                prefs.contains(LEGACY_PREFS_CHARTS_IT_V6_TS) || prefs.contains(LEGACY_PREFS_CHARTS_GLOBAL_V6_TS) || prefs.contains(LEGACY_PREFS_CURATED_V6_TS) ||
                prefs.contains(LEGACY_PREFS_CURATED_SECTIONS_V5) || prefs.contains(LEGACY_PREFS_CHARTS_IT_V5) || prefs.contains(LEGACY_PREFS_CHARTS_GLOBAL_V5) ||
                prefs.contains(LEGACY_PREFS_CHARTS_IT_V5_TS) || prefs.contains(LEGACY_PREFS_CHARTS_GLOBAL_V5_TS) || prefs.contains(LEGACY_PREFS_CURATED_V5_TS) ||
                prefs.contains(LEGACY_PREFS_CURATED_SECTIONS_V4) || prefs.contains(LEGACY_PREFS_CHARTS_IT_V4) || prefs.contains(LEGACY_PREFS_CHARTS_GLOBAL_V4) ||
                prefs.contains(LEGACY_PREFS_CURATED_SECTIONS_V3) || prefs.contains(LEGACY_PREFS_CHARTS_IT_V3) || prefs.contains(LEGACY_PREFS_CHARTS_GLOBAL_V3) ||
                prefs.contains(LEGACY_PREFS_CURATED_SECTIONS) || prefs.contains(LEGACY_PREFS_CHARTS_IT) || prefs.contains(LEGACY_PREFS_CHARTS_GLOBAL)) {
                prefs.edit()
                    .remove(LEGACY_PREFS_CHARTS_IT_V7)
                    .remove(LEGACY_PREFS_CHARTS_GLOBAL_V7)
                    .remove(LEGACY_PREFS_CURATED_SECTIONS_V7)
                    .remove(LEGACY_PREFS_CHARTS_IT_V7_TS)
                    .remove(LEGACY_PREFS_CHARTS_GLOBAL_V7_TS)
                    .remove(LEGACY_PREFS_CURATED_V7_TS)
                    .remove(LEGACY_PREFS_CHARTS_IT_V6)
                    .remove(LEGACY_PREFS_CHARTS_GLOBAL_V6)
                    .remove(LEGACY_PREFS_CURATED_SECTIONS_V6)
                    .remove(LEGACY_PREFS_CHARTS_IT_V6_TS)
                    .remove(LEGACY_PREFS_CHARTS_GLOBAL_V6_TS)
                    .remove(LEGACY_PREFS_CURATED_V6_TS)
                    .remove(LEGACY_PREFS_CHARTS_IT_V5)
                    .remove(LEGACY_PREFS_CHARTS_GLOBAL_V5)
                    .remove(LEGACY_PREFS_CURATED_SECTIONS_V5)
                    .remove(LEGACY_PREFS_CHARTS_IT_V5_TS)
                    .remove(LEGACY_PREFS_CHARTS_GLOBAL_V5_TS)
                    .remove(LEGACY_PREFS_CURATED_V5_TS)
                    .remove(LEGACY_PREFS_CHARTS_IT_V4)
                    .remove(LEGACY_PREFS_CHARTS_GLOBAL_V4)
                    .remove(LEGACY_PREFS_CURATED_SECTIONS_V4)
                    .remove(LEGACY_PREFS_CHARTS_IT_V3)
                    .remove(LEGACY_PREFS_CHARTS_GLOBAL_V3)
                    .remove(LEGACY_PREFS_CURATED_SECTIONS_V3)
                    .remove(LEGACY_PREFS_CHARTS_IT)
                    .remove(LEGACY_PREFS_CHARTS_GLOBAL)
                    .remove(LEGACY_PREFS_CURATED_SECTIONS)
                    .apply()
                Log.i(TAG, "Purged legacy explore v2-v7 cache")
            }

            prefs.getString(PREFS_CHARTS_IT, null)?.let { json ->
                val type = object : TypeToken<List<Track>>() {}.type
                val cached: List<Track>? = gson.fromJson(json, type)
                val hasStaleTracks = cached?.any {
                    it.title.contains("Sorry Scusa Lo Siento", ignoreCase = true) ||
                    it.title.contains("Da Dio", ignoreCase = true)
                } == true
                if (!cached.isNullOrEmpty() && !hasStaleTracks) {
                    _topChartsItalia.value = cached
                    _loadedPlaylistTracksCache["chart_it"] = cached
                } else if (hasStaleTracks) {
                    Log.w(TAG, "Discarded stale legacy tracks from IT chart cache")
                    prefs.edit().remove(PREFS_CHARTS_IT).remove(PREFS_CHARTS_IT_TS).apply()
                }
            }
            prefs.getString(PREFS_CHARTS_GLOBAL, null)?.let { json ->
                val type = object : TypeToken<List<Track>>() {}.type
                val cached: List<Track>? = gson.fromJson(json, type)
                if (!cached.isNullOrEmpty()) {
                    _topChartsGlobal.value = cached
                    _loadedPlaylistTracksCache["chart_global"] = cached
                }
            }
            prefs.getString(PREFS_CURATED_SECTIONS, null)?.let { json ->
                val type = object : TypeToken<List<CuratedSection>>() {}.type
                val cached: List<CuratedSection>? = gson.fromJson(json, type)
                if (!cached.isNullOrEmpty()) _curatedSections.value = cached
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error loading cached explore data: ${e.message}")
        }
    }

    fun updateCuratedPlaylistMetadata(
        playlistId: String,
        tracks: List<Track>,
        coverUrl: String? = null,
        trackCount: Int? = null
    ) {
        if (tracks.isEmpty()) return
        val distinctArtists = extractDistinctArtists(tracks, maxArtists = 5)
        val currentSections = _curatedSections.value
        var updated = false
        val newSections = currentSections.map { section ->
            val newPlaylists = section.playlists.map { pl ->
                if (pl.id == playlistId) {
                    updated = true
                    pl.copy(
                        featuredArtists = if (distinctArtists.isNotBlank()) distinctArtists else pl.featuredArtists,
                        coverUrl = if (!coverUrl.isNullOrBlank()) coverUrl else pl.coverUrl,
                        trackCount = trackCount ?: tracks.size
                    )
                } else pl
            }
            section.copy(playlists = newPlaylists)
        }
        if (updated) {
            _curatedSections.value = newSections
            prefs?.edit()
                ?.putString(PREFS_CURATED_SECTIONS, gson.toJson(newSections))
                ?.apply()
        }
    }

    fun refreshExploreData(forceRefresh: Boolean = false) {
        scope.launch(Dispatchers.IO) {
            _isExploreLoading.value = true
            if (forceRefresh) {
                _loadedPlaylistTracksCache.clear()
            }
            try {
                coroutineScope {
                    val chartsItDeferred = async { fetchChartsWithFallback("IT", chartId = 1116187241L, forceRefresh = forceRefresh) }
                    val chartsGlobalDeferred = async { fetchChartsWithFallback("GLOBAL", chartId = 3155776842L, forceRefresh = forceRefresh) }
                    val curatedDeferred = async { fetchCuratedPlaylistsWithFallback(forceRefresh = forceRefresh) }
                    // Fetch editorial playlists in parallel — silent fallback if unavailable
                    val editorialDeferred = async {
                        try { DeezerApiService.getEditorialSelection(editorialId = 0L, limit = 10) }
                        catch (e: Exception) {
                            Log.w(TAG, "Editorial selection unavailable: ${e.message}")
                            emptyList()
                        }
                    }

                    val itTracks = chartsItDeferred.await()
                    val globalTracks = chartsGlobalDeferred.await()
                    val sections = curatedDeferred.await()
                    val editorial = editorialDeferred.await()

                    val now = System.currentTimeMillis()
                    if (itTracks.isNotEmpty()) {
                        _topChartsItalia.value = itTracks
                        _loadedPlaylistTracksCache["chart_it"] = itTracks
                        val editor = prefs?.edit()
                            ?.putString(PREFS_CHARTS_IT, gson.toJson(itTracks))
                            ?.putLong(PREFS_CHARTS_IT_TS, now)
                        if (forceRefresh) editor?.commit() else editor?.apply()
                        updateCuratedPlaylistMetadata("chart_it", itTracks)
                    }
                    if (globalTracks.isNotEmpty()) {
                        _topChartsGlobal.value = globalTracks
                        _loadedPlaylistTracksCache["chart_global"] = globalTracks
                        val editor = prefs?.edit()
                            ?.putString(PREFS_CHARTS_GLOBAL, gson.toJson(globalTracks))
                            ?.putLong(PREFS_CHARTS_GLOBAL_TS, now)
                        if (forceRefresh) editor?.commit() else editor?.apply()
                        updateCuratedPlaylistMetadata("chart_global", globalTracks)
                    }
                    if (sections.isNotEmpty()) {
                        _curatedSections.value = sections
                        val editor = prefs?.edit()
                            ?.putString(PREFS_CURATED_SECTIONS, gson.toJson(sections))
                            ?.putLong(PREFS_CURATED_TS, now)
                        if (forceRefresh) editor?.commit() else editor?.apply()
                    }
                    if (editorial.isNotEmpty()) {
                        _editorialPlaylists.value = editorial
                    }
                }
                AppDiagnostics.log("explore", "Explore charts and playlists refreshed successfully")
            } catch (e: Exception) {
                Log.e(TAG, "Error refreshing explore data: ${e.message}")
            } finally {
                _isExploreLoading.value = false
            }
        }
    }


    private suspend fun fetchChartsWithFallback(country: String, chartId: Long, forceRefresh: Boolean = false): List<Track> {
        // Standalone 100% locale: classifiche dirette da API pubbliche Deezer
        try {
            val dzTracks = if (country == "IT") {
                DeezerApiService.getPlaylistDetails("1116187241")?.tracks.orEmpty().ifEmpty {
                    DeezerApiService.getPlaylistDetails("14788549583")?.tracks.orEmpty().ifEmpty {
                        DeezerApiService.getTopChartTracks(chartId = 0, limit = 50)
                    }
                }
            } else {
                DeezerApiService.getPlaylistDetails("3155776842")?.tracks.orEmpty().ifEmpty {
                    DeezerApiService.getTopChartTracks(chartId = 0, limit = 50)
                }
            }
            if (dzTracks.isNotEmpty()) return dzTracks
        } catch (e: Exception) {
            Log.e(TAG, "Deezer direct chart error: ${e.message}")
        }

        return emptyList()
    }

    private suspend fun fetchCuratedPlaylistsWithFallback(forceRefresh: Boolean = false): List<CuratedSection> {
        // Standalone 100% locale: sezioni editoriali curate incluse nell'app
        return _curatedSections.value.ifEmpty { DEFAULT_CURATED_SECTIONS }
    }

    suspend fun loadCuratedPlaylist(playlistId: String, source: String? = null): Playlist? = withContext(Dispatchers.IO) {
        // Feature F8: Direct resolution for Daily Mixes from SSOT memory cache
        if (playlistId.startsWith("daily_mix_")) {
            val cachedTracks = _loadedPlaylistTracksCache[playlistId]
            val mixNum = playlistId.substringAfter("daily_mix_")
            if (!cachedTracks.isNullOrEmpty()) {
                val featured = cachedTracks.map { it.artist }.filter { it.isNotBlank() }.distinct().take(3).joinToString(", ")
                return@withContext Playlist(
                    id = playlistId,
                    title = "Daily Mix $mixNum",
                    description = if (featured.isNotBlank()) "Con $featured" else "I tuoi brani e artisti preferiti sempre aggiornati",
                    coverUrl = cachedTracks.firstOrNull()?.coverUrl.orEmpty(),
                    trackCount = cachedTracks.size,
                    tracks = cachedTracks,
                    featuredArtists = featured
                )
            }
            return@withContext Playlist(
                id = playlistId,
                title = "Daily Mix $mixNum",
                description = "I tuoi brani e artisti preferiti sempre aggiornati",
                coverUrl = "",
                trackCount = 0,
                tracks = emptyList(),
                featuredArtists = ""
            )
        }

        val curatedMeta = _curatedSections.value
            .flatMap { it.playlists }
            .find { it.id == playlistId }
            ?: DEFAULT_CURATED_SECTIONS.flatMap { it.playlists }.find { it.id == playlistId }

        val cachedTracks = getCachedTracksForPlaylist(playlistId)
        if (!cachedTracks.isNullOrEmpty()) {
            return@withContext Playlist(
                id = playlistId,
                title = curatedMeta?.title ?: "Playlist",
                description = curatedMeta?.description ?: "Playlist Stave",
                coverUrl = curatedMeta?.coverUrl.orEmpty(),
                trackCount = cachedTracks.size,
                tracks = cachedTracks,
                featuredArtists = curatedMeta?.featuredArtists.orEmpty()
            )
        }

        val effectiveSource = source?.takeIf { it.isNotBlank() && it != "deezer" }
            ?: curatedMeta?.source
            ?: playlistId

        if (playlistId == "chart_it" || effectiveSource.contains("1116187241") || effectiveSource.contains("4587622628") || effectiveSource.contains("579513551") || effectiveSource.contains("chart_75")) {
            val tracks = _topChartsItalia.value.ifEmpty { fetchChartsWithFallback("IT", 1116187241L) }
            if (tracks.isNotEmpty()) {
                _loadedPlaylistTracksCache["chart_it"] = tracks
                updateCuratedPlaylistMetadata("chart_it", tracks)
            }
            val artists = extractDistinctArtists(tracks)
            val dynamicArtists = artists.ifEmpty { curatedMeta?.featuredArtists.orEmpty() }
            return@withContext Playlist(
                id = "chart_it",
                title = "Top 50 Italia",
                description = "I 50 brani più ascoltati in Italia oggi · Classifica Ufficiale Stave",
                coverUrl = curatedMeta?.coverUrl.orEmpty().ifBlank { "https://cdn-images.dzcdn.net/images/playlist/99a09b06bcabba31bafbe095740085c4/1000x1000-000000-80-0-0.jpg" },
                trackCount = tracks.size,
                tracks = tracks,
                featuredArtists = dynamicArtists
            )
        }
        if (playlistId == "chart_global" || effectiveSource.contains("3155776842") || effectiveSource.contains("chart_0")) {
            val tracks = _topChartsGlobal.value.ifEmpty { fetchChartsWithFallback("GLOBAL", 3155776842L) }
            if (tracks.isNotEmpty()) {
                _loadedPlaylistTracksCache["chart_global"] = tracks
                updateCuratedPlaylistMetadata("chart_global", tracks)
            }
            val artists = extractDistinctArtists(tracks)
            val dynamicArtists = artists.ifEmpty { curatedMeta?.featuredArtists.orEmpty() }
            return@withContext Playlist(
                id = "chart_global",
                title = "Top 50 Global",
                description = "Le 50 hit planetarie più ascoltate nel mondo · Classifica Ufficiale Stave",
                coverUrl = curatedMeta?.coverUrl.orEmpty().ifBlank { "https://cdn-images.dzcdn.net/images/playlist/0b92c2f9e94a1a3650f0de769c4fc07c/1000x1000-000000-80-0-0.jpg" },
                trackCount = tracks.size,
                tracks = tracks,
                featuredArtists = dynamicArtists
            )
        }

        // Standalone 100% locale: dettagli playlist diretti da API pubbliche Deezer
        val numericId = effectiveSource.filter { it.isDigit() }.ifBlank { playlistId.filter { it.isDigit() } }
        if (numericId.isNotBlank() && numericId != "0") {
            try {
                val dzResult = DeezerApiService.getPlaylistDetails(numericId)
                if (dzResult != null && dzResult.tracks.isNotEmpty()) {
                    _loadedPlaylistTracksCache[playlistId] = dzResult.tracks
                    val resolvedCover = dzResult.coverUrl.ifBlank { curatedMeta?.coverUrl.orEmpty() }
                    updateCuratedPlaylistMetadata(playlistId, dzResult.tracks, resolvedCover, dzResult.tracks.size)
                    val artists = extractDistinctArtists(dzResult.tracks)
                    val dynamicArtists = artists.ifEmpty { curatedMeta?.featuredArtists.orEmpty() }
                    return@withContext dzResult.copy(
                        id = playlistId,
                        title = curatedMeta?.title ?: dzResult.title,
                        description = curatedMeta?.description ?: dzResult.description,
                        coverUrl = resolvedCover,
                        trackCount = dzResult.tracks.size,
                        featuredArtists = dynamicArtists
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Deezer direct playlist fallback failed: ${e.message}")
            }
        }

        // 3. Guaranteed Fallback: Search tracks directly by curated title / query
        try {
            val query = curatedMeta?.title ?: playlistId.replace("curated_", "").replace("_", " ")
            val searched = DeezerApiService.searchTracks(query, limit = 30)
            if (searched.isNotEmpty()) {
                _loadedPlaylistTracksCache[playlistId] = searched
                return@withContext Playlist(
                    id = playlistId,
                    title = curatedMeta?.title ?: query.replaceFirstChar { it.uppercase() },
                    description = curatedMeta?.description ?: "Playlist consigliata · Stave",
                    coverUrl = curatedMeta?.coverUrl ?: searched.firstOrNull()?.coverUrl.orEmpty(),
                    trackCount = searched.size,
                    tracks = searched,
                    featuredArtists = curatedMeta?.featuredArtists.orEmpty()
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Search fallback error for $playlistId: ${e.message}")
        }

        // If all else fails, return initialized playlist
        Playlist(
            id = playlistId,
            title = curatedMeta?.title ?: "Playlist",
            description = curatedMeta?.description ?: "Playlist Stave",
            coverUrl = curatedMeta?.coverUrl.orEmpty(),
            trackCount = 0,
            tracks = emptyList(),
            featuredArtists = curatedMeta?.featuredArtists.orEmpty()
        )
    }
}
