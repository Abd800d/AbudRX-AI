package com.example.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.AiPrescriptionService
import com.example.core.AppPreferences
import com.example.core.AppStrings
import com.example.core.SettingsDataStore
import com.example.core.appStringsForLanguage
import com.example.data.DrugSearchMatch
import com.example.data.PharmaceuticalRepository
import com.example.data.PrescriptionRecordDomain
import com.example.data.PrescriptionSyncReconciler
import com.example.data.SearchMatchFilter
import com.example.data.local.CachedSearchEntity
import com.example.data.local.CommercialProductEntity
import com.example.data.model.CaptureSourceType
import com.example.data.model.DrugInteractionWarning
import com.example.data.model.DrugRecord
import com.example.data.model.ExtractedMedication
import com.example.data.model.MedicationVerificationStatus
import com.example.data.model.PrescriptionVerificationStatus
import com.example.data.model.SourceAttribution
import com.example.data.remote.DrugFetchErrorCode
import com.example.data.remote.OnlineDrugFetchResult
import com.example.scanner.ImportErrorType
import com.example.scanner.MultiPageImportOutcome
import com.example.scanner.PrescriptionMediaManager
import com.example.scanner.ProcessedPrescriptionPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

sealed interface AiAnalysisUiState {
    data object Idle : AiAnalysisUiState
    data class Streaming(val rawChars: Int) : AiAnalysisUiState
    data class Success(val prescriptionId: String, val medications: List<ExtractedMedication>) : AiAnalysisUiState
    data class Error(val message: String) : AiAnalysisUiState
}

sealed interface DrugFetchUiState {
    data object Idle : DrugFetchUiState
    data object Loading : DrugFetchUiState
    data class Success(
        val drug: DrugRecord,
        val sourcesUsed: List<String>,
        val aiSummary: String?,
        val sourceAttributions: List<SourceAttribution> = emptyList(),
        val medlinePlusSummary: String? = null,
    ) : DrugFetchUiState
    data class Error(val message: String) : DrugFetchUiState
}

sealed interface DatasetImportUiState {
    data object Idle : DatasetImportUiState
    data object Importing : DatasetImportUiState
    data class Success(val message: String) : DatasetImportUiState
    data class Error(val message: String) : DatasetImportUiState
}

sealed interface SavedDrugSyncStatus {
    data object Idle : SavedDrugSyncStatus
    data object Synced : SavedDrugSyncStatus
    data object PendingOffline : SavedDrugSyncStatus
    data class Failed(val errorMessage: String) : SavedDrugSyncStatus
}

