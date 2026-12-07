package com.example.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ai.FirebaseAiPrescriptionService
import com.example.core.AppPreferences
import com.example.core.ArabicStrings
import com.example.core.EnglishStrings
import com.example.core.LocalAppLayoutDirection
import com.example.core.LocalAppStrings
import com.example.core.SettingsDataStore
import com.example.data.PharmaceuticalRepository
import com.example.data.local.AbudRxDatabase
import com.example.data.remote.FirestoreSyncRepository
import com.example.data.remote.PharmaceuticalSearchService
import com.example.scanner.PrescriptionMediaManager
import com.example.ui.components.AbudRxTopBar
import com.example.ui.screens.AboutScreen
import com.example.ui.screens.AiAnalysisScreen
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.BrandAlternativesScreen
import com.example.ui.screens.DrugComparisonScreen
import com.example.ui.screens.DrugConfirmationScreen
import com.example.ui.screens.DrugDetailsScreen
import com.example.ui.screens.DrugInteractionsScreen
import com.example.ui.screens.DrugSearchScreen
import com.example.ui.screens.ExtractedMedicinesScreen
import com.example.ui.screens.GalleryUploadScreen
import com.example.ui.screens.ImageEditorScreen
import com.example.ui.screens.LanguageSelectionScreen
import com.example.ui.screens.MainDashboardScreen
import com.example.ui.screens.OfflineDatabaseScreen
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.PdfImportScreen
import com.example.ui.screens.PrescriptionHistoryScreen
import com.example.ui.screens.PrescriptionScannerScreen
import com.example.ui.screens.SavedMedicinesScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SplashScreen
import com.example.ui.theme.AbudRxTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch

object Routes {
    const val DASHBOARD = "dashboard"
    const val SCANNER = "prescription_scanner"
    const val GALLERY = "gallery_upload"
    const val PDF_IMPORT = "pdf_import"
    const val IMAGE_EDITOR = "image_editor"
    const val AI_ANALYSIS = "ai_analysis"
    const val EXTRACTED_MEDICINES = "extracted_medicines"
    const val DRUG_CONFIRMATION = "drug_confirmation"
    const val DRUG_SEARCH = "drug_search"
    const val DRUG_DETAILS = "drug_details"
    const val BRAND_ALTERNATIVES = "brand_alternatives"
    const val DRUG_COMPARISON = "drug_comparison"
    const val DRUG_INTERACTIONS = "drug_interactions"
    const val HISTORY = "prescription_history"
    const val SAVED_MEDICINES = "saved_medicines"
    const val OFFLINE_DB = "offline_database"
    const val SETTINGS = "settings"
    const val ABOUT = "about"
}

private enum class LaunchStage {
    SPLASH,
    LANGUAGE,
    ONBOARDING,
    READY,
}

