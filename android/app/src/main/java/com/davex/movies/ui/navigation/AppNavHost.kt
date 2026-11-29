package com.davex.movies.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChildCare
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.davex.movies.data.AppGraph
import com.davex.movies.ui.auth.AuthScreen
import com.davex.movies.ui.details.DetailsScreen
import com.davex.movies.ui.downloads.DownloadsScreen
import com.davex.movies.ui.home.HomeScreen
import com.davex.movies.ui.language.LocalLanguageCode
import com.davex.movies.ui.language.t
import com.davex.movies.ui.live.LiveScreen
import com.davex.movies.ui.music.MusicFullPlayer
import com.davex.movies.ui.music.MusicScreen
import com.davex.movies.ui.music.NowPlayingBar
import com.davex.movies.ui.profile.ProfileScreen
import com.davex.movies.ui.search.SearchScreen
import com.davex.movies.ui.sections.SectionScreen

/** The website's content families + live surfaces, surfaced from Home. */
enum class AppSection(val key: String, val label: String) {
    KIDS("kids", "Kids"),
    SHORT_TV("short-tv", "ShortTV"),
    DRAMABOX("dramabox", "DramaBox"),
    ADULTS("adults", "Adults"),
    LIVE_TV("live-tv", "Live TV"),
    SPORTS("sports", "Sports & WWE"),
}

private object Routes {
    const val HOME = "home"
    const val SEARCH = "search"
    const val MUSIC = "music"
    const val DOWNLOADS = "downloads"
    const val PROFILE = "profile"
    const val LIVE = "live"
    const val AUTH = "auth"
    const val SECTION = "section/{sectionKey}"
    const val DETAILS = "details/{subjectId}?family={family}"
    fun section(key: String) = "section/$key"
    fun details(subjectId: String, family: String? = null) =
        "details/$subjectId" + if (family != null) "?family=$family" else ""
}

/** Bottom-bar destinations in the website's exact order (MobileNav). */
private data class BottomItem(
    val labelKey: String,
    val icon: ImageVector,
    val route: String,
    val sectionKey: String? = null,
)

private val BOTTOM_ITEMS = listOf(
    BottomItem("Home", Icons.Filled.Home, Routes.HOME),
    BottomItem("Kids", Icons.Filled.ChildCare, Routes.section("kids"), sectionKey = "kids"),
    BottomItem("Short TV", Icons.Filled.Tv, Routes.section("short-tv"), sectionKey = "short-tv"),
    BottomItem("DramaBox", Icons.Filled.Movie, Routes.section("dramabox"), sectionKey = "dramabox"),
    BottomItem("Adults", Icons.Filled.Lock, Routes.section("adults"), sectionKey = "adults"),
    BottomItem("Music", Icons.Filled.MusicNote, Routes.MUSIC),
    BottomItem("Downloads", Icons.Filled.Download, Routes.DOWNLOADS),
    BottomItem("Profile", Icons.Filled.Person, Routes.PROFILE),
)

