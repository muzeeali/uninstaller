package com.zeetech.uninstaller.bulk.apk.extractor.cleaner

import android.app.Activity
import android.content.Context
import android.util.Log
import android.widget.Toast
import com.android.billingclient.api.*
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.analytics.ktx.analytics
import com.google.firebase.ktx.Firebase
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

object BillingManager : PurchasesUpdatedListener {
    private const val TAG = "BillingManager"
    private const val PREFS_NAME = "surgical_uninstaller_prefs"
    private const val KEY_IS_PREMIUM = "is_premium"

    private lateinit var billingClient: BillingClient

    // Exposed as a StateFlow so the paywall UI can react the moment billing connects.
    private val _isBillingReady = MutableStateFlow(false)
    val isBillingReadyFlow = _isBillingReady.asStateFlow()
    val isBillingReady: Boolean get() = _isBillingReady.value

    private lateinit var firebaseAnalytics: FirebaseAnalytics
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // Tracked so we can cancel the previous timeout when reconnecting,
    // preventing both coroutine leaks and false "prices loaded" signals.
    private var priceLoadTimeoutJob: Job? = null

    private val _isPremium = MutableStateFlow(false)
    val isPremium = _isPremium.asStateFlow()

    private val _productPrices = MutableStateFlow<Map<String, String>>(emptyMap())
    val productPrices = _productPrices.asStateFlow()

    data class PlanOfferInfo(
        val productId: String,
        val formattedPrice: String,
        val priceAmountMicros: Long,
        val hasFreeTrial: Boolean,
        val freeTrialDays: Int,
        val offerToken: String
    )

    private val _planOffers = MutableStateFlow<Map<String, PlanOfferInfo>>(emptyMap())
    val planOffers = _planOffers.asStateFlow()

    // True once real prices have been fetched from the Play Billing client
    private val _pricesLoaded = MutableStateFlow(false)
    val pricesLoaded = _pricesLoaded.asStateFlow()

    private val _isRestoring = MutableStateFlow(false)
    val isRestoring = _isRestoring.asStateFlow()

    // null = no pending message; non-null = show snackbar with this text
    private val _restoreResult = MutableStateFlow<String?>(null)
    val restoreResult = _restoreResult.asStateFlow()

    fun clearRestoreResult() { _restoreResult.value = null }

    // Production Product IDs
    const val PRODUCT_MONTHLY = "com.zeetech.uninstaller.monthly"
    const val PRODUCT_YEARLY = "com.zeetech.uninstaller.yearly"
    const val PRODUCT_LIFETIME = "com.zeetech.uninstaller.lifetime"

    var DEBUG_FORCE_PREMIUM = false
        set(value) {
            field = value
            if (value) _isPremium.value = true
        }

    fun initialize(context: Context) {
        firebaseAnalytics = Firebase.analytics

        // Load from cache first for immediate UI update
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _isPremium.value = prefs.getBoolean(KEY_IS_PREMIUM, false) || DEBUG_FORCE_PREMIUM

        billingClient = BillingClient.newBuilder(context)
            .setListener(this)
            .enablePendingPurchases(
                PendingPurchasesParams.newBuilder()
                    .enableOneTimeProducts()
                    .enablePrepaidPlans()
                    .build()
            )
            .build()

        connectToPlayBilling()

        // Fetch Force Premium Flag
        val remoteConfig = FirebaseRemoteConfig.getInstance()
        remoteConfig.fetchAndActivate().addOnCompleteListener { task ->
            if (task.isSuccessful) {
                if (remoteConfig.getBoolean("force_premium_enabled")) {
                    updatePremiumStatus(true)
                }
            }
        }
    }

