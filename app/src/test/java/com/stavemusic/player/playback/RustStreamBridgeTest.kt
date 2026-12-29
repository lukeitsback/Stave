package com.stavemusic.player.playback

import com.stavemusic.player.model.Track
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import uniffi.stave_ffi.StaveCoreBridge
import java.io.File

class RustStreamBridgeTest {

    private val originalClient = ClientStreamResolver.client

    @Before
    fun setUp() {
        RustStreamBridge.engineOverride = null
        RustStreamBridge.allowNativeLoad = false
        RustStreamBridge.resetLoggingStateForTesting()
        ClientStreamResolver.clearCache()
    }

    @After
    fun tearDown() {
        RustStreamBridge.engineOverride = null
        RustStreamBridge.allowNativeLoad = true
        RustStreamBridge.resetLoggingStateForTesting()
        ClientStreamResolver.client = originalClient
        ClientStreamResolver.clearCache()
    }

    @Test
    fun test_real_uniffi_dll_bridge_lifecycle() {
        val dllDir = System.getProperty("stave.ffi.dll.dir")
        assumeTrue("stave.ffi.dll.dir property not configured", !dllDir.isNullOrBlank())
        val dllFile = File(dllDir, "stave_ffi.dll")
        assumeTrue("stave_ffi.dll not found in $dllDir", dllFile.isFile)

        System.setProperty("jna.library.path", dllDir)

        StaveCoreBridge(null).use { bridge ->
            assertEquals("stave-core-android-slim-0.1.0", bridge.versionTag())
            assertNotNull(bridge.clientUserAgentFor("IOS_PRODUCER"))
            assertFalse(bridge.isRecentlyBotChallenged())
            assertEquals(
                "IOS_PRODUCER",
                bridge.reportStreamFailure(null, "https://rr1.example/videoplayback?c=IOS_PRODUCER")
            )
            val diagnostics = bridge.exportRedactedDiagnostics()
            assertTrue("diagnostics should be non-blank", diagnostics.isNotBlank())
            bridge.clearCache()
        }
    }

    @Test
    fun test_fallback_to_kotlin_on_unavailable_engine() {
        RustStreamBridge.engineOverride = FakeNativeStreamEngine(
            resolveOutcome = NativeResolveOutcome.FallbackToKotlin("UnsatisfiedLinkError")
        )

        val outcome = RustStreamBridge.resolveStream(
            track = Track(id = "dQw4w9WgXcQ", title = "Song", artist = "Artist"),
            excludeClients = emptySet()
        )
        assertTrue(outcome is NativeResolveOutcome.FallbackToKotlin)
        assertFalse(RustStreamBridge.isRecentlyBotChallenged())
        assertFalse(ClientStreamResolver.isRecentlyBotChallenged())
    }

    @Test
    fun test_bot_challenge_sets_cooldown_and_stops_kotlin_retry() = runBlocking {
        // Leave ClientStreamResolver.client as defaultOkHttpClient so Strangler Fig runs.
        val fake = FakeNativeStreamEngine(
            resolveOutcome = NativeResolveOutcome.BotChallenge("confirm not a bot"),
            botChallenged = true,
        )
        RustStreamBridge.engineOverride = fake
        ClientStreamResolver.isEnabledOverride = true

        val startMs = System.currentTimeMillis()
        val result = ClientStreamResolver.resolveStream(
            track = Track(id = "dQw4w9WgXcQ", title = "Test Track", artist = "Test Artist"),
            excludeClients = emptySet(),
        )
        val elapsedMs = System.currentTimeMillis() - startMs

        assertNull(result)
        assertEquals(1, fake.resolveCalls)
        assertTrue(ClientStreamResolver.isRecentlyBotChallenged())
        assertTrue("Expected immediate short-circuit without Kotlin retry, took ${elapsedMs}ms", elapsedMs < 2_000L)
    }

    @Test
    fun test_success_propagates_loudness_and_client_name() = runBlocking {
        val expectedResult = ClientStreamResult(
            url = "https://example.invalid/audio.m4a",
            itag = 140,
            bitrate = 128_000,
            latencyMs = 42L,
            clientName = "IOS_PRODUCER",
            loudnessDb = 4.5f,
        )
        val fake = FakeNativeStreamEngine(
            resolveOutcome = NativeResolveOutcome.Success(expectedResult)
        )
        RustStreamBridge.engineOverride = fake
        ClientStreamResolver.isEnabledOverride = true

        val track = Track(id = "abcDEF12345", title = "Loudness Track", artist = "Artist")
        val resolved = ClientStreamResolver.resolveStream(track)

        assertNotNull(resolved)
        assertEquals("IOS_PRODUCER", resolved?.clientName)
        assertEquals(4.5f, resolved?.loudnessDb)
        assertEquals("IOS_PRODUCER", ClientStreamResolver.lastResolvedClientForTrack(track.id))
    }

    @Test
    fun test_clear_cache_does_not_force_native_load() {
        RustStreamBridge.engineOverride = null
        RustStreamBridge.allowNativeLoad = true

        ClientStreamResolver.clearCache()

        assertFalse(RustStreamBridge.isInitialized())
    }

    private class FakeNativeStreamEngine(
        private val resolveOutcome: NativeResolveOutcome,
        private val botChallenged: Boolean = false,
    ) : NativeStreamEngine {
        var clearCacheCalls = 0
            private set

        var resolveCalls = 0
            private set

        override fun resolveStream(track: Track, excludeClients: Set<String>): NativeResolveOutcome {
            resolveCalls += 1
            return resolveOutcome
        }

        override fun reportStreamFailure(trackId: String?, failedUrl: String?): String? = null

        override fun lastResolvedClientForTrack(trackId: String): String? = null

        override fun isRecentlyBotChallenged(): Boolean = botChallenged

        override fun clearCache() {
            clearCacheCalls += 1
        }

        override fun clientUserAgentFor(clientName: String): String? = null

        override fun exportRedactedDiagnostics(): String = ""

        override fun versionTag(): String = "fake-0.1.0"
    }
}
