package com.stavemusic.player.importer

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.stavemusic.player.BuildConfig
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.util.SecureStringStore
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class MusicService(val label: String) {
    SPOTIFY("Spotify"),
    APPLE_MUSIC("Apple Music"),
    TIDAL("TIDAL")
}

data class ImportablePlaylist(
    val id: String,
    val title: String,
    val description: String,
    val coverUrl: String,
    val trackCount: Int,
    val source: MusicService
)

data class PlaylistImportUiState(
    val service: MusicService = MusicService.SPOTIFY,
    val configured: Boolean = false,
    val connected: Boolean = false,
    val loading: Boolean = false,
    val playlists: List<ImportablePlaylist> = emptyList(),
    val selectedPlaylistIds: Set<String> = emptySet(),
    val message: String? = null,
    val error: String? = null,
    val urlLoading: Boolean = false,
    val urlPreview: com.stavemusic.player.network.PlaylistImportUrlResponse? = null,
    val detectedProvider: String? = null
)

interface PlaylistImportSource {
    val service: MusicService
    fun createAuthorizationUri(): Uri
    suspend fun completeAuthorization(callbackUri: Uri)
    suspend fun getPlaylists(): List<ImportablePlaylist>
    suspend fun importPlaylists(ids: Set<String>): List<Playlist>
    fun isConnected(): Boolean
    fun recognizesCallback(callbackUri: Uri): Boolean
    fun disconnect()
}

private data class SpotifyTokenResponse(
    val access_token: String,
    val token_type: String,
    val scope: String? = null,
    val expires_in: Long,
    val refresh_token: String? = null
)

private class TidalApiException(
    val statusCode: Int,
    val requestUrl: String,
    message: String
) : IllegalStateException(message)

private data class SpotifyImage(val url: String)
private data class SpotifyOwner(val id: String? = null)
private data class SpotifyCounter(val total: Int = 0)
private data class SpotifyPlaylistDto(
    val id: String,
    val name: String,
    val description: String? = null,
    val images: List<SpotifyImage>? = null,
    val owner: SpotifyOwner? = null,
    val items: SpotifyCounter? = null,
    val tracks: SpotifyCounter? = null
)
private data class SpotifyPlaylistPage(
    val items: List<SpotifyPlaylistDto> = emptyList(),
    val next: String? = null
)
private data class SpotifyArtistDto(val name: String)
private data class SpotifyAlbumDto(
    val name: String,
    val images: List<SpotifyImage>? = null
)
private data class SpotifyTrackDto(
    val id: String? = null,
    val name: String,
    val artists: List<SpotifyArtistDto> = emptyList(),
    val album: SpotifyAlbumDto? = null,
    val duration_ms: Int = 0,
    val preview_url: String? = null
)
private data class SpotifyPlaylistItem(
    val item: SpotifyTrackDto? = null,
    val track: SpotifyTrackDto? = null
)
private data class SpotifyItemsPage(
    val items: List<SpotifyPlaylistItem> = emptyList(),
    val next: String? = null,
    val total: Int = 0
)

private interface SpotifyAccountsApi {
    @FormUrlEncoded
    @POST("api/token")
    suspend fun exchangeCode(
        @Field("client_id") clientId: String,
        @Field("grant_type") grantType: String = "authorization_code",
        @Field("code") code: String,
        @Field("redirect_uri") redirectUri: String,
        @Field("code_verifier") verifier: String
    ): SpotifyTokenResponse

    @FormUrlEncoded
    @POST("api/token")
    suspend fun refreshToken(
        @Field("client_id") clientId: String,
        @Field("grant_type") grantType: String = "refresh_token",
        @Field("refresh_token") refreshToken: String
    ): SpotifyTokenResponse
}

private interface TidalAccountsApi {
    @FormUrlEncoded
    @POST("v1/oauth2/token")
    suspend fun exchangeCode(
        @Field("client_id") clientId: String,
        @Field("grant_type") grantType: String = "authorization_code",
        @Field("code") code: String,
        @Field("redirect_uri") redirectUri: String,
        @Field("code_verifier") verifier: String
    ): SpotifyTokenResponse

    @FormUrlEncoded
    @POST("v1/oauth2/token")
    suspend fun refreshToken(
        @Field("client_id") clientId: String,
        @Field("grant_type") grantType: String = "refresh_token",
        @Field("refresh_token") refreshToken: String
    ): SpotifyTokenResponse
}

