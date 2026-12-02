package com.zeetech.uninstaller.bulk.apk.extractor.cleaner

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.WindowInsets
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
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
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import com.google.firebase.Firebase
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.remoteConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference

private const val TAG = "AdManager"

object AdManager {
    const val DEBUG_SUPPRESS_ADS = false // Set to false for production

    private const val APP_OPEN_MAX_AGE_MS = 4 * 60 * 60 * 1000L
    private const val INTERSTITIAL_COOLDOWN_MS = 90_000L

    // Weak activity reference
    private var activityRef: WeakReference<Activity>? = null
    private fun currentActivity(): Activity? = activityRef?.get()
    fun bindActivity(activity: Activity) { activityRef = WeakReference(activity) }

    // Application context
    private var appCtx: Context? = null
    fun getAppContext(): Context? = appCtx

    // Ad unit IDs: official Google test IDs in DEBUG, production IDs in RELEASE
    private val AD_UNIT_APP_OPEN: String
        get() = if (BuildConfig.DEBUG) "ca-app-pub-3940256099942544/9257395921"
        else "ca-app-pub-6425054459696619/3748084648"

    private val AD_UNIT_INTERSTITIAL: String
        get() = if (BuildConfig.DEBUG) "ca-app-pub-3940256099942544/1033173712"
        else "ca-app-pub-6425054459696619/8013363790"

    private val AD_UNIT_REWARDED: String
        get() = if (BuildConfig.DEBUG) "ca-app-pub-3940256099942544/5224354917"
        else "ca-app-pub-6425054459696619/1377906329"

    private val AD_UNIT_BANNER: String
        get() = if (BuildConfig.DEBUG) "ca-app-pub-3940256099942544/9214589741"
        else "ca-app-pub-6425054459696619/9326445462"

    private val AD_UNIT_NATIVE: String
        get() = if (BuildConfig.DEBUG) "ca-app-pub-3940256099942544/2247696110"
        else "ca-app-pub-6425054459696619/3786222715"

    // Initialization & Consent State
    private var initialized = false
    private var mobileAdsInitStarted = false

    private val _canRequestAds = MutableStateFlow(false)
    val canRequestAds: StateFlow<Boolean> = _canRequestAds.asStateFlow()

    private val _privacyOptionsRequired = MutableStateFlow(false)
    val privacyOptionsRequired: StateFlow<Boolean> = _privacyOptionsRequired.asStateFlow()

    // Single-active ad lock
    private var isAdShowing = false

    // AppOpen
    private var appOpenAd: AppOpenAd? = null
    private var appOpenAdLoading = false
    private var appOpenLoadTimeMs: Long = 0L
    private var appOpenShownThisColdStart = false
    private var pendingShowAppOpenOnLoad = false
    private var suppressNextAppOpen = false
    private var appOpenResumeCount = 0

    // If true, allow showing App Open on every foreground resume (with skip-1);
    // if false, show only on cold start.
    var appOpenShowEveryResume: Boolean = true
    var appLifecycleFirstStart = true
    var appOpenWasActuallyShown = false
    var onAppOpenAdDismissed: (() -> Unit)? = null

    // Interstitial
    private var interstitialAd: InterstitialAd? = null
    private var interstitialLoading = false
    private var lastInterstitialShownMs: Long = 0L

    // Rewarded
    private var rewardedAd: RewardedAd? = null
    private var rewardedLoading = false
    private val _isRewardedReadyFlow = MutableStateFlow(false)
    val isRewardedReadyFlow: StateFlow<Boolean> = _isRewardedReadyFlow.asStateFlow()
    var rewardedUnlockActive = false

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

    // Native Advanced Ads (bounded LRU cache with deferred destruction for bound views)
    private const val MAX_CACHED_NATIVE_ADS = 12
    private val nativeAdSlots = LinkedHashMap<String, NativeAd>(16, 0.75f, true)
    private val boundNativeSlots = mutableSetOf<String>()
    private val boundEvictedAds = mutableMapOf<String, NativeAd>()
    private val loadingNativeSlots = mutableSetOf<String>()
    private val nativeSlotCallbacks = mutableMapOf<String, MutableList<(NativeAd?) -> Unit>>()

    private val _isMobileAdsReady = MutableStateFlow(false)
    val isMobileAdsReady: StateFlow<Boolean> = _isMobileAdsReady.asStateFlow()

