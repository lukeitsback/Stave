package com.example.spotifyclone.desktop.data

import com.example.spotifyclone.desktop.model.DesktopTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File
import java.security.MessageDigest
import java.util.UUID

object LocalLibraryScanner {
    
    private val artworkCacheDir = File(System.getProperty("user.home"), ".sonora_desktop/artworks").apply { mkdirs() }

    /**
     * Scans a directory recursively for .mp3 and .flac files and emits DesktopTrack objects.
     * Uses Flow to stream results without blocking UI.
     */
    fun scanDirectory(dir: File): Flow<DesktopTrack> = flow {
        if (!dir.exists() || !dir.isDirectory) return@flow
        
        val files = dir.walkTopDown().filter {
            it.isFile && (it.name.endsWith(".mp3", ignoreCase = true) || it.name.endsWith(".flac", ignoreCase = true))
        }

        for (file in files) {
            try {
                val audioFile = AudioFileIO.read(file)
                val tag = audioFile.tag
                val header = audioFile.audioHeader

                val title = tag?.getFirst(FieldKey.TITLE)?.takeIf { it.isNotBlank() } ?: file.nameWithoutExtension
                val artist = tag?.getFirst(FieldKey.ARTIST)?.takeIf { it.isNotBlank() } ?: "Unknown Artist"
                val album = tag?.getFirst(FieldKey.ALBUM)?.takeIf { it.isNotBlank() } ?: "Unknown Album"
                val durationSec = header?.trackLength ?: 0
                
                // Generate a deterministic ID based on file path to avoid duplicates
                val id = md5(file.absolutePath)
                
                var coverUrl = ""
                val artwork = tag?.firstArtwork
                if (artwork != null) {
                    val binaryData = artwork.binaryData
                    if (binaryData != null && binaryData.isNotEmpty()) {
                        val extension = if (artwork.mimeType?.contains("png") == true) "png" else "jpg"
                        val artworkFile = File(artworkCacheDir, "$id.$extension")
                        if (!artworkFile.exists()) {
                            artworkFile.writeBytes(binaryData)
                        }
                        coverUrl = "file:///${artworkFile.absolutePath.replace("\\", "/")}"
                    }
                }

                emit(
                    DesktopTrack(
                        id = id,
                        title = title,
                        artist = artist,
                        album = album,
                        coverUrl = coverUrl,
                        durationSeconds = durationSec,
                        streamUrl = "file:///${file.absolutePath.replace("\\", "/")}"
                    )
                )
            } catch (e: Exception) {
                System.err.println("Error parsing local file ${file.name}: ${e.message}")
            }
        }
    }.flowOn(Dispatchers.IO) // Ensures execution on background threads

    suspend fun scanFolder(folderPath: String): List<DesktopTrack> = withContext(Dispatchers.IO) {
        val dir = File(folderPath)
        if (!dir.exists() || !dir.isDirectory) return@withContext emptyList()
        
        val files = dir.walkTopDown().filter {
            it.isFile && (it.name.endsWith(".mp3", ignoreCase = true) || it.name.endsWith(".flac", ignoreCase = true) || it.name.endsWith(".m4a", ignoreCase = true))
        }

        val result = mutableListOf<DesktopTrack>()
        for (file in files) {
            try {
                val audioFile = AudioFileIO.read(file)
                val tag = audioFile.tag
                val header = audioFile.audioHeader

                val title = tag?.getFirst(FieldKey.TITLE)?.takeIf { it.isNotBlank() } ?: file.nameWithoutExtension
                val artist = tag?.getFirst(FieldKey.ARTIST)?.takeIf { it.isNotBlank() } ?: "Artista Sconosciuto"
                val album = tag?.getFirst(FieldKey.ALBUM)?.takeIf { it.isNotBlank() } ?: "Album Locale"
                val durationSec = header?.trackLength ?: 0
                val id = md5(file.absolutePath)

                var coverUrl = ""
                val artwork = tag?.firstArtwork
                if (artwork != null) {
                    val binaryData = artwork.binaryData
                    if (binaryData != null && binaryData.isNotEmpty()) {
                        val extension = if (artwork.mimeType?.contains("png") == true) "png" else "jpg"
                        val artworkFile = File(artworkCacheDir, "$id.$extension")
                        if (!artworkFile.exists()) {
                            artworkFile.writeBytes(binaryData)
                        }
                        coverUrl = "file:///${artworkFile.absolutePath.replace("\\", "/")}"
                    }
                }

                result.add(
                    DesktopTrack(
                        id = id,
                        title = title,
                        artist = artist,
                        album = album,
                        coverUrl = coverUrl,
                        durationSeconds = durationSec,
                        streamUrl = "file:///${file.absolutePath.replace("\\", "/")}"
                    )
                )
            } catch (e: Exception) {
                System.err.println("Error parsing local file ${file.name}: ${e.message}")
            }
        }
        result
    }

    private fun md5(input: String): String {
        val md = MessageDigest.getInstance("MD5")
        return md.digest(input.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