    private fun connectToPlayBilling() {
        // Cancel any previously running timeout to prevent coroutine leaks
        // and to avoid a stale timeout falsely marking prices as loaded.
        priceLoadTimeoutJob?.cancel()
        priceLoadTimeoutJob = scope.launch {
            kotlinx.coroutines.delay(10000)
            if (!_pricesLoaded.value) {
                Log.w(TAG, "Billing setup timed out. Force marking prices as loaded.")
                _pricesLoaded.value = true
            }
        }

        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(billingResult: BillingResult) {
                if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                    Log.d(TAG, "Billing setup finished")
                    priceLoadTimeoutJob?.cancel() // Billing connected — timeout no longer needed
                    _isBillingReady.value = true
                    queryPurchases()
                    fetchProductDetails()
                } else {
                    Log.e(TAG, "Billing setup failed with response code: ${billingResult.responseCode}")
                    _isBillingReady.value = false
                    _pricesLoaded.value = true
                }
            }

            override fun onBillingServiceDisconnected() {
                Log.d(TAG, "Billing service disconnected — scheduling reconnect")
                _isBillingReady.value = false
                scope.launch {
                    kotlinx.coroutines.delay(3000)
                    connectToPlayBilling()
                }
            }
        })
    }

    fun queryPurchases() {
        // Use isBillingReady (StateFlow-backed) for consistency
        if (!isBillingReady) return

        // Collect both SUBS + INAPP results before calling updatePremiumStatus
        // to avoid race-condition where one query transiently revokes premium.
        // All state mutation happens on Main to eliminate threading races.
        var subsResult: List<Purchase>? = null
        var inappsResult: List<Purchase>? = null

        fun tryProcess() {
            val subs = subsResult ?: return   // wait until both are ready
            val inapps = inappsResult ?: return
            processPurchases(subs + inapps)
        }

        billingClient.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        ) { result, purchases ->
            scope.launch {
                subsResult = if (result.responseCode == BillingClient.BillingResponseCode.OK) purchases else emptyList()
                tryProcess()
            }
        }

        billingClient.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
        ) { result, purchases ->
            scope.launch {
                inappsResult = if (result.responseCode == BillingClient.BillingResponseCode.OK) purchases else emptyList()
                tryProcess()
            }
        }
    }

    private fun processPurchases(purchases: List<Purchase>) {
        var premiumActive = false
        for (purchase in purchases) {
            if (purchase.purchaseState == Purchase.PurchaseState.PURCHASED) {
                premiumActive = true
                if (!purchase.isAcknowledged) {
                    acknowledgePurchase(purchase)
                }
            }
        }

        // Update state and cache
        updatePremiumStatus(premiumActive)
    }

    private fun acknowledgePurchase(purchase: Purchase) {
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()
        billingClient.acknowledgePurchase(params) { result ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                Log.d(TAG, "Purchase acknowledged")
            }
        }
    }

    override fun onPurchasesUpdated(billingResult: BillingResult, purchases: List<Purchase>?) {
        if (billingResult.responseCode == BillingClient.BillingResponseCode.OK && purchases != null) {
            processPurchases(purchases)
            logPurchaseEvent(purchases)
        } else if (billingResult.responseCode == BillingClient.BillingResponseCode.USER_CANCELED) {
            Log.d(TAG, "User canceled purchase")
        }
    }

    private fun updatePremiumStatus(active: Boolean) {
        val finalStatus = active || DEBUG_FORCE_PREMIUM
        _isPremium.value = finalStatus

        // Always persist so the cache is correct on every evaluation,
        // including first-run where the old value equals the new value.
        val ctx = AdManager.getAppContext()
        ctx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()?.putBoolean(KEY_IS_PREMIUM, finalStatus)?.apply()

        // Update Firebase User Property
        firebaseAnalytics.setUserProperty("premium_status", if (finalStatus) "premium" else "basic")
    }

    fun fetchProductDetails(silent: Boolean = false) {
        // Guard: do nothing if billing isn't connected — avoids stuck shimmer
        if (!isBillingReady) return

        // Show shimmer only when prices haven't been loaded yet or non-silent refresh is requested
        if (!silent || !_pricesLoaded.value) {
            _pricesLoaded.value = false
        }

        val subProducts = listOf(
            QueryProductDetailsParams.Product.newBuilder().setProductId(PRODUCT_MONTHLY).setProductType(BillingClient.ProductType.SUBS).build(),
            QueryProductDetailsParams.Product.newBuilder().setProductId(PRODUCT_YEARLY).setProductType(BillingClient.ProductType.SUBS).build()
        )

        val subsParams = QueryProductDetailsParams.newBuilder().setProductList(subProducts).build()
        billingClient.queryProductDetailsAsync(subsParams) { result, queryResult ->
            scope.launch {
                val newPrices = mutableMapOf<String, String>()
                val newOffers = mutableMapOf<String, PlanOfferInfo>()
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    queryResult.productDetailsList.forEach { details: ProductDetails ->
                        val offerInfo = extractPlanOfferInfo(details)
                        if (offerInfo != null) {
                            newPrices[details.productId] = offerInfo.formattedPrice
                            newOffers[details.productId] = offerInfo
                        }
                    }
                } else {
                    Log.e(TAG, "Failed to fetch subscriptions details: ${result.responseCode}, ${result.debugMessage}")
                }
                _productPrices.value = newPrices.toMap()
                _planOffers.value = newOffers.toMap()
                _pricesLoaded.value = true
            }
        }
    }

    private fun extractPlanOfferInfo(details: ProductDetails): PlanOfferInfo? {
        val offers = details.subscriptionOfferDetails ?: return null
        offers.forEachIndexed { index, offer ->
            val phasesDesc = offer.pricingPhases.pricingPhaseList.joinToString(" -> ") { p ->
                "${p.formattedPrice}(${p.priceAmountMicros}/${p.billingPeriod})"
            }
            Log.d(TAG, "Product=${details.productId} offer[$index] basePlan=${offer.basePlanId} offerId=${offer.offerId} phases=[$phasesDesc]")
        }
        val trialOffer = offers.firstOrNull { offer ->
            offer.pricingPhases.pricingPhaseList.any { phase -> phase.priceAmountMicros == 0L }
        }
        val baseOffer = offers.firstOrNull { offer ->
            offer.pricingPhases.pricingPhaseList.none { phase -> phase.priceAmountMicros == 0L }
        } ?: offers.firstOrNull()

        val preferredOffer = trialOffer ?: baseOffer ?: return null
        val trialPhase = trialOffer?.pricingPhases?.pricingPhaseList
            ?.firstOrNull { it.priceAmountMicros == 0L }
        val paidPhase = preferredOffer.pricingPhases.pricingPhaseList
            .lastOrNull { it.priceAmountMicros > 0L }
            ?: baseOffer?.pricingPhases?.pricingPhaseList?.firstOrNull { it.priceAmountMicros > 0L }
            ?: return null

        val trialDays = parseIsoPeriodToDays(trialPhase?.billingPeriod)
        Log.d(TAG, "Selected for ${details.productId}: price=${paidPhase.formattedPrice}, trialDays=$trialDays, hasTrial=${trialPhase != null && trialDays > 0}")
        return PlanOfferInfo(
            productId = details.productId,
            formattedPrice = paidPhase.formattedPrice,
            priceAmountMicros = paidPhase.priceAmountMicros,
            hasFreeTrial = trialPhase != null && trialDays > 0,
            freeTrialDays = trialDays,
            offerToken = preferredOffer.offerToken
        )
    }

    private fun parseIsoPeriodToDays(period: String?): Int {
        if (period.isNullOrBlank()) return 0
        val match = Regex("^P(\\d+)([DWMY])$", RegexOption.IGNORE_CASE).matchEntire(period.trim()) ?: return 0
        val amount = match.groupValues[1].toIntOrNull() ?: return 0
        return when (match.groupValues[2].uppercase()) {
            "D" -> amount
            "W" -> amount * 7
            "M" -> amount * 30
            "Y" -> amount * 365
            else -> 0
        }
    }

    fun launchPurchase(activity: Activity, productId: String) {
        val productType = if (productId == PRODUCT_LIFETIME) BillingClient.ProductType.INAPP else BillingClient.ProductType.SUBS
        val productList = listOf(
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(productId)
                .setProductType(productType)
                .build()
        )
        val params = QueryProductDetailsParams.newBuilder().setProductList(productList).build()

        billingClient.queryProductDetailsAsync(params) { result, queryResult ->
            scope.launch {
                if (result.responseCode == BillingClient.BillingResponseCode.OK && queryResult.productDetailsList.isNotEmpty()) {
                    val productDetails = queryResult.productDetailsList[0]
                    if (productType == BillingClient.ProductType.SUBS) {
                        val offerToken = extractPlanOfferInfo(productDetails)?.offerToken
                            ?: productDetails.subscriptionOfferDetails?.firstOrNull()?.offerToken
                            ?: ""
                        launchSubBillingFlow(activity, productDetails, offerToken)
                    } else {
                        val flowParams = BillingFlowParams.newBuilder()
                            .setProductDetailsParamsList(
                                listOf(
                                    BillingFlowParams.ProductDetailsParams.newBuilder()
                                        .setProductDetails(productDetails)
                                        .build()
                                )
                            )
                            .build()
                        billingClient.launchBillingFlow(activity, flowParams)
                    }
                } else {
                    Log.e(TAG, "launchPurchase failed: responseCode=${result.responseCode}, productList empty=${queryResult.productDetailsList.isEmpty()}")
                    Toast.makeText(activity, "Unable to start purchase. Please try again.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun launchSubBillingFlow(activity: Activity, productDetails: ProductDetails, offerToken: String) {
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(
                listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(productDetails)
                        .setOfferToken(offerToken)
                        .build()
                )
            )
            .build()
        billingClient.launchBillingFlow(activity, flowParams)
    }

    fun restorePurchases() {
        if (!isBillingReady || _isRestoring.value) return
        _isRestoring.value = true

        // All state is mutated inside scope.launch (Main) to eliminate
        // the threading race between the two concurrent async callbacks.
        var completedQueries = 0
        var foundPremium = false

        fun onQueryComplete() {
            completedQueries++
            if (completedQueries == 2) {
                _isRestoring.value = false
                _restoreResult.value = if (foundPremium) {
                    "✓ Purchase restored successfully!"
                } else {
                    "No active purchases found to restore."
                }
            }
        }

        billingClient.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        ) { result, purchases ->
            scope.launch {
                if (result.responseCode == BillingClient.BillingResponseCode.OK &&
                    purchases.any { it.purchaseState == Purchase.PurchaseState.PURCHASED }) {
                    processPurchases(purchases)
                    foundPremium = true
                }
                onQueryComplete()
            }
        }

        billingClient.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
        ) { result, purchases ->
            scope.launch {
                if (result.responseCode == BillingClient.BillingResponseCode.OK &&
                    purchases.any { it.purchaseState == Purchase.PurchaseState.PURCHASED }) {
                    processPurchases(purchases)
                    foundPremium = true
                }
                onQueryComplete()
            }
        }
    }

    private fun logPurchaseEvent(purchases: List<Purchase>) {
        for (purchase in purchases) {
            val bundle = android.os.Bundle().apply {
                putString(FirebaseAnalytics.Param.TRANSACTION_ID, purchase.orderId)
                putString(FirebaseAnalytics.Param.ITEM_ID, purchase.products.joinToString())
                putString(FirebaseAnalytics.Param.VALUE, "0.0") // Play Billing returns localized price separately
            }
            firebaseAnalytics.logEvent(FirebaseAnalytics.Event.PURCHASE, bundle)
        }
    }
}
