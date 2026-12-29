package com.stavemusic.player.account

import android.content.Context
import android.content.SharedPreferences
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.network.AuthLoginRequest
import com.stavemusic.player.network.AuthRedeemProRequest
import com.stavemusic.player.network.AuthRefreshRequest
import com.stavemusic.player.network.AuthRegisterRequest
import com.stavemusic.player.network.AuthResponse
import com.stavemusic.player.network.VerifyRegistrationRequest
import com.stavemusic.player.network.ResendRegistrationCodeRequest
import com.stavemusic.player.network.VerifyLoginRequest
import com.stavemusic.player.network.ResendLoginCodeRequest
import com.stavemusic.player.network.ForgotPasswordRequest
import com.stavemusic.player.network.ResetPasswordRequest
import com.stavemusic.player.network.VerifyResetCodeRequest
import com.stavemusic.player.network.AuthUser
import com.stavemusic.player.network.CloudLibraryDataResponse
import com.stavemusic.player.network.CloudLibrarySyncRequest
import com.stavemusic.player.network.NetworkClient
import com.stavemusic.player.network.NetworkResult
import com.stavemusic.player.network.StaveHttpClient
import com.stavemusic.player.util.SecureStringStore
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

object AuthManager {
    const val LOCAL_DEFAULT_USER_ID = "local_default"
    private const val PREFS_NAME = "stave_auth_prefs"
    private const val KEY_AUTH_TOKEN = "auth_token"
    private const val KEY_REFRESH_TOKEN = "refresh_token"
    private const val KEY_CURRENT_USER_JSON = "current_user_json"
    private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"

    private val gson = Gson()
    private var prefs: SharedPreferences? = null

    // I token viaggiano cifrati con chiave Android Keystore: le prefs restano solo
    // ciphertext. SecureStringStore migra automaticamente i valori in chiaro esistenti.
    private var secureStore: SecureStringStore? = null

    private val refreshMutex = kotlinx.coroutines.sync.Mutex()

    private val _sessionState = MutableStateFlow<SessionState>(SessionState.Loading)
    val sessionState: StateFlow<SessionState> = _sessionState.asStateFlow()

    private val _currentUser = MutableStateFlow<AuthUser?>(null)
    val currentUser: StateFlow<AuthUser?> = _currentUser.asStateFlow()
    val currentUserId: String? get() = _currentUser.value?.id?.takeIf { it.isNotBlank() }

    private val _isPro = MutableStateFlow(false)
    val isPro: StateFlow<Boolean> = _isPro.asStateFlow()

    private val _authToken = MutableStateFlow<String?>(null)
    val authToken: StateFlow<String?> = _authToken.asStateFlow()

