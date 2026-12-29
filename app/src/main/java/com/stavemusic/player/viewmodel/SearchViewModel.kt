package com.stavemusic.player.viewmodel

import androidx.lifecycle.ViewModel
import com.stavemusic.player.model.Album
import com.stavemusic.player.model.Artist
import com.stavemusic.player.model.Track
import com.stavemusic.player.search.SearchCoordinator
import kotlinx.coroutines.flow.StateFlow

/**
 * ViewModel managing online and local search queries, autocomplete,
 * cached search results, search history, and artist/album detail exploration.
 */
class SearchViewModel(
    val searchCoordinator: SearchCoordinator
) : ViewModel() {

    val searchQuery: StateFlow<String> = searchCoordinator.searchQuery
    val searchResults: StateFlow<List<Track>> = searchCoordinator.searchResults
    val searchAlbumResults: StateFlow<List<Album>> = searchCoordinator.searchAlbumResults
    val searchArtistResults: StateFlow<List<Artist>> = searchCoordinator.searchArtistResults
    val isSearching: StateFlow<Boolean> = searchCoordinator.isSearching
    val recentSearches: StateFlow<List<com.stavemusic.player.model.RecentSearchItem>> = searchCoordinator.recentSearches
    val selectedAlbumDetails: StateFlow<Album?> = searchCoordinator.selectedAlbumDetails
    val selectedArtistDetails: StateFlow<Artist?> = searchCoordinator.selectedArtistDetails
    val artistTracks: StateFlow<List<Track>> = searchCoordinator.artistTracks
    val featuringTracks: StateFlow<List<Track>> = searchCoordinator.featuringTracks
    val artistAlbums: StateFlow<List<Album>> = searchCoordinator.artistAlbums

    fun setQueryText(query: String) = searchCoordinator.setQueryText(query)
    fun executeSearch(query: String = searchQuery.value, addToRecent: Boolean = false) =
        searchCoordinator.executeSearch(query, addToRecent)
    fun clearQuery() = searchCoordinator.clearQuery()

    // Mixed Entity Recent Searches
    fun recordRecentTrack(track: Track) = searchCoordinator.recordRecentSearch(com.stavemusic.player.model.RecentSearchItem.TrackItem(track))
    fun recordRecentAlbum(album: Album) = searchCoordinator.recordRecentSearch(com.stavemusic.player.model.RecentSearchItem.AlbumItem(album))
    fun recordRecentArtist(artist: Artist) = searchCoordinator.recordRecentSearch(com.stavemusic.player.model.RecentSearchItem.ArtistItem(artist))

    fun removeRecentSearch(itemId: String) = searchCoordinator.removeRecentSearch(itemId)
    fun removeRecentSearch(track: Track) = searchCoordinator.removeRecentSearchTrack(track)
    fun removeRecentSearchTrack(trackId: String) = searchCoordinator.removeRecentSearch(trackId)
    fun clearRecentSearches() {
        searchCoordinator.clearRecentSearches()
    }

    fun fetchAlbumDetails(albumId: String) = searchCoordinator.fetchAlbumDetails(albumId)
    fun selectArtist(artist: Artist) = searchCoordinator.selectArtist(artist)
    fun openSavedAlbum(album: Album) = searchCoordinator.openSavedAlbum(album)
    fun openAlbumForTrack(track: Track, onAlbumFound: (albumId: String) -> Unit) =
        searchCoordinator.openAlbumForTrack(track, onAlbumFound)

    fun openAlbumForTrack(albumName: String, fallbackTrackAlbum: String?, artistName: String? = null, onAlbumFound: (albumId: String) -> Unit) =
        searchCoordinator.openAlbumForTrack(albumName, fallbackTrackAlbum, artistName, onAlbumFound)

    fun release() {
        searchCoordinator.shutdown()
    }

    override fun onCleared() {
        super.onCleared()
        release()
    }
}
