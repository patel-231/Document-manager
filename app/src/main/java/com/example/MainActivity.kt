package com.example

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.di.AppContainer
import com.example.domain.model.ThemePreference
import com.example.domain.model.UploadSummary
import com.example.ui.components.UploadSummaryDialog
import com.example.ui.navigation.NavRoutes
import com.example.ui.screens.files.FilesScreen
import com.example.ui.screens.files.FilesViewModel
import com.example.ui.screens.home.HomeScreen
import com.example.ui.screens.home.HomeViewModel
import com.example.ui.screens.search.SearchScreen
import com.example.ui.screens.search.SearchViewModel
import com.example.ui.screens.settings.SettingsScreen
import com.example.ui.screens.settings.SettingsViewModel
import com.example.ui.screens.viewer.DocumentViewerScreen
import com.example.ui.screens.viewer.DocumentViewerViewModel
import com.example.ui.theme.DocVaultTheme
import com.example.ui.util.resolveImportRequest
import kotlinx.coroutines.launch

private data class NavDestination(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val topLevelDestinations = listOf(
    NavDestination(
        route = NavRoutes.HOME,
        label = "Home",
        selectedIcon = Icons.Rounded.Home,
        unselectedIcon = Icons.Outlined.Home,
        testTag = "nav_home"
    ),
    NavDestination(
        route = NavRoutes.FILES,
        label = "Files",
        selectedIcon = Icons.Rounded.Folder,
        unselectedIcon = Icons.Outlined.Folder,
        testTag = "nav_files"
    ),
    NavDestination(
        route = NavRoutes.SEARCH,
        label = "Search",
        selectedIcon = Icons.Rounded.Search,
        unselectedIcon = Icons.Outlined.Search,
        testTag = "nav_search"
    ),
    NavDestination(
        route = NavRoutes.SETTINGS,
        label = "Settings",
        selectedIcon = Icons.Rounded.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        testTag = "nav_settings"
    )
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as DocVaultApp).container
        setContent {
            val themePref by container.settingsPreferences.themePreference
                .collectAsStateWithLifecycle(initialValue = ThemePreference.SYSTEM)
            DocVaultTheme(themePreference = themePref) {
                DocVaultRoot(container = container)
            }
        }
    }
}

@Composable
private fun DocVaultRoot(container: AppContainer) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showTopLevelChrome = currentRoute in topLevelDestinations.map { it.route }

    var uploadSummary by remember { mutableStateOf<UploadSummary?>(null) }

    fun handlePickedUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val requests = uris.map { uri -> resolveImportRequest(context, uri) }
            uploadSummary = container.documentRepository.importDocuments(requests)
        }
    }

    val pdfPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> handlePickedUris(uris) }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> handlePickedUris(uris) }

    val mixedPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> handlePickedUris(uris) }

    val onNavigateTab: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 640.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                if (showTopLevelChrome && !useNavigationRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        tonalElevation = 0.dp
                    ) {
                        topLevelDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { onNavigateTab(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label) },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }
            },
            floatingActionButton = {
                if (currentRoute == NavRoutes.FILES) {
                    FloatingActionButton(
                        onClick = { mixedPickerLauncher.launch(arrayOf("application/pdf", "image/*")) },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.testTag("files_upload_fab")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "Upload PDFs or images"
                        )
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (showTopLevelChrome && useNavigationRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.windowInsetsPadding(WindowInsets(0.dp))
                    ) {
                        topLevelDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { onNavigateTab(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label) },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    NavHost(
                        navController = navController,
                        startDestination = NavRoutes.HOME
                    ) {
                        composable(NavRoutes.HOME) {
                            val vm: HomeViewModel = viewModel(
                                factory = HomeViewModel.Factory(container.documentRepository)
                            )
                            HomeScreen(
                                viewModel = vm,
                                onUploadPdfs = { pdfPickerLauncher.launch(arrayOf("application/pdf")) },
                                onUploadImages = { imagePickerLauncher.launch(arrayOf("image/*")) },
                                onSearchClick = { onNavigateTab(NavRoutes.SEARCH) },
                                onViewAllClick = { onNavigateTab(NavRoutes.FILES) },
                                onDocumentClick = { docId ->
                                    navController.navigate(NavRoutes.viewerRoute(docId))
                                }
                            )
                        }

                        composable(NavRoutes.FILES) {
                            val vm: FilesViewModel = viewModel(
                                factory = FilesViewModel.Factory(container.documentRepository)
                            )
                            FilesScreen(
                                viewModel = vm,
                                onUploadAny = {
                                    mixedPickerLauncher.launch(arrayOf("application/pdf", "image/*"))
                                },
                                onDocumentClick = { docId ->
                                    navController.navigate(NavRoutes.viewerRoute(docId))
                                }
                            )
                        }

                        composable(NavRoutes.SEARCH) {
                            val vm: SearchViewModel = viewModel(
                                factory = SearchViewModel.Factory(container.documentRepository)
                            )
                            SearchScreen(
                                viewModel = vm,
                                onResultClick = { docId, page ->
                                    navController.navigate(NavRoutes.viewerRoute(docId, page))
                                }
                            )
                        }

                        composable(NavRoutes.SETTINGS) {
                            val vm: SettingsViewModel = viewModel(
                                factory = SettingsViewModel.Factory(
                                    repository = container.documentRepository,
                                    backupManager = container.backupManager,
                                    preferences = container.settingsPreferences,
                                    processingManager = container.processingManager
                                )
                            )
                            SettingsScreen(viewModel = vm)
                        }

                        composable(
                            route = NavRoutes.VIEWER,
                            arguments = listOf(
                                navArgument(NavRoutes.VIEWER_ARG_ID) { type = NavType.StringType },
                                navArgument(NavRoutes.VIEWER_ARG_PAGE) {
                                    type = NavType.IntType
                                    defaultValue = 1
                                }
                            )
                        ) { entry ->
                            val docId = entry.arguments?.getString(NavRoutes.VIEWER_ARG_ID).orEmpty()
                            val initialPage = entry.arguments?.getInt(NavRoutes.VIEWER_ARG_PAGE) ?: 1
                            val vm: DocumentViewerViewModel = viewModel(
                                key = "viewer_$docId",
                                factory = DocumentViewerViewModel.Factory(
                                    documentId = docId,
                                    repository = container.documentRepository,
                                    storageManager = container.fileStorageManager
                                )
                            )
                            DocumentViewerScreen(
                                viewModel = vm,
                                initialPage = initialPage,
                                onBack = { navController.popBackStack() }
                            )
                        }
                    }
                }
            }
        }
    }

    uploadSummary?.let { summary ->
        UploadSummaryDialog(
            summary = summary,
            onDismiss = { uploadSummary = null }
        )
    }
}
