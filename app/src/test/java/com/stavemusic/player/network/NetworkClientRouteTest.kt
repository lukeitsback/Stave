package com.stavemusic.player.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkClientRouteTest {

    @Test
    fun lanProxyIsRejectedOnMobileData() {
        assertFalse(
            NetworkClient.isStreamUrlCompatibleWithNetwork(
                "http://192.168.1.100:8000/api/audio?id=test",
                isOnWifi = false,
            )
        )
    }

    @Test
    fun lanProxyRemainsUsableOnWifi() {
        assertTrue(
            NetworkClient.isStreamUrlCompatibleWithNetwork(
                "http://192.168.1.100:8000/api/audio?id=test",
                isOnWifi = true,
            )
        )
    }

    @Test
    fun publicProxyIsUsableOnMobileData() {
        assertTrue(
            NetworkClient.isStreamUrlCompatibleWithNetwork(
                "https://api.example.com/api/audio?id=test",
                isOnWifi = false,
            )
        )
    }

    @Test
    fun routeBoundUrlsAreRecognizedBeforePersistence() {
        assertTrue(
            NetworkClient.isRouteBoundLocalStreamUrl(
                "http://192.168.1.100:8000/api/audio?id=test"
            )
        )
        assertTrue(NetworkClient.isRouteBoundLocalStreamUrl("http://10.0.2.2:8000/api/audio"))
        assertFalse(
            NetworkClient.isRouteBoundLocalStreamUrl(
                "https://api.example.com/api/audio?id=test"
            )
        )
    }

    @Test
    fun otherPrivateAndLoopbackAddressesAreRejectedOnMobileData() {
        listOf(
            "http://10.0.2.2:8000/api/audio",
            "http://127.0.0.1:8000/api/audio",
            "http://172.20.0.2:8000/api/audio",
        ).forEach { url ->
            assertFalse(NetworkClient.isStreamUrlCompatibleWithNetwork(url, isOnWifi = false))
        }
    }
}
