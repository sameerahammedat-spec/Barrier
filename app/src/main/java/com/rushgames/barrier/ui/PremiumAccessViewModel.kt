package com.rushgames.barrier.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rushgames.barrier.data.repository.SubscriptionRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import dagger.hilt.android.lifecycle.HiltViewModel

data class PremiumAccessUiState(
    val isResolved: Boolean = false,
    val hasFullAccess: Boolean = false
)

/**
 * App-wide observer for server-verified Premium access.
 *
 * Access is recalculated at the exact entitlement expiry even if Firestore
 * does not send another snapshot. A newer server snapshot cancels that timer.
 */
@HiltViewModel
class PremiumAccessViewModel @Inject constructor(
    private val subscriptionRepository: SubscriptionRepository
) : ViewModel() {
    private val _uiState = MutableStateFlow(PremiumAccessUiState())
    val uiState: StateFlow<PremiumAccessUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            subscriptionRepository.observeCurrentEntitlement().collectLatest { entitlement ->
                val hasAccess = entitlement.grantsFullAccess()
                _uiState.update {
                    it.copy(isResolved = true, hasFullAccess = hasAccess)
                }

                val expiry = entitlement.expiresAtEpochMillis
                if (hasAccess && expiry != null) {
                    delay((expiry - System.currentTimeMillis()).coerceAtLeast(0L))
                    _uiState.update {
                        it.copy(hasFullAccess = entitlement.grantsFullAccess())
                    }
                }
            }
        }
    }
}
