package com.stavemusic.player.library

import com.stavemusic.player.model.FullUserDataBackup
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.UserProfile
import com.stavemusic.player.util.appGson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalBackupArchiveManagerTest {

    @Test
    fun exportAndImportZipRoundTripRestoresDataAndMediaFiles() {
        val sourceFilesDir = Files.createTempDirectory("stave_src").toFile()
        val targetFilesDir = Files.createTempDirectory("stave_dst").toFile()
        try {
            val avatarFile = File(sourceFilesDir, "avatar.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val coverFile = File(sourceFilesDir, "pl_cover.jpg").apply { writeBytes(byteArrayOf(5, 6, 7, 8, 9)) }

            val original = FullUserDataBackup(
                profile = UserProfile(id = "local_default", name = "Luca", avatarUrl = avatarFile.absolutePath, plan = "Stave", bio = "Bio"),
                likedTracks = listOf(Track(id = "t1", title = "Song 1", artist = "Artist 1", album = "Album", coverUrl = "", durationSeconds = 180)),
                playlists = listOf(
                    Playlist(
                        id = "pl_1",
                        title = "Favorites",
                        description = "My mix",
                        coverUrl = "",
                        trackCount = 1,
                        tracks = listOf(Track(id = "t1", title = "Song 1", artist = "Artist 1", album = "Album", coverUrl = "", durationSeconds = 180)),
                        customCoverUrl = coverFile.toURI().toString()
                    )
                ),
                recentSearches = listOf("rock"),
                audioQuality = "Alta",
                crossfadeEnabled = false,
                volumeNormalization = true,
                wifiOnlyDownload = true,
                dataSaver = false
            )

            val out = ByteArrayOutputStream()
            LocalBackupArchiveManager.exportToZip(original, out, sourceFilesDir)

            val restored = LocalBackupArchiveManager.importFromStream(
                ByteArrayInputStream(out.toByteArray()),
                targetFilesDir
            )

            assertEquals("Luca", restored.profile.name)
            assertEquals("Bio", restored.profile.bio)
            assertEquals(1, restored.likedTracks.size)
            assertEquals("Favorites", restored.playlists[0].title)

            val restoredAvatar = File(restored.profile.avatarUrl)
            assertTrue("Restored avatar must exist inside targetFilesDir", restoredAvatar.isFile)
            assertTrue(restoredAvatar.absolutePath.startsWith(targetFilesDir.absolutePath))
            assertEquals(4, restoredAvatar.readBytes().size)

            val restoredCoverUri = restored.playlists[0].customCoverUrl.orEmpty()
            assertTrue(restoredCoverUri.startsWith("file:"))
            val restoredCoverFile = File(java.net.URI(restoredCoverUri))
            assertTrue(restoredCoverFile.isFile)
            assertTrue(restoredCoverFile.absolutePath.startsWith(targetFilesDir.absolutePath))
            assertEquals(5, restoredCoverFile.readBytes().size)
        } finally {
            sourceFilesDir.deleteRecursively()
            targetFilesDir.deleteRecursively()
        }
    }

    @Test
    fun importSupportsPlainLegacyJsonBackup() {
        val targetFilesDir = Files.createTempDirectory("stave_json").toFile()
        try {
            val backup = FullUserDataBackup(
                profile = UserProfile(id = "u1", name = "Legacy", avatarUrl = "", plan = "Stave"),
                likedTracks = emptyList(),
                playlists = emptyList(),
                recentSearches = emptyList(),
                audioQuality = "Automatica",
                crossfadeEnabled = false,
                volumeNormalization = true,
                wifiOnlyDownload = true,
                dataSaver = false
            )
            val jsonBytes = appGson.toJson(backup).toByteArray(Charsets.UTF_8)
            val restored = LocalBackupArchiveManager.importFromStream(ByteArrayInputStream(jsonBytes), targetFilesDir)
            assertEquals("Legacy", restored.profile.name)
        } finally {
            targetFilesDir.deleteRecursively()
        }
    }

    @Test(expected = SecurityException::class)
    fun importRejectsZipPathTraversalEntry() {
        val targetFilesDir = Files.createTempDirectory("stave_evil").toFile()
        try {
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("../evil.txt"))
                zip.write("pwned".toByteArray())
                zip.closeEntry()
            }
            LocalBackupArchiveManager.importFromStream(ByteArrayInputStream(out.toByteArray()), targetFilesDir)
        } finally {
            targetFilesDir.deleteRecursively()
        }
    }
}