private interface SpotifyWebApi {
    @GET("v1/me/playlists")
    suspend fun getMyPlaylists(
        @Header("Authorization") authorization: String,
        @Query("limit") limit: Int = 50,
        @Query("offset") offset: Int = 0
    ): SpotifyPlaylistPage

    @GET("v1/playlists/{playlistId}/tracks")
    suspend fun getPlaylistTracks(
        @Header("Authorization") authorization: String,
        @Path("playlistId") playlistId: String,
        @Query("limit") limit: Int = 100,
        @Query("offset") offset: Int = 0,
        @Query("additional_types") additionalTypes: String = "track"
    ): SpotifyItemsPage
}

class SpotifyPlaylistImportSource(context: Context) : PlaylistImportSource {
    override val service = MusicService.SPOTIFY

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val secureStore = SecureStringStore(prefs, PREFS_NAME)
    private val httpClient = com.stavemusic.player.network.StaveHttpClient.externalClientBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val accountsApi = Retrofit.Builder()
        .baseUrl("https://accounts.spotify.com/")
        .client(httpClient)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(SpotifyAccountsApi::class.java)
    private val webApi = Retrofit.Builder()
        .baseUrl("https://api.spotify.com/")
        .client(httpClient)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(SpotifyWebApi::class.java)

    override fun createAuthorizationUri(): Uri {
        check(BuildConfig.SPOTIFY_CLIENT_ID.isNotBlank() && BuildConfig.SPOTIFY_REDIRECT_URI.isNotBlank()) {
            "Configura SPOTIFY_CLIENT_ID e SPOTIFY_REDIRECT_URI in gradle.properties"
        }
        val verifierBytes = ByteArray(64).also(SecureRandom()::nextBytes)
        val verifier = Base64.encodeToString(verifierBytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val challenge = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        val stateBytes = ByteArray(24).also(SecureRandom()::nextBytes)
        val state = Base64.encodeToString(stateBytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        secureStore.put(KEY_VERIFIER, verifier)
        secureStore.put(KEY_STATE, state)

        return Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
            .appendQueryParameter("client_id", BuildConfig.SPOTIFY_CLIENT_ID)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", BuildConfig.SPOTIFY_REDIRECT_URI)
            .appendQueryParameter("scope", "playlist-read-private playlist-read-collaborative")
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)
            .build()
    }

    override suspend fun completeAuthorization(callbackUri: Uri) {
        callbackUri.getQueryParameter("error")?.let { error("Accesso Spotify non autorizzato: $it") }
        val returnedState = callbackUri.getQueryParameter("state") ?: error("Risposta Spotify non valida")
        val expectedState = secureStore.get(KEY_STATE)
        check(expectedState != null && returnedState == expectedState) { "Verifica di sicurezza Spotify non riuscita" }
        val code = callbackUri.getQueryParameter("code") ?: error("Codice Spotify mancante")
        val verifier = secureStore.get(KEY_VERIFIER) ?: error("Sessione Spotify scaduta")
        saveTokens(accountsApi.exchangeCode(
            clientId = BuildConfig.SPOTIFY_CLIENT_ID,
            code = code,
            redirectUri = BuildConfig.SPOTIFY_REDIRECT_URI,
            verifier = verifier
        ))
        secureStore.remove(KEY_VERIFIER, KEY_STATE)
    }

    override fun isConnected(): Boolean = !secureStore.get(KEY_REFRESH_TOKEN).isNullOrBlank() ||
        (!secureStore.get(KEY_ACCESS_TOKEN).isNullOrBlank() && prefs.getLong(KEY_EXPIRES_AT, 0L) > System.currentTimeMillis())

    override fun recognizesCallback(callbackUri: Uri): Boolean =
        secureStore.get(KEY_STATE)?.let { it == callbackUri.getQueryParameter("state") } == true

    override fun disconnect() {
        secureStore.remove(KEY_ACCESS_TOKEN, KEY_REFRESH_TOKEN, KEY_VERIFIER, KEY_STATE)
        prefs.edit().remove(KEY_EXPIRES_AT).apply()
    }

    override suspend fun getPlaylists(): List<ImportablePlaylist> {
        val authorization = authorizationHeader()
        val result = mutableListOf<ImportablePlaylist>()
        var offset = 0
        do {
            val page = webApi.getMyPlaylists(authorization, offset = offset)
            result += page.items.map { playlist ->
                ImportablePlaylist(
                    id = playlist.id,
                    title = playlist.name,
                    description = playlist.description.orEmpty(),
                    coverUrl = playlist.images?.firstOrNull()?.url.orEmpty(),
                    trackCount = playlist.items?.total ?: playlist.tracks?.total ?: 0,
                    source = service
                )
            }
            offset += page.items.size
        } while (page.next != null && page.items.isNotEmpty())
        return result
    }

    override suspend fun importPlaylists(ids: Set<String>): List<Playlist> {
        val available = getPlaylists().associateBy { it.id }
        return ids.mapNotNull { id ->
            val sourcePlaylist = available[id] ?: return@mapNotNull null
            val tracks = getAllTracks(id)
            Playlist(
                id = "spotify_$id",
                title = sourcePlaylist.title,
                description = listOf("Importata da Spotify", sourcePlaylist.description)
                    .filter { it.isNotBlank() }
                    .joinToString(" • "),
                coverUrl = sourcePlaylist.coverUrl,
                trackCount = tracks.size,
                tracks = tracks
            )
        }
    }

    private suspend fun getAllTracks(playlistId: String): List<Track> {
        val authorization = authorizationHeader()
        val result = mutableListOf<Track>()
        var offset = 0
        var total = Int.MAX_VALUE
        do {
            val page = webApi.getPlaylistTracks(authorization, playlistId, limit = 100, offset = offset)
            if (page.total > 0) total = page.total
            val newTracks = page.items.mapNotNull { wrapper ->
                val item = wrapper.track ?: wrapper.item ?: return@mapNotNull null
                val spotifyId = item.id ?: return@mapNotNull null
                Track(
                    id = "sp_$spotifyId",
                    title = item.name,
                    artist = item.artists.joinToString(", ") { it.name },
                    album = item.album?.name.orEmpty(),
                    coverUrl = item.album?.images?.firstOrNull()?.url.orEmpty(),
                    durationSeconds = item.duration_ms / 1000,
                    streamUrl = item.preview_url
                )
            }
            result += newTracks
            val fetchedCount = page.items.size
            if (fetchedCount == 0) break
            offset += fetchedCount
        } while (offset < total && page.next != null && result.size < 5000)
        return result
    }

    private suspend fun authorizationHeader(): String {
        var accessToken = secureStore.get(KEY_ACCESS_TOKEN)
        if (accessToken.isNullOrBlank() || prefs.getLong(KEY_EXPIRES_AT, 0L) <= System.currentTimeMillis() + 30_000L) {
            val refreshToken = secureStore.get(KEY_REFRESH_TOKEN) ?: error("Collega nuovamente Spotify")
            val response = accountsApi.refreshToken(BuildConfig.SPOTIFY_CLIENT_ID, refreshToken = refreshToken)
            saveTokens(response, refreshToken)
            accessToken = response.access_token
        }
        return "Bearer $accessToken"
    }

    private fun saveTokens(response: SpotifyTokenResponse, existingRefreshToken: String? = null) {
        secureStore.put(KEY_ACCESS_TOKEN, response.access_token)
        secureStore.put(KEY_REFRESH_TOKEN, response.refresh_token ?: existingRefreshToken)
        prefs.edit().putLong(KEY_EXPIRES_AT, System.currentTimeMillis() + response.expires_in * 1000L).apply()
    }

    companion object {
        private const val PREFS_NAME = "spotify_import_auth"
        private const val KEY_ACCESS_TOKEN = "access_token"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_EXPIRES_AT = "expires_at"
        private const val KEY_VERIFIER = "pkce_verifier"
        private const val KEY_STATE = "oauth_state"
    }
}

class TidalPlaylistImportSource(context: Context) : PlaylistImportSource {
    override val service = MusicService.TIDAL

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val secureStore = SecureStringStore(prefs, PREFS_NAME)
    private val httpClient = com.stavemusic.player.network.StaveHttpClient.externalClientBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val accountsApi = Retrofit.Builder()
        .baseUrl("https://auth.tidal.com/")
        .client(httpClient)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(TidalAccountsApi::class.java)
    private var availablePlaylists: Map<String, ImportablePlaylist> = emptyMap()
    private var lastTrackIdentifierCount: Int = 0