@Composable
fun AbudRxRoot() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsStore = remember(context) { SettingsDataStore(context.applicationContext) }
    val prefs by settingsStore.preferencesFlow.collectAsStateWithLifecycle(initialValue = AppPreferences())

    val isArabic = prefs.languageCode == "ar"
    val strings = if (isArabic) ArabicStrings else EnglishStrings
    val layoutDirection = if (isArabic) LayoutDirection.Rtl else LayoutDirection.Ltr

    var launchStage by remember { mutableStateOf(LaunchStage.SPLASH) }
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    CompositionLocalProvider(
        LocalAppStrings provides strings,
        LocalAppLayoutDirection provides layoutDirection,
        LocalLayoutDirection provides layoutDirection,
    ) {
        AbudRxTheme(isArabic = isArabic) {
            when (launchStage) {
                LaunchStage.SPLASH -> {
                    SplashScreen(
                        onSplashFinished = {
                            launchStage = when {
                                !prefs.languageChosen -> LaunchStage.LANGUAGE
                                !prefs.onboardingCompleted -> LaunchStage.ONBOARDING
                                else -> LaunchStage.READY
                            }
                        }
                    )
                }

                LaunchStage.LANGUAGE -> {
                    LanguageSelectionScreen(
                        selectedCode = prefs.languageCode,
                        onSelectLanguage = { code ->
                            scope.launch { settingsStore.setLanguage(code) }
                        },
                        onContinue = {
                            scope.launch {
                                settingsStore.setLanguage(prefs.languageCode)
                                launchStage = if (!prefs.onboardingCompleted) LaunchStage.ONBOARDING else LaunchStage.READY
                            }
                        },
                    )
                }

                LaunchStage.ONBOARDING -> {
                    OnboardingScreen(
                        onFinish = {
                            scope.launch {
                                settingsStore.setOnboardingCompleted(true)
                                launchStage = LaunchStage.READY
                            }
                        }
                    )
                }

                LaunchStage.READY -> {
                    val user = currentUser
                    if (user == null) {
                        AuthScreen(
                            onAuthSuccess = { currentUser = Firebase.auth.currentUser },
                            onToggleLanguage = {
                                val next = if (prefs.languageCode == "ar") "en" else "ar"
                                scope.launch { settingsStore.setLanguage(next) }
                            },
                        )
                    } else {
                        val uid = user.uid
                        key(uid) {
                            AuthenticatedAppShell(
                                currentUserId = uid,
                                onSignedOut = { currentUser = null },
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class BottomNavTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
    val tag: String,
)

@Composable
private fun AuthenticatedAppShell(
    currentUserId: String,
    onSignedOut: () -> Unit,
) {
    val strings = LocalAppStrings.current
    val viewModel: AbudRxViewModel = viewModel(
        key = currentUserId,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val db = AbudRxDatabase.getInstance(app)
                val firestoreSync = FirestoreSyncRepository(app)
                val onlineSearch = PharmaceuticalSearchService()
                val repo = PharmaceuticalRepository(db.abudRxDao(), firestoreSync, onlineSearch)
                val aiService = FirebaseAiPrescriptionService()
                val settingsStore = SettingsDataStore(app)
                val mediaManager = PrescriptionMediaManager(app)
                AbudRxViewModel(
                    repository = repo,
                    aiService = aiService,
                    settingsStore = settingsStore,
                    mediaManager = mediaManager,
                    currentUserId = currentUserId,
                )
            }
        },
    )

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: Routes.DASHBOARD

    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val prescriptions by viewModel.prescriptions.collectAsStateWithLifecycle()
    val allDrugs by viewModel.allDrugs.collectAsStateWithLifecycle()
    val savedDrugs by viewModel.savedDrugs.collectAsStateWithLifecycle()
    val yemenDrugs by viewModel.yemenDrugs.collectAsStateWithLifecycle()
    val cachedSearches by viewModel.cachedSearches.collectAsStateWithLifecycle()
    val stagedPages by viewModel.stagedPages.collectAsStateWithLifecycle()
    val aiState by viewModel.aiState.collectAsStateWithLifecycle()
    val activePrescription by viewModel.activePrescription.collectAsStateWithLifecycle()
    val selectedMedication by viewModel.selectedMedication.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val searchMatchFilter by viewModel.searchMatchFilter.collectAsStateWithLifecycle()
    val searchMatches by viewModel.searchMatches.collectAsStateWithLifecycle()
    val selectedDrug by viewModel.selectedDrug.collectAsStateWithLifecycle()
    val drugProducts by viewModel.drugProducts.collectAsStateWithLifecycle()
    val drugFetchState by viewModel.drugFetchState.collectAsStateWithLifecycle()
    val datasetImportState by viewModel.datasetImportState.collectAsStateWithLifecycle()
    val mediaImportError by viewModel.mediaImportError.collectAsStateWithLifecycle()
    val savedDrugSyncStatus by viewModel.savedDrugSyncStatus.collectAsStateWithLifecycle()
    val compareDrugKeys by viewModel.compareDrugKeys.collectAsStateWithLifecycle()
    val interactionDrugs by viewModel.interactionDrugs.collectAsStateWithLifecycle()
    val interactionResults by viewModel.interactionResults.collectAsStateWithLifecycle()
    val interactionsLoading by viewModel.interactionsLoading.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()

    val tabs = listOf(
        BottomNavTab(Routes.DASHBOARD, strings.navDashboard, Icons.Filled.Dashboard, "nav_dashboard"),
        BottomNavTab(Routes.SCANNER, strings.navScanner, Icons.Filled.CameraAlt, "nav_scanner"),
        BottomNavTab(Routes.DRUG_SEARCH, strings.navSearch, Icons.Filled.Search, "nav_search"),
        BottomNavTab(Routes.HISTORY, strings.navHistory, Icons.Filled.History, "nav_history"),
        BottomNavTab(Routes.SETTINGS, strings.navSettings, Icons.Filled.Settings, "nav_settings"),
    )

    val topLevelRoutes = tabs.map { it.route }.toSet()
    val showBack = currentRoute !in topLevelRoutes

    val screenTitle = when (currentRoute) {
        Routes.DASHBOARD -> strings.appName
        Routes.SCANNER -> strings.scannerTitle
        Routes.GALLERY -> strings.galleryTitle
        Routes.PDF_IMPORT -> strings.pdfTitle
        Routes.IMAGE_EDITOR -> strings.editorTitle
        Routes.AI_ANALYSIS -> strings.aiAnalysisTitle
        Routes.EXTRACTED_MEDICINES -> strings.extractedTitle
        Routes.DRUG_CONFIRMATION -> strings.confirmationTitle
        Routes.DRUG_SEARCH -> strings.drugSearchCta
        Routes.DRUG_DETAILS -> strings.drugDetailsTitle
        Routes.BRAND_ALTERNATIVES -> strings.brandAlternativesTitle
        Routes.DRUG_COMPARISON -> strings.compareDrugsTitle
        Routes.DRUG_INTERACTIONS -> strings.interactionsTitle
        Routes.HISTORY -> strings.historyTitle
        Routes.SAVED_MEDICINES -> strings.savedMedicinesTitle
        Routes.OFFLINE_DB -> strings.offlineDbTitle
        Routes.SETTINGS -> strings.settingsTitle
        Routes.ABOUT -> strings.aboutTitle
        else -> strings.appName
    }

    fun navigateTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Row(modifier = Modifier.fillMaxSize()) {
            if (useRail) {
                NavigationRail {
                    tabs.forEach { tab ->
                        NavigationRailItem(
                            selected = currentRoute == tab.route,
                            onClick = { navigateTab(tab.route) },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                            modifier = Modifier.testTag(tab.tag),
                        )
                    }
                }
            }

            Scaffold(
                modifier = Modifier.weight(1f),
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                topBar = {
                    AbudRxTopBar(
                        title = screenTitle,
                        canNavigateBack = showBack,
                        onNavigateBack = { navController.popBackStack() },
                        onToggleLanguage = {
                            val next = if (prefs.languageCode == "ar") "en" else "ar"
                            viewModel.setLanguage(next)
                        },
                    )
                },
                bottomBar = {
                    if (!useRail && currentRoute in topLevelRoutes) {
                        NavigationBar {
                            tabs.forEach { tab ->
                                NavigationBarItem(
                                    selected = currentRoute == tab.route,
                                    onClick = { navigateTab(tab.route) },
                                    icon = { Icon(tab.icon, contentDescription = tab.label) },
                                    label = { Text(tab.label, maxLines = 1) },
                                    modifier = Modifier.testTag(tab.tag),
                                )
                            }
                        }
                    }
                },
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = Routes.DASHBOARD,
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 840.dp),
                    ) {
                        composable(Routes.DASHBOARD) {
                            MainDashboardScreen(
                                isOnline = isOnline,
                                offlineForced = prefs.offlineModeEnabled,
                                recentPrescriptions = prescriptions,
                                savedDrugsCount = savedDrugs.size,
                                catalogCount = allDrugs.size,
                                onOpenScanner = {
                                    viewModel.clearStagedPages()
                                    navController.navigate(Routes.SCANNER)
                                },
                                onOpenGallery = {
                                    viewModel.clearStagedPages()
                                    navController.navigate(Routes.GALLERY)
                                },
                                onOpenPdf = {
                                    viewModel.clearStagedPages()
                                    navController.navigate(Routes.PDF_IMPORT)
                                },
                                onOpenSearch = { navigateTab(Routes.DRUG_SEARCH) },
                                onOpenInteractions = { navController.navigate(Routes.DRUG_INTERACTIONS) },
                                onOpenCompare = { navController.navigate(Routes.DRUG_COMPARISON) },
                                onOpenSaved = { navController.navigate(Routes.SAVED_MEDICINES) },
                                onOpenOfflineDb = { navController.navigate(Routes.OFFLINE_DB) },
                                onOpenHistory = { navigateTab(Routes.HISTORY) },
                                onOpenAbout = { navController.navigate(Routes.ABOUT) },
                                onSyncNow = { viewModel.triggerManualSync() },
                                onOpenPrescription = { rx ->
                                    viewModel.openPrescription(rx)
                                    navController.navigate(Routes.EXTRACTED_MEDICINES)
                                },
                            )
                        }

                        composable(Routes.SCANNER) {
                            PrescriptionScannerScreen(
                                stagedPages = stagedPages,
                                onCaptureBitmap = { bmp -> viewModel.addCameraCapture(bmp) },
                                onOpenEditor = { navController.navigate(Routes.IMAGE_EDITOR) },
                                onOpenGallery = {
                                    viewModel.clearMediaImportError()
                                    navController.navigate(Routes.GALLERY)
                                },
                                onOpenPdf = {
                                    viewModel.clearMediaImportError()
                                    navController.navigate(Routes.PDF_IMPORT)
                                },
                            )
                        }

                        composable(Routes.GALLERY) {
                            GalleryUploadScreen(
                                stagedPages = stagedPages,
                                importError = mediaImportError,
                                onDismissError = { viewModel.clearMediaImportError() },
                                onPickImages = { uris ->
                                    viewModel.importGalleryImages(uris) {
                                        navController.navigate(Routes.IMAGE_EDITOR)
                                    }
                                },
                                onContinueToEditor = { navController.navigate(Routes.IMAGE_EDITOR) },
                            )
                        }

                        composable(Routes.PDF_IMPORT) {
                            PdfImportScreen(
                                stagedPages = stagedPages,
                                importError = mediaImportError,
                                onDismissError = { viewModel.clearMediaImportError() },
                                onPickPdf = { uri ->
                                    viewModel.importPdfDocument(uri) {
                                        navController.navigate(Routes.IMAGE_EDITOR)
                                    }
                                },
                                onContinueToEditor = { navController.navigate(Routes.IMAGE_EDITOR) },
                            )
                        }

                        composable(Routes.IMAGE_EDITOR) {
                            ImageEditorScreen(
                                stagedPages = stagedPages,
                                onEditPage = { idx, rot, crop, persp, boost ->
                                    viewModel.editStagedPage(idx, rot, crop, persp, boost)
                                },
                                onAnalyzeWithAi = {
                                    viewModel.resetAiState()
                                    navController.navigate(Routes.AI_ANALYSIS)
                                },
                                onOfflineCatalogFallback = { navigateTab(Routes.DRUG_SEARCH) },
                            )
                        }

                        composable(Routes.AI_ANALYSIS) {
                            AiAnalysisScreen(
                                cloudConsentGranted = prefs.cloudConsentGranted,
                                aiState = aiState,
                                onGrantConsentAndRun = {
                                    viewModel.setCloudConsent(true)
                                    viewModel.runAiPrescriptionAnalysis()
                                },
                                onRunAnalysis = { viewModel.runAiPrescriptionAnalysis() },
                                onAnalysisSuccessNavigate = {
                                    navController.navigate(Routes.EXTRACTED_MEDICINES) {
                                        popUpTo(Routes.AI_ANALYSIS) { inclusive = true }
                                    }
                                },
                            )
                        }

                        composable(Routes.EXTRACTED_MEDICINES) {
                            ExtractedMedicinesScreen(
                                prescription = activePrescription,
                                onSelectForConfirmation = { med ->
                                    viewModel.selectMedicationForConfirmation(med)
                                    navController.navigate(Routes.DRUG_CONFIRMATION)
                                },
                                onFetchDrugInfo = { med ->
                                    viewModel.openDrugByQueryOrMedication(med) {
                                        navController.navigate(Routes.DRUG_DETAILS)
                                    }
                                },
                                onCheckInteractions = { meds ->
                                    viewModel.loadPrescriptionIntoInteractions(meds)
                                    navController.navigate(Routes.DRUG_INTERACTIONS)
                                },
                            )
                        }

                        composable(Routes.DRUG_CONFIRMATION) {
                            DrugConfirmationScreen(
                                medication = selectedMedication,
                                prescriptionImagePaths = activePrescription?.processedImagePaths
                                    ?.ifEmpty { activePrescription?.originalImagePaths.orEmpty() }
                                    .orEmpty(),
                                initialNotes = activePrescription?.clinicalNotes.orEmpty(),
                                onConfirmAndSave = { updated, notes ->
                                    viewModel.confirmMedication(updated, notes)
                                },
                                onDone = { navController.popBackStack() },
                            )
                        }

                        composable(Routes.DRUG_SEARCH) {
                            DrugSearchScreen(
                                query = searchQuery,
                                matches = searchMatches,
                                matchFilter = searchMatchFilter,
                                isOnline = isOnline && !prefs.offlineModeEnabled,
                                fetchState = drugFetchState,
                                onQueryChange = { viewModel.updateSearchQuery(it) },
                                onFilterChange = { viewModel.setSearchMatchFilter(it) },
                                onSearchOnline = { viewModel.searchOnlineDrug(it) },
                                onSelectDrug = { drug ->
                                    viewModel.selectDrug(drug)
                                    navController.navigate(Routes.DRUG_DETAILS)
                                },
                            )
                        }

                        composable(Routes.DRUG_DETAILS) {
                            DrugDetailsScreen(
                                drug = selectedDrug,
                                products = drugProducts,
                                fetchState = drugFetchState,
                                savedSyncStatus = savedDrugSyncStatus,
                                isCompared = selectedDrug?.drugKey in compareDrugKeys,
                                onFetchCompleteInfo = { viewModel.fetchCompleteDrugInformation() },
                                onToggleSave = { viewModel.toggleSaveSelectedDrug() },
                                onRetrySavedSync = { viewModel.retrySavedDrugsSync() },
                                onViewBrandAlternatives = { navController.navigate(Routes.BRAND_ALTERNATIVES) },
                                onToggleCompare = {
                                    selectedDrug?.let { viewModel.toggleCompareDrug(it.drugKey) }
                                },
                            )
                        }

                        composable(Routes.BRAND_ALTERNATIVES) {
                            BrandAlternativesScreen(
                                drug = selectedDrug,
                                products = drugProducts,
                            )
                        }

                        composable(Routes.DRUG_COMPARISON) {
                            DrugComparisonScreen(
                                allDrugs = allDrugs,
                                selectedKeys = compareDrugKeys,
                                onToggleDrug = { viewModel.toggleCompareDrug(it) },
                            )
                        }

                        composable(Routes.DRUG_INTERACTIONS) {
                            DrugInteractionsScreen(
                                selectedDrugs = interactionDrugs,
                                results = interactionResults,
                                isLoading = interactionsLoading,
                                catalogDrugs = allDrugs,
                                onAddDrug = { viewModel.addInteractionDrug(it) },
                                onRemoveDrug = { viewModel.removeInteractionDrug(it) },
                                onRunCheck = { viewModel.analyzeInteractions() },
                            )
                        }

                        composable(Routes.HISTORY) {
                            PrescriptionHistoryScreen(
                                prescriptions = prescriptions,
                                onOpenPrescription = { rx ->
                                    viewModel.openPrescription(rx)
                                    navController.navigate(Routes.EXTRACTED_MEDICINES)
                                },
                                onDeletePrescription = { viewModel.deletePrescription(it) },
                            )
                        }

                        composable(Routes.SAVED_MEDICINES) {
                            SavedMedicinesScreen(
                                savedDrugs = savedDrugs,
                                onSelectDrug = { drug ->
                                    viewModel.selectDrug(drug)
                                    navController.navigate(Routes.DRUG_DETAILS)
                                },
                                onRetrySync = { viewModel.retrySavedDrugsSync() },
                            )
                        }

                        composable(Routes.OFFLINE_DB) {
                            val navContext = LocalContext.current
                            OfflineDatabaseScreen(
                                allDrugs = allDrugs,
                                yemenDrugs = yemenDrugs,
                                cachedSearches = cachedSearches,
                                datasetImportState = datasetImportState,
                                onSelectDrug = { drug ->
                                    viewModel.selectDrug(drug)
                                    navController.navigate(Routes.DRUG_DETAILS)
                                },
                                onSyncNow = { viewModel.triggerManualSync() },
                                onImportDatasetUri = { uri ->
                                    viewModel.importOfficialDatasetFromUri(uri, navContext.contentResolver)
                                },
                            )
                        }

                        composable(Routes.SETTINGS) {
                            SettingsScreen(
                                preferences = prefs,
                                onLanguageChange = { viewModel.setLanguage(it) },
                                onCloudConsentChange = { viewModel.setCloudConsent(it) },
                                onRetentionDaysChange = { viewModel.setRetentionDays(it) },
                                onOfflineModeChange = { viewModel.setOfflineMode(it) },
                                onPurgeLocal = { viewModel.deleteAllLocalPrescriptions() },
                                onOpenAbout = { navController.navigate(Routes.ABOUT) },
                                onSignedOut = onSignedOut,
                            )
                        }

                        composable(Routes.ABOUT) {
                            AboutScreen()
                        }
                    }
                }
            }
        }
    }
}