class AbudRxViewModel(
    private val repository: PharmaceuticalRepository,
    private val aiService: AiPrescriptionService,
    private val settingsStore: SettingsDataStore,
    private val mediaManager: PrescriptionMediaManager,
    val currentUserId: String,
) : ViewModel() {

    companion object {
        private const val TAG = "AbudRxVM"
    }

    val preferences: StateFlow<AppPreferences> = settingsStore.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), AppPreferences())

    val prescriptions: StateFlow<List<PrescriptionRecordDomain>> =
        repository.observePrescriptions(currentUserId)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val allDrugs: StateFlow<List<DrugRecord>> =
        repository.observeAllDrugs(currentUserId)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val savedDrugs: StateFlow<List<DrugRecord>> =
        repository.observeSavedDrugs(currentUserId)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val yemenDrugs: StateFlow<List<DrugRecord>> =
        repository.observeYemenDrugs(currentUserId)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val cachedSearches: StateFlow<List<CachedSearchEntity>> =
        repository.observeCachedSearches()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    private val _stagedPages = MutableStateFlow<List<ProcessedPrescriptionPage>>(emptyList())
    val stagedPages: StateFlow<List<ProcessedPrescriptionPage>> = _stagedPages.asStateFlow()

    private val _stagedSourceType = MutableStateFlow(CaptureSourceType.CAMERA)
    val stagedSourceType: StateFlow<CaptureSourceType> = _stagedSourceType.asStateFlow()

    private val _mediaImportError = MutableStateFlow<String?>(null)
    val mediaImportError: StateFlow<String?> = _mediaImportError.asStateFlow()

    private val _aiState = MutableStateFlow<AiAnalysisUiState>(AiAnalysisUiState.Idle)
    val aiState: StateFlow<AiAnalysisUiState> = _aiState.asStateFlow()

    private val _activePrescription = MutableStateFlow<PrescriptionRecordDomain?>(null)
    val activePrescription: StateFlow<PrescriptionRecordDomain?> = _activePrescription.asStateFlow()

    private val _selectedMedication = MutableStateFlow<ExtractedMedication?>(null)
    val selectedMedication: StateFlow<ExtractedMedication?> = _selectedMedication.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchMatchFilter = MutableStateFlow(SearchMatchFilter.ALL)
    val searchMatchFilter: StateFlow<SearchMatchFilter> = _searchMatchFilter.asStateFlow()

    private val _searchMatches = MutableStateFlow<List<DrugSearchMatch>>(emptyList())
    val searchMatches: StateFlow<List<DrugSearchMatch>> = _searchMatches.asStateFlow()

    private val _searchResults = MutableStateFlow<List<DrugRecord>>(emptyList())
    val searchResults: StateFlow<List<DrugRecord>> = _searchResults.asStateFlow()

    private val _selectedDrug = MutableStateFlow<DrugRecord?>(null)
    val selectedDrug: StateFlow<DrugRecord?> = _selectedDrug.asStateFlow()

    private val _drugProducts = MutableStateFlow<List<CommercialProductEntity>>(emptyList())
    val drugProducts: StateFlow<List<CommercialProductEntity>> = _drugProducts.asStateFlow()

    private val _drugFetchState = MutableStateFlow<DrugFetchUiState>(DrugFetchUiState.Idle)
    val drugFetchState: StateFlow<DrugFetchUiState> = _drugFetchState.asStateFlow()

    private val _datasetImportState = MutableStateFlow<DatasetImportUiState>(DatasetImportUiState.Idle)
    val datasetImportState: StateFlow<DatasetImportUiState> = _datasetImportState.asStateFlow()

    private val _savedDrugSyncStatus = MutableStateFlow<SavedDrugSyncStatus>(SavedDrugSyncStatus.Idle)
    val savedDrugSyncStatus: StateFlow<SavedDrugSyncStatus> = _savedDrugSyncStatus.asStateFlow()

    private val _compareDrugKeys = MutableStateFlow<List<String>>(emptyList())
    val compareDrugKeys: StateFlow<List<String>> = _compareDrugKeys.asStateFlow()

    private val _interactionDrugs = MutableStateFlow<List<String>>(emptyList())
    val interactionDrugs: StateFlow<List<String>> = _interactionDrugs.asStateFlow()

    private val _interactionResults = MutableStateFlow<List<DrugInteractionWarning>>(emptyList())
    val interactionResults: StateFlow<List<DrugInteractionWarning>> = _interactionResults.asStateFlow()

    private val _interactionsLoading = MutableStateFlow(false)
    val interactionsLoading: StateFlow<Boolean> = _interactionsLoading.asStateFlow()

    private val _isOnline = MutableStateFlow(mediaManager.isOnline())
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private fun currentStrings(langCode: String = preferences.value.languageCode): AppStrings =
        appStringsForLanguage(langCode)

    init {
        viewModelScope.launch {
            repository.ensureSeedCatalogLoaded()
            val prefs = settingsStore.preferencesFlow.first()
            repository.applyRetentionPolicy(currentUserId, prefs.retentionDays)
            val initialMatches = repository.searchDrugsMatched("", SearchMatchFilter.ALL, currentUserId)
            _searchMatches.value = initialMatches
            _searchResults.value = initialMatches.map { it.drug }
            if (_isOnline.value && !prefs.offlineModeEnabled) {
                repository.retryPendingPrescriptionDeletions(
                    userId = currentUserId,
                    offlineModeCheck = { settingsStore.preferencesFlow.first().offlineModeEnabled },
                )
                repository.retryPendingSavedDrugs(currentUserId) {
                    settingsStore.preferencesFlow.first().offlineModeEnabled
                }
                repository.syncDownFromCloud(currentUserId, offlineModeEnabled = false)
                val refreshed = repository.searchDrugsMatched(_searchQuery.value, _searchMatchFilter.value, currentUserId)
                _searchMatches.value = refreshed
                _searchResults.value = refreshed.map { it.drug }
            }
        }
    }

    fun refreshNetworkState() {
        _isOnline.value = mediaManager.isOnline()
    }

    fun setLanguage(code: String) {
        viewModelScope.launch { settingsStore.setLanguage(code) }
    }

    fun setCloudConsent(granted: Boolean) {
        viewModelScope.launch { settingsStore.setCloudConsent(granted) }
    }

    fun setRetentionDays(days: Int) {
        viewModelScope.launch {
            settingsStore.setRetentionDays(days)
            repository.applyRetentionPolicy(currentUserId, days)
        }
    }

    fun setOfflineMode(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.setOfflineMode(enabled)
            if (!enabled) {
                refreshNetworkState()
                mediaManager.scheduleBackgroundSync(offlineModeEnabled = false)
                if (_isOnline.value) {
                    repository.retryPendingPrescriptionDeletions(
                        userId = currentUserId,
                        offlineModeCheck = { settingsStore.preferencesFlow.first().offlineModeEnabled },
                    )
                    repository.retryPendingSavedDrugs(currentUserId) {
                        settingsStore.preferencesFlow.first().offlineModeEnabled
                    }
                    repository.syncDownFromCloud(currentUserId, offlineModeEnabled = false)
                }
            }
        }
    }

    fun triggerManualSync() {
        refreshNetworkState()
        viewModelScope.launch {
            val prefs = settingsStore.preferencesFlow.first()
            if (prefs.offlineModeEnabled) {
                // Force Offline Mode strictly blocks background/manual cloud uploads & downloads
                return@launch
            }
            mediaManager.scheduleBackgroundSync(offlineModeEnabled = false)
            if (_isOnline.value) {
                repository.retryPendingPrescriptionDeletions(
                    userId = currentUserId,
                    offlineModeCheck = { settingsStore.preferencesFlow.first().offlineModeEnabled },
                )
                val retryRes = repository.retryPendingSavedDrugs(currentUserId) {
                    settingsStore.preferencesFlow.first().offlineModeEnabled
                }
                val selected = _selectedDrug.value
                if (selected != null) {
                    val updated = repository.getDrugByKey(currentUserId, selected.drugKey)
                    if (updated != null) {
                        _selectedDrug.value = updated
                        _savedDrugSyncStatus.value = when {
                            updated.lastSyncError != null -> SavedDrugSyncStatus.Failed(updated.lastSyncError)
                            updated.cloudSyncPending -> SavedDrugSyncStatus.PendingOffline
                            retryRes.isSuccess -> SavedDrugSyncStatus.Synced
                            else -> SavedDrugSyncStatus.Idle
                        }
                    }
                }
                repository.syncDownFromCloud(currentUserId, offlineModeEnabled = false)
            }
        }
    }

    fun clearMediaImportError() {
        _mediaImportError.value = null
    }

    fun resetAiState() {
        _aiState.value = AiAnalysisUiState.Idle
    }

    fun clearStagedPages() {
        _stagedPages.value = emptyList()
        _mediaImportError.value = null
        _aiState.value = AiAnalysisUiState.Idle
    }

    fun addCameraCapture(bitmap: Bitmap, onReady: () -> Unit = {}) {
        viewModelScope.launch {
            val page = mediaManager.ingestCameraBitmap(bitmap, _stagedPages.value.size)
            _mediaImportError.value = null
            _stagedSourceType.value = CaptureSourceType.CAMERA
            _stagedPages.value = _stagedPages.value + page
            onReady()
        }
    }

    fun importGalleryImages(uris: List<Uri>, onReady: () -> Unit = {}) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val strings = currentStrings()
            try {
                when (val outcome = mediaManager.ingestGalleryUrisDetailed(uris)) {
                    is MultiPageImportOutcome.Success -> {
                        _mediaImportError.value = null
                        _stagedSourceType.value = CaptureSourceType.GALLERY
                        _stagedPages.value = _stagedPages.value + outcome.pages
                        onReady()
                    }
                    is MultiPageImportOutcome.PartialSuccess -> {
                        _stagedSourceType.value = CaptureSourceType.GALLERY
                        _stagedPages.value = _stagedPages.value + outcome.pages
                        val locale = if (strings.isArabic) Locale.forLanguageTag("ar") else Locale.US
                        _mediaImportError.value = String.format(
                            locale,
                            strings.errPartialImageImportTemplate,
                            outcome.failedCount,
                        )
                        onReady()
                    }
                    is MultiPageImportOutcome.Failure -> {
                        Log.w(TAG, "Gallery image import error (${outcome.errorType}): ${outcome.diagnostic}")
                        // Preserve any previously staged valid pages
                        _mediaImportError.value = mapImportErrorToMessage(outcome.errorType, strings)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Gallery image import failed", e)
                _mediaImportError.value = strings.errCorruptImageImport
            }
        }
    }

    fun importPdfDocument(uri: Uri, onReady: () -> Unit = {}) {
        viewModelScope.launch {
            val strings = currentStrings()
            try {
                when (val outcome = mediaManager.ingestPdfUriDetailed(uri)) {
                    is MultiPageImportOutcome.Success -> {
                        _mediaImportError.value = null
                        _stagedSourceType.value = CaptureSourceType.PDF
                        _stagedPages.value = outcome.pages
                        onReady()
                    }
                    is MultiPageImportOutcome.PartialSuccess -> {
                        _mediaImportError.value = null
                        _stagedSourceType.value = CaptureSourceType.PDF
                        _stagedPages.value = outcome.pages
                        onReady()
                    }
                    is MultiPageImportOutcome.Failure -> {
                        Log.w(TAG, "PDF import error (${outcome.errorType}): ${outcome.diagnostic}")
                        // Preserve any previously staged valid pages
                        _mediaImportError.value = mapImportErrorToMessage(outcome.errorType, strings)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "PDF document import failed", e)
                _mediaImportError.value = strings.errPdfRenderFailed
            }
        }
    }

    private fun mapImportErrorToMessage(errorType: ImportErrorType, strings: AppStrings): String =
        when (errorType) {
            ImportErrorType.CORRUPT_IMAGE -> strings.errCorruptImageImport
            ImportErrorType.ENCRYPTED_PDF -> strings.errEncryptedPdfImport
            ImportErrorType.EMPTY_PDF -> strings.errEmptyPdfImport
            ImportErrorType.UNSUPPORTED_FILE -> strings.errUnsupportedImportFile
            ImportErrorType.PDF_RENDER_FAILED -> strings.errPdfRenderFailed
        }

    fun editStagedPage(
        pageIndex: Int,
        rotationDelta: Int = 0,
        toggleCrop: Boolean? = null,
        togglePerspective: Boolean? = null,
        toggleHandwriting: Boolean? = null,
    ) {
        val list = _stagedPages.value
        val target = list.getOrNull(pageIndex) ?: return
        viewModelScope.launch {
            val updated = mediaManager.reprocessPage(
                page = target,
                rotationDegrees = target.rotationDegrees + rotationDelta,
                autoCrop = toggleCrop ?: target.autoCropped,
                perspectiveFix = togglePerspective ?: target.perspectiveCorrected,
                handwritingBoost = toggleHandwriting ?: target.handwritingEnhanced,
            )
            _stagedPages.value = list.toMutableList().apply { set(pageIndex, updated) }
        }
    }

    fun runAiPrescriptionAnalysis() {
        val pages = _stagedPages.value
        val strings = currentStrings()
        if (pages.isEmpty()) {
            _aiState.value = AiAnalysisUiState.Error(strings.errNoPagesStaged)
            return
        }
        viewModelScope.launch {
            refreshNetworkState()
            val prefs = settingsStore.preferencesFlow.first()
            val activeStrings = currentStrings(prefs.languageCode)
            if (!prefs.cloudConsentGranted) {
                _aiState.value = AiAnalysisUiState.Error(activeStrings.errCloudConsentRequired)
                return@launch
            }
            if (!_isOnline.value || prefs.offlineModeEnabled) {
                _aiState.value = AiAnalysisUiState.Error(activeStrings.errOfflineAiUnavailable)
                return@launch
            }

            _aiState.value = AiAnalysisUiState.Streaming(0)
            try {
                val bitmaps = mediaManager.loadBitmapsForAi(pages)
                val result = aiService.analyzePrescriptionImages(
                    pages = bitmaps,
                    preferredLanguage = prefs.languageCode,
                    onStreamProgress = { partial ->
                        _aiState.value = AiAnalysisUiState.Streaming(partial.length)
                    }
                )
                val rxId = "rx_${System.currentTimeMillis()}"
                val anyBlur = pages.any { it.blurResult.isBlurry }
                val title = result.medications.firstOrNull()?.let {
                    it.genericName ?: it.commercialName ?: it.mostLikelyInterpretation
                } ?: "${activeStrings.prescriptionDefaultTitle} (${pages.size}p)"

                val saved = repository.savePrescription(
                    userId = currentUserId,
                    id = rxId,
                    title = title.take(80),
                    sourceType = _stagedSourceType.value,
                    originalImagePaths = pages.map { it.originalPath },
                    processedImagePaths = pages.map { it.processedPath },
                    pageCount = pages.size,
                    languageDetected = result.languageDetected,
                    clinicalNotes = result.clinicalNotes,
                    blurDetected = anyBlur,
                    verificationStatus = PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW,
                    analysisProvider = result.analysisProvider,
                    medications = result.medications,
                    offlineModeEnabled = prefs.offlineModeEnabled,
                ).getOrThrow()

                repository.cachePrescriptionAnalysis("rx_cache_$rxId", result)
                mediaManager.scheduleBackgroundSync(offlineModeEnabled = prefs.offlineModeEnabled)
                _activePrescription.value = saved
                _aiState.value = AiAnalysisUiState.Success(rxId, result.medications)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Prescription AI analysis timed out", e)
                _aiState.value = AiAnalysisUiState.Error(activeStrings.errAiTimeout)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Prescription AI analysis failed", e)
                val msg = if (activeStrings.isArabic) {
                    activeStrings.errAiAnalysisFailed
                } else {
                    e.localizedMessage ?: activeStrings.errAiAnalysisFailed
                }
                _aiState.value = AiAnalysisUiState.Error(msg)
            }
        }
    }

    fun openPrescription(rx: PrescriptionRecordDomain) {
        _activePrescription.value = rx
    }

    fun selectMedicationForConfirmation(med: ExtractedMedication) {
        _selectedMedication.value = med
    }

    fun confirmMedication(
        updatedMed: ExtractedMedication,
        pharmacistNotes: String,
    ) {
        val currentRx = _activePrescription.value ?: return
        viewModelScope.launch {
            val prefs = settingsStore.preferencesFlow.first()
            val previousMed = currentRx.medications.firstOrNull { it.id == updatedMed.id }
            val targetStatus = if (updatedMed.verificationStatus == MedicationVerificationStatus.UNREADABLE) {
                MedicationVerificationStatus.UNREADABLE
            } else {
                MedicationVerificationStatus.PHARMACIST_CONFIRMED
            }
            val confirmedMed = updatedMed.copy(verificationStatus = targetStatus)
            val newMeds = currentRx.medications.map {
                if (it.id == updatedMed.id) confirmedMed else it
            }
            val allConfirmed = newMeds.isNotEmpty() && newMeds.all {
                it.verificationStatus == MedicationVerificationStatus.PHARMACIST_CONFIRMED
            }
            val rxStatus = when {
                allConfirmed -> PrescriptionVerificationStatus.PHARMACIST_CONFIRMED
                newMeds.any { it.verificationStatus == MedicationVerificationStatus.PHARMACIST_CONFIRMED } ->
                    PrescriptionVerificationStatus.PARTIALLY_CONFIRMED
                currentRx.verificationStatus == PrescriptionVerificationStatus.PHARMACIST_CONFIRMED ->
                    PrescriptionVerificationStatus.PARTIALLY_CONFIRMED
                else -> PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW
            }
            val auditEntry = PrescriptionSyncReconciler.buildConfirmationAuditEntry(
                actorUid = currentUserId,
                previousMed = previousMed,
                updatedMed = confirmedMed,
                targetStatus = targetStatus,
                notes = pharmacistNotes,
            )
            val saved = repository.savePrescription(
                userId = currentUserId,
                id = currentRx.id,
                title = currentRx.title,
                sourceType = currentRx.sourceType,
                originalImagePaths = currentRx.originalImagePaths,
                processedImagePaths = currentRx.processedImagePaths,
                pageCount = currentRx.pageCount,
                languageDetected = currentRx.languageDetected,
                clinicalNotes = pharmacistNotes.ifBlank { currentRx.clinicalNotes },
                blurDetected = currentRx.blurDetected,
                verificationStatus = rxStatus,
                analysisProvider = currentRx.analysisProvider,
                medications = newMeds,
                newAuditEntries = listOf(auditEntry),
                offlineModeEnabled = prefs.offlineModeEnabled,
            ).getOrNull()
            if (saved != null) {
                _activePrescription.value = saved
                _selectedMedication.value = newMeds.firstOrNull { it.id == updatedMed.id }
            }
        }
    }

    fun deletePrescription(rx: PrescriptionRecordDomain) {
        viewModelScope.launch {
            refreshNetworkState()
            val prefs = settingsStore.preferencesFlow.first()
            mediaManager.deleteLocalImagesForPaths(rx.originalImagePaths + rx.processedImagePaths)
            repository.deletePrescription(
                userId = currentUserId,
                id = rx.id,
                offlineModeEnabled = prefs.offlineModeEnabled || !_isOnline.value,
            )
            if (_activePrescription.value?.id == rx.id) {
                _activePrescription.value = null
            }
        }
    }

    fun deleteAllLocalPrescriptions() {
        viewModelScope.launch {
            prescriptions.value.forEach { rx ->
                mediaManager.deleteLocalImagesForPaths(rx.originalImagePaths + rx.processedImagePaths)
            }
            repository.deleteAllPrescriptions(currentUserId)
        }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
        viewModelScope.launch {
            val matches = repository.searchDrugsMatched(query, _searchMatchFilter.value, currentUserId)
            _searchMatches.value = matches
            _searchResults.value = matches.map { it.drug }
        }
    }

    fun setSearchMatchFilter(filter: SearchMatchFilter) {
        _searchMatchFilter.value = filter
        viewModelScope.launch {
            val matches = repository.searchDrugsMatched(_searchQuery.value, filter, currentUserId)
            _searchMatches.value = matches
            _searchResults.value = matches.map { it.drug }
        }
    }

    fun openDrugByQueryOrMedication(med: ExtractedMedication, onOpened: () -> Unit) {
        viewModelScope.launch {
            val prefs = settingsStore.preferencesFlow.first()
            val strings = currentStrings(prefs.languageCode)
            val matched = repository.matchExtractedMedicationToCatalog(med, currentUserId)
            val targetDrug = matched ?: DrugRecord(
                drugKey = (med.genericName ?: med.commercialName ?: "unknown_drug")
                    .lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_'),
                genericName = med.genericName ?: med.commercialName ?: med.mostLikelyInterpretation ?: strings.unknownDrugLabel,
                genericNameAr = "",
                brandNames = listOfNotNull(med.commercialName),
                activeIngredient = med.activeIngredient.orEmpty(),
                pharmaceuticalClass = "",
                therapeuticClass = "",
                strengths = listOfNotNull(med.strength),
                dosageForms = listOfNotNull(med.dosageForm),
                manufacturers = emptyList(),
                countryOfManufacture = "",
                indications = "",
                indicationsAr = "",
                contraindications = "",
                contraindicationsAr = "",
                adverseEffects = "",
                adverseEffectsAr = "",
                drugInteractions = "",
                drugInteractionsAr = "",
                precautions = "",
                precautionsAr = "",
                storageInfo = "",
                storageInfoAr = "",
                references = emptyList(),
                verifiedDate = strings.pendingVerificationLabel,
                yemenCatalog = false,
            )
            selectDrug(targetDrug)
            onOpened()
            refreshNetworkState()
            if (_isOnline.value && !prefs.offlineModeEnabled) {
                fetchCompleteDrugInformation()
            }
        }
    }

    fun selectDrug(drug: DrugRecord) {
        _selectedDrug.value = drug
        _drugFetchState.value = DrugFetchUiState.Idle
        _savedDrugSyncStatus.value = when {
            drug.lastSyncError != null -> SavedDrugSyncStatus.Failed(drug.lastSyncError)
            drug.cloudSyncPending -> SavedDrugSyncStatus.PendingOffline
            else -> SavedDrugSyncStatus.Idle
        }
        viewModelScope.launch {
            _drugProducts.value = repository.getCommercialProducts(drug.drugKey)
        }
    }

    fun fetchCompleteDrugInformation() {
        val current = _selectedDrug.value ?: return
        viewModelScope.launch {
            refreshNetworkState()
            val prefs = settingsStore.preferencesFlow.first()
            val strings = currentStrings(prefs.languageCode)
            if (prefs.offlineModeEnabled || !_isOnline.value) {
                _drugFetchState.value = DrugFetchUiState.Error(strings.errOfflineSearchUnavailable)
                return@launch
            }
            _drugFetchState.value = DrugFetchUiState.Loading
            try {
                val queryTerm = current.genericName.ifBlank { current.brandNames.firstOrNull().orEmpty() }
                val fetched = repository.fetchCompleteDrugInfoOnline(
                    userId = currentUserId,
                    query = queryTerm,
                    existing = current,
                    offlineModeEnabled = prefs.offlineModeEnabled,
                )
                val resolved = fetched.drugRecord
                if (resolved != null) {
                    _selectedDrug.value = resolved
                    _drugProducts.value = repository.getCommercialProducts(resolved.drugKey)
                    val refreshedMatches = repository.searchDrugsMatched(_searchQuery.value, _searchMatchFilter.value, currentUserId)
                    _searchMatches.value = refreshedMatches
                    _searchResults.value = refreshedMatches.map { it.drug }
                    val aiSummary = if (_isOnline.value && !prefs.offlineModeEnabled) {
                        runCatching {
                            aiService.summarizeAndTranslateDrug(resolved, prefs.languageCode)
                        }.getOrNull()
                    } else null
                    _drugFetchState.value = DrugFetchUiState.Success(
                        drug = resolved,
                        sourcesUsed = fetched.retrievedFromApis,
                        aiSummary = aiSummary,
                        sourceAttributions = fetched.sourceAttributions,
                        medlinePlusSummary = fetched.medlinePlusSummary,
                    )
                } else {
                    _drugFetchState.value = DrugFetchUiState.Error(
                        resolveDrugFetchError(fetched, strings, queryTerm, fallback = strings.errNoDrugRecordFound)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed fetching complete drug info", e)
                val msg = if (strings.isArabic) {
                    strings.errDrugFetchFailed
                } else {
                    e.localizedMessage ?: strings.errDrugFetchFailed
                }
                _drugFetchState.value = DrugFetchUiState.Error(msg)
            }
        }
    }

    fun searchOnlineDrug(query: String) {
        if (query.isBlank()) return
        viewModelScope.launch {
            refreshNetworkState()
            val prefs = settingsStore.preferencesFlow.first()
            val strings = currentStrings(prefs.languageCode)
            if (prefs.offlineModeEnabled || !_isOnline.value) {
                _drugFetchState.value = DrugFetchUiState.Error(strings.errOfflineSearchUnavailable)
                return@launch
            }
            _drugFetchState.value = DrugFetchUiState.Loading
            try {
                val localMatch = repository.searchDrugsLocal(query, currentUserId).firstOrNull()
                val result = repository.fetchCompleteDrugInfoOnline(
                    userId = currentUserId,
                    query = query,
                    existing = localMatch,
                    offlineModeEnabled = prefs.offlineModeEnabled,
                )
                if (result.drugRecord != null) {
                    _selectedDrug.value = result.drugRecord
                    _drugProducts.value = repository.getCommercialProducts(result.drugRecord.drugKey)
                    val refreshedMatches = repository.searchDrugsMatched(_searchQuery.value, _searchMatchFilter.value, currentUserId)
                    _searchMatches.value = refreshedMatches
                    _searchResults.value = refreshedMatches.map { it.drug }
                    _drugFetchState.value = DrugFetchUiState.Success(
                        drug = result.drugRecord,
                        sourcesUsed = result.retrievedFromApis,
                        aiSummary = null,
                        sourceAttributions = result.sourceAttributions,
                        medlinePlusSummary = result.medlinePlusSummary,
                    )
                } else {
                    val templateMsg = String.format(
                        if (strings.isArabic) Locale.forLanguageTag("ar") else Locale.US,
                        strings.errNoOnlineDrugResultsTemplate,
                        query,
                    )
                    _drugFetchState.value = DrugFetchUiState.Error(
                        resolveDrugFetchError(result, strings, query, fallback = templateMsg)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Online drug search failed", e)
                val msg = if (strings.isArabic) {
                    strings.errDrugQueryFailed
                } else {
                    e.localizedMessage ?: strings.errDrugQueryFailed
                }
                _drugFetchState.value = DrugFetchUiState.Error(msg)
            }
        }
    }

    private fun resolveDrugFetchError(
        result: OnlineDrugFetchResult,
        strings: AppStrings,
        query: String,
        fallback: String,
    ): String = when (result.errorCode) {
        DrugFetchErrorCode.EMPTY_QUERY -> strings.errEmptyQuery
        DrugFetchErrorCode.FORCE_OFFLINE -> strings.errOfflineSearchUnavailable
        DrugFetchErrorCode.NO_REGULATORY_RECORD -> {
            if (query.isNotBlank() && fallback.contains(query)) fallback else strings.errNoRegulatoryResults
        }
        null -> if (strings.isArabic) fallback else (result.errorMessage ?: fallback)
    }

    fun toggleSaveSelectedDrug() {
        val drug = _selectedDrug.value ?: return
        viewModelScope.launch {
            val prefs = settingsStore.preferencesFlow.first()
            val outcome = repository.toggleSaveDrugOffline(
                userId = currentUserId,
                drug = drug,
                offlineModeEnabled = prefs.offlineModeEnabled,
            ).getOrNull() ?: return@launch

            _selectedDrug.value = drug.copy(
                savedOffline = outcome.savedOffline,
                cloudSyncPending = outcome.cloudSyncPending,
                lastSyncError = outcome.errorMessage,
            )
            _savedDrugSyncStatus.value = when {
                outcome.errorMessage != null -> SavedDrugSyncStatus.Failed(outcome.errorMessage)
                outcome.cloudSyncPending -> SavedDrugSyncStatus.PendingOffline
                outcome.cloudSynced -> SavedDrugSyncStatus.Synced
                else -> SavedDrugSyncStatus.Idle
            }
        }
    }

    fun clearDatasetImportStatus() {
        _datasetImportState.value = DatasetImportUiState.Idle
    }

    fun importOfficialDatasetFromUri(uri: Uri, contentResolver: ContentResolver) {
        viewModelScope.launch {
            val prefs = settingsStore.preferencesFlow.first()
            val strings = currentStrings(prefs.languageCode)
            _datasetImportState.value = DatasetImportUiState.Importing
            try {
                val (fileName, rawBytes) = withContext(Dispatchers.IO) {
                    var displayName = uri.lastPathSegment.orEmpty()
                    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) displayName = cursor.getString(idx).orEmpty()
                        }
                    }
                    val maxBytes = 25 * 1024 * 1024
                    val bytes = contentResolver.openInputStream(uri)?.use { stream ->
                        val buffer = ByteArray(8192)
                        val out = java.io.ByteArrayOutputStream()
                        var total = 0
                        while (true) {
                            val read = stream.read(buffer)
                            if (read <= 0) break
                            total += read
                            if (total > maxBytes) {
                                throw IllegalArgumentException("Dataset file exceeds 25 MB limit.")
                            }
                            out.write(buffer, 0, read)
                        }
                        out.toByteArray()
                    } ?: ByteArray(0)
                    displayName to bytes
                }
                val outcome = repository.importOfficialRegulatoryDatasetBytes(
                    rawBytes = rawBytes,
                    fileNameHint = fileName,
                )
                if (outcome.isSuccess) {
                    val refreshed = repository.searchDrugsMatched(_searchQuery.value, _searchMatchFilter.value, currentUserId)
                    _searchMatches.value = refreshed
                    _searchResults.value = refreshed.map { it.drug }
                    val locale = if (strings.isArabic) Locale.forLanguageTag("ar") else Locale.US
                    _datasetImportState.value = DatasetImportUiState.Success(
                        String.format(
                            locale,
                            strings.importDatasetSuccessTemplate,
                            outcome.importedDrugs.size,
                            outcome.datasetKind.name,
                        )
                    )
                } else {
                    val msg = if (strings.isArabic) strings.importDatasetFailed else (outcome.errorMessage ?: strings.importDatasetFailed)
                    _datasetImportState.value = DatasetImportUiState.Error(msg)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Official dataset import failed", e)
                val msg = if (strings.isArabic) strings.importDatasetFailed else (e.localizedMessage ?: strings.importDatasetFailed)
                _datasetImportState.value = DatasetImportUiState.Error(msg)
            }
        }
    }

    fun retrySavedDrugsSync() {
        viewModelScope.launch {
            refreshNetworkState()
            val prefs = settingsStore.preferencesFlow.first()
            if (prefs.offlineModeEnabled || !_isOnline.value) {
                _savedDrugSyncStatus.value = SavedDrugSyncStatus.PendingOffline
                return@launch
            }
            val res = repository.retryPendingSavedDrugs(currentUserId) {
                settingsStore.preferencesFlow.first().offlineModeEnabled
            }
            val current = _selectedDrug.value
            if (current != null) {
                val refreshed = repository.getDrugByKey(currentUserId, current.drugKey)
                if (refreshed != null) {
                    _selectedDrug.value = refreshed
                    _savedDrugSyncStatus.value = when {
                        refreshed.lastSyncError != null -> SavedDrugSyncStatus.Failed(refreshed.lastSyncError)
                        refreshed.cloudSyncPending -> SavedDrugSyncStatus.PendingOffline
                        res.isSuccess -> SavedDrugSyncStatus.Synced
                        else -> SavedDrugSyncStatus.Idle
                    }
                }
            }
        }
    }

    fun toggleCompareDrug(drugKey: String) {
        val current = _compareDrugKeys.value.toMutableList()
        if (drugKey in current) {
            current.remove(drugKey)
        } else {
            if (current.size >= 3) current.removeAt(0)
            current.add(drugKey)
        }
        _compareDrugKeys.value = current
    }

    fun loadPrescriptionIntoInteractions(meds: List<ExtractedMedication>) {
        val names = meds.mapNotNull { it.genericName ?: it.commercialName }.distinct()
        _interactionDrugs.value = names
        analyzeInteractions()
    }

    fun addInteractionDrug(name: String) {
        val clean = name.trim()
        if (clean.isNotBlank() && _interactionDrugs.value.none { it.equals(clean, ignoreCase = true) }) {
            _interactionDrugs.value = _interactionDrugs.value + clean
        }
    }

    fun removeInteractionDrug(name: String) {
        _interactionDrugs.value = _interactionDrugs.value - name
    }

    fun analyzeInteractions() {
        val list = _interactionDrugs.value
        val localWarnings = repository.checkLocalKnownInteractions(list)
        _interactionResults.value = localWarnings
        if (list.size < 2) return
        viewModelScope.launch {
            refreshNetworkState()
            val prefs = settingsStore.preferencesFlow.first()
            if (!_isOnline.value || prefs.offlineModeEnabled) return@launch
            _interactionsLoading.value = true
            try {
                val aiWarnings = aiService.analyzeInteractions(list, prefs.languageCode)
                val merged = (localWarnings + aiWarnings)
                    .distinctBy { "${it.drugA.lowercase()}_${it.drugB.lowercase()}" }
                _interactionResults.value = merged
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "AI interaction enrichment unavailable, showing verified local rules", e)
            } finally {
                _interactionsLoading.value = false
            }
        }
    }
}
