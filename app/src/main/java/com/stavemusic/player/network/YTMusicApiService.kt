package com.stavemusic.player.network

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.stavemusic.player.StaveApp
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.Album
import com.stavemusic.player.model.LyricLine
import com.stavemusic.player.model.Track
import kotlinx.coroutines.TimeoutCancellationException
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class SearchResponse(
    val tracks: List<Track>
)

data class SearchAlbumsResponse(
    val albums: List<Album>
)

data class StreamResponse(
    val id: String,
    val streamUrl: String,
    val directStreamUrl: String? = null,
    val title: String?,
    val artist: String?,
    // Metadati loudness/true-peak reali misurati dal backend per la normalizzazione DSP.
    val loudness_lufs: Float? = null,
    val true_peak_dbtp: Float? = null
)

data class ResolvedAudioSource(
    val primaryUrl: String,
    val fallbackUrl: String? = null,
    val loudnessLufs: Float? = null,
    val truePeakDbtp: Float? = null,
)

data class LyricsResponse(
    val lyrics: List<LyricLine> = emptyList(),
    val synced: Boolean = false,
    val instrumental: Boolean = false
)

data class BackendStatusResponse(
    val status: String = "",
)

data class RadioResponse(
    val tracks: List<com.stavemusic.player.model.Track> = emptyList(),
    val total: Int = 0
)

data class PlaylistImportUrlRequest(
    val url: String
)

data class PlaylistImportTrackDto(
    val id: String? = null,
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationSeconds: Int = 0,
    val coverUrl: String? = null
)

data class PlaylistImportUrlResponse(
    val title: String = "",
    val coverUrl: String? = null,
    val trackCount: Int = 0,
    val tracks: List<PlaylistImportTrackDto> = emptyList()
)

interface YTMusicApi {
    @GET(".")
    suspend fun status(): BackendStatusResponse

    @GET("api/search")
    suspend fun searchTracks(@Query("q") query: String): SearchResponse

    @GET("api/search_albums")
    suspend fun searchAlbums(@Query("q") query: String): SearchAlbumsResponse

    @GET("api/album_details")
    suspend fun getAlbumDetails(@Query("id") albumId: String): Album

    @GET("api/explore/charts")
    suspend fun getExploreCharts(
        @Query("country") country: String = "IT",
        @Query("limit") limit: Int = 50,
        @Query("force_refresh") forceRefresh: Boolean = false
    ): com.stavemusic.player.model.ChartsResponse

    @GET("api/explore/playlists")
    suspend fun getCuratedPlaylists(
        @Query("force_refresh") forceRefresh: Boolean = false
    ): com.stavemusic.player.model.CuratedPlaylistsResponse

    @GET("api/playlist/details")
    suspend fun getCuratedPlaylistDetails(
        @Query("id") playlistId: String,
        @Query("source") source: String = "deezer",
        @Query("force_refresh") forceRefresh: Boolean = false
    ): com.stavemusic.player.model.Playlist

    @GET("api/stream")
    suspend fun getStreamUrl(
        @Query("id") videoId: String,
        @Query("q") searchQuery: String? = null,
        @Query("quality") quality: String? = null,
        @Query("duration") duration: Int? = null,
        @Query("title") title: String? = null,
        @Query("artist") artist: String? = null,
        @Query("album") album: String? = null
    ): StreamResponse

    @GET("api/radio")
    suspend fun getTrackRadio(
        @Query("track_id") trackId: String? = null,
        @Query("artist") artist: String? = null,
        @Query("title") title: String? = null,
        @Query("limit") limit: Int = 25
    ): RadioResponse

    @GET("api/lyrics")
    suspend fun getLyrics(
        @Query("id") videoId: String,
        @Query("title") title: String,
        @Query("artist") artist: String,
        @Query("album") album: String,
        @Query("duration") durationSeconds: Int
    ): LyricsResponse

    @retrofit2.http.POST("api/stream/prefetch")
    suspend fun prefetchStreams(
        @retrofit2.http.Body request: PrefetchRequest
    ): PrefetchResponse

    @retrofit2.http.POST("api/license/redeem")
    suspend fun redeemLicense(
        @retrofit2.http.Body request: LicenseRedeemRequest
    ): LicenseRedeemResponse

    @retrofit2.http.POST("api/auth/register")
    suspend fun register(
        @retrofit2.http.Body request: AuthRegisterRequest
    ): AuthResponse

    @retrofit2.http.POST("api/auth/verify-registration")
    suspend fun verifyRegistration(
        @retrofit2.http.Body request: VerifyRegistrationRequest
    ): AuthResponse

    @retrofit2.http.POST("api/auth/resend-registration-code")
    suspend fun resendRegistrationCode(
        @retrofit2.http.Body request: ResendRegistrationCodeRequest
    ): ResendRegistrationCodeResponse

    @retrofit2.http.POST("api/auth/login")
    suspend fun login(
        @retrofit2.http.Body request: AuthLoginRequest
    ): AuthResponse

    @retrofit2.http.POST("api/auth/verify-login")
    suspend fun verifyLogin(
        @retrofit2.http.Body request: VerifyLoginRequest
    ): AuthResponse

    @retrofit2.http.POST("api/auth/resend-login-code")
    suspend fun resendLoginCode(
        @retrofit2.http.Body request: ResendLoginCodeRequest
    ): ResendLoginCodeResponse

    @retrofit2.http.POST("api/auth/refresh")
    suspend fun refresh(
        @retrofit2.http.Body request: AuthRefreshRequest
    ): AuthResponse

    @retrofit2.http.POST("api/auth/forgot-password")
    suspend fun forgotPassword(
        @retrofit2.http.Body request: ForgotPasswordRequest
    ): ForgotPasswordResponse

    @retrofit2.http.POST("api/auth/verify-reset-code")
    suspend fun verifyResetCode(
        @retrofit2.http.Body request: VerifyResetCodeRequest
    ): VerifyResetCodeResponse

    @retrofit2.http.POST("api/auth/reset-password")
    suspend fun resetPassword(
        @retrofit2.http.Body request: ResetPasswordRequest
    ): ResetPasswordResponse

    @retrofit2.http.POST("api/me/player/events")
    suspend fun sendBatchPlayerEvents(
        @retrofit2.http.Header("Authorization") bearerToken: String? = null,
        @retrofit2.http.Header("X-Device-ID") deviceId: String? = null,
        @retrofit2.http.Body request: PlayerBatchEventsRequest
    ): PlayerBatchEventsResponse

    @retrofit2.http.GET("api/auth/me")
    suspend fun getMe(
        @retrofit2.http.Header("Authorization") bearerToken: String
    ): AuthMeResponse

