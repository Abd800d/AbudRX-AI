package com.example.data.remote

import android.util.Log
import com.example.BuildConfig
import com.example.core.DiagnosticLogSanitizer
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException

enum class OperationType(val value: String) {
    CREATE("create"),
    UPDATE("update"),
    DELETE("delete"),
    LIST("list"),
    GET("get"),
    WRITE("write"),
}

fun handleFirestoreError(
    exception: Throwable,
    operationType: OperationType,
    path: String?,
): String {
    val causes = generateSequence(exception) { it.cause }
    val rootError = causes.firstOrNull { it is FirebaseFirestoreException }
        ?: causes.firstOrNull { it !is CancellationException }
        ?: exception

    val auth = FirebaseAuth.getInstance()
    val currentUser = auth.currentUser
    val providerIds = currentUser?.providerData?.mapNotNull { it.providerId } ?: emptyList()

    val redactedJson = DiagnosticLogSanitizer.buildRedactedDiagnosticJson(
        errorMessage = rootError.message ?: rootError.javaClass.simpleName,
        operationType = operationType.value,
        path = path,
        isSignedIn = currentUser != null,
        isEmailVerified = currentUser?.isEmailVerified,
        providerIds = providerIds,
        uid = currentUser?.uid,
    )

    if (BuildConfig.DEBUG) {
        Log.e("FirestoreError", "Firestore Error: $redactedJson")
    } else {
        Log.w(
            "FirestoreError",
            "Firestore operation=${operationType.value} failed (${rootError.javaClass.simpleName})"
        )
    }
    return redactedJson
}
