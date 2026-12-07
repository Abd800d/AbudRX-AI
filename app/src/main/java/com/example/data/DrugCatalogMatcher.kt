package com.example.data

import com.example.data.local.CommercialProductEntity
import com.example.data.model.DrugRecord

enum class SearchMatchFilter {
    ALL,
    GENERIC_TO_BRAND,
    BRAND_TO_GENERIC,
}

enum class SearchMatchKind {
    ALL_CATALOG,
    GENERIC,
    ARABIC_GENERIC,
    ACTIVE_INGREDIENT,
    BRAND,
    ARABIC_BRAND,
    MANUFACTURER,
    STRENGTH,
    DOSAGE_FORM,
    DRUG_CLASS,
}

data class DrugSearchMatch(
    val drug: DrugRecord,
    val matchingProducts: List<CommercialProductEntity>,
    val matchKind: SearchMatchKind,
    val matchedTerm: String,
    val score: Int,
)

/**
 * Pure-Kotlin pharmaceutical search & equivalence matcher supporting:
 * - Generic -> Brand & Brand -> Generic matching (English & Arabic)
 * - Active ingredient, manufacturer, strength, dosage form, and drug class lookup
 * - Multi-token queries (e.g. "Augmentin 1 g", "Shaphaco 500 mg", "فلاجيل 500")
 * - INN / USAN bilingual equivalence without fabricating drug records
 */
object DrugCatalogMatcher {

    private val innUsanSynonyms = mapOf(
        "paracetamol" to "acetaminophen",
        "acetaminophen" to "paracetamol",
        "salbutamol" to "albuterol",
        "albuterol" to "salbutamol",
        "adrenaline" to "epinephrine",
        "epinephrine" to "adrenaline",
        "frusemide" to "furosemide",
        "furosemide" to "frusemide",
        "lignocaine" to "lidocaine",
        "lidocaine" to "lignocaine",
        "aciclovir" to "acyclovir",
        "acyclovir" to "aciclovir",
        "amoxycillin" to "amoxicillin",
        "amoxicillin" to "amoxycillin",
    )

    private val easternArabicDigits = mapOf(
        '٠' to '0', '١' to '1', '٢' to '2', '٣' to '3', '٤' to '4',
        '٥' to '5', '٦' to '6', '٧' to '7', '٨' to '8', '٩' to '9',
    )

