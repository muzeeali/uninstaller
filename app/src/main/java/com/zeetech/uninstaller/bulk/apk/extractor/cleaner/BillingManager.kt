package com.zeetech.uninstaller.bulk.apk.extractor.cleaner

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Bundle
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
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.analytics.ktx.analytics
import com.google.firebase.ktx.Firebase
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.Period
import java.time.temporal.ChronoUnit

object BillingManager : PurchasesUpdatedListener {
    private const val TAG = "BillingManager"
    private const val PREFS_NAME = "surgical_uninstaller_prefs"
    private const val KEY_IS_PREMIUM = "is_premium"

    private const val MAX_RECONNECT_ATTEMPTS = 5
    private const val RECONNECT_BASE_DELAY_MS = 2_000L
    private const val MAX_ACK_ATTEMPTS = 3
    private const val ACK_BASE_DELAY_MS = 1_000L
    private const val RESTORE_TIMEOUT_MS = 15_000L

    private var appContext: Context? = null
    private var isInitialized = false
    private lateinit var billingClient: BillingClient
    private lateinit var firebaseAnalytics: FirebaseAnalytics
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var priceLoadTimeoutJob: Job? = null
    private var reconnectJob: Job? = null
    private var restoreTimeoutJob: Job? = null
    private var reconnectAttempt = 0

    // Exposed as a StateFlow so the paywall UI can react the moment billing connects.
    private val _isBillingReady = MutableStateFlow(false)
    val isBillingReadyFlow = _isBillingReady.asStateFlow()
    val isBillingReady: Boolean get() = _isBillingReady.value

    private val _isPremium = MutableStateFlow(false)
    val isPremium = _isPremium.asStateFlow()

    private val _hasCompletedInitialQuery = MutableStateFlow(false)
    val hasCompletedInitialQuery = _hasCompletedInitialQuery.asStateFlow()

    private val _activeSubscriptionProductId = MutableStateFlow<String?>(null)
    val activeSubscriptionProductId = _activeSubscriptionProductId.asStateFlow()

    private val _productPrices = MutableStateFlow<Map<String, String>>(emptyMap())
    val productPrices = _productPrices.asStateFlow()

    data class PlanOfferInfo(
        val productId: String,
        val formattedPrice: String,
        val priceAmountMicros: Long,
        val priceCurrencyCode: String,
        val hasFreeTrial: Boolean,
        val freeTrialDays: Int,
        val offerToken: String
    )

    private val _planOffers = MutableStateFlow<Map<String, PlanOfferInfo>>(emptyMap())
    val planOffers = _planOffers.asStateFlow()

    private val cachedProductDetails = mutableMapOf<String, ProductDetails>()

    // True once real prices have been fetched from the Play Billing client (or timed out)
    private val _pricesLoaded = MutableStateFlow(false)
    val pricesLoaded = _pricesLoaded.asStateFlow()

    private val _priceLoadError = MutableStateFlow(false)
    val priceLoadError = _priceLoadError.asStateFlow()

    private val _isRestoring = MutableStateFlow(false)
    val isRestoring = _isRestoring.asStateFlow()

    private val _isPurchasePending = MutableStateFlow(false)
    val isPurchasePending = _isPurchasePending.asStateFlow()

    // null = no pending message; non-null = show snackbar with this text
    private val _restoreResult = MutableStateFlow<String?>(null)
    val restoreResult = _restoreResult.asStateFlow()

    private val _purchaseStatusMessage = MutableStateFlow<String?>(null)
    val purchaseStatusMessage = _purchaseStatusMessage.asStateFlow()

    fun clearRestoreResult() { _restoreResult.value = null }
    fun clearPurchaseStatusMessage() { _purchaseStatusMessage.value = null }

    // Production Product IDs
    const val PRODUCT_MONTHLY = "com.zeetech.uninstaller.monthly"
    const val PRODUCT_YEARLY = "com.zeetech.uninstaller.yearly"
    const val PRODUCT_LIFETIME = "com.zeetech.uninstaller.lifetime"

    var DEBUG_FORCE_PREMIUM = false
        set(value) {
            if (!BuildConfig.DEBUG) return
            field = value
            if (value) _isPremium.value = true
        }

