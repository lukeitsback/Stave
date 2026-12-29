package com.example.spotifyclone.desktop.model

/**
 * Unified data models shared across the desktop application.
 * These replace the duplicated definitions scattered across ViewModel, PlayerEngine,
 * DeezerService and UI files.
 */

data class DesktopTrack(
    val id: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val coverUrl: String = "",
    val durationSeconds: Int = 0,
    val streamUrl: String = "",
    val isLiked: Boolean = false
)

data class DesktopArtist(
    val id: String = "",
    val name: String = "",
    val pictureUrl: String = ""
)

data class DesktopAlbum(
    val id: String = "",
    val title: String = "",
    val coverUrl: String = "",
    val artistName: String = ""
)
