package com.zeetech.uninstaller.bulk.apk.extractor.cleaner

import android.app.Activity
import android.content.Context
import android.os.Bundle
// Logging routed through Logger to avoid debug output in production
import java.lang.ref.WeakReference
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.ads.mediation.admob.AdMobAdapter
// No import needed for BuildConfig in same package
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.appopen.AppOpenAd
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdOptions
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.google.android.ump.ConsentDebugSettings
import com.google.android.ump.ConsentForm
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import com.google.firebase.Firebase
import com.google.firebase.remoteconfig.remoteConfig
import com.google.firebase.remoteconfig.remoteConfigSettings

private const val TAG = "AdManager"

// NOTE: Test ad unit IDs removed from source. Production IDs below are used.

object AdManager {
    const val DEBUG_SUPPRESS_ADS = false // Set to false for production

    // Weak activity reference
    private var activityRef: WeakReference<Activity>? = null
    private fun currentActivity(): Activity? = activityRef?.get()
    fun bindActivity(activity: Activity) { activityRef = WeakReference(activity) }

    // Application context
    private var appCtx: Context? = null
    fun getAppContext(): Context? = appCtx

    // Ad unit IDs (production)
    private const val AD_UNIT_APP_OPEN: String = "ca-app-pub-6425054459696619/3748084648"
    private const val AD_UNIT_INTERSTITIAL: String = "ca-app-pub-6425054459696619/8013363790"
    private const val AD_UNIT_REWARDED: String = "ca-app-pub-6425054459696619/1377906329"
    private const val AD_UNIT_BANNER: String = "ca-app-pub-6425054459696619/9326445462"
    private const val AD_UNIT_NATIVE: String = "ca-app-pub-6425054459696619/3786222715"

    // Consent / personalization flags
    private var isPersonalizedAdsAllowed: Boolean = true

    // Single-active ad lock
    private var isAdShowing = false

    // AppOpen
    private var appOpenAd: AppOpenAd? = null
    private var appOpenAdLoading = false
    private var appOpenShownThisColdStart = false
    private var pendingShowAppOpenOnLoad = false
    // If true, allow showing App Open on every foreground resume (not just once per cold start)
    // Set to false to avoid showing App Open on every resume; prefer cold-start only.
    var appOpenShowEveryResume: Boolean = true
    // Tracks whether the application lifecycle onStart has run at least once.
    // Used by MainActivity to decide first-start behavior across Activity recreations.
    var appLifecycleFirstStart = true
    
    // Tracks if an app open ad was successfully rendered on screen
    var appOpenWasActuallyShown = false
    
    // Called when an app open ad is dismissed — set by MainActivity before showing
    var onAppOpenAdDismissed: (() -> Unit)? = null

    // Interstitial
    private var interstitialAd: InterstitialAd? = null
    private var interstitialLoading = false

    // Rewarded
    private var rewardedAd: RewardedAd? = null
    private var rewardedLoading = false
    private val _isRewardedReadyFlow = MutableStateFlow(false)
    val isRewardedReadyFlow = _isRewardedReadyFlow.asStateFlow()
    var rewardedUnlockActive = false

    // Single universal interstitial event counter (used by all contextual triggers)
    // No persistence — counter is in-memory only

    // Preserve selection-cycle semantics (only fire once while user has >=3 selected)
    // No critical-flow suppression — event-based throttle controls shows

    // Remote Config flags
    private var adsEnabled = true
    private var bannerAdsEnabled = true
    private var nativeAdsEnabled = true
    private var interstitialAdsEnabled = true
    private var rewardedAdsEnabled = true
    private var appOpenAdsEnabled = true
    private var alwaysOnInterstitialEnabled = true
    private var counterInterstitialEnabled = true
    private var interstitialFrequency = 3

    // Native Advanced Ads (bounded LRU cache keyed by list slot so scrolling loads distinct ads)
    private const val MAX_CACHED_NATIVE_ADS = 6
    private val nativeAdSlots = LinkedHashMap<String, NativeAd>(8, 0.75f, true)
    private val loadingNativeSlots = mutableSetOf<String>()
    private val nativeSlotCallbacks = mutableMapOf<String, MutableList<(NativeAd?) -> Unit>>()
    private val _isMobileAdsReady = MutableStateFlow(false)
    val isMobileAdsReady = _isMobileAdsReady.asStateFlow()
    private val _nativeAdsAllowed = MutableStateFlow(true)
    val nativeAdsAllowed = _nativeAdsAllowed.asStateFlow()

