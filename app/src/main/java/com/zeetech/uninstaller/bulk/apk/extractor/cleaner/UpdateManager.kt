package com.zeetech.uninstaller.bulk.apk.extractor.cleaner

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallState
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability

class UpdateManager(context: Context) {

    companion object {
        const val UPDATE_REQUEST_CODE = 1001 // Kept for backward compatibility if ever needed
        private const val TAG = "UpdateManager"
        private const val PLAY_STORE_HOST = "play.google.com"
    }

    private val appContext: Context = context.applicationContext
    private val appUpdateManager = AppUpdateManagerFactory.create(appContext)
    private var installStateListener: InstallStateUpdatedListener? = null

    /**
     * Main entry point to check for updates.
     */
    fun checkForUpdates(
        updateLauncher: ActivityResultLauncher<IntentSenderRequest>,
        onFlexibleUpdateDownloaded: () -> Unit,
        onManualUpdateAvailable: (url: String, isMandatory: Boolean) -> Unit
    ) {
        RemoteConfigManager.fetchAndActivate {
            val isMandatory = RemoteConfigManager.getBoolean("is_update_mandatory", false)

            if (isGooglePlaySource()) {
                Logger.d(TAG, "Source: Google Play. Flow: ${if (isMandatory) "IMMEDIATE" else "FLEXIBLE"}")
                checkPlayStoreUpdate(updateLauncher, isMandatory, onFlexibleUpdateDownloaded)
            } else {
                Logger.d(TAG, "Source: Other/APK. Checking Firebase...")
                val isTestUpdate = RemoteConfigManager.getBoolean("is_test_update", false)
                checkFirebaseUpdate(isMandatory, isTestUpdate, onManualUpdateAvailable)
            }
        }
    }

    private fun isGooglePlaySource(): Boolean {
        return try {
            val pm = appContext.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val info = pm.getInstallSourceInfo(appContext.packageName)
                info.installingPackageName == "com.android.vending"
            } else {
                @Suppress("DEPRECATION")
                pm.getInstallerPackageName(appContext.packageName) == "com.android.vending"
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun checkPlayStoreUpdate(
        updateLauncher: ActivityResultLauncher<IntentSenderRequest>,
        isMandatory: Boolean,
        onDownloaded: () -> Unit
    ) {
        appUpdateManager.appUpdateInfo.addOnSuccessListener { appUpdateInfo ->
            if (appUpdateInfo.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE) {
                val updateType = if (isMandatory) AppUpdateType.IMMEDIATE else AppUpdateType.FLEXIBLE

                if (appUpdateInfo.isUpdateTypeAllowed(updateType)) {
                    if (updateType == AppUpdateType.FLEXIBLE) {
                        unregisterListener()
                        val listener = object : InstallStateUpdatedListener {
                            override fun onStateUpdate(state: InstallState) {
                                when (state.installStatus()) {
                                    InstallStatus.DOWNLOADED -> {
                                        onDownloaded()
                                        unregisterListener()
                                    }
                                    InstallStatus.CANCELED, InstallStatus.FAILED -> {
                                        unregisterListener()
                                    }
                                    else -> Unit
                                }
                            }
                        }
                        installStateListener = listener
                        appUpdateManager.registerListener(listener)
                    }

                    try {
                        appUpdateManager.startUpdateFlowForResult(
                            appUpdateInfo,
                            updateLauncher,
                            AppUpdateOptions.newBuilder(updateType).build()
                        )
                    } catch (e: Exception) {
                        Logger.e(TAG, "Failed to start update flow: ${e.message}")
                        unregisterListener()
                    }
                }
            }
        }
    }

    /**
     * Call this in Activity.onResume to re-trigger immediate updates if they were canceled,
     * or notify if a flexible update finished downloading in the background.
     */
    fun checkOngoingUpdate(
        updateLauncher: ActivityResultLauncher<IntentSenderRequest>,
        onFlexibleUpdateDownloaded: (() -> Unit)? = null
    ) {
        appUpdateManager.appUpdateInfo.addOnSuccessListener { appUpdateInfo ->
            if (appUpdateInfo.installStatus() == InstallStatus.DOWNLOADED) {
                onFlexibleUpdateDownloaded?.invoke()
                return@addOnSuccessListener
            }

            if (appUpdateInfo.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
                try {
                    appUpdateManager.startUpdateFlowForResult(
                        appUpdateInfo,
                        updateLauncher,
                        AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build()
                    )
                } catch (e: Exception) {
                    Logger.e(TAG, "Failed to resume ongoing update: ${e.message}")
                }
            }
        }
    }

    private fun checkFirebaseUpdate(
        isMandatory: Boolean,
        isTestUpdate: Boolean,
        onUpdateFound: (String, Boolean) -> Unit
    ) {
        val latestVersion = RemoteConfigManager.getLong("latest_version_code", BuildConfig.VERSION_CODE.toLong())
        val currentVersion = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageInfo(
                    appContext.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                ).longVersionCode
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionCode.toLong()
            }
        } catch (e: Exception) {
            BuildConfig.VERSION_CODE.toLong()
        }

        if (isTestUpdate || latestVersion > currentVersion) {
            val rawUrl = if (isPlayStoreInstalled()) {
                RemoteConfigManager.getString("update_url", defaultPlayStoreUrl())
            } else {
                RemoteConfigManager.getString("fallback_url", defaultPlayStoreUrl())
            }
            onUpdateFound(sanitizeUpdateUrl(rawUrl), isMandatory)
        }
    }

    private fun isPlayStoreInstalled(): Boolean {
        return try {
            appContext.packageManager.getPackageInfo("com.android.vending", 0)
            true
        } catch (e: Exception) {
            false
        }
    }

    fun completeUpdate() {
        try {
            appUpdateManager.completeUpdate()
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to complete update: ${e.message}")
        }
    }

    fun unregisterListener() {
        installStateListener?.let { listener ->
            try {
                appUpdateManager.unregisterListener(listener)
            } catch (e: Exception) {
                Logger.w(TAG, "Failed to unregister install listener: ${e.message}")
            }
            installStateListener = null
        }
    }

    fun launchUpdateUrl(activity: Activity, url: String) {
        val safeUrl = sanitizeUpdateUrl(url)
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to launch update URL: $safeUrl (${e.message})")
        }
    }

    private fun sanitizeUpdateUrl(url: String): String {
        return try {
            val uri = Uri.parse(url.trim())
            val isHttps = uri.scheme.equals("https", ignoreCase = true)
            val isPlayHost = uri.host.equals(PLAY_STORE_HOST, ignoreCase = true)
            if (isHttps && isPlayHost) {
                uri.toString()
            } else {
                Logger.w(TAG, "Rejected untrusted update URL; falling back to Play Store URL")
                defaultPlayStoreUrl()
            }
        } catch (e: Exception) {
            defaultPlayStoreUrl()
        }
    }

    private fun defaultPlayStoreUrl(): String =
        "https://play.google.com/store/apps/details?id=${appContext.packageName}"
}
