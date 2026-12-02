package com.zeetech.uninstaller.bulk.apk.extractor.cleaner

import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

object FeatureFlags {
    private val _shredderDuplicatesFree = MutableStateFlow(true)
    val shredderDuplicatesFree = _shredderDuplicatesFree.asStateFlow()

    private val _shredderLargeFilesFree = MutableStateFlow(true)
    val shredderLargeFilesFree = _shredderLargeFilesFree.asStateFlow()

    private val _shredRewardedAdEnabled = MutableStateFlow(true)
    val shredRewardedAdEnabled = _shredRewardedAdEnabled.asStateFlow()

    private val listenerRegistered = AtomicBoolean(false)
    private val configListener: (FirebaseRemoteConfig) -> Unit = {
        refreshFromRemoteConfig()
    }

    fun initialize() {
        // Read current cached or safe default values immediately so flags never flash false before fetch
        refreshFromRemoteConfig()

        if (listenerRegistered.compareAndSet(false, true)) {
            RemoteConfigManager.addOnConfigActivatedListener(configListener)
        }
    }

    private fun refreshFromRemoteConfig() {
        _shredderDuplicatesFree.value = RemoteConfigManager.getBoolean("shredder_duplicates_free", true)
        _shredderLargeFilesFree.value = RemoteConfigManager.getBoolean("shredder_large_files_free", true)
        _shredRewardedAdEnabled.value = RemoteConfigManager.getBoolean("shred_rewarded_ad_enabled", true)
    }
}