private val TOP_LEVEL_ROUTES = setOf(
    Routes.HOME, Routes.SEARCH, Routes.MUSIC, Routes.DOWNLOADS, Routes.PROFILE, Routes.LIVE,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNavHost() {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val language by AppGraph.settings.language.collectAsState(initial = "en")
    val snackbarHostState = remember { SnackbarHostState() }
    var showFullPlayer by remember { mutableStateOf(false) }

    val showChrome = currentRoute in TOP_LEVEL_ROUTES || currentRoute == Routes.SECTION

    CompositionLocalProvider(LocalLanguageCode provides language) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                if (showChrome) {
                    TopAppBar(
                        title = {
                            Text(
                                text = "DavexMovies",
                                fontWeight = FontWeight.Bold,
                            )
                        },
                        actions = {
                            if (currentRoute != Routes.SEARCH) {
                                IconButton(
                                    onClick = { navController.navigate(Routes.SEARCH) { launchSingleTop = true } },
                                ) {
                                    Icon(Icons.Filled.Search, contentDescription = "Search")
                                }
                            }
                            IconButton(onClick = { navController.navigate(Routes.LIVE) }) {
                                Icon(Icons.Filled.LiveTv, contentDescription = "Live TV")
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background,
                        ),
                    )
                }
            },
            bottomBar = {
                if (showChrome) {
                    Column {
                        NowPlayingBar(onOpenPlayer = { showFullPlayer = true })
                        DavexBottomBar(
                            navController = navController,
                            currentRoute = currentRoute,
                            currentSectionKey = backStackEntry?.arguments?.getString("sectionKey"),
                            language = language,
                        )
                    }
                }
            },
        ) { padding ->
            NavHost(
                navController = navController,
                startDestination = Routes.HOME,
                modifier = Modifier.padding(padding),
            ) {
                composable(Routes.HOME) {
                    HomeScreen(
                        onItemClick = { item -> navController.navigate(Routes.details(item.id)) },
                        onSectionClick = { section ->
                            when (section) {
                                AppSection.LIVE_TV, AppSection.SPORTS ->
                                    navController.navigate(Routes.LIVE)

                                else -> navController.navigate(Routes.section(section.key))
                            }
                        },
                    )
                }
                composable(Routes.SEARCH) {
                    SearchScreen(
                        onItemClick = { item -> navController.navigate(Routes.details(item.id)) },
                    )
                }
                composable(Routes.MUSIC) {
                    MusicScreen(snackbarHostState = snackbarHostState)
                }
                composable(Routes.DOWNLOADS) {
                    DownloadsScreen(
                        onSignInClick = { navController.navigate(Routes.AUTH) },
                    )
                }
                composable(Routes.PROFILE) {
                    ProfileScreen(
                        onSignInClick = { navController.navigate(Routes.AUTH) },
                    )
                }
                composable(Routes.LIVE) {
                    LiveScreen()
                }
                composable(Routes.AUTH) {
                    AuthScreen(
                        onSignedIn = { navController.popBackStack() },
                    )
                }
                composable(
                    route = Routes.SECTION,
                    arguments = listOf(navArgument("sectionKey") { type = NavType.StringType }),
                ) { entry ->
                    val key = entry.arguments?.getString("sectionKey").orEmpty()
                    val section = AppSection.entries.firstOrNull { it.key == key }
                    SectionScreen(
                        family = key,
                        label = section?.label ?: key,
                        onItemClick = { item, family ->
                            navController.navigate(Routes.details(item.id, family))
                        },
                    )
                }
                composable(
                    route = Routes.DETAILS,
                    arguments = listOf(
                        navArgument("subjectId") { type = NavType.StringType },
                        navArgument("family") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                    ),
                ) { entry ->
                    DetailsScreen(
                        subjectId = entry.arguments?.getString("subjectId").orEmpty(),
                        family = entry.arguments?.getString("family"),
                        onBack = { navController.popBackStack() },
                        onItemClick = { item -> navController.navigate(Routes.details(item.id)) },
                        onSignInClick = { navController.navigate(Routes.AUTH) },
                    )
                }
            }
        }

        if (showFullPlayer) {
            MusicFullPlayer(onClose = { showFullPlayer = false })
        }
    }
}

/**
 * The website's mobile bottom bar, faithfully: card-coloured bar with a
 * top border, horizontally scrollable, 20dp icons over 10sp labels, and
 * the active item as primary text on a primary/10 rounded pill.
 */
@Composable
private fun DavexBottomBar(
    navController: NavHostController,
    currentRoute: String?,
    currentSectionKey: String?,
    language: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.95f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outline),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
            BOTTOM_ITEMS.forEach { item ->
                val selected = if (item.sectionKey != null) {
                    currentRoute == Routes.SECTION && currentSectionKey == item.sectionKey
                } else {
                    currentRoute == item.route
                }
                Column(
                    modifier = Modifier
                        .widthIn(min = 58.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (selected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                            } else {
                                androidx.compose.ui.graphics.Color.Transparent
                            }
                        )
                        .clickable {
                            navController.navigate(item.route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        item.icon,
                        contentDescription = item.labelKey,
                        modifier = Modifier.size(20.dp),
                        tint = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = t(language, item.labelKey),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