    @retrofit2.http.POST("api/auth/redeem_pro")
    suspend fun redeemProToAccount(
        @retrofit2.http.Header("Authorization") bearerToken: String,
        @retrofit2.http.Body request: AuthRedeemProRequest
    ): AuthResponse

    @retrofit2.http.POST("api/user/sync_library")
    suspend fun syncLibrary(
        @retrofit2.http.Header("Authorization") bearerToken: String,
        @retrofit2.http.Body request: CloudLibrarySyncRequest
    ): CloudLibrarySyncResponse

    @retrofit2.http.GET("api/user/sync_library")
    suspend fun getCloudLibrary(
        @retrofit2.http.Header("Authorization") bearerToken: String
    ): CloudLibraryDataResponse

    @retrofit2.http.POST("api/user/sync_delta")
    suspend fun syncDelta(
        @retrofit2.http.Header("Authorization") bearerToken: String,
        @retrofit2.http.Body request: DeltaSyncRequest
    ): DeltaSyncResponse

    @retrofit2.http.GET("api/user/sync_delta")
    suspend fun getSyncDelta(
        @retrofit2.http.Header("Authorization") bearerToken: String,
        @retrofit2.http.Query("since_revision") sinceRevision: Long,
        @retrofit2.http.Header("If-None-Match") ifNoneMatch: String? = null
    ): retrofit2.Response<DeltaCatchUpResponse>

    @retrofit2.http.POST("api/playback/session/heartbeat")
    suspend fun playbackSessionHeartbeat(
        @retrofit2.http.Header("Authorization") bearerToken: String,
        @retrofit2.http.Body request: PlaybackSessionHeartbeatRequest
    ): PlaybackSessionHeartbeatResponse

    @retrofit2.http.GET("api/playback/session/active")
    suspend fun getActivePlaybackSession(
        @retrofit2.http.Header("Authorization") bearerToken: String
    ): ActivePlaybackSessionResponse

    @retrofit2.http.POST("api/diagnostics/crash")
    suspend fun reportCrash(
        @retrofit2.http.Body request: CrashReportRequest
    ): CrashReportResponse

    @retrofit2.http.GET("api/app/version")
    suspend fun getAppVersion(): AppVersionResponse

    @retrofit2.http.POST("api/user/profile")
    suspend fun updateProfile(
        @retrofit2.http.Header("Authorization") bearerToken: String,
        @retrofit2.http.Body request: UpdateProfileRequest
    ): SimpleStatusResponse

    @retrofit2.http.POST("api/user/avatar")
    suspend fun uploadAvatar(
        @retrofit2.http.Header("Authorization") bearerToken: String,
        @retrofit2.http.Body request: UploadAvatarRequest
    ): UploadAvatarResponse

    @retrofit2.http.POST("api/user/playlist/cover")
    suspend fun uploadPlaylistCover(
        @retrofit2.http.Header("Authorization") bearerToken: String,
        @retrofit2.http.Body request: UploadPlaylistCoverRequest
    ): UploadPlaylistCoverResponse

    @retrofit2.http.GET("api/user/devices")
    suspend fun getUserDevices(
        @retrofit2.http.Header("Authorization") bearerToken: String
    ): List<UserDeviceDto>

    @retrofit2.http.DELETE("api/user/devices/{deviceId}")
    suspend fun removeUserDevice(
        @retrofit2.http.Header("Authorization") bearerToken: String,
        @retrofit2.http.Path("deviceId") deviceId: String
    ): DeviceRevokeResponse

    @retrofit2.http.POST("api/playlist/import_url")
    suspend fun importPlaylistFromUrl(
        @retrofit2.http.Body request: PlaylistImportUrlRequest
    ): PlaylistImportUrlResponse
}

data class SimpleStatusResponse(
    val success: Boolean = true,
    val message: String? = null
)

data class UpdateProfileRequest(
    val display_name: String? = null,
    val avatar_url: String? = null,
    val bio: String? = null
)

data class UploadAvatarRequest(
    val avatar_base64: String
)

data class UploadAvatarResponse(
    val success: Boolean,
    val avatar_url: String? = null,
    val message: String? = null
)

data class UploadPlaylistCoverRequest(
    val playlist_id: String,
    val cover_base64: String
)

data class UploadPlaylistCoverResponse(
    val success: Boolean = false,
    val custom_cover_url: String? = null,
    val message: String? = null
)

data class AppVersionResponse(
    val latest_version_code: Int = 1,
    val latest_version_name: String = "1.0.0",
    val min_required_version_code: Int = 1,
    val title: String? = null,
    val release_notes: String? = null,
    val apk_url: String? = null,
    val sha256: String? = null,
    val is_mandatory: Boolean = false
)

data class CrashReportRequest(
    val device_id: String? = "",
    val app_version: String? = "",
    val device_model: String? = "",
    val android_version: String? = "",
    val error_message: String? = "",
    val stack_trace: String? = "",
    val log_excerpt: String? = ""
)

data class CrashReportResponse(
    val status: String = "OK",
    val message: String = ""
)

data class AuthUser(
    val id: String = "",
    val username: String = "",
    val email: String? = "",
    val account_tier: String = "free",
    val license_code: String? = null,
    val display_name: String? = null,
    val avatar_url: String? = null,
    val bio: String? = null
)

data class AuthResponse(
    val success: Boolean,
    val token: String? = null,
    val refresh_token: String? = null,
    val user: AuthUser? = null,
    val message: String? = null,
    val requires_verification: Boolean = false,
    val requires_2fa: Boolean = false,
    val login_ticket: String? = null,
    val email_masked: String? = null
)

data class VerifyLoginRequest(
    val login_ticket: String,
    val code: String,
    val device_id: String = ""
)

data class ResendLoginCodeRequest(
    val login_ticket: String
)

data class ResendLoginCodeResponse(
    val success: Boolean,
    val message: String
)

data class VerifyRegistrationRequest(
    val username: String,
    val code: String,
    val device_id: String = ""
)

data class ResendRegistrationCodeRequest(
    val username: String
)

data class ResendRegistrationCodeResponse(
    val success: Boolean,
    val message: String
)

data class AuthMeResponse(
    val success: Boolean,
    val user: AuthUser? = null
)

data class AuthRegisterRequest(
    val username: String,
    val password: String,
    val email: String = "",
    val display_name: String = "",
    val device_id: String = ""
)

data class AuthLoginRequest(
    val username: String,
    val password: String,
    val device_id: String = ""
)

data class AuthRefreshRequest(
    val refresh_token: String,
    val device_id: String = ""
)

data class AuthRedeemProRequest(
    val code: String
)

