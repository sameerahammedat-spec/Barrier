package com.rushgames.barrier.billing

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.rushgames.barrier.BuildConfig

/**
 * Thin Google Play Billing adapter.
 *
 * It deliberately does not grant premium access. Purchase tokens must first be
 * verified by the trusted backend; call acknowledgeAfterVerification only after
 * the backend confirms that the entitlement was persisted.
 */
class PlayBillingManager(
    context: Context,
    private val onPurchasesUpdated: (BillingResult, List<Purchase>) -> Unit
) {
    private val appContext = context.applicationContext

    private val purchasesListener = PurchasesUpdatedListener { result, purchases ->
        onPurchasesUpdated(result, purchases.orEmpty())
    }

    private val client: BillingClient = BillingClient.newBuilder(appContext)
        .setListener(purchasesListener)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .build()
        )
        .enableAutoServiceReconnection()
        .build()

    fun connect(onConnected: (BillingResult) -> Unit) {
        if (client.isReady) {
            onConnected(
                BillingResult.newBuilder()
                    .setResponseCode(BillingClient.BillingResponseCode.OK)
                    .setDebugMessage("Billing client already connected")
                    .build()
            )
            return
        }
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) = onConnected(result)
            override fun onBillingServiceDisconnected() = Unit
        })
    }

    fun queryYearlySubscription(
        onResult: (BillingResult, List<ProductDetails>) -> Unit
    ) {
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(PRODUCT_ID)
                        .setProductType(BillingClient.ProductType.SUBS)
                        .build()
                )
            )
            .build()

        client.queryProductDetailsAsync(params) { result, queryResult ->
            onResult(result, queryResult.productDetailsList)
        }
    }

    /**
     * Selects only the Play-returned, user-eligible offer that starts with a
     * zero-priced 14-day phase. No locally-created trial or timer is accepted.
     */
    fun findEligibleFourteenDayTrial(
        details: ProductDetails
    ): ProductDetails.SubscriptionOfferDetails? =
        details.subscriptionOfferDetails
            .orEmpty()
            .firstOrNull { offer ->
                val firstPhase = offer.pricingPhases.pricingPhaseList.firstOrNull()
                firstPhase != null &&
                    firstPhase.priceAmountMicros == 0L &&
                    firstPhase.billingPeriod == TRIAL_PERIOD
            }

    fun launchSubscription(
        activity: Activity,
        details: ProductDetails,
        offer: ProductDetails.SubscriptionOfferDetails
    ): BillingResult {
        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .setOfferToken(offer.offerToken)
            .build()

        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productParams))
            .build()

        return client.launchBillingFlow(activity, flowParams)
    }

    fun queryOwnedSubscriptions(
        onResult: (BillingResult, List<Purchase>) -> Unit
    ) {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        client.queryPurchasesAsync(params) { result, purchases ->
            onResult(result, purchases)
        }
    }

    /** Must be called only after trusted backend verification succeeds. */
    fun acknowledgeAfterVerification(
        purchase: Purchase,
        onResult: (BillingResult) -> Unit
    ) {
        if (purchase.isAcknowledged) {
            onResult(
                BillingResult.newBuilder()
                    .setResponseCode(BillingClient.BillingResponseCode.OK)
                    .setDebugMessage("Purchase already acknowledged")
                    .build()
            )
            return
        }
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()
        client.acknowledgePurchase(params, onResult)
    }

    fun close() {
        client.endConnection()
    }

    companion object {
        const val PRODUCT_ID = "barrier_premium_yearly"
        const val TRIAL_PERIOD = "P14D"
    }
}
