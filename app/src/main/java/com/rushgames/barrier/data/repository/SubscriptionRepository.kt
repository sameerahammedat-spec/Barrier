package com.rushgames.barrier.data.repository

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import com.rushgames.barrier.billing.SubscriptionAccessStatus
import com.rushgames.barrier.billing.SubscriptionEntitlement
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import com.google.android.gms.tasks.Task
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SubscriptionRepository @Inject constructor(
    private val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore,
    private val functions: FirebaseFunctions
) {
    suspend fun verifyPurchase(purchaseToken: String, productId: String): SubscriptionEntitlement {
        check(auth.currentUser != null) { "Sign in to activate your subscription." }
        val response = functions.getHttpsCallable("verifyBarrierSubscription")
            .call(mapOf("purchaseToken" to purchaseToken, "productId" to productId))
            .awaitResult()
        val data = response.data as? Map<*, *>
            ?: error("The subscription verification response was empty.")
        return data.toEntitlement()
    }

    fun observeCurrentEntitlement(): Flow<SubscriptionEntitlement> = callbackFlow {
        val uid = auth.currentUser?.uid
        if (uid == null) {
            trySend(SubscriptionEntitlement())
            close()
            return@callbackFlow
        }
        val registration = firestore.collection("users").document(uid)
            .collection("entitlement").document("current")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                } else {
                    trySend(snapshot?.data?.toEntitlement() ?: SubscriptionEntitlement())
                }
            }
        awaitClose { registration.remove() }
    }

    private fun Map<*, *>.toEntitlement() = SubscriptionEntitlement(
        status = when (this["status"] as? String) {
            "TRIAL" -> SubscriptionAccessStatus.TRIAL
            "ACTIVE" -> SubscriptionAccessStatus.ACTIVE
            "CANCELED_BUT_VALID" -> SubscriptionAccessStatus.CANCELED_BUT_VALID
            "GRACE_PERIOD" -> SubscriptionAccessStatus.GRACE_PERIOD
            "PENDING" -> SubscriptionAccessStatus.PENDING
            "ON_HOLD" -> SubscriptionAccessStatus.ON_HOLD
            "PAUSED" -> SubscriptionAccessStatus.PAUSED
            "EXPIRED" -> SubscriptionAccessStatus.EXPIRED
            "REVOKED" -> SubscriptionAccessStatus.REVOKED
            else -> SubscriptionAccessStatus.UNKNOWN
        },
        productId = this["productId"] as? String,
        expiresAtEpochMillis = (this["expiresAtEpochMillis"] as? Number)?.toLong(),
        verifiedAtEpochMillis = (this["verifiedAtEpochMillis"] as? Number)?.toLong()
    )

    private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
        addOnCompleteListener { task ->
            if (!continuation.isActive) return@addOnCompleteListener
            if (task.isSuccessful) continuation.resume(task.result)
            else continuation.resumeWithException(task.exception ?: IllegalStateException("Firebase request failed."))
        }
    }
}