data class ForgotPasswordRequest(
    val identifier: String
)

data class ForgotPasswordResponse(
    val success: Boolean,
    val message: String
)

data class VerifyResetCodeRequest(
    val identifier: String,
    val code: String
)

data class VerifyResetCodeResponse(
    val success: Boolean,
    val reset_token: String? = null,
    val masked_email: String? = null,
    val username: String? = null,
    val message: String? = null
)

data class ResetPasswordRequest(
    val reset_token: String,
    val new_password: String
)

data class ResetPasswordResponse(
    val success: Boolean,
    val message: String
)

data class PrefetchItem(
    val id: String,
    val q: String,
    val duration: Int? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null
)

data class PrefetchRequest(
    val items: List<PrefetchItem>
)

data class PrefetchResponse(
    val status: String,
    val enqueued: Int
)

data class PlayerEventItem(
    val event_type: String,
    val track_id: String,
    val tier: String? = null,
    val position_ms: Long = 0L,
    val ms_played: Long = 0L,
    val reason: String? = null,
    val client_ts: Double = System.currentTimeMillis() / 1000.0
)

data class PlayerBatchEventsRequest(
    val events: List<PlayerEventItem>
)

data class PlayerBatchEventsResponse(
    val success: Boolean = true,
    val count: Int = 0
)

data class DeviceInfoPayload(
    val device_id: String,
    val device_name: String,
    val device_type: String = "android",
    val app_version: String = "1.0.0"
)

data class DeletedItemDto(
    val id: String,
    val deleted_at: Double = 0.0,
    /** true = revoca esplicita di una rimozione (re-add): il server rimuove il tombstone. */
    val revoked: Boolean = false
)

data class UserDeviceDto(
    val id: String = "",
    val user_id: String? = null,
    val device_id: String = "",
    val device_name: String = "",
    val device_type: String = "android",
    val app_version: String = "1.0.0",
    val ip_address: String? = null,
    val last_active: Double = 0.0,
    val created_at: Double = 0.0,
    val is_current: Boolean = false
)

data class DeviceRevokeResponse(
    val status: String? = null,
    val device_id: String? = null,
    val success: Boolean = true
) {
    val isSuccess: Boolean get() = status == "revoked" || success
}

data class CloudLibrarySyncRequest(
    val playlists_json: String = "[]",
    val liked_tracks_json: String = "[]",
    val recently_played_json: String = "[]",
    val followed_artists_json: String = "[]",
    val saved_albums_json: String = "[]",
    val deleted_items_json: String = "[]",
    val listening_stats_json: String = "{}",
    val device_info: DeviceInfoPayload? = null
)

data class CloudLibrarySyncResponse(
    val success: Boolean = true,
    val server_time: Double = 0.0,
    val updated_at: Double = 0.0,
    val revision: Long = 0L,
    val playlists_json: String = "[]",
    val liked_tracks_json: String = "[]",
    val recently_played_json: String = "[]",
    val followed_artists_json: String = "[]",
    val saved_albums_json: String = "[]",
    val deleted_items_json: String = "[]",
    val listening_stats_json: String = "{}"
)

data class CloudLibraryDataResponse(
    val playlists_json: String = "[]",
    val liked_tracks_json: String = "[]",
    val recently_played_json: String = "[]",
    val followed_artists_json: String = "[]",
    val saved_albums_json: String = "[]",
    val deleted_items_json: String = "[]",
    val listening_stats_json: String = "{}",
    val server_time: Double = 0.0,
    val updated_at: Double = 0.0,
    val revision: Long = 0L
)

data class DeltaMutationDto(
    val mutation_id: String,
    val action: String,
    val timestamp: Double? = null,
    val payload: Map<String, Any?> = emptyMap()
)

data class DeltaSyncRequest(
    val base_revision: Long = 0L,
    val device_id: String = "",
    val mutations: List<DeltaMutationDto> = emptyList()
)

data class DeltaSyncResponse(
    val success: Boolean = true,
    val revision: Long = 0L,
    val current_revision: Long = 0L,
    val server_time: Double = 0.0,
    val applied: List<String> = emptyList(),
    val applied_mutations: List<String> = emptyList(),
    val ignored: List<String> = emptyList(),
    val ignored_mutations: List<String> = emptyList(),
    val require_full_sync: Boolean = false
)

data class DeltaEventDto(
    val revision: Long = 0L,
    val device_id: String? = null,
    val mutation_id: String? = null,
    val action: String = "",
    val payload: Map<String, Any?> = emptyMap(),
    val timestamp: Double? = null
)

data class DeltaCatchUpResponse(
    val success: Boolean = true,
    val revision: Long = 0L,
    val current_revision: Long = 0L,
    val server_time: Double = 0.0,
    val require_full_sync: Boolean = false,
    val events: List<DeltaEventDto> = emptyList()
)

data class DeltaPushFrame(
    val type: String = "",
    val from_revision: Long = 0L,
    val to_revision: Long = 0L,
    val events: List<DeltaEventDto> = emptyList(),
    val timestamp: Double = 0.0
)

data class LicenseRedeemRequest(
    val code: String,
    val device_id: String
)

data class LicenseRedeemResponse(
    val success: Boolean,
    val message: String
)

data class PlaybackSessionHeartbeatRequest(
    val device_id: String,
    val device_name: String = "Dispositivo Android",
    val track_id: String = "",
    val track_title: String = "",
    val is_playing: Boolean = true,
    val action: String = "heartbeat" // "start", "heartbeat", "stop"
)

data class PlaybackSessionHeartbeatResponse(
    val status: String = "ACTIVE", // "ACTIVE", "PAUSED_BY_OTHER_DEVICE", "STOPPED"
    val active_device_id: String? = null,
    val active_device_name: String? = null,
    val active_track_title: String? = null
)

data class ActivePlaybackSessionResponse(
    val has_active_playback: Boolean = false,
    val device_id: String? = null,
    val device_name: String? = null,
    val track_id: String? = null,
    val track_title: String? = null,
    val last_seen: Double? = null
)

data class DeezerArtist(val name: String)
data class DeezerAlbum(val title: String, val cover_medium: String?, val cover_xl: String? = null)
data class DeezerTrack(val id: Long, val title: String, val artist: DeezerArtist, val album: DeezerAlbum, val preview: String, val duration: Int)
data class DeezerSearchResponse(val data: List<DeezerTrack>?)

data class DeezerArtistData(
    val id: Long,
    val name: String,
    val picture: String? = null,
    val picture_small: String? = null,
    val picture_medium: String? = null,
    val picture_big: String? = null,
    val picture_xl: String? = null,
    val nb_fan: Int? = null
)
data class DeezerArtistSearchResponse(val data: List<DeezerArtistData>?)