    override fun createAuthorizationUri(): Uri {
        check(BuildConfig.TIDAL_CLIENT_ID.isNotBlank() && BuildConfig.TIDAL_REDIRECT_URI.isNotBlank()) {
            "Configura TIDAL_CLIENT_ID e TIDAL_REDIRECT_URI in gradle.properties"
        }
        val verifierBytes = ByteArray(64).also(SecureRandom()::nextBytes)
        val verifier = Base64.encodeToString(verifierBytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val challenge = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        val state = Base64.encodeToString(
            ByteArray(24).also(SecureRandom()::nextBytes),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        secureStore.put(KEY_VERIFIER, verifier)
        secureStore.put(KEY_STATE, state)

        return Uri.parse("https://login.tidal.com/authorize").buildUpon()
            .appendQueryParameter("client_id", BuildConfig.TIDAL_CLIENT_ID)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", BuildConfig.TIDAL_REDIRECT_URI)
            .appendQueryParameter("scope", "collection.read playlists.read")
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)
            .build()
    }

    override suspend fun completeAuthorization(callbackUri: Uri) {
        callbackUri.getQueryParameter("error")?.let { error("Accesso TIDAL non autorizzato: $it") }
        val returnedState = callbackUri.getQueryParameter("state") ?: error("Risposta TIDAL non valida")
        val expectedState = secureStore.get(KEY_STATE)
        check(expectedState != null && returnedState == expectedState) { "Verifica di sicurezza TIDAL non riuscita" }
        val code = callbackUri.getQueryParameter("code") ?: error("Codice TIDAL mancante")
        val verifier = secureStore.get(KEY_VERIFIER) ?: error("Sessione TIDAL scaduta")
        val tokenResponse = accountsApi.exchangeCode(
            clientId = BuildConfig.TIDAL_CLIENT_ID,
            code = code,
            redirectUri = BuildConfig.TIDAL_REDIRECT_URI,
            verifier = verifier
        )
        val grantedScopes = tokenResponse.scope.orEmpty().split(' ').filter(String::isNotBlank).toSet()
        if (grantedScopes.isNotEmpty()) {
            check("collection.read" in grantedScopes && "playlists.read" in grantedScopes) {
                "TIDAL non ha concesso tutti i permessi necessari. Abilita collection.read e playlists.read nel Dashboard TIDAL, poi scollega e ricollega l'account."
            }
        }
        saveTokens(tokenResponse)
        secureStore.remove(KEY_VERIFIER, KEY_STATE)
    }

    override fun isConnected(): Boolean = !secureStore.get(KEY_REFRESH_TOKEN).isNullOrBlank() ||
        (!secureStore.get(KEY_ACCESS_TOKEN).isNullOrBlank() && prefs.getLong(KEY_EXPIRES_AT, 0L) > System.currentTimeMillis())

    override fun recognizesCallback(callbackUri: Uri): Boolean =
        secureStore.get(KEY_STATE)?.let { it == callbackUri.getQueryParameter("state") } == true

    override fun disconnect() {
        secureStore.remove(KEY_ACCESS_TOKEN, KEY_REFRESH_TOKEN, KEY_VERIFIER, KEY_STATE)
        prefs.edit().remove(KEY_EXPIRES_AT).apply()
        availablePlaylists = emptyMap()
    }

    override suspend fun getPlaylists(): List<ImportablePlaylist> {
        val authorization = authorizationHeader()
        val ids = collectRelationshipIds(
            "$API_BASE/userCollectionPlaylists/me/relationships/items?collectionView=FLAT&sort=-addedAt",
            authorization,
            acceptedType = "playlists"
        )
        val result = ids.chunked(20).flatMap { playlistIds ->
            val uri = Uri.parse("$API_BASE/playlists").buildUpon()
                .appendQueryParameter("include", "coverArt")
                .also { builder -> playlistIds.forEach { builder.appendQueryParameter("filter[id]", it) } }
                .build()
            val document = requestJson(uri.toString(), authorization)
            val resources = document.resources("data") + document.resources("included")
            val artworks = resources.filter { it.string("type") == "artworks" }.associateBy { it.string("id") }
            resources.filter { it.string("type") == "playlists" }.map { playlist ->
                val attributes = playlist.obj("attributes")
                ImportablePlaylist(
                    id = playlist.string("id"),
                    title = attributes.string("name", "Playlist TIDAL"),
                    description = attributes.string("description"),
                    coverUrl = coverUrl(playlist, artworks),
                    trackCount = attributes.int("numberOfItems"),
                    source = service
                )
            }
        }.associateBy { it.id }
        availablePlaylists = result
        return ids.mapNotNull(result::get)
    }

    override suspend fun importPlaylists(ids: Set<String>): List<Playlist> {
        if (availablePlaylists.isEmpty()) getPlaylists()
        return ids.mapNotNull { id ->
            val sourcePlaylist = availablePlaylists[id] ?: return@mapNotNull null
            val tracks = getAllTracks(id, sourcePlaylist.coverUrl)
            if (tracks.isEmpty() && sourcePlaylist.trackCount > 0) {
                error(
                    "Impossibile recuperare i brani della playlist da TIDAL (0 brani disponibili)"
                )
            }
            Playlist(
                id = "tidal_$id",
                title = sourcePlaylist.title,
                description = listOf("Importata da TIDAL", sourcePlaylist.description)
                    .filter { it.isNotBlank() }
                    .joinToString(" • "),
                coverUrl = sourcePlaylist.coverUrl,
                trackCount = tracks.size,
                tracks = tracks
            )
        }
    }

    suspend fun getTrackCoverUrls(trackIds: List<String>): Map<String, String> {
        val requestedIds = trackIds.filter(String::isNotBlank).distinct()
        if (requestedIds.isEmpty()) return emptyMap()
        val authorization = authorizationHeader()
        val trackToAlbum = mutableMapOf<String, String>()

        requestedIds.chunked(20).forEach { ids ->
            val uri = Uri.parse("$API_BASE/tracks").buildUpon()
                .appendQueryParameter("include", "albums")
                .appendCountryCode()
                .also { builder -> ids.forEach { builder.appendQueryParameter("filter[id]", it) } }
                .build()
            val document = requestJson(uri.toString(), authorization)
            document.resources("data")
                .filter { it.string("type") == "tracks" }
                .forEach { track ->
                    relationshipIds(track, "albums").firstOrNull()?.let { albumId ->
                        trackToAlbum[track.string("id")] = albumId
                    }
                }
        }

        val albumCovers = mutableMapOf<String, String>()
        trackToAlbum.values.distinct().chunked(20).forEach { albumIds ->
            val uri = Uri.parse("$API_BASE/albums").buildUpon()
                .appendQueryParameter("include", "coverArt")
                .appendCountryCode()
                .also { builder -> albumIds.forEach { builder.appendQueryParameter("filter[id]", it) } }
                .build()
            val document = requestJson(uri.toString(), authorization)
            val resources = document.resources("data") + document.resources("included")
            val artworks = resources
                .filter { it.string("type") == "artworks" }
                .associateBy { it.string("id") }
            resources.filter { it.string("type") == "albums" }.forEach { album ->
                coverUrl(album, artworks).takeIf(String::isNotBlank)?.let { cover ->
                    albumCovers[album.string("id")] = cover
                }
            }
        }

        return trackToAlbum.mapNotNull { (trackId, albumId) ->
            albumCovers[albumId]?.let { trackId to it }
        }.toMap()
    }

    private suspend fun getAllTracks(playlistId: String, fallbackCoverUrl: String): List<Track> {
        val authorization = authorizationHeader()
        val ids = try {
            collectRelationshipIds(
                Uri.parse("$API_BASE/playlists/${Uri.encode(playlistId)}/relationships/items").buildUpon()
                    .appendQueryParameter("sort", "itemIndex")
                    .appendQueryParameter("include", "items")
                    .appendCountryCode()
                    .build()
                    .toString(),
                authorization,
                acceptedType = "tracks"
            )
        } catch (error: TidalApiException) {
            if (error.statusCode == 404) {
                getPlaylistTrackIdsFromCollection(playlistId, authorization)
            }
            else throw error
        }
        lastTrackIdentifierCount = ids.size
        val tracksById = ids.chunked(20).flatMap { trackIds ->
            val uri = Uri.parse("$API_BASE/tracks").buildUpon()
                .appendQueryParameter("include", "artists,albums")
                .appendCountryCode()
                .also { builder -> trackIds.forEach { builder.appendQueryParameter("filter[id]", it) } }
                .build()
            val documents = try {
                listOf(requestJson(uri.toString(), authorization))
            } catch (error: TidalApiException) {
                if (error.statusCode != 404) throw error
                trackIds.mapNotNull { trackId ->
                    requestTrackWithOptionalRelationships(trackId, authorization)
                }
            }
            documents.flatMap { document -> parseTidalTracks(document, fallbackCoverUrl) }
        }.associateBy { it.id.removePrefix("td_") }
        return ids.mapNotNull(tracksById::get)
    }

    private fun requestTrackWithOptionalRelationships(trackId: String, authorization: String): JsonObject? {
        val includeOptions = listOf("artists,albums", "artists", null)
        includeOptions.forEach { include ->
            val builder = Uri.parse("$API_BASE/tracks/${Uri.encode(trackId)}").buildUpon().appendCountryCode()
            include?.let { builder.appendQueryParameter("include", it) }
            try {
                return requestJson(builder.build().toString(), authorization)
            } catch (error: TidalApiException) {
                if (error.statusCode != 404) throw error
            }
        }
        return null
    }

    private fun getPlaylistTrackIdsFromCollection(playlistId: String, authorization: String): List<String> {
        var nextUrl: String? = Uri.parse("$API_BASE/userCollectionPlaylists/me/relationships/items").buildUpon()
            .appendQueryParameter("collectionView", "FLAT")
            .appendQueryParameter("include", "items.items")
            .build()
            .toString()
        while (nextUrl != null) {
            val currentUrl = nextUrl
            val document = requestJson(currentUrl, authorization)
            val playlist = (document.resources("data") + document.resources("included"))
                .firstOrNull { it.string("type") == "playlists" && it.string("id") == playlistId }
            if (playlist != null) {
                val itemsRelationship = playlist.obj("relationships").obj("items")
                val relationshipLinks = itemsRelationship.obj("links")
                val selfLink = relationshipLinks.string("self").takeIf(String::isNotBlank)
                if (selfLink != null) {
                    val selfUrl = java.net.URI(currentUrl).resolve(selfLink).toString()
                    val orderedUrl = Uri.parse(selfUrl).buildUpon()
                        .appendQueryParameter("sort", "itemIndex")
                        .appendQueryParameter("include", "items")
                        .appendCountryCode()
                        .build()
                        .toString()
                    val orderedTracks = try {
                        collectRelationshipIds(orderedUrl, authorization, acceptedType = "tracks")
                    } catch (_: TidalApiException) {
                        emptyList()
                    }
                    if (orderedTracks.isNotEmpty()) return orderedTracks
                }
                val relationshipTracks = itemsRelationship.resources("data")
                    .filter { it.string("type") == "tracks" }
                    .map { it.string("id") }
                    .filter(String::isNotBlank)
                    .toMutableList()
                var itemsNextUrl = relationshipLinks.string("next")
                    .takeIf(String::isNotBlank)
                    ?.let { java.net.URI(currentUrl).resolve(it).toString() }
                if (itemsNextUrl == null && selfLink != null) {
                    val fallbackCursor = relationshipLinks.obj("meta").string("nextCursor")
                        .takeIf(String::isNotBlank)
                        ?: itemsRelationship.resources("data").lastOrNull()
                            ?.obj("meta")
                            ?.string("itemCursor")
                            ?.takeIf(String::isNotBlank)
                    fallbackCursor?.let { cursor ->
                            itemsNextUrl = Uri.parse(java.net.URI(currentUrl).resolve(selfLink).toString()).buildUpon()
                                .appendQueryParameter("page[cursor]", cursor)
                                .appendQueryParameter("sort", "itemIndex")
                                .appendQueryParameter("include", "items")
                                .appendCountryCode()
                                .build()
                                .toString()
                        }
                }
                itemsNextUrl?.let {
                    relationshipTracks += collectRelationshipIds(it, authorization, acceptedType = "tracks")
                }
                if (relationshipTracks.isNotEmpty()) return relationshipTracks
                val includedTracks = document.resources("included")
                    .filter { it.string("type") == "tracks" }
                    .map { it.string("id") }
                    .filter(String::isNotBlank)
                if (includedTracks.isNotEmpty()) return includedTracks
            }
            val links = document.obj("links")
            nextUrl = links.string("next")
                .takeIf(String::isNotBlank)
                ?.let { java.net.URI(currentUrl).resolve(it).toString() }
            if (nextUrl == null) {
                val cursor = links.obj("meta").string("nextCursor").takeIf(String::isNotBlank)
                    ?: document.obj("meta").string("nextCursor").takeIf(String::isNotBlank)
                val self = links.string("self").takeIf(String::isNotBlank)
                if (cursor != null && self != null) {
                    nextUrl = Uri.parse(java.net.URI(currentUrl).resolve(self).toString()).buildUpon()
                        .appendQueryParameter("page[cursor]", cursor)
                        .build()
                        .toString()
                }
            }
        }
        error("TIDAL mostra la playlist nella raccolta, ma non restituisce i suoi brani tramite l'API pubblica.")
    }

    private fun parseTidalTracks(document: JsonObject, fallbackCoverUrl: String): List<Track> {
            val resources = document.resources("data") + document.resources("included")
            val artists = resources.filter { it.string("type") == "artists" }.associateBy { it.string("id") }
            val albums = resources.filter { it.string("type") == "albums" }.associateBy { it.string("id") }
            val artworks = resources.filter { it.string("type") == "artworks" }.associateBy { it.string("id") }
            return resources.filter { it.string("type") == "tracks" }.map { track ->
                val attributes = track.obj("attributes")
                val artistNames = relationshipIds(track, "artists").mapNotNull { artists[it]?.obj("attributes")?.string("name")?.takeIf(String::isNotBlank) }
                val album = relationshipIds(track, "albums").firstNotNullOfOrNull(albums::get)
                Track(
                    id = "td_${track.string("id")}",
                    title = attributes.string("title", "Brano TIDAL"),
                    artist = artistNames.joinToString(", "),
                    album = album?.obj("attributes")?.string("title").orEmpty(),
                    coverUrl = album?.let { coverUrl(it, artworks) }.orEmpty().ifBlank { fallbackCoverUrl },
                    durationSeconds = isoDurationSeconds(attributes.string("duration")),
                    streamUrl = null
                )
            }
    }

    private fun collectRelationshipIds(firstUrl: String, authorization: String, acceptedType: String): List<String> {
        val result = mutableListOf<String>()
        val seenIds = mutableSetOf<String>()
        val seenCursors = mutableSetOf<String>()
        var nextUrl: String? = firstUrl
        var pageCount = 0

        while (nextUrl != null && pageCount < 250 && result.size < 5000) {
            pageCount++
            val currentUrl = nextUrl
            val document = try {
                requestJson(currentUrl, authorization)
            } catch (e: Exception) {
                com.stavemusic.player.diagnostics.AppDiagnostics.log("import", "TIDAL pagina $pageCount errore: ${e.message}")
                break
            }
            val dataList = document.resources("data")
            val extracted = dataList.mapNotNull { item ->
                val type = item.string("type")
                if (type == acceptedType) {
                    item.string("id")
                } else {
                    item.obj("relationships").obj("item").obj("data").string("id").takeIf(String::isNotBlank)
                        ?: item.string("id").takeIf(String::isNotBlank)
                }
            }.filter(String::isNotBlank)

            val newIds = extracted.filter { seenIds.add(it) }
            result += newIds

            com.stavemusic.player.diagnostics.AppDiagnostics.log(
                "import",
                "TIDAL pag $pageCount: estratti ${newIds.size} brani (totale accumulato: ${result.size})"
            )

            if (dataList.isEmpty()) {
                break
            }

            val links = document.obj("links")
            var resolvedNext: String? = extractNextUrl(links, currentUrl)

            if (resolvedNext == null) {
                val nextCursor = links.obj("meta").string("nextCursor").takeIf(String::isNotBlank)
                    ?: links.obj("meta").string("cursor").takeIf(String::isNotBlank)
                    ?: document.obj("meta").string("nextCursor").takeIf(String::isNotBlank)
                    ?: document.obj("meta").string("cursor").takeIf(String::isNotBlank)
                    ?: dataList.lastOrNull()?.obj("meta")?.string("itemCursor")?.takeIf(String::isNotBlank)
                    ?: dataList.lastOrNull()?.obj("meta")?.string("cursor")?.takeIf(String::isNotBlank)
                    ?: dataList.lastOrNull()?.string("cursor")?.takeIf(String::isNotBlank)

                if (!nextCursor.isNullOrBlank() && nextCursor !in seenCursors && newIds.isNotEmpty()) {
                    seenCursors.add(nextCursor)
                    val separator = if (firstUrl.contains("?")) "&" else "?"
                    val encodedCursor = Uri.encode(nextCursor)
                    resolvedNext = "$firstUrl${separator}page%5Bcursor%5D=$encodedCursor"
                }
            }
            nextUrl = resolvedNext
            if (nextUrl != null) {
                try { Thread.sleep(60L) } catch (_: Exception) {}
            }
        }
        return result
    }

    private fun extractNextUrl(links: JsonObject, currentUrl: String): String? {
        val nextElement = links.get("next") ?: return null
        val raw = when {
            nextElement.isJsonPrimitive -> runCatching { nextElement.asString }.getOrNull()
            nextElement.isJsonObject -> nextElement.asJsonObject.string("href").takeIf(String::isNotBlank)
            else -> null
        } ?: return null
        val full = if (raw.startsWith("http")) raw else java.net.URI(currentUrl).resolve(raw).toString()
        return if (!full.contains("countryCode=") && currentUrl.contains("countryCode=")) {
            val country = Uri.parse(currentUrl).getQueryParameter("countryCode")
            if (country != null) {
                if (full.contains("?")) "$full&countryCode=$country" else "$full?countryCode=$country"
            } else full
        } else {
            full
        }
    }

    private fun requestJson(url: String, authorization: String): JsonObject {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", authorization)
            .header("Accept", "application/vnd.api+json")
            .build()
        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = runCatching {
                    JsonParser.parseString(body).asJsonObject.getAsJsonArray("errors")?.firstOrNull()?.asJsonObject?.string("detail")
                }.getOrNull()
                val endpoint = runCatching { Uri.parse(url).path }.getOrNull().orEmpty()
                val message = detail?.takeIf(String::isNotBlank)
                    ?: "TIDAL ha risposto con errore ${response.code} su $endpoint"
                throw TidalApiException(response.code, url, message)
            }
            return JsonParser.parseString(body).asJsonObject
        }
    }

