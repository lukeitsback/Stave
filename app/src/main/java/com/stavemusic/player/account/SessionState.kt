package com.stavemusic.player.account

import com.stavemusic.player.network.AuthUser

/**
 * Singola sorgente di verità (SSOT) immutabile per lo stato di autenticazione e sessione
 * dell'app Sonora. Elimina combinazioni fragili di flag booleani asincroni.
 */
sealed interface SessionState {
    /** Stato iniziale durante il caricamento del Keystore e la verifica della sessione. */
    data object Loading : SessionState

    /** Nessuna sessione attiva: l'utente deve autenticarsi (Login o Registrazione). */
    data object Unauthenticated : SessionState

    /**
     * Sessione valida e attiva.
     * @property user Informazioni dell'utente autenticato.
     * @property onboardingCompleted True se l'onboarding musicale iniziale è stato completato.
     * @property isOffline True se il dispositivo opera al momento in modalità offline (senza connettività).
     */
    data class Authenticated(
        val user: AuthUser,
        val onboardingCompleted: Boolean,
        val isOffline: Boolean = false,
    ) : SessionState

    /**
     * Sessione scaduta (es. refresh token revocato o 401 permanente dal server).
     * I dati locali vengono preservati e l'utente viene invitato a reinserire la password.
     * @property lastUsername Ultimo username utilizzato, per precompilare il form.
     * @property message Messaggio esplicativo per l'utente.
     */
    data class SessionExpired(
        val lastUsername: String?,
        val message: String = "La tua sessione è scaduta. Accedi nuovamente per continuare.",
    ) : SessionState
}
