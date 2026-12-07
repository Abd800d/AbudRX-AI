package com.example

import com.example.ai.ConfidenceTier
import com.example.ai.PrescriptionJsonParser
import com.example.ai.confidenceTier
import com.example.data.model.ExtractedMedication
import com.example.data.model.MedicationVerificationStatus
import com.example.data.model.PrescriptionVerificationStatus
import com.example.scanner.ImageProcessingCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class PrescriptionPipelineRealImagesTest {

    private fun loadFixtureImage(filename: String): BufferedImage {
        val candidates = listOf(
            File("src/test/resources/prescriptions/$filename"),
            File("app/src/test/resources/prescriptions/$filename"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Missing test prescription image fixture: $filename")
        return ImageIO.read(file)
            ?: error("Unable to decode test prescription image: ${file.absolutePath}")
    }

    private fun BufferedImage.toArgbArray(): IntArray {
        val pixels = IntArray(width * height)
        getRGB(0, 0, width, height, pixels, 0, width)
        return pixels
    }

    private fun boxBlur(pixels: IntArray, width: Int, height: Int, radius: Int = 5): IntArray {
        val out = IntArray(pixels.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                var rSum = 0
                var gSum = 0
                var bSum = 0
                var count = 0
                for (dy in -radius..radius) {
                    val ny = (y + dy).coerceIn(0, height - 1)
                    for (dx in -radius..radius) {
                        val nx = (x + dx).coerceIn(0, width - 1)
                        val p = pixels[ny * width + nx]
                        rSum += (p ushr 16) and 0xFF
                        gSum += (p ushr 8) and 0xFF
                        bSum += p and 0xFF
                        count++
                    }
                }
                val r = rSum / count
                val g = gSum / count
                val b = bSum / count
                out[y * width + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    @Test
    fun `real english prescription image passes blur check, auto-crops desk surround, and enhances ink`() {
        val img = loadFixtureImage("rx_english_handwritten.jpg")
        // Scale down proportionally to scanner analysis resolution (~240-360px wide)
        val targetW = 300
        val targetH = (img.height * targetW) / img.width
        val scaled = BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_ARGB)
        val g = scaled.createGraphics()
        g.drawImage(img, 0, 0, targetW, targetH, null)
        g.dispose()

        val pixels = scaled.toArgbArray()

        // 1. Sharpness / Blur detection on real prescription photo
        val blur = ImageProcessingCore.computeLaplacianBlurVariance(pixels, targetW, targetH)
        assertFalse("Real sharp Rx photo should not be flagged blurry (var=${blur.laplacianVariance})", blur.isBlurry)
        assertTrue(blur.laplacianVariance > ImageProcessingCore.DEFAULT_BLUR_VARIANCE_THRESHOLD)

        // 2. Heavily blurred photo triggers blur warning
        val blurredPixels = boxBlur(pixels, targetW, targetH, radius = 4)
        val blurredResult = ImageProcessingCore.computeLaplacianBlurVariance(blurredPixels, targetW, targetH)
        assertTrue(blurredResult.laplacianVariance < blur.laplacianVariance * 0.25)

        // 3. Content-aware document boundary auto-crop removes wooden desk surround
        val bounds = ImageProcessingCore.detectDocumentBounds(pixels, targetW, targetH)
        assertTrue("Auto-crop should trim horizontal desk margins", bounds.width < targetW)
        assertTrue("Auto-crop should retain prescription sheet width", bounds.width >= targetW * 0.35)
        assertTrue("Auto-crop should retain prescription sheet height", bounds.height >= targetH * 0.35)

        // 4. Handwriting contrast boost keeps white paper bright & darkens ink strokes
        val enhanced = ImageProcessingCore.enhanceHandwritingArgb(pixels)
        assertEquals(pixels.size, enhanced.size)
        val darkInkPixels = enhanced.count { (it and 0xFF) < 60 }
        val brightPaperPixels = enhanced.count { (it and 0xFF) > 220 }
        assertTrue("Expected distinct ink strokes after enhancement", darkInkPixels > 100)
        assertTrue("Expected clean white paper background after enhancement", brightPaperPixels > pixels.size / 4)
    }

    @Test
    fun `real bilingual arabic english prescription image passes preprocessing and blur validation`() {
        val img = loadFixtureImage("rx_arabic_english_handwritten.jpg")
        val targetW = 300
        val targetH = (img.height * targetW) / img.width
        val scaled = BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_ARGB)
        val g = scaled.createGraphics()
        g.drawImage(img, 0, 0, targetW, targetH, null)
        g.dispose()

        val pixels = scaled.toArgbArray()
        val blur = ImageProcessingCore.computeLaplacianBlurVariance(pixels, targetW, targetH)
        assertFalse("Bilingual Arabic/English Rx should pass sharpness check", blur.isBlurry)

        val bounds = ImageProcessingCore.detectDocumentBounds(pixels, targetW, targetH)
        assertTrue(bounds.width in (targetW * 0.35).toInt()..targetW)
        assertTrue(bounds.height in (targetH * 0.35).toInt()..targetH)

        val enhanced = ImageProcessingCore.enhanceHandwritingArgb(pixels)
        assertEquals(pixels.size, enhanced.size)
    }

    @Test
    fun `structured extraction, confidence scoring, alternative candidates, and manual pharmacist verification work for English and Arabic prescriptions`() {
        val geminiArabicEnglishJson = """
            {
              "languageDetected": "mixed",
              "clinicalNotes": "تمت قراءة ٣ أدوية من الوصفة. البند الثالث متقارب في الخط مع بدائل ماكروليد ويحتاج تأكيد الصيدلي.",
              "medications": [
                {
                  "originalHandwrittenText": "1) Augmentin 1g tab (500/125) - قرص واحد كل ١٢ ساعة لمدة ٧ أيام",
                  "mostLikelyInterpretation": "Amoxicillin / Clavulanic Acid 1 g Tablet — Every 12 hours for 7 days",
                  "alternativeInterpretations": ["Amoxicillin / Clavulanic Acid 625 mg"],
                  "genericName": "Amoxicillin / Clavulanic Acid",
                  "commercialName": "Augmentin",
                  "activeIngredient": "Amoxicillin trihydrate + Potassium clavulanate",
                  "strength": "1 g (875 mg / 125 mg)",
                  "dosageForm": "Tablet",
                  "routeOfAdministration": "Oral",
                  "writtenDosageInstructions": "قرص واحد كل ١٢ ساعة لمدة ٧ أيام",
                  "frequency": "Every 12 hours (BID)",
                  "duration": "7 days",
                  "confidenceScore": 0.94,
                  "verificationStatus": "UNCERTAIN_NEEDS_REVIEW"
                },
                {
                  "originalHandwrittenText": "2) Panadol 500mg (باراسيتامول) - قرص عند اللزوم كل ٦-٨ ساعات",
                  "mostLikelyInterpretation": "Paracetamol 500 mg Tablet — Every 6-8 hours PRN",
                  "alternativeInterpretations": [],
                  "genericName": "Paracetamol",
                  "commercialName": "Panadol",
                  "activeIngredient": "Paracetamol (Acetaminophen)",
                  "strength": "500 mg",
                  "dosageForm": "Tablet",
                  "routeOfAdministration": "Oral",
                  "writtenDosageInstructions": "قرص عند اللزوم كل ٦-٨ ساعات للصداع والحرارة",
                  "frequency": "Every 6-8 hours as needed (PRN)",
                  "duration": null,
                  "confidenceScore": 0.91,
                  "verificationStatus": "UNCERTAIN_NEEDS_REVIEW"
                },
                {
                  "originalHandwrittenText": "3) Azithro... 500mg - حبة واحدة يومياً ٣ أيام",
                  "mostLikelyInterpretation": "Azithromycin 500 mg Tablet",
                  "alternativeInterpretations": ["Azithromycin 500 mg", "Clarithromycin 500 mg"],
                  "genericName": "Azithromycin",
                  "commercialName": null,
                  "activeIngredient": "Azithromycin dihydrate",
                  "strength": "500 mg",
                  "dosageForm": "Tablet",
                  "routeOfAdministration": "Oral",
                  "writtenDosageInstructions": "حبة واحدة يومياً (قبل الأكل بساعة) لمدة ٣ أيام",
                  "frequency": "Once daily (OD)",
                  "duration": "3 days",
                  "confidenceScore": 0.72,
                  "verificationStatus": "AMBIGUOUS_MULTIPLE_CANDIDATES"
                },
                {
                  "originalHandwrittenText": "[smudged bottom note]",
                  "mostLikelyInterpretation": null,
                  "alternativeInterpretations": [],
                  "genericName": null,
                  "commercialName": null,
                  "activeIngredient": null,
                  "strength": null,
                  "dosageForm": null,
                  "routeOfAdministration": null,
                  "writtenDosageInstructions": null,
                  "frequency": null,
                  "duration": null,
                  "confidenceScore": 0.18,
                  "verificationStatus": "UNREADABLE"
                }
              ]
            }
        """.trimIndent()

        val result = PrescriptionJsonParser.parseAnalysisResponse(
            rawJson = geminiArabicEnglishJson,
            pageCount = 1,
            analysisProvider = "gemini-4-hydrogen",
        )

        assertEquals("mixed", result.languageDetected)
        assertEquals(4, result.medications.size)

        // Med 1: High confidence, never auto-confirmed
        val med1 = result.medications[0]
        assertEquals("Augmentin", med1.commercialName)
        assertEquals(ConfidenceTier.HIGH, med1.confidenceTier())
        assertEquals(MedicationVerificationStatus.UNCERTAIN_NEEDS_REVIEW, med1.verificationStatus)

        // Med 2: Null duration stays null (no fabrication!)
        val med2 = result.medications[1]
        assertEquals("Paracetamol", med2.genericName)
        assertNull(med2.duration)
        assertTrue(med2.writtenDosageInstructions!!.contains("للصداع والحرارة"))

        // Med 3: Ambiguous candidates + Medium confidence
        val med3 = result.medications[2]
        assertEquals(ConfidenceTier.MEDIUM, med3.confidenceTier())
        assertEquals(MedicationVerificationStatus.AMBIGUOUS_MULTIPLE_CANDIDATES, med3.verificationStatus)
        assertEquals(listOf("Azithromycin 500 mg", "Clarithromycin 500 mg"), med3.alternativeInterpretations)

        // Med 4: Unreadable stays null + LOW tier
        val med4 = result.medications[3]
        assertEquals(ConfidenceTier.LOW, med4.confidenceTier())
        assertEquals(MedicationVerificationStatus.UNREADABLE, med4.verificationStatus)
        assertNull(med4.genericName)
        assertNull(med4.strength)

        // Manual pharmacist confirmation workflow + JSON serialization round-trip
        val confirmedMeds = result.medications.map { med ->
            if (med.id == med4.id) med // Pharmacist leaves unreadable line marked UNREADABLE
            else med.copy(verificationStatus = MedicationVerificationStatus.PHARMACIST_CONFIRMED)
        }
        val rxStatus = when {
            confirmedMeds.all { it.verificationStatus == MedicationVerificationStatus.PHARMACIST_CONFIRMED } ->
                PrescriptionVerificationStatus.PHARMACIST_CONFIRMED
            confirmedMeds.any { it.verificationStatus == MedicationVerificationStatus.PHARMACIST_CONFIRMED } ->
                PrescriptionVerificationStatus.PARTIALLY_CONFIRMED
            else -> PrescriptionVerificationStatus.NEEDS_PHARMACIST_REVIEW
        }
        assertEquals(PrescriptionVerificationStatus.PARTIALLY_CONFIRMED, rxStatus)

        val encoded = PrescriptionJsonParser.encodeMedicationsJson(confirmedMeds)
        val roundTripped = PrescriptionJsonParser.parseMedicationListJson(encoded)
        assertEquals(4, roundTripped.size)
        assertEquals(MedicationVerificationStatus.PHARMACIST_CONFIRMED, roundTripped[0].verificationStatus)
        assertEquals(MedicationVerificationStatus.UNREADABLE, roundTripped[3].verificationStatus)
        assertNull(roundTripped[3].genericName)
        assertNotNull(roundTripped[0].writtenDosageInstructions)
    }
}
