package com.stavemusic.player.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SecureStringStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val preferences by lazy {
        context.getSharedPreferences("secure-string-store-test", Context.MODE_PRIVATE)
    }
    private val store by lazy { SecureStringStore(preferences, "instrumentation-test") }

    @Before
    fun prepare() {
        preferences.edit().clear().commit()
    }

    @After
    fun cleanUp() {
        preferences.edit().clear().commit()
    }

    @Test
    fun valuesAreEncryptedAndLegacyPlaintextIsMigrated() {
        store.put("token", "secret-token")

        assertEquals("secret-token", store.get("token"))
        val encrypted = preferences.getString("token", null).orEmpty()
        assertNotEquals("secret-token", encrypted)
        assertTrue(encrypted.startsWith("enc:v1:"))

        preferences.edit().putString("legacy", "old-token").commit()
        assertEquals("old-token", store.get("legacy"))
        assertTrue(preferences.getString("legacy", "").orEmpty().startsWith("enc:v1:"))
    }
}