    // Shared Interstitial Counter (Category 2)
    private var eventCount = 0

    // Selection cycle guard (resets when user deselects all)
    private var selectionCycleTriggered = false

    // Initialize and preload
    fun initialize(activity: Activity) {
        appCtx = activity.applicationContext
        bindActivity(activity)
        
        // Initialize Remote Config
        fetchRemoteConfig()

        // Mark that we want to show an App Open on this cold start when it's available
        pendingShowAppOpenOnLoad = true
        // ✅ Collect consent FIRST (GDPR / AdMob policy), then initialize MobileAds
        requestConsent(activity) {
            MobileAds.initialize(activity.applicationContext) {
                Logger.d(TAG, "MobileAds initialized")
                _isMobileAdsReady.value = true
                loadInterstitial()
                loadRewarded()
                loadAppOpen()
                preloadNativeAd("0_0")
            }
        }
    }

    private fun fetchRemoteConfig() {
        try {
            val remoteConfig = com.google.firebase.Firebase.remoteConfig
            val configSettings = remoteConfigSettings {
                minimumFetchIntervalInSeconds = if (BuildConfig.DEBUG) 0 else 3600
            }
            remoteConfig.setConfigSettingsAsync(configSettings)
            remoteConfig.setDefaultsAsync(mapOf(
                "ads_enabled" to true,
                "banner_ads_enabled" to true,
                "native_ads_enabled" to true,
                "interstitial_ads_enabled" to true,
                "rewarded_ads_enabled" to true,
                "app_open_ads_enabled" to true,
                "always_on_interstitial_enabled" to true,
                "counter_interstitial_enabled" to true,
                "interstitial_counter_frequency" to 3
            ))

            remoteConfig.fetchAndActivate().addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    adsEnabled = remoteConfig.getBoolean("ads_enabled")
                    bannerAdsEnabled = remoteConfig.getBoolean("banner_ads_enabled")
                    val nativeValue = remoteConfig.getValue("native_ads_enabled")
                    nativeAdsEnabled = if (nativeValue.source == com.google.firebase.remoteconfig.FirebaseRemoteConfig.VALUE_SOURCE_REMOTE) {
                        nativeValue.asBoolean()
                    } else {
                        true
                    }
                    _nativeAdsAllowed.value = adsEnabled && nativeAdsEnabled && !DEBUG_SUPPRESS_ADS
                    interstitialAdsEnabled = remoteConfig.getBoolean("interstitial_ads_enabled")
                    rewardedAdsEnabled = remoteConfig.getBoolean("rewarded_ads_enabled")
                    appOpenAdsEnabled = remoteConfig.getBoolean("app_open_ads_enabled")
                    alwaysOnInterstitialEnabled = remoteConfig.getBoolean("always_on_interstitial_enabled")
                    counterInterstitialEnabled = remoteConfig.getBoolean("counter_interstitial_enabled")
                    interstitialFrequency = remoteConfig.getLong("interstitial_counter_frequency").toInt().coerceAtLeast(1)
                    if (!nativeAdsEnabled || !adsEnabled) {
                        clearNativeAds()
                    }
                    Logger.d(TAG, "Remote Config updated: adsEnabled=$adsEnabled, freq=$interstitialFrequency")
                }
            }
        } catch (e: Exception) {
            Logger.w(TAG, "Remote Config initialization failed: ${e.message}")
        }
    }

    // --- UMP consent helper
    private fun requestConsent(activity: Activity, onComplete: () -> Unit) {
        try {
            val params = ConsentRequestParameters.Builder().build()
            val consentInformation = UserMessagingPlatform.getConsentInformation(activity)
            consentInformation.requestConsentInfoUpdate(
                activity,
                params,
                {
                    try {
                        if (consentInformation.isConsentFormAvailable) {
                            UserMessagingPlatform.loadConsentForm(
                                activity,
                                { form ->
                                    form.show(activity) { /* dismissed */
                                        isPersonalizedAdsAllowed = consentInformation.consentStatus == ConsentInformation.ConsentStatus.OBTAINED
                                        onComplete()
                                    }
                                },
                                { error ->
                                    Logger.w(TAG, "Consent form load failed: ${error.message}")
                                    isPersonalizedAdsAllowed = consentInformation.consentStatus == ConsentInformation.ConsentStatus.OBTAINED
                                    onComplete()
                                }
                            )
                        } else {
                            isPersonalizedAdsAllowed = consentInformation.consentStatus == ConsentInformation.ConsentStatus.OBTAINED
                            onComplete()
                        }
                    } catch (e: Exception) {
                        Logger.w(TAG, "Consent form flow failed: ${e.message}")
                        onComplete()
                    }
                },
                { error ->
                    Logger.w(TAG, "Consent info update failed: ${error.message}")
                    onComplete()
                }
            )
        } catch (e: Exception) {
            Logger.w(TAG, "UMP not available or error: ${e.message}")
            onComplete()
        }
    }

    // --- Helpers: cooldown enforcement
    private fun canShowFullScreen(): Boolean {
        if (!adsEnabled) return false
        if (DEBUG_SUPPRESS_ADS) return false
        if (isAdShowing) return false
        if (BillingManager.isPremium.value) return false
        return true
    }

    // --- Full-screen ad rate limiting
    private var appOpenResumeCount = 0 // Used for skip-1 logic
    

    // --- AdRequest builder honoring consent
    private fun buildAdRequest(): AdRequest {
        val builder = AdRequest.Builder()
        if (!isPersonalizedAdsAllowed) {
            val extras = Bundle()
            extras.putString("npa", "1")
            builder.addNetworkExtrasBundle(AdMobAdapter::class.java, extras)
        }
        return builder.build()
    }

    // --- App Open
    private fun loadAppOpen() {
        val ctx = appCtx ?: return
        if (!adsEnabled || !appOpenAdsEnabled) return
        if (appOpenAd != null || appOpenAdLoading) return
        appOpenAdLoading = true
        AppOpenAd.load(
            ctx,
            AD_UNIT_APP_OPEN,
            buildAdRequest(),
            object : AppOpenAd.AppOpenAdLoadCallback() {
                override fun onAdLoaded(ad: AppOpenAd) {
                    appOpenAd = ad
                    appOpenAdLoading = false
                    Logger.d(TAG, "App open ad loaded")
                    if (pendingShowAppOpenOnLoad && !appOpenShownThisColdStart) {
                        pendingShowAppOpenOnLoad = false
                        // show when available
                        // run on UI thread via current activity if possible
                        currentActivity()?.runOnUiThread {
                            try {
                                showAppOpenAdIfAvailable()
                            } catch (_: Exception) {}
                        }
                    }
                }
                override fun onAdFailedToLoad(error: LoadAdError) {
                    appOpenAdLoading = false
                    Logger.w(TAG, "App open ad failed: ${error.message}")
                }
            }
        )
    }

    fun isAdShowing(): Boolean = isAdShowing

    fun isAppOpenReady(): Boolean = appOpenAd != null && adsEnabled && appOpenAdsEnabled && !BillingManager.isPremium.value

    fun showAppOpenAdIfAvailable(onDismiss: () -> Unit = {}) {
        if (BillingManager.isPremium.value) {
            onDismiss()
            return
        }
        if (!adsEnabled || !appOpenAdsEnabled) { onDismiss(); return }
        if (DEBUG_SUPPRESS_ADS) { onDismiss(); return }
        if (isAdShowing) return // Don't call onDismiss if an ad is already visible
        
        val activity = currentActivity() ?: run { onDismiss(); return }
        val ad = appOpenAd ?: run { onDismiss(); return }

        if (appOpenShownThisColdStart) {
            // After cold start, we use skip-1 logic for resumes
            appOpenResumeCount++
            if (appOpenResumeCount % 2 == 0) {
                // Even count -> Skip
                Logger.d(TAG, "App open ad skipped (skip-1 logic, resume #$appOpenResumeCount)")
                onDismiss()
                return
            }
            Logger.d(TAG, "App open ad showing (skip-1 logic, resume #$appOpenResumeCount)")
        } else {
            Logger.d(TAG, "App open ad showing (cold start)")
        }

        isAdShowing = true
        appOpenWasActuallyShown = false
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdShowedFullScreenContent() {
                appOpenWasActuallyShown = true
            }
            override fun onAdDismissedFullScreenContent() {
                isAdShowing = false
                appOpenAd = null
                appOpenShownThisColdStart = true
                loadAppOpen()
                onDismiss()
                if (appOpenWasActuallyShown) {
                    onAppOpenAdDismissed?.invoke()
                    onAppOpenAdDismissed = null
                }
            }
            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                isAdShowing = false
                appOpenAd = null
                loadAppOpen()
                onDismiss()
            }
        }
        ad.show(activity)
    }

    // --- Interstitial
    private fun loadInterstitial() {
        val ctx = appCtx ?: return
        if (!adsEnabled || !interstitialAdsEnabled) return
        if (interstitialAd != null || interstitialLoading) return
        interstitialLoading = true
        InterstitialAd.load(
            ctx,
            AD_UNIT_INTERSTITIAL,
            buildAdRequest(),
            object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(ad: InterstitialAd) {
                    interstitialAd = ad
                    interstitialLoading = false
                    Logger.d(TAG, "Interstitial loaded")
                }
                override fun onAdFailedToLoad(error: LoadAdError) {
                    interstitialLoading = false
                    Logger.w(TAG, "Interstitial failed: ${error.message}")
                }
            }
        )
    }

    fun showInterstitial(onDismiss: () -> Unit = {}, ignoreCooldown: Boolean = false) {
        if (BillingManager.isPremium.value) {
            onDismiss()
            return
        }
        if (!adsEnabled || !interstitialAdsEnabled) { onDismiss(); return }
        if (DEBUG_SUPPRESS_ADS) { onDismiss(); return }
        
        // Category 2 (Counter) ads must respect global cooldowns/caps.
        // Category 1 (Always-On) bypasses the 90s cooldown but still respects the "Is Ad Showing" lock.
        if (!ignoreCooldown && !canShowFullScreen()) {
            onDismiss()
            return
        }

        val activity = currentActivity() ?: run { onDismiss(); return }

        val ad = interstitialAd
        if (ad == null || isAdShowing) {
            loadInterstitial()
            onDismiss()
            return
        }

        isAdShowing = true
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdShowedFullScreenContent() {
            }
            override fun onAdDismissedFullScreenContent() {
                isAdShowing = false
                interstitialAd = null
                loadInterstitial()
                onDismiss()
            }
            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                isAdShowing = false
                interstitialAd = null
                loadInterstitial()
                onDismiss()
            }
        }
        ad.show(activity)
    }

    // --- Rewarded
    fun loadRewarded() {
        val ctx = appCtx ?: return
        if (!adsEnabled || !rewardedAdsEnabled) return
        if (rewardedAd != null || rewardedLoading) return
        rewardedLoading = true
        RewardedAd.load(
            ctx,
            AD_UNIT_REWARDED,
            buildAdRequest(),
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(ad: RewardedAd) {
                    rewardedAd = ad
                    rewardedLoading = false
                    _isRewardedReadyFlow.value = true
                    Logger.d(TAG, "Rewarded ad loaded")
                }
                override fun onAdFailedToLoad(error: LoadAdError) {
                    rewardedLoading = false
                    _isRewardedReadyFlow.value = false
                    Logger.w(TAG, "Rewarded failed: ${error.message}")
                }
            }
        )
    }

    fun showRewarded(onRewardEarned: () -> Unit, onDismiss: () -> Unit = {}) {
        if (BillingManager.isPremium.value) {
            onRewardEarned()
            return
        }
        if (!adsEnabled || !rewardedAdsEnabled) {
            onRewardEarned()
            return
        }
        if (DEBUG_SUPPRESS_ADS) {
            rewardedUnlockActive = true
            onRewardEarned()
            return
        }
        val activity = currentActivity() ?: run { onDismiss(); return }
        val ad = rewardedAd
        if (ad == null || isAdShowing) {
            loadRewarded()
            onDismiss()
            return
        }
        isAdShowing = true
        var isRewardEarned = false
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdShowedFullScreenContent() {
            }
            override fun onAdDismissedFullScreenContent() {
                isAdShowing = false
                rewardedAd = null
                _isRewardedReadyFlow.value = false
                loadRewarded()
                if (isRewardEarned) onRewardEarned()
                onDismiss()
            }
            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                isAdShowing = false
                rewardedAd = null
                _isRewardedReadyFlow.value = false
                loadRewarded()
                onDismiss()
            }
        }
        ad.show(activity) { _ ->
            rewardedUnlockActive = true
            isRewardEarned = true
        }
    }

    fun isRewardedReady() = rewardedAd != null

    // --- Banner helper (returns configured AdView)
    fun createAdaptiveBanner(
        context: Context,
        onLoaded: () -> Unit = {},
        onFailed: () -> Unit = {}
    ): AdView? {
        if (!adsEnabled || !bannerAdsEnabled) {
            onFailed()
            return null
        }
        val adView = AdView(context).apply {
            val displayMetrics = context.resources.displayMetrics
            val adWidth = (displayMetrics.widthPixels / displayMetrics.density).toInt()
            setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(context, adWidth))
            adUnitId = AD_UNIT_BANNER
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
            // Ensure the native AdView has no background/padding so the Compose
            // layout behind it shows through and there is no visible "cover".
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setPadding(0, 0, 0, 0)
            try {
                // AdView extends ViewGroup; disable clipping to padding when available.
                this.setClipToPadding(false)
            } catch (_: Exception) { /* best-effort */ }
            adListener = object : AdListener() {
                override fun onAdLoaded() {
                    onLoaded()
                }
                override fun onAdFailedToLoad(error: LoadAdError) {
                    onFailed()
                }
            }
        }
        adView.loadAd(buildAdRequest())
        return adView
    }

    fun destroyBanner(adView: AdView?) { adView?.destroy() }

    // --- Native Advanced Ads for App List
    fun isNativeAdEnabled(): Boolean =
        adsEnabled && nativeAdsEnabled && !DEBUG_SUPPRESS_ADS && !BillingManager.isPremium.value

    fun preloadNativeAd(slotKey: String) {
        getOrLoadNativeAd(slotKey) { /* warm cache */ }
    }

    fun getOrLoadNativeAd(slotKey: String, onResult: (NativeAd?) -> Unit) {
        if (!isNativeAdEnabled() || !_isMobileAdsReady.value) {
            onResult(null)
            return
        }
        val existing = nativeAdSlots[slotKey]
        if (existing != null) {
            onResult(existing)
            return
        }

        val ctx = appCtx ?: run {
            onResult(null)
            return
        }

        val callbacks = nativeSlotCallbacks.getOrPut(slotKey) { mutableListOf() }
        callbacks.add(onResult)

        if (!loadingNativeSlots.add(slotKey)) {
            return
        }

        val options = NativeAdOptions.Builder()
            .setAdChoicesPlacement(NativeAdOptions.ADCHOICES_TOP_RIGHT)
            .setRequestMultipleImages(false)
            .build()

        val adLoader = AdLoader.Builder(ctx, AD_UNIT_NATIVE)
            .forNativeAd { nativeAd ->
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (!isNativeAdEnabled()) {
                        nativeAd.destroy()
                        loadingNativeSlots.remove(slotKey)
                        nativeSlotCallbacks.remove(slotKey)?.forEach { it(null) }
                        return@post
                    }
                    Logger.d(TAG, "Native ad loaded for slot=$slotKey headline=${nativeAd.headline}")
                    loadingNativeSlots.remove(slotKey)
                    val previous = nativeAdSlots.put(slotKey, nativeAd)
                    if (previous != null && previous !== nativeAd) {
                        previous.destroy()
                    }
                    while (nativeAdSlots.size > MAX_CACHED_NATIVE_ADS) {
                        val eldestKey = nativeAdSlots.entries.firstOrNull()?.key ?: break
                        nativeAdSlots.remove(eldestKey)?.destroy()
                    }
                    nativeSlotCallbacks.remove(slotKey)?.forEach { it(nativeAd) }
                }
            }
            .withAdListener(object : AdListener() {
                override fun onAdFailedToLoad(error: LoadAdError) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        Logger.w(TAG, "Native ad failed for slot=$slotKey: ${error.message}")
                        loadingNativeSlots.remove(slotKey)
                        nativeSlotCallbacks.remove(slotKey)?.forEach { it(null) }
                    }
                }
            })
            .withNativeAdOptions(options)
            .build()

        adLoader.loadAd(buildAdRequest())
    }

    fun clearNativeAds() {
        loadingNativeSlots.clear()
        nativeSlotCallbacks.clear()
        nativeAdSlots.values.forEach { it.destroy() }
        nativeAdSlots.clear()
    }

    // --- Category 1: Always-On Method
    fun showInterstitialAlwaysOn(onDismiss: () -> Unit = {}) {
        if (BillingManager.isPremium.value) {
            onDismiss()
            return
        }
        if (!adsEnabled || !interstitialAdsEnabled || !alwaysOnInterstitialEnabled) { onDismiss(); return }
        if (isAdShowing) { onDismiss(); return }
        // Show immediately — no cooldown for Always-On
        showInterstitial(onDismiss, ignoreCooldown = true)
    }

    // --- Category 2: Counter Method
    private fun recordCounterEvent(onDismiss: () -> Unit = {}) {
        if (!adsEnabled || !interstitialAdsEnabled || !counterInterstitialEnabled) {
            Logger.d(TAG, "Counter event ignored: adsEnabled=$adsEnabled, interstitialAdsEnabled=$interstitialAdsEnabled, counterInterstitialEnabled=$counterInterstitialEnabled")
            onDismiss()
            return
        }
        eventCount++
        val shouldShow = eventCount % interstitialFrequency == 0
        Logger.d(TAG, "Counter event #$eventCount (freq=$interstitialFrequency). shouldShow=$shouldShow")
        if (shouldShow && !isAdShowing) {
            showInterstitial(onDismiss)
        } else {
            if (isAdShowing) Logger.d(TAG, "Counter event suppressed: Ad is already showing")
            onDismiss()
        }
    }

    fun onHomeRefreshTapped() {
        recordCounterEvent()
    }

    fun onHistoryRefreshTapped() {
        // Only removing the interstitial counter call as per plan
    }

    fun onSelectionChanged(newCount: Int) {
        if (newCount == 0) selectionCycleTriggered = false
        if (newCount >= 3 && !selectionCycleTriggered) {
            selectionCycleTriggered = true
            recordCounterEvent()
        }
    }

    fun onSelectAll() {
        selectionCycleTriggered = true
        recordCounterEvent()
    }

    fun onTabSwitchedByClick() {
        recordCounterEvent()
    }

    fun onTabSwitchedBySwipe() {
        recordCounterEvent()
    }

    fun onEnteredSettings() {
        loadInterstitial()
    }

    fun onNavigatedHomeFromSettings() {
        recordCounterEvent()
    }

    fun onExtractApkSuccess(onDismiss: () -> Unit = {}) {
        recordCounterEvent(onDismiss)
    }

    fun onNavigateToHistory(onDismiss: () -> Unit = {}) {
        onDismiss()
    }

    fun onCleanFinishedDone(onDismiss: () -> Unit = {}) {
        showInterstitialAlwaysOn(onDismiss)
    }

    fun onOptimizedScreenDone(onDismiss: () -> Unit = {}) {
        recordCounterEvent(onDismiss)
    }

    fun onCleanFinishedCancel(onDismiss: () -> Unit = {}) {
        recordCounterEvent(onDismiss)
    }

    fun onSingleUninstallFromBar(onDismiss: () -> Unit = {}) {
        recordCounterEvent(onDismiss)
    }

    fun onUninstallConfirmed(onDismiss: () -> Unit = {}) {
        showInterstitialAlwaysOn(onDismiss)
    }

    fun onSwipeToRefresh() {
        recordCounterEvent()
    }
}
