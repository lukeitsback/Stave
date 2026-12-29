package com.stavemusic.player.playback

import com.stavemusic.player.model.Track
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class ClientStreamResolverTest {

    private val originalClient = ClientStreamResolver.client

    @Before
    fun setUp() {
        ClientStreamResolver.clearCache()
    }

    @After
    fun tearDown() {
        ClientStreamResolver.client = originalClient
        ClientStreamResolver.clearCache()
    }

    // --- Format Selection Tests ---

    @Test
    fun selectAudioStreamPrioritizesItag140Over251() {
        val json = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "formats": [
                        { "itag": 18, "url": "https://googlevideo.com/videoplayback?itag=18", "bitrate": 500000 }
                    ],
                    "adaptiveFormats": [
                        {
                            "itag": 251,
                            "mimeType": "audio/webm; codecs=\"opus\"",
                            "bitrate": 154120,
                            "url": "https://googlevideo.com/videoplayback?itag=251"
                        },
                        {
                            "itag": 140,
                            "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                            "bitrate": 129486,
                            "url": "https://googlevideo.com/videoplayback?itag=140"
                        }
                    ]
                }
            }
        """.trimIndent()

        val selection = ClientStreamResolver.selectAudioStream(json)
        assertNotNull(selection)
        assertEquals(140, selection?.itag)
        assertEquals("https://googlevideo.com/videoplayback?itag=140", selection?.url)
        assertEquals(129486, selection?.bitrate)
    }

    @Test
    fun selectAudioStreamChoosesItag251When140IsAbsent() {
        val json = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "adaptiveFormats": [
                        {
                            "itag": 251,
                            "mimeType": "audio/webm; codecs=\"opus\"",
                            "bitrate": 160000,
                            "url": "https://googlevideo.com/videoplayback?itag=251"
                        }
                    ]
                }
            }
        """.trimIndent()

        val selection = ClientStreamResolver.selectAudioStream(json)
        assertNotNull(selection)
        assertEquals(251, selection?.itag)
        assertEquals("https://googlevideo.com/videoplayback?itag=251", selection?.url)
    }

    @Test
    fun selectAudioStreamDiscardsFormatsWithSignatureCipherOrNoUrl() {
        // Both 140 and 251 require cipher decryption -> must return null (fast fallback to backend)
        val jsonWithCipher = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "adaptiveFormats": [
                        {
                            "itag": 140,
                            "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                            "bitrate": 128000,
                            "signatureCipher": "s=encrypted_sig&sp=sig&url=https://googlevideo.com/..."
                        },
                        {
                            "itag": 251,
                            "mimeType": "audio/webm; codecs=\"opus\"",
                            "bitrate": 160000,
                            "cipher": "s=encrypted_sig&url=https://googlevideo.com/..."
                        }
                    ]
                }
            }
        """.trimIndent()

        val result1 = ClientStreamResolver.selectAudioStream(jsonWithCipher)
        assertNull("Streams with signatureCipher/cipher must be discarded", result1)

        // Itag 140 has signatureCipher, but itag 251 has direct url -> must pick 251
        val jsonWith140CipherAnd251Direct = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "adaptiveFormats": [
                        {
                            "itag": 140,
                            "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                            "signatureCipher": "s=encrypted_sig"
                        },
                        {
                            "itag": 251,
                            "mimeType": "audio/webm; codecs=\"opus\"",
                            "bitrate": 150000,
                            "url": "https://googlevideo.com/videoplayback?itag=251"
                        }
                    ]
                }
            }
        """.trimIndent()

        val result2 = ClientStreamResolver.selectAudioStream(jsonWith140CipherAnd251Direct)
        assertNotNull(result2)
        assertEquals(251, result2?.itag)
        assertEquals("https://googlevideo.com/videoplayback?itag=251", result2?.url)
    }

    @Test
    fun selectAudioStreamAllowsFormat18AsFallbackWhenAudioOnlyAbsent() {
        // When pure audio streams (140, 251) are absent, format 18 (MP4 AAC 128k) is selected as fallback
        val jsonOnlyFormat18 = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "formats": [
                        { "itag": 18, "url": "https://googlevideo.com/videoplayback?itag=18", "bitrate": 500000, "audioBitrate": 128000 }
                    ],
                    "adaptiveFormats": [
                        {
                            "itag": 137,
                            "mimeType": "video/mp4; codecs=\"avc1.640028\"",
                            "bitrate": 3000000,
                            "url": "https://googlevideo.com/videoplayback?itag=137"
                        }
                    ]
                }
            }
        """.trimIndent()

        val result = ClientStreamResolver.selectAudioStream(jsonOnlyFormat18)
        assertNotNull(result)
        assertEquals(18, result?.itag)
        assertEquals("https://googlevideo.com/videoplayback?itag=18", result?.url)
    }

    @Test
    fun selectAudioStreamPrioritizesPureAudioOverFormat18() {
        // When both format 140 (pure audio) and format 18 are present, format 140 must be prioritized
        val jsonWithBoth = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "formats": [
                        { "itag": 18, "url": "https://googlevideo.com/videoplayback?itag=18", "bitrate": 500000 }
                    ],
                    "adaptiveFormats": [
                        {
                            "itag": 140,
                            "mimeType": "audio/mp4",
                            "bitrate": 128000,
                            "url": "https://googlevideo.com/videoplayback?itag=140"
                        }
                    ]
                }
            }
        """.trimIndent()

        val result = ClientStreamResolver.selectAudioStream(jsonWithBoth)
        assertNotNull(result)
        assertEquals(140, result?.itag)
        assertEquals("https://googlevideo.com/videoplayback?itag=140", result?.url)
    }

    @Test
    fun selectAudioStreamDiscardsNonItag18VideoFormats() {
        // Only format 22 (720p HD) and video-only adaptive format present -> returns null
        val jsonNon18Video = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "formats": [
                        { "itag": 22, "url": "https://googlevideo.com/videoplayback?itag=22", "bitrate": 2000000 }
                    ],
                    "adaptiveFormats": [
                        {
                            "itag": 137,
                            "mimeType": "video/mp4; codecs=\"avc1.640028\"",
                            "bitrate": 3000000,
                            "url": "https://googlevideo.com/videoplayback?itag=137"
                        }
                    ]
                }
            }
        """.trimIndent()

        assertNull(ClientStreamResolver.selectAudioStream(jsonNon18Video))
    }

    @Test
    fun selectAudioStreamDiscardsCipheredFormat18() {
        // Format 18 with cipher -> must be discarded so backend proxy can handle decryption
        val jsonCiphered18 = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "formats": [
                        { "itag": 18, "signatureCipher": "s=abc&sp=sig&url=https://googlevideo.com", "bitrate": 500000 }
                    ],
                    "adaptiveFormats": []
                }
            }
        """.trimIndent()

        assertNull(ClientStreamResolver.selectAudioStream(jsonCiphered18))
    }

    @Test
    fun selectAudioStreamDiscardsPlayabilityErrors() {
        val jsonUnplayable = """
            {
                "playabilityStatus": {
                    "status": "UNPLAYABLE",
                    "reason": "Video unavailable"
                }
            }
        """.trimIndent()

        assertNull(ClientStreamResolver.selectAudioStream(jsonUnplayable))
    }

    // --- Search JSON Parsing Tests ---

    @Test
    fun extractVideoIdFromSearchResponseFindsVideoId() {
        val searchJson = """
            {
                "contents": {
                    "tabbedSearchResultsRenderer": {
                        "tabs": [
                            {
                                "tabRenderer": {
                                    "content": {
                                        "sectionListRenderer": {
                                            "contents": [
                                                {
                                                    "musicShelfRenderer": {
                                                        "contents": [
                                                            {
                                                                "musicResponsiveListItemRenderer": {
                                                                    "playlistItemData": {
                                                                        "videoId": "dQw4w9WgXcQ"
                                                                    }
                                                                }
                                                            }
                                                        ]
                                                    }
                                                }
                                            ]
                                        }
                                    }
                                }
                            }
                        ]
                    }
                }
            }
        """.trimIndent()

        val videoId = ClientStreamResolver.extractVideoIdFromSearchResponse(searchJson)
        assertEquals("dQw4w9WgXcQ", videoId)
    }

    @Test
    fun extractVideoIdFromSearchResponseReturnsNullOnEmpty() {
        val emptyJson = "{}"
        assertNull(ClientStreamResolver.extractVideoIdFromSearchResponse(emptyJson))
    }

    // --- Fast-Failover & Timeout Tests ---

    @Test
    fun resolveStreamFastFailoverOnTimeout() = runBlocking {
        // Configure OkHttpClient that hangs longer than 1500ms
        val hangingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Thread.sleep(2000L)
                chain.proceed(chain.request())
            }
            .build()

        ClientStreamResolver.client = hangingClient

        val testTrack = Track(
            id = "dQw4w9WgXcQ",
            title = "Never Gonna Give You Up",
            artist = "Rick Astley",
            durationSeconds = 212,
        )

        val startTime = System.currentTimeMillis()
        val result = withTimeoutOrNull(1500L) {
            ClientStreamResolver.resolveStream(testTrack)
        }
        val elapsed = System.currentTimeMillis() - startTime

        assertNull("Must time out and return null", result)
        assert(elapsed in 1400L..2500L) { "Failover took $elapsed ms, expected ~1500ms" }
    }

    // --- OTF & Format Filtering Tests ---

    @Test
    fun selectAudioStreamDiscardsOtfChunkedFormats() {
        val json = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "adaptiveFormats": [
                        {
                            "itag": 140,
                            "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                            "bitrate": 128000,
                            "type": "FORMAT_STREAM_TYPE_OTF",
                            "targetDurationSec": 5,
                            "url": "https://googlevideo.com/videoplayback?itag=140&sq=0"
                        },
                        {
                            "itag": 251,
                            "mimeType": "audio/webm; codecs=\"opus\"",
                            "bitrate": 160000,
                            "url": "https://googlevideo.com/videoplayback?itag=251"
                        }
                    ]
                }
            }
        """.trimIndent()

        val selection = ClientStreamResolver.selectAudioStream(json)
        assertNotNull(selection)
        assertEquals("OTF format 140 must be discarded in favor of progressive format 251", 251, selection?.itag)
        assertEquals("https://googlevideo.com/videoplayback?itag=251", selection?.url)
    }

    // --- Video ID Identification & Catalog Protection Tests ---

    @Test
    fun isLikelyYouTubeVideoIdRejectsNumericCatalogIds() {
        // Deezer numeric 11-digit IDs must NOT be mistaken for YouTube video IDs
        val deezerId = "10293847561"
        assertEquals(11, deezerId.length)
        assertEquals(false, ClientStreamResolver.isLikelyYouTubeVideoId(deezerId))

        // Valid YouTube video ID containing letters/symbols
        val ytId = "dQw4w9WgXcQ"
        assertEquals(11, ytId.length)
        assertEquals(true, ClientStreamResolver.isLikelyYouTubeVideoId(ytId))
    }

    @Test
    fun isLikelyYouTubeVideoIdRejectsCatalogPrefixes() {
        assertEquals(false, ClientStreamResolver.isLikelyYouTubeVideoId("dz_12345678"))
        assertEquals(false, ClientStreamResolver.isLikelyYouTubeVideoId("sp_abcdefgh"))
        assertEquals(false, ClientStreamResolver.isLikelyYouTubeVideoId("local_track"))
    }

    @Test
    fun resolveVideoIdSearchesInnerTubeForNumericCatalogTrackId() = runBlocking {
        // Intercept search request and return mock InnerTube search response
        val searchJson = """
            {
                "contents": {
                    "tabbedSearchResultsRenderer": {
                        "tabs": [
                            {
                                "tabRenderer": {
                                    "content": {
                                        "sectionListRenderer": {
                                            "contents": [
                                                {
                                                    "musicShelfRenderer": {
                                                        "contents": [
                                                            {
                                                                "musicResponsiveListItemRenderer": {
                                                                    "playlistItemData": {
                                                                        "videoId": "real_yt_id1"
                                                                    }
                                                                }
                                                            }
                                                        ]
                                                    }
                                                }
                                            ]
                                        }
                                    }
                                }
                            }
                        ]
                    }
                }
            }
        """.trimIndent()

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(searchJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        ClientStreamResolver.client = mockClient

        val numericTrack = Track(
            id = "10293847561", // 11-digit Deezer ID
            title = "Starboy",
            artist = "The Weeknd",
            durationSeconds = 230,
        )

        val resolved = ClientStreamResolver.resolveVideoId(numericTrack)
        assertEquals("Must search and resolve real YouTube ID instead of using numeric Deezer ID", "real_yt_id1", resolved)
        assertEquals("real_yt_id1", ClientStreamResolver.getCachedVideoId("starboy the weeknd"))
    }

    @Test
    fun resolveStreamSuccessfulExtraction() = runBlocking {
        val playerJson = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "adaptiveFormats": [
                        {
                            "itag": 140,
                            "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                            "bitrate": 128000,
                            "url": "https://googlevideo.com/videoplayback?itag=140&test=true"
                        }
                    ]
                }
            }
        """.trimIndent()

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(playerJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        ClientStreamResolver.client = mockClient
        val track = Track(
            id = "dQw4w9WgXcQ",
            title = "Song",
            artist = "Artist",
        )

        val result = ClientStreamResolver.resolveStream(track)
        assertNotNull(result)
        assertEquals(140, result?.itag)
        assertEquals(128000, result?.bitrate)
        assertEquals("https://googlevideo.com/videoplayback?itag=140&test=true", result?.url)
    }

    @Test
    fun resolveStreamFallsBackToVisualVideoWhenPrimaryFailsPlayability() = runBlocking {
        val unplayablePlayerJson = """
            {
                "playabilityStatus": { "status": "LOGIN_REQUIRED", "reason": "Sign in to confirm your age" }
            }
        """.trimIndent()

        val fallbackSearchJson = """
            {
                "contents": {
                    "tabbedSearchResultsRenderer": {
                        "tabs": [
                            {
                                "tabRenderer": {
                                    "content": {
                                        "sectionListRenderer": {
                                            "contents": [
                                                {
                                                    "musicShelfRenderer": {
                                                        "contents": [
                                                            {
                                                                "musicResponsiveListItemRenderer": {
                                                                    "playlistItemData": {
                                                                        "videoId": "BZOf0rY97Sk"
                                                                    }
                                                                }
                                                            }
                                                        ]
                                                    }
                                                }
                                            ]
                                        }
                                    }
                                }
                            }
                        ]
                    }
                }
            }
        """.trimIndent()

        val playablePlayerJson = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "adaptiveFormats": [
                        {
                            "itag": 140,
                            "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                            "bitrate": 128000,
                            "url": "https://googlevideo.com/videoplayback?itag=140&fallback=true"
                        }
                    ]
                }
            }
        """.trimIndent()

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val url = request.url.toString()
                val bodyStr = if (url.contains("/search")) {
                    fallbackSearchJson
                } else if (url.contains("/player")) {
                    // Check videoId in request body
                    val buffer = okio.Buffer()
                    request.body?.writeTo(buffer)
                    val reqPayload = buffer.readUtf8()
                    if (reqPayload.contains("BZOf0rY97Sk")) {
                        playablePlayerJson
                    } else {
                        unplayablePlayerJson
                    }
                } else {
                    "{}"
                }

                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyStr.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        ClientStreamResolver.client = mockClient
        val track = Track(
            id = "8QUVUG2hKOU", // primary age-restricted video id
            title = "POCO/TROPPO",
            artist = "Geolier",
        )

        val result = ClientStreamResolver.resolveStream(track)
        assertNotNull("Should successfully resolve fallback stream", result)
        assertEquals(140, result?.itag)
        assertEquals("https://googlevideo.com/videoplayback?itag=140&fallback=true", result?.url)
        assertEquals("BZOf0rY97Sk", ClientStreamResolver.getCachedVideoId("poco/troppo geolier"))
    }

    @Test
    fun isEnabledGatingCanBeOverriddenForTesting() {
        ClientStreamResolver.isEnabledOverride = false
        assertEquals(false, ClientStreamResolver.isEnabled())

        ClientStreamResolver.isEnabledOverride = true
        assertEquals(true, ClientStreamResolver.isEnabled())
    }

    @Test
    fun boundedCacheEvictsEldestWhenOverCapacity() {
        for (i in 1..550) {
            ClientStreamResolver.putCachedVideoId("query_$i", "vid_$i")
        }
        // First inserted entry should have been evicted (limit is 500)
        assertNull(ClientStreamResolver.getCachedVideoId("query_1"))
        // Most recent entry must still be present
        assertEquals("vid_550", ClientStreamResolver.getCachedVideoId("query_550"))
    }

    // --- Network Route Change & Cache Invalidation Tests ---

    @Test
    fun streamUrlCacheInvalidatesDirectGoogleVideoUrlsOnRouteChange() {
        val cache = StreamUrlCache(
            prefsProvider = { null },
            isOnWifi = { true },
        )

        // Store a direct Google Video stream (obtained from client-side extraction)
        // and a proxied backend stream
        val googleVideoUrl = "https://rr3---sn-4g5ednks.googlevideo.com/videoplayback?expire=9999999999&id=123"
        val backendProxyUrl = "https://api.example.com/api/audio?id=t2&title=Song"

        cache.store("t1", googleVideoUrl)
        cache.store("t2", backendProxyUrl)

        // Both should be fresh initially
        assertEquals(googleVideoUrl, cache.cachedUrl("t1"))
        assertEquals(backendProxyUrl, cache.cachedUrl("t2"))

        // Simulate network route change (e.g. Wi-Fi -> 4G handoff)
        cache.onNetworkRouteChanged()

        // Google Video URL must be discarded to prevent IP-pinning HTTP 403 Forbidden
        assertNull("Google Video URL must be evicted on network change", cache.cachedUrl("t1"))
        // Backend proxy URL remains valid across routes
        assertNotNull("Backend proxy URL must survive route change", cache.cachedUrl("t2"))
    }

    @Test
    fun streamUrlCacheDiscardDirectGoogleVideoUrlsExplicitCall() {
        val cache = StreamUrlCache(
            prefsProvider = { null },
            isOnWifi = { true },
        )

        val gvUrl = "https://rr1.googlevideo.com/videoplayback?expire=9999999999"
        val regularUrl = "https://cdn.example.com/stream.mp3"

        cache.store("g1", gvUrl)
        cache.store("r1", regularUrl)

        cache.discardDirectGoogleVideoUrls()

        assertNull(cache.cachedUrl("g1"))
        assertEquals(regularUrl, cache.cachedUrl("r1"))
    }

    @Test
    fun resolveStreamMultiCandidateFallbackWhenPrimaryIsAgeRestricted() = runBlocking {
        val multiCandidateSearchJson = """
            {
                "contents": {
                    "tabbedSearchResultsRenderer": {
                        "tabs": [
                            {
                                "tabRenderer": {
                                    "content": {
                                        "sectionListRenderer": {
                                            "contents": [
                                                {
                                                    "musicShelfRenderer": {
                                                        "contents": [
                                                            {
                                                                "musicResponsiveListItemRenderer": {
                                                                    "playlistItemData": { "videoId": "age_gated_1" }
                                                                }
                                                            },
                                                            {
                                                                "musicResponsiveListItemRenderer": {
                                                                    "playlistItemData": { "videoId": "playable_2x" }
                                                                }
                                                            }
                                                        ]
                                                    }
                                                }
                                            ]
                                        }
                                    }
                                }
                            }
                        ]
                    }
                }
            }
        """.trimIndent()

        val ageGatedPlayerJson = """
            {
                "playabilityStatus": {
                    "status": "LOGIN_REQUIRED",
                    "reason": "Questo video potrebbe essere inappropriato per alcuni utenti."
                }
            }
        """.trimIndent()

        val playablePlayerJson = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "adaptiveFormats": [
                        {
                            "itag": 140,
                            "mimeType": "audio/mp4",
                            "bitrate": 128000,
                            "url": "https://googlevideo.com/videoplayback?itag=140&candidate=2"
                        }
                    ]
                }
            }
        """.trimIndent()

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val url = request.url.toString()
                val bodyStr = if (url.contains("/search")) {
                    multiCandidateSearchJson
                } else if (url.contains("/player")) {
                    val buffer = okio.Buffer()
                    request.body?.writeTo(buffer)
                    val reqPayload = buffer.readUtf8()
                    if (reqPayload.contains("playable_2x")) {
                        playablePlayerJson
                    } else {
                        ageGatedPlayerJson
                    }
                } else {
                    "{}"
                }
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyStr.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        ClientStreamResolver.client = mockClient
        val track = Track(
            id = "dz_999888777",
            title = "fuck 3x",
            artist = "tha Supreme",
        )

        val result = ClientStreamResolver.resolveStream(track)
        assertNotNull(result)
        assertEquals(140, result?.itag)
        assertEquals("https://googlevideo.com/videoplayback?itag=140&candidate=2", result?.url)
        assertEquals("playable_2x", ClientStreamResolver.getCachedVideoId("fuck 3x tha supreme"))
    }

    @Test
    fun titleMatchingRejectsUnrelatedSongs() {
        assertEquals(false, ClientStreamResolver.isCandidateTitleMatch("OLÈ", "Terr1"))
        assertEquals(false, ClientStreamResolver.isCandidateTitleMatch("OLÈ (feat. Kid Yugi)", "Terr1 (feat. Kid Yugi)"))
        assertEquals(false, ClientStreamResolver.isCandidateTitleMatch("Terr1", "OLÈ"))
        assertEquals(true, ClientStreamResolver.isCandidateTitleMatch("OLÈ", "Kid Yugi, Geolier - OLÈ (Visualizer)"))
        assertEquals(true, ClientStreamResolver.isCandidateTitleMatch("OLÈ (feat. Kid Yugi)", "Geolier - OLÈ"))
        assertEquals(true, ClientStreamResolver.isCandidateTitleMatch("Come un tuono (feat. Guè)", "Rose Villain, Guè - Come un tuono (Official Video)"))
    }

    @Test
    fun requestPlayerStreamUsesIosProducerClientFirst() = runBlocking {
        val playerRequests = mutableListOf<Pair<String?, String>>()
        val playableJson = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "adaptiveFormats": [
                        {
                            "itag": 140,
                            "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                            "bitrate": 128000,
                            "url": "https://googlevideo.com/videoplayback?itag=140&client=ios_producer"
                        }
                    ]
                }
            }
        """.trimIndent()

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val buffer = okio.Buffer()
                request.body?.writeTo(buffer)
                playerRequests.add(request.header("X-YouTube-Client-Name") to buffer.readUtf8())
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(playableJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        ClientStreamResolver.client = mockClient
        val result = ClientStreamResolver.requestPlayerStream("dQw4w9WgXcQ")
        assertNotNull(result)
        assertEquals(140, result?.itag)
        assertEquals(1, playerRequests.size)
        assertEquals("92", playerRequests[0].first)
        assert(playerRequests[0].second.contains("\"clientName\":\"IOS_PRODUCER\"")) {
            "Expected IOS_PRODUCER payload, got: ${playerRequests[0].second}"
        }
    }

    @Test
    fun requestPlayerStreamFallsBackToVisionOsWithVisitorData() = runBlocking {
        val fakeVisitorData = "CgtTestVisitorDataToken1234567890"
        val swJsDataResponse = ")]}'\n[\"foo\",\"$fakeVisitorData\"]"
        val unplayableJson = """
            {
                "playabilityStatus": { "status": "UNPLAYABLE", "reason": "Not available" }
            }
        """.trimIndent()
        val visionOsPlayableJson = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "adaptiveFormats": [
                        {
                            "itag": 140,
                            "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                            "bitrate": 128000,
                            "url": "https://googlevideo.com/videoplayback?itag=140&client=visionos"
                        }
                    ]
                }
            }
        """.trimIndent()

        var swJsFetched = false
        val playerHeaders = mutableListOf<Triple<String?, String?, String>>()

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val url = request.url.toString()
                val bodyStr = when {
                    url.contains("sw.js_data") -> {
                        swJsFetched = true
                        swJsDataResponse
                    }
                    url.contains("/player") -> {
                        val buffer = okio.Buffer()
                        request.body?.writeTo(buffer)
                        val payload = buffer.readUtf8()
                        val clientNameHeader = request.header("X-YouTube-Client-Name")
                        val visitorHeader = request.header("X-Goog-Visitor-Id")
                        playerHeaders.add(Triple(clientNameHeader, visitorHeader, payload))
                        if (clientNameHeader == "101") visionOsPlayableJson else unplayableJson
                    }
                    else -> "{}"
                }
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyStr.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        ClientStreamResolver.client = mockClient
        val result = ClientStreamResolver.requestPlayerStream("dQw4w9WgXcQ")
        assertNotNull(result)
        assertEquals("https://googlevideo.com/videoplayback?itag=140&client=visionos", result?.url)
        assertEquals(true, swJsFetched)
        assertEquals(2, playerHeaders.size)
        assertEquals("92", playerHeaders[0].first)
        assertEquals("101", playerHeaders[1].first)
        assertEquals(fakeVisitorData, playerHeaders[1].second)
        assert(playerHeaders[1].third.contains("\"clientName\":\"VISIONOS\"")) {
            "Expected VISIONOS payload, got: ${playerHeaders[1].third}"
        }
        assert(playerHeaders[1].third.contains("\"visitorData\":\"$fakeVisitorData\"")) {
            "Expected visitorData in VISIONOS payload, got: ${playerHeaders[1].third}"
        }
    }

    @Test
    fun extractClientNameFromStreamUrlParsesCQueryParam() {
        assertEquals(
            "IOS_PRODUCER",
            ClientStreamResolver.extractClientNameFromStreamUrl(
                "https://rr2---sn.googlevideo.com/videoplayback?expire=123&c=IOS_PRODUCER&itag=140"
            )
        )
        assertEquals(
            "VISIONOS",
            ClientStreamResolver.extractClientNameFromStreamUrl(
                "https://rr2---sn.googlevideo.com/videoplayback?c=visionos&itag=140"
            )
        )
        assertNull(ClientStreamResolver.extractClientNameFromStreamUrl("https://example.com/audio.mp3"))
        assertNull(ClientStreamResolver.extractClientNameFromStreamUrl(null))
    }

    @Test
    fun reportStreamFailureDemotesFailedClientAndRotatesToVisionOs() = runBlocking {
        val fakeVisitorData = "CgtTestVisitorDataTokenRotation123456"
        val swJsDataResponse = ")]}'\n[\"foo\",\"$fakeVisitorData\"]"
        val playableJson = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "adaptiveFormats": [
                        {
                            "itag": 140,
                            "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                            "bitrate": 128000,
                            "url": "https://googlevideo.com/videoplayback?itag=140&c=VISIONOS"
                        }
                    ]
                }
            }
        """.trimIndent()

        val reported = ClientStreamResolver.reportStreamFailure(
            trackId = "track_rot_1",
            failedUrl = "https://rr2.googlevideo.com/videoplayback?itag=140&c=IOS_PRODUCER"
        )
        assertEquals("IOS_PRODUCER", reported)

        val ordered = ClientStreamResolver.getOrderedClientProfiles()
        assertEquals("VISIONOS", ordered.first().clientName)
        assertEquals("IOS_PRODUCER", ordered.last().clientName)

        val seenClients = mutableListOf<String?>()
        ClientStreamResolver.client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val bodyStr = if (req.url.toString().contains("sw.js_data")) {
                    swJsDataResponse
                } else {
                    seenClients.add(req.header("X-YouTube-Client-Name"))
                    playableJson
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyStr.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val res = ClientStreamResolver.requestPlayerStream("dQw4w9WgXcQ")
        assertNotNull(res)
        assertEquals("VISIONOS", res?.clientName)
        assertEquals(listOf("101"), seenClients)
    }

    @Test
    fun excludeClientsSkipsPrimaryClientAndUsesVisionOs() = runBlocking {
        val fakeVisitorData = "CgtTestVisitorDataTokenExclude123456"
        val swJsDataResponse = ")]}'\n[\"foo\",\"$fakeVisitorData\"]"
        val playableJson = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "adaptiveFormats": [
                        {
                            "itag": 140,
                            "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                            "bitrate": 128000,
                            "url": "https://googlevideo.com/videoplayback?itag=140&c=VISIONOS"
                        }
                    ]
                }
            }
        """.trimIndent()

        val seenClients = mutableListOf<String?>()
        ClientStreamResolver.client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val bodyStr = if (req.url.toString().contains("sw.js_data")) {
                    swJsDataResponse
                } else {
                    seenClients.add(req.header("X-YouTube-Client-Name"))
                    playableJson
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyStr.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val res = ClientStreamResolver.requestPlayerStream(
            videoId = "dQw4w9WgXcQ",
            excludeClients = setOf("IOS_PRODUCER"),
        )
        assertNotNull(res)
        assertEquals("VISIONOS", res?.clientName)
        assertEquals(listOf("101"), seenClients)
    }

    @Test
    fun parseClientProfilesJsonParsesValidProfilesAndSkipsInvalid() {
        val json = """
            {
                "version": 1,
                "clients": [
                    {
                        "clientName": "IOS_PRODUCER",
                        "clientVersion": "0.148.0",
                        "clientIdHeader": "92",
                        "userAgent": "com.google.ios.youtubeproducer/0.148.0",
                        "deviceMake": "Apple",
                        "deviceModel": "iPhone16,2",
                        "osName": "iPhone",
                        "osVersion": "18.4",
                        "hl": "it",
                        "gl": "IT",
                        "requiresVisitorData": false
                    },
                    {
                        "clientName": "",
                        "clientVersion": "1.0",
                        "clientIdHeader": "99",
                        "userAgent": "invalid"
                    },
                    {
                        "clientName": "ios_producer",
                        "clientVersion": "0.999.0",
                        "clientIdHeader": "92",
                        "userAgent": "duplicate-should-be-skipped"
                    },
                    {
                        "clientName": "VISIONOS",
                        "clientVersion": "1.03",
                        "clientIdHeader": "101",
                        "userAgent": "Mozilla/5.0 Safari/605.1.15",
                        "requiresVisitorData": true
                    }
                ]
            }
        """.trimIndent()

        val parsed = ClientStreamResolver.parseClientProfilesJson(json)
        assertEquals(2, parsed.size)
        assertEquals("IOS_PRODUCER", parsed[0].clientName)
        assertEquals("0.148.0", parsed[0].clientVersion)
        assertEquals("VISIONOS", parsed[1].clientName)
        assertEquals(true, parsed[1].requiresVisitorData)
        assertEquals(emptyList<InnerTubeClientProfile>(), ClientStreamResolver.parseClientProfilesJson("{broken json"))
    }

    @Test
    fun resolveStreamStopsImmediatelyOnItalianBotChallenge() = runBlocking {
        var playerCalls = 0
        var searchCalls = 0
        val botJson = """
            {
                "playabilityStatus": {
                    "status": "LOGIN_REQUIRED",
                    "reason": "Accedi per confermare di non essere un bot"
                }
            }
        """.trimIndent()

        ClientStreamResolver.isEnabledOverride = true
        ClientStreamResolver.client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("/player")) playerCalls++
                if (url.contains("/search")) searchCalls++
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(botJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val track = Track(id = "mrenzVduvE4", title = "Victory Lap", artist = "Sfera Ebbasta")
        val result = ClientStreamResolver.resolveStream(track)

        assertNull(result)
        assertEquals("Should stop after 1 player request on bot challenge", 1, playerCalls)
        assertEquals("Should not run fallback search queries on bot challenge", 0, searchCalls)
        assertEquals(true, ClientStreamResolver.isRecentlyBotChallenged())
        assertEquals(true, ClientStreamResolver.wasLastFailureBotChallenge())
    }

    @Test
    fun resolveStreamStopsImmediatelyOnEnglishBotChallenge() = runBlocking {
        var playerCalls = 0
        var searchCalls = 0
        val botJson = """
            {
                "playabilityStatus": {
                    "status": "LOGIN_REQUIRED",
                    "reason": "Sign in to confirm you\u2019re not a bot"
                }
            }
        """.trimIndent()

        ClientStreamResolver.isEnabledOverride = true
        ClientStreamResolver.client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("/player")) playerCalls++
                if (url.contains("/search")) searchCalls++
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(botJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val track = Track(id = "mrenzVduvE4", title = "Victory Lap", artist = "Sfera Ebbasta")
        val result = ClientStreamResolver.resolveStream(track)

        assertNull(result)
        assertEquals(1, playerCalls)
        assertEquals(0, searchCalls)
        assertEquals(true, ClientStreamResolver.isRecentlyBotChallenged())
    }

    @Test
    fun resolveStreamClearsBotChallengeFlagAfterSuccessfulResolution() = runBlocking {
        var failWithBot = true
        val botJson = """
            {
                "playabilityStatus": {
                    "status": "LOGIN_REQUIRED",
                    "reason": "Accedi per confermare di non essere un bot"
                }
            }
        """.trimIndent()
        val okJson = """
            {
                "playabilityStatus": { "status": "OK" },
                "streamingData": {
                    "adaptiveFormats": [
                        {
                            "itag": 140,
                            "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                            "bitrate": 128000,
                            "url": "https://googlevideo.com/videoplayback?itag=140&ok=1"
                        }
                    ]
                }
            }
        """.trimIndent()

        ClientStreamResolver.isEnabledOverride = true
        ClientStreamResolver.client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val body = if (failWithBot) botJson else okJson
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val track = Track(id = "mrenzVduvE4", title = "Victory Lap", artist = "Sfera Ebbasta")
        assertNull(ClientStreamResolver.resolveStream(track))
        assertEquals(true, ClientStreamResolver.isRecentlyBotChallenged())

        failWithBot = false
        val okResult = ClientStreamResolver.resolveStream(track)
        assertNotNull(okResult)
        assertEquals(false, ClientStreamResolver.isRecentlyBotChallenged())
        assertEquals(false, ClientStreamResolver.wasLastFailureBotChallenge())
    }

    @Test
    fun realNetworkResolutionOfOle() = runBlocking {
        ClientStreamResolver.isEnabledOverride = true
        val track = Track(
            id = "4061046021",
            title = "OLÈ (feat. Kid Yugi)",
            artist = "Geolier",
        )
        val result = ClientStreamResolver.resolveStream(track)
        println("TEST_DEBUG: Resolved result for OLE: videoId in cache=${ClientStreamResolver.getCachedVideoId("olè (feat. kid yugi) geolier")}")
        println("TEST_DEBUG: Resolved URL itag=${result?.itag} url=${result?.url}")
    }
}