    private val _nativeAdsAllowed = MutableStateFlow(false)
    val nativeAdsAllowed: StateFlow<Boolean> = _nativeAdsAllowed.asStateFlow()

    private val _bannerAdsAllowed = MutableStateFlow(false)
    val bannerAdsAllowed: StateFlow<Boolean> = _bannerAdsAllowed.asStateFlow()

    // Shared Interstitial Counter
    private var eventCount = 0

    // Initialize and preload (guarded against Activity recreation / rotation)
    fun initialize(activity: Activity) {
        appCtx = activity.applicationContext
        bindActivity(activity)

        if (initialized) {
            return
        }
        initialized = true

        // Apply any already-activated Remote Config values without overwriting singleton defaults
        try {
            applyRemoteConfig(Firebase.remoteConfig)
        } catch (e: Exception) {
            Logger.w(TAG, "Initial Remote Config read failed: ${e.message}")
        }
        fetchRemoteConfig()

        pendingShowAppOpenOnLoad = true

        // Collect UMP consent FIRST, then initialize MobileAds only when canRequestAds() is true
        requestConsent(activity) { canRequest ->
            if (canRequest) {
                initializeMobileAdsIfNeeded(activity.applicationContext)
            } else {
                pendingShowAppOpenOnLoad = false
                Logger.d(TAG, "Consent does not allow requesting ads yet")
            }
        }
    }

    private fun initializeMobileAdsIfNeeded(context: Context) {
        if (mobileAdsInitStarted || !_canRequestAds.value) return
        mobileAdsInitStarted = true
        MobileAds.initialize(context.applicationContext) {
            Logger.d(TAG, "MobileAds initialized")
            _isMobileAdsReady.value = true
            refreshAdAllowedStates()
            if (canPreloadAds()) {
                loadInterstitial()
                loadRewarded()
                loadAppOpen()
                preloadNativeAd("0_0")
            }
        }
    }

    private fun canPreloadAds(): Boolean =
        !BillingManager.isPremium.value && !DEBUG_SUPPRESS_ADS && _canRequestAds.value

    private fun refreshAdAllowedStates() {
        val allowedBase = _canRequestAds.value && adsEnabled && !DEBUG_SUPPRESS_ADS && !BillingManager.isPremium.value
        _nativeAdsAllowed.value = allowedBase && nativeAdsEnabled
        _bannerAdsAllowed.value = allowedBase && bannerAdsEnabled
        _isRewardedReadyFlow.value = isRewardedReady()
    }

    private fun getRemoteBoolean(rc: FirebaseRemoteConfig, key: String, default: Boolean = true): Boolean {
        val value = rc.getValue(key)
        return if (value.source == FirebaseRemoteConfig.VALUE_SOURCE_REMOTE) {
            value.asBoolean()
        } else {
            default
        }
    }

    fun applyRemoteConfig(remoteConfig: FirebaseRemoteConfig) {
        adsEnabled = getRemoteBoolean(remoteConfig, "ads_enabled", true)
        bannerAdsEnabled = getRemoteBoolean(remoteConfig, "banner_ads_enabled", true)
        nativeAdsEnabled = getRemoteBoolean(remoteConfig, "native_ads_enabled", true)
        interstitialAdsEnabled = getRemoteBoolean(remoteConfig, "interstitial_ads_enabled", true)
        rewardedAdsEnabled = getRemoteBoolean(remoteConfig, "rewarded_ads_enabled", true)
        appOpenAdsEnabled = getRemoteBoolean(remoteConfig, "app_open_ads_enabled", true)
        alwaysOnInterstitialEnabled = getRemoteBoolean(remoteConfig, "always_on_interstitial_enabled", true)
        counterInterstitialEnabled = getRemoteBoolean(remoteConfig, "counter_interstitial_enabled", true)
        val freqValue = remoteConfig.getValue("interstitial_counter_frequency")
        interstitialFrequency = if (freqValue.source == FirebaseRemoteConfig.VALUE_SOURCE_REMOTE) {
            freqValue.asLong().toInt().coerceAtLeast(1)
        } else {
            3
        }
        refreshAdAllowedStates()
        if (!nativeAdsEnabled || !adsEnabled) {
            clearNativeAds()
        }
        Logger.d(TAG, "Remote Config applied: adsEnabled=$adsEnabled, freq=$interstitialFrequency")
    }

