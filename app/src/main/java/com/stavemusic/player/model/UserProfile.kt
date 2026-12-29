package com.stavemusic.player.model

import androidx.compose.runtime.Immutable

@Immutable
data class UserProfile(
    val id: String = "user_default",
    val name: String = "",
    val avatarUrl: String = "",
    val plan: String = "Profilo Stave",
    val bio: String = ""
)

@Immutable
data class FullUserDataBackup(
    val profile: UserProfile,
    val likedTracks: List<Track>,
    val playlists: List<Playlist>,
    val recentSearches: List<String>,
    val audioQuality: String,
    val crossfadeEnabled: Boolean,
    val volumeNormalization: Boolean,
    val wifiOnlyDownload: Boolean,
    val dataSaver: Boolean,
    // Nullable for compatibility with backups created before albums/artists were persisted.
    val savedAlbums: List<Album>? = emptyList(),
    val followedArtists: List<Artist>? = emptyList(),
    val recentlyPlayedTracks: List<Track>? = emptyList(),
    val listeningStats: ListeningStatsSnapshot? = null,
)
