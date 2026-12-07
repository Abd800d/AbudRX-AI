package com.example.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ai.ConfidenceTier
import com.example.ai.confidenceTier
import com.example.core.LocalAppStrings
import com.example.data.PrescriptionRecordDomain
import com.example.data.model.ExtractedMedication
import com.example.data.model.MedicationVerificationStatus
import com.example.ui.AiAnalysisUiState
import com.example.ui.components.BadgeTone
import com.example.ui.components.ClinicalPillBadge
import com.example.ui.components.MedicalSafetyBanner
import com.example.ui.theme.CautionAmber
import com.example.ui.theme.ClinicalWhite
import com.example.ui.theme.CriticalRed
import com.example.ui.theme.Navy900
import com.example.ui.theme.Navy950
import com.example.ui.theme.Turquoise300
import com.example.ui.theme.Turquoise500
import com.example.ui.theme.Turquoise600
import java.io.File

@Composable
fun AiAnalysisScreen(
    cloudConsentGranted: Boolean,
    aiState: AiAnalysisUiState,
    onGrantConsentAndRun: () -> Unit,
    onRunAnalysis: () -> Unit,
    onAnalysisSuccessNavigate: () -> Unit,
) {
    val strings = LocalAppStrings.current

    LaunchedEffect(aiState) {
        if (aiState is AiAnalysisUiState.Success) {
            onAnalysisSuccessNavigate()
        }
    }

    LaunchedEffect(cloudConsentGranted) {
        if (cloudConsentGranted && aiState is AiAnalysisUiState.Idle) {
            onRunAnalysis()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (!cloudConsentGranted) {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = Navy900),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(22.dp)) {
                    Icon(Icons.Filled.CloudUpload, contentDescription = null, tint = Turquoise300, modifier = Modifier.size(44.dp))
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = strings.cloudConsentTitle,
                        style = MaterialTheme.typography.titleLarge,
                        color = ClinicalWhite,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = strings.cloudConsentBody,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ClinicalWhite.copy(alpha = 0.85f),
                    )
                    Spacer(Modifier.height(20.dp))
                    Button(
                        onClick = onGrantConsentAndRun,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("grant_cloud_consent_button"),
                        colors = ButtonDefaults.buttonColors(containerColor = Turquoise500, contentColor = Navy950),
                    ) {
                        Text(strings.approveCloudAnalysis, fontWeight = FontWeight.Bold)
                    }
                }
            }
        } else {
            when (aiState) {
                is AiAnalysisUiState.Idle, is AiAnalysisUiState.Streaming -> {
                    Icon(Icons.Filled.Psychology, contentDescription = null, tint = Turquoise600, modifier = Modifier.size(64.dp))
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = strings.aiAnalysisTitle,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = strings.aiAnalyzingDesc,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(20.dp))
                    CircularProgressIndicator(color = Turquoise500)
                    if (aiState is AiAnalysisUiState.Streaming && aiState.rawChars > 0) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "${aiState.rawChars} chars",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }

                is AiAnalysisUiState.Error -> {
                    Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(56.dp))
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = aiState.message,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(18.dp))
                    Button(
                        onClick = onRunAnalysis,
                        modifier = Modifier.testTag("ai_retry_button"),
                    ) {
                        Text(strings.retryBtn)
                    }
                }

                is AiAnalysisUiState.Success -> {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = Turquoise600, modifier = Modifier.size(56.dp))
                }
            }
        }
    }
}

@Composable
fun ExtractedMedicinesScreen(
    prescription: PrescriptionRecordDomain?,
    onSelectForConfirmation: (ExtractedMedication) -> Unit,
    onFetchDrugInfo: (ExtractedMedication) -> Unit,
    onCheckInteractions: (List<ExtractedMedication>) -> Unit,
) {
    val strings = LocalAppStrings.current
    if (prescription == null) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(strings.noPrescriptionsYet)
        }
        return
    }

    val imagePaths = prescription.processedImagePaths.ifEmpty { prescription.originalImagePaths }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            MedicalSafetyBanner()
        }

        if (imagePaths.isNotEmpty()) {
            item {
                PrescriptionPagePreviewStrip(imagePaths = imagePaths)
            }
        }

        if (prescription.clinicalNotes.isNotBlank()) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = prescription.clinicalNotes,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        }

        if (prescription.medications.size >= 2) {
            item {
                OutlinedButton(
                    onClick = { onCheckInteractions(prescription.medications) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("extracted_check_interactions_button"),
                ) {
                    Icon(Icons.Filled.Warning, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(strings.checkInteractionsBtn)
                }
            }
        }

        if (prescription.medications.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = strings.unreadableField,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        } else {
            items(prescription.medications, key = { it.id }) { med ->
                ExtractedMedicationCard(
                    med = med,
                    onConfirm = { onSelectForConfirmation(med) },
                    onPickCandidate = { candidate ->
                        onSelectForConfirmation(
                            med.copy(
                                genericName = candidate,
                                mostLikelyInterpretation = candidate,
                            )
                        )
                    },
                    onFetchCompleteDrugInfo = { onFetchDrugInfo(med) },
                )
            }
        }
    }
}