    private fun fetchRemoteConfig() {
        try {
            val remoteConfig = Firebase.remoteConfig
            remoteConfig.fetchAndActivate().addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    applyRemoteConfig(remoteConfig)
                }
            }
        } catch (e: Exception) {
            Logger.w(TAG, "Remote Config fetch failed: ${e.message}")
        }
    }

    // --- UMP consent helper
    private fun updateConsentState(consentInformation: ConsentInformation) {
        _canRequestAds.value = consentInformation.canRequestAds()
        _privacyOptionsRequired.value =
            consentInformation.privacyOptionsRequirementStatus ==
                ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
        refreshAdAllowedStates()
    }

    private fun requestConsent(activity: Activity, onComplete: (Boolean) -> Unit) {
        try {
            val params = ConsentRequestParameters.Builder().build()
            val consentInformation = UserMessagingPlatform.getConsentInformation(activity)
            consentInformation.requestConsentInfoUpdate(
                activity,
                params,
                {
                    UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { formError ->
                        if (formError != null) {
                            Logger.w(TAG, "Consent form error: ${formError.message}")
                        }
                        updateConsentState(consentInformation)
                        onComplete(consentInformation.canRequestAds())
                    }
                },
                { error ->
                    Logger.w(TAG, "Consent info update failed: ${error.message}")
                    updateConsentState(consentInformation)
                    onComplete(consentInformation.canRequestAds())
                }
            )
        } catch (e: Exception) {
            Logger.w(TAG, "UMP not available or error: ${e.message}")
            _canRequestAds.value = false
            _privacyOptionsRequired.value = false
            refreshAdAllowedStates()
            onComplete(false)
        }
    }

    fun showPrivacyOptionsForm(activity: Activity, onComplete: () -> Unit = {}) {
        try {
            val consentInformation = UserMessagingPlatform.getConsentInformation(activity)
            UserMessagingPlatform.showPrivacyOptionsForm(activity) { formError ->
                if (formError != null) {
                    Logger.w(TAG, "Privacy options form error: ${formError.message}")
                }
                updateConsentState(consentInformation)
                if (_canRequestAds.value) {
                    initializeMobileAdsIfNeeded(activity.applicationContext)
                }
                onComplete()
            }
        } catch (e: Exception) {
            Logger.w(TAG, "Privacy options form failed: ${e.message}")
            onComplete()
        }
    }

    // --- Helpers: cooldown enforcement
    private fun canShowFullScreen(): Boolean {
        if (!_canRequestAds.value) return false
        if (!adsEnabled) return false
        if (DEBUG_SUPPRESS_ADS) return false
        if (isAdShowing) return false
        if (BillingManager.isPremium.value) return false
        if (System.currentTimeMillis() - lastInterstitialShownMs < INTERSTITIAL_COOLDOWN_MS) return false
        return true
    }

    // --- AdRequest builder (relies on UMP TCFv2 signals)
    private fun buildAdRequest(): AdRequest = AdRequest.Builder().build()

    // --- App Open
    fun suppressNextAppOpenOnResume() {
        suppressNextAppOpen = true
    }

    fun clearPendingAppOpen() {
        pendingShowAppOpenOnLoad = false
        onAppOpenAdDismissed = null
    }

    private fun isAppOpenAdFresh(): Boolean {
        if (appOpenAd == null) return false
        return (System.currentTimeMillis() - appOpenLoadTimeMs) < APP_OPEN_MAX_AGE_MS
    }

    private fun loadAppOpen() {
        val ctx = appCtx ?: return
        if (!canPreloadAds()) return
        if (!adsEnabled || !appOpenAdsEnabled) return
        if (appOpenAd != null && !isAppOpenAdFresh()) {
            appOpenAd = null
        }
        if (appOpenAd != null || appOpenAdLoading) return
        appOpenAdLoading = true
        AppOpenAd.load(
            ctx,
            AD_UNIT_APP_OPEN,
            buildAdRequest(),
            object : AppOpenAd.AppOpenAdLoadCallback() {
                override fun onAdLoaded(ad: AppOpenAd) {
                    appOpenAd = ad
                    appOpenLoadTimeMs = System.currentTimeMillis()
                    appOpenAdLoading = false
                    Logger.d(TAG, "App open ad loaded")
                    if (pendingShowAppOpenOnLoad && !appOpenShownThisColdStart) {
                        pendingShowAppOpenOnLoad = false
                        currentActivity()?.runOnUiThread {
                            try {
                                showAppOpenAdIfAvailable()
                            } catch (_: Exception) {
                                onAppOpenAdDismissed = null
                            }
                        }
                    }
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    appOpenAdLoading = false
                    pendingShowAppOpenOnLoad = false
                    Logger.w(TAG, "App open ad failed: ${error.message}")
                }
            }
        )
    }

    fun isAdShowing(): Boolean = isAdShowing

    fun isAppOpenReady(): Boolean {
        if (appOpenAd != null && !isAppOpenAdFresh()) {
            appOpenAd = null
            loadAppOpen()
            return false
        }
        return appOpenAd != null &&
            _canRequestAds.value &&
            adsEnabled &&
            appOpenAdsEnabled &&
            !DEBUG_SUPPRESS_ADS &&
            !BillingManager.isPremium.value
    }

    fun showAppOpenAdIfAvailable(onDismiss: () -> Unit = {}) {
        pendingShowAppOpenOnLoad = false

        if (suppressNextAppOpen) {
            suppressNextAppOpen = false
            Logger.d(TAG, "App open ad suppressed for external intent return")
            onAppOpenAdDismissed = null
            onDismiss()
            return
        }

        if (BillingManager.isPremium.value || !_canRequestAds.value || !adsEnabled || !appOpenAdsEnabled || DEBUG_SUPPRESS_ADS) {
            onAppOpenAdDismissed = null
            onDismiss()
            return
        }

        if (isAdShowing) return // Don't call onDismiss if an ad is already visible

        if (!ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            Logger.d(TAG, "App open ad skipped: app is not in foreground")
            onAppOpenAdDismissed = null
            onDismiss()
            return
        }

        val activity = currentActivity() ?: run {
            onAppOpenAdDismissed = null
            onDismiss()
            return
        }

        if (!isAppOpenAdFresh()) {
            appOpenAd = null
            loadAppOpen()
            onAppOpenAdDismissed = null
            onDismiss()
            return
        }

        val ad = appOpenAd ?: run {
            onAppOpenAdDismissed = null
            onDismiss()
            return
        }

        if (appOpenShownThisColdStart) {
            if (!appOpenShowEveryResume) {
                Logger.d(TAG, "App open ad skipped (cold-start only)")
                onAppOpenAdDismissed = null
                onDismiss()
                return
            }
            appOpenResumeCount++
            if (appOpenResumeCount % 2 == 0) {
                Logger.d(TAG, "App open ad skipped (skip-1 logic, resume #$appOpenResumeCount)")
                onAppOpenAdDismissed = null
                onDismiss()
                return
            }
            Logger.d(TAG, "App open ad showing (skip-1 logic, resume #$appOpenResumeCount)")
        } else {
            Logger.d(TAG, "App open ad showing (cold start)")
        }

        isAdShowing = true
        appOpenWasActuallyShown = false
        val dismissCallback = onAppOpenAdDismissed
        onAppOpenAdDismissed = null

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
                    dismissCallback?.invoke()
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
        if (!canPreloadAds()) return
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
        if (BillingManager.isPremium.value || !_canRequestAds.value || !adsEnabled || !interstitialAdsEnabled || DEBUG_SUPPRESS_ADS) {
            onDismiss()
            return
        }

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
                lastInterstitialShownMs = System.currentTimeMillis()
            }

            override fun onAdDismissedFullScreenContent() {
                isAdShowing = false
                interstitialAd = null
                lastInterstitialShownMs = System.currentTimeMillis()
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
        if (!canPreloadAds()) return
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
                    _isRewardedReadyFlow.value = isRewardedReady()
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

    fun showRewarded(
        activity: Activity,
        onRewardEarned: () -> Unit,
        onAdClosedWithoutReward: () -> Unit = {},
        onAdUnavailable: () -> Unit = {}
    ) {
        if (BillingManager.isPremium.value || !adsEnabled || !rewardedAdsEnabled) {
            onRewardEarned()
            return
        }
        if (DEBUG_SUPPRESS_ADS) {
            rewardedUnlockActive = true
            onRewardEarned()
            return
        }
        if (!_canRequestAds.value) {
            onAdUnavailable()
            return
        }
        val ad = rewardedAd
        if (ad == null || isAdShowing) {
            loadRewarded()
            onAdUnavailable()
            return
        }
        isAdShowing = true
        var isRewardEarned = false
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdShowedFullScreenContent() {}

            override fun onAdDismissedFullScreenContent() {
                isAdShowing = false
                rewardedAd = null
                _isRewardedReadyFlow.value = false
                loadRewarded()
                if (isRewardEarned) {
                    onRewardEarned()
                } else {
                    onAdClosedWithoutReward()
                }
            }

            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                isAdShowing = false
                rewardedAd = null
                _isRewardedReadyFlow.value = false
                loadRewarded()
                onAdUnavailable()
            }
        }
        ad.show(activity) { _ ->
            rewardedUnlockActive = true
            isRewardEarned = true
        }
    }

    fun showRewarded(onRewardEarned: () -> Unit, onDismiss: () -> Unit = {}) {
        if (BillingManager.isPremium.value || !adsEnabled || !rewardedAdsEnabled) {
            onRewardEarned()
            return
        }
        if (DEBUG_SUPPRESS_ADS) {
            rewardedUnlockActive = true
            onRewardEarned()
            return
        }
        val activity = currentActivity() ?: run {
            onDismiss()
            return
        }
        showRewarded(
            activity = activity,
            onRewardEarned = {
                onRewardEarned()
                onDismiss()
            },
            onAdClosedWithoutReward = onDismiss,
            onAdUnavailable = onDismiss
        )
    }

    fun isRewardedReady(): Boolean =
        rewardedAd != null &&
            _canRequestAds.value &&
            adsEnabled &&
            rewardedAdsEnabled &&
            !DEBUG_SUPPRESS_ADS &&
            !BillingManager.isPremium.value

    // --- Banner helper (returns configured AdView)
    private fun getAdaptiveBannerWidthDp(context: Context): Int {
        val displayMetrics = context.resources.displayMetrics
        val widthPixels = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val windowManager = context.getSystemService(WindowManager::class.java)
                if (windowManager != null) {
                    val metrics = windowManager.currentWindowMetrics
                    val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                    )
                    (metrics.bounds.width() - insets.left - insets.right).coerceAtLeast(1)
                } else {
                    displayMetrics.widthPixels
                }
            } catch (_: Exception) {
                displayMetrics.widthPixels
            }
        } else {
            displayMetrics.widthPixels
        }
        return (widthPixels / displayMetrics.density).toInt().coerceAtLeast(1)
    }

    fun createAdaptiveBanner(
        context: Context,
        onLoaded: () -> Unit = {},
        onFailed: () -> Unit = {}
    ): AdView? {
        if (!_canRequestAds.value || !adsEnabled || !bannerAdsEnabled || DEBUG_SUPPRESS_ADS || BillingManager.isPremium.value) {
            onFailed()
            return null
        }
        val adView = AdView(context).apply {
            val adWidth = getAdaptiveBannerWidthDp(context)
            setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(context, adWidth))
            adUnitId = AD_UNIT_BANNER
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setPadding(0, 0, 0, 0)
            try {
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
        _canRequestAds.value && adsEnabled && nativeAdsEnabled && !DEBUG_SUPPRESS_ADS && !BillingManager.isPremium.value

    fun preloadNativeAd(slotKey: String) {
        getOrLoadNativeAd(slotKey) { /* warm cache */ }
    }

    fun acquireNativeAd(slotKey: String, onResult: (NativeAd?) -> Unit) {
        boundNativeSlots.add(slotKey)
        getOrLoadNativeAd(slotKey, onResult)
    }

    fun releaseNativeAd(slotKey: String) {
        boundNativeSlots.remove(slotKey)
        boundEvictedAds.remove(slotKey)?.destroy()
    }

    private fun evictIfNeeded() {
        while (nativeAdSlots.size > MAX_CACHED_NATIVE_ADS) {
            val eldest = nativeAdSlots.entries.firstOrNull() ?: break
            val eldestKey = eldest.key
            val eldestAd = nativeAdSlots.remove(eldestKey) ?: continue
            if (eldestKey in boundNativeSlots) {
                // Defer destruction until the NativeAdView unbinds this slot
                boundEvictedAds.put(eldestKey, eldestAd)?.destroy()
            } else {
                eldestAd.destroy()
            }
        }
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
                Handler(Looper.getMainLooper()).post {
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
                        if (slotKey in boundNativeSlots) {
                            boundEvictedAds.put(slotKey, previous)?.destroy()
                        } else {
                            previous.destroy()
                        }
                    }
                    evictIfNeeded()
                    nativeSlotCallbacks.remove(slotKey)?.forEach { it(nativeAd) }
                }
            }
            .withAdListener(object : AdListener() {
                override fun onAdFailedToLoad(error: LoadAdError) {
                    Handler(Looper.getMainLooper()).post {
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
        boundNativeSlots.clear()
        nativeAdSlots.values.forEach { it.destroy() }
        nativeAdSlots.clear()
        boundEvictedAds.values.forEach { it.destroy() }
        boundEvictedAds.clear()
    }

    // --- Category 1: Always-On Method (natural task-completion boundaries)
    fun showInterstitialAlwaysOn(onDismiss: () -> Unit = {}) {
        if (BillingManager.isPremium.value || !_canRequestAds.value || !adsEnabled || !interstitialAdsEnabled || !alwaysOnInterstitialEnabled || DEBUG_SUPPRESS_ADS) {
            onDismiss()
            return
        }
        if (isAdShowing) {
            onDismiss()
            return
        }
        showInterstitial(onDismiss, ignoreCooldown = true)
    }

    // --- Category 2: Counter Method (restricted to task-completion boundaries)
    private fun recordCounterEvent(onDismiss: () -> Unit = {}) {
        if (!adsEnabled || !interstitialAdsEnabled || !counterInterstitialEnabled || !_canRequestAds.value || BillingManager.isPremium.value || DEBUG_SUPPRESS_ADS) {
            onDismiss()
            return
        }
        eventCount++
        val shouldShow = eventCount % interstitialFrequency == 0
        Logger.d(TAG, "Counter event #$eventCount (freq=$interstitialFrequency). shouldShow=$shouldShow")
        if (shouldShow && !isAdShowing) {
            showInterstitial(onDismiss)
        } else {
            onDismiss()
        }
    }

    // --- Clean task-completion boundary triggers
    fun onUninstallConfirmed(wasRemoved: Boolean, onDismiss: () -> Unit = {}) {
        if (wasRemoved) {
            showInterstitialAlwaysOn(onDismiss)
        } else {
            onDismiss()
        }
    }

    fun onExtractApkCompleted(onDismiss: () -> Unit = {}) {
        recordCounterEvent(onDismiss)
    }

    fun onCleanCompleted(onDismiss: () -> Unit = {}) {
        showInterstitialAlwaysOn(onDismiss)
    }

    fun onEnteredSettings() {
        if (canPreloadAds()) {
            loadInterstitial()
        }
    }

    // --- Backward-compatible / deprecated triggers
    @Deprecated("Unexpected UI trigger removed; no-op")
    fun onHomeRefreshTapped() {}

    fun onHistoryRefreshTapped() {}

    @Deprecated("Unexpected UI trigger removed; no-op")
    fun onSelectionChanged(newCount: Int) {}

    @Deprecated("Unexpected UI trigger removed; no-op")
    fun onSelectAll() {}

    @Deprecated("Unexpected UI trigger removed; no-op")
    fun onTabSwitchedByClick() {}

    @Deprecated("Unexpected UI trigger removed; no-op")
    fun onTabSwitchedBySwipe() {}

    @Deprecated("Unexpected UI trigger removed; no-op")
    fun onNavigatedHomeFromSettings() {}

    @Deprecated("Unexpected UI trigger removed; no-op")
    fun onSwipeToRefresh() {}

    @Deprecated("Use onExtractApkCompleted(onDismiss)", ReplaceWith("onExtractApkCompleted(onDismiss)"))
    fun onExtractApkSuccess(onDismiss: () -> Unit = {}) {
        onExtractApkCompleted(onDismiss)
    }

    fun onNavigateToHistory(onDismiss: () -> Unit = {}) {
        onDismiss()
    }

    @Deprecated("Use onCleanCompleted(onDismiss)", ReplaceWith("onCleanCompleted(onDismiss)"))
    fun onCleanFinishedDone(onDismiss: () -> Unit = {}) {
        onCleanCompleted(onDismiss)
    }

    @Deprecated("Unexpected UI trigger removed; no-op")
    fun onOptimizedScreenDone(onDismiss: () -> Unit = {}) {
        onDismiss()
    }

    @Deprecated("Unexpected UI trigger removed; no-op")
    fun onCleanFinishedCancel(onDismiss: () -> Unit = {}) {
        onDismiss()
    }

    @Deprecated("Use onUninstallConfirmed(wasRemoved, onDismiss)")
    fun onSingleUninstallFromBar(onDismiss: () -> Unit = {}) {
        recordCounterEvent(onDismiss)
    }

    @Deprecated("Use onUninstallConfirmed(wasRemoved, onDismiss)")
    fun onUninstallConfirmed(onDismiss: () -> Unit = {}) {
        showInterstitialAlwaysOn(onDismiss)
    }
}
