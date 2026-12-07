package com.example.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.example.core.UrlSecurityValidator
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Factory
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.horizontalScroll
import coil.compose.AsyncImage
import com.example.core.LocalAppStrings
import com.example.core.sourceAccessLabel
import com.example.data.DrugSearchMatch
import com.example.data.SearchMatchFilter
import com.example.data.SearchMatchKind
import com.example.data.local.CommercialProductEntity
import com.example.data.model.DrugInteractionWarning
import com.example.data.model.DrugRecord
import com.example.data.model.InteractionSeverity
import com.example.data.model.SourceAccessType
import com.example.ui.DrugFetchUiState
import com.example.ui.SavedDrugSyncStatus
import com.example.ui.components.BadgeTone
import com.example.ui.components.ClinicalPillBadge
import com.example.ui.components.MedicalSafetyBanner
import com.example.ui.theme.ClinicalWhite
import com.example.ui.theme.Navy900
import com.example.ui.theme.Navy950
import com.example.ui.theme.Turquoise300
import com.example.ui.theme.Turquoise500
import com.example.ui.theme.Turquoise600

@Composable
fun DrugSearchScreen(
    query: String,
    matches: List<DrugSearchMatch>,
    matchFilter: SearchMatchFilter,
    isOnline: Boolean,
    fetchState: DrugFetchUiState,
    onQueryChange: (String) -> Unit,
    onFilterChange: (SearchMatchFilter) -> Unit,
    onSearchOnline: (String) -> Unit,
    onSelectDrug: (DrugRecord) -> Unit,
) {
    val strings = LocalAppStrings.current
    var onlineMode by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = { Text(strings.searchPlaceholder) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Filled.Close, contentDescription = strings.backLabel)
                    }
                }
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("drug_search_input"),
            shape = RoundedCornerShape(16.dp),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = matchFilter == SearchMatchFilter.ALL,
                onClick = { onFilterChange(SearchMatchFilter.ALL) },
                label = { Text(strings.filterAllMatches) },
                modifier = Modifier.testTag("search_filter_all"),
            )
            FilterChip(
                selected = matchFilter == SearchMatchFilter.GENERIC_TO_BRAND,
                onClick = { onFilterChange(SearchMatchFilter.GENERIC_TO_BRAND) },
                label = { Text(strings.filterGenericToBrand) },
                modifier = Modifier.testTag("search_filter_generic_to_brand"),
            )
            FilterChip(
                selected = matchFilter == SearchMatchFilter.BRAND_TO_GENERIC,
                onClick = { onFilterChange(SearchMatchFilter.BRAND_TO_GENERIC) },
                label = { Text(strings.filterBrandToGeneric) },
                modifier = Modifier.testTag("search_filter_brand_to_generic"),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = !onlineMode,
                onClick = { onlineMode = false },
                label = { Text(strings.searchLocalMode) },
            )
            FilterChip(
                selected = onlineMode,
                onClick = { onlineMode = true },
                label = { Text(strings.searchOnlineMode) },
            )
            Spacer(Modifier.weight(1f))
            if (onlineMode && query.isNotBlank()) {
                Button(
                    onClick = { onSearchOnline(query) },
                    enabled = isOnline && fetchState !is DrugFetchUiState.Loading,
                    modifier = Modifier.testTag("drug_search_online_button"),
                ) {
                    Text(strings.searchOnlineMode)
                }
            }
        }

        if (fetchState is DrugFetchUiState.Loading) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(strings.fetchCompleteDrugInfoBtn, style = MaterialTheme.typography.bodySmall)
            }
        } else if (fetchState is DrugFetchUiState.Success) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectDrug(fetchState.drug) }
                    .testTag("search_online_result_banner"),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Verified, contentDescription = null, tint = Turquoise600)
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${fetchState.drug.genericName} • ${fetchState.sourcesUsed.joinToString(", ")}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "${strings.verifiedDateLabel}: ${fetchState.drug.verifiedDate}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }
        } else if (fetchState is DrugFetchUiState.Error) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = fetchState.message,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        if (matches.isEmpty() && query.isNotBlank()) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(strings.noLocalMatchPrompt, style = MaterialTheme.typography.bodyMedium)
                    Button(
                        onClick = { onSearchOnline(query) },
                        enabled = isOnline && fetchState !is DrugFetchUiState.Loading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("drug_search_online_empty_button"),
                        colors = ButtonDefaults.buttonColors(containerColor = Navy900, contentColor = ClinicalWhite),
                    ) {
                        Icon(Icons.Filled.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(strings.fetchCompleteDrugInfoBtn)
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(matches, key = { it.drug.drugKey }) { match ->
                    DrugListItemCard(
                        drug = match.drug,
                        searchMatch = match,
                        onClick = { onSelectDrug(match.drug) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DrugListItemCard(
    drug: DrugRecord,
    searchMatch: DrugSearchMatch? = null,
    onClick: () -> Unit,
) {
    val strings = LocalAppStrings.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("drug_card_${drug.drugKey}")
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (strings.isArabic && drug.genericNameAr.isNotBlank()) {
                            "${drug.genericNameAr} (${drug.genericName})"
                        } else if (drug.genericNameAr.isNotBlank()) {
                            "${drug.genericName} • ${drug.genericNameAr}"
                        } else {
                            drug.genericName
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    if (drug.brandNames.isNotEmpty()) {
                        Text(
                            text = drug.brandNames.take(5).joinToString(" • "),
                            style = MaterialTheme.typography.bodySmall,
                            color = Turquoise600,
                        )
                    }
                }
                if (drug.yemenCatalog) {
                    ClinicalPillBadge(text = strings.yemenCatalogBadge, tone = BadgeTone.VERIFIED)
                }
            }

            if (searchMatch != null && searchMatch.matchKind != SearchMatchKind.ALL_CATALOG) {
                Spacer(Modifier.height(6.dp))
                val matchBadgeText = when (searchMatch.matchKind) {
                    SearchMatchKind.BRAND, SearchMatchKind.ARABIC_BRAND ->
                        "${strings.matchedViaBrandLabel}: ${searchMatch.matchedTerm} → ${drug.genericName}"
                    SearchMatchKind.GENERIC, SearchMatchKind.ARABIC_GENERIC, SearchMatchKind.ACTIVE_INGREDIENT ->
                        "${strings.matchedViaGenericLabel}: ${drug.brandNames.take(3).joinToString(", ")}"
                    SearchMatchKind.MANUFACTURER ->
                        "${strings.matchedViaManufacturerLabel}: ${searchMatch.matchedTerm}"
                    SearchMatchKind.STRENGTH ->
                        "${strings.matchedViaStrengthLabel}: ${searchMatch.matchedTerm}"
                    SearchMatchKind.DOSAGE_FORM ->
                        "${strings.matchedViaFormLabel}: ${searchMatch.matchedTerm}"
                    SearchMatchKind.DRUG_CLASS ->
                        "${strings.matchedViaClassLabel}: ${searchMatch.matchedTerm}"
                    SearchMatchKind.ALL_CATALOG -> ""
                }
                if (matchBadgeText.isNotBlank()) {
                    ClinicalPillBadge(text = matchBadgeText, tone = BadgeTone.INFO)
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = listOfNotNull(
                    drug.pharmaceuticalClass.takeIf { it.isNotBlank() },
                    drug.strengths.take(3).joinToString(", ").takeIf { it.isNotBlank() },
                    drug.dosageForms.take(2).joinToString(", ").takeIf { it.isNotBlank() },
                ).joinToString(" • ").ifBlank { strings.noDataReported },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (drug.manufacturers.isNotEmpty() || drug.references.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (drug.manufacturers.isNotEmpty()) {
                        Text(
                            text = "${strings.manufacturersLabel}: ${drug.manufacturers.take(3).joinToString(", ")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (drug.references.isNotEmpty()) {
                        Text(
                            text = "${strings.referencesLabel}: ${drug.references.size} • ${drug.verifiedDate}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Turquoise600,
                        )
                    }
                }
            }
            if (drug.savedOffline || drug.cloudSyncPending || drug.lastSyncError != null) {
                Spacer(Modifier.height(6.dp))
                when {
                    drug.lastSyncError != null ->
                        ClinicalPillBadge(text = strings.savedSyncFailedBadge, tone = BadgeTone.CRITICAL)
                    drug.cloudSyncPending ->
                        ClinicalPillBadge(text = strings.savedPendingSyncBadge, tone = BadgeTone.CAUTION)
                    else ->
                        ClinicalPillBadge(text = strings.savedSyncedBadge, tone = BadgeTone.VERIFIED)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DrugDetailsScreen(
    drug: DrugRecord?,
    products: List<CommercialProductEntity> = emptyList(),
    fetchState: DrugFetchUiState,
    savedSyncStatus: SavedDrugSyncStatus = SavedDrugSyncStatus.Idle,
    isCompared: Boolean,
    onFetchCompleteInfo: () -> Unit,
    onToggleSave: () -> Unit,
    onRetrySavedSync: () -> Unit = {},
    onViewBrandAlternatives: () -> Unit,
    onToggleCompare: () -> Unit,
) {
    val strings = LocalAppStrings.current
    val context = LocalContext.current

    if (drug == null) {
        Column(modifier = Modifier.fillMaxSize().padding(24.dp)) {
            Text(strings.noDataReported)
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = Navy900),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (strings.isArabic && drug.genericNameAr.isNotBlank()) drug.genericNameAr else drug.genericName,
                            style = MaterialTheme.typography.headlineSmall,
                            color = ClinicalWhite,
                            fontWeight = FontWeight.Bold,
                        )
                        if (drug.genericNameAr.isNotBlank()) {
                            Text(
                                text = if (strings.isArabic) drug.genericName else drug.genericNameAr,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Turquoise300,
                            )
                        }
                    }
                    IconButton(
                        onClick = onToggleSave,
                        modifier = Modifier.testTag("drug_save_toggle_button"),
                    ) {
                        Icon(
                            imageVector = if (drug.savedOffline) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                            contentDescription = strings.saveMedicineBtn,
                            tint = Turquoise300,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ClinicalPillBadge(
                        text = "${strings.verifiedDateLabel}: ${drug.verifiedDate}",
                        tone = BadgeTone.INFO,
                    )
                    if (drug.yemenCatalog) {
                        ClinicalPillBadge(text = strings.yemenCatalogBadge, tone = BadgeTone.VERIFIED)
                    }
                }
                Spacer(Modifier.height(14.dp))

                // Mandatory One-Tap Drug Data Retrieval Button
                Button(
                    onClick = onFetchCompleteInfo,
                    enabled = fetchState !is DrugFetchUiState.Loading,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("fetch_complete_drug_info_button"),
                    colors = ButtonDefaults.buttonColors(containerColor = Turquoise500, contentColor = Navy950),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    if (fetchState is DrugFetchUiState.Loading) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Navy950, strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    } else {
                        Icon(Icons.Filled.CloudDownload, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(strings.fetchCompleteDrugInfoBtn, fontWeight = FontWeight.Bold)
                }
            }
        }

        val effectiveSyncError = (savedSyncStatus as? SavedDrugSyncStatus.Failed)?.errorMessage
            ?: drug.lastSyncError
        val effectivePending = savedSyncStatus is SavedDrugSyncStatus.PendingOffline || drug.cloudSyncPending
        val effectiveSynced = (savedSyncStatus is SavedDrugSyncStatus.Synced ||
            (drug.savedOffline && !effectivePending && effectiveSyncError == null))

        if (effectiveSyncError != null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("drug_sync_status_banner"),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClinicalPillBadge(text = strings.savedSyncFailedBadge, tone = BadgeTone.CRITICAL)
                    Text(
                        text = effectiveSyncError,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(
                        onClick = onRetrySavedSync,
                        modifier = Modifier.testTag("drug_retry_sync_button"),
                    ) {
                        Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.retrySyncBtn)
                    }
                }
            }
        } else if (effectivePending) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("drug_sync_status_banner"),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ClinicalPillBadge(text = strings.savedPendingSyncBadge, tone = BadgeTone.CAUTION)
                    OutlinedButton(
                        onClick = onRetrySavedSync,
                        modifier = Modifier.testTag("drug_retry_sync_button"),
                    ) {
                        Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.retrySyncBtn)
                    }
                }
            }
        } else if (effectiveSynced) {
            ClinicalPillBadge(
                text = strings.savedSyncedBadge,
                tone = BadgeTone.VERIFIED,
                modifier = Modifier.testTag("drug_sync_status_badge"),
            )
        }

        if (fetchState is DrugFetchUiState.Success) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("drug_fetch_sources_card"),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${strings.sourceTypeLiveConnector}: ${fetchState.sourcesUsed.joinToString(" • ").ifBlank { "Local Verified" }}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    if (fetchState.sourceAttributions.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            fetchState.sourceAttributions
                                .filter { it.accessType != SourceAccessType.REFERENCE_LINK }
                                .take(8)
                                .forEach { attr ->
                                    val tone = when (attr.accessType) {
                                        SourceAccessType.LIVE_CONNECTOR -> BadgeTone.VERIFIED
                                        SourceAccessType.OFFICIAL_DATA_IMPORT -> BadgeTone.INFO
                                        SourceAccessType.REFERENCE_LINK -> BadgeTone.CAUTION
                                    }
                                    ClinicalPillBadge(
                                        text = "${attr.name} • ${sourceAccessLabel(attr.accessType, strings)}",
                                        tone = tone,
                                    )
                                }
                        }
                    }
                    if (!fetchState.medlinePlusSummary.isNullOrBlank()) {
                        HorizontalDivider()
                        Text(
                            text = strings.medlinePlusSummaryLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = Turquoise600,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(fetchState.medlinePlusSummary, style = MaterialTheme.typography.bodySmall)
                    }
                    if (!fetchState.aiSummary.isNullOrBlank()) {
                        HorizontalDivider()
                        Text(fetchState.aiSummary, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        } else if (fetchState is DrugFetchUiState.Error) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = fetchState.message,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onViewBrandAlternatives,
                modifier = Modifier
                    .weight(1f)
                    .testTag("drug_brand_alternatives_button"),
            ) {
                Icon(Icons.Filled.Factory, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(strings.viewBrandAlternatives)
            }
            OutlinedButton(
                onClick = onToggleCompare,
                modifier = Modifier
                    .weight(1f)
                    .testTag("drug_add_compare_button"),
            ) {
                Icon(Icons.AutoMirrored.Filled.CompareArrows, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (isCompared) "✓ ${strings.addToCompare}" else strings.addToCompare)
            }
        }

        val safeImageUrl = remember(drug.imageUrl) {
            UrlSecurityValidator.sanitizeHttpsUrlOrNull(drug.imageUrl)
        }
        if (safeImageUrl != null) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = strings.officialRegulatoryBadge,
                        style = MaterialTheme.typography.labelMedium,
                        color = Turquoise600,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(8.dp))
                    AsyncImage(
                        model = safeImageUrl,
                        contentDescription = drug.genericName,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp)
                            .clip(RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.Fit,
                    )
                }
            }
        }

        MonographCard(strings.commercialNameLabel, drug.brandNames.joinToString(", "))
        MonographCard(strings.activeIngredientLabel, drug.activeIngredient)
        MonographCard(strings.pharmaceuticalClassLabel, drug.pharmaceuticalClass)
        MonographCard(strings.therapeuticClassLabel, drug.therapeuticClass)
        MonographCard(strings.availableStrengthsLabel, drug.strengths.joinToString(", "))
        MonographCard(strings.availableFormsLabel, drug.dosageForms.joinToString(", "))
        MonographCard(strings.manufacturersLabel, drug.manufacturers.joinToString(", "))
        MonographCard(strings.countryLabel, drug.countryOfManufacture)

        MonographCard(
            strings.indicationsLabel,
            if (strings.isArabic && drug.indicationsAr.isNotBlank()) drug.indicationsAr else drug.indications
        )
        MonographCard(
            strings.contraindicationsLabel,
            if (strings.isArabic && drug.contraindicationsAr.isNotBlank()) drug.contraindicationsAr else drug.contraindications
        )
        MonographCard(
            strings.adverseEffectsLabel,
            if (strings.isArabic && drug.adverseEffectsAr.isNotBlank()) drug.adverseEffectsAr else drug.adverseEffects
        )
        MonographCard(
            strings.drugInteractionsLabel,
            if (strings.isArabic && drug.drugInteractionsAr.isNotBlank()) drug.drugInteractionsAr else drug.drugInteractions
        )
        MonographCard(
            strings.precautionsLabel,
            if (strings.isArabic && drug.precautionsAr.isNotBlank()) drug.precautionsAr else drug.precautions
        )
        MonographCard(
            strings.storageLabel,
            if (strings.isArabic && drug.storageInfoAr.isNotBlank()) drug.storageInfoAr else drug.storageInfo
        )

        if (products.isNotEmpty()) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth().testTag("drug_verified_products_card"),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${strings.commercialProductsLabel} (${products.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = Turquoise600,
                        fontWeight = FontWeight.Bold,
                    )
                    products.take(6).forEachIndexed { idx, prod ->
                        if (idx > 0) HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (strings.isArabic && prod.brandNameAr.isNotBlank()) {
                                        "${prod.brandNameAr} (${prod.brandName})"
                                    } else {
                                        prod.brandName
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = "${prod.strength} • ${prod.dosageForm} • ${prod.manufacturer} (${prod.country})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            ClinicalPillBadge(text = prod.verifiedSource, tone = BadgeTone.INFO)
                        }
                    }
                }
            }
        }

        if (drug.references.isNotEmpty()) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(strings.referencesLabel, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    drug.references.forEach { ref ->
                        val safeUrl = remember(ref.url) {
                            UrlSecurityValidator.sanitizeHttpsUrlOrNull(ref.url)
                        }
                        val accessLabel = sourceAccessLabel(ref.accessType, strings)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = safeUrl != null) {
                                    safeUrl?.let { validated ->
                                        try {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(validated)))
                                        } catch (_: ActivityNotFoundException) {
                                            Toast.makeText(context, validated, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (ref.officialRegulatory) Icons.Filled.Verified else Icons.Filled.Public,
                                contentDescription = null,
                                tint = Turquoise600,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(ref.title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = "${ref.organization} • $accessLabel",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Turquoise600,
                                )
                            }
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MonographCard(title: String, value: String) {
    val strings = LocalAppStrings.current
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = Turquoise600,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = value.ifBlank { strings.noDataReported },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrandAlternativesScreen(
    drug: DrugRecord?,
    products: List<CommercialProductEntity>,
) {
    val strings = LocalAppStrings.current
    var yemenOnly by remember { mutableStateOf(false) }
    var selectedForm by remember { mutableStateOf<String?>(null) }

    val availableForms = remember(products) {
        products.map { it.dosageForm }.filter { it.isNotBlank() }.distinct()
    }
    val filteredProducts = remember(products, yemenOnly, selectedForm) {
        products.filter { p ->
            (!yemenOnly || p.yemenRegistered) &&
                (selectedForm == null || p.dosageForm.equals(selectedForm, ignoreCase = true))
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (drug != null) {
            item {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = Navy900),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = if (strings.isArabic && drug.genericNameAr.isNotBlank()) drug.genericNameAr else drug.genericName,
                            style = MaterialTheme.typography.titleLarge,
                            color = ClinicalWhite,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "${strings.activeIngredientLabel}: ${drug.activeIngredient.ifBlank { strings.noDataReported }}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Turquoise300,
                        )
                        Spacer(Modifier.height(6.dp))
                        ClinicalPillBadge(
                            text = "${strings.commercialProductsLabel}: ${filteredProducts.size}/${products.size}",
                            tone = BadgeTone.INFO,
                        )
                    }
                }
            }
        }

        if (products.isNotEmpty()) {
            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = yemenOnly,
                        onClick = { yemenOnly = !yemenOnly },
                        label = { Text(strings.yemenFilterLabel) },
                    )
                    availableForms.take(5).forEach { form ->
                        FilterChip(
                            selected = selectedForm == form,
                            onClick = { selectedForm = if (selectedForm == form) null else form },
                            label = { Text(form) },
                        )
                    }
                }
            }
        }

        if (filteredProducts.isEmpty()) {
            item {
                Text(strings.noDataReported, style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            items(filteredProducts, key = { it.productId }) { product ->
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (strings.isArabic && product.brandNameAr.isNotBlank()) {
                                    "${product.brandNameAr} (${product.brandName})"
                                } else {
                                    product.brandName
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            if (product.yemenRegistered) {
                                ClinicalPillBadge(text = strings.yemenCatalogBadge, tone = BadgeTone.VERIFIED)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text("${product.strength} • ${product.dosageForm} • ${product.route}", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "${product.manufacturer} (${product.country}) • ${product.verifiedSource}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DrugComparisonScreen(
    allDrugs: List<DrugRecord>,
    selectedKeys: List<String>,
    onToggleDrug: (String) -> Unit,
) {
    val strings = LocalAppStrings.current
    val compared = allDrugs.filter { it.drugKey in selectedKeys }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(strings.selectDrugsToCompare, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            allDrugs.take(12).forEach { drug ->
                FilterChip(
                    selected = drug.drugKey in selectedKeys,
                    onClick = { onToggleDrug(drug.drugKey) },
                    label = {
                        Text(if (strings.isArabic && drug.genericNameAr.isNotBlank()) drug.genericNameAr else drug.genericName)
                    },
                )
            }
        }

        if (compared.size >= 2) {
            ComparisonSectionCard(strings.pharmaceuticalClassLabel, compared) { it.pharmaceuticalClass }
            ComparisonSectionCard(strings.availableStrengthsLabel, compared) { it.strengths.joinToString(", ") }
            ComparisonSectionCard(strings.indicationsLabel, compared) {
                if (strings.isArabic && it.indicationsAr.isNotBlank()) it.indicationsAr else it.indications
            }
            ComparisonSectionCard(strings.contraindicationsLabel, compared) {
                if (strings.isArabic && it.contraindicationsAr.isNotBlank()) it.contraindicationsAr else it.contraindications
            }
            ComparisonSectionCard(strings.drugInteractionsLabel, compared) {
                if (strings.isArabic && it.drugInteractionsAr.isNotBlank()) it.drugInteractionsAr else it.drugInteractions
            }
            ComparisonSectionCard(strings.manufacturersLabel, compared) { it.manufacturers.joinToString(", ") }
        }
    }
}

@Composable
private fun ComparisonSectionCard(
    title: String,
    drugs: List<DrugRecord>,
    extractor: (DrugRecord) -> String,
) {
    val strings = LocalAppStrings.current
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Turquoise600, fontWeight = FontWeight.Bold)
            drugs.forEachIndexed { idx, d ->
                if (idx > 0) HorizontalDivider()
                Text(
                    text = if (strings.isArabic && d.genericNameAr.isNotBlank()) d.genericNameAr else d.genericName,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = extractor(d).ifBlank { strings.noDataReported },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DrugInteractionsScreen(
    selectedDrugs: List<String>,
    results: List<DrugInteractionWarning>,
    isLoading: Boolean,
    catalogDrugs: List<DrugRecord>,
    onAddDrug: (String) -> Unit,
    onRemoveDrug: (String) -> Unit,
    onRunCheck: () -> Unit,
) {
    val strings = LocalAppStrings.current
    var inputText by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MedicalSafetyBanner()

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                placeholder = { Text(strings.selectDrugsForInteractions) },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("interactions_drug_input"),
            )
            Button(
                onClick = {
                    if (inputText.isNotBlank()) {
                        onAddDrug(inputText)
                        inputText = ""
                    }
                },
                modifier = Modifier.testTag("interactions_add_button"),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
            }
        }

        // Quick pick from local catalog
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            catalogDrugs.take(6).forEach { drug ->
                AssistChip(
                    onClick = { onAddDrug(drug.genericName) },
                    label = { Text(drug.genericName) },
                    leadingIcon = { Icon(Icons.Filled.Medication, contentDescription = null, modifier = Modifier.size(16.dp)) },
                )
            }
        }

        if (selectedDrugs.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                selectedDrugs.forEach { name ->
                    FilterChip(
                        selected = true,
                        onClick = { onRemoveDrug(name) },
                        label = { Text(name) },
                        trailingIcon = { Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    )
                }
            }
        }

        Button(
            onClick = onRunCheck,
            enabled = selectedDrugs.size >= 2 && !isLoading,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .testTag("interactions_run_check_button"),
            colors = ButtonDefaults.buttonColors(containerColor = Navy900, contentColor = ClinicalWhite),
        ) {
            if (isLoading) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), color = ClinicalWhite, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            } else {
                Icon(Icons.Filled.Warning, contentDescription = null)
                Spacer(Modifier.width(8.dp))
            }
            Text(strings.runInteractionCheck, fontWeight = FontWeight.Bold)
        }

        results.forEach { warn ->
            val tone = when (warn.severity) {
                InteractionSeverity.CONTRAINDICATED, InteractionSeverity.MAJOR -> BadgeTone.CRITICAL
                InteractionSeverity.MODERATE -> BadgeTone.CAUTION
                InteractionSeverity.MINOR -> BadgeTone.INFO
            }
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${warn.drugA} + ${warn.drugB}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        ClinicalPillBadge(text = warn.severity.name, tone = tone)
                    }
                    Text(
                        text = if (strings.isArabic && warn.summaryAr.isNotBlank()) warn.summaryAr else warn.summaryEn,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = if (strings.isArabic && warn.managementAr.isNotBlank()) warn.managementAr else warn.managementEn,
                        style = MaterialTheme.typography.bodySmall,
                        color = Turquoise600,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = warn.source,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