interface DeezerApi {
    @GET("search")
    suspend fun search(@Query("q") query: String): DeezerSearchResponse

    @GET("track/isrc:{isrc}")
    suspend fun getTrackByIsrc(@Path("isrc") isrc: String): DeezerTrack

    @GET("search/artist")
    suspend fun searchArtist(
        @Query("q") query: String,
        @Query("limit") limit: Int = 30
    ): DeezerArtistSearchResponse
}

data class ITunesTrackResult(
    val trackId: Long,
    val trackName: String?,
    val artistName: String?,
    val collectionName: String?,
    val artworkUrl100: String?,
    val trackTimeMillis: Int?,
    val previewUrl: String?
)
data class ITunesTrackSearchResponse(val results: List<ITunesTrackResult>?)

data class ITunesAlbumResult(
    val collectionId: Long,
    val collectionName: String?,
    val artistName: String?,
    val artworkUrl100: String?,
    val releaseDate: String?
)
data class ITunesAlbumSearchResponse(val results: List<ITunesAlbumResult>?)

data class ITunesLookupResult(
    val wrapperType: String?,
    val collectionType: String?,
    val collectionId: Long?,
    val collectionName: String?,
    val trackId: Long?,
    val trackName: String?,
    val artistName: String?,
    val artworkUrl100: String?,
    val releaseDate: String?,
    val trackTimeMillis: Long?,
    val trackNumber: Int?,
    val previewUrl: String?
)

data class ITunesLookupResponse(
    val resultCount: Int?,
    val results: List<ITunesLookupResult>?
)

interface ITunesApi {
    @GET("search")
    suspend fun searchTracks(
        @Query("term") term: String,
        @Query("entity") entity: String = "song",
        @Query("limit") limit: Int = 30
    ): ITunesTrackSearchResponse

    @GET("search")
    suspend fun searchAlbums(
        @Query("term") term: String,
        @Query("entity") entity: String = "album",
        @Query("limit") limit: Int = 15,
        @Query("attribute") attribute: String? = null
    ): ITunesAlbumSearchResponse

    @GET("lookup")
    suspend fun lookupAlbum(
        @Query("id") albumId: String,
        @Query("entity") entity: String = "song",
        @Query("country") country: String = "IT"
    ): ITunesLookupResponse
}

object NetworkClient {

    private data class BackendCandidate(
        val name: String,
        val api: YTMusicApi
    )