    private suspend fun authorizationHeader(): String {
        var accessToken = secureStore.get(KEY_ACCESS_TOKEN)
        if (accessToken.isNullOrBlank() || prefs.getLong(KEY_EXPIRES_AT, 0L) <= System.currentTimeMillis() + 30_000L) {
            val refreshToken = secureStore.get(KEY_REFRESH_TOKEN) ?: error("Collega nuovamente TIDAL")
            val response = accountsApi.refreshToken(BuildConfig.TIDAL_CLIENT_ID, refreshToken = refreshToken)
            saveTokens(response, refreshToken)
            accessToken = response.access_token
        }
        return "Bearer $accessToken"
    }

    private fun saveTokens(response: SpotifyTokenResponse, existingRefreshToken: String? = null) {
        secureStore.put(KEY_ACCESS_TOKEN, response.access_token)
        secureStore.put(KEY_REFRESH_TOKEN, response.refresh_token ?: existingRefreshToken)
        prefs.edit().putLong(KEY_EXPIRES_AT, System.currentTimeMillis() + response.expires_in * 1000L).apply()
    }

    private fun coverUrl(resource: JsonObject, artworks: Map<String, JsonObject>): String {
        val artwork = relationshipIds(resource, "coverArt").mapNotNull(artworks::get).firstOrNull() ?: return ""
        return artwork.obj("attributes").getAsJsonArray("files")
            ?.mapNotNull { it.asJsonObject }
            ?.maxByOrNull { it.obj("meta").int("width") * it.obj("meta").int("height") }
            ?.string("href")
            .orEmpty()
    }

