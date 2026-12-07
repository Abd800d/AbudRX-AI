package com.example.data.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class CaptureSourceType {
    CAMERA,
    GALLERY,
    PDF,
}

enum class MedicationVerificationStatus {
    UNCERTAIN_NEEDS_REVIEW,
    AMBIGUOUS_MULTIPLE_CANDIDATES,
    PHARMACIST_CONFIRMED,
    UNREADABLE,
}

enum class PrescriptionVerificationStatus {
    NEEDS_PHARMACIST_REVIEW,
    PARTIALLY_CONFIRMED,
    PHARMACIST_CONFIRMED,
}

data class PrescriptionAuditEntry(
    val timestampMillis: Long,
    val actorUid: String,
    val action: String,
    val medicationId: String = "",
    val previousGenericName: String? = null,
    val newGenericName: String? = null,
    val previousStrength: String? = null,
    val newStrength: String? = null,
    val previousDosageForm: String? = null,
    val newDosageForm: String? = null,
    val previousStatus: String = "",
    val newStatus: String = "",
    val notes: String = "",
)

data class ExtractedMedication(
    val id: String,
    val originalHandwrittenText: String?,
    val mostLikelyInterpretation: String?,
    val alternativeInterpretations: List<String>,
    val genericName: String?,
    val commercialName: String?,
    val activeIngredient: String?,
    val strength: String?,
    val dosageForm: String?,
    val routeOfAdministration: String?,
    val writtenDosageInstructions: String?,
    val frequency: String?,
    val duration: String?,
    val confidenceScore: Double,
    val verificationStatus: MedicationVerificationStatus,
)

data class PrescriptionAnalysisResult(
    val languageDetected: String,
    val clinicalNotes: String,
    val pageCount: Int,
    val medications: List<ExtractedMedication>,
    val analysisProvider: String,
    val fromCache: Boolean = false,
)

enum class SourceAccessType {
    LIVE_CONNECTOR,
    OFFICIAL_DATA_IMPORT,
    REFERENCE_LINK,
}

data class SourceAttribution(
    val name: String,
    val organization: String,
    val accessType: SourceAccessType,
    val detail: String = "",
)

data class DrugReference(
    val title: String,
    val organization: String,
    val url: String,
    val officialRegulatory: Boolean,
    val accessType: SourceAccessType = SourceAccessType.REFERENCE_LINK,
)

data class DrugRecord(
    val drugKey: String,
    val genericName: String,
    val genericNameAr: String,
    val brandNames: List<String>,
    val activeIngredient: String,
    val pharmaceuticalClass: String,
    val therapeuticClass: String,
    val strengths: List<String>,
    val dosageForms: List<String>,
    val manufacturers: List<String>,
    val countryOfManufacture: String,
    val indications: String,
    val indicationsAr: String,
    val contraindications: String,
    val contraindicationsAr: String,
    val adverseEffects: String,
    val adverseEffectsAr: String,
    val drugInteractions: String,
    val drugInteractionsAr: String,
    val precautions: String,
    val precautionsAr: String,
    val storageInfo: String,
    val storageInfoAr: String,
    val references: List<DrugReference>,
    val verifiedDate: String,
    val yemenCatalog: Boolean,
    val savedOffline: Boolean = false,
    val imageUrl: String? = null,
    val cloudSyncPending: Boolean = false,
    val lastSyncError: String? = null,
)

enum class InteractionSeverity {
    CONTRAINDICATED,
    MAJOR,
    MODERATE,
    MINOR,
}

data class DrugInteractionWarning(
    val drugA: String,
    val drugB: String,
    val severity: InteractionSeverity,
    val summaryEn: String,
    val summaryAr: String,
    val managementEn: String,
    val managementAr: String,
    val source: String,
)

// --- Firestore Models (1:1 parity with firestore.rules) ---

@Keep
@IgnoreExtraProperties
data class FirestoreUserProfileDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val preferredLanguage: String = "en",
    val cloudConsent: Boolean = false,
    val retentionDays: Long = 90L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class FirestorePrescriptionDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val localId: String = "",
    val title: String = "",
    val sourceType: String = "CAMERA",
    val pageCount: Long = 1L,
    val languageDetected: String = "en",
    val clinicalNotes: String = "",
    val blurDetected: Boolean = false,
    val verificationStatus: String = "NEEDS_PHARMACIST_REVIEW",
    val analysisProvider: String = "",
    val medications: List<Map<String, Any>> = emptyList(),
    val syncVersion: Long = 1L,
    val clientUpdatedAtMillis: Long = 0L,
    val confirmationAuditHistory: List<Map<String, Any>> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class FirestoreSavedMedicineDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val drugKey: String = "",
    val genericName: String = "",
    val genericNameAr: String = "",
    val brandNames: List<String> = emptyList(),
    val activeIngredient: String = "",
    val pharmaceuticalClass: String = "",
    val therapeuticClass: String = "",
    val strengths: List<String> = emptyList(),
    val dosageForms: List<String> = emptyList(),
    val manufacturers: List<String> = emptyList(),
    val countryOfManufacture: String = "",
    val indications: String = "",
    val contraindications: String = "",
    val adverseEffects: String = "",
    val drugInteractions: String = "",
    val precautions: String = "",
    val storageInfo: String = "",
    val sourceLinks: List<String> = emptyList(),
    val verifiedDate: String = "",
    val yemenCatalog: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class FirestorePrescriptionTombstoneDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val prescriptionId: String = "",
    val deletedByUid: String = "",
    val deletedAtMillis: Long = 0L,
    val syncStatus: String = "ACKNOWLEDGED",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)
