package com.stavemusic.player.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AvatarResolutionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun resolveLocalAvatarFile_returnsExistingFileForRawAbsolutePath() {
        val avatar = tempFolder.newFile("user_avatar_1.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val resolved = AuthManager.resolveLocalAvatarFile(avatar.absolutePath)

        assertEquals(avatar.canonicalFile, resolved?.canonicalFile)
    }

    @Test
    fun resolveLocalAvatarFile_unwrapsFileUriProducedByResolveAvatarUrl() {
        val avatar = tempFolder.newFile("user_avatar_2.jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val fileUri = avatar.toURI().toString()
        val slashUri = "file://${avatar.absolutePath.replace('\\', '/')}"

        assertEquals(avatar.canonicalFile, AuthManager.resolveLocalAvatarFile(fileUri)?.canonicalFile)
        assertEquals(avatar.canonicalFile, AuthManager.resolveLocalAvatarFile(slashUri)?.canonicalFile)
    }

    @Test
    fun resolveAvatarImageModel_returnsFileForExistingFileUri() {
        val avatar = tempFolder.newFile("user_avatar_3.jpg").apply { writeBytes(byteArrayOf(7, 8, 9)) }
        val fileUri = avatar.toURI().toString()

        val model = AuthManager.resolveAvatarImageModel(fileUri)

        assertTrue("Expected File model for existing file:// URI, got $model", model is File)
        assertEquals(avatar.canonicalFile, (model as File).canonicalFile)
    }

    @Test
    fun resolveAvatarImageModel_returnsFileForRawExistingPath() {
        val avatar = tempFolder.newFile("user_avatar_raw.jpg").apply { writeBytes(byteArrayOf(10, 11)) }

        val model = AuthManager.resolveAvatarImageModel(avatar.absolutePath)

        assertTrue("Expected File model for existing raw path, got $model", model is File)
        assertEquals(avatar.canonicalFile, (model as File).canonicalFile)
    }

    @Test
    fun resolveAvatarImageModel_handlesSpacesInEncodedAndUnencodedFileUris() {
        val avatar = tempFolder.newFile("my avatar photo.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val encodedUri = avatar.toURI().toString()
        val unencodedUri = "file://${avatar.absolutePath.replace('\\', '/')}"

        assertTrue(encodedUri.contains("%20"))
        assertEquals(avatar.canonicalFile, (AuthManager.resolveAvatarImageModel(encodedUri) as? File)?.canonicalFile)
        assertEquals(avatar.canonicalFile, (AuthManager.resolveAvatarImageModel(unencodedUri) as? File)?.canonicalFile)
    }

    @Test
    fun resolveAvatarImageModel_handlesFileUriWithQueryParam() {
        val avatar = tempFolder.newFile("user_avatar_q.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val uriWithQuery = "${avatar.toURI()}?v=123"

        val model = AuthManager.resolveAvatarImageModel(uriWithQuery)

        assertTrue("Expected File model for file:// URI with query, got $model", model is File)
        assertEquals(avatar.canonicalFile, (model as File).canonicalFile)
    }

    @Test
    fun resolveAvatarImageModel_returnsNullForMissingLocalFile() {
        val missing = File(tempFolder.root, "does_not_exist.jpg")

        assertNull(AuthManager.resolveAvatarImageModel(missing.absolutePath))
        assertNull(AuthManager.resolveAvatarImageModel(missing.toURI().toString()))
    }

    @Test
    fun resolveAvatarImageModel_returnsTrimmedStringForRemoteAndContentUris() {
        assertEquals("https://cdn.example.com/a.jpg", AuthManager.resolveAvatarImageModel("  https://cdn.example.com/a.jpg  "))
        assertEquals("http://cdn.example.com/b.jpg", AuthManager.resolveAvatarImageModel("http://cdn.example.com/b.jpg"))
        assertEquals("content://media/picker/123", AuthManager.resolveAvatarImageModel("content://media/picker/123"))
    }

    @Test
    fun resolveAvatarImageModel_returnsNullForBlankAndLegacyBackendRelativePaths() {
        assertNull(AuthManager.resolveAvatarImageModel(null))
        assertNull(AuthManager.resolveAvatarImageModel(""))
        assertNull(AuthManager.resolveAvatarImageModel("   "))
        assertNull(AuthManager.resolveAvatarImageModel("/avatars/u1.jpg"))
        assertNull(AuthManager.resolveAvatarImageModel("/api/user/avatar/1"))
        assertNull(AuthManager.resolveAvatarImageModel("/static/x.png"))
        assertNull(AuthManager.resolveAvatarImageModel("/playlist_covers/c.jpg"))
    }

    @Test
    fun resolveLocalAvatarFile_returnsNullForNonLocalAndLegacyPaths() {
        assertNull(AuthManager.resolveLocalAvatarFile(null))
        assertNull(AuthManager.resolveLocalAvatarFile("   "))
        assertNull(AuthManager.resolveLocalAvatarFile("https://cdn.example.com/a.jpg"))
        assertNull(AuthManager.resolveLocalAvatarFile("http://cdn.example.com/b.jpg"))
        assertNull(AuthManager.resolveLocalAvatarFile("content://media/picker/123"))
        assertNull(AuthManager.resolveLocalAvatarFile("/avatars/u1.jpg"))
        assertNull(AuthManager.resolveLocalAvatarFile("/api/user/avatar/1"))
    }

    @Test
    fun resolveLocalAvatarFile_unwrapsCaseInsensitiveFileScheme() {
        val avatar = tempFolder.newFile("upper_scheme.jpg").apply { writeBytes(byteArrayOf(42)) }
        val upperUri = avatar.toURI().toString().replaceFirst("file:", "FILE:")

        assertEquals(avatar.canonicalFile, AuthManager.resolveLocalAvatarFile(upperUri)?.canonicalFile)
    }

    @Test
    fun resolveAvatarUrl_preservesExistingBehavior() {
        assertEquals("file:///data/user/0/com.stavemusic.player/files/user_avatar_1.jpg", AuthManager.resolveAvatarUrl("/data/user/0/com.stavemusic.player/files/user_avatar_1.jpg"))
        assertEquals("file:///storage/emulated/0/a.jpg", AuthManager.resolveAvatarUrl("/storage/emulated/0/a.jpg"))
        assertNull(AuthManager.resolveAvatarUrl("/avatars/u1.jpg"))
        assertNull(AuthManager.resolveAvatarUrl("/api/user/avatar/1"))
        assertNull(AuthManager.resolveAvatarUrl(""))
        assertNull(AuthManager.resolveAvatarUrl(null))
    }
}
