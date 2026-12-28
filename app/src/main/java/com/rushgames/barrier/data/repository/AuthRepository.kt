package com.rushgames.barrier.data.repository

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.UserProfileChangeRequest
import com.rushgames.barrier.data.datastore.BarrierPreferences
import com.rushgames.barrier.data.model.User
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AuthRepository @Inject constructor(
    private val prefs: BarrierPreferences
) {
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()

    /** Firebase is the identity source; local guest profiles are never treated as accounts. */
    private val firebaseUser: Flow<User?> = callbackFlow {
        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            val user = firebaseAuth.currentUser
            trySend(
                user?.let {
                    User(
                        id = it.uid,
                        email = it.email.orEmpty(),
                        displayName = it.displayName?.takeIf(String::isNotBlank)
                            ?: it.email?.substringBefore("@").orEmpty().ifBlank { "Barrier User" },
                        photoUrl = it.photoUrl?.toString().orEmpty(),
                        isGuest = false
                    )
                }
            )
        }
        auth.addAuthStateListener(listener)
        awaitClose { auth.removeAuthStateListener(listener) }
    }

    val currentUser: Flow<User?> = combine(firebaseUser, prefs.user) { signedInUser, storedUser ->
        signedInUser ?: storedUser?.takeIf { it.isGuest }
    }

    val isLoggedIn: Flow<Boolean> = currentUser.map { it != null && !it.isGuest }

    suspend fun signUpWithEmail(email: String, password: String, displayName: String): Result<User> =
        runCatching {
            val result = auth.createUserWithEmailAndPassword(email.trim(), password).awaitResult()
            val firebaseUser = requireNotNull(result.user) { "Firebase did not return a user." }
            firebaseUser.updateProfile(
                UserProfileChangeRequest.Builder().setDisplayName(displayName.trim()).build()
            ).await()
            firebaseUser.sendEmailVerification().await()
            firebaseUser.reload().await()
            firebaseUser.toBarrierUser()
        }

    suspend fun loginWithEmail(email: String, password: String): Result<User> = runCatching {
        val result = auth.signInWithEmailAndPassword(email.trim(), password).await()
        requireNotNull(result.user) { "Firebase did not return a user." }.toBarrierUser()
    }

    suspend fun resendVerificationEmail(): Result<Unit> = runCatching {
        val user = requireNotNull(auth.currentUser) { "Sign in before requesting verification." }
        user.sendEmailVerification().await()
    }

    suspend fun continueAsGuest(): Result<User> = runCatching {
        val guest = User(
            id = "guest_${UUID.randomUUID()}",
            email = "",
            displayName = "Offline Guest",
            isGuest = true
        )
        prefs.saveUser(guest)
        guest
    }

    suspend fun signOut() {
        auth.signOut()
        prefs.clearUser()
    }

    private fun com.google.firebase.auth.FirebaseUser.toBarrierUser() = User(
        id = uid,
        email = email.orEmpty(),
        displayName = displayName?.takeIf(String::isNotBlank)
            ?: email?.substringBefore("@").orEmpty().ifBlank { "Barrier User" },
        photoUrl = photoUrl?.toString().orEmpty(),
        isGuest = false
    )
}

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    val listener = com.google.android.gms.tasks.OnCompleteListener<T> { task ->
        if (!continuation.isActive) return@OnCompleteListener
        if (task.isSuccessful) {
            @Suppress("UNCHECKED_CAST")
            continuation.resume(task.result as T)
        } else {
            continuation.resumeWithException(
                task.exception ?: IllegalStateException("Firebase operation failed.")
            )
        }
    }
    addOnCompleteListener(listener)
    continuation.invokeOnCancellation { removeOnCompleteListener(listener) }
}