    fun initialize(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx

        if (isInitialized && ::billingClient.isInitialized) {
            if (!isBillingReady && reconnectJob?.isActive != true) {
                connectToPlayBilling()
            }
            return
        }
        isInitialized = true
        firebaseAnalytics = Firebase.analytics

        // Load from cache first for immediate UI update (never persist debug override)
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _isPremium.value = prefs.getBoolean(KEY_IS_PREMIUM, false) ||
            (BuildConfig.DEBUG && DEBUG_FORCE_PREMIUM)

        billingClient = BillingClient.newBuilder(appCtx)
            .setListener(this)
            .enableAutoServiceReconnection()
            .enablePendingPurchases(
                PendingPurchasesParams.newBuilder()
                    .enableOneTimeProducts()
                    .enablePrepaidPlans()
                    .build()
            )
            .build()

        connectToPlayBilling()

        // Force Premium Remote Config flag is strictly restricted to debug builds
        if (BuildConfig.DEBUG) {
            val remoteConfig = FirebaseRemoteConfig.getInstance()
            remoteConfig.fetchAndActivate().addOnCompleteListener { task ->
                if (task.isSuccessful && remoteConfig.getBoolean("force_premium_enabled")) {
                    DEBUG_FORCE_PREMIUM = true
                }
            }
        }
    }

    private fun connectToPlayBilling() {
        priceLoadTimeoutJob?.cancel()
        priceLoadTimeoutJob = scope.launch {
            delay(10_000L)
            if (!_pricesLoaded.value) {
                Logger.w(TAG, "Billing setup timed out.")
                _pricesLoaded.value = true
                if (_productPrices.value.isEmpty()) {
                    _priceLoadError.value = true
                }
            }
        }

        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(billingResult: BillingResult) {
                scope.launch {
                    if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                        Logger.d(TAG, "Billing setup finished")
                        reconnectAttempt = 0
                        reconnectJob?.cancel()
                        priceLoadTimeoutJob?.cancel()
                        _isBillingReady.value = true
                        queryPurchases()
                        fetchProductDetails()
                    } else {
                        Logger.e(TAG, "Billing setup failed with response code: ${billingResult.responseCode}")
                        _isBillingReady.value = false
                        _pricesLoaded.value = true
                        if (_productPrices.value.isEmpty()) {
                            _priceLoadError.value = true
                        }
                    }
                }
            }

