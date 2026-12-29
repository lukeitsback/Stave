package com.stavemusic.player

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.PowerManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.fragment.app.FragmentActivity
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.stavemusic.player.model.Track
import com.stavemusic.player.ui.components.AddToPlaylistDialog
import com.stavemusic.player.ui.components.BottomNavigationBar
import com.stavemusic.player.ui.components.CreatePlaylistDialog
import com.stavemusic.player.ui.components.MiniPlayer
import com.stavemusic.player.ui.components.PartyFloatingBar
import com.stavemusic.player.ui.components.AppUpdateDialog
import com.stavemusic.player.ui.components.StaveNavigationRail
import com.stavemusic.player.ui.navigation.StaveNavHost
import com.stavemusic.player.ui.navigation.StaveRoutes
import com.stavemusic.player.ui.screens.OnboardingScreen
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.ThemeMode
import com.stavemusic.player.ui.theme.resolveDarkTheme
import com.stavemusic.player.util.rememberWindowWidthSizeClass
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import com.stavemusic.player.viewmodel.MusicViewModel
import com.stavemusic.player.viewmodel.SettingsViewModel
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.launch

val LocalBottomControlsPadding = compositionLocalOf { 120.dp }

internal fun isFullModalRoute(route: String?): Boolean =
    route in setOf(
        StaveRoutes.PLAYER,
        StaveRoutes.LYRICS,
        StaveRoutes.QUEUE,
        StaveRoutes.SETTINGS,
        StaveRoutes.PARTY,
        StaveRoutes.LISTENING_STATS
    )

internal fun usesEdgeToEdgeHeroTopInset(route: String?): Boolean =
    isFullModalRoute(route) || route in setOf(
        StaveRoutes.ARTIST_DETAIL,
        StaveRoutes.ALBUM_DETAIL,
        StaveRoutes.PLAYLIST_DETAIL
    )

internal const val BOTTOM_CONTROLS_HALF_GAP_DP = 6f

internal fun computeBottomControlsPaddingDp(
    isCompact: Boolean,
    showBottomBar: Boolean,
    hasTrack: Boolean,
    navBarsBottomInsetDp: Float,
    isPartyActive: Boolean = false
): Float {
    val navBarHeightDp = (if (isCompact && showBottomBar) 80f else 0f) + navBarsBottomInsetDp
    val miniPlayerHeightDp = if (hasTrack) 76f else 0f
    val partyBarHeightDp = if (isPartyActive) 56f else 0f
    val controlsSpacingDp = if (hasTrack || isPartyActive) BOTTOM_CONTROLS_HALF_GAP_DP * 2f else 0f
    return (navBarHeightDp + miniPlayerHeightDp + partyBarHeightDp + controlsSpacingDp).coerceAtLeast(0f)
}

internal fun computeEffectiveListBottomPaddingDp(
    bottomControlsPaddingDp: Float,
    imeBottomInsetDp: Float
): Float = maxOf(bottomControlsPaddingDp, imeBottomInsetDp).coerceAtLeast(0f)

internal fun computeEffectiveSnackbarExtraBottomDp(
    hasTrack: Boolean,
    miniPlayerHeightDp: Float,
    scaffoldBaseBottomInsetDp: Float,
    imeBottomInsetDp: Float,
    partyBarHeightDp: Float = 0f
): Float {
    val baseExtra = if (hasTrack || partyBarHeightDp > 0f) miniPlayerHeightDp + partyBarHeightDp + 12f else 0f
    val imeOverflow = (imeBottomInsetDp - scaffoldBaseBottomInsetDp).coerceAtLeast(0f)
    return maxOf(baseExtra, imeOverflow)
}

@Composable
fun rememberEffectiveBottomContentPadding(): Dp {
    val controlsBottom = LocalBottomControlsPadding.current
    val imeBottom = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    return computeEffectiveListBottomPaddingDp(controlsBottom.value, imeBottom.value).dp
}


class MainActivity : FragmentActivity() {
    private val viewModel: MusicViewModel by viewModels()
    private val settingsViewModel: SettingsViewModel by lazy {
        ViewModelProvider(this, SettingsViewModel.Factory(getSharedPreferences("stave_prefs", MODE_PRIVATE)))
            .get(SettingsViewModel::class.java)
    }
    internal val deepLinkUri = kotlinx.coroutines.flow.MutableStateFlow<android.net.Uri?>(null)

