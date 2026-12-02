package com.zeetech.uninstaller

import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.AdManager
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdManagerTest {

    private fun invokePrivateAdUnitGetter(getterName: String): String {
        val method = AdManager::class.java.getDeclaredMethod(getterName)
        method.isAccessible = true
        return method.invoke(AdManager) as String
    }

    @Test
    fun debugBuild_usesOfficialGoogleTestAdUnitIds() {
        assertTrue("Unit tests should run against debug BuildConfig", BuildConfig.DEBUG)

        assertEquals(
            "ca-app-pub-3940256099942544/9257395921",
            invokePrivateAdUnitGetter("getAD_UNIT_APP_OPEN")
        )
        assertEquals(
            "ca-app-pub-3940256099942544/1033173712",
            invokePrivateAdUnitGetter("getAD_UNIT_INTERSTITIAL")
        )
        assertEquals(
            "ca-app-pub-3940256099942544/5224354917",
            invokePrivateAdUnitGetter("getAD_UNIT_REWARDED")
        )
        assertEquals(
            "ca-app-pub-3940256099942544/9214589741",
            invokePrivateAdUnitGetter("getAD_UNIT_BANNER")
        )
        assertEquals(
            "ca-app-pub-3940256099942544/2247696110",
            invokePrivateAdUnitGetter("getAD_UNIT_NATIVE")
        )
    }

    @Test
    fun initialState_suppressesAdsUntilConsentAndInit() {
        assertFalse(AdManager.DEBUG_SUPPRESS_ADS)
        assertNull(AdManager.getAppContext())
        assertFalse(AdManager.canRequestAds.value)
        assertFalse(AdManager.privacyOptionsRequired.value)
        assertFalse(AdManager.isMobileAdsReady.value)
        assertFalse(AdManager.nativeAdsAllowed.value)
        assertFalse(AdManager.bannerAdsAllowed.value)
        assertFalse(AdManager.isRewardedReadyFlow.value)
        assertFalse(AdManager.isRewardedReady())
        assertFalse(AdManager.isNativeAdEnabled())
    }

    @Test
    fun getOrLoadNativeAd_returnsNullImmediatelyWhenDisabled() {
        var callbackInvoked = false
        var receivedAd: Any? = "sentinel"
        AdManager.getOrLoadNativeAd("0_0") { ad ->
            callbackInvoked = true
            receivedAd = ad
        }
        assertTrue(callbackInvoked)
        assertNull(receivedAd)
    }

    @Test
    fun clearNativeAds_succeedsWhenEmpty() {
        AdManager.clearNativeAds()
        AdManager.releaseNativeAd("nonexistent_slot")
        assertFalse(AdManager.isNativeAdEnabled())
    }

    @Test
    fun adCallbacks_invokeOnDismissCleanlyWhenAdsCannotShow() {
        var uninstallNotRemovedDismissed = false
        AdManager.onUninstallConfirmed(wasRemoved = false) { uninstallNotRemovedDismissed = true }
        assertTrue(uninstallNotRemovedDismissed)

        var uninstallRemovedDismissed = false
        AdManager.onUninstallConfirmed(wasRemoved = true) { uninstallRemovedDismissed = true }
        assertTrue(uninstallRemovedDismissed)

        var cleanDismissed = false
        AdManager.onCleanCompleted { cleanDismissed = true }
        assertTrue(cleanDismissed)

        var extractDismissed = false
        AdManager.onExtractApkCompleted { extractDismissed = true }
        assertTrue(extractDismissed)

        var historyDismissed = false
        AdManager.onNavigateToHistory { historyDismissed = true }
        assertTrue(historyDismissed)

        AdManager.suppressNextAppOpenOnResume()
        AdManager.clearPendingAppOpen()
        AdManager.onHistoryRefreshTapped()
    }
}