    private fun relationshipIds(resource: JsonObject, name: String): List<String> =
        resource.obj("relationships").obj(name).resources("data").map { it.string("id") }

    private fun isoDurationSeconds(value: String): Int {
        val match = Regex("PT(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+(?:\\.\\d+)?)S)?").matchEntire(value) ?: return 0
        val hours = match.groupValues[1].toIntOrNull() ?: 0
        val minutes = match.groupValues[2].toIntOrNull() ?: 0
        val seconds = match.groupValues[3].toDoubleOrNull()?.toInt() ?: 0
        return hours * 3600 + minutes * 60 + seconds
    }

    private fun JsonObject.obj(name: String): JsonObject = getAsJsonObject(name) ?: JsonObject()
    private fun JsonObject.string(name: String, fallback: String = ""): String =
        runCatching { get(name)?.takeUnless { it.isJsonNull }?.asString }.getOrNull() ?: fallback
    private fun JsonObject.int(name: String): Int = runCatching { get(name)?.asInt }.getOrNull() ?: 0
    private fun JsonObject.resources(name: String): List<JsonObject> = when (val element = get(name)) {
        null -> emptyList()
        else -> when {
            element.isJsonArray -> element.asJsonArray.mapNotNull { runCatching { it.asJsonObject }.getOrNull() }
            element.isJsonObject -> listOf(element.asJsonObject)
            else -> emptyList()
        }
    }

    private fun Uri.Builder.appendCountryCode(): Uri.Builder = apply {
        Locale.getDefault().country.takeIf { it.length == 2 }?.let { appendQueryParameter("countryCode", it) }
    }

    companion object {
        private const val API_BASE = "https://openapi.tidal.com/v2"
        private const val PREFS_NAME = "tidal_import_auth"
        private const val KEY_ACCESS_TOKEN = "access_token"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_EXPIRES_AT = "expires_at"
        private const val KEY_VERIFIER = "pkce_verifier"
        private const val KEY_STATE = "oauth_state"
    }
}
