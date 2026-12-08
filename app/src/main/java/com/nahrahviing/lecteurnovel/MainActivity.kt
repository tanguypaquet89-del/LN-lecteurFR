package com.nahrahviing.lecteurnovel

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.nahrahviing.lecteurnovel.ui.screens.browser.BrowserScreen
import com.nahrahviing.lecteurnovel.ui.screens.library.LibraryScreen
import com.nahrahviing.lecteurnovel.ui.screens.profile.ProfileScreen
import com.nahrahviing.lecteurnovel.ui.screens.reader.ReaderScreen
import com.nahrahviing.lecteurnovel.ui.screens.settings.SettingsScreen
import com.nahrahviing.lecteurnovel.ui.theme.ChiReadsTheme
import com.nahrahviing.lecteurnovel.ui.viewmodel.BrowserViewModel
import com.nahrahviing.lecteurnovel.ui.viewmodel.LibraryViewModel
import com.nahrahviing.lecteurnovel.ui.viewmodel.ReaderViewModel
import com.nahrahviing.lecteurnovel.ui.viewmodel.SettingsViewModel
import dagger.hilt.android.AndroidEntryPoint

const val ROUTE_BROWSER = "browser"
const val ROUTE_LIBRARY = "library"
const val ROUTE_READER = "reader"
const val ROUTE_PROFILE = "profile"
const val ROUTE_SETTINGS = "settings"

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ChiReadsTheme {
                MainApp()
            }
        }
    }
}

private fun navigateToTab(navController: NavHostController, route: String) {
    navController.navigate(route) {
        popUpTo(navController.graph.findStartDestination().id) {
            saveState = true
        }
        launchSingleTop = true
        restoreState = true
    }
}

@Composable
fun MainApp() {
    val context = LocalContext.current
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val permissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { /* permission handled */ }

        LaunchedEffect(Unit) {
            if (ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: ROUTE_BROWSER

    val browserViewModel: BrowserViewModel = hiltViewModel()
    val libraryViewModel: LibraryViewModel = hiltViewModel()
    val readerViewModel: ReaderViewModel = hiltViewModel()
    val settingsViewModel: SettingsViewModel = hiltViewModel()

    val browserLabel = stringResource(R.string.nav_browser)
    val libraryLabel = stringResource(R.string.nav_library)
    val profileLabel = stringResource(R.string.nav_profile)
    val settingsLabel = stringResource(R.string.nav_settings)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isLandscape = maxWidth > maxHeight
        val useNavigationRail = isLandscape && maxWidth >= 840.dp

        if (useNavigationRail) {
            Row(modifier = Modifier.fillMaxSize()) {
                if (currentRoute != ROUTE_READER) {
                    NavigationRail(
                        modifier = Modifier
                            .fillMaxHeight()
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)
                            ),
                        containerColor = MaterialTheme.colorScheme.surface,
                        header = {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .statusBarsPadding()
                                    .padding(top = 12.dp, bottom = 16.dp)
                            ) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Default.Book,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }
                            }
                        }
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxHeight()
                                .padding(vertical = 16.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            NavigationRailItem(
                                modifier = Modifier.testTag("nav_browser"),
                                selected = currentRoute == ROUTE_BROWSER,
                                onClick = { navigateToTab(navController, ROUTE_BROWSER) },
                                icon = { Icon(Icons.Default.Language, contentDescription = browserLabel) },
                                label = { Text(browserLabel) },
                                alwaysShowLabel = true
                            )
                            Spacer(modifier = Modifier.height(20.dp))
                            NavigationRailItem(
                                modifier = Modifier.testTag("nav_library"),
                                selected = currentRoute == ROUTE_LIBRARY,
                                onClick = { navigateToTab(navController, ROUTE_LIBRARY) },
                                icon = { Icon(Icons.Default.Book, contentDescription = libraryLabel) },
                                label = { Text(libraryLabel) },
                                alwaysShowLabel = true
                            )
                            Spacer(modifier = Modifier.height(20.dp))
                            NavigationRailItem(
                                modifier = Modifier.testTag("nav_profile"),
                                selected = currentRoute == ROUTE_PROFILE,
                                onClick = { navigateToTab(navController, ROUTE_PROFILE) },
                                icon = { Icon(Icons.Default.Person, contentDescription = profileLabel) },
                                label = { Text(profileLabel) },
                                alwaysShowLabel = true
                            )
                            Spacer(modifier = Modifier.height(20.dp))
                            NavigationRailItem(
                                modifier = Modifier.testTag("nav_settings"),
                                selected = currentRoute == ROUTE_SETTINGS,
                                onClick = { navigateToTab(navController, ROUTE_SETTINGS) },
                                icon = { Icon(Icons.Default.Settings, contentDescription = settingsLabel) },
                                label = { Text(settingsLabel) },
                                alwaysShowLabel = true
                            )
                        }
                    }
                }

                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    AppNavHost(
                        navController = navController,
                        browserViewModel = browserViewModel,
                        libraryViewModel = libraryViewModel,
                        readerViewModel = readerViewModel,
                        settingsViewModel = settingsViewModel
                    )
                }
            }
        } else {
            Scaffold(
                bottomBar = {
                    if (currentRoute != ROUTE_READER) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            tonalElevation = 4.dp
                        ) {
                            NavigationBarItem(
                                modifier = Modifier.testTag("nav_browser"),
                                selected = currentRoute == ROUTE_BROWSER,
                                onClick = { navigateToTab(navController, ROUTE_BROWSER) },
                                icon = { Icon(Icons.Default.Language, contentDescription = browserLabel) },
                                label = { Text(browserLabel) }
                            )
                            NavigationBarItem(
                                modifier = Modifier.testTag("nav_library"),
                                selected = currentRoute == ROUTE_LIBRARY,
                                onClick = { navigateToTab(navController, ROUTE_LIBRARY) },
                                icon = { Icon(Icons.Default.Book, contentDescription = libraryLabel) },
                                label = { Text(libraryLabel) }
                            )
                            NavigationBarItem(
                                modifier = Modifier.testTag("nav_profile"),
                                selected = currentRoute == ROUTE_PROFILE,
                                onClick = { navigateToTab(navController, ROUTE_PROFILE) },
                                icon = { Icon(Icons.Default.Person, contentDescription = profileLabel) },
                                label = { Text(profileLabel) }
                            )
                            NavigationBarItem(
                                modifier = Modifier.testTag("nav_settings"),
                                selected = currentRoute == ROUTE_SETTINGS,
                                onClick = { navigateToTab(navController, ROUTE_SETTINGS) },
                                icon = { Icon(Icons.Default.Settings, contentDescription = settingsLabel) },
                                label = { Text(settingsLabel) }
                            )
                        }
                    }
                }
            ) { paddingValues ->
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues)
                ) {
                    AppNavHost(
                        navController = navController,
                        browserViewModel = browserViewModel,
                        libraryViewModel = libraryViewModel,
                        readerViewModel = readerViewModel,
                        settingsViewModel = settingsViewModel
                    )
                }
            }
        }
    }
}

