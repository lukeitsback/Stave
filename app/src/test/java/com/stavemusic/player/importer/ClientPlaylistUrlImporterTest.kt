package com.stavemusic.player.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class ClientPlaylistUrlImporterTest {

    @Test
    fun parseSpotifyEmbedHtmlExtractsMetadataTokenAndFallbackTracks() {
        val html = """
            <html><body>
            <script id="__NEXT_DATA__" type="application/json">
            {
              "props": {
                "pageProps": {
                  "state": {
                    "settings": { "session": { "accessToken": "tok_123" } },
                    "data": {
                      "entity": {
                        "name": "Roadtrip &amp; Chill",
                        "coverArt": { "sources": [ { "url": "https://i.scdn.co/cover.jpg" } ] },
                        "trackList": [
                          {
                            "uri": "spotify:track:abc123",
                            "title": "Song One",
                            "subtitle": "Artist One",
                            "duration": 215000
                          }
                        ]
                      }
                    }
                  }
                }
              }
            }
            </script>
            </body></html>
        """.trimIndent()

        val parsed = ClientPlaylistUrlImporter.parseSpotifyEmbedHtml(html)
        assertNotNull(parsed)
        assertEquals("Roadtrip & Chill", parsed?.title)
        assertEquals("https://i.scdn.co/cover.jpg", parsed?.coverUrl)
        assertEquals("tok_123", parsed?.accessToken)
        assertEquals(1, parsed?.fallbackTracks?.size)
        assertEquals("sp_abc123", parsed?.fallbackTracks?.get(0)?.id)
        assertEquals(215, parsed?.fallbackTracks?.get(0)?.durationSeconds)
    }

    @Test
    fun parseAppleMusicHtmlSupportsSerializedServerDataAndLdJsonFallback() {
        val htmlServerData = """
            <script id="serialized-server-data" type="application/json">
            {
              "data": [{
                "data": {
                  "sections": [
                    {
                      "itemKind": "containerDetailHeaderLockup",
                      "items": [{
                        "title": "Top Italia",
                        "artwork": { "dictionary": { "url": "https://mzstatic.com/{w}x{h}.{f}" } }
                      }]
                    },
                    {
                      "itemKind": "trackLockup",
                      "items": [{
                        "id": "999",
                        "title": "Track A",
                        "artistName": "Artist A",
                        "duration": 180000,
                        "tertiaryLinks": [{ "title": "Album A" }]
                      }]
                    }
                  ]
                }
              }]
            }
            </script>
        """.trimIndent()

        val resA = ClientPlaylistUrlImporter.parseAppleMusicHtml(htmlServerData)
        assertNotNull(resA)
        assertEquals("Top Italia", resA?.title)
        assertEquals("https://mzstatic.com/600x600.jpg", resA?.coverUrl)
        assertEquals("am_999", resA?.tracks?.get(0)?.id)
        assertEquals("Album A", resA?.tracks?.get(0)?.album)
        assertEquals(180, resA?.tracks?.get(0)?.durationSeconds)

        val htmlLdJson = """
            <script type="application/ld+json">
            {
              "name": "LD Playlist",
              "track": [{
                "name": "Track LD",
                "duration": "PT3M25S",
                "byArtist": { "name": "Artist LD" },
                "audio": { "thumbnailUrl": "https://mzstatic.com/ld.jpg" }
              }]
            }
            </script>
        """.trimIndent()

        val resB = ClientPlaylistUrlImporter.parseAppleMusicHtml(htmlLdJson)
        assertNotNull(resB)
        assertEquals("LD Playlist", resB?.title)
        assertEquals(205, resB?.tracks?.get(0)?.durationSeconds)
        assertEquals("Artist LD", resB?.tracks?.get(0)?.artist)
    }

    @Test
    fun parseYouTubeBrowseJsonSplitsArtistTitleAndExtractsContinuation() {
        val json = """
            {
              "metadata": {
                "playlistMetadataRenderer": { "title": "My YT Mix" }
              },
              "contents": [
                {
                  "playlistVideoRenderer": {
                    "videoId": "dQw4w9WgXcQ",
                    "title": { "runs": [ { "text": "Artist Z - Cool Song (Official Video)" } ] },
                    "shortBylineText": { "runs": [ { "text": "Channel Z" } ] },
                    "lengthSeconds": "213"
                  }
                },
                {
                  "continuationItemRenderer": {
                    "continuationEndpoint": {
                      "continuationCommand": { "token": "cont_abc" }
                    }
                  }
                }
              ]
            }
        """.trimIndent()

        val page = ClientPlaylistUrlImporter.parseYouTubeBrowseJson(json)
        assertEquals("My YT Mix", page.playlistTitle)
        assertEquals(1, page.tracks.size)
        assertEquals("yt_dQw4w9WgXcQ", page.tracks[0].id)
        assertEquals("Artist Z", page.tracks[0].artist)
        assertEquals("Cool Song", page.tracks[0].title)
        assertEquals(213, page.tracks[0].durationSeconds)
        assertEquals("cont_abc", page.continuationToken)
    }

    @Test
    fun parseIsoDurationHandlesHoursMinutesSeconds() {
        assertEquals(0, ClientPlaylistUrlImporter.parseIsoDuration(""))
        assertEquals(225, ClientPlaylistUrlImporter.parseIsoDuration("PT3M45S"))
        assertEquals(3661, ClientPlaylistUrlImporter.parseIsoDuration("PT1H1M1S"))
    }
}
