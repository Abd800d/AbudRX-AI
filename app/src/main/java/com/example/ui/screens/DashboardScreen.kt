package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.LocalAppStrings
import com.example.data.PrescriptionRecordDomain
import com.example.data.model.PrescriptionVerificationStatus
import com.example.ui.components.BadgeTone
import com.example.ui.components.ClinicalPillBadge
import com.example.ui.components.MedicalSafetyBanner
import com.example.ui.components.OnlineOfflineBadge
import com.example.ui.theme.ClinicalWhite
import com.example.ui.theme.Navy800
import com.example.ui.theme.Navy900
import com.example.ui.theme.Navy950
import com.example.ui.theme.Turquoise100
import com.example.ui.theme.Turquoise300
import com.example.ui.theme.Turquoise500
import com.example.ui.theme.Turquoise600

@Composable
fun MainDashboardScreen(
    isOnline: Boolean,
    offlineForced: Boolean,
    recentPrescriptions: List<PrescriptionRecordDomain>,
    savedDrugsCount: Int,
    catalogCount: Int,
    onOpenScanner: () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenPdf: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenInteractions: () -> Unit,
    onOpenCompare: () -> Unit,
    onOpenSaved: () -> Unit,
    onOpenOfflineDb: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenAbout: () -> Unit,
    onSyncNow: () -> Unit,
    onOpenPrescription: (PrescriptionRecordDomain) -> Unit,
) {
    val strings = LocalAppStrings.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = Navy900),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Image(
                        painter = painterResource(id = R.drawable.img_hero_scanner),
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(210.dp),
                        contentScale = ContentScale.Crop,
                        alpha = 0.35f,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(210.dp)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Navy950.copy(alpha = 0.45f), Navy900.copy(alpha = 0.92f))
                                )
                            )
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OnlineOfflineBadge(isOnline = isOnline, offlineForced = offlineForced)
                            FilledTonalButton(
                                onClick = onSyncNow,
                                modifier = Modifier.testTag("dashboard_sync_button"),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(strings.syncNow, style = MaterialTheme.typography.labelMedium)
                            }
                        }

                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = strings.dashboardWelcome,
                            style = MaterialTheme.typography.headlineSmall,
                            color = ClinicalWhite,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = strings.authorCredit,
                            style = MaterialTheme.typography.bodySmall,
                            color = Turquoise300,
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = onOpenScanner,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("dashboard_scan_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Turquoise500,
                                contentColor = Navy950,
                            ),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Icon(Icons.Filled.CameraAlt, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(strings.scanPrescriptionCta, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                QuickCaptureTile(
                    icon = Icons.Filled.PhotoLibrary,
                    label = strings.galleryUploadCta,
                    tag = "dashboard_gallery_button",
                    modifier = Modifier.weight(1f),
                    onClick = onOpenGallery,
                )
                QuickCaptureTile(
                    icon = Icons.Filled.PictureAsPdf,
                    label = strings.pdfImportCta,
                    tag = "dashboard_pdf_button",
                    modifier = Modifier.weight(1f),
                    onClick = onOpenPdf,
                )
                QuickCaptureTile(
                    icon = Icons.Filled.Search,
                    label = strings.drugSearchCta,
                    tag = "dashboard_search_button",
                    modifier = Modifier.weight(1f),
                    onClick = onOpenSearch,
                )
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ModuleCard(
                        icon = Icons.Filled.Warning,
                        title = strings.interactionsCta,
                        subtitle = "FDA / Stockley / AI",
                        tag = "dashboard_interactions_card",
                        modifier = Modifier.weight(1f),
                        onClick = onOpenInteractions,
                    )
                    ModuleCard(
                        icon = Icons.AutoMirrored.Filled.CompareArrows,
                        title = strings.compareDrugsCta,
                        subtitle = "Side-by-side",
                        tag = "dashboard_compare_card",
                        modifier = Modifier.weight(1f),
                        onClick = onOpenCompare,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ModuleCard(
                        icon = Icons.Filled.Bookmark,
                        title = strings.savedMedicinesCta,
                        subtitle = "$savedDrugsCount",
                        tag = "dashboard_saved_card",
                        modifier = Modifier.weight(1f),
                        onClick = onOpenSaved,
                    )
                    ModuleCard(
                        icon = Icons.Filled.Storage,
                        title = strings.offlineCatalogCta,
                        subtitle = "$catalogCount",
                        tag = "dashboard_offline_db_card",
                        modifier = Modifier.weight(1f),
                        onClick = onOpenOfflineDb,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ModuleCard(
                        icon = Icons.Filled.History,
                        title = strings.historyTitle,
                        subtitle = "${recentPrescriptions.size}",
                        tag = "dashboard_history_card",
                        modifier = Modifier.weight(1f),
                        onClick = onOpenHistory,
                    )
                    ModuleCard(
                        icon = Icons.Filled.Info,
                        title = strings.aboutTitle,
                        subtitle = strings.authorCredit,
                        tag = "dashboard_about_card",
                        modifier = Modifier.weight(1f),
                        onClick = onOpenAbout,
                    )
                }
            }
        }

        item {
            MedicalSafetyBanner()
        }

        item {
            Text(
                text = strings.recentPrescriptions,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        }

        if (recentPrescriptions.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Medication,
                            contentDescription = null,
                            tint = Turquoise600,
                            modifier = Modifier.size(38.dp),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = strings.noPrescriptionsYet,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        } else {
            items(recentPrescriptions.take(5), key = { it.id }) { rx ->
                PrescriptionSummaryCard(rx = rx, onClick = { onOpenPrescription(rx) })
            }
        }
    }
}

@Composable
private fun QuickCaptureTile(
    icon: ImageVector,
    label: String,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .testTag(tag)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        shadowElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(icon, contentDescription = label, tint = Turquoise600, modifier = Modifier.size(26.dp))
            Spacer(Modifier.height(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ModuleCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Card(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .testTag(tag)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Turquoise500.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = Turquoise600, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun PrescriptionSummaryCard(
    rx: PrescriptionRecordDomain,
    onClick: () -> Unit,
) {
    val strings = LocalAppStrings.current
    val tone = when (rx.verificationStatus) {
        PrescriptionVerificationStatus.PHARMACIST_CONFIRMED -> BadgeTone.VERIFIED
        PrescriptionVerificationStatus.PARTIALLY_CONFIRMED -> BadgeTone.INFO
        PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW -> BadgeTone.CAUTION
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = rx.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
                ClinicalPillBadge(
                    text = if (rx.syncedToCloud) strings.syncedLabel else strings.pendingSyncLabel,
                    tone = if (rx.syncedToCloud) BadgeTone.VERIFIED else BadgeTone.INFO,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ClinicalPillBadge(
                    text = "${rx.medications.size} Rx • ${rx.pageCount} ${strings.pageLabel}",
                    tone = tone,
                )
                Text(
                    text = rx.analysisProvider,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
