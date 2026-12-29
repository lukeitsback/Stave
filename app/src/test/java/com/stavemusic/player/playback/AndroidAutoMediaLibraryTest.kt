package com.stavemusic.player.playback

import androidx.media3.session.MediaLibraryService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AndroidAutoMediaLibraryTest {

    @Test
    fun `MusicPlaybackService extends MediaLibraryService`() {
        assertTrue(
            "MusicPlaybackService must extend MediaLibraryService for Android Auto support",
            MediaLibraryService::class.java.isAssignableFrom(MusicPlaybackService::class.java)
        )
    }

    @Test
    fun `media library root and category IDs are unique and well formed`() {
        val rootId = MusicPlaybackService.ROOT_ID
        val favoritesId = MusicPlaybackService.CATEGORY_FAVORITES
        val playlistsId = MusicPlaybackService.CATEGORY_PLAYLISTS
        val dailyMixId = MusicPlaybackService.CATEGORY_DAILY_MIX
        val recentId = MusicPlaybackService.CATEGORY_RECENT

        val ids = listOf(rootId, favoritesId, playlistsId, dailyMixId, recentId)
        assertEquals("Category IDs must all be unique", ids.distinct().size, ids.size)

        ids.forEach { id ->
            assertTrue("ID must not be blank", id.isNotBlank())
            assertTrue("ID should start with bracket prefix", id.startsWith("["))
            assertTrue("ID should end with bracket suffix", id.endsWith("]"))
        }
    }

    @Test
    fun `automotive app descriptor exists and declares media usage`() {
        val xmlFile = File("src/main/res/xml/automotive_app_desc.xml")
        assertTrue("automotive_app_desc.xml must exist in res/xml", xmlFile.exists())
        val content = xmlFile.readText()
        assertTrue("automotiveApp element must be present", content.contains("<automotiveApp>"))
        assertTrue("uses name media must be declared", content.contains("<uses name=\"media\"") || content.contains("<uses name=\"media\"/>"))
    }

    @Test
    fun `AndroidManifest declares MediaLibraryService and automotive meta-data`() {
        val manifestFile = File("src/main/AndroidManifest.xml")
        assertTrue("AndroidManifest.xml must exist", manifestFile.exists())
        val content = manifestFile.readText()

        assertTrue(
            "Manifest must declare MediaLibraryService action",
            content.contains("androidx.media3.session.MediaLibraryService")
        )
        assertTrue(
            "Manifest must declare MediaBrowserService action",
            content.contains("android.media.browse.MediaBrowserService")
        )
        assertTrue(
            "Manifest must link to automotive_app_desc",
            content.contains("@xml/automotive_app_desc")
        )
    }
}
