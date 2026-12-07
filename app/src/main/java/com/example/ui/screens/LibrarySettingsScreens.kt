package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import com.example.core.AppPreferences
import com.example.core.AuthHelper
import com.example.core.LocalAppStrings
import com.example.core.sourceAccessLabel
import com.example.data.PrescriptionRecordDomain
import com.example.data.local.CachedSearchEntity
import com.example.data.model.DrugRecord
import com.example.data.model.SourceAccessType
import com.example.data.remote.OfficialRegulatorySourceRegistry
import com.example.ui.DatasetImportUiState
import com.example.ui.components.BadgeTone
import com.example.ui.components.ClinicalPillBadge
import com.example.ui.components.MedicalSafetyBanner
import com.example.ui.theme.ClinicalWhite
import com.example.ui.theme.Navy900
import com.example.ui.theme.Turquoise300
import com.example.ui.theme.Turquoise600

@Composable
fun PrescriptionHistoryScreen(
    prescriptions: List<PrescriptionRecordDomain>,
    onOpenPrescription: (PrescriptionRecordDomain) -> Unit,
    onDeletePrescription: (PrescriptionRecordDomain) -> Unit,
) {
    val strings = LocalAppStrings.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (prescriptions.isEmpty()) {
            item {
                Text(strings.noPrescriptionsYet, style = MaterialTheme.typography.bodyLarge)
            }
        } else {
            items(prescriptions, key = { it.id }) { rx ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        PrescriptionSummaryCard(rx = rx, onClick = { onOpenPrescription(rx) })
                    }
                    IconButton(
                        onClick = { onDeletePrescription(rx) },
                        modifier = Modifier.testTag("delete_rx_${rx.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = strings.deletePrescription,
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SavedMedicinesScreen(
    savedDrugs: List<DrugRecord>,
    onSelectDrug: (DrugRecord) -> Unit,
    onRetrySync: () -> Unit = {},
) {
    val strings = LocalAppStrings.current
    val hasPendingOrFailed = savedDrugs.any { it.cloudSyncPending || it.lastSyncError != null }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (hasPendingOrFailed) {
            item {
                OutlinedButton(
                    onClick = onRetrySync,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("saved_medicines_retry_sync_button"),
                ) {
                    Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(strings.retrySyncBtn)
                }
            }
        }
        if (savedDrugs.isEmpty()) {
            item {
                Text(strings.noDataReported, style = MaterialTheme.typography.bodyLarge)
            }
        } else {
            items(savedDrugs, key = { it.drugKey }) { drug ->
                DrugListItemCard(drug = drug, onClick = { onSelectDrug(drug) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OfflineDatabaseScreen(
    allDrugs: List<DrugRecord>,
    yemenDrugs: List<DrugRecord>,
    cachedSearches: List<CachedSearchEntity>,
    datasetImportState: DatasetImportUiState = DatasetImportUiState.Idle,
    onSelectDrug: (DrugRecord) -> Unit,
    onSyncNow: () -> Unit,
    onImportDatasetUri: (Uri) -> Unit = {},
) {
    val strings = LocalAppStrings.current
    var yemenOnly by remember { mutableStateOf(false) }
    val displayList = if (yemenOnly) yemenDrugs else allDrugs
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            onImportDatasetUri(uri)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = Navy900),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(strings.offlineDbTitle, style = MaterialTheme.typography.titleLarge, color = ClinicalWhite)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "${allDrugs.size} • ${strings.cachedResultsLabel}: ${cachedSearches.size}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Turquoise300,
                    )
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = yemenOnly,
                            onClick = { yemenOnly = !yemenOnly },
                            label = { Text(strings.yemenFilterLabel) },
                        )
                        OutlinedButton(onClick = onSyncNow) {
                            Icon(Icons.Filled.Sync, contentDescription = null, tint = Turquoise300, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.syncNow, color = ClinicalWhite)
                        }
                        OutlinedButton(
                            onClick = {
                                importLauncher.launch(
                                    arrayOf(
                                        "application/json",
                                        "text/csv",
                                        "text/comma-separated-values",
                                        "text/tab-separated-values",
                                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                        "text/plain",
                                        "application/octet-stream",
                                    )
                                )
                            },
                            enabled = datasetImportState !is DatasetImportUiState.Importing,
                            modifier = Modifier.testTag("offline_import_dataset_button"),
                        ) {
                            if (datasetImportState is DatasetImportUiState.Importing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    color = Turquoise300,
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Icon(Icons.Filled.UploadFile, contentDescription = null, tint = Turquoise300, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(strings.importOfficialDatasetBtn, color = ClinicalWhite)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = strings.officialDatasetFormatsHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = Turquoise300,
                    )
                }
            }
        }

        if (datasetImportState is DatasetImportUiState.Success) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("offline_dataset_import_banner"),
                ) {
                    Text(
                        text = datasetImportState.message,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        } else if (datasetImportState is DatasetImportUiState.Error) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("offline_dataset_import_banner"),
                ) {
                    Text(
                        text = datasetImportState.message,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }

        items(displayList, key = { it.drugKey }) { drug ->
            DrugListItemCard(drug = drug, onClick = { onSelectDrug(drug) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    preferences: AppPreferences,
    onLanguageChange: (String) -> Unit,
    onCloudConsentChange: (Boolean) -> Unit,
    onRetentionDaysChange: (Int) -> Unit,
    onOfflineModeChange: (Boolean) -> Unit,
    onPurgeLocal: () -> Unit,
    onOpenAbout: () -> Unit,
    onSignedOut: () -> Unit,
) {
    val strings = LocalAppStrings.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Language, contentDescription = null, tint = Turquoise600)
                    Spacer(Modifier.width(8.dp))
                    Text(strings.languageSettingLabel, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(
                        selected = preferences.languageCode == "en",
                        onClick = { onLanguageChange("en") },
                        label = { Text(strings.englishLabel) },
                        modifier = Modifier.testTag("settings_lang_en"),
                    )
                    FilterChip(
                        selected = preferences.languageCode == "ar",
                        onClick = { onLanguageChange("ar") },
                        label = { Text(strings.arabicLabel) },
                        modifier = Modifier.testTag("settings_lang_ar"),
                    )
                }
            }
        }

        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(strings.cloudConsentSettingLabel, modifier = Modifier.weight(1f))
                    Switch(
                        checked = preferences.cloudConsentGranted,
                        onCheckedChange = onCloudConsentChange,
                        modifier = Modifier.testTag("settings_cloud_consent_switch"),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(strings.offlineModeSettingLabel, modifier = Modifier.weight(1f))
                    Switch(
                        checked = preferences.offlineModeEnabled,
                        onCheckedChange = onOfflineModeChange,
                        modifier = Modifier.testTag("settings_offline_switch"),
                    )
                }
                Text("${strings.retentionDaysLabel}: ${preferences.retentionDays}d", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(7, 30, 90, 180, 365).forEach { days ->
                        FilterChip(
                            selected = preferences.retentionDays == days,
                            onClick = { onRetentionDaysChange(days) },
                            label = { Text("${days}d") },
                        )
                    }
                }
            }
        }

        OutlinedButton(
            onClick = onOpenAbout,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("settings_about_button"),
        ) {
            Icon(Icons.Filled.Info, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(strings.aboutTitle)
        }

        OutlinedButton(
            onClick = onPurgeLocal,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("settings_purge_local_button"),
        ) {
            Icon(Icons.Filled.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            Spacer(Modifier.width(8.dp))
            Text(strings.clearLocalHistoryBtn, color = MaterialTheme.colorScheme.error)
        }

        Button(
            onClick = {
                AuthHelper.signOut(credentialManager, scope, onSignOutComplete = onSignedOut)
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .testTag("settings_sign_out_button"),
            colors = ButtonDefaults.buttonColors(containerColor = Navy900, contentColor = ClinicalWhite),
        ) {
            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(strings.signOut, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun AboutScreen() {
    val strings = LocalAppStrings.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = Navy900),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(strings.appName, style = MaterialTheme.typography.headlineMedium, color = ClinicalWhite, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(strings.tagline, style = MaterialTheme.typography.bodyMedium, color = Turquoise300)
                Spacer(Modifier.height(12.dp))
                ClinicalPillBadge(text = "${strings.authorCredit} • ${strings.ownerRole}", tone = BadgeTone.VERIFIED)
            }
        }

        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(strings.aboutMissionBody, style = MaterialTheme.typography.bodyMedium)
            }
        }

        MedicalSafetyBanner()

        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("about_source_matrix_card"),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.VerifiedUser, contentDescription = null, tint = Turquoise600)
                    Spacer(Modifier.width(8.dp))
                    Text(strings.sourceClassificationTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                }
                OfficialRegulatorySourceRegistry.allSources.forEachIndexed { index, source ->
                    if (index > 0) HorizontalDivider()
                    val tone = when (source.accessType) {
                        SourceAccessType.LIVE_CONNECTOR -> BadgeTone.VERIFIED
                        SourceAccessType.OFFICIAL_DATA_IMPORT -> BadgeTone.INFO
                        SourceAccessType.REFERENCE_LINK -> BadgeTone.CAUTION
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = if (strings.isArabic) source.nameAr else source.nameEn,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        ClinicalPillBadge(
                            text = "${source.accessType.name} • ${sourceAccessLabel(source.accessType, strings)}",
                            tone = tone,
                        )
                        Text(
                            text = source.verifiedEndpointOrFormat,
                            style = MaterialTheme.typography.labelSmall,
                            color = Turquoise600,
                        )
                        Text(
                            text = if (strings.isArabic) source.capabilitiesNoteAr else source.capabilitiesNoteEn,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
