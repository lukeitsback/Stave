package com.stavemusic.player.update

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateManagerManifestTest {

    @Test
    fun parseManifestJsonReturnsUpdateWhenLatestVersionIsHigher() {
        val manifest = """
            {
              "latest_version_code": 40,
              "latest_version_name": "2.1.0",
              "min_required_version_code": 10,
              "title": "Stave v2.1.0",
              "release_notes": "Standalone release",
              "apk_url": "https://github.com/example/stave/releases/download/v2.1.0/stave.apk",
              "sha256": "${"a".repeat(64)}",
              "is_mandatory": false
            }
        """.trimIndent()

        val info = UpdateManager.parseManifestJson(manifest, currentCode = 32, currentName = "2.0.0")
        assertNotNull(info)
        assertEquals(40, info?.latestVersionCode)
        assertEquals("2.1.0", info?.latestVersionName)
        assertEquals("https://github.com/example/stave/releases/download/v2.1.0/stave.apk", info?.apkUrl)
    }

    @Test
    fun parseManifestJsonReturnsNullWhenAlreadyUpToDate() {
        val manifest = """
            {
              "latest_version_code": 32,
              "latest_version_name": "2.0.0",
              "apk_url": "https://github.com/example/stave/releases/download/v2.0.0/stave.apk",
              "sha256": "${"b".repeat(64)}"
            }
        """.trimIndent()

        assertNull(UpdateManager.parseManifestJson(manifest, currentCode = 32, currentName = "2.0.0"))
    }

    @Test
    fun checkForUpdatesReturnsNullWhenManifestUrlIsBlankOrNotHttps() = runBlocking {
        assertNull(UpdateManager.checkForUpdates(manifestUrl = ""))
        assertNull(UpdateManager.checkForUpdates(manifestUrl = "http://insecure.example.com/version.json"))
    }
}
