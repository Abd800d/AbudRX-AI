package com.example.core

import java.net.URI

object UrlSecurityValidator {

    fun isValidHttpsUrl(rawUrl: String?): Boolean {
        val candidate = rawUrl?.trim().orEmpty()
        if (candidate.isBlank()) return false
        if (candidate.any { it.isWhitespace() || it.isISOControl() }) return false
        return try {
            val uri = URI(candidate)
            val scheme = uri.scheme ?: return false
            val host = uri.host ?: return false
            scheme.equals("https", ignoreCase = true) &&
                host.isNotBlank() &&
                uri.userInfo == null
        } catch (_: Exception) {
            false
        }
    }

    fun sanitizeHttpsUrlOrNull(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        return if (isValidHttpsUrl(trimmed)) trimmed else null
    }
}

object DiagnosticLogSanitizer {

    fun maskUserId(uid: String?): String? {
        val trimmed = uid?.trim().orEmpty()
        if (trimmed.isBlank()) return null
        return if (trimmed.length <= 4) "***" else "${trimmed.take(4)}***"
    }

    fun sanitizeFirestorePath(path: String?): String? {
        val raw = path?.trim().orEmpty()
        if (raw.isBlank()) return null
        val segments = raw.split('/').toMutableList()
        if (segments.size >= 2 && segments[0] == "users") {
            segments[1] = maskUserId(segments[1]) ?: "***"
        }
        return segments.joinToString("/")
    }

    fun buildRedactedDiagnosticJson(
        errorMessage: String?,
        operationType: String,
        path: String?,
        isSignedIn: Boolean,
        isEmailVerified: Boolean?,
        providerIds: List<String>,
        uid: String?,
    ): String {
        val maskedUid = maskUserId(uid)
        val maskedPath = sanitizeFirestorePath(path)
        val safeProviders = providerIds.joinToString(",") { "\"${escapeJson(it)}\"" }
        return buildString {
            append('{')
            append("\"error\":${jsonNullable(errorMessage)},")
            append("\"operationType\":\"${escapeJson(operationType)}\",")
            append("\"path\":${jsonNullable(maskedPath)},")
            append("\"authInfo\":{")
            append("\"authenticated\":$isSignedIn,")
            append("\"userIdMasked\":${jsonNullable(maskedUid)},")
            append("\"emailVerified\":${isEmailVerified?.toString() ?: "null"},")
            append("\"providerIds\":[$safeProviders]")
            append('}')
            append('}')
        }
    }

    private fun jsonNullable(value: String?): String =
        if (value == null) "null" else "\"${escapeJson(value)}\""

    private fun escapeJson(value: String): String = buildString(value.length) {
        value.forEach { ch ->
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }
}
