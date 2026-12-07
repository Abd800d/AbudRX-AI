package com.example.ai

import com.example.core.PureJson
import com.example.data.model.DrugInteractionWarning
import com.example.data.model.ExtractedMedication
import com.example.data.model.InteractionSeverity
import com.example.data.model.MedicationVerificationStatus
import com.example.data.model.PrescriptionAnalysisResult

enum class ConfidenceTier {
    HIGH,
    MEDIUM,
    LOW,
}

fun ExtractedMedication.confidenceTier(): ConfidenceTier = when {
    verificationStatus == MedicationVerificationStatus.UNREADABLE || confidenceScore < 0.55 -> ConfidenceTier.LOW
    confidenceScore >= 0.85 && verificationStatus != MedicationVerificationStatus.AMBIGUOUS_MULTIPLE_CANDIDATES -> ConfidenceTier.HIGH
    else -> ConfidenceTier.MEDIUM
}

/**
 * Pure-Kotlin structured JSON parser & safety classifier for Gemini prescription extraction.
 * Works identically on Android runtime and offline JVM tests with zero external/stub dependencies.
 */
object PrescriptionJsonParser {

    fun parseAnalysisResponse(
        rawJson: String,
        pageCount: Int,
        analysisProvider: String,
    ): PrescriptionAnalysisResult {
        val root = parseJsonObject(rawJson)
            ?: throw IllegalStateException("Invalid structured JSON returned by prescription analyzer.")

        val langDetected = cleanNullableString(root["languageDetected"]) ?: "mixed"
        val clinicalNotes = cleanNullableString(root["clinicalNotes"]).orEmpty()
        val rawMeds = (root["medications"] as? List<*>) ?: emptyList<Any?>()
        val now = System.currentTimeMillis()

        val medications = rawMeds.mapIndexedNotNull { index, item ->
            val obj = item as? Map<*, *> ?: return@mapIndexedNotNull null
            parseMedicationObject(obj, id = "med_${now}_$index")
        }

        return PrescriptionAnalysisResult(
            languageDetected = langDetected,
            clinicalNotes = clinicalNotes,
            pageCount = pageCount,
            medications = medications,
            analysisProvider = analysisProvider,
            fromCache = false,
        )
    }

    fun parseMedicationListJson(rawJson: String): List<ExtractedMedication> {
        val parsed = PureJson.parseArray(rawJson) ?: return emptyList()
        return parsed.mapIndexedNotNull { idx, item ->
            val obj = item as? Map<*, *> ?: return@mapIndexedNotNull null
            val existingId = cleanNullableString(obj["id"]) ?: "med_$idx"
            val med = parseMedicationObject(obj, id = existingId)
            // Preserve PHARMACIST_CONFIRMED if already confirmed and stored in Room
            val storedStatus = cleanNullableString(obj["verificationStatus"])
            if (storedStatus == MedicationVerificationStatus.PHARMACIST_CONFIRMED.name) {
                med.copy(verificationStatus = MedicationVerificationStatus.PHARMACIST_CONFIRMED)
            } else {
                med
            }
        }
    }

    fun parseInteractionsResponse(rawJson: String): List<DrugInteractionWarning> {
        val root = parseJsonObject(rawJson) ?: return emptyList()
        val arr = (root["interactions"] as? List<*>) ?: return emptyList()
        return arr.mapNotNull { entry ->
            val obj = entry as? Map<*, *> ?: return@mapNotNull null
            val sevStr = cleanNullableString(obj["severity"]) ?: "MODERATE"
            val severity = enumValues<InteractionSeverity>().firstOrNull { it.name == sevStr }
                ?: InteractionSeverity.MODERATE
            DrugInteractionWarning(
                drugA = cleanNullableString(obj["drugA"]).orEmpty(),
                drugB = cleanNullableString(obj["drugB"]).orEmpty(),
                severity = severity,
                summaryEn = cleanNullableString(obj["summaryEn"]).orEmpty(),
                summaryAr = cleanNullableString(obj["summaryAr"]).orEmpty(),
                managementEn = cleanNullableString(obj["managementEn"]).orEmpty(),
                managementAr = cleanNullableString(obj["managementAr"]).orEmpty(),
                source = cleanNullableString(obj["source"]) ?: "Gemini Clinical Check (Verify Official Label)",
            )
        }
    }