    private const val BACKEND_FAILURE_COOLDOWN_MS = 120_000L
    private const val BACKEND_ATTEMPT_TIMEOUT_MS = 6_000L
    private const val BACKEND_TOTAL_TIMEOUT_MS = 10_000L
    private const val PUBLIC_FALLBACK_TIMEOUT_MS = 4_000L
    private const val BACKEND_PROBE_STAGGER_MS = 80L
    private const val BACKEND_PROBE_TIMEOUT_MS = 3_000L
    private const val BACKEND_PROBE_TOTAL_TIMEOUT_MS = 4_000L
    private const val PREFS_NAME = "stave_network_prefs"
    private const val KEY_PREFERRED_BACKEND = "preferred_backend"
    private val backendFailureUntil = ConcurrentHashMap<String, Long>()
    private val backendRateLimitedUntil = ConcurrentHashMap<String, Long>()
    private val syncBackendFailureUntil = ConcurrentHashMap<String, Long>()
    private val syncBackendRateLimitedUntil = ConcurrentHashMap<String, Long>()
    private const val SYNC_ATTEMPT_TIMEOUT_MS = 30_000L
    private const val SYNC_TOTAL_TIMEOUT_MS = 45_000L
    private const val SYNC_FAILURE_COOLDOWN_MS = 30_000L
    private const val RATE_LIMIT_DEFAULT_COOLDOWN_MS = 15_000L
    private const val RATE_LIMIT_MAX_COOLDOWN_MS = 60_000L
    @Volatile
    private var preferredBackend: String? = "remote"
    @Volatile
    private var preferRemoteBackend: Boolean = true
    private val backendProbeMutex = Mutex()
    private val backendConnectionPool = StaveHttpClient.pool
    private val clientScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    @Volatile
    private var appContext: Context? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
        loadPersistedBackend()
        clientScope.launch(Dispatchers.IO) {
            runCatching { warmUpBackend() }
        }
    }

    private fun getPrefs(): SharedPreferences? {
        return appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?: runCatching { StaveApp.instance.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }.getOrNull()
    }

    private fun loadPersistedBackend() {
        preferredBackend = "remote"
    }

    private fun persistPreferredBackend(name: String?) {
        preferredBackend = name
        if (name != null) {
            runCatching {
                getPrefs()?.edit()?.putString(KEY_PREFERRED_BACKEND, name)?.apply()
            }
        }
    }

    private fun probeLanInBackground() {
        // Dismesso: con il backend 100% cloud su VPS, nessun probe LAN residuo
        return
    }

    // === CONFIGURAZIONE BACKEND ===
    val API_KEY: String = com.stavemusic.player.BuildConfig.STAVE_API_KEY
    val REMOTE_BACKEND_URL: String = com.stavemusic.player.BuildConfig.STAVE_REMOTE_BACKEND_URL
    val LAN_BACKEND_IP: String = com.stavemusic.player.BuildConfig.STAVE_LAN_BACKEND_IP

    private const val LOCAL_BACKEND_URL = "http://127.0.0.1:8000/"
    private const val EMULATOR_BACKEND_URL = "http://10.0.2.2:8000/"
    internal val LAN_BACKEND_URL: String? =
        if (LAN_BACKEND_IP.isBlank()) null else "http://$LAN_BACKEND_IP:8000/"
    internal val REMOTE_URL: String? =
        REMOTE_BACKEND_URL.ifBlank { null }?.let { if (it.endsWith("/")) it else "$it/" }
    private const val DEEZER_BASE_URL = "https://api.deezer.com/"
    private const val ITUNES_BASE_URL = "https://itunes.apple.com/"
    internal const val INVIDIOUS_BASE_URL = "https://inv.tux.pizza/"


    private val localOkHttpClient: OkHttpClient by lazy {
        StaveHttpClient.newClientBuilder()
            .connectTimeout(3500, TimeUnit.MILLISECONDS)
            .readTimeout(3500, TimeUnit.MILLISECONDS)
            .callTimeout(35, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Dedicated OkHttpClient for cloud library synchronization (full snapshot merge and delta events).
     * Serializing and merging massive JSON libraries (>600KB) on the server requires generous
     * socket and call timeouts (60s read/write, 90s call), preventing premature timeout exceptions during sync operations.
     */
    private val syncOkHttpClient: OkHttpClient by lazy {
        StaveHttpClient.newClientBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(90, TimeUnit.SECONDS)
            .build()
    }

    private val syncApiCache = ConcurrentHashMap<String, YTMusicApi>()

    private fun getSyncApi(baseUrl: String): YTMusicApi =
        syncApiCache.computeIfAbsent(baseUrl) { url ->
            Retrofit.Builder()
                .baseUrl(url)
                .client(syncOkHttpClient)
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(YTMusicApi::class.java)
        }

    /**
     * Dedicated OkHttpClient for playlist URL imports (Spotify, Apple Music, Deezer, YouTube).
     * Scraping and paginating large playlists (up to 5,000 tracks) across multiple external
     * endpoints requires generous socket and call timeouts to completely eliminate read timeout drops.
     */
    private val importOkHttpClient: OkHttpClient by lazy {
        StaveHttpClient.newClientBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    private val importApiCache = ConcurrentHashMap<String, YTMusicApi>()

    private fun getImportApi(baseUrl: String): YTMusicApi =
        importApiCache.computeIfAbsent(baseUrl) { url ->
            Retrofit.Builder()
                .baseUrl(url)
                .client(importOkHttpClient)
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(YTMusicApi::class.java)
        }

    /**
     * Media3 shares the backend connection pool used to resolve a stream. When /api/stream and
     * /api/audio point to the same host this avoids opening a second TCP/TLS connection before
     * the first bytes of audio, while intentionally keeping playback free of an overall timeout.
     */
    internal val playbackOkHttpClient: OkHttpClient get() = StaveHttpClient.playbackClient

    private val publicOkHttpClient: OkHttpClient by lazy {
        StaveHttpClient.externalClientBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .build()
                chain.proceed(request)
            }
            .build()
    }

    val remoteApi: YTMusicApi? by lazy {
        REMOTE_URL?.let { buildApi(it) }
    }

    val lanApi: YTMusicApi? by lazy {
        LAN_BACKEND_URL?.let { buildApi(it) }
    }

    val localApi: YTMusicApi by lazy {
        buildApi(LOCAL_BACKEND_URL)
    }

    val emulatorApi: YTMusicApi by lazy {
        buildApi(EMULATOR_BACKEND_URL)
    }

    fun getPreferredBaseUrl(): String {
        return ""
    }

    internal fun computeHttpErrorCooldownMs(
        error: retrofit2.HttpException,
        defaultCooldownMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        if (error.code() != 429) return defaultCooldownMs
        val retryAfterHeader = error.response()?.headers()?.get("Retry-After")
        val parsedMs = RateLimitInterceptor.parseRetryAfterMs(retryAfterHeader, nowMs)
        return (parsedMs ?: RATE_LIMIT_DEFAULT_COOLDOWN_MS).coerceIn(1_000L, RATE_LIMIT_MAX_COOLDOWN_MS)
    }

    private fun buildApi(baseUrl: String): YTMusicApi =
        Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(localOkHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(YTMusicApi::class.java)

    @Volatile
    private var lastLoggedBackend: String? = null

    private fun logActiveBackend(backendName: String) {
        if (lastLoggedBackend != backendName) {
            lastLoggedBackend = backendName
            AppDiagnostics.log("network", "Backend attivo commutato su: $backendName")
        }
    }

    /**
     * Uses one healthy backend at a time. The old fan-out implementation sent every search and
     * stream request to all configured endpoints, leaking queries and overloading the server.
     * When [requireSecure] is true, cleartext LAN endpoints are excluded to protect sensitive credentials.
     */
    suspend fun <T> tryBackends(requireSecure: Boolean = false, block: suspend (YTMusicApi) -> T): T {
        if (preferredBackend == null) {
            loadPersistedBackend()
        }
        if (preferredBackend == null) {
            runCatching { warmUpBackend() }
        }
        val allCandidates = orderedBackendCandidates(requireSecure)
        val now = System.currentTimeMillis()
        val availableCandidates = allCandidates.filter { candidate ->
            (backendFailureUntil[candidate.name] ?: 0L) <= now
        }
        if (availableCandidates.isEmpty() && allCandidates.isNotEmpty()) {
            val allRateLimited = allCandidates.all { (backendRateLimitedUntil[it.name] ?: 0L) > now }
            if (allRateLimited) {
                val remainingCooldownMs = allCandidates.minOf { (backendRateLimitedUntil[it.name] ?: now) - now }
                    .coerceAtLeast(1_000L)
                throw RateLimitedException(remainingCooldownMs)
            }
        }
        val preferredForCurrentRoute = preferredBackend?.takeIf { backendName ->
            backendName == "remote" ||
                (com.stavemusic.player.BuildConfig.DEBUG && isProbablyEmulator() && (backendName == "emulator" || backendName == "local"))
        }
        val candidates = (availableCandidates.ifEmpty { allCandidates })
            .sortedBy { if (it.name == preferredForCurrentRoute) 0 else 1 }
        if (candidates.isEmpty()) error("Nessun endpoint backend sicuro configurato")

        val deadline = android.os.SystemClock.elapsedRealtime() + BACKEND_TOTAL_TIMEOUT_MS
        var firstError: Throwable? = null
        for (backend in candidates) {
            val remainingMs = deadline - android.os.SystemClock.elapsedRealtime()
            if (remainingMs <= 0L) break
            try {
                val value = withTimeout(minOf(BACKEND_ATTEMPT_TIMEOUT_MS, remainingMs)) {
                    block(backend.api)
                }
                persistPreferredBackend(backend.name)
                backendFailureUntil.remove(backend.name)
                backendRateLimitedUntil.remove(backend.name)
                logActiveBackend(backend.name)
                return value
            } catch (error: TimeoutCancellationException) {
                backendFailureUntil[backend.name] =
                    System.currentTimeMillis() + BACKEND_FAILURE_COOLDOWN_MS
                if (firstError == null) firstError = error
            } catch (error: CancellationException) {
                throw error
            } catch (error: retrofit2.HttpException) {
                // Gli errori 4xx (eccetto 408 e 429) sono client-side e vanno propagati subito,
                // mentre 5xx e altri transienti vengono gestiti con backoff.
                if (error.code() in 400..499 && error.code() != 408 && error.code() != 429) {
                    throw error
                }
                val nowMs = System.currentTimeMillis()
                val cooldownMs = computeHttpErrorCooldownMs(error, BACKEND_FAILURE_COOLDOWN_MS, nowMs)
                backendFailureUntil[backend.name] = nowMs + cooldownMs
                if (error.code() == 429) {
                    backendRateLimitedUntil[backend.name] = nowMs + cooldownMs
                }
                if (firstError == null) firstError = error
                AppDiagnostics.log("network", "Backend ${backend.name} fallito con HTTP ${error.code()} (cooldown ${cooldownMs}ms): ${error.message}")
            } catch (error: Throwable) {
                backendFailureUntil[backend.name] =
                    System.currentTimeMillis() + BACKEND_FAILURE_COOLDOWN_MS
                if (firstError == null) firstError = error
                AppDiagnostics.log("network", "Backend ${backend.name} errore generico: ${error.message}")
            }
        }
        throw firstError ?: IllegalStateException("Nessun endpoint backend raggiungibile")
    }

    suspend fun <T> tryBackendsResult(requireSecure: Boolean = false, block: suspend (YTMusicApi) -> T): NetworkResult<T> {
        return try {
            val result = tryBackends(requireSecure, block)
            NetworkResult.Success(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RateLimitedException) {
            NetworkResult.Error("Troppe richieste. Attendi qualche secondo.", 429, e)
        } catch (e: retrofit2.HttpException) {
            val serverDetail = runCatching {
                val body = e.response()?.errorBody()?.string()
                if (!body.isNullOrBlank()) {
                    val json = com.google.gson.JsonParser.parseString(body).asJsonObject
                    when {
                        json.has("detail") && !json.get("detail").isJsonNull -> json.get("detail").asString
                        json.has("message") && !json.get("message").isJsonNull -> json.get("message").asString
                        else -> null
                    }
                } else null
            }.getOrNull()

            val message = serverDetail ?: when (e.code()) {
                401 -> "Sessione scaduta. Effettua di nuovo l'accesso."
                403 -> "Permesso negato. Verifica i tuoi permessi."
                404 -> "Risorsa non trovata."
                408 -> "Tempo di attesa scaduto. Riprova più tardi."
                429 -> "Troppe richieste. Attendi qualche secondo."
                in 400..499 -> "Errore nella richiesta (${e.code()})."
                in 500..599 -> "Errore interno del server (${e.code()}). Riprova più tardi."
                else -> "Errore di rete: ${e.message}"
            }
            NetworkResult.Error(message, e.code(), e)
        } catch (e: TimeoutCancellationException) {
            NetworkResult.Error("Tempo di connessione scaduto. Il server non risponde.", null, e)
        } catch (e: Exception) {
            NetworkResult.Error("Errore imprevisto: ${e.message}", null, e)
        }
    }

    /**
     * Dedicated backend router for cloud library synchronization.
     * Uses [syncOkHttpClient] with generous timeouts (60s read/write) and maintains an independent cooldown
     * [syncBackendFailureUntil] so that sync latency or transient network hiccups NEVER block streaming,
     * charts, search, or home screen browsing.
     */
    suspend fun <T> trySyncBackends(requireSecure: Boolean = true, block: suspend (YTMusicApi) -> T): T {
        if (preferredBackend == null) {
            loadPersistedBackend()
        }
        val allCandidates = orderedSyncBackendCandidates(requireSecure)
        val now = System.currentTimeMillis()
        val availableCandidates = allCandidates.filter { candidate ->
            (syncBackendFailureUntil[candidate.name] ?: 0L) <= now
        }
        if (availableCandidates.isEmpty() && allCandidates.isNotEmpty()) {
            val allRateLimited = allCandidates.all { (syncBackendRateLimitedUntil[it.name] ?: 0L) > now }
            if (allRateLimited) {
                val remainingCooldownMs = allCandidates.minOf { (syncBackendRateLimitedUntil[it.name] ?: now) - now }
                    .coerceAtLeast(1_000L)
                throw RateLimitedException(remainingCooldownMs)
            }
        }
        val preferredForCurrentRoute = preferredBackend?.takeIf { backendName ->
            backendName == "remote" ||
                (com.stavemusic.player.BuildConfig.DEBUG && isProbablyEmulator() && (backendName == "emulator" || backendName == "local"))
        }
        val candidates = (availableCandidates.ifEmpty { allCandidates })
            .sortedBy { if (it.name == preferredForCurrentRoute) 0 else 1 }
        if (candidates.isEmpty()) error("Nessun endpoint backend configurato per la sincronizzazione")

        val deadline = android.os.SystemClock.elapsedRealtime() + SYNC_TOTAL_TIMEOUT_MS
        var firstError: Throwable? = null
        for (backend in candidates) {
            val remainingMs = deadline - android.os.SystemClock.elapsedRealtime()
            if (remainingMs <= 0L) break
            try {
                val value = withTimeout(minOf(SYNC_ATTEMPT_TIMEOUT_MS, remainingMs)) {
                    block(backend.api)
                }
                syncBackendFailureUntil.remove(backend.name)
                syncBackendRateLimitedUntil.remove(backend.name)
                return value
            } catch (error: TimeoutCancellationException) {
                syncBackendFailureUntil[backend.name] =
                    System.currentTimeMillis() + SYNC_FAILURE_COOLDOWN_MS
                if (firstError == null) firstError = error
                AppDiagnostics.log("sync", "Sync backend ${backend.name} timeout dopo 30s")
            } catch (error: CancellationException) {
                throw error
            } catch (error: retrofit2.HttpException) {
                if (error.code() in 400..499 && error.code() != 408 && error.code() != 429) {
                    throw error
                }
                val nowMs = System.currentTimeMillis()
                val cooldownMs = computeHttpErrorCooldownMs(error, SYNC_FAILURE_COOLDOWN_MS, nowMs)
                syncBackendFailureUntil[backend.name] = nowMs + cooldownMs
                if (error.code() == 429) {
                    syncBackendRateLimitedUntil[backend.name] = nowMs + cooldownMs
                }
                if (firstError == null) firstError = error
                AppDiagnostics.log("sync", "Sync backend ${backend.name} HTTP ${error.code()} (cooldown ${cooldownMs}ms): ${error.message}")
            } catch (error: Throwable) {
                syncBackendFailureUntil[backend.name] =
                    System.currentTimeMillis() + SYNC_FAILURE_COOLDOWN_MS
                if (firstError == null) firstError = error
                AppDiagnostics.log("sync", "Sync backend ${backend.name} fallito: ${error.message}")
            }
        }
        throw firstError ?: IllegalStateException("Nessun endpoint backend raggiungibile per la sincronizzazione")
    }

    /**
     * Selects a working endpoint without delaying app startup or requiring a catalogue request.
     * Lightweight probes use a small stagger (similar to Happy Eyeballs), so an unreachable LAN
     * address cannot add seconds before the reachable remote endpoint is selected.
     */
    suspend fun warmUpBackend(): Boolean = false

    /** Forces endpoint discovery again after Android changes its default network. */
    internal fun invalidateBackendSelection() {
        preferredBackend = null
        backendFailureUntil.clear()
        backendRateLimitedUntil.clear()
        syncBackendFailureUntil.clear()
        syncBackendRateLimitedUntil.clear()
        lastLoggedBackend = null
    }

    /**
     * Keeps endpoint discovery aligned with Android's active route. A LAN address is fastest on
     * Wi-Fi, but trying it first on cellular adds a timeout and can return an audio-proxy URL that
     * the phone cannot reach after leaving the local network.
     */
    internal fun updateNetworkRoute(isOnWifi: Boolean) {
        val shouldPreferRemote = !isOnWifi
        if (preferRemoteBackend == shouldPreferRemote) return
        preferRemoteBackend = shouldPreferRemote
        invalidateBackendSelection()
    }

    /** True when a URL is reachable only from the local route that created it. */
    internal fun isRouteBoundLocalStreamUrl(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false

        val host = uri.host
            ?.removePrefix("[")
            ?.removeSuffix("]")
            ?.lowercase()
            ?: return false
        if (host == "localhost" || host == "::1" || (LAN_BACKEND_IP.isNotBlank() && host == LAN_BACKEND_IP.lowercase())) {
            return true
        }
        if (host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80:")) {
            return true
        }

        val octets = host.split('.').map { it.toIntOrNull() }
        if (octets.size != 4 || octets.any { it == null || it !in 0..255 }) return false
        val first = octets[0]!!
        val second = octets[1]!!
        return when {
            first == 10 -> true
            first == 127 -> true
            first == 169 && second == 254 -> true
            first == 172 && second in 16..31 -> true
            first == 192 && second == 168 -> true
            else -> false
        }
    }

    /** Returns false for route-bound local URLs when Android is using mobile data. */
    internal fun isStreamUrlCompatibleWithNetwork(url: String, isOnWifi: Boolean): Boolean =
        !isRouteBoundLocalStreamUrl(url) || isOnWifi

    /**
     * Resolves a complete audio source using a true Hedged Race pattern.
     * 1. Primary configured backend starts immediately with a 350ms head-start.
     * 2. If the primary backend is slow or failing, fallback resolvers (Audius, Piped)
     *    are spawned concurrently in a race.
     * 3. The first valid audio stream wins, cancels all pending network calls, and returns immediately.
     */
    suspend fun resolveAudioSource(
        track: Track,
        quality: String? = null,
        forceBackendProxy: Boolean = false,
        excludeClients: Set<String> = emptySet(),
    ): ResolvedAudioSource? {
        // Standalone 100% locale: ClientStreamResolver (YouTube InnerTube on-device) è sempre il motore primario.
        val effectiveExcluded = if (forceBackendProxy && excludeClients.isEmpty()) {
            val lastClient = com.stavemusic.player.playback.ClientStreamResolver.lastResolvedClientForTrack(track.id)
            if (!lastClient.isNullOrBlank()) setOf(lastClient) else emptySet()
        } else {
            excludeClients
        }
        val clientResult = withTimeoutOrNull(15_000L) {
            com.stavemusic.player.playback.ClientStreamResolver.resolveStream(
                track = track,
                excludeClients = effectiveExcluded,
            )
        }
        if (clientResult != null && clientResult.url.isNotBlank()) {
            val loudnessLufs = clientResult.loudnessDb
                ?.takeIf { it.isFinite() }
                ?.let { -14.0f + it }
            return ResolvedAudioSource(
                primaryUrl = clientResult.url,
                fallbackUrl = null,
                loudnessLufs = loudnessLufs,
            )
        }

        val query = "${track.title} ${track.artist}".trim()
        if (query.isNotBlank()) {
            // Fallback immediato su istanze pubbliche Piped (zero attesa backend)
            val piped = runCatching {
                withTimeoutOrNull(4_000L) { fetchPipedAudioStream(query) }
            }.getOrNull()
            if (!piped.isNullOrBlank()) {
                return ResolvedAudioSource(piped)
            }

            // Ultima risorsa pubblica: Audius (solo se artista combacia e non remix indesiderato)
            val audius = runCatching {
                withTimeoutOrNull(3_000L) { fetchAudiusAudioStream(track.artist, track.title) }
            }.getOrNull()
            if (!audius.isNullOrBlank()) {
                return ResolvedAudioSource(audius)
            }
        }

        return track.streamUrl
            ?.takeIf { it.isNotBlank() && !isPreviewUrl(it) }
            ?.let(::ResolvedAudioSource)
    }

    /**
     * Standalone mode: nessun invio crash report a server proprietari.
     */
    suspend fun sendCrashReport(request: CrashReportRequest): Boolean = false

    /**
     * Standalone mode: aggiornamenti gestiti staticamente da UpdateManager via STAVE_UPDATE_MANIFEST_URL.
     */
    suspend fun checkAppUpdate(): AppVersionResponse? = null

    /**
     * Standalone mode: nessun prefetch remoto verso server backend.
     */
    fun prefetchUpcomingTracks(tracks: List<Track>, count: Int = 3) = Unit

    /**
     * Standalone mode: nessuna telemetria inviata al backend.
     */
    suspend fun sendBatchPlayerEvents(
        events: List<PlayerEventItem>,
        bearerToken: String? = null,
        deviceId: String? = null
    ): Boolean = false

    /**
     * Recupera brani musicalmente affini on-device tramite API pubbliche Deezer.
     */
    suspend fun fetchTrackRadio(track: Track, limit: Int = 25): List<Track> =
        com.stavemusic.player.recommendation.ClientRadioResolver.fetchTrackRadio(track, limit)

    suspend fun importPlaylistFromUrl(url: String): PlaylistImportUrlResponse =
        com.stavemusic.player.importer.ClientPlaylistUrlImporter.importFromUrl(url)

    private fun orderedBackendCandidates(requireSecure: Boolean = false): List<BackendCandidate> =
        emptyList()

    private fun orderedSyncBackendCandidates(requireSecure: Boolean = true): List<BackendCandidate> =
        emptyList()

    private fun isProbablyEmulator(): Boolean {
        val fingerprint = Build.FINGERPRINT.lowercase()
        val model = Build.MODEL.lowercase()
        return fingerprint.startsWith("generic") ||
            "emulator" in fingerprint ||
            "sdk_gphone" in fingerprint ||
            "emulator" in model ||
            "android sdk built for" in model
    }

    private fun isPreviewUrl(url: String): Boolean {
        val normalized = url.lowercase()
        return "preview" in normalized ||
            "itunes.apple.com" in normalized ||
            "api.deezer.com" in normalized
    }

    val deezerApi: DeezerApi by lazy {
        Retrofit.Builder()
            .baseUrl(DEEZER_BASE_URL)
            .client(publicOkHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(DeezerApi::class.java)
    }

    val iTunesApi: ITunesApi by lazy {
        Retrofit.Builder()
            .baseUrl(ITUNES_BASE_URL)
            .client(publicOkHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ITunesApi::class.java)
    }

    val invidiousApi: InvidiousApi by lazy {
        Retrofit.Builder()
            .baseUrl(INVIDIOUS_BASE_URL)
            .client(publicOkHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(InvidiousApi::class.java)
    }

    private val pipedInstances = listOf(
        "https://api.piped.video/",
        "https://pipedapi.kavin.rocks/",
        "https://pipedapi.tokhmi.xyz/",
        "https://pipedapi.moomoo.me/"
    )

    private val pipedApis: List<PipedApi> by lazy {
        pipedInstances.map { url ->
            Retrofit.Builder()
                .baseUrl(url)
                .client(publicOkHttpClient)
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(PipedApi::class.java)
        }
    }

    private var cachedAudiusHost: String? = null

    suspend fun fetchAudiusAudioStream(artist: String, title: String): String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val cleanQuery = "${artist.trim()} ${title.trim()}".replace(Regex("""\(.*?\)"""), "").trim()
        val encodedQuery = runCatching { java.net.URLEncoder.encode(cleanQuery, "UTF-8") }.getOrDefault(cleanQuery)
        try {
            val host = getAudiusHost() ?: return@withContext null
            val url = "$host/v1/tracks/search?query=$encodedQuery&app_name=sonora_android&limit=10"
            val req = okhttp3.Request.Builder().url(url).build()
            val body = publicOkHttpClient.newCall(req).execute().use { it.body?.string() }
            if (!body.isNullOrBlank()) {
                val json = org.json.JSONObject(body)
                val data = json.optJSONArray("data")
                if (data != null && data.length() > 0) {
                    val titleLower = title.trim().lowercase()
                    val artistLower = artist.trim().lowercase()
                    for (i in 0 until data.length()) {
                        val trackObj = data.optJSONObject(i) ?: continue
                        val trackTitle = trackObj.optString("title", "").lowercase()
                        val userObj = trackObj.optJSONObject("user")
                        val userName = userObj?.optString("name", "")?.lowercase() ?: ""
                        val trackId = trackObj.optString("id", "")

                        val isUnwantedRemix = (trackTitle.contains("remix") || trackTitle.contains("cover") || trackTitle.contains("mashup") || trackTitle.contains("bootleg") || trackTitle.contains("flip")) &&
                                !(titleLower.contains("remix") || titleLower.contains("cover") || titleLower.contains("mashup"))

                        // Strictly enforce that artist name matches and it is not an unwanted remix/cover
                        if (trackId.isNotBlank() && !isUnwantedRemix && userName.isNotBlank() && (userName.contains(artistLower) || artistLower.contains(userName))) {
                            return@withContext "$host/v1/tracks/$trackId/stream?app_name=sonora_android"
                        }
                    }
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("YTMusicApiService", "Audius stream fetch error: ${e.message}")
        }
        null
    }

    private fun sanitizeAndValidatePublicHost(rawUrl: String?): String? {
        if (rawUrl.isNullOrBlank()) return null
        val httpUrl = rawUrl.toHttpUrlOrNull() ?: return null

        // Require HTTPS scheme and block internal loopback / RFC 1918 private ranges
        if (httpUrl.scheme != "https") return null
        val host = httpUrl.host.lowercase()
        if (host == "localhost" || host.startsWith("127.") || host.startsWith("10.") ||
            host.startsWith("192.168.") || host.startsWith("172.") || host.endsWith(".internal") || host.endsWith(".local")
        ) {
            return null
        }
        val portSuffix = if (httpUrl.port != 443 && httpUrl.port > 0) ":${httpUrl.port}" else ""
        return "https://${httpUrl.host}$portSuffix"
    }

    private fun getAudiusHost(): String? {
        if (cachedAudiusHost != null) return cachedAudiusHost
        return try {
            val req = okhttp3.Request.Builder().url("https://api.audius.co").build()
            val body = publicOkHttpClient.newCall(req).execute().use { it.body?.string() }
            if (body != null) {
                val json = org.json.JSONObject(body)
                val data = json.optJSONArray("data")
                if (data != null && data.length() > 0) {
                    val candidate = data.optString(0, null)
                    val validated = sanitizeAndValidatePublicHost(candidate)
                    cachedAudiusHost = validated ?: "https://discoveryprovider.audius.co"
                    cachedAudiusHost
                } else null
            } else null
        } catch (e: Exception) {
            "https://discoveryprovider.audius.co"
        }
    }

    suspend fun fetchPipedAudioStream(query: String): String? {
        for (api in pipedApis) {
            try {
                val searchRes = api.search(query)
                val firstItem = searchRes.items?.firstOrNull() ?: continue

                val videoId = firstItem.url?.removePrefix("/watch?v=") ?: continue
                if (videoId.isNotBlank()) {
                    val streamRes = api.getStreams(videoId)
                    val audioStream = streamRes.audioStreams?.maxByOrNull { it.bitrate ?: 0 }
                    val streamUrl = audioStream?.url
                    if (!streamUrl.isNullOrBlank()) {
                        return streamUrl
                    }
                }
            } catch (e: Exception) {
                // Try next Piped instance
            }
        }
        return null
    }
}

data class InvidiousSearchResult(
    val videoId: String?,
    val title: String?,
    val author: String?
)

interface InvidiousApi {
    @GET("api/v1/search")
    suspend fun search(
        @Query("q") query: String,
        @Query("type") type: String = "video"
    ): List<InvidiousSearchResult>
}

data class PipedSearchItem(
    val url: String?,
    val title: String?,
    val uploaderName: String?
)
data class PipedSearchResponse(
    val items: List<PipedSearchItem>?
)

data class PipedAudioStream(
    val url: String?,
    val bitrate: Long?,
    val mimeType: String?,
    val quality: String?
)
data class PipedStreamsResponse(
    val audioStreams: List<PipedAudioStream>?
)

interface PipedApi {
    @GET("search")
    suspend fun search(
        @Query("q") query: String,
        @Query("filter") filter: String = "music_songs"
    ): PipedSearchResponse

    @GET("streams/{videoId}")
    suspend fun getStreams(
        @retrofit2.http.Path("videoId") videoId: String
    ): PipedStreamsResponse
}
