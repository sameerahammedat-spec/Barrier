package com.rushgames.barrier.ui.screens.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rushgames.barrier.data.model.User
import com.rushgames.barrier.data.repository.AuthRepository
import com.rushgames.barrier.data.repository.CloudSyncRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class AuthUiState(
    val user: User? = null,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val isSuccess: Boolean = false,
    val syncMessage: String? = null
)

@HiltViewModel
class AuthViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val cloudSyncRepository: CloudSyncRepository
) : ViewModel() {
    private val _uiState = MutableStateFlow(AuthUiState())
    val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            authRepository.currentUser.collect { user ->
                _uiState.update { it.copy(user = user) }
            }
        }
    }

    fun loginWithEmail(email: String, pass: String) {
        when {
            !android.util.Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches() ->
                showAuthError("Enter a valid email address.")
            pass.isBlank() -> showAuthError("Enter your password.")
            else -> performAuth { authRepository.loginWithEmail(email, pass) }
        }
    }

    fun signUpWithEmail(email: String, pass: String, name: String) {
        when {
            name.isBlank() -> showAuthError("Enter your name.")
            !android.util.Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches() ->
                showAuthError("Enter a valid email address.")
            pass.length < 8 -> showAuthError("Password must be at least 8 characters.")
            else -> performAuth { authRepository.signUpWithEmail(email, pass, name) }
        }
    }

    private fun performAuth(operation: suspend () -> Result<User>) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, isSuccess = false, errorMessage = null) }
            operation().fold(
                onSuccess = { user ->
                    _uiState.update {
                        it.copy(user = user, isSuccess = true, isLoading = false, errorMessage = null)
                    }
                },
                onFailure = { error ->
                    showAuthError(error.localizedMessage ?: "Authentication failed.")
                }
            )
        }
    }

    fun signInWithGoogle() {
        showAuthError("Google sign-in is not enabled yet. Use email and password.")
    }

    fun continueAsGuest() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            authRepository.continueAsGuest().fold(
                onSuccess = { user ->
                    _uiState.update { it.copy(isLoading = false, user = user, isSuccess = true) }
                },
                onFailure = { error ->
                    showAuthError(error.localizedMessage ?: "Could not start offline guest mode.")
                }
            )
        }
    }

    fun syncCloudData() {
        val user = _uiState.value.user ?: return
        viewModelScope.launch {
            val result = cloudSyncRepository.syncUserDataToCloud(user.id)
            _uiState.update { it.copy(syncMessage = result.message) }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            authRepository.signOut()
            _uiState.value = AuthUiState()
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    private fun showAuthError(message: String) {
        _uiState.update {
            it.copy(isLoading = false, isSuccess = false, errorMessage = message)
        }
    }
}
