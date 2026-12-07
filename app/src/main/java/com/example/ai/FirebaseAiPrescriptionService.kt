package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.data.model.DrugInteractionWarning
import com.example.data.model.DrugRecord
import com.example.data.model.PrescriptionAnalysisResult
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

interface AiPrescriptionService {
    suspend fun analyzePrescriptionImages(
        pages: List<Bitmap>,
        preferredLanguage: String,
        onStreamProgress: (String) -> Unit = {},
    ): PrescriptionAnalysisResult

    suspend fun summarizeAndTranslateDrug(
        drug: DrugRecord,
        targetLanguage: String,
    ): String

    suspend fun analyzeInteractions(
        drugNames: List<String>,
        targetLanguage: String,
    ): List<DrugInteractionWarning>
}

class FirebaseAiPrescriptionService : AiPrescriptionService {

    companion object {
        private const val TAG = "FirebaseAiRx"
        private const val PRIMARY_MODEL = "gemini-4-hydrogen"
        private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
        private const val PRIMARY_TIMEOUT_MS = 25_000L
        private const val FALLBACK_TIMEOUT_MS = 35_000L

        private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
        private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
        private val TRANSIENT_PHRASES = listOf(
            "unavailable",
            "overloaded",
            "high demand",
            "resource exhausted",
            "resource_exhausted",
            "quota",
            "rate limit",
            "too many requests",
            "deadline exceeded",
        )
    }

    private val medicationItemSchema = Schema.obj(
        properties = mapOf(
            "originalHandwrittenText" to Schema.string(
                description = "Exact raw text visible on prescription line, or null if unreadable.",
                nullable = true
            ),
            "mostLikelyInterpretation" to Schema.string(
                description = "Most likely pharmaceutical reading of this line, or null if unreadable.",
                nullable = true
            ),
            "alternativeInterpretations" to Schema.array(
                items = Schema.string(),
                description = "Other plausible drug candidates when handwriting is ambiguous."
            ),
            "genericName" to Schema.string(description = "Identified generic drug name, or null.", nullable = true),
            "commercialName" to Schema.string(description = "Identified brand/commercial name, or null.", nullable = true),
            "activeIngredient" to Schema.string(description = "Active pharmaceutical ingredient, or null.", nullable = true),
            "strength" to Schema.string(description = "Strength such as 500 mg, or null if unclear.", nullable = true),
            "dosageForm" to Schema.string(description = "Tablet, Capsule, Syrup, Ampoule, Inhaler, etc., or null.", nullable = true),
            "routeOfAdministration" to Schema.string(description = "Oral, IV, IM, Topical, Inhalation, etc., or null.", nullable = true),
            "writtenDosageInstructions" to Schema.string(description = "Exact written sig / instructions, or null.", nullable = true),
            "frequency" to Schema.string(description = "Expanded frequency (e.g. Every 8 hours / TID), or null.", nullable = true),
            "duration" to Schema.string(description = "Treatment duration (e.g. 7 days), or null.", nullable = true),
            "confidenceScore" to Schema.double(description = "Confidence from 0.0 to 1.0."),
            "verificationStatus" to Schema.enumeration(
                values = listOf(
                    "UNCERTAIN_NEEDS_REVIEW",
                    "AMBIGUOUS_MULTIPLE_CANDIDATES",
                    "UNREADABLE"
                ),
                description = "Never mark as confirmed automatically; flag uncertainty or ambiguity."
            ),
        ),
        optionalProperties = listOf(
            "originalHandwrittenText",
            "mostLikelyInterpretation",
            "genericName",
            "commercialName",
            "activeIngredient",
            "strength",
            "dosageForm",
            "routeOfAdministration",
            "writtenDosageInstructions",
            "frequency",
            "duration",
        )
    )

    private val prescriptionSchema = Schema.obj(
        properties = mapOf(
            "languageDetected" to Schema.string(description = "Detected language: en, ar, or mixed."),
            "clinicalNotes" to Schema.string(description = "Brief pharmaceutical ambiguity or legibility summary."),
            "medications" to Schema.array(
                items = medicationItemSchema,
                description = "Separate record for every medication detected on all prescription pages."
            ),
        )
    )

