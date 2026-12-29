package com.stavemusic.player.network

import androidx.compose.runtime.Immutable
import com.stavemusic.player.model.Track
import com.google.gson.annotations.SerializedName
import org.json.JSONObject

/**
 * Summary representation of an artist returned by Deezer's catalog endpoints
 * (/artist/{id}/related, /search/artist, /chart/{id}/artists).
 */
@Immutable
data class DeezerArtistSummary(
    @SerializedName("id") val id: Long,
    @SerializedName("name") val name: String,
    @SerializedName("picture_medium") val pictureMedium: String? = null,
    @SerializedName("nb_fan") val nbFan: Int? = null,
    @SerializedName("picture_big") val pictureBig: String? = null,
    @SerializedName("picture_xl") val pictureXl: String? = null
) {
    companion object {
        fun fromJson(json: JSONObject): DeezerArtistSummary {
            return DeezerArtistSummary(
                id = json.optLong("id", 0L),
                name = json.optString("name", "Artista"),
                pictureMedium = json.optString("picture_medium", "").ifBlank { null },
                nbFan = if (json.has("nb_fan")) json.optInt("nb_fan") else null,
                pictureBig = json.optString("picture_big", "").ifBlank { null },
                pictureXl = json.optString("picture_xl", "").ifBlank { null }
            )
        }
    }
}

/**
 * Artist reference inside a Deezer Track payload.
 */
@Immutable
data class DeezerArtistRefDto(
    @SerializedName("id") val id: Long = 0L,
    @SerializedName("name") val name: String? = null,
    @SerializedName("picture_medium") val pictureMedium: String? = null,
    @SerializedName("picture_big") val pictureBig: String? = null,
    @SerializedName("picture_xl") val pictureXl: String? = null
)

/**
 * Album reference inside a Deezer Track payload.
 */
@Immutable
data class DeezerAlbumRefDto(
    @SerializedName("id") val id: Long = 0L,
    @SerializedName("title") val title: String? = null,
    @SerializedName("cover_medium") val coverMedium: String? = null,
    @SerializedName("cover_big") val coverBig: String? = null,
    @SerializedName("cover_xl") val coverXl: String? = null
)

/**
 * DTO for tracks returned by Deezer API (/artist/{id}/top, /playlist/{id}, /search).
 */
@Immutable
data class DeezerTrackDto(
    @SerializedName("id") val id: Long,
    @SerializedName("title") val title: String? = null,
    @SerializedName("title_short") val titleShort: String? = null,
    @SerializedName("duration") val duration: Int = 0,
    @SerializedName("preview") val preview: String? = null,
    @SerializedName("artist") val artist: DeezerArtistRefDto? = null,
    @SerializedName("album") val album: DeezerAlbumRefDto? = null
) {
    fun toDomainTrack(): Track {
        val artistName = artist?.name?.ifBlank { "Artista sconosciuto" } ?: "Artista sconosciuto"
        val albumTitle = album?.title?.ifBlank { "Album" } ?: "Album"
        val cover = album?.coverXl?.ifBlank { null }
            ?: album?.coverBig?.ifBlank { null }
            ?: album?.coverMedium?.ifBlank { null }
            ?: artist?.pictureBig?.ifBlank { null }
            ?: artist?.pictureMedium?.ifBlank { null }
            ?: ""
        return Track(
            id = "dz_$id",
            title = (titleShort ?: title)?.ifBlank { "Brano sconosciuto" } ?: "Brano sconosciuto",
            artist = artistName,
            album = albumTitle,
            coverUrl = cover,
            durationSeconds = duration,
            streamUrl = preview?.ifBlank { null },
            albumId = album?.id?.takeIf { it > 0 }?.toString(),
            artistId = artist?.id?.takeIf { it > 0 }?.toString()
        )
    }

    companion object {
        fun fromJson(json: JSONObject): DeezerTrackDto {
            val artistObj = json.optJSONObject("artist")
            val albumObj = json.optJSONObject("album")
            return DeezerTrackDto(
                id = json.optLong("id", 0L),
                title = json.optString("title", ""),
                titleShort = json.optString("title_short", "").ifBlank { null },
                duration = json.optInt("duration", 0),
                preview = json.optString("preview", "").ifBlank { null },
                artist = artistObj?.let {
                    DeezerArtistRefDto(
                        id = it.optLong("id", 0L),
                        name = it.optString("name", ""),
                        pictureMedium = it.optString("picture_medium", "").ifBlank { null },
                        pictureBig = it.optString("picture_big", "").ifBlank { null },
                        pictureXl = it.optString("picture_xl", "").ifBlank { null }
                    )
                },
                album = albumObj?.let {
                    DeezerAlbumRefDto(
                        id = it.optLong("id", 0L),
                        title = it.optString("title", ""),
                        coverMedium = it.optString("cover_medium", "").ifBlank { null },
                        coverBig = it.optString("cover_big", "").ifBlank { null },
                        coverXl = it.optString("cover_xl", "").ifBlank { null }
                    )
                }
            )
        }
    }
}

/**
 * Generic wrapper for Deezer paginated / list responses.
 */
data class DeezerDataResponse<T>(
    @SerializedName("data") val data: List<T>? = null,
    @SerializedName("total") val total: Int? = null
)
