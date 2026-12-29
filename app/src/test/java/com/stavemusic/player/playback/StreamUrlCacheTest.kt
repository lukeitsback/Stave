package com.stavemusic.player.playback

import com.stavemusic.player.network.NetworkClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class StreamUrlCacheTest {

    private class Harness(val onWifi: Boolean) {
        val cache = StreamUrlCache(
            prefsProvider = { null },
            isOnWifi = { onWifi },
        )
    }

    private val lanUrl = "http://${com.stavemusic.player.BuildConfig.STAVE_LAN_BACKEND_IP.ifBlank { "192.168.1.100" }}:8000/proxy/audio"

    @Test
    fun ttlIsShorterForSignedGooglevideoUrls() {
        assertEquals(StreamUrlCache.STREAM_CACHE_TTL_MS, StreamUrlCache.ttlMs("https://backend.example/stream/1"))
        assertEquals(
            StreamUrlCache.ttlMs("https://rr3.googlevideo.com/videoplayback?abc"),
            StreamUrlCache.ttlMs("https://RR5.GOOGLEVIDEO.com/x"),
        )
    }

    @Test
    fun storedUrlIsServedWhileFresh() {
        val h = Harness(onWifi = true)
        h.cache.store("t1", "https://cdn.example/audio.mp3")
        assertEquals("https://cdn.example/audio.mp3", h.cache.cachedUrl("t1"))
        assertNotNull(h.cache.cachedAt("t1"))
    }

    @Test
    fun missingTrackHasNoCachedState() {
        val h = Harness(onWifi = true)
        assertNull(h.cache.cachedAt("missing"))
        assertNull(h.cache.cachedUrl("missing"))
    }

    @Test
    fun routeBoundLanUrlIsRejectedOffWifi() {
        val wifi = Harness(onWifi = true)
        wifi.cache.store("t1", lanUrl)
        assertEquals(lanUrl, wifi.cache.cachedUrl("t1"))

        val cellular = Harness(onWifi = false)
        cellular.cache.store("t2", lanUrl)
        // Off Wi-Fi the LAN entry is incompatible and gets evicted.
        assertNull(cellular.cache.cachedUrl("t2"))
        assertNull(cellular.cache.cachedAt("t2"))
    }

    @Test
    fun routeChangeDiscardsRouteBoundEntriesOnly() {
        val h = Harness(onWifi = true)
        h.cache.store("lan", lanUrl)
        h.cache.store("remote", "https://cdn.example/audio.mp3")

        h.cache.onNetworkRouteChanged()
        h.cache.discardRouteBound()

        assertNull(h.cache.cachedUrl("lan"))
        assertNotNull(h.cache.cachedUrl("remote"))
    }

    @Test
    fun fallbackIsStoredAndPoppedOnce() {
        val h = Harness(onWifi = true)
        h.cache.storeFallback("t1", "https://direct.example/audio")
        assertEquals("https://direct.example/audio", h.cache.popFallback("t1"))
        assertNull(h.cache.popFallback("t1"))
    }

    @Test
    fun evictRemovesEverythingForTheTrack() {
        val h = Harness(onWifi = true)
        h.cache.store("t1", "https://cdn.example/audio.mp3")
        h.cache.storeFallback("t1", "https://direct.example/audio")
        h.cache.evict("t1")
        assertNull(h.cache.cachedUrl("t1"))
        assertNull(h.cache.cachedAt("t1"))
        // The proxy fallback deliberately survives eviction: error recovery consumes it via
        // popFallback when re-resolving an alternate source for the same track.
        assertEquals("https://direct.example/audio", h.cache.popFallback("t1"))
    }

    @Test
    fun networkClientLanDetectionMatchesExpectedHosts() {
        assertEquals(true, NetworkClient.isRouteBoundLocalStreamUrl("http://127.0.0.1:8000/x"))
        assertEquals(true, NetworkClient.isRouteBoundLocalStreamUrl("http://[::1]:8000/x"))
        assertEquals(false, NetworkClient.isRouteBoundLocalStreamUrl("https://cdn.example/audio.mp3"))
    }

    @Test
    fun burstStoresAndFlushBehaveCorrectly() {
        val h = Harness(onWifi = true)
        for (i in 1..20) {
            h.cache.store("track_$i", "https://cdn.example/audio_$i.mp3")
        }
        h.cache.flush()
        assertEquals("https://cdn.example/audio_10.mp3", h.cache.cachedUrl("track_10"))
        assertEquals("https://cdn.example/audio_20.mp3", h.cache.cachedUrl("track_20"))
    }
}
