package com.example.spotifyclone.desktop

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberTrayState
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.spotifyclone.desktop.network.DesktopDeezerService
import com.example.spotifyclone.desktop.network.FullAudioResolver
import com.example.spotifyclone.desktop.party.DesktopPartyClient
import com.example.spotifyclone.desktop.player.DesktopPlayerEngine
import com.example.spotifyclone.desktop.ui.*
import com.example.spotifyclone.desktop.ui.dialogs.*
import com.example.spotifyclone.desktop.ui.theme.BackgroundDark
import com.example.spotifyclone.desktop.ui.theme.SonoraTheme
import com.example.spotifyclone.desktop.ui.viewmodel.Page
import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel

@Composable
fun SonoraApp(
    playerEngine: DesktopPlayerEngine,
    viewModel: SonoraViewModel = viewModel {
        SonoraViewModel(
            playerEngine = playerEngine,
            deezerService = DesktopDeezerService,
            fullAudioResolver = FullAudioResolver,
            partyClient = DesktopPartyClient(playerEngine)
        )
    }
) {
    SonoraTheme {
        val currentPage by viewModel.currentPage.collectAsState()
        val showEqualizer by viewModel.showEqualizerDialog.collectAsState()
        val showCreatePlaylist by viewModel.showCreatePlaylistDialog.collectAsState()
        val showImportPlaylist by viewModel.showImportPlaylistDialog.collectAsState()
        val trackToAddToPlaylist by viewModel.trackToAddToPlaylist.collectAsState()

        Box(modifier = Modifier.fillMaxSize().background(BackgroundDark)) {
            // Main App Layout (Sidebar + Content + Bottom Player)
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 88.dp)
            ) {
                // Left Sidebar
                Sidebar(
                    viewModel = viewModel,
                    currentPage = currentPage,
                    onNavigate = { viewModel.navigateTo(it) }
                )

                // Central Content Area with smooth crossfade navigation
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(BackgroundDark)
                ) {
                    Crossfade(targetState = currentPage) { page ->
                        when (page) {
                            Page.Home -> HomeView(viewModel = viewModel)
                            Page.Search -> SearchView(viewModel = viewModel)
                            Page.Library -> LibraryView(viewModel = viewModel)
                            Page.Party -> PartyView(viewModel = viewModel)
                            Page.Settings -> SettingsView(viewModel = viewModel)
                            Page.Wrapped -> WrappedView(viewModel = viewModel, onNavigateHome = { viewModel.navigateTo(Page.Home) })
                            Page.Lyrics -> LyricsView(viewModel = viewModel)
                            is Page.ArtistDetail -> ArtistView(
                                artistName = page.artistName,
                                artistId = page.artistId,
                                viewModel = viewModel
                            )
                            is Page.AlbumDetail -> AlbumDetailView(
                                albumId = page.albumId,
                                coverUrl = page.coverUrl,
                                albumTitle = page.albumTitle,
                                artistName = page.artistName,
                                viewModel = viewModel
                            )
                            is Page.PlaylistDetail -> PlaylistDetailView(
                                playlistName = page.playlistName,
                                viewModel = viewModel
                            )
                        }
                    }
                }
            }

            // Bottom Player Bar
            Box(modifier = Modifier.align(Alignment.BottomCenter)) {
                PlayerView(viewModel = viewModel)
            }

            // ===== Root Dialogs =====
            if (showEqualizer) {
                EqualizerDialog(viewModel = viewModel)
            }

            if (showCreatePlaylist) {
                CreatePlaylistDialog(viewModel = viewModel)
            }

            if (showImportPlaylist) {
                PlaylistImportDialog(viewModel = viewModel)
            }

            if (trackToAddToPlaylist != null) {
                AddToPlaylistDialog(track = trackToAddToPlaylist!!, viewModel = viewModel)
            }
        }
    }
}

fun main() = application {
    val playerEngine = remember { DesktopPlayerEngine() }
    val trayState = rememberTrayState()

    DisposableEffect(Unit) {
        try {
            com.github.kwhat.jnativehook.GlobalScreen.registerNativeHook()

            val logger = java.util.logging.Logger.getLogger(com.github.kwhat.jnativehook.GlobalScreen::class.java.`package`.name)
            logger.level = java.util.logging.Level.OFF

            val nativeKeyListener = object : com.github.kwhat.jnativehook.keyboard.NativeKeyListener {
                override fun nativeKeyPressed(e: com.github.kwhat.jnativehook.keyboard.NativeKeyEvent) {
                    when (e.keyCode) {
                        com.github.kwhat.jnativehook.keyboard.NativeKeyEvent.VC_MEDIA_PLAY -> playerEngine.togglePlayPause()
                        com.github.kwhat.jnativehook.keyboard.NativeKeyEvent.VC_MEDIA_NEXT -> playerEngine.nextTrack()
                        com.github.kwhat.jnativehook.keyboard.NativeKeyEvent.VC_MEDIA_PREVIOUS -> playerEngine.previousTrack()
                        com.github.kwhat.jnativehook.keyboard.NativeKeyEvent.VC_MEDIA_STOP -> playerEngine.stop()
                    }
                }
                override fun nativeKeyReleased(e: com.github.kwhat.jnativehook.keyboard.NativeKeyEvent) {}
                override fun nativeKeyTyped(e: com.github.kwhat.jnativehook.keyboard.NativeKeyEvent) {}
            }
            com.github.kwhat.jnativehook.GlobalScreen.addNativeKeyListener(nativeKeyListener)
        } catch (e: Exception) {
            System.err.println("Failed to register global hotkeys: ${e.message}")
        }

        onDispose {
            try {
                com.github.kwhat.jnativehook.GlobalScreen.unregisterNativeHook()
            } catch (_: Exception) {}
            playerEngine.stop()
        }
    }

    val appIcon = androidx.compose.ui.res.painterResource("ic_sonora_logo.png")

    Tray(
        state = trayState,
        icon = appIcon,
        tooltip = "Sonora Desktop Player",
        menu = {
            Item("Play / Pausa", onClick = { playerEngine.togglePlayPause() })
            Item("Traccia Successiva", onClick = { playerEngine.nextTrack() })
            Item("Traccia Precedente", onClick = { playerEngine.previousTrack() })
            Separator()
            Item("Chiudi Sonora", onClick = ::exitApplication)
        }
    )

    Window(
        onCloseRequest = ::exitApplication,
        title = "Sonora",
        icon = appIcon,
        state = androidx.compose.ui.window.rememberWindowState(
            width = 1280.dp,
            height = 820.dp
        )
    ) {
        SonoraApp(playerEngine = playerEngine)
    }
}