    private fun applyEdgeToEdgeSystemBars(darkBars: Boolean) {
        val darkScrim = android.graphics.Color.argb(0x80, 0x1b, 0x1b, 0x1b)
        val style = if (darkBars) {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(android.graphics.Color.TRANSPARENT, darkScrim)
        }
        enableEdgeToEdge(
            statusBarStyle = style,
            navigationBarStyle = style
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val prefs = getSharedPreferences("stave_prefs", MODE_PRIVATE)
        val initialThemeMode = runCatching {
            ThemeMode.valueOf(
                prefs.getString("setting_theme_mode", ThemeMode.DARK.name) ?: ThemeMode.DARK.name
            )
        }.getOrDefault(ThemeMode.DARK)
        val initialSystemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        applyEdgeToEdgeSystemBars(resolveDarkTheme(initialThemeMode, initialSystemDark))
        super.onCreate(savedInstanceState)
        com.stavemusic.player.network.NetworkClient.initialize(applicationContext)
        // Protezione anti-tapjacking contro overlay malevoli di altre app
        window.decorView.filterTouchesWhenObscured = true
        viewModel.initAuth(applicationContext)
        viewModel.handlePartyInvite(intent?.data)
        deepLinkUri.value = intent?.data

        // Library writes are debounced: force them out when Activity stops for real (not on rotation).
        lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
                if (!isChangingConfigurations) {
                    viewModel.flushLibraryPersistence()
                }
            }
        })

        setContent {
            val themeMode by settingsViewModel.themeMode.collectAsStateWithLifecycle()
            val systemInDarkTheme = isSystemInDarkTheme()
            val useDarkTheme = resolveDarkTheme(themeMode, systemInDarkTheme)
            DisposableEffect(useDarkTheme) {
                applyEdgeToEdgeSystemBars(useDarkTheme)
                onDispose {}
            }
            val visualProfile by settingsViewModel.visualProfile.collectAsStateWithLifecycle()
            val context = androidx.compose.ui.platform.LocalContext.current
            val lifecycleOwner = LocalLifecycleOwner.current
            var isPowerSave by remember(context) {
                mutableStateOf(com.stavemusic.player.ui.util.MotionPreferenceManager.isPowerSaveMode(context))
            }
            var reduceMotion by remember(context) {
                mutableStateOf(com.stavemusic.player.ui.util.MotionPreferenceManager.isReducedMotionRequested(context))
            }

            androidx.compose.runtime.DisposableEffect(context, lifecycleOwner) {
                val refreshMotionPrefs = {
                    isPowerSave = com.stavemusic.player.ui.util.MotionPreferenceManager.isPowerSaveMode(context)
                    reduceMotion = com.stavemusic.player.ui.util.MotionPreferenceManager.isReducedMotionRequested(context)
                }
                val powerSaveReceiver = object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context?, intent: Intent?) {
                        refreshMotionPrefs()
                    }
                }
                val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                ContextCompat.registerReceiver(
                    context,
                    powerSaveReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        refreshMotionPrefs()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    runCatching { context.unregisterReceiver(powerSaveReceiver) }
                    lifecycleOwner.lifecycle.removeObserver(observer)
                }
            }

            val visualThemeState = remember(visualProfile, isPowerSave, reduceMotion) {
                com.stavemusic.player.ui.theme.VisualThemeState(
                    profile = visualProfile,
                    isPowerSaveMode = isPowerSave,
                    reduceMotion = reduceMotion
                )
            }

            androidx.compose.runtime.CompositionLocalProvider(
                com.stavemusic.player.ui.theme.LocalVisualThemeState provides visualThemeState
            ) {
                StaveTheme(darkTheme = useDarkTheme) {
                    SpotifyApp(
                        viewModel = viewModel,
                        settingsViewModel = settingsViewModel,
                        useDarkTheme = useDarkTheme,
                        onSystemBarsDarkChange = ::applyEdgeToEdgeSystemBars
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.handlePartyInvite(intent.data)
        deepLinkUri.value = intent.data
    }
}


@Composable
fun SpotifyApp(
    viewModel: MusicViewModel,
    settingsViewModel: SettingsViewModel,
    useDarkTheme: Boolean = true,
    onSystemBarsDarkChange: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    var playlistCoverTargetId by remember { mutableStateOf<String?>(null) }
    val playlistCoverPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        val playlistId = playlistCoverTargetId
        playlistCoverTargetId = null
        if (uri != null && playlistId != null) {
            viewModel.setPlaylistCustomCover(context.applicationContext, playlistId, uri)
        }
    }
    val localAudioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.importLocalAudioFiles(context.applicationContext, uris)
    }
    var pendingUpdateInfo by remember { mutableStateOf<com.stavemusic.player.update.AppUpdateInfo?>(null) }
    LaunchedEffect(Unit) {
        viewModel.initExoPlayer(context.applicationContext)
        if (BuildConfig.ENABLE_SELF_UPDATE) {
            kotlinx.coroutines.delay(2000L)
            val update = com.stavemusic.player.update.UpdateManager.checkForUpdates()
            if (update != null) {
                pendingUpdateInfo = update
            }
        }
    }

    val navController = rememberNavController()
    val activity = context as? MainActivity
    val currentDeepLink by (activity?.deepLinkUri ?: remember { kotlinx.coroutines.flow.MutableStateFlow(null) }).collectAsStateWithLifecycle()
    LaunchedEffect(currentDeepLink) {
        val targetHost = currentDeepLink?.host
        if (targetHost != null) {
            when (targetHost) {
                "liked" -> navController.navigate(com.stavemusic.player.ui.navigation.StaveRoutes.LIKED_SONGS) {
                    launchSingleTop = true
                }
                "search" -> navController.navigate(com.stavemusic.player.ui.navigation.StaveRoutes.SEARCH) {
                    launchSingleTop = true
                }
                "party" -> navController.navigate(com.stavemusic.player.ui.navigation.StaveRoutes.PARTY) {
                    launchSingleTop = true
                }
            }
            activity?.deepLinkUri?.value = null
        }
    }


    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val isAlwaysDarkRoute = currentRoute == "player" || currentRoute == "lyrics"
    val effectiveDarkSystemBars = useDarkTheme || isAlwaysDarkRoute
    DisposableEffect(effectiveDarkSystemBars) {
        onSystemBarsDarkChange(effectiveDarkSystemBars)
        onDispose {}
    }

    // === Global state collected at SpotifyApp level (minimal set) ===
    val currentTrack by viewModel.currentTrack.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val isBuffering by viewModel.isBuffering.collectAsStateWithLifecycle()
    val queue by viewModel.queue.collectAsStateWithLifecycle()
    val isShuffle by viewModel.isShuffle.collectAsStateWithLifecycle()
    val isRepeat by viewModel.isRepeat.collectAsStateWithLifecycle()
    val playbackError by viewModel.playbackError.collectAsStateWithLifecycle()
    val userProfile by viewModel.userProfile.collectAsStateWithLifecycle()
    val isOffline by viewModel.isOffline.collectAsStateWithLifecycle()
    val partyInviteCode by viewModel.partyInviteCode.collectAsStateWithLifecycle()
    val isPartyConnected by viewModel.isPartyConnected.collectAsStateWithLifecycle()
    val onboardingCompleted by viewModel.onboardingCompleted.collectAsStateWithLifecycle()
    LaunchedEffect(partyInviteCode, onboardingCompleted) {
        if (onboardingCompleted == true && partyInviteCode != null) {
            navController.navigate(StaveRoutes.PARTY) {
                launchSingleTop = true
            }
            viewModel.consumePartyInvite()
        }
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { }

    LaunchedEffect(isPlaying, onboardingCompleted) {
        if (isPlaying && onboardingCompleted == true && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val permissionPrefs = context.getSharedPreferences("stave_prefs", android.content.Context.MODE_PRIVATE)
            val alreadyAsked = permissionPrefs.getBoolean("notification_permission_asked", false)
            if (!alreadyAsked && ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                permissionPrefs.edit().putBoolean("notification_permission_asked", true).apply()
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val sessionState by viewModel.sessionState.collectAsStateWithLifecycle()
    val isActivated by viewModel.isActivated.collectAsStateWithLifecycle()
    val authUser by viewModel.authUser.collectAsStateWithLifecycle()
    val isProUser by viewModel.isProUser.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.checkActivation(context)
        viewModel.initAuth(context)
    }

    when (val state = sessionState) {
        is com.stavemusic.player.account.SessionState.Loading -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(StaveTheme.colors.background),
                contentAlignment = Alignment.Center
            ) {
                androidx.compose.material3.CircularProgressIndicator(color = StaveTheme.colors.accentPrimary)
            }
            return
        }
        is com.stavemusic.player.account.SessionState.Unauthenticated,
        is com.stavemusic.player.account.SessionState.SessionExpired -> {
            // Standalone 100% locale: inizializza profilo locale automatico se non presente
            LaunchedEffect(state) {
                viewModel.initAuth(context)
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(StaveTheme.colors.background),
                contentAlignment = Alignment.Center
            ) {
                androidx.compose.material3.CircularProgressIndicator(color = StaveTheme.colors.accentPrimary)
            }
            return
        }
        is com.stavemusic.player.account.SessionState.Authenticated -> {
            if (!state.onboardingCompleted) {
                val onboardingArtists by viewModel.onboardingArtists.collectAsStateWithLifecycle()
                val onboardingSearchResults by viewModel.onboardingSearchResults.collectAsStateWithLifecycle()
                val isOnboardingSearching by viewModel.isOnboardingSearching.collectAsStateWithLifecycle()
                val playlistImportState by viewModel.playlistImportState.collectAsStateWithLifecycle()
                OnboardingScreen(
                    artists = onboardingArtists,
                    searchResults = onboardingSearchResults,
                    isSearching = isOnboardingSearching,
                    importState = playlistImportState,
                    onLoadArtists = viewModel::loadOnboardingArtists,
                    onSearchArtists = viewModel::searchOnboardingArtists,
                    onImportCsv = { viewModel.importPlaylistFile(context.applicationContext, it) },
                    onAnalyzeUrl = { viewModel.analyzePlaylistUrl(it) },
                    onConfirmImportUrl = { viewModel.confirmImportPlaylist(it) },
                    onClearUrlPreview = { viewModel.clearUrlPreview() },
                    onComplete = viewModel::completeOnboarding
                )
                return
            }
        }
    }


    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var trackToAddToPlaylist by remember { mutableStateOf<Track?>(null) }
    var tracksToAddToPlaylist by remember { mutableStateOf<List<Track>>(emptyList()) }

    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    var previousOfflineState by remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(isOffline, onboardingCompleted) {
        if (onboardingCompleted != true) return@LaunchedEffect

        val previous = previousOfflineState
        previousOfflineState = isOffline
        if (isOffline) {
            if (previous != true) {
                snackbarHostState.showSnackbar(
                    "Nessuna connessione internet. Sono disponibili i brani scaricati e i file locali."
                )
            }
        } else if (previous == true) {
            snackbarHostState.showSnackbar("Connessione internet ripristinata.")
        }
    }

    LaunchedEffect(isOffline, currentRoute, onboardingCompleted) {
        if (onboardingCompleted == true && isOffline &&
            (currentRoute == "home" || currentRoute == "search")
        ) {
            navController.navigate("library") {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    LaunchedEffect(playbackError) {
        val msg = playbackError
        if (!msg.isNullOrEmpty()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearPlaybackError()
        }
    }

    val isFullModalRoute = isFullModalRoute(currentRoute)
    val edgeToEdgeTop = usesEdgeToEdgeHeroTopInset(currentRoute)
    val showBottomBar = currentRoute in listOf("home", "search", "library", "liked_songs")
    val widthSizeClass = rememberWindowWidthSizeClass()
    val isCompact = widthSizeClass == WindowWidthSizeClass.Compact

    val isProEntitled = remember(context, isActivated, authUser?.account_tier) {
        com.stavemusic.player.account.Entitlements.isProEntitled(context, isActivated)
    }

    val effectiveUserProfile = remember(userProfile, authUser, isProEntitled) {
        val cloudName = authUser?.display_name?.ifBlank { null } ?: authUser?.username?.ifBlank { null }
        val cloudAvatar = authUser?.avatar_url?.ifBlank { null }
        val currentPlan = if (isProEntitled) "Stave Pro" else "Stave Free"
        userProfile.copy(
            name = cloudName ?: userProfile.name.ifBlank { "Utente Stave" },
            avatarUrl = cloudAvatar ?: userProfile.avatarUrl,
            plan = currentPlan
        )
    }

    // MiniPlayer is 64dp glass container (44dp artwork + 20dp padding) + 12dp outer vertical padding = 76dp
    val miniPlayerHeight = if (currentTrack != null) 76.dp else 0.dp
    val isPartyActive = isPartyConnected && currentRoute != StaveRoutes.PARTY
    // PartyFloatingBar is 48dp pill + 8dp outer vertical padding = 56dp
    val partyBarHeight = if (isPartyActive) 56.dp else 0.dp
    val navBarsBottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val imeBottomInset = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    val navBarHeight = (if (isCompact && showBottomBar) 80.dp else 0.dp) + navBarsBottomInset
    val scaffoldSnackbarBaseInset = if (isCompact && showBottomBar) navBarHeight else navBarsBottomInset
    // 6dp bottom padding on Column + 6dp breathing room above controls
    val controlsSpacing = if (currentTrack != null || isPartyActive) (BOTTOM_CONTROLS_HALF_GAP_DP * 2f).dp else 0.dp

    // Fornisce il target discreto per evitare ricomposizioni a 120Hz su tutte le liste durante le transizioni del MiniPlayer.
    val bottomControlsPadding = computeBottomControlsPaddingDp(
        isCompact = isCompact,
        showBottomBar = showBottomBar,
        hasTrack = currentTrack != null,
        navBarsBottomInsetDp = navBarsBottomInset.value,
        isPartyActive = isPartyActive
    ).dp

    CompositionLocalProvider(LocalBottomControlsPadding provides bottomControlsPadding) {
    Scaffold(
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(
                    bottom = computeEffectiveSnackbarExtraBottomDp(
                        hasTrack = currentTrack != null,
                        miniPlayerHeightDp = miniPlayerHeight.value,
                        scaffoldBaseBottomInsetDp = scaffoldSnackbarBaseInset.value,
                        imeBottomInsetDp = imeBottomInset.value,
                        partyBarHeightDp = partyBarHeight.value
                    ).dp
                )
            )
        },
        bottomBar = {
            if (isCompact && showBottomBar) {
                BottomNavigationBar(
                    currentRoute = currentRoute,
                    onNavigate = { route ->
                        if (isOffline && (route == "home" || route == "search")) {
                            coroutineScope.launch {
                                snackbarHostState.showSnackbar("Modalità offline attiva: è disponibile solo la Libreria con i brani scaricati.")
                            }
                        } else {
                            navController.navigate(route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    }
                )
            }
        }
    ) { innerPadding ->

        Row(modifier = Modifier.fillMaxSize()) {
            if (!isCompact && !isFullModalRoute) {
                StaveNavigationRail(
                    currentRoute = currentRoute,
                    onNavigate = { route ->
                        if (isOffline && (route == "home" || route == "search")) {
                            coroutineScope.launch {
                                snackbarHostState.showSnackbar("Modalità offline attiva: è disponibile solo la Libreria con i brani scaricati.")
                            }
                        } else {
                            navController.navigate(route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    },
                    userProfileName = effectiveUserProfile.name,
                    userAvatarUrl = effectiveUserProfile.avatarUrl,
                    isProUser = isProEntitled
                )
            }

            val layoutDirection = LocalLayoutDirection.current
            val appliedContentPadding = PaddingValues(
                top = if (edgeToEdgeTop) 0.dp else innerPadding.calculateTopPadding(),
                start = innerPadding.calculateStartPadding(layoutDirection),
                end = innerPadding.calculateEndPadding(layoutDirection),
                bottom = 0.dp
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .weight(1f)
                    .padding(appliedContentPadding)
                    .consumeWindowInsets(appliedContentPadding)
            ) {

            StaveNavHost(
                navController = navController,
                viewModel = viewModel,
                settingsViewModel = settingsViewModel,
                currentTrack = currentTrack,
                isPlaying = isPlaying,
                isShuffle = isShuffle,
                isRepeat = isRepeat,
                userProfile = effectiveUserProfile,
                isOffline = isOffline,
                queue = queue,
                showCreatePlaylistDialog = showCreatePlaylistDialog,
                onShowCreatePlaylistDialog = { showCreatePlaylistDialog = it },
                trackToAddToPlaylist = trackToAddToPlaylist,
                onTrackToAddToPlaylist = { trackToAddToPlaylist = it },
                onAddTracksToPlaylist = { tracks -> tracksToAddToPlaylist = tracks },
                snackbarHostState = snackbarHostState,
                coroutineScope = coroutineScope,
                onImportLocalAudio = { localAudioPicker.launch(arrayOf("audio/*")) },
                onChangeCover = { playlistId ->
                    playlistCoverTargetId = playlistId
                    playlistCoverPicker.launch("image/*")
                },
            )

            // MiniPlayer Sticky Banner
            var lastMiniPlayerTrack by remember { mutableStateOf(currentTrack) }
            LaunchedEffect(currentTrack) {
                if (currentTrack != null) {
                    lastMiniPlayerTrack = currentTrack
                }
            }
            val displayedMiniPlayerTrack = currentTrack ?: lastMiniPlayerTrack
            if (!isFullModalRoute) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = navBarHeight + BOTTOM_CONTROLS_HALF_GAP_DP.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = isPartyActive,
                        enter = slideInVertically(initialOffsetY = { it }),
                        exit = slideOutVertically(targetOffsetY = { it })
                    ) {
                        val partyState by viewModel.partyState.collectAsStateWithLifecycle()
                        PartyFloatingBar(
                            partyState = partyState,
                            onClick = {
                                navController.navigate(StaveRoutes.PARTY) {
                                    launchSingleTop = true
                                }
                            },
                            onLeaveClick = { viewModel.leaveParty() }
                        )
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = currentTrack != null && displayedMiniPlayerTrack != null,
                        enter = slideInVertically(initialOffsetY = { it }),
                        exit = slideOutVertically(targetOffsetY = { it })
                    ) {
                        displayedMiniPlayerTrack?.let { track ->
                            val likedTrackIds by viewModel.likedTrackIds.collectAsStateWithLifecycle()
                            val downloadedTrackIds by viewModel.downloadedTrackIds.collectAsStateWithLifecycle()
                            MiniPlayer(
                                track = track,
                                isPlaying = isPlaying,
                                isBuffering = isBuffering,
                                progressFlow = viewModel.playbackProgress,
                                isLiked = likedTrackIds.contains(track.id),
                                isDownloaded = downloadedTrackIds.contains(track.id),
                                onOptionRemoveDownload = { viewModel.removeDownload(track.id) },
                                onPlayerClick = {
                                    if (currentTrack != null) {
                                        navController.navigate("player") {
                                            launchSingleTop = true
                                        }
                                    }
                                },
                                onPlayPauseClick = {
                                    if (currentTrack != null) viewModel.togglePlayPause()
                                },
                                onLikeClick = { viewModel.toggleLike(track) },
                                onPrevClick = {
                                    if (currentTrack != null) viewModel.playPreviousTrack()
                                },
                                onNextClick = {
                                    if (currentTrack != null) viewModel.playNextTrack()
                                },
                                onOptionAddToPlaylist = { trackToAddToPlaylist = track },
                                onOptionAddToQueue = { viewModel.addTrackToQueue(track) },
                                isPartyConnected = isPartyConnected,
                                onOptionAddToPartyQueue = { viewModel.addTrackToParty(track) },
                                onOptionViewAlbum = {
                                    val activeTrack = viewModel.currentTrack.value ?: track
                                    viewModel.openAlbumForTrack(activeTrack) { albumId ->
                                        navController.navigate(com.stavemusic.player.ui.navigation.StaveRoutes.albumDetail(albumId))
                                    }
                                }
                            )
                        }
                    }
                }
            }

            // Dialogs
            if (showCreatePlaylistDialog) {
                CreatePlaylistDialog(
                    onDismiss = { showCreatePlaylistDialog = false },
                    onCreate = { title, desc, isPublic ->
                        viewModel.createPlaylist(title, desc, isPublic)
                        showCreatePlaylistDialog = false
                    }
                )
            }

            trackToAddToPlaylist?.let { track ->
                val userPlaylists by viewModel.userPlaylists.collectAsStateWithLifecycle()
                val isBatch = tracksToAddToPlaylist.isNotEmpty()
                val batchTracks = tracksToAddToPlaylist
                AddToPlaylistDialog(
                    track = track,
                    playlists = userPlaylists,
                    onDismiss = {
                        trackToAddToPlaylist = null
                        tracksToAddToPlaylist = emptyList()
                    },
                    onSelectPlaylist = { playlistId ->
                        if (isBatch) {
                            viewModel.addTracksToPlaylist(playlistId, batchTracks)
                        } else {
                            viewModel.addTrackToPlaylist(playlistId, track)
                        }
                        trackToAddToPlaylist = null
                        tracksToAddToPlaylist = emptyList()
                    },
                    onCreateNewPlaylistClick = {
                        trackToAddToPlaylist = null
                        tracksToAddToPlaylist = emptyList()
                        showCreatePlaylistDialog = true
                    },
                    onAddToQueueClick = {
                        viewModel.addTrackToQueue(track)
                        trackToAddToPlaylist = null
                    },
                    isPartyConnected = isPartyConnected,
                    onAddToPartyQueueClick = {
                        viewModel.addTrackToParty(track)
                        trackToAddToPlaylist = null
                    }
                )
            }

            if (BuildConfig.ENABLE_SELF_UPDATE) {
                pendingUpdateInfo?.let { updateInfo ->
                    com.stavemusic.player.ui.components.AppUpdateDialog(
                        updateInfo = updateInfo,
                        onDismiss = { pendingUpdateInfo = null }
                    )
                }
            }
        }
    }
}
}
}