            override fun onBillingServiceDisconnected() {
                Logger.d(TAG, "Billing service disconnected — scheduling bounded reconnect")
                _isBillingReady.value = false
                scheduleReconnect()
            }
        })
    }

    private fun scheduleReconnect() {
        if (reconnectAttempt >= MAX_RECONNECT_ATTEMPTS) {
            Logger.w(TAG, "Max billing reconnect attempts ($MAX_RECONNECT_ATTEMPTS) reached.")
            return
        }
        val attempt = reconnectAttempt
        reconnectAttempt++
        val delayMs = RECONNECT_BASE_DELAY_MS * (1L shl attempt.coerceAtMost(4))
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(delayMs)
            if (!isBillingReady && ::billingClient.isInitialized) {
                connectToPlayBilling()
            }
        }
    }

    fun queryPurchases() {
        if (!isBillingReady) return

        // Only update entitlement when BOTH SUBS and INAPP queries return OK.
        // On transient error, preserve existing cached entitlement.
        var subsOk: Boolean? = null
        var inappsOk: Boolean? = null
        var subsList: List<Purchase> = emptyList()
        var inappsList: List<Purchase> = emptyList()

        fun tryProcess() {
            val sOk = subsOk ?: return
            val iOk = inappsOk ?: return
            _hasCompletedInitialQuery.value = true
            if (sOk && iOk) {
                processPurchases(subsList + inappsList)
            } else {
                Logger.w(TAG, "queryPurchases: preserving cached entitlement (subsOk=$sOk, inappsOk=$iOk)")
            }
        }

        billingClient.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        ) { result, purchases ->
            scope.launch {
                val ok = result.responseCode == BillingClient.BillingResponseCode.OK
                subsOk = ok
                if (ok) subsList = purchases
                tryProcess()
            }
        }

        billingClient.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
        ) { result, purchases ->
            scope.launch {
                val ok = result.responseCode == BillingClient.BillingResponseCode.OK
                inappsOk = ok
                if (ok) inappsList = purchases
                tryProcess()
            }
        }
    }

    private fun processPurchases(purchases: List<Purchase>) {
        var premiumActive = false
        var hasPending = false
        var activeSubId: String? = null

        for (purchase in purchases) {
            when (purchase.purchaseState) {
                Purchase.PurchaseState.PURCHASED -> {
                    premiumActive = true
                    val subId = purchase.products.firstOrNull {
                        it == PRODUCT_MONTHLY || it == PRODUCT_YEARLY
                    }
                    if (subId != null && activeSubId == null) {
                        activeSubId = subId
                    }
                    if (!purchase.isAcknowledged) {
                        acknowledgePurchase(purchase)
                    }
                }
                Purchase.PurchaseState.PENDING -> {
                    hasPending = true
                    Logger.d(TAG, "Purchase is pending: ${purchase.products}")
                }
                else -> {
                    Logger.d(TAG, "Purchase in state ${purchase.purchaseState}: ${purchase.products}")
                }
            }
        }

        _activeSubscriptionProductId.value = if (premiumActive) activeSubId else null
        _isPurchasePending.value = hasPending
        if (hasPending && !premiumActive) {
            _purchaseStatusMessage.value = appContext?.getString(R.string.billing_purchase_pending)
        }

        updatePremiumStatus(premiumActive)
    }

    private fun acknowledgePurchase(purchase: Purchase, attempt: Int = 1) {
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()
        billingClient.acknowledgePurchase(params) { result ->
            scope.launch {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    Logger.d(TAG, "Purchase acknowledged (attempt $attempt)")
                } else if (attempt < MAX_ACK_ATTEMPTS) {
                    val delayMs = ACK_BASE_DELAY_MS * (1L shl (attempt - 1))
                    Logger.w(TAG, "Acknowledge failed (code=${result.responseCode}), retrying in ${delayMs}ms (attempt $attempt)")
                    delay(delayMs)
                    acknowledgePurchase(purchase, attempt + 1)
                } else {
                    Logger.e(TAG, "Failed to acknowledge purchase after $MAX_ACK_ATTEMPTS attempts: ${result.responseCode} ${result.debugMessage}")
                }
            }
        }
    }

    override fun onPurchasesUpdated(billingResult: BillingResult, purchases: List<Purchase>?) {
        scope.launch {
            when (billingResult.responseCode) {
                BillingClient.BillingResponseCode.OK -> {
                    if (purchases != null) {
                        processPurchases(purchases)
                        val completedPurchases = purchases.filter {
                            it.purchaseState == Purchase.PurchaseState.PURCHASED
                        }
                        if (completedPurchases.isNotEmpty()) {
                            logPurchaseEvent(completedPurchases)
                        }
                    }
                }
                BillingClient.BillingResponseCode.USER_CANCELED -> {
                    Logger.d(TAG, "User canceled purchase")
                }
                BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                    Logger.d(TAG, "Item already owned — querying purchases")
                    _purchaseStatusMessage.value = appContext?.getString(R.string.billing_item_already_owned)
                    queryPurchases()
                }
                else -> {
                    Logger.e(TAG, "Purchase failed: ${billingResult.responseCode} ${billingResult.debugMessage}")
                    _purchaseStatusMessage.value = appContext?.getString(R.string.billing_error_purchase_failed)
                }
            }
        }
    }

    private fun updatePremiumStatus(active: Boolean) {
        val finalStatus = active || (BuildConfig.DEBUG && DEBUG_FORCE_PREMIUM)
        _isPremium.value = finalStatus

        // Persist only verified Play Billing entitlement (`active`), never debug overrides
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()?.putBoolean(KEY_IS_PREMIUM, active)?.apply()

        if (::firebaseAnalytics.isInitialized) {
            firebaseAnalytics.setUserProperty("premium_status", if (finalStatus) "premium" else "basic")
        }
    }

    fun fetchProductDetails(silent: Boolean = false) {
        if (!isBillingReady) return

        if (!silent || !_pricesLoaded.value) {
            _pricesLoaded.value = false
        }

        val subProducts = listOf(
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(PRODUCT_MONTHLY)
                .setProductType(BillingClient.ProductType.SUBS)
                .build(),
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(PRODUCT_YEARLY)
                .setProductType(BillingClient.ProductType.SUBS)
                .build()
        )

        val subsParams = QueryProductDetailsParams.newBuilder().setProductList(subProducts).build()
        billingClient.queryProductDetailsAsync(subsParams) { result, queryResult ->
            scope.launch {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    val newPrices = mutableMapOf<String, String>()
                    val newOffers = mutableMapOf<String, PlanOfferInfo>()
                    queryResult.productDetailsList.forEach { details: ProductDetails ->
                        cachedProductDetails[details.productId] = details
                        val offerInfo = extractPlanOfferInfo(details)
                        if (offerInfo != null) {
                            newPrices[details.productId] = offerInfo.formattedPrice
                            newOffers[details.productId] = offerInfo
                        }
                    }
                    if (newPrices.isNotEmpty()) {
                        _productPrices.value = newPrices.toMap()
                        _planOffers.value = newOffers.toMap()
                        _priceLoadError.value = false
                    } else if (_productPrices.value.isEmpty()) {
                        _priceLoadError.value = true
                    }
                } else {
                    Logger.e(TAG, "Failed to fetch subscriptions details: ${result.responseCode}, ${result.debugMessage}")
                    // Preserve cached _productPrices / _planOffers on transient error
                    if (_productPrices.value.isEmpty()) {
                        _priceLoadError.value = true
                    }
                }
                _pricesLoaded.value = true
            }
        }
    }

    fun retryFetchProductDetails() {
        _priceLoadError.value = false
        if (!isBillingReady) {
            reconnectAttempt = 0
            connectToPlayBilling()
        } else {
            fetchProductDetails(silent = false)
        }
    }

    private fun extractPlanOfferInfo(details: ProductDetails): PlanOfferInfo? {
        val offers = details.subscriptionOfferDetails ?: return null
        offers.forEachIndexed { index, offer ->
            val phasesDesc = offer.pricingPhases.pricingPhaseList.joinToString(" -> ") { p ->
                "${p.formattedPrice}(${p.priceAmountMicros}/${p.billingPeriod}/rec=${p.recurrenceMode})"
            }
            Logger.d(TAG, "Product=${details.productId} offer[$index] basePlan=${offer.basePlanId} offerId=${offer.offerId} tags=${offer.offerTags} phases=[$phasesDesc]")
        }

        // Base recurring offer: has an INFINITE_RECURRING paid phase and no free-trial phase
        val baseOffer = offers.firstOrNull { offer ->
            val phases = offer.pricingPhases.pricingPhaseList
            phases.any { it.recurrenceMode == ProductDetails.RecurrenceMode.INFINITE_RECURRING && it.priceAmountMicros > 0L } &&
                phases.none { it.priceAmountMicros == 0L } &&
                offer.offerId == null
        } ?: offers.firstOrNull { offer ->
            val phases = offer.pricingPhases.pricingPhaseList
            phases.any { it.recurrenceMode == ProductDetails.RecurrenceMode.INFINITE_RECURRING && it.priceAmountMicros > 0L } &&
                phases.none { it.priceAmountMicros == 0L }
        } ?: offers.firstOrNull()

        // Free trial offer: explicitly has a 0-price phase (distinguished from paid introductory FINITE_RECURRING)
        // Prefer offers tagged with "free-trial" or "trial" if multiple exist.
        val trialOffers = offers.filter { offer ->
            val phases = offer.pricingPhases.pricingPhaseList
            phases.any { it.priceAmountMicros == 0L } &&
                phases.any { it.recurrenceMode == ProductDetails.RecurrenceMode.INFINITE_RECURRING && it.priceAmountMicros > 0L }
        }
        val trialOffer = trialOffers.firstOrNull { offer ->
            offer.offerTags.any { it.contains("trial", ignoreCase = true) }
        } ?: trialOffers.firstOrNull()

        val preferredOffer = trialOffer ?: baseOffer ?: return null
        val trialPhase = trialOffer?.pricingPhases?.pricingPhaseList
            ?.firstOrNull { it.priceAmountMicros == 0L }
        val paidPhase = preferredOffer.pricingPhases.pricingPhaseList
            .lastOrNull { it.recurrenceMode == ProductDetails.RecurrenceMode.INFINITE_RECURRING && it.priceAmountMicros > 0L }
            ?: preferredOffer.pricingPhases.pricingPhaseList.lastOrNull { it.priceAmountMicros > 0L }
            ?: baseOffer?.pricingPhases?.pricingPhaseList?.lastOrNull { it.priceAmountMicros > 0L }
            ?: return null

        val trialDays = parseIsoPeriodToDays(trialPhase?.billingPeriod)
        val hasFreeTrial = trialPhase != null && trialDays > 0
        Logger.d(TAG, "Selected for ${details.productId}: basePlan=${preferredOffer.basePlanId}, price=${paidPhase.formattedPrice}, trialDays=$trialDays, hasTrial=$hasFreeTrial")
        return PlanOfferInfo(
            productId = details.productId,
            formattedPrice = paidPhase.formattedPrice,
            priceAmountMicros = paidPhase.priceAmountMicros,
            priceCurrencyCode = paidPhase.priceCurrencyCode,
            hasFreeTrial = hasFreeTrial,
            freeTrialDays = trialDays,
            offerToken = preferredOffer.offerToken
        )
    }

    private fun parseIsoPeriodToDays(period: String?): Int {
        if (period.isNullOrBlank()) return 0
        val trimmed = period.trim()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val parsed = Period.parse(trimmed)
                val today = LocalDate.now()
                return ChronoUnit.DAYS.between(today, today.plus(parsed)).toInt().coerceAtLeast(0)
            } catch (_: Exception) {
                // Fall through to regex fallback
            }
        }
        val match = Regex("^P(\\d+)([DWMY])$", RegexOption.IGNORE_CASE).matchEntire(trimmed) ?: return 0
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
        if (!isBillingReady) {
            Logger.w(TAG, "launchPurchase called while billing not ready")
            _purchaseStatusMessage.value = activity.getString(R.string.billing_error_not_ready)
            reconnectAttempt = 0
            connectToPlayBilling()
            return
        }

        val productType = if (productId == PRODUCT_LIFETIME) {
            BillingClient.ProductType.INAPP
        } else {
            BillingClient.ProductType.SUBS
        }
        val productList = listOf(
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(productId)
                .setProductType(productType)
                .build()
        )
        val params = QueryProductDetailsParams.newBuilder().setProductList(productList).build()

        billingClient.queryProductDetailsAsync(params) { result, queryResult ->
            scope.launch {
                if (result.responseCode == BillingClient.BillingResponseCode.OK &&
                    queryResult.productDetailsList.isNotEmpty()
                ) {
                    val productDetails = queryResult.productDetailsList[0]
                    cachedProductDetails[productDetails.productId] = productDetails
                    if (productType == BillingClient.ProductType.SUBS) {
                        val offerToken = extractPlanOfferInfo(productDetails)?.offerToken
                            ?: productDetails.subscriptionOfferDetails?.firstOrNull()?.offerToken
                        if (offerToken.isNullOrEmpty()) {
                            Logger.e(TAG, "No valid offerToken for $productId")
                            _purchaseStatusMessage.value = activity.getString(R.string.billing_error_purchase_failed)
                            return@launch
                        }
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
                        handleLaunchBillingFlowResult(
                            activity,
                            billingClient.launchBillingFlow(activity, flowParams)
                        )
                    }
                } else {
                    Logger.e(TAG, "launchPurchase failed: responseCode=${result.responseCode}, productList empty=${queryResult.productDetailsList.isEmpty()}")
                    _purchaseStatusMessage.value = activity.getString(R.string.billing_error_purchase_failed)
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
        handleLaunchBillingFlowResult(activity, billingClient.launchBillingFlow(activity, flowParams))
    }

    private fun handleLaunchBillingFlowResult(activity: Activity, flowResult: BillingResult) {
        when (flowResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> Unit
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                Logger.d(TAG, "launchBillingFlow: ITEM_ALREADY_OWNED")
                _purchaseStatusMessage.value = activity.getString(R.string.billing_item_already_owned)
                queryPurchases()
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                Logger.d(TAG, "launchBillingFlow: USER_CANCELED")
            }
            else -> {
                Logger.e(TAG, "launchBillingFlow failed: ${flowResult.responseCode} ${flowResult.debugMessage}")
                _purchaseStatusMessage.value = activity.getString(R.string.billing_error_purchase_failed)
            }
        }
    }

    fun restorePurchases() {
        if (_isRestoring.value) return
        if (!isBillingReady) {
            _restoreResult.value = appContext?.getString(R.string.billing_restore_not_connected)
            reconnectAttempt = 0
            connectToPlayBilling()
            return
        }

        _isRestoring.value = true
        restoreTimeoutJob?.cancel()
        restoreTimeoutJob = scope.launch {
            delay(RESTORE_TIMEOUT_MS)
            if (_isRestoring.value) {
                Logger.w(TAG, "restorePurchases timed out")
                _isRestoring.value = false
                _restoreResult.value = appContext?.getString(R.string.billing_restore_timeout)
            }
        }

        var subsOk: Boolean? = null
        var inappsOk: Boolean? = null
        var subsPurchases: List<Purchase> = emptyList()
        var inappsPurchases: List<Purchase> = emptyList()

        fun onQueryComplete() {
            val sOk = subsOk ?: return
            val iOk = inappsOk ?: return
            if (!_isRestoring.value) return // already timed out

            restoreTimeoutJob?.cancel()
            _isRestoring.value = false

            if (!sOk || !iOk) {
                Logger.w(TAG, "restorePurchases failed: subsOk=$sOk, inappsOk=$iOk")
                _restoreResult.value = appContext?.getString(R.string.billing_restore_error)
                return
            }

            val allPurchases = subsPurchases + inappsPurchases
            processPurchases(allPurchases)

            val hasPurchased = allPurchases.any { it.purchaseState == Purchase.PurchaseState.PURCHASED }
            val hasPending = allPurchases.any { it.purchaseState == Purchase.PurchaseState.PENDING }

            _restoreResult.value = when {
                hasPurchased -> appContext?.getString(R.string.billing_restore_success)
                hasPending -> appContext?.getString(R.string.billing_purchase_pending)
                else -> appContext?.getString(R.string.billing_restore_none)
            }
        }

        billingClient.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        ) { result, purchases ->
            scope.launch {
                val ok = result.responseCode == BillingClient.BillingResponseCode.OK
                subsOk = ok
                if (ok) subsPurchases = purchases
                onQueryComplete()
            }
        }

        billingClient.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
        ) { result, purchases ->
            scope.launch {
                val ok = result.responseCode == BillingClient.BillingResponseCode.OK
                inappsOk = ok
                if (ok) inappsPurchases = purchases
                onQueryComplete()
            }
        }
    }

    private fun logPurchaseEvent(purchases: List<Purchase>) {
        if (!::firebaseAnalytics.isInitialized) return
        for (purchase in purchases) {
            if (purchase.purchaseState != Purchase.PurchaseState.PURCHASED) continue
            val productId = purchase.products.firstOrNull()
            val offer = productId?.let { _planOffers.value[it] }
            val oneTimeOffer = productId?.let { cachedProductDetails[it]?.oneTimePurchaseOfferDetails }
            val priceValue = offer?.priceAmountMicros?.let { it / 1_000_000.0 }
                ?: oneTimeOffer?.priceAmountMicros?.let { it / 1_000_000.0 }
            val currency = offer?.priceCurrencyCode?.takeIf { it.isNotBlank() }
                ?: oneTimeOffer?.priceCurrencyCode

            val bundle = Bundle().apply {
                putString(FirebaseAnalytics.Param.TRANSACTION_ID, purchase.orderId)
                putString(FirebaseAnalytics.Param.ITEM_ID, purchase.products.joinToString())
                if (priceValue != null) {
                    putDouble(FirebaseAnalytics.Param.VALUE, priceValue)
                }
                if (!currency.isNullOrBlank()) {
                    putString(FirebaseAnalytics.Param.CURRENCY, currency)
                }
            }
            firebaseAnalytics.logEvent(FirebaseAnalytics.Event.PURCHASE, bundle)
        }
    }
}
