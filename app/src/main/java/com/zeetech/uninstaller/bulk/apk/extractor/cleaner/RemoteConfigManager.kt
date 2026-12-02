package com.zeetech.uninstaller.bulk.apk.extractor.cleaner

import com.google.firebase.Firebase
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.remoteConfig
import com.google.firebase.remoteconfig.remoteConfigSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Centralized Firebase Remote Config manager.
 *
 * Consolidates all default values into a single [setDefaultsAsync] call so
 * feature modules (Ads, Updates, FeatureFlags, Billing) never overwrite each
 * other's defaults, and exposes immediate cached reads plus activation listeners.
 */
object RemoteConfigManager {

    private const val TAG = "RemoteConfigManager"

    val DEFAULTS: Map<String, Any> = mapOf(
        // Ads
        "ads_enabled" to true,
        "banner_ads_enabled" to true,
        "native_ads_enabled" to true,
        "interstitial_ads_enabled" to true,
        "rewarded_ads_enabled" to true,
        "app_open_ads_enabled" to true,
        "always_on_interstitial_enabled" to true,
        "counter_interstitial_enabled" to true,
        "interstitial_counter_frequency" to 3L,
        // Feature flags
        "shredder_duplicates_free" to true,
        "shredder_large_files_free" to true,
        "shred_rewarded_ad_enabled" to true,
        // Billing
        "force_premium_enabled" to false,
        // Updates
        "latest_version_code" to BuildConfig.VERSION_CODE.toLong(),
        "is_update_mandatory" to false,
        "is_test_update" to false,
        "update_url" to "https://play.google.com/store/apps/details?id=${BuildConfig.APPLICATION_ID}",
        "fallback_url" to "https://play.google.com/store/apps/details?id=${BuildConfig.APPLICATION_ID}"
    )

    private val initialized = AtomicBoolean(false)
    private val listeners = CopyOnWriteArrayList<(FirebaseRemoteConfig) -> Unit>()

    private val _isActivated = MutableStateFlow(false)
    val isActivated: StateFlow<Boolean> = _isActivated.asStateFlow()

    private val _configVersion = MutableStateFlow(0L)
    val configVersion: StateFlow<Long> = _configVersion.asStateFlow()

    val remoteConfig: FirebaseRemoteConfig
        get() = Firebase.remoteConfig

    fun initialize(onComplete: ((Boolean) -> Unit)? = null) {
        if (initialized.compareAndSet(false, true)) {
            try {
                val rc = remoteConfig
                val configSettings = remoteConfigSettings {
                    minimumFetchIntervalInSeconds = if (BuildConfig.DEBUG) 0L else 3600L
                }
                rc.setConfigSettingsAsync(configSettings)
                rc.setDefaultsAsync(DEFAULTS)
            } catch (e: Exception) {
                Logger.w(TAG, "Remote Config initialization failed: ${e.message}")
                initialized.set(false)
                onComplete?.invoke(false)
                return
            }
        }
        fetchAndActivate(onComplete)
    }

    fun fetchAndActivate(onComplete: ((Boolean) -> Unit)? = null) {
        try {
            val rc = remoteConfig
            rc.fetchAndActivate().addOnCompleteListener { task ->
                val success = task.isSuccessful
                if (success) {
                    _isActivated.value = true
                    _configVersion.value += 1L
                    for (listener in listeners) {
                        try {
                            listener(rc)
                        } catch (e: Exception) {
                            Logger.w(TAG, "Remote Config listener error: ${e.message}")
                        }
                    }
                    Logger.d(TAG, "Remote Config fetched and activated (v${_configVersion.value})")
                } else {
                    Logger.w(TAG, "Remote Config fetch failed: ${task.exception?.message}")
                }
                onComplete?.invoke(success)
            }
        } catch (e: Exception) {
            Logger.w(TAG, "Remote Config fetchAndActivate error: ${e.message}")
            onComplete?.invoke(false)
        }
    }

    fun addOnConfigActivatedListener(listener: (FirebaseRemoteConfig) -> Unit) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun removeOnConfigActivatedListener(listener: (FirebaseRemoteConfig) -> Unit) {
        listeners.remove(listener)
    }

    fun getBoolean(key: String, default: Boolean = false): Boolean {
        return try {
            val value = remoteConfig.getValue(key)
            if (value.source == FirebaseRemoteConfig.VALUE_SOURCE_STATIC) {
                (DEFAULTS[key] as? Boolean) ?: default
            } else {
                value.asBoolean()
            }
        } catch (e: Exception) {
            (DEFAULTS[key] as? Boolean) ?: default
        }
    }

    fun getLong(key: String, default: Long = 0L): Long {
        return try {
            val value = remoteConfig.getValue(key)
            if (value.source == FirebaseRemoteConfig.VALUE_SOURCE_STATIC) {
                (DEFAULTS[key] as? Number)?.toLong() ?: default
            } else {
                value.asLong()
            }
        } catch (e: Exception) {
            (DEFAULTS[key] as? Number)?.toLong() ?: default
        }
    }

    fun getString(key: String, default: String = ""): String {
        return try {
            val value = remoteConfig.getValue(key)
            if (value.source == FirebaseRemoteConfig.VALUE_SOURCE_STATIC) {
                (DEFAULTS[key] as? String) ?: default
            } else {
                value.asString()
            }
        } catch (e: Exception) {
            (DEFAULTS[key] as? String) ?: default
        }
    }

    fun isRemoteValue(key: String): Boolean {
        return try {
            remoteConfig.getValue(key).source == FirebaseRemoteConfig.VALUE_SOURCE_REMOTE
        } catch (e: Exception) {
            false
        }
    }
}