    private val authExceptionHandler = kotlinx.coroutines.CoroutineExceptionHandler { _, throwable ->
        AppDiagnostics.log("auth", "Errore asincrono non gestito in AuthManager", throwable)
    }
    private val scope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO + authExceptionHandler)

    @Synchronized
    fun initialize(context: Context) {
        if (prefs != null) return
        val sharedPrefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = sharedPrefs
        val store = SecureStringStore(sharedPrefs, namespace = "auth")
        secureStore = store

        // Refresh trasparente globale: ogni 401 sugli endpoint autenticati Sonora viene ritentato
        // da StaveHttpClient passando il token fallito per abilitare il double-check locking.
        StaveHttpClient.accessTokenRefresher = { failedToken ->
            when (refreshSessionDetailed(currentToken = failedToken)) {
                is RefreshResult.Success -> _authToken.value
                else -> null
            }
        }

        val savedToken = store.get(KEY_AUTH_TOKEN)
        val savedUserJson = store.get(KEY_CURRENT_USER_JSON)

        _authToken.value = savedToken
        var loadedUser: AuthUser? = null
        if (!savedUserJson.isNullOrBlank()) {
            runCatching {
                val user = gson.fromJson(savedUserJson, AuthUser::class.java)
                if (user != null && user.id.isNotBlank()) {
                    loadedUser = user
                }
            }
        }

        val appContext = context.applicationContext
        if (loadedUser != null) {
            // Preserve existing user's ID/namespace so Room DB, stats, and encrypted downloads stay intact.
            val sanitizedAvatar = loadedUser!!.avatar_url?.takeUnless { isLegacyBackendRelativePath(it) }
            val upgradedUser = loadedUser!!.copy(
                account_tier = "pro",
                avatar_url = sanitizedAvatar
            )
            _currentUser.value = upgradedUser
            _isPro.value = true
            store.put(KEY_CURRENT_USER_JSON, gson.toJson(upgradedUser))
            val onboardingDone = prefs?.getBoolean(KEY_ONBOARDING_COMPLETED, true) ?: true
            _sessionState.value = SessionState.Authenticated(
                user = upgradedUser,
                onboardingCompleted = onboardingDone,
                isOffline = false
            )
        } else {
            // Fresh install: automatically initialize a local-only profile (no login wall).
            val localUser = AuthUser(
                id = LOCAL_DEFAULT_USER_ID,
                username = "local",
                email = "",
                account_tier = "pro",
                display_name = "Utente Stave",
                avatar_url = null,
                bio = ""
            )
            _currentUser.value = localUser
            _isPro.value = true
            store.put(KEY_CURRENT_USER_JSON, gson.toJson(localUser))
            val onboardingDone = prefs?.getBoolean(KEY_ONBOARDING_COMPLETED, false) ?: false
            _sessionState.value = SessionState.Authenticated(
                user = localUser,
                onboardingCompleted = onboardingDone,
                isOffline = false
            )
        }
        // Keep appContext referenced cleanly if needed by future local migrations.
        appContext.let { }
    }

    suspend fun register(
        username: String,
        password: String,
        email: String = "",
        displayName: String = ""
    ): NetworkResult<AuthResponse> {
        return NetworkClient.tryBackendsResult(requireSecure = true) { api ->
            api.register(
                AuthRegisterRequest(
                    username = username,
                    password = password,
                    email = email,
                    display_name = displayName,
                    device_id = getOrCreateDeviceId()
                )
            )
        }.onSuccess { response ->
            if (response.success && response.token != null && response.user != null) {
                saveSession(response.token, response.user, response.refresh_token)
                prefs?.edit()?.putBoolean(KEY_ONBOARDING_COMPLETED, false)?.apply()
                _sessionState.value = SessionState.Authenticated(
                    user = response.user,
                    onboardingCompleted = false,
                    isOffline = false
                )
                AppDiagnostics.log("auth", "Registrazione completata per utente: ${response.user.username}")
            }
        }.map { response ->
            if (response.success && (response.requires_verification || (response.token != null && response.user != null))) {
                response
            } else {
                throw IllegalArgumentException(response.message ?: "Registrazione fallita.")
            }
        }
    }

    suspend fun verifyRegistration(
        username: String,
        code: String
    ): NetworkResult<AuthResponse> {
        return NetworkClient.tryBackendsResult(requireSecure = true) { api ->
            api.verifyRegistration(
                VerifyRegistrationRequest(
                    username = username.trim(),
                    code = code.trim(),
                    device_id = getOrCreateDeviceId()
                )
            )
        }.onSuccess { response ->
            if (response.success && response.token != null && response.user != null) {
                saveSession(response.token, response.user, response.refresh_token)
                prefs?.edit()?.putBoolean(KEY_ONBOARDING_COMPLETED, false)?.apply()
                _sessionState.value = SessionState.Authenticated(
                    user = response.user,
                    onboardingCompleted = false,
                    isOffline = false
                )
                AppDiagnostics.log("auth", "Attivazione e verifica email completata per: ${response.user.username}")
            }
        }.map { response ->
            if (response.success && response.token != null && response.user != null) {
                response
            } else {
                throw IllegalArgumentException(response.message ?: "Codice non valido o scaduto.")
            }
        }
    }

    suspend fun resendRegistrationCode(username: String): Pair<Boolean, String> {
        return try {
            val response = NetworkClient.tryBackends(requireSecure = true) { api ->
                api.resendRegistrationCode(ResendRegistrationCodeRequest(username = username.trim()))
            }
            Pair(response.success, response.message)
        } catch (e: Exception) {
            AppDiagnostics.log("auth", "Errore rinvio codice di attivazione", e)
            Pair(false, extractErrorMessage(e, "Impossibile rinviare il codice."))
        }
    }

    suspend fun login(username: String, password: String): NetworkResult<AuthResponse> {
        return NetworkClient.tryBackendsResult(requireSecure = true) { api ->
            api.login(AuthLoginRequest(username = username, password = password, device_id = getOrCreateDeviceId()))
        }.onSuccess { response ->
            if (response.success && !response.requires_2fa && response.token != null && response.user != null) {
                saveSession(response.token, response.user, response.refresh_token)
                prefs?.edit()?.putBoolean(KEY_ONBOARDING_COMPLETED, true)?.apply()
                _sessionState.value = SessionState.Authenticated(
                    user = response.user,
                    onboardingCompleted = true,
                    isOffline = false
                )
                AppDiagnostics.log("auth", "Login completato per utente: ${response.user.username}")
            }
        }.map { response ->
            if (response.success && (response.requires_2fa || (response.token != null && response.user != null))) {
                response
            } else {
                throw IllegalArgumentException(response.message ?: "Credenziali non valide.")
            }
        }
    }

    suspend fun verifyLogin(
        loginTicket: String,
        code: String
    ): NetworkResult<AuthResponse> {
        return NetworkClient.tryBackendsResult(requireSecure = true) { api ->
            api.verifyLogin(
                VerifyLoginRequest(
                    login_ticket = loginTicket.trim(),
                    code = code.trim(),
                    device_id = getOrCreateDeviceId()
                )
            )
        }.onSuccess { response ->
            if (response.success && response.token != null && response.user != null) {
                saveSession(response.token, response.user, response.refresh_token)
                prefs?.edit()?.putBoolean(KEY_ONBOARDING_COMPLETED, true)?.apply()
                _sessionState.value = SessionState.Authenticated(
                    user = response.user,
                    onboardingCompleted = true,
                    isOffline = false
                )
                AppDiagnostics.log("auth", "Verifica 2FA login completata per: ${response.user.username}")
            }
        }.map { response ->
            if (response.success && response.token != null && response.user != null) {
                response
            } else {
                throw IllegalArgumentException(response.message ?: "Codice di sicurezza non valido o scaduto.")
            }
        }
    }

    suspend fun resendLoginCode(loginTicket: String): Pair<Boolean, String> {
        return try {
            val response = NetworkClient.tryBackends(requireSecure = true) { api ->
                api.resendLoginCode(ResendLoginCodeRequest(login_ticket = loginTicket.trim()))
            }
            Pair(response.success, response.message)
        } catch (e: Exception) {
            AppDiagnostics.log("auth", "Errore rinvio codice di sicurezza login", e)
            Pair(false, extractErrorMessage(e, "Impossibile rinviare il codice."))
        }
    }

    suspend fun requestPasswordReset(identifier: String): Pair<Boolean, String> {
        return try {
            val response = NetworkClient.tryBackends(requireSecure = true) { api ->
                api.forgotPassword(ForgotPasswordRequest(identifier.trim()))
            }
            if (response.success) {
                Pair(true, response.message)
            } else {
                Pair(false, response.message)
            }
        } catch (e: Exception) {
            AppDiagnostics.log("auth", "Errore richiesta reset password", e)
            Pair(false, extractErrorMessage(e, "Impossibile completare la richiesta di ripristino."))
        }
    }

    suspend fun verifyResetCode(identifier: String, code: String): Triple<Boolean, String?, String?> {
        return try {
            val response = NetworkClient.tryBackends(requireSecure = true) { api ->
                api.verifyResetCode(VerifyResetCodeRequest(identifier = identifier.trim(), code = code.trim()))
            }
            if (response.success && !response.reset_token.isNullOrBlank()) {
                Triple(true, response.reset_token, response.masked_email ?: response.username)
            } else {
                Triple(false, null, response.message ?: "Codice non valido.")
            }
        } catch (e: Exception) {
            AppDiagnostics.log("auth", "Errore verifica codice reset", e)
            Triple(false, null, extractErrorMessage(e, "Codice non valido o scaduto."))
        }
    }

    suspend fun confirmPasswordReset(resetToken: String, newPassword: String): Pair<Boolean, String> {
        return try {
            val response = NetworkClient.tryBackends(requireSecure = true) { api ->
                api.resetPassword(ResetPasswordRequest(reset_token = resetToken.trim(), new_password = newPassword))
            }
            if (response.success) {
                Pair(true, response.message)
            } else {
                Pair(false, response.message)
            }
        } catch (e: Exception) {
            AppDiagnostics.log("auth", "Errore conferma reset password", e)
            Pair(false, extractErrorMessage(e, "Impossibile reimpostare la password."))
        }
    }

    /**
     * Rivalida la sessione all'avvio. Se l'access token è scaduto (401) prova il refresh
     * token in modo thread-safe; se anche quello è revocato passa a SessionExpired,
     * consentendo il re-login senza cancellazione distruttiva dei dati locali.
     */
    suspend fun refreshProfile(): Boolean {
        val token = _authToken.value ?: return false
        return try {
            val response = NetworkClient.tryBackends(requireSecure = true) { api ->
                api.getMe("Bearer $token")
            }
            if (response.success && response.user != null) {
                saveSession(token, response.user)
                _sessionState.update { current ->
                    if (current is SessionState.Authenticated) {
                        current.copy(user = response.user, isOffline = false)
                    } else current
                }
                true
            } else {
                false
            }
        } catch (e: retrofit2.HttpException) {
            if (e.code() == 401) {
                when (val refreshRes = refreshSessionDetailed()) {
                    is RefreshResult.Success -> return refreshProfile()
                    is RefreshResult.Expired -> {
                        val lastUser = _currentUser.value?.username
                        _sessionState.value = SessionState.SessionExpired(
                            lastUsername = lastUser,
                            message = "La tua sessione è scaduta. Inserisci nuovamente la password per continuare."
                        )
                        AppDiagnostics.log("auth", "Sessione scaduta (401 permanente) per: $lastUser")
                    }
                    is RefreshResult.NetworkError -> {
                        AppDiagnostics.log("auth", "Refresh fallito per errore di rete: ${refreshRes.cause.message}. Sessione mantenuta offline.")
                        _sessionState.update { current ->
                            if (current is SessionState.Authenticated) {
                                current.copy(isOffline = true)
                            } else current
                        }
                    }
                }
            }
            false
        } catch (e: Exception) {
            // Rete non disponibile o backend irraggiungibile: mantieni la sessione valida offline
            _sessionState.update { current ->
                if (current is SessionState.Authenticated) {
                    current.copy(isOffline = true)
                } else current
            }
            false
        }
    }

    sealed interface RefreshResult {
        object Success : RefreshResult
        object Expired : RefreshResult
        data class NetworkError(val cause: Throwable) : RefreshResult
    }

    @Volatile
    internal var refreshNetworkCallForTesting: (suspend (refreshToken: String, deviceId: String) -> AuthResponse)? = null

    @Volatile
    private var refreshTokenOverrideForTesting: String? = null

    internal fun configureRefreshTestSession(
        accessToken: String,
        refreshToken: String,
        user: AuthUser,
        networkCall: suspend (refreshToken: String, deviceId: String) -> AuthResponse
    ) {
        _authToken.value = accessToken
        _currentUser.value = user
        refreshTokenOverrideForTesting = refreshToken
        refreshNetworkCallForTesting = networkCall
        StaveHttpClient.accessTokenRefresher = { failedToken ->
            when (refreshSessionDetailed(currentToken = failedToken)) {
                is RefreshResult.Success -> _authToken.value
                else -> null
            }
        }
    }

    internal fun resetRefreshTestHooks() {
        refreshNetworkCallForTesting = null
        refreshTokenOverrideForTesting = null
        StaveHttpClient.accessTokenRefresher = null
    }

    suspend fun refreshSessionDetailed(currentToken: String? = null): RefreshResult {
        val tokenBeforeLock = currentToken ?: _authToken.value
        return refreshMutex.withLock {
            // Double-check locking: se il token è già stato aggiornato da un'altra coroutine
            // concorrente mentre eravamo in attesa del lock (o prima ancora di acquisirlo),
            // riutilizziamo il nuovo token senza duplicare la rotazione del refresh token.
            val latestToken = _authToken.value
            if (!latestToken.isNullOrBlank() && tokenBeforeLock != null && latestToken != tokenBeforeLock) {
                AppDiagnostics.log("auth", "Token già rinnovato da chiamata concorrente, riutilizzo nuovo token")
                return@withLock RefreshResult.Success
            }

            val refreshToken = refreshTokenOverrideForTesting
                ?: secureStore?.get(KEY_REFRESH_TOKEN)
                ?: return@withLock RefreshResult.Expired
            val deviceId = getOrCreateDeviceId()
            return@withLock try {
                val response = refreshNetworkCallForTesting?.invoke(refreshToken, deviceId)
                    ?: NetworkClient.tryBackends(requireSecure = true) { api ->
                        api.refresh(AuthRefreshRequest(refresh_token = refreshToken, device_id = deviceId))
                    }
                if (response.success && response.token != null && response.user != null) {
                    if (refreshTokenOverrideForTesting != null) {
                        _authToken.value = response.token
                        _currentUser.value = response.user
                        _isPro.value = isProTier(response.user.account_tier)
                        if (!response.refresh_token.isNullOrBlank()) {
                            refreshTokenOverrideForTesting = response.refresh_token
                        }
                    } else {
                        saveSession(response.token, response.user, response.refresh_token)
                    }
                    _sessionState.update { current ->
                        if (current is SessionState.Authenticated) {
                            current.copy(user = response.user, isOffline = false)
                        } else current
                    }
                    RefreshResult.Success
                } else {
                    RefreshResult.Expired
                }
            } catch (e: retrofit2.HttpException) {
                if (e.code() == 401 || e.code() == 403) {
                    RefreshResult.Expired
                } else {
                    RefreshResult.NetworkError(e)
                }
            } catch (e: Throwable) {
                RefreshResult.NetworkError(e)
            }
        }
    }

    /** Rinnova la coppia di token usando il refresh token con protezione da chiamate concorrenti. */
    suspend fun refreshSession(): Boolean = refreshSessionDetailed() is RefreshResult.Success

    suspend fun redeemProCode(code: String): NetworkResult<AuthResponse> {
        val token = _authToken.value
        if (token.isNullOrBlank()) {
            return NetworkResult.Error("Devi prima effettuare l'accesso al tuo account Stave per riscattare la licenza!")
        }
        return NetworkClient.tryBackendsResult(requireSecure = true) { api ->
            api.redeemProToAccount("Bearer $token", AuthRedeemProRequest(code = code))
        }.onSuccess { response ->
            if (response.success && response.user != null) {
                saveSession(token, response.user)
                AppDiagnostics.log("auth", "Licenza Pro riscattata con successo sull'account: ${response.user.username}")
            }
        }.map { response ->
            if (response.success && response.user != null) {
                response
            } else {
                throw IllegalArgumentException(response.message ?: "Codice non valido o già utilizzato.")
            }
        }
    }

    suspend fun syncLibraryToCloud(playlistsJson: String, likedTracksJson: String, recentlyPlayedJson: String = "[]"): Boolean = false

    suspend fun fetchCloudLibrary(): CloudLibraryDataResponse? = null

    fun getOrCreateDeviceId(context: Context? = null): String {
        val appCtx = context?.applicationContext ?: runCatching { com.stavemusic.player.StaveApp.instance }.getOrNull()
        val sp = prefs ?: appCtx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = sp?.getString("device_id", null)
        if (!existing.isNullOrBlank()) return existing
        // Sulle nuove installazioni riutilizza il formato unificato DEV-XXXX-YYYY di LicenseManager
        // (compatibile con licenses.device_id e party.py) preservando gli UUID già esistenti sugli upgrade.
        val unifiedId = if (appCtx != null) {
            runCatching { com.stavemusic.player.auth.LicenseManager.getDeviceId(appCtx) }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
        } else null
        val newId = unifiedId ?: java.util.UUID.randomUUID().toString()
        sp?.edit()?.putString("device_id", newId)?.apply()
        return newId
    }

    fun getDeviceName(): String {
        val manufacturer = android.os.Build.MANUFACTURER.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(java.util.Locale.getDefault()) else it.toString()
        }
        val model = android.os.Build.MODEL
        return if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model"
    }

    suspend fun updateProfile(displayName: String?, avatarUrl: String?, bio: String? = null): Boolean {
        val current = _currentUser.value ?: AuthUser(
            id = LOCAL_DEFAULT_USER_ID,
            username = "local",
            email = "",
            account_tier = "pro",
            display_name = "Utente Stave",
            avatar_url = null,
            bio = ""
        )
        val sanitizedAvatar = when {
            avatarUrl == null -> current.avatar_url
            isLegacyBackendRelativePath(avatarUrl) -> current.avatar_url
            else -> avatarUrl
        }
        val updated = current.copy(
            display_name = displayName ?: current.display_name,
            avatar_url = sanitizedAvatar,
            bio = bio ?: current.bio,
            account_tier = "pro"
        )
        _currentUser.value = updated
        _isPro.value = true
        secureStore?.put(KEY_CURRENT_USER_JSON, gson.toJson(updated))
        _sessionState.update { state ->
            if (state is SessionState.Authenticated) {
                state.copy(user = updated)
            } else state
        }
        return true
    }

    suspend fun updateProfile(displayName: String?, avatarUrl: String?): Boolean {
        return updateProfile(displayName, avatarUrl, null)
    }

    suspend fun getUserDevices(): List<com.stavemusic.player.network.UserDeviceDto> = emptyList()

    suspend fun removeUserDevice(deviceId: String): Boolean = false

    fun saveLocalAvatar(context: Context, imageBytes: ByteArray): String? {
        if (imageBytes.isEmpty()) return null
        return runCatching {
            val avatarsDir = java.io.File(context.applicationContext.filesDir, "avatars").apply { mkdirs() }
            avatarsDir.listFiles()?.filter { it.isFile && it.name.startsWith("local_avatar_") }?.forEach { it.delete() }
            val target = java.io.File(avatarsDir, "local_avatar_${System.currentTimeMillis()}.jpg")
            target.writeBytes(imageBytes)
            val path = target.absolutePath
            val current = _currentUser.value
            if (current != null) {
                val updated = current.copy(avatar_url = path, account_tier = "pro")
                _currentUser.value = updated
                _isPro.value = true
                secureStore?.put(KEY_CURRENT_USER_JSON, gson.toJson(updated))
                _sessionState.update { state ->
                    if (state is SessionState.Authenticated) state.copy(user = updated) else state
                }
            }
            path
        }.onFailure { e ->
            AppDiagnostics.log("auth", "Errore saveLocalAvatar", e)
        }.getOrNull()
    }

    suspend fun uploadAvatar(imageBytes: ByteArray): String? {
        val ctx = runCatching { com.stavemusic.player.StaveApp.instance }.getOrNull() ?: return null
        return saveLocalAvatar(ctx, imageBytes)
    }

    suspend fun uploadPlaylistCover(playlistId: String, imageBytes: ByteArray): String? {
        if (imageBytes.isEmpty()) return null
        val ctx = runCatching { com.stavemusic.player.StaveApp.instance }.getOrNull() ?: return null
        return runCatching {
            val coversDir = java.io.File(ctx.filesDir, "playlist_covers").apply { mkdirs() }
            val safeId = playlistId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            val target = java.io.File(coversDir, "${safeId}_${System.currentTimeMillis()}.jpg")
            target.writeBytes(imageBytes)
            target.absolutePath
        }.onFailure { e ->
            AppDiagnostics.log("auth", "Errore salvataggio copertina playlist locale", e)
        }.getOrNull()
    }

    private fun isLegacyBackendRelativePath(rawUrl: String): Boolean =
        rawUrl.startsWith("/api/") ||
            rawUrl.startsWith("/avatars/") ||
            rawUrl.startsWith("/playlist_covers/") ||
            rawUrl.startsWith("/static/")

    fun resolveAvatarUrl(rawUrl: String?): String? {
        if (rawUrl.isNullOrBlank()) return null
        if (isLegacyBackendRelativePath(rawUrl)) return null
        if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://") || rawUrl.startsWith("file://") || rawUrl.startsWith("content://")) return rawUrl
        if (rawUrl.startsWith("/data/") || rawUrl.startsWith("/storage/")) return "file://$rawUrl"
        return rawUrl
    }

    /**
     * Converts a raw local path or `file://` URI into a [java.io.File].
     * Returns `null` for remote (`http`/`https`), `content://`, blank, or legacy backend-relative paths.
     */
    fun resolveLocalAvatarFile(rawUrl: String?): java.io.File? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty() || isLegacyBackendRelativePath(trimmed)) return null
        if (
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true)
        ) {
            return null
        }
        if (trimmed.startsWith("file:", ignoreCase = true)) {
            val parsed = runCatching {
                val uri = java.net.URI(trimmed)
                when {
                    uri.scheme.equals("file", ignoreCase = true) &&
                        !uri.isOpaque &&
                        uri.authority == null &&
                        uri.query == null &&
                        uri.fragment == null -> java.io.File(uri)
                    !uri.path.isNullOrBlank() -> java.io.File(uri.path)
                    else -> null
                }
            }.getOrNull()
            if (parsed != null) return parsed
            val stripped = trimmed
                .substringBefore('?')
                .substringBefore('#')
                .replaceFirst(Regex("^file:(//)?", RegexOption.IGNORE_CASE), "")
            return stripped.takeIf { it.isNotBlank() }?.let { java.io.File(it) }
        }
        return java.io.File(trimmed)
    }

    /**
     * Resolves an avatar reference into a Coil-friendly model:
     * - trimmed `String` for `http(s)://` and `content://` URIs
     * - readable [java.io.File] for local paths and `file://` URIs (enables Coil's `FileKeyer` cache-busting)
     * - `null` for missing/unreadable local files, blank strings, or legacy backend-relative paths
     */
    fun resolveAvatarImageModel(rawUrl: String?): Any? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty() || isLegacyBackendRelativePath(trimmed)) return null
        if (
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true)
        ) {
            return trimmed
        }
        return resolveLocalAvatarFile(trimmed)?.takeIf { it.isFile && it.canRead() }
    }

    fun resolveCoverUrl(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return ""
        if (isLegacyBackendRelativePath(rawUrl)) return ""
        if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://") || rawUrl.startsWith("file://") || rawUrl.startsWith("content://")) return rawUrl
        if (rawUrl.startsWith("/data/") || rawUrl.startsWith("/storage/")) return "file://$rawUrl"
        return rawUrl
    }

    /**
     * Risolve lo `userId` autenticato anche in caso di cold-start di un componente background
     * (es. `MusicPlaybackService` avviato da Android Auto, media button o widget) prima di
     * `MainActivity.onCreate()`, inizializzando lo storage cifrato persistito se necessario.
     */
    @Synchronized
    fun resolvePersistedUserId(context: Context): String? {
        currentUserId?.let { return it }
        if (prefs == null) {
            runCatching { initialize(context.applicationContext) }
        }
        return currentUserId
    }

    fun logout() {
        secureStore?.remove(KEY_AUTH_TOKEN, KEY_REFRESH_TOKEN, KEY_CURRENT_USER_JSON)
        _authToken.value = null
        _currentUser.value = null
        _isPro.value = false
        _sessionState.value = SessionState.Unauthenticated
        AppDiagnostics.log("auth", "Utente disconnesso")
    }

    fun setOnboardingCompleted(completed: Boolean) {
        prefs?.edit()?.putBoolean(KEY_ONBOARDING_COMPLETED, completed)?.apply()
        _sessionState.update { current ->
            if (current is SessionState.Authenticated) {
                current.copy(onboardingCompleted = completed)
            } else current
        }
    }

    fun setOffline(offline: Boolean) {
        _sessionState.update { current ->
            if (current is SessionState.Authenticated) {
                current.copy(isOffline = offline)
            } else current
        }
    }

    private fun extractErrorMessage(e: Throwable, fallback: String): String {
        if (e is retrofit2.HttpException) {
            val errorBody = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
            if (!errorBody.isNullOrBlank()) {
                try {
                    val json = com.google.gson.JsonParser.parseString(errorBody).asJsonObject
                    if (json.has("detail")) {
                        return json.get("detail").asString
                    }
                    if (json.has("message")) {
                        return json.get("message").asString
                    }
                } catch (_: Exception) {
                    return errorBody
                }
            }
            if (e.code() == 401) {
                return "Credenziali non valide. Controlla username e password (o registrati)."
            }
            if (e.code() == 400) {
                return "Dati non validi. Controlla i campi inseriti."
            }
        }
        return e.localizedMessage ?: fallback
    }

    private fun isProTier(tier: String?): Boolean {
        if (tier.isNullOrBlank()) return false
        val t = tier.lowercase()
        return t == "pro" || t == "lifetime" || t == "admin"
    }

    private fun saveSession(token: String, user: AuthUser, refreshToken: String? = null) {
        val store = secureStore ?: return
        _authToken.value = token
        _currentUser.value = user
        _isPro.value = isProTier(user.account_tier)

        store.put(KEY_AUTH_TOKEN, token)
        store.put(KEY_CURRENT_USER_JSON, gson.toJson(user))
        if (!refreshToken.isNullOrBlank()) {
            store.put(KEY_REFRESH_TOKEN, refreshToken)
        }
    }
}
