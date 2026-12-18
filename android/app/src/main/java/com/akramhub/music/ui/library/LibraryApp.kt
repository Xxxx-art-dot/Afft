package com.akramhub.music.ui.library

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.akramhub.music.R
import com.akramhub.music.playback.PlaybackState
import com.akramhub.music.ui.HomeScreen
import com.akramhub.music.ui.HomeUiState
import com.akramhub.music.ui.common.CoverArtViewModel
import com.akramhub.music.ui.common.LocalCoverArtUrlResolver
import com.akramhub.music.ui.player.LyricsEditorActions
import com.akramhub.music.ui.player.LyricsViewModel
import com.akramhub.music.ui.player.MiniPlayerBar
import com.akramhub.music.ui.player.NowPlayingScreen

private data class TopLevelTab(val route: String, val labelRes: Int, val icon: ImageVector)

private val topLevelTabs = listOf(
    TopLevelTab(LibraryRoutes.ARTISTS, R.string.library_tab_artists, Icons.Filled.Person),
    TopLevelTab(LibraryRoutes.ALBUMS, R.string.library_tab_albums, Icons.AutoMirrored.Filled.List),
    TopLevelTab(LibraryRoutes.SEARCH, R.string.library_tab_search, Icons.Filled.Search)
)

@Composable
fun LibraryApp(
    homeState: HomeUiState,
    playbackState: PlaybackState,
    onSignOut: () -> Unit,
    onTrackSelected: OnTrackSelected,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
    onReadPlaybackPositionMs: () -> Long = { playbackState.positionMs },
    coverArtViewModel: CoverArtViewModel = hiltViewModel()
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val isNowPlaying = currentDestination?.route == LibraryRoutes.NOW_PLAYING
    val showBottomBar = topLevelTabs.any { tab ->
        currentDestination?.hierarchy?.any { it.route == tab.route } == true
    }
    val showMiniPlayer = playbackState.isActive && !isNowPlaying
    val handleTrackSelected = rememberTrackSelectionWithNotificationPrompt(onTrackSelected)

    CompositionLocalProvider(LocalCoverArtUrlResolver provides coverArtViewModel.resolver) {
        Scaffold(
            modifier = modifier,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (showMiniPlayer || showBottomBar) {
                    Column {
                        if (showMiniPlayer) {
                            MiniPlayerBar(
                                state = playbackState,
                                onOpenNowPlaying = {
                                    navController.navigate(LibraryRoutes.NOW_PLAYING) {
                                        launchSingleTop = true
                                    }
                                },
                                onTogglePlayPause = onTogglePlayPause,
                                onSkipNext = onSkipNext,
                                includeNavigationBarPadding = !showBottomBar
                            )
                        }
                        if (showBottomBar) {
                            LibraryNavigationBar(
                                currentDestination = currentDestination,
                                onSelectTab = { navController.navigateToTab(it) }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            LibraryNavHost(
                navController = navController,
                homeState = homeState,
                playbackState = playbackState,
                onSignOut = onSignOut,
                onTrackSelected = handleTrackSelected,
                onTogglePlayPause = onTogglePlayPause,
                onSkipNext = onSkipNext,
                onSkipPrevious = onSkipPrevious,
                onSeekTo = onSeekTo,
                onReadPlaybackPositionMs = onReadPlaybackPositionMs,
                modifier = Modifier
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
            )
        }
    }
}

@Composable
private fun rememberTrackSelectionWithNotificationPrompt(
    onTrackSelected: OnTrackSelected
): OnTrackSelected {
    val context = LocalContext.current
    var prompted by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {}
    return { song, queue ->
        if (!prompted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            prompted = true
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        onTrackSelected(song, queue)
    }
}

@Composable
private fun LibraryNavigationBar(
    currentDestination: NavDestination?,
    onSelectTab: (String) -> Unit
) {
    NavigationBar {
        topLevelTabs.forEach { tab ->
            val selected = currentDestination?.hierarchy?.any { it.route == tab.route } == true
            NavigationBarItem(
                selected = selected,
                onClick = { onSelectTab(tab.route) },
                icon = { Icon(imageVector = tab.icon, contentDescription = null) },
                label = { Text(text = stringResource(tab.labelRes)) }
            )
        }
    }
}

@Composable
private fun LibraryNavHost(
    navController: NavHostController,
    homeState: HomeUiState,
    playbackState: PlaybackState,
    onSignOut: () -> Unit,
    onTrackSelected: OnTrackSelected,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onReadPlaybackPositionMs: () -> Long,
    modifier: Modifier = Modifier
) {
    val openAccount: () -> Unit = {
        navController.navigate(LibraryRoutes.ACCOUNT) { launchSingleTop = true }
    }
    NavHost(
        navController = navController,
        startDestination = LibraryRoutes.ARTISTS,
        modifier = modifier
    ) {
        composable(LibraryRoutes.ARTISTS) {
            ArtistsScreen(
                onArtistClick = { navController.navigate(LibraryRoutes.artistDetail(it.id)) },
                onOpenAccount = openAccount
            )
        }
        composable(LibraryRoutes.ALBUMS) {
            AlbumsScreen(
                onAlbumClick = { navController.navigate(LibraryRoutes.albumDetail(it.id)) },
                onOpenAccount = openAccount
            )
        }
        composable(LibraryRoutes.SEARCH) {
            SearchScreen(
                onArtistClick = { navController.navigate(LibraryRoutes.artistDetail(it.id)) },
                onAlbumClick = { navController.navigate(LibraryRoutes.albumDetail(it.id)) },
                onTrackSelected = onTrackSelected,
                onOpenAccount = openAccount
            )
        }
        composable(
            route = LibraryRoutes.ARTIST_DETAIL,
            arguments = listOf(
                navArgument(LibraryRoutes.ARG_ARTIST_ID) { type = NavType.StringType }
            )
        ) {
            ArtistDetailScreen(
                onBack = { navController.popBackStack() },
                onAlbumClick = { navController.navigate(LibraryRoutes.albumDetail(it.id)) }
            )
        }
        composable(
            route = LibraryRoutes.ALBUM_DETAIL,
            arguments = listOf(
                navArgument(LibraryRoutes.ARG_ALBUM_ID) { type = NavType.StringType }
            )
        ) {
            AlbumDetailScreen(
                onBack = { navController.popBackStack() },
                onTrackSelected = onTrackSelected
            )
        }
        composable(LibraryRoutes.ACCOUNT) {
            HomeScreen(
                state = homeState,
                onSignOut = onSignOut,
                onNavigateBack = { navController.popBackStack() }
            )
        }
        composable(LibraryRoutes.NOW_PLAYING) {
            val lyricsViewModel: LyricsViewModel = hiltViewModel()
            val lyricsState by lyricsViewModel.state.collectAsStateWithLifecycle()
            val editorState by lyricsViewModel.editorState.collectAsStateWithLifecycle()
            val editorActions = remember(lyricsViewModel) {
                LyricsEditorActions(
                    onOpen = lyricsViewModel::openEditor,
                    onTextChange = lyricsViewModel::updateEditorText,
                    onStartSync = lyricsViewModel::startTapToSync,
                    onOpenPlainPreview = lyricsViewModel::openPlainPreview,
                    onSelectLine = lyricsViewModel::selectSyncLine,
                    onStampLine = lyricsViewModel::stampNextLine,
                    onUndoStamp = lyricsViewModel::undoLastStamp,
                    onNudgeLine = lyricsViewModel::nudgeLine,
                    onResetStamps = lyricsViewModel::resetStamps,
                    onOpenSyncPreview = lyricsViewModel::openSyncPreview,
                    onStepBack = lyricsViewModel::stepBackInEditor,
                    onRequestClose = lyricsViewModel::requestCloseEditor,
                    onCancelDiscard = lyricsViewModel::cancelDiscardEditor,
                    onConfirmDiscard = lyricsViewModel::confirmDiscardEditor,
                    onSave = lyricsViewModel::saveEditorLyrics,
                    onConfirmDowngrade = lyricsViewModel::confirmDowngradeAndSave,
                    onDismissDowngrade = lyricsViewModel::dismissDowngradePrompt
                )
            }
            NowPlayingScreen(
                state = playbackState,
                lyricsState = lyricsState,
                onNavigateBack = { navController.popBackStack() },
                onTogglePlayPause = onTogglePlayPause,
                onSkipNext = onSkipNext,
                onSkipPrevious = onSkipPrevious,
                onSeekTo = onSeekTo,
                onLoadLyrics = lyricsViewModel::loadLyrics,
                onRetryLyrics = lyricsViewModel::retry,
                onFetchLyrics = lyricsViewModel::fetchLyrics,
                editorState = editorState,
                editorActions = editorActions,
                onReadPlaybackPositionMs = onReadPlaybackPositionMs
            )
        }
    }
}

private fun NavHostController.navigateToTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
