package com.stavemusic.player.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartCacheManagerTest {

    @Test
    fun testDefaultCacheSettings() {
        assertEquals(512L, SmartCacheManager.DEFAULT_MAX_CACHE_MB)
    }

    @Test
    fun testMaxCacheSizeConstant() {
        val defaultSizeMb = SmartCacheManager.DEFAULT_MAX_CACHE_MB
        assertTrue(defaultSizeMb > 0)
    }

    @Test
    fun testResolveCacheKey_withExplicitKey_returnsExplicitKey() {
        val key = SmartCacheManager.resolveCacheKey(
            dataSpecKey = "track_12345",
            uriString = "https://gateway.example.com/api/audio?id=other&expires=999999&sig=abcd",
        )
        assertEquals("track_12345", key)
    }

    @Test
    fun testResolveCacheKey_withTrackIdParam_returnsTrackId() {
        val key = SmartCacheManager.resolveCacheKey(
            dataSpecKey = null,
            uriString = "https://gateway.example.com/api/audio?track_id=track_xyz_789&expires=1725541200&sig=abc12345",
        )
        assertEquals("track_xyz_789", key)
    }

    @Test
    fun testResolveCacheKey_withIdParam_returnsId() {
        val key = SmartCacheManager.resolveCacheKey(
            dataSpecKey = null,
            uriString = "https://gateway.example.com/api/audio?id=track_abc_456&expires=1725541200&sig=def67890",
        )
        assertEquals("track_abc_456", key)
    }

    @Test
    fun testResolveCacheKey_withSignedUrlDifferences_resolvesIdentically() {
        // Ephemeral signed URLs with different expires and sig must resolve to the same cache key
        val key1 = SmartCacheManager.resolveCacheKey(
            dataSpecKey = null,
            uriString = "https://gateway.example.com/api/audio?id=track_unique_001&expires=1700000001&sig=sig1",
        )
        val key2 = SmartCacheManager.resolveCacheKey(
            dataSpecKey = null,
            uriString = "https://gateway.example.com/api/audio?id=track_unique_001&expires=1700000002&sig=sig2",
        )
        assertEquals("track_unique_001", key1)
        assertEquals(key1, key2)
    }

    @Test
    fun testResolveCacheKey_withBlankKeyAndNoParam_fallsBackToStrippedExpires() {
        val key = SmartCacheManager.resolveCacheKey(
            dataSpecKey = "  ",
            uriString = "https://gateway.example.com/api/audio?expires=1700000000&sig=xyz",
        )
        assertEquals("https://gateway.example.com/api/audio", key)
    }

    @Test
    fun testBuildCacheKey_staveV1CompositeFormat() {
        val key = SmartCacheManager.buildCacheKey(
            trackId = "1aokooixKIo",
            quality = "HIGH",
            codec = "AAC",
            container = "MP4"
        )
        assertEquals("stave-v1:1aokooixKIo:high:aac:mp4", key)
    }

    @Test
    fun testFirstChunkSizeBytes_isExact256KB() {
        assertEquals(262144L, SmartCacheManager.FIRST_CHUNK_SIZE_BYTES)
    }
}