@Composable
private fun AppNavHost(
    navController: NavHostController,
    browserViewModel: BrowserViewModel,
    libraryViewModel: LibraryViewModel,
    readerViewModel: ReaderViewModel,
    settingsViewModel: SettingsViewModel
) {
    NavHost(navController = navController, startDestination = ROUTE_BROWSER) {
        composable(ROUTE_BROWSER) {
            BrowserScreen(
                viewModel = browserViewModel,
                onNavigateToLibrary = { navigateToTab(navController, ROUTE_LIBRARY) },
                onOpenReader = { novelUrl, chapterIndex ->
                    readerViewModel.openReader(novelUrl, chapterIndex)
                    navController.navigate(ROUTE_READER)
                }
            )
        }
        composable(ROUTE_LIBRARY) {
            LibraryScreen(
                viewModel = libraryViewModel,
                onNavigateToBrowser = { navigateToTab(navController, ROUTE_BROWSER) },
                onOpenReader = { novel ->
                    readerViewModel.openReader(novel)
                    navController.navigate(ROUTE_READER)
                },
                onNavigateToSettings = { navigateToTab(navController, ROUTE_SETTINGS) }
            )
        }
        composable(ROUTE_READER) {
            ReaderScreen(
                viewModel = readerViewModel,
                onNavigateBack = { navController.popBackStack() },
                onNavigateToSettings = {
                    navController.popBackStack()
                    navigateToTab(navController, ROUTE_SETTINGS)
                }
            )
        }
        composable(ROUTE_PROFILE) {
            ProfileScreen(
                libraryViewModel = libraryViewModel,
                settingsViewModel = settingsViewModel,
                onNavigateToSettings = { navigateToTab(navController, ROUTE_SETTINGS) }
            )
        }
        composable(ROUTE_SETTINGS) {
            SettingsScreen(viewModel = settingsViewModel)
        }
    }
}