    private val interactionsSchema = Schema.obj(
        properties = mapOf(
            "interactions" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "drugA" to Schema.string(),
                        "drugB" to Schema.string(),
                        "severity" to Schema.enumeration(listOf("CONTRAINDICATED", "MAJOR", "MODERATE", "MINOR")),
                        "summaryEn" to Schema.string(),
                        "summaryAr" to Schema.string(),
                        "managementEn" to Schema.string(),
                        "managementAr" to Schema.string(),
                        "source" to Schema.string(),
                    )
                )
            )
        )
    )

    private val rxSystemInstruction = content {
        text(
            "You are AbudRX AI, a clinical pharmaceutical prescription analysis engine. " +
                "Analyze handwritten Arabic, English, or mixed medical prescriptions. " +
                "Separate every medication into its own structured entry. " +
                "SAFETY CRITICAL: Never invent, guess, or fabricate unreadable drug names, strengths, frequencies, or durations. " +
                "If a field is illegible or uncertain, return null for that field, lower confidenceScore, list plausible candidates in alternativeInterpretations, " +
                "and set verificationStatus to UNCERTAIN_NEEDS_REVIEW, AMBIGUOUS_MULTIPLE_CANDIDATES, or UNREADABLE."
        )
    }

    private fun rxConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = prescriptionSchema
        maxOutputTokens = 8192
        thinkingConfig = thinkingConfig { thinkingLevel = level }
    }

    private val primaryRxModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL,
            generationConfig = rxConfig(ThinkingLevel.LOW),
            systemInstruction = rxSystemInstruction,
        )
    }

    private val fallbackRxModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = rxConfig(ThinkingLevel.MINIMAL),
            systemInstruction = rxSystemInstruction,
        )
    }

    private fun textConfig(level: ThinkingLevel) = generationConfig {
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig { thinkingLevel = level }
    }

    private val primaryTextModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL,
            generationConfig = textConfig(ThinkingLevel.LOW),
        )
    }

    private val fallbackTextModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = textConfig(ThinkingLevel.MINIMAL),
        )
    }

    private fun interactionsConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = interactionsSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig { thinkingLevel = level }
    }

    private val primaryInteractionsModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL,
            generationConfig = interactionsConfig(ThinkingLevel.LOW),
        )
    }

    private val fallbackInteractionsModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = interactionsConfig(ThinkingLevel.MINIMAL),
        )
    }

    private fun isTransientFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg) ||
                TRANSIENT_PHRASES.any { it in msg }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel, String) -> T,
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary, PRIMARY_MODEL) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out; failing over to $FALLBACK_MODEL", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientFailure(e)) throw e
            Log.w(TAG, "Primary model transient error; failing over to $FALLBACK_MODEL", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback, FALLBACK_MODEL) }
    }

    override suspend fun analyzePrescriptionImages(
        pages: List<Bitmap>,
        preferredLanguage: String,
        onStreamProgress: (String) -> Unit,
    ): PrescriptionAnalysisResult {
        require(pages.isNotEmpty()) { "At least one prescription page image is required." }

        val promptContent: Content = content {
            text(
                "Analyze these ${pages.size} prescription page(s). Output clinicalNotes in " +
                    (if (preferredLanguage == "ar") "Arabic" else "English") +
                    ". Support Arabic handwriting (including Eastern Arabic numerals ١٢٣), English handwriting, and mixed prescriptions. " +
                    "Extract every medication line separately with all 14 fields. Expand standard Rx abbreviations (BID, TID/TDS, QID, OD, HS, PRN, PO, IV, IM, AC, PC, Tab, Cap, Syr) only when legible; otherwise return null and list plausible alternative drug candidates."
            )
            pages.forEachIndexed { index, bitmap ->
                text("Page ${index + 1}:")
                image(bitmap)
            }
        }

        val (rawJson, usedModel) = runWithFallback(primaryRxModel, fallbackRxModel) { model, name ->
            val buffer = StringBuilder()
            model.generateContentStream(promptContent).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                    onStreamProgress(buffer.toString())
                }
            }
            buffer.toString() to name
        }

        if (rawJson.isBlank()) {
            throw IllegalStateException("Gemini AI returned an empty prescription analysis.")
        }

        return PrescriptionJsonParser.parseAnalysisResponse(
            rawJson = rawJson,
            pageCount = pages.size,
            analysisProvider = usedModel,
        )
    }

    override suspend fun summarizeAndTranslateDrug(
        drug: DrugRecord,
        targetLanguage: String,
    ): String {
        val langLabel = if (targetLanguage == "ar") "Arabic" else "English"
        val prompt = buildString {
            append("Provide a concise, clinically accurate pharmacist counseling summary in $langLabel ")
            append("based strictly on the following verified monograph. Do not invent missing facts.\n")
            append("Generic: ${drug.genericName}\n")
            append("Class: ${drug.pharmaceuticalClass}\n")
            append("Indications: ${drug.indications}\n")
            append("Contraindications: ${drug.contraindications}\n")
            append("Interactions: ${drug.drugInteractions}\n")
            append("Precautions: ${drug.precautions}\n")
        }

        return runWithFallback(primaryTextModel, fallbackTextModel) { model, _ ->
            val sb = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                chunk.text?.let { sb.append(it) }
            }
            sb.toString()
        }
    }

    override suspend fun analyzeInteractions(
        drugNames: List<String>,
        targetLanguage: String,
    ): List<DrugInteractionWarning> {
        if (drugNames.size < 2) return emptyList()
        val prompt = "Evaluate clinically established drug-drug interactions among: ${drugNames.joinToString(", ")}. " +
            "Only report real, well-documented pharmacological interactions with severity, English and Arabic summaries, management advice, and standard reference source (e.g. FDA Label / Stockley / Lexicomp)."

        val rawJson = runWithFallback(primaryInteractionsModel, fallbackInteractionsModel) { model, _ ->
            val sb = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                chunk.text?.let { sb.append(it) }
            }
            sb.toString()
        }
        if (rawJson.isBlank()) return emptyList()

        return PrescriptionJsonParser.parseInteractionsResponse(rawJson)
    }
}
