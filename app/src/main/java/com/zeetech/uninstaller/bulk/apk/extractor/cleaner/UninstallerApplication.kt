package com.zeetech.uninstaller.bulk.apk.extractor.cleaner

import android.app.Application
import android.util.Log
import androidx.work.Configuration

/**
 * Application class providing custom [Configuration.Provider] for WorkManager
 * so background workers (e.g., [StorageAlertWorker]) initialize reliably after
 * process death without relying on the removed default WorkManagerInitializer.
 */
class UninstallerApplication : Application(), Configuration.Provider {

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(if (BuildConfig.DEBUG) Log.DEBUG else Log.ERROR)
            .build()

    override fun onCreate() {
        super.onCreate()
        RemoteConfigManager.initialize()
        FeatureFlags.initialize()
        BillingManager.initialize(this)
    }
}
