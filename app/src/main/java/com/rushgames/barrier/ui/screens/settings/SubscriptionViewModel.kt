package com.rushgames.barrier.ui.screens.settings

import android.app.Activity
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.rushgames.barrier.billing.PlayBillingManager
import com.rushgames.barrier.billing.SubscriptionEntitlement
import com.rushgames.barrier.data.repository.AuthRepository
import com.rushgames.barrier.data.repository.SubscriptionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SubscriptionUiState(
    val isLoading: Boolean = true,
    val isPurchasing: Boolean = false,
    val price: String? = null,
    val trialAvailable: Boolean = false,
    val entitlement: SubscriptionEntitlement = SubscriptionEntitlement(),
    val isSignedIn: Boolean = false,
    val accountEmail: String? = null,
    val message: String? = null
)

@HiltViewModel
class SubscriptionViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val repository: SubscriptionRepository,
    private val authRepository: AuthRepository
) : ViewModel() {
    private val state = MutableStateFlow(SubscriptionUiState())
    val uiState: StateFlow<SubscriptionUiState> = state.asStateFlow()
    private var productDetails: ProductDetails? = null
    private var eligibleOffer: ProductDetails.SubscriptionOfferDetails? = null
    private var billingReady: Boolean = false

    private val billing = PlayBillingManager(context) { result, purchases ->
        handlePurchases(result, purchases)
    }

    init {
        viewModelScope.launch {
            authRepository.currentUser.collect { user ->
                val signedIn = user != null && !user.isGuest
                state.update { it.copy(isSignedIn = signedIn, accountEmail = user?.takeUnless { it.isGuest }?.email) }
                if (!signedIn) {
                    state.update { it.copy(isPurchasing = false) }
                } else if (billingReady) {
                    // Re-query Play after Firebase identity becomes available. This also
                    // handles a purchase callback that arrived while the user was signed out.
                    refreshPurchases()
                }
            }
        }
        viewModelScope.launch {
            repository.observeCurrentEntitlement().collect { entitlement ->
                state.update { it.copy(entitlement = entitlement) }
            }
        }
        billing.connect { result ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                state.update { it.copy(isLoading = false, message = "Google Play Billing is unavailable: ${result.debugMessage}") }
            } else {
                billingReady = true
                loadProduct()
                refreshPurchases()
            }
        }
    }

    private fun loadProduct() {
        billing.queryYearlySubscription { result, products ->
            val details = products.firstOrNull()
            val offer = details?.let(billing::findEligibleFourteenDayTrial)
            productDetails = details
            eligibleOffer = offer
            state.update {
                it.copy(
                    isLoading = false,
                    price = details?.subscriptionOfferDetails?.firstOrNull()
                        ?.pricingPhases?.pricingPhaseList?.lastOrNull()?.formattedPrice,
                    trialAvailable = offer != null,
                    message = when {
                        result.responseCode != BillingClient.BillingResponseCode.OK -> "Could not load the subscription from Google Play."
                        details == null -> "The yearly subscription is not available in this Play Store listing yet."
                        offer == null -> "The 14-day trial offer is not currently eligible or is not configured in Play Console."
                        else -> null
                    }
                )
            }
        }
    }

    fun startPurchase(activity: Activity) {
        if (!state.value.isSignedIn) {
            state.update { it.copy(message = "Sign in with a Firebase account before starting or restoring a subscription. Guest profiles cannot own purchases.") }
            return
        }
        val details = productDetails
        val offer = eligibleOffer
        if (details == null || offer == null) {
            state.update { it.copy(message = "The 14-day Google Play trial offer is not available.") }
            return
        }
        state.update { it.copy(isPurchasing = true, message = null) }
        val result = billing.launchSubscription(activity, details, offer)
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            state.update { it.copy(isPurchasing = false, message = result.debugMessage) }
        }
    }

    fun refreshPurchases() {
        if (!billingReady) return
        billing.queryOwnedSubscriptions { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                handlePurchases(result, purchases)
            } else {
                state.update { it.copy(message = "Could not refresh purchases from Google Play.") }
            }
        }
    }

    private fun handlePurchases(result: BillingResult, purchases: List<Purchase>) {
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            state.update { it.copy(isPurchasing = false, message = result.debugMessage) }
            return
        }
        val purchase = purchases.firstOrNull {
            it.products.contains(PlayBillingManager.PRODUCT_ID) &&
                it.purchaseState == Purchase.PurchaseState.PURCHASED
        }
        if (purchase == null) {
            val pending = purchases.any { it.purchaseState == Purchase.PurchaseState.PENDING }
            state.update { it.copy(isPurchasing = false, message = if (pending) "Your purchase is pending Google Play confirmation. Premium access stays locked until verified." else it.message) }
            return
        }
        if (!state.value.isSignedIn) {
            state.update {
                it.copy(
                    isPurchasing = false,
                    message = "A Google Play purchase was found on this device. Sign in with the Barrier account that owns it, then tap Restore / Refresh purchases."
                )
            }
            return
        }
        viewModelScope.launch {
            state.update { it.copy(isPurchasing = true, message = "Verifying your purchase securely…") }
            runCatching {
                repository.verifyPurchase(purchase.purchaseToken, PlayBillingManager.PRODUCT_ID)
            }.onSuccess {
                billing.acknowledgeAfterVerification(purchase) { ack ->
                    state.update { current ->
                        current.copy(
                            isPurchasing = false,
                            message = if (ack.responseCode == BillingClient.BillingResponseCode.OK)
                                "Purchase verified. Your entitlement is being refreshed."
                            else "Purchase verified, but Google Play acknowledgement needs retry."
                        )
                    }
                }
            }.onFailure { error ->
                state.update {
                    it.copy(isPurchasing = false, message = error.localizedMessage ?: "Purchase verification failed. Please retry.")
                }
            }
        }
    }

    override fun onCleared() {
        billing.close()
        super.onCleared()
    }
}
