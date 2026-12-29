package com.stavemusic.player.model

import com.stavemusic.player.util.appGson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupCompatibilityTest {

    @Test
    fun backupCreatedBeforeRecentHistoryStillLoads() {
        val oldBackup = """
            {
              "profile":{"id":"user_default","name":"Luca","avatarUrl":"","plan":"Profilo Sonora"},
              "likedTracks":[],
              "playlists":[],
              "recentSearches":[],
              "audioQuality":"Automatica",
              "crossfadeEnabled":false,
              "volumeNormalization":true,
              "wifiOnlyDownload":true,
              "dataSaver":false,
              "savedAlbums":[],
              "followedArtists":[]
            }
        """.trimIndent()

        val restored = appGson.fromJson(oldBackup, FullUserDataBackup::class.java)

        assertEquals("Luca", restored.profile.name)
        assertNull(restored.recentlyPlayedTracks)
        assertNull(restored.listeningStats)
    }
}