    fun normalizeQueryText(input: String): String {
        val mapped = buildString(input.length) {
            for (c in input.trim().lowercase()) {
                append(easternArabicDigits[c] ?: c)
            }
        }
        return mapped.replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Splits catalog list strings safely while preserving corporate suffixes like ", Inc.", ", LLC", ", Ltd.".
     */
    fun splitCatalogList(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        if (raw.contains(';')) {
            return raw.split(';').map { it.trim() }.filter { it.isNotBlank() }.distinct()
        }
        val protected = raw.replace(
            Regex(",\\s*(Inc\\.?|LLC|Ltd\\.?|Co\\.?|Corp\\.?|LP|PLC|GmbH|S\\.A\\.)", RegexOption.IGNORE_CASE),
            "@@$1"
        )
        return protected.split(',')
            .map { it.replace("@@", ", ").trim() }
            .filter { it.isNotBlank() }
            .distinct()
    }

    fun searchAndRank(
        rawQuery: String,
        drugs: List<DrugRecord>,
        commercialProducts: List<CommercialProductEntity>,
        filter: SearchMatchFilter = SearchMatchFilter.ALL,
    ): List<DrugSearchMatch> {
        val productsByDrug = commercialProducts.groupBy { it.drugKey }
        val normalized = normalizeQueryText(rawQuery)

        if (normalized.isBlank()) {
            return drugs.sortedBy { it.genericName.lowercase() }.map { drug ->
                DrugSearchMatch(
                    drug = drug,
                    matchingProducts = productsByDrug[drug.drugKey].orEmpty(),
                    matchKind = SearchMatchKind.ALL_CATALOG,
                    matchedTerm = drug.genericName,
                    score = 1,
                )
            }
        }

        val tokens = tokenize(normalized)
        val results = mutableListOf<DrugSearchMatch>()

        for (drug in drugs) {
            val prods = productsByDrug[drug.drugKey].orEmpty()
            val evaluated = evaluateDrugMatch(normalized, tokens, drug, prods, filter)
            if (evaluated != null) {
                results.add(evaluated)
            }
        }

        return results.sortedWith(
            compareByDescending<DrugSearchMatch> { it.score }
                .thenBy { it.drug.genericName.lowercase() }
        )
    }

    private fun tokenize(normalized: String): List<String> {
        val rawTokens = normalized.split(Regex("[\\s/,+()-]+"))
            .map { it.trim() }
            .filter { it.isNotBlank() }
        return if (rawTokens.isEmpty()) listOf(normalized) else rawTokens.distinct()
    }

    private fun expandTokenVariants(token: String): List<String> {
        val synonym = innUsanSynonyms[token]
        return if (synonym != null) listOf(token, synonym) else listOf(token)
    }

    private fun tokenMatchesCorpus(token: String, corpus: String): Boolean {
        val variants = expandTokenVariants(token)
        return variants.any { v ->
            corpus.contains(v) ||
                // Support compact dosage matching like "500mg" vs "500 mg"
                corpus.replace(" ", "").contains(v.replace(" ", ""))
        }
    }

    private fun evaluateDrugMatch(
        normalizedQuery: String,
        tokens: List<String>,
        drug: DrugRecord,
        products: List<CommercialProductEntity>,
        filter: SearchMatchFilter,
    ): DrugSearchMatch? {
        val genericLower = normalizeQueryText(drug.genericName)
        val genericArLower = normalizeQueryText(drug.genericNameAr)
        val activeLower = normalizeQueryText(drug.activeIngredient)
        val brandLowers = drug.brandNames.map { normalizeQueryText(it) }
        val prodBrands = products.map { normalizeQueryText(it.brandName) }
        val prodBrandsAr = products.map { normalizeQueryText(it.brandNameAr) }
        val manufacturers = (drug.manufacturers + products.map { it.manufacturer })
            .map { normalizeQueryText(it) }
            .distinct()
        val strengths = (drug.strengths + products.map { it.strength })
            .map { normalizeQueryText(it) }
            .distinct()
        val dosageForms = (drug.dosageForms + products.map { it.dosageForm })
            .map { normalizeQueryText(it) }
            .distinct()
        val classes = listOf(drug.pharmaceuticalClass, drug.therapeuticClass)
            .map { normalizeQueryText(it) }
        val countries = (listOf(drug.countryOfManufacture) + products.map { it.country })
            .map { normalizeQueryText(it) }
            .distinct()

        val fullCorpus = buildString {
            append(genericLower).append(' ')
            append(genericArLower).append(' ')
            append(activeLower).append(' ')
            brandLowers.forEach { append(it).append(' ') }
            prodBrands.forEach { append(it).append(' ') }
            prodBrandsAr.forEach { append(it).append(' ') }
            manufacturers.forEach { append(it).append(' ') }
            strengths.forEach { append(it).append(' ') }
            dosageForms.forEach { append(it).append(' ') }
            classes.forEach { append(it).append(' ') }
            countries.forEach { append(it).append(' ') }
        }

        val allTokensMatch = tokens.all { tokenMatchesCorpus(it, fullCorpus) }
        if (!allTokensMatch) return null

        // Determine primary match kind and score
        var bestScore = 0
        var bestKind = SearchMatchKind.DRUG_CLASS
        var matchedTerm = drug.genericName

        val exactOrPrefixBrand = (brandLowers + prodBrands).firstOrNull { b ->
            b == normalizedQuery || b.startsWith(normalizedQuery) || tokens.any { t -> b == t || b.startsWith(t) && t.length >= 3 }
        }
        val exactOrPrefixArabicBrand = prodBrandsAr.firstOrNull { b ->
            b == normalizedQuery || b.contains(normalizedQuery) || tokens.any { t -> b.contains(t) }
        }
        val exactOrPrefixGeneric = genericLower == normalizedQuery ||
            genericLower.startsWith(normalizedQuery) ||
            tokens.any { t -> expandTokenVariants(t).any { v -> genericLower == v || (v.length >= 3 && genericLower.contains(v)) } }
        val matchesArabicGeneric = genericArLower.isNotBlank() && (
            genericArLower.contains(normalizedQuery) || tokens.any { genericArLower.contains(it) }
            )
        val matchesIngredient = activeLower.isNotBlank() && (
            activeLower.contains(normalizedQuery) ||
                tokens.any { t -> expandTokenVariants(t).any { v -> v.length >= 3 && activeLower.contains(v) } }
            )
        val matchedManufacturer = manufacturers.firstOrNull { m ->
            m.contains(normalizedQuery) || tokens.any { t -> t.length >= 3 && m.contains(t) }
        }
        val matchedStrength = strengths.firstOrNull { s ->
            val compactS = s.replace(" ", "")
            s.contains(normalizedQuery) || compactS.contains(normalizedQuery.replace(" ", "")) ||
                tokens.any { t -> compactS.contains(t.replace(" ", "")) }
        }
        val matchedForm = dosageForms.firstOrNull { f ->
            f.contains(normalizedQuery) || tokens.any { t -> t.length >= 3 && f.contains(t) }
        }

        // Apply SearchMatchFilter constraints cleanly
        when (filter) {
            SearchMatchFilter.GENERIC_TO_BRAND -> {
                if (!exactOrPrefixGeneric && !matchesArabicGeneric && !matchesIngredient) return null
            }
            SearchMatchFilter.BRAND_TO_GENERIC -> {
                if (exactOrPrefixBrand == null && exactOrPrefixArabicBrand == null) return null
            }
            SearchMatchFilter.ALL -> Unit
        }

        when {
            filter == SearchMatchFilter.BRAND_TO_GENERIC ||
                (exactOrPrefixBrand != null && !exactOrPrefixGeneric) ||
                (exactOrPrefixArabicBrand != null && !matchesArabicGeneric) -> {
                if (exactOrPrefixArabicBrand != null) {
                    bestKind = SearchMatchKind.ARABIC_BRAND
                    matchedTerm = products.firstOrNull {
                        normalizeQueryText(it.brandNameAr) == exactOrPrefixArabicBrand
                    }?.brandNameAr ?: exactOrPrefixArabicBrand
                    bestScore = if (exactOrPrefixArabicBrand == normalizedQuery) 120 else 100
                } else {
                    val origBrand = products.firstOrNull {
                        normalizeQueryText(it.brandName) == exactOrPrefixBrand
                    }?.brandName ?: drug.brandNames.firstOrNull {
                        normalizeQueryText(it) == exactOrPrefixBrand
                    } ?: exactOrPrefixBrand.orEmpty()
                    bestKind = SearchMatchKind.BRAND
                    matchedTerm = origBrand
                    bestScore = if (exactOrPrefixBrand == normalizedQuery) 120 else 100
                }
            }
            exactOrPrefixGeneric -> {
                bestKind = SearchMatchKind.GENERIC
                matchedTerm = drug.genericName
                bestScore = if (genericLower == normalizedQuery) 125 else 105
            }
            matchesArabicGeneric -> {
                bestKind = SearchMatchKind.ARABIC_GENERIC
                matchedTerm = drug.genericNameAr
                bestScore = if (genericArLower == normalizedQuery) 125 else 105
            }
            matchesIngredient -> {
                bestKind = SearchMatchKind.ACTIVE_INGREDIENT
                matchedTerm = drug.activeIngredient
                bestScore = 90
            }
            exactOrPrefixBrand != null -> {
                bestKind = SearchMatchKind.BRAND
                matchedTerm = exactOrPrefixBrand
                bestScore = 88
            }
            matchedManufacturer != null -> {
                bestKind = SearchMatchKind.MANUFACTURER
                matchedTerm = (drug.manufacturers + products.map { it.manufacturer })
                    .firstOrNull { normalizeQueryText(it) == matchedManufacturer } ?: matchedManufacturer
                bestScore = 75
            }
            matchedForm != null -> {
                bestKind = SearchMatchKind.DOSAGE_FORM
                matchedTerm = (drug.dosageForms + products.map { it.dosageForm })
                    .firstOrNull { normalizeQueryText(it) == matchedForm } ?: matchedForm
                bestScore = 65
            }
            matchedStrength != null -> {
                bestKind = SearchMatchKind.STRENGTH
                matchedTerm = (drug.strengths + products.map { it.strength })
                    .firstOrNull { normalizeQueryText(it) == matchedStrength } ?: matchedStrength
                bestScore = 60
            }
            else -> {
                bestKind = SearchMatchKind.DRUG_CLASS
                matchedTerm = drug.pharmaceuticalClass.ifBlank { drug.therapeuticClass }
                bestScore = 50
            }
        }

        // Filter matching commercial products if query targets specific brand/manufacturer/strength
        val matchingProds = products.filter { p ->
            val pText = normalizeQueryText(
                "${p.brandName} ${p.brandNameAr} ${p.manufacturer} ${p.strength} ${p.dosageForm} ${p.country}"
            )
            tokens.any { tokenMatchesCorpus(it, pText) }
        }.ifEmpty { products }

        return DrugSearchMatch(
            drug = drug,
            matchingProducts = matchingProds,
            matchKind = bestKind,
            matchedTerm = matchedTerm,
            score = bestScore,
        )
    }
}
