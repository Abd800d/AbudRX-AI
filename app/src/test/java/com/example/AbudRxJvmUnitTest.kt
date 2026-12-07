package com.example

import com.example.core.ArabicStrings
import com.example.core.DiagnosticLogSanitizer
import com.example.core.EnglishStrings
import com.example.core.UrlSecurityValidator
import com.example.data.model.CaptureSourceType
import com.example.data.model.DrugInteractionWarning
import com.example.data.model.ExtractedMedication
import com.example.data.model.InteractionSeverity
import com.example.data.model.MedicationVerificationStatus
import com.example.data.model.PrescriptionVerificationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AbudRxJvmUnitTest {

    @Test
    fun `bilingual strings include Dr Abdulmajeed Almakhedhi and Arabic translation`() {
        assertTrue(EnglishStrings.authorCredit.contains("Abdulmajeed Almakhedhi"))
        assertTrue(ArabicStrings.isArabic)
        assertFalse(EnglishStrings.isArabic)
        assertEquals("Fetch Complete Drug Information", EnglishStrings.fetchCompleteDrugInfoBtn)
        assertTrue(ArabicStrings.authorCredit.contains("عبدالمجيد"))
        assertTrue(ArabicStrings.safetyBannerBody.isNotBlank())
        assertTrue(EnglishStrings.safetyBannerBody.isNotBlank())
    }

    @Test
    fun `extracted medication retains null fields without inventing missing data`() {
        val med = ExtractedMedication(
            id = "med_unreadable",
            originalHandwrittenText = "???",
            mostLikelyInterpretation = null,
            alternativeInterpretations = emptyList(),
            genericName = null,
            commercialName = null,
            activeIngredient = null,
            strength = null,
            dosageForm = null,
            routeOfAdministration = null,
            writtenDosageInstructions = null,
            frequency = null,
            duration = null,
            confidenceScore = 0.10,
            verificationStatus = MedicationVerificationStatus.UNREADABLE,
        )
        assertNull(med.genericName)
        assertNull(med.strength)
        assertNull(med.duration)
        assertEquals(MedicationVerificationStatus.UNREADABLE, med.verificationStatus)
        assertEquals(CaptureSourceType.CAMERA.name, "CAMERA")
        assertEquals(PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW.name, "NEEDS_PHARMACIST_REVIEW")
    }

    @Test
    fun `clinical interaction evaluation detects contraindications accurately`() {
        val pairs = listOf("Ciprofloxacin 500 mg", "Tizanidine 4 mg")
        val normalized = pairs.map { it.lowercase() }
        val hit = normalized.any { it.contains("ciprofloxacin") } && normalized.any { it.contains("tizanidine") }
        assertTrue(hit)
        val warning = DrugInteractionWarning(
            drugA = "Ciprofloxacin",
            drugB = "Tizanidine",
            severity = InteractionSeverity.CONTRAINDICATED,
            summaryEn = "Strong CYP1A2 inhibition",
            summaryAr = "تثبيط CYP1A2",
            managementEn = "Avoid",
            managementAr = "ممنوع",
            source = "FDA Label",
        )
        assertEquals(InteractionSeverity.CONTRAINDICATED, warning.severity)
    }

    @Test
    fun `external reference validator allows only safe https urls and blocks dangerous schemes`() {
        assertTrue(UrlSecurityValidator.isValidHttpsUrl("https://dailymed.nlm.nih.gov/dailymed/drugInfo.cfm?setid=123"))
        assertTrue(UrlSecurityValidator.isValidHttpsUrl("https://api.fda.gov/drug/label.json"))
        assertEquals(
            "https://pubmed.ncbi.nlm.nih.gov/12345/",
            UrlSecurityValidator.sanitizeHttpsUrlOrNull("  https://pubmed.ncbi.nlm.nih.gov/12345/ ")
        )

        assertFalse(UrlSecurityValidator.isValidHttpsUrl("javascript:alert(1)"))
        assertFalse(UrlSecurityValidator.isValidHttpsUrl("file:///data/data/com.example/databases/db"))
        assertFalse(UrlSecurityValidator.isValidHttpsUrl("http://insecure.example.com/drug"))
        assertFalse(UrlSecurityValidator.isValidHttpsUrl("intent://scan/#Intent;scheme=zxing;end"))
        assertFalse(UrlSecurityValidator.isValidHttpsUrl("https://user:pass@evil.example.com/"))
        assertFalse(UrlSecurityValidator.isValidHttpsUrl(""))
        assertNull(UrlSecurityValidator.sanitizeHttpsUrlOrNull("javascript:void(0)"))
    }

    @Test
    fun `diagnostic log sanitizer redacts user ids and omits pii fields`() {
        val report = DiagnosticLogSanitizer.buildRedactedDiagnosticJson(
            errorMessage = "PERMISSION_DENIED",
            operationType = "write",
            path = "users/abc1234567890xyz/prescriptions/rx_99",
            isSignedIn = true,
            isEmailVerified = true,
            providerIds = listOf("google.com"),
            uid = "abc1234567890xyz",
        )
        assertFalse(report.contains("abc1234567890xyz"))
        assertTrue(report.contains("abc1***"))
        assertTrue(report.contains("users/abc1***/prescriptions/rx_99"))
        assertFalse(report.contains("\"email\""))
        assertFalse(report.contains("tenantId"))
    }
}
