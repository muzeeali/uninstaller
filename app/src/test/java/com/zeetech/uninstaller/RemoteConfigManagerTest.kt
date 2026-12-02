package com.zeetech.uninstaller

import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.BuildConfig
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.FeatureFlags
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.RemoteConfigManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteConfigManagerTest {

    @Test
    fun defaults_containsAll18ExpectedKeys() {
        val expectedKeys = setOf(
            "ads_enabled",
            "banner_ads_enabled",
            "native_ads_enabled",
            "interstitial_ads_enabled",
            "rewarded_ads_enabled",
            "app_open_ads_enabled",
            "always_on_interstitial_enabled",
            "counter_interstitial_enabled",
            "interstitial_counter_frequency",
            "shredder_duplicates_free",
            "shredder_large_files_free",
            "shred_rewarded_ad_enabled",
            "force_premium_enabled",
            "latest_version_code",
            "is_update_mandatory",
            "is_test_update",
            "update_url",
            "fallback_url"
        )

        assertEquals(18, RemoteConfigManager.DEFAULTS.size)
        assertEquals(expectedKeys, RemoteConfigManager.DEFAULTS.keys)
    }

    @Test
    fun defaults_adFlagsAreEnabledByDefault() {
        assertEquals(true, RemoteConfigManager.DEFAULTS["ads_enabled"])
        assertEquals(true, RemoteConfigManager.DEFAULTS["banner_ads_enabled"])
        assertEquals(true, RemoteConfigManager.DEFAULTS["native_ads_enabled"])
        assertEquals(true, RemoteConfigManager.DEFAULTS["interstitial_ads_enabled"])
        assertEquals(true, RemoteConfigManager.DEFAULTS["rewarded_ads_enabled"])
        assertEquals(true, RemoteConfigManager.DEFAULTS["app_open_ads_enabled"])
        assertEquals(true, RemoteConfigManager.DEFAULTS["always_on_interstitial_enabled"])
        assertEquals(true, RemoteConfigManager.DEFAULTS["counter_interstitial_enabled"])
        assertEquals(3L, RemoteConfigManager.DEFAULTS["interstitial_counter_frequency"])
    }

    @Test
    fun defaults_forcePremiumIsDisabledByDefault() {
        assertEquals(false, RemoteConfigManager.DEFAULTS["force_premium_enabled"])
    }

    @Test
    fun defaults_featureFlagsAreEnabledByDefault() {
        assertEquals(true, RemoteConfigManager.DEFAULTS["shredder_duplicates_free"])
        assertEquals(true, RemoteConfigManager.DEFAULTS["shredder_large_files_free"])
        assertEquals(true, RemoteConfigManager.DEFAULTS["shred_rewarded_ad_enabled"])
    }

    @Test
    fun defaults_updateConfigHasSafeDefaults() {
        val expectedUrl = "https://play.google.com/store/apps/details?id=${BuildConfig.APPLICATION_ID}"
        assertEquals(BuildConfig.VERSION_CODE.toLong(), RemoteConfigManager.DEFAULTS["latest_version_code"])
        assertEquals(false, RemoteConfigManager.DEFAULTS["is_update_mandatory"])
        assertEquals(false, RemoteConfigManager.DEFAULTS["is_test_update"])
        assertEquals(expectedUrl, RemoteConfigManager.DEFAULTS["update_url"])
        assertEquals(expectedUrl, RemoteConfigManager.DEFAULTS["fallback_url"])
    }

    @Test
    fun initialState_isNotActivatedWithVersionZero() {
        assertFalse(RemoteConfigManager.isActivated.value)
        assertEquals(0L, RemoteConfigManager.configVersion.value)
    }

    @Test
    fun getters_fallBackToDefaultsWhenFirebaseNotInitialized() {
        assertTrue(RemoteConfigManager.getBoolean("ads_enabled", default = false))
        assertTrue(RemoteConfigManager.getBoolean("native_ads_enabled", default = false))
        assertFalse(RemoteConfigManager.getBoolean("force_premium_enabled", default = true))
        assertEquals(3L, RemoteConfigManager.getLong("interstitial_counter_frequency", default = 0L))

        val expectedUrl = "https://play.google.com/store/apps/details?id=${BuildConfig.APPLICATION_ID}"
        assertEquals(expectedUrl, RemoteConfigManager.getString("update_url", default = ""))

        // Unknown keys fall back to caller's default
        assertTrue(RemoteConfigManager.getBoolean("unknown_bool_key", default = true))
        assertEquals(42L, RemoteConfigManager.getLong("unknown_long_key", default = 42L))
        assertEquals("fallback", RemoteConfigManager.getString("unknown_string_key", default = "fallback"))
        assertFalse(RemoteConfigManager.isRemoteValue("ads_enabled"))
    }

    @Test
    fun featureFlags_initialStateFlowsDefaultToTrue() {
        assertTrue(FeatureFlags.shredderDuplicatesFree.value)
        assertTrue(FeatureFlags.shredderLargeFilesFree.value)
        assertTrue(FeatureFlags.shredRewardedAdEnabled.value)
    }
}
