package com.akramhub.music.ui.library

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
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
import com.akramhub.music.ui.HomeScreen
import com.akramhub.music.ui.HomeUiState
import com.akramhub.music.ui.common.CoverArtViewModel
import com.akramhub.music.ui.common.LocalCoverArtUrlResolver

private data class TopLevelTab(val route: String, val labelRes: Int, val icon: ImageVector)

private val topLevelTabs = listOf(
    TopLevelTab(LibraryRoutes.ARTISTS, R.string.library_tab_artists, Icons.Filled.Person),
    TopLevelTab(LibraryRoutes.ALBUMS, R.string.library_tab_albums, Icons.AutoMirrored.Filled.List),
    TopLevelTab(LibraryRoutes.SEARCH, R.string.library_tab_search, Icons.Filled.Search)
)

@Composable
fun LibraryApp(
    homeState: HomeUiState,
    onSignOut: () -> Unit,
    onTrackSelected: OnTrackSelected,
    modifier: Modifier = Modifier,
    coverArtViewModel: CoverArtViewModel = hiltViewModel()
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val showBottomBar = topLevelTabs.any { tab ->
        currentDestination?.hierarchy?.any { it.route == tab.route } == true
    }

    CompositionLocalProvider(LocalCoverArtUrlResolver provides coverArtViewModel.resolver) {
        Scaffold(
            modifier = modifier,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (showBottomBar) {
                    NavigationBar {
                        topLevelTabs.forEach { tab ->
                            val selected = currentDestination?.hierarchy
                                ?.any { it.route == tab.route } == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navController.navigateToTab(tab.route) },
                                icon = { Icon(imageVector = tab.icon, contentDescription = null) },
                                label = { Text(text = stringResource(tab.labelRes)) }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            LibraryNavHost(
                navController = navController,
                homeState = homeState,
                onSignOut = onSignOut,
                onTrackSelected = onTrackSelected,
                modifier = Modifier
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
            )
        }
    }
}

@Composable
private fun LibraryNavHost(
    navController: NavHostController,
    homeState: HomeUiState,
    onSignOut: () -> Unit,
    onTrackSelected: OnTrackSelected,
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
    }
}

private fun NavHostController.navigateToTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
