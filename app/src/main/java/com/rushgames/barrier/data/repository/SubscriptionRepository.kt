package com.rushgames.barrier.data.repository

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.functions.FirebaseFunctions
import com.rushgames.barrier.billing.PlayBillingManager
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
        require(productId == PlayBillingManager.PRODUCT_ID) { "Unsupported subscription product." }
        check(auth.currentUser != null) { "Sign in to activate your subscription." }
        require(purchaseToken.isNotBlank()) { "Google Play returned an empty purchase token." }

        val response = functions.getHttpsCallable("verifyBarrierSubscription")
            .call(mapOf("purchaseToken" to purchaseToken, "productId" to productId))
            .awaitResult()
        val data = response.data as? Map<*, *>
            ?: error("The subscription verification response was empty.")
        return data.toEntitlement()
    }

    /**
     * Follows Firebase account changes for the lifetime of the collector. This
     * prevents a listener created while signed out (or for a previous account)
     * from leaving the UI permanently bound to stale entitlement state.
     */
    fun observeCurrentEntitlement(): Flow<SubscriptionEntitlement> = callbackFlow {
        var registration: ListenerRegistration? = null
        val authListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            registration?.remove()
            registration = null

            val uid = firebaseAuth.currentUser?.uid
            if (uid == null) {
                trySend(SubscriptionEntitlement())
            } else {
                registration = firestore.collection("users").document(uid)
                    .collection("entitlement").document("current")
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            // Fail closed: an unavailable or denied entitlement read
                            // must never preserve a previously observed premium grant.
                            trySend(SubscriptionEntitlement())
                        } else {
                            trySend(snapshot?.data?.toEntitlement() ?: SubscriptionEntitlement())
                        }
                    }
            }
        }

        auth.addAuthStateListener(authListener)
        awaitClose {
            auth.removeAuthStateListener(authListener)
            registration?.remove()
        }
    }

    private fun Map<*, *>.toEntitlement(): SubscriptionEntitlement {
        val productId = this["productId"] as? String
        val status = when (this["status"] as? String) {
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
        }

        // The client accepts access only for Barrier's exact Play product.
        // Missing or unexpected product identifiers fail closed.
        if (productId != PlayBillingManager.PRODUCT_ID) {
            return SubscriptionEntitlement()
        }

        return SubscriptionEntitlement(
            status = status,
            productId = productId,
            expiresAtEpochMillis = (this["expiresAtEpochMillis"] as? Number)?.toLong(),
            verifiedAtEpochMillis = (this["verifiedAtEpochMillis"] as? Number)?.toLong()
        )
    }

    private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
        addOnCompleteListener { task ->
            if (!continuation.isActive) return@addOnCompleteListener
            if (task.isSuccessful) continuation.resume(task.result)
            else continuation.resumeWithException(task.exception ?: IllegalStateException("Firebase request failed."))
        }
    }
}
