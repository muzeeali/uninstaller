package com.zeetech.uninstaller.bulk.apk.extractor.cleaner

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import com.google.android.play.core.review.ReviewManager
import com.google.android.play.core.review.ReviewManagerFactory

class RatingManager(context: Context) {

    companion object {
        private const val TAG = "RatingManager"
        private const val PREFS_NAME = "rating_prefs"
        private const val KEY_HAS_RATED = "has_rated_locally"
        private const val KEY_LAST_PROMPT = "last_prompt_timestamp"
        private const val KEY_LAST_ASKED = "last_asked_timestamp"
        private const val KEY_FIRST_LAUNCH = "first_launch_timestamp"
        private const val KEY_LAST_FOREGROUND_PROMPT = "last_foreground_prompt_timestamp"
        private const val INITIAL_DELAY_MS = 3 * 60 * 60 * 1000L
        private const val PROMPT_COOLDOWN_MS = 12 * 60 * 60 * 1000L
    }

    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val manager: ReviewManager = ReviewManagerFactory.create(appContext)

    /**
     * Initializes the first launch timestamp if it doesn't already exist.
     */
    fun initializeFirstLaunch() {
        val current = prefs.getLong(KEY_FIRST_LAUNCH, 0L)
        if (current == 0L) {
            val now = System.currentTimeMillis()
            prefs.edit().putLong(KEY_FIRST_LAUNCH, now).apply()
            Logger.d(TAG, "initializeFirstLaunch: Set to $now")
        } else {
            Logger.d(TAG, "initializeFirstLaunch: Already set to $current")
        }
    }

    private fun canShowPrompt(): Boolean {
        if (prefs.getBoolean(KEY_HAS_RATED, false)) return false

        val now = System.currentTimeMillis()
        val firstLaunch = prefs.getLong(KEY_FIRST_LAUNCH, 0L)
        if (firstLaunch == 0L || now - firstLaunch < INITIAL_DELAY_MS) return false

        val lastPrompt = maxOf(
            prefs.getLong(KEY_LAST_PROMPT, 0L),
            prefs.getLong(KEY_LAST_ASKED, 0L),
            prefs.getLong(KEY_LAST_FOREGROUND_PROMPT, 0L)
        )
        return now - lastPrompt >= PROMPT_COOLDOWN_MS
    }

    fun canShowActionPrompt(): Boolean = canShowPrompt()

    fun canShowForegroundPrompt(): Boolean = canShowPrompt()

    /**
     * Marks the foreground prompt as shown using the unified prompt timestamp.
     */
    fun markForegroundPromptShown() {
        prefs.edit().putLong(KEY_LAST_PROMPT, System.currentTimeMillis()).apply()
    }

    /**
     * Marks the action prompt as shown using the unified prompt timestamp.
     */
    fun markAsAsked() {
        prefs.edit().putLong(KEY_LAST_PROMPT, System.currentTimeMillis()).apply()
    }

    /**
     * Marks the user as 'Rated' permanently to stop automated prompts.
     */
    fun markAsRated() {
        prefs.edit().putBoolean(KEY_HAS_RATED, true).apply()
    }

    /**
     * Launches the rating flow.
     * @param forceStore If true, skips the native In-App Review attempt and goes straight to the Play Store.
     *                   Use this for manual clicks in Settings.
     */
    fun launchStore(activity: Activity, forceStore: Boolean = false) {
        if (forceStore) {
            Logger.d(TAG, "Manual request - Directing straight to Store.")
            if (redirectToStore(activity)) {
                markAsRated()
            }
            return
        }

        Logger.d(TAG, "Attempting Native In-App Review Flow...")
        val request = manager.requestReviewFlow()
        request.addOnCompleteListener { task ->
            if (task.isSuccessful) {
                val reviewInfo = task.result
                val flow = manager.launchReviewFlow(activity, reviewInfo)
                flow.addOnCompleteListener { flowTask ->
                    if (flowTask.isSuccessful) {
                        markAsRated()
                    }
                    Logger.d(TAG, "Native In-App Review Flow completed.")
                }
            } else {
                Logger.d(TAG, "Native flow unavailable. Falling back to Store redirection.")
                if (redirectToStore(activity)) {
                    markAsRated()
                }
            }
        }
    }

    /**
     * Fallback logic to open the Play Store app or website.
     * Returns true if a store or browser activity was launched.
     */
    private fun redirectToStore(activity: Activity): Boolean {
        val packageName = appContext.packageName
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")).apply {
                setPackage("com.android.vending")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
            true
        } catch (e: Exception) {
            try {
                val anyStoreIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.startActivity(anyStoreIntent)
                true
            } catch (e2: Exception) {
                try {
                    val webIntent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=$packageName")
                    ).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    activity.startActivity(webIntent)
                    true
                } catch (e3: ActivityNotFoundException) {
                    Logger.w(TAG, "No Play Store or browser available to open rating URL")
                    false
                } catch (e3: Exception) {
                    Logger.w(TAG, "Failed to open rating URL: ${e3.message}")
                    false
                }
            }
        }
    }
}
