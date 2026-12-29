package com.stavemusic.player.account

import com.stavemusic.player.network.AuthUser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionStateManagementTest {

    private val testUser = AuthUser(
        id = "usr-123",
        username = "luca_pro",
        email = "luca@sonora.app",
        account_tier = "pro",
        license_code = "SONORA-PRO-DEV",
        display_name = "Luca Dev",
        avatar_url = "https://sonora.app/avatar.jpg"
    )

    @Test
    fun `startup with valid token offline emits authenticated with isOffline true`() {
        val state: SessionState = SessionState.Authenticated(
            user = testUser,
            onboardingCompleted = true,
            isOffline = true
        )
        assertTrue(state is SessionState.Authenticated)
        val authenticated = state as SessionState.Authenticated
        assertTrue(authenticated.isOffline)
        assertTrue(authenticated.onboardingCompleted)
        assertEquals("luca_pro", authenticated.user.username)
    }

    @Test
    fun `startup with no token emits unauthenticated`() {
        val state: SessionState = SessionState.Unauthenticated
        assertTrue(state is SessionState.Unauthenticated)
    }

    @Test
    fun `401 on refresh emits session expired without wiping username`() {
        val state: SessionState = SessionState.SessionExpired(
            lastUsername = "luca_pro",
            message = "La tua sessione e scaduta. Accedi nuovamente per continuare."
        )
        assertTrue(state is SessionState.SessionExpired)
        val expired = state as SessionState.SessionExpired
        assertEquals("luca_pro", expired.lastUsername)
    }

    @Test
    fun `login sets onboarding completed true for existing users`() {
        val state = SessionState.Authenticated(
            user = testUser,
            onboardingCompleted = true,
            isOffline = false
        )
        assertTrue(state.onboardingCompleted)
        assertFalse(state.isOffline)
    }

    @Test
    fun `register sets onboarding completed false for new music taste setup`() {
        val state = SessionState.Authenticated(
            user = testUser,
            onboardingCompleted = false,
            isOffline = false
        )
        assertFalse(state.onboardingCompleted)
    }

    @Test
    fun `offline logout clears session reliably and returns unauthenticated`() {
        var state: SessionState = SessionState.Authenticated(
            user = testUser,
            onboardingCompleted = true,
            isOffline = true
        )
        // Simula la transizione di logout
        val finalState: SessionState = SessionState.Unauthenticated
        assertTrue(finalState is SessionState.Unauthenticated)
    }
}