@Composable
private fun PrescriptionPagePreviewStrip(imagePaths: List<String>) {
    val strings = LocalAppStrings.current
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        itemsIndexed(imagePaths) { index, path ->
            val bmp = remember(path) {
                val f = File(path)
                if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
            }
            if (bmp != null) {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = Navy900),
                ) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "${strings.pageLabel} ${index + 1}",
                        modifier = Modifier
                            .size(width = 140.dp, height = 180.dp)
                            .clip(RoundedCornerShape(14.dp)),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExtractedMedicationCard(
    med: ExtractedMedication,
    onConfirm: () -> Unit,
    onPickCandidate: (String) -> Unit,
    onFetchCompleteDrugInfo: () -> Unit,
) {
    val strings = LocalAppStrings.current
    val tier = med.confidenceTier()
    val badgeTone = when (med.verificationStatus) {
        MedicationVerificationStatus.PHARMACIST_CONFIRMED -> BadgeTone.VERIFIED
        MedicationVerificationStatus.AMBIGUOUS_MULTIPLE_CANDIDATES -> BadgeTone.CAUTION
        MedicationVerificationStatus.UNREADABLE -> BadgeTone.CRITICAL
        MedicationVerificationStatus.UNCERTAIN_NEEDS_REVIEW -> BadgeTone.CAUTION
    }
    val statusText = when (med.verificationStatus) {
        MedicationVerificationStatus.PHARMACIST_CONFIRMED -> strings.savedLabel
        MedicationVerificationStatus.UNREADABLE -> strings.unreadableField
        else -> strings.uncertaintyWarning
    }
    val progressColor = when (tier) {
        ConfidenceTier.HIGH -> Turquoise600
        ConfidenceTier.MEDIUM -> CautionAmber
        ConfidenceTier.LOW -> CriticalRed
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.Medication, contentDescription = null, tint = Turquoise600)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = med.mostLikelyInterpretation ?: med.genericName ?: strings.unreadableField,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            ClinicalPillBadge(text = statusText, tone = badgeTone)
            Spacer(Modifier.height(10.dp))

            Text(
                text = "${strings.confidenceLabel}: ${(med.confidenceScore * 100).toInt()}%",
                style = MaterialTheme.typography.labelMedium,
            )
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { med.confidenceScore.toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = progressColor,
            )
            Spacer(Modifier.height(12.dp))

            MedFieldRow(strings.originalHandwritten, med.originalHandwrittenText)
            MedFieldRow(strings.genericNameLabel, med.genericName)
            MedFieldRow(strings.commercialNameLabel, med.commercialName)
            MedFieldRow(strings.activeIngredientLabel, med.activeIngredient)
            MedFieldRow(strings.strengthLabel, med.strength)
            MedFieldRow(strings.dosageFormLabel, med.dosageForm)
            MedFieldRow(strings.routeLabel, med.routeOfAdministration)
            MedFieldRow(strings.writtenInstructionsLabel, med.writtenDosageInstructions)
            MedFieldRow(strings.frequencyLabel, med.frequency)
            MedFieldRow(strings.durationLabel, med.duration)

            if (med.alternativeInterpretations.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = strings.alternativeCandidates,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    med.alternativeInterpretations.forEach { candidate ->
                        SuggestionChip(
                            onClick = { onPickCandidate(candidate) },
                            label = { Text(candidate) },
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onConfirm,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("med_confirm_button_${med.id}"),
                ) {
                    Text(strings.confirmMedicationBtn)
                }
                Button(
                    onClick = onFetchCompleteDrugInfo,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("med_fetch_info_button_${med.id}"),
                    colors = ButtonDefaults.buttonColors(containerColor = Navy900, contentColor = ClinicalWhite),
                ) {
                    Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(strings.fetchCompleteDrugInfoBtn, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun MedFieldRow(label: String, value: String?) {
    val strings = LocalAppStrings.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "$label:",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.42f),
        )
        Text(
            text = value ?: strings.unreadableField,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (value != null) FontWeight.Medium else FontWeight.Normal,
            color = if (value != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(0.58f),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DrugConfirmationScreen(
    medication: ExtractedMedication?,
    prescriptionImagePaths: List<String>,
    initialNotes: String,
    onConfirmAndSave: (ExtractedMedication, String) -> Unit,
    onDone: () -> Unit,
) {
    val strings = LocalAppStrings.current
    if (medication == null) {
        Column(modifier = Modifier.fillMaxSize().padding(24.dp)) {
            Text(strings.noPrescriptionsYet)
        }
        return
    }

    var interpretation by remember(medication.id, medication.mostLikelyInterpretation) {
        mutableStateOf(medication.mostLikelyInterpretation.orEmpty())
    }
    var generic by remember(medication.id, medication.genericName) {
        mutableStateOf(medication.genericName.orEmpty())
    }
    var commercial by remember(medication.id) { mutableStateOf(medication.commercialName.orEmpty()) }
    var activeIngredient by remember(medication.id) { mutableStateOf(medication.activeIngredient.orEmpty()) }
    var strength by remember(medication.id) { mutableStateOf(medication.strength.orEmpty()) }
    var form by remember(medication.id) { mutableStateOf(medication.dosageForm.orEmpty()) }
    var route by remember(medication.id) { mutableStateOf(medication.routeOfAdministration.orEmpty()) }
    var writtenSig by remember(medication.id) { mutableStateOf(medication.writtenDosageInstructions.orEmpty()) }
    var frequency by remember(medication.id) { mutableStateOf(medication.frequency.orEmpty()) }
    var duration by remember(medication.id) { mutableStateOf(medication.duration.orEmpty()) }
    var notes by remember(medication.id) { mutableStateOf(initialNotes) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MedicalSafetyBanner()

        if (prescriptionImagePaths.isNotEmpty()) {
            PrescriptionPagePreviewStrip(imagePaths = prescriptionImagePaths)
        }

        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(strings.originalHandwritten, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = medication.originalHandwrittenText ?: strings.unreadableField,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }

        if (medication.alternativeInterpretations.isNotEmpty()) {
            Text(
                text = strings.alternativeCandidates,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                medication.alternativeInterpretations.forEach { candidate ->
                    SuggestionChip(
                        onClick = {
                            generic = candidate
                            interpretation = candidate
                        },
                        label = { Text(candidate) },
                        modifier = Modifier.testTag("confirm_candidate_chip_$candidate"),
                    )
                }
            }
        }

        OutlinedTextField(
            value = interpretation,
            onValueChange = { interpretation = it },
            label = { Text(strings.likelyInterpretation) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = generic,
            onValueChange = { generic = it },
            label = { Text(strings.genericNameLabel) },
            modifier = Modifier.fillMaxWidth().testTag("confirm_generic_input"),
        )
        OutlinedTextField(
            value = commercial,
            onValueChange = { commercial = it },
            label = { Text(strings.commercialNameLabel) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = activeIngredient,
            onValueChange = { activeIngredient = it },
            label = { Text(strings.activeIngredientLabel) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = strength,
            onValueChange = { strength = it },
            label = { Text(strings.strengthLabel) },
            modifier = Modifier.fillMaxWidth().testTag("confirm_strength_input"),
        )
        OutlinedTextField(
            value = form,
            onValueChange = { form = it },
            label = { Text(strings.dosageFormLabel) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = route,
            onValueChange = { route = it },
            label = { Text(strings.routeLabel) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = writtenSig,
            onValueChange = { writtenSig = it },
            label = { Text(strings.writtenInstructionsLabel) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = frequency,
            onValueChange = { frequency = it },
            label = { Text(strings.frequencyLabel) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = duration,
            onValueChange = { duration = it },
            label = { Text(strings.durationLabel) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = notes,
            onValueChange = { notes = it },
            label = { Text(strings.pharmacistNotesLabel) },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
        )

        OutlinedButton(
            onClick = {
                val updated = medication.copy(
                    verificationStatus = MedicationVerificationStatus.UNREADABLE,
                )
                onConfirmAndSave(updated, notes)
                onDone()
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("mark_unreadable_button"),
            shape = RoundedCornerShape(16.dp),
        ) {
            Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            Spacer(Modifier.width(8.dp))
            Text(strings.unreadableField, color = MaterialTheme.colorScheme.error)
        }

        Button(
            onClick = {
                val updated = medication.copy(
                    mostLikelyInterpretation = interpretation.trim().ifBlank { null },
                    genericName = generic.trim().ifBlank { null },
                    commercialName = commercial.trim().ifBlank { null },
                    activeIngredient = activeIngredient.trim().ifBlank { null },
                    strength = strength.trim().ifBlank { null },
                    dosageForm = form.trim().ifBlank { null },
                    routeOfAdministration = route.trim().ifBlank { null },
                    writtenDosageInstructions = writtenSig.trim().ifBlank { null },
                    frequency = frequency.trim().ifBlank { null },
                    duration = duration.trim().ifBlank { null },
                    verificationStatus = MedicationVerificationStatus.PHARMACIST_CONFIRMED,
                )
                onConfirmAndSave(updated, notes)
                onDone()
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .testTag("confirm_medication_save_button"),
            colors = ButtonDefaults.buttonColors(containerColor = Navy900, contentColor = ClinicalWhite),
            shape = RoundedCornerShape(16.dp),
        ) {
            Icon(Icons.Filled.CheckCircle, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(strings.markConfirmedBtn, fontWeight = FontWeight.Bold)
        }
    }
}