    fun encodeMedicationsJson(medications: List<ExtractedMedication>): String {
        val sb = StringBuilder("[")
        medications.forEachIndexed { idx, med ->
            if (idx > 0) sb.append(',')
            sb.append('{')
            sb.append("\"id\":").append(jsonStringOrNull(med.id)).append(',')
            sb.append("\"originalHandwrittenText\":").append(jsonStringOrNull(med.originalHandwrittenText)).append(',')
            sb.append("\"mostLikelyInterpretation\":").append(jsonStringOrNull(med.mostLikelyInterpretation)).append(',')
            sb.append("\"alternativeInterpretations\":[")
            med.alternativeInterpretations.forEachIndexed { aIdx, alt ->
                if (aIdx > 0) sb.append(',')
                sb.append(jsonStringOrNull(alt))
            }
            sb.append("],")
            sb.append("\"genericName\":").append(jsonStringOrNull(med.genericName)).append(',')
            sb.append("\"commercialName\":").append(jsonStringOrNull(med.commercialName)).append(',')
            sb.append("\"activeIngredient\":").append(jsonStringOrNull(med.activeIngredient)).append(',')
            sb.append("\"strength\":").append(jsonStringOrNull(med.strength)).append(',')
            sb.append("\"dosageForm\":").append(jsonStringOrNull(med.dosageForm)).append(',')
            sb.append("\"routeOfAdministration\":").append(jsonStringOrNull(med.routeOfAdministration)).append(',')
            sb.append("\"writtenDosageInstructions\":").append(jsonStringOrNull(med.writtenDosageInstructions)).append(',')
            sb.append("\"frequency\":").append(jsonStringOrNull(med.frequency)).append(',')
            sb.append("\"duration\":").append(jsonStringOrNull(med.duration)).append(',')
            sb.append("\"confidenceScore\":").append(med.confidenceScore).append(',')
            sb.append("\"verificationStatus\":").append(jsonStringOrNull(med.verificationStatus.name))
            sb.append('}')
        }
        sb.append(']')
        return sb.toString()
    }

    private fun parseMedicationObject(obj: Map<*, *>, id: String): ExtractedMedication {
        val originalText = cleanNullableString(obj["originalHandwrittenText"])
        val interpretation = cleanNullableString(obj["mostLikelyInterpretation"])
        val generic = cleanNullableString(obj["genericName"])
        val commercial = cleanNullableString(obj["commercialName"])
        val ingredient = cleanNullableString(obj["activeIngredient"])
        val strength = cleanNullableString(obj["strength"])
        val dosageForm = cleanNullableString(obj["dosageForm"])
        val route = cleanNullableString(obj["routeOfAdministration"])
        val writtenSig = cleanNullableString(obj["writtenDosageInstructions"])
        val frequency = cleanNullableString(obj["frequency"])
        val duration = cleanNullableString(obj["duration"])

        val alternatives = (obj["alternativeInterpretations"] as? List<*>)
            ?.mapNotNull { cleanNullableString(it) }
            ?.distinct()
            ?.take(5)
            ?: emptyList()

        val rawScore = (obj["confidenceScore"] as? Number)?.toDouble()?.coerceIn(0.0, 1.0) ?: 0.5
        val rawStatus = cleanNullableString(obj["verificationStatus"])

        // Safety enforcement: unreadable records never get high confidence or confirmed status
        val hasCoreIdentity = generic != null || commercial != null || interpretation != null
        val safeScore = if (!hasCoreIdentity) rawScore.coerceAtMost(0.35) else rawScore

        val status = when {
            !hasCoreIdentity || rawStatus == MedicationVerificationStatus.UNREADABLE.name ->
                MedicationVerificationStatus.UNREADABLE
            rawStatus == MedicationVerificationStatus.AMBIGUOUS_MULTIPLE_CANDIDATES.name ||
                (alternatives.isNotEmpty() && safeScore < 0.85) ->
                MedicationVerificationStatus.AMBIGUOUS_MULTIPLE_CANDIDATES
            else ->
                MedicationVerificationStatus.UNCERTAIN_NEEDS_REVIEW
        }

        return ExtractedMedication(
            id = id,
            originalHandwrittenText = originalText,
            mostLikelyInterpretation = interpretation,
            alternativeInterpretations = alternatives,
            genericName = generic,
            commercialName = commercial,
            activeIngredient = ingredient,
            strength = strength,
            dosageForm = dosageForm,
            routeOfAdministration = route,
            writtenDosageInstructions = writtenSig,
            frequency = frequency,
            duration = duration,
            confidenceScore = safeScore,
            verificationStatus = status,
        )
    }

    private fun cleanNullableString(value: Any?): String? =
        PureJson.cleanNullableString(value)

    private fun parseJsonObject(raw: String): Map<String, Any?>? =
        PureJson.parseObject(raw)

    private fun jsonStringOrNull(value: String?): String =
        PureJson.stringOrNull(value)
}
