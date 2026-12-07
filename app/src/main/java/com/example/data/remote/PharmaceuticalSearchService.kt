package com.example.data.remote

import android.util.Log
import com.example.core.PureJson
import com.example.data.model.DrugRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

interface OfficialDrugSearchGateway {
    suspend fun searchOfficialOnlineDatabases(
        query: String,
        existingSeed: DrugRecord? = null,
    ): OnlineDrugFetchResult
}

class PharmaceuticalSearchService : OfficialDrugSearchGateway {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private fun encode(value: String): String = URLEncoder.encode(value.trim(), "UTF-8")

    private fun getRawOrNull(url: String): String? {
        return try {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", "AbudRX-AI-Android/1.0")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w("PharmaSearch", "HTTP ${response.code} for $url")
                    return null
                }
                response.body?.string()?.takeIf { it.isNotBlank() }
            }
        } catch (e: Exception) {
            Log.w("PharmaSearch", "Request failed for $url: ${e.message}")
            null
        }
    }

    private fun hasResultsArray(raw: String?, arrayKey: String = "results"): Boolean {
        if (raw.isNullOrBlank()) return false
        val obj = PureJson.parseObject(raw) ?: return false
        val arr = obj[arrayKey] as? List<*>
        return !arr.isNullOrEmpty()
    }

    override suspend fun searchOfficialOnlineDatabases(
        query: String,
        existingSeed: DrugRecord?,
    ): OnlineDrugFetchResult = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            return@withContext OnlineDrugFetchResult(
                drugRecord = null,
                retrievedProducts = emptyList(),
                retrievedFromApis = emptyList(),
                errorMessage = "Query is empty",
                errorCode = DrugFetchErrorCode.EMPTY_QUERY,
            )
        }

        val searchTerms = OfficialDrugApiParser.buildSearchTerms(trimmed, existingSeed)
        val primaryTerm = searchTerms.firstOrNull() ?: trimmed
        val todayIso = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        // Execute official regulatory lookups concurrently across FDA, Drugs@FDA, NDC, DailyMed, RxNorm, and PubMed
        coroutineScope {
            val fdaLabelDeferred = async {
                for (term in searchTerms.take(3)) {
                    val fdaUrl = "https://api.fda.gov/drug/label.json?search=" +
                        encode("(openfda.generic_name:\"$term\" OR openfda.brand_name:\"$term\" OR active_ingredient:\"$term\")") +
                        "&limit=3"
                    val raw = getRawOrNull(fdaUrl)
                    if (hasResultsArray(raw, "results")) return@async raw
                }
                null
            }

            val drugsFdaDeferred = async {
                for (term in searchTerms.take(2)) {
                    val url = "https://api.fda.gov/drug/drugsfda.json?search=" +
                        encode("(openfda.generic_name:\"$term\" OR openfda.brand_name:\"$term\" OR products.brand_name:\"$term\" OR products.active_ingredients.name:\"$term\")") +
                        "&limit=5"
                    val raw = getRawOrNull(url)
                    if (hasResultsArray(raw, "results")) return@async raw
                }
                null
            }

            val ndcDeferred = async {
                for (term in searchTerms.take(2)) {
                    val url = "https://api.fda.gov/drug/ndc.json?search=" +
                        encode("(generic_name:\"$term\" OR brand_name:\"$term\")") +
                        "&limit=5"
                    val raw = getRawOrNull(url)
                    if (raw != null && hasResultsArray(raw, "results")) {
                        val ndcCode = (((PureJson.parseObject(raw)?.get("results") as? List<*>)
                            ?.firstOrNull() as? Map<*, *>)
                            ?.get("product_ndc")?.let { PureJson.cleanNullableString(it) })
                        return@async raw to ndcCode
                    }
                }
                null to null
            }

            val dailyMedDeferred = async {
                var splRaw: String? = null
                for (term in searchTerms.take(2)) {
                    val candidate = getRawOrNull(
                        "https://dailymed.nlm.nih.gov/dailymed/services/v2/spls.json?drug_name=${encode(term)}&pagesize=3"
                    )
                    if (hasResultsArray(candidate, "data")) {
                        splRaw = candidate
                        break
                    }
                }
                val resolvedSpl = splRaw
                var mediaRaw: String? = null
                if (resolvedSpl != null) {
                    val splEntries = (PureJson.parseObject(resolvedSpl)?.get("data") as? List<*>)
                        ?.mapNotNull { it as? Map<*, *> }.orEmpty()
                    val bestSpl = splEntries.maxByOrNull { item ->
                        val title = PureJson.cleanNullableString(item["title"])?.lowercase().orEmpty()
                        var score = 0
                        if (title.startsWith(primaryTerm.lowercase())) score += 80
                        else if (title.contains(primaryTerm.lowercase())) score += 20
                        if (!primaryTerm.contains(" ") && title.contains(" and ")) score -= 50
                        score
                    }
                    val setId = bestSpl?.get("setid")?.toString()?.trim()
                    if (!setId.isNullOrBlank()) {
                        mediaRaw = getRawOrNull("https://dailymed.nlm.nih.gov/dailymed/services/v2/spls/$setId/media.json")
                    }
                }
                splRaw to mediaRaw
            }

            val rxNavDeferred = async {
                var drugsRaw: String? = null
                var relatedRaw: String? = null
                var resolvedCui: String? = null
                for (term in searchTerms.take(2)) {
                    val candidate = getRawOrNull("https://rxnav.nlm.nih.gov/REST/drugs.json?name=${encode(term)}")
                    val groups = candidate?.let { raw ->
                        (PureJson.parseObject(raw)?.get("drugGroup") as? Map<*, *>)
                            ?.get("conceptGroup") as? List<*>
                    }
                    if (!groups.isNullOrEmpty()) {
                        drugsRaw = candidate
                    }
                    val rxcuiRaw = getRawOrNull("https://rxnav.nlm.nih.gov/REST/rxcui.json?name=${encode(term)}&search=2")
                    val rxIds = rxcuiRaw?.let { raw ->
                        (PureJson.parseObject(raw)?.get("idGroup") as? Map<*, *>)
                            ?.get("rxnormId") as? List<*>
                    }
                    val firstCui = rxIds?.firstOrNull()?.toString()?.trim()
                    if (!firstCui.isNullOrBlank()) {
                        resolvedCui = firstCui
                        relatedRaw = getRawOrNull(
                            "https://rxnav.nlm.nih.gov/REST/rxcui/$firstCui/related.json?tty=BN+IN+SBD+SCD"
                        )
                    }
                    if (drugsRaw != null || relatedRaw != null) break
                }
                Triple(drugsRaw, relatedRaw, resolvedCui)
            }

            val pubMedDeferred = async {
                val searchRaw = getRawOrNull(
                    "https://eutils.ncbi.nlm.nih.gov/entrez/eutils/esearch.fcgi?db=pubmed&term=" +
                        encode("$primaryTerm[Title/Abstract] AND pharmacology") +
                        "&retmode=json&retmax=2"
                )
                val ids = searchRaw?.let { raw ->
                    (PureJson.parseObject(raw)?.get("esearchresult") as? Map<*, *>)
                        ?.get("idlist") as? List<*>
                }
                val idCsv = ids?.mapNotNull { PureJson.cleanNullableString(it) }?.joinToString(",")
                val summaryRaw = if (!idCsv.isNullOrBlank()) {
                    getRawOrNull(
                        "https://eutils.ncbi.nlm.nih.gov/entrez/eutils/esummary.fcgi?db=pubmed&id=$idCsv&retmode=json"
                    )
                } else null
                searchRaw to summaryRaw
            }

            val fdaLabelRaw = fdaLabelDeferred.await()
            val drugsFdaRaw = drugsFdaDeferred.await()
            val (ndcRaw, firstProductNdc) = ndcDeferred.await()
            val (dailyMedSplRaw, dailyMedMediaRaw) = dailyMedDeferred.await()
            val (rxDrugsRaw, rxRelatedRaw, firstRxCui) = rxNavDeferred.await()
            val (pubSearchRaw, pubSummaryRaw) = pubMedDeferred.await()

            // MedlinePlus Connect live query requires a verified RxCUI or NDC code
            val medlinePlusRaw = run {
                var resolvedMedline: String? = null
                if (!firstRxCui.isNullOrBlank()) {
                    val url = OfficialDrugApiParser.buildMedlinePlusConnectUrl(
                        codeSystemOid = OfficialDrugApiParser.MEDLINE_PLUS_RXNORM_OID,
                        code = firstRxCui,
                        displayName = primaryTerm,
                    )
                    val candidate = url?.let(::getRawOrNull)
                    if (OfficialDrugApiParser.parseMedlinePlusEntries(candidate).isNotEmpty()) {
                        resolvedMedline = candidate
                    }
                }
                if (resolvedMedline == null && !firstProductNdc.isNullOrBlank()) {
                    val url = OfficialDrugApiParser.buildMedlinePlusConnectUrl(
                        codeSystemOid = OfficialDrugApiParser.MEDLINE_PLUS_NDC_OID,
                        code = firstProductNdc,
                        displayName = primaryTerm,
                    )
                    val candidate = url?.let(::getRawOrNull)
                    if (OfficialDrugApiParser.parseMedlinePlusEntries(candidate).isNotEmpty()) {
                        resolvedMedline = candidate
                    }
                }
                resolvedMedline
            }

            OfficialDrugApiParser.mergeOfficialResponses(
                query = trimmed,
                verifiedDateIso = todayIso,
                existingSeed = existingSeed,
                fdaLabelJsonRaw = fdaLabelRaw,
                drugsFdaJsonRaw = drugsFdaRaw,
                openFdaNdcJsonRaw = ndcRaw,
                dailyMedSplJsonRaw = dailyMedSplRaw,
                dailyMedMediaJsonRaw = dailyMedMediaRaw,
                rxNavDrugsJsonRaw = rxDrugsRaw,
                rxNavRelatedJsonRaw = rxRelatedRaw,
                medlinePlusJsonRaw = medlinePlusRaw,
                pubMedSearchJsonRaw = pubSearchRaw,
                pubMedSummaryJsonRaw = pubSummaryRaw,
            )
        }
    }
}
