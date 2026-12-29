package com.stavemusic.player.ui.navigation

import android.net.Uri

/** Centralized navigation contract. Route arguments are encoded at the boundary. */
object StaveRoutes {
    const val HOME = "home"
    const val SEARCH = "search"
    const val LIBRARY = "library"
    const val PROFILE = "profile"
    const val SETTINGS = "settings"
    const val PLAYER = "player"
    const val LYRICS = "lyrics"
    const val QUEUE = "queue"
    const val LIKED_SONGS = "liked_songs"
    const val ON_DEVICE_AUDIO = "on_device_audio"
    const val PLAYLIST_IMPORT = "playlist_import"
    const val LISTENING_STATS = "listening_stats"
    const val PARTY = "party"

    const val ARTIST_DETAIL = "artist_detail/{artistId}"
    const val PLAYLIST_DETAIL = "playlist_detail/{playlistId}"
    const val ALBUM_DETAIL = "album_detail/{albumId}"
    const val GENRE_DETAIL = "genre_detail/{genreName}"

    fun artistDetail(id: String) = "artist_detail/${Uri.encode(id)}"
    fun playlistDetail(id: String) = "playlist_detail/${Uri.encode(id)}"
    fun albumDetail(id: String) = "album_detail/${Uri.encode(id)}"
    fun genreDetail(genreName: String) = "genre_detail/${Uri.encode(genreName)}"
}
