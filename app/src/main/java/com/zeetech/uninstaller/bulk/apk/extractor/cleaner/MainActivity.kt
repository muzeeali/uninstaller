package com.zeetech.uninstaller.bulk.apk.extractor.cleaner

// Logs routed through Logger; android.util.Log imports removed to avoid accidental debug logging

import android.app.AppOpsManager
import android.app.Activity
import android.app.AppOpsManager.MODE_ALLOWED
import android.app.AppOpsManager.OPSTR_GET_USAGE_STATS
import android.app.Application
import android.app.usage.UsageStatsManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import coil.compose.AsyncImage
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.ui.theme.Charcoal
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.ui.theme.EmeraldGreen
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.ui.theme.LogoPurple
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.ui.theme.UninstallerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.nativead.AdChoicesView
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdView
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.window.Dialog
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.ui.theme.PremiumGold
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.ui.theme.PremiumCardBg
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.ui.theme.DarkBackground
import com.google.android.play.core.install.model.ActivityResult

class MainActivity : ComponentActivity() {
    private lateinit var viewModel: AppViewModel
    private var isActivityRecreated = false
    private var processLifecycleObserver: DefaultLifecycleObserver? = null
    private val remoteConfigListener: (com.google.firebase.remoteconfig.FirebaseRemoteConfig) -> Unit = {
        AdManager.applyRemoteConfig(it)
    }
    lateinit var updateManager: UpdateManager
    lateinit var ratingManager: RatingManager
    private var showRatingDialog by mutableStateOf(false)
    private var launchUninstallIntent: ((Intent) -> Unit)? = null

    private val uninstallLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.onUninstallResult(
            resultCode = result.resultCode,
            onNextApp = { nextApp ->
                AdManager.suppressNextAppOpenOnResume()
                val intent = Intent(Intent.ACTION_DELETE).apply {
                    data = Uri.parse("package:${nextApp.packageName}")
                }
                try {
                    launchUninstallIntent?.invoke(intent)
                } catch (_: Exception) {
                    viewModel.onUninstallResult(RESULT_CANCELED, onNextApp = {}, onQueueFinished = { anyRemoved ->
                        if (anyRemoved) {
                            AdManager.onUninstallConfirmed(wasRemoved = true, onDismiss = {
                                showActionRatingPrompt()
                            })
                        }
                    })
                }
            },
            onQueueFinished = { anyRemoved ->
                if (anyRemoved) {
                    AdManager.onUninstallConfirmed(wasRemoved = true, onDismiss = {
                        showActionRatingPrompt()
                    })
                }
            }
        )
    }

    internal val updateLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode != RESULT_OK) {
            Logger.e("MainActivity", "Update flow failed! Result code: ${result.resultCode}")
        }
    }

    private val packageRemovedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_PACKAGE_REMOVED) {
                if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
                viewModel.refreshList()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        isActivityRecreated = (savedInstanceState != null)

        BillingManager.initialize(applicationContext)
        RemoteConfigManager.addOnConfigActivatedListener(remoteConfigListener)
        AdManager.initialize(this)
        FeatureFlags.initialize()
        viewModel = ViewModelProvider(this)[AppViewModel::class.java]
        launchUninstallIntent = { intent -> uninstallLauncher.launch(intent) }

        // Initialize Update Manager
        updateManager = UpdateManager(this)
        ratingManager = RatingManager(this)
        ratingManager.initializeFirstLaunch()

        // Fetch and log Firebase Cloud Messaging Token for testing
        com.google.firebase.messaging.FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (task.isSuccessful) {
                Logger.d("MainActivity", "FCM Registration Token: ${task.result}")
            } else {
                Logger.w("MainActivity", "Fetching FCM registration token failed: ${task.exception?.message}")
            }
        }

        val filter = IntentFilter(Intent.ACTION_PACKAGE_REMOVED).apply {
            addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(packageRemovedReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(packageRemovedReceiver, filter)
        }

        // App Open Ad & Rating - Foreground Resumption Logic
        val observer = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                viewModel.refreshHistory()

                if (isActivityRecreated) {
                    isActivityRecreated = false
                    return
                }

                if (!viewModel.hasHandledColdLaunch) {
                    viewModel.hasHandledColdLaunch = true
                    AdManager.appLifecycleFirstStart = false
                    lifecycleScope.launch {
                        withTimeoutOrNull(4000L) {
                            BillingManager.hasCompletedInitialQuery.first { it }
                        }
                        if (BillingManager.isPremium.value) {
                            AdManager.clearPendingAppOpen()
                            return@launch
                        }
                        withTimeoutOrNull(5000L) {
                            AdManager.canRequestAds.first { it }
                        }
                        if (!AdManager.canRequestAds.value || AdManager.isAdShowing()) {
                            AdManager.clearPendingAppOpen()
                            if (!BillingManager.isPremium.value) {
                                viewModel.triggerPaywall()
                            }
                            return@launch
                        }
                        var timeout = 0
                        while (!AdManager.isAppOpenReady() && timeout < 20) {
                            delay(100)
                            timeout++
                        }
                        if (AdManager.isAppOpenReady()) {
                            AdManager.showAppOpenAdIfAvailable(
                                onDismiss = { showForegroundRatingPrompt() }
                            )
                        } else {
                            AdManager.clearPendingAppOpen()
                            if (!BillingManager.isPremium.value) {
                                delay(150)
                                viewModel.triggerPaywall()
                            }
                        }
                    }
                } else {
                    lifecycleScope.launch {
                        if (AdManager.isAdShowing() || BillingManager.isPremium.value || !AdManager.canRequestAds.value) {
                            return@launch
                        }
                        AdManager.showAppOpenAdIfAvailable(
                            onDismiss = { showForegroundRatingPrompt() }
                        )
                    }
                }
            }
        }
        processLifecycleObserver = observer
        ProcessLifecycleOwner.get().lifecycle.addObserver(observer)

        // Automated Storage Sweep on Launch
        if (viewModel.scanOnLaunch.value && viewModel.hasAllFilesAccess()) {
            viewModel.startDeepClean()
        }

        // Schedule background storage alert worker if enabled
        if (viewModel.storageAlertsEnabled.value) {
            StorageAlertWorker.schedule(this)
        }

        enableEdgeToEdge()

        setContent {
            val darkTheme by viewModel.isDarkTheme.collectAsState()
            var showStorageDisclosure by rememberSaveable { mutableStateOf(false) }

            LaunchedEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    }
                )
            }

            val storageLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) {
                if (viewModel.hasAllFilesAccess()) {
                    viewModel.startDeepClean()
                }
            }

            val legacyStorageLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) {
                if (viewModel.hasAllFilesAccess()) {
                    viewModel.startDeepClean()
                }
            }

            // Request POST_NOTIFICATIONS on Android 13+ on first launch
            val notificationPermLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { /* granted or denied — worker checks itself before posting */ }
            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val granted = checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                        PackageManager.PERMISSION_GRANTED
                    if (!granted) notificationPermLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            fun launchStoragePermissionIntent() {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    AdManager.suppressNextAppOpenOnResume()
                    try {
                        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                            addCategory("android.intent.category.DEFAULT")
                            data = Uri.parse(String.format("package:%s", applicationContext.packageName))
                        }
                        storageLauncher.launch(intent)
                    } catch (_: Exception) {
                        try {
                            storageLauncher.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(this@MainActivity, "Unable to open storage settings", Toast.LENGTH_SHORT).show()
                        }
                    }
                } else {
                    val perms = if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                        arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                    } else {
                        arrayOf(
                            android.Manifest.permission.READ_EXTERNAL_STORAGE,
                            android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                        )
                    }
                    legacyStorageLauncher.launch(perms)
                }
            }

            UninstallerTheme(darkTheme = darkTheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    UninstallerApp(
                        viewModel = viewModel,
                        ratingManager = ratingManager,
                        isDarkTheme = darkTheme,
                        onThemeToggle = { viewModel.toggleDarkTheme() },
                        onUninstallRequest = { app, _ ->
                            viewModel.startUninstallQueue(listOf(app)) { firstApp ->
                                AdManager.suppressNextAppOpenOnResume()
                                val intent = Intent(Intent.ACTION_DELETE).apply {
                                    data = Uri.parse("package:${firstApp.packageName}")
                                }
                                try {
                                    uninstallLauncher.launch(intent)
                                } catch (_: ActivityNotFoundException) {
                                    viewModel.onUninstallResult(RESULT_CANCELED, onNextApp = {}, onQueueFinished = {})
                                }
                            }
                        },
                        onBulkUninstallQueue = { apps ->
                            viewModel.startUninstallQueue(apps) { firstApp ->
                                AdManager.suppressNextAppOpenOnResume()
                                val intent = Intent(Intent.ACTION_DELETE).apply {
                                    data = Uri.parse("package:${firstApp.packageName}")
                                }
                                try {
                                    uninstallLauncher.launch(intent)
                                } catch (_: ActivityNotFoundException) {
                                    viewModel.onUninstallResult(RESULT_CANCELED, onNextApp = {}, onQueueFinished = {})
                                }
                            }
                        },
                        onRequestStoragePermission = {
                            showStorageDisclosure = true
                        }
                    )
                }

                if (showStorageDisclosure) {
                    AlertDialog(
                        onDismissRequest = { showStorageDisclosure = false },
                        containerColor = MaterialTheme.colorScheme.surface,
                        title = {
                            Text(
                                text = stringResource(R.string.disclosure_storage_title),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        },
                        text = {
                            Text(
                                text = stringResource(R.string.disclosure_storage_message),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    showStorageDisclosure = false
                                    launchStoragePermissionIntent()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                )
                            ) {
                                Text(stringResource(R.string.disclosure_action_continue), fontWeight = FontWeight.Bold)
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showStorageDisclosure = false }) {
                                Text(stringResource(R.string.action_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    )
                }

                // Show Rating Dialog inside the Composable tree
                if (showRatingDialog) {
                    RatingAvailableDialog(
                        onDismiss = { showRatingDialog = false },
                        onRateNow = {
                            ratingManager.launchStore(this@MainActivity)
                            showRatingDialog = false
                        }
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!isChangingConfigurations) {
            AdManager.clearNativeAds()
        }
        if (::updateManager.isInitialized) {
            updateManager.unregisterListener()
        }
        RemoteConfigManager.removeOnConfigActivatedListener(remoteConfigListener)
        launchUninstallIntent = null
        processLifecycleObserver?.let {
            ProcessLifecycleOwner.get().lifecycle.removeObserver(it)
            processLifecycleObserver = null
        }
        try {
            unregisterReceiver(packageRemovedReceiver)
        } catch (e: Exception) {
            // Ignored
        }
    }

    // onActivityResult for UpdateManager is now handled by ActivityResultLauncher

    /**
     * Helper to show the rating prompt for ACTIONS (Uninstall, Clean, Extract).
     */
    fun showActionRatingPrompt() {
        if (::ratingManager.isInitialized && ratingManager.canShowActionPrompt()) {
            runOnUiThread {
                showRatingDialog = true
            }
            ratingManager.markAsAsked()
        }
    }

    /**
     * Helper to show the rating prompt for FOREGROUND/APP-OPEN.
     */
    fun showForegroundRatingPrompt() {
        if (::ratingManager.isInitialized && ratingManager.canShowForegroundPrompt()) {
            runOnUiThread {
                showRatingDialog = true
            }
            ratingManager.markForegroundPromptShown()
        }
    }

    override fun onResume() {
        super.onResume()
        // Refresh AdManager's weak reference to Activity on every resume
        AdManager.bindActivity(this)
        BillingManager.queryPurchases()

        // Resume any ongoing IMMEDIATE updates (Google Play)
        if (::updateManager.isInitialized) {
            updateManager.checkOngoingUpdate(
                updateLauncher = updateLauncher,
                onFlexibleUpdateDownloaded = { viewModel.setFlexibleUpdateReady(true) }
            )
        }
        // Icons are now preserved on disk and handled by Coil.
    }

    override fun onStart() {
        super.onStart()
        // Bind activity earlier (onStart) so ProcessLifecycleOwner's onStart observers
        // can access a valid Activity when attempting to show App Open ads.
        AdManager.bindActivity(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            ThumbnailCache.clear()
        }
    }
}

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val _uiState = MutableStateFlow<AppUiState>(AppUiState.Loading)
    val uiState: StateFlow<AppUiState> = _uiState

    var hasHandledColdLaunch = false
    var hasCheckedUpdates = false

    private val _flexibleUpdateReady = MutableStateFlow(false)
    val flexibleUpdateReady: StateFlow<Boolean> = _flexibleUpdateReady
    fun setFlexibleUpdateReady(ready: Boolean) { _flexibleUpdateReady.value = ready }

    private val _showLargeScanPrompt = MutableStateFlow(false)
    val showLargeScanPrompt: StateFlow<Boolean> = _showLargeScanPrompt
    private var scanDeferred: kotlinx.coroutines.CompletableDeferred<Boolean>? = null

    fun resumeScan(continueAll: Boolean) {
        _showLargeScanPrompt.value = false
        scanDeferred?.complete(continueAll)
        scanDeferred = null
    }

    private val _selectedPackages = MutableStateFlow<Set<String>>(emptySet())
    val selectedPackages: StateFlow<Set<String>> = _selectedPackages

    fun togglePackageSelection(packageName: String) {
        val current = _selectedPackages.value
        _selectedPackages.value = if (current.contains(packageName)) current - packageName else current + packageName
    }

    fun selectAllPackages(packageNames: Collection<String>) {
        _selectedPackages.value = packageNames.toSet()
    }

    fun clearPackageSelection() {
        _selectedPackages.value = emptySet()
    }

    private val uninstallQueue = ArrayDeque<AppInfo>()
    private var pendingUninstallApp: AppInfo? = null
    private var anyRemovedInQueue = false

    fun startUninstallQueue(apps: List<AppInfo>, onLaunchFirst: (AppInfo) -> Unit) {
        if (apps.isEmpty()) return
        uninstallQueue.clear()
        uninstallQueue.addAll(apps)
        anyRemovedInQueue = false
        val first = uninstallQueue.removeFirst()
        pendingUninstallApp = first
        prefs.edit()
            .putString("pending_uninstall_pkg", first.packageName)
            .putString("pending_uninstall_name", first.name)
            .apply()
        onLaunchFirst(first)
    }

    fun onUninstallResult(
        resultCode: Int,
        onNextApp: (AppInfo) -> Unit,
        onQueueFinished: (Boolean) -> Unit
    ) {
        val currentApp = pendingUninstallApp
        pendingUninstallApp = null
        prefs.edit().remove("pending_uninstall_pkg").remove("pending_uninstall_name").apply()

        refreshList { _ ->
            if (currentApp != null) {
                val isStillInstalled = try {
                    getApplication<Application>().packageManager.getApplicationInfo(currentApp.packageName, 0)
                    true
                } catch (_: PackageManager.NameNotFoundException) {
                    false
                } catch (_: Exception) {
                    true
                }
                if (!isStillInstalled) {
                    anyRemovedInQueue = true
                    addToHistory(currentApp)
                    _selectedPackages.value = _selectedPackages.value - currentApp.packageName
                }
            }

            if (uninstallQueue.isNotEmpty()) {
                val next = uninstallQueue.removeFirst()
                pendingUninstallApp = next
                prefs.edit()
                    .putString("pending_uninstall_pkg", next.packageName)
                    .putString("pending_uninstall_name", next.name)
                    .apply()
                onNextApp(next)
            } else {
                val removed = anyRemovedInQueue
                anyRemovedInQueue = false
                onQueueFinished(removed)
            }
        }
    }

    fun toggleCacheItem(file: java.io.File) {
        val currentState = _uiState.value
        if (currentState is AppUiState.ShredderReady) {
            val newCacheItems = currentState.result.cacheItems.map {
                if (it.file == file) it.copy(isSelected = !it.isSelected) else it
            }
            _uiState.value = AppUiState.ShredderReady(currentState.result.copy(cacheItems = newCacheItems))
        }
    }

    fun toggleDuplicateFile(file: java.io.File) {
        val currentState = _uiState.value
        if (currentState is AppUiState.ShredderReady) {
            val newGroups = currentState.result.duplicateGroups.map { group ->
                if (group.files.any { it.file == file }) {
                    val newFiles = group.files.map {
                        if (it.file == file) it.copy(isSelected = !it.isSelected) else it
                    }
                    group.copy(files = newFiles)
                } else {
                    group
                }
            }
            _uiState.value = AppUiState.ShredderReady(currentState.result.copy(duplicateGroups = newGroups))
        }
    }

    fun toggleLargeFile(file: java.io.File) {
        val currentState = _uiState.value
        if (currentState is AppUiState.ShredderReady) {
            val newLargeFiles = currentState.result.largeFiles.map {
                if (it.file == file) it.copy(isSelected = !it.isSelected) else it
            }
            _uiState.value = AppUiState.ShredderReady(currentState.result.copy(largeFiles = newLargeFiles))
        }
    }

    fun selectAllCache(select: Boolean) {
        val currentState = _uiState.value
        if (currentState is AppUiState.ShredderReady) {
            val newCache = currentState.result.cacheItems.map { it.copy(isSelected = select) }
            _uiState.value = AppUiState.ShredderReady(currentState.result.copy(cacheItems = newCache))
        }
    }

    fun selectAllDuplicates(select: Boolean) {
        val currentState = _uiState.value
        if (currentState is AppUiState.ShredderReady) {
            val newGroups = currentState.result.duplicateGroups.map { group ->
                val newFiles = group.files.mapIndexed { idx, it ->
                    if (select) {
                        it.copy(isSelected = (idx > 0))
                    } else {
                        it.copy(isSelected = false)
                    }
                }
                group.copy(files = newFiles)
            }
            _uiState.value = AppUiState.ShredderReady(currentState.result.copy(duplicateGroups = newGroups))
        }
    }
    private val _largeFileThreshold = MutableStateFlow(50L * 1024 * 1024) // 50MB default
    val largeFileThreshold: kotlinx.coroutines.flow.StateFlow<Long> = _largeFileThreshold

    fun setLargeFileThreshold(bytes: Long) {
        _largeFileThreshold.value = bytes
        val currentState = _uiState.value
        if (currentState is AppUiState.ShredderReady) {
            val resetLarge = currentState.result.largeFiles.map { it.copy(isSelected = false) }
            _uiState.value = AppUiState.ShredderReady(currentState.result.copy(largeFiles = resetLarge))
        }
    }

    fun selectAllLargeFiles(select: Boolean) {
        val currentState = _uiState.value
        val threshold = _largeFileThreshold.value
        if (currentState is AppUiState.ShredderReady) {
            val newLarge = currentState.result.largeFiles.map {
                // Use pre-stored size to avoid disk I/O on the main thread
                if (it.size >= threshold) {
                    it.copy(isSelected = select)
                } else {
                    it
                }
            }
            _uiState.value = AppUiState.ShredderReady(currentState.result.copy(largeFiles = newLarge))
        }
    }

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing

    // Set of package names whose icons are currently cached on disk
    private val _cachedIcons = MutableStateFlow<Set<String>>(emptySet())
    val cachedIcons: StateFlow<Set<String>> = _cachedIcons

    private val _uninstalledHistory = MutableStateFlow<List<HistoryAppRecord>>(emptyList())
    val uninstalledHistory: StateFlow<List<HistoryAppRecord>> = _uninstalledHistory

    // Cached success state — avoids reloading when navigating back from a popup
    private var cachedSuccessState: AppUiState.Success? = null

    private val prefs = application.getSharedPreferences("surgical_uninstaller_prefs", Context.MODE_PRIVATE)
    private val historyLock = Any()

    private val _isDarkTheme = MutableStateFlow(prefs.getBoolean("dark_theme", true))
    val isDarkTheme: StateFlow<Boolean> = _isDarkTheme

    fun toggleDarkTheme() {
        val next = !_isDarkTheme.value
        _isDarkTheme.value = next
        prefs.edit().putBoolean("dark_theme", next).apply()
    }
    
    private val _sortBy = MutableStateFlow(prefs.getString("sort_by", "Name") ?: "Name")
    val sortBy: StateFlow<String> = _sortBy

    private val _isAscending = MutableStateFlow(prefs.getBoolean("is_ascending", true))
    val isAscending: StateFlow<Boolean> = _isAscending

    private val _storageThreshold = MutableStateFlow(prefs.getFloat("storage_threshold", 0.9f))
    val storageThreshold: StateFlow<Float> = _storageThreshold

    private val _scanOnLaunch = MutableStateFlow(prefs.getBoolean("scan_on_launch", false))
    val scanOnLaunch: StateFlow<Boolean> = _scanOnLaunch

    private val _extractionPath = MutableStateFlow(
        prefs.getString("extraction_path",
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath + "/Uninstaller_Backups"
        ) ?: ""
    )
    val extractionPath: StateFlow<String> = _extractionPath

    fun updateExtractionPath(path: String) {
        _extractionPath.value = path
        prefs.edit().putString("extraction_path", path).apply()
    }

    private val _storageAlertsEnabled = MutableStateFlow(prefs.getBoolean("storage_alerts_enabled", true))
    val storageAlertsEnabled: StateFlow<Boolean> = _storageAlertsEnabled

    fun toggleStorageAlerts(enabled: Boolean) {
        _storageAlertsEnabled.value = enabled
        prefs.edit().putBoolean("storage_alerts_enabled", enabled).apply()
        val ctx = getApplication<Application>()
        if (enabled) StorageAlertWorker.schedule(ctx) else StorageAlertWorker.cancel(ctx)
    }

    private val _triggerPaywallSignal = MutableStateFlow(false)
    val triggerPaywallSignal: StateFlow<Boolean> = _triggerPaywallSignal
    fun triggerPaywall() { _triggerPaywallSignal.value = true }
    fun consumePaywallTrigger() { _triggerPaywallSignal.value = false }

    val appVersionName: String = try {
        val pInfo = application.packageManager.getPackageInfo(application.packageName, 0)
        pInfo.versionName ?: "2.1.0"
    } catch (e: Exception) { "2.1.0" }

    val appVersionCode: Int = try {
        val pInfo = application.packageManager.getPackageInfo(application.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pInfo.longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION")
            pInfo.versionCode
        }
    } catch (e: Exception) { BuildConfig.VERSION_CODE }

    private var scanJob: Job? = null
    private var loadAppsJob: Job? = null
    private val loadAppsMutex = Mutex()

    init {
        reconcilePendingUninstall()
        loadApps()
        loadHistory()
    }

    private fun reconcilePendingUninstall() {
        val pkg = prefs.getString("pending_uninstall_pkg", null) ?: return
        val name = prefs.getString("pending_uninstall_name", null) ?: pkg
        prefs.edit().remove("pending_uninstall_pkg").remove("pending_uninstall_name").apply()
        val isStillInstalled = try {
            getApplication<Application>().packageManager.getApplicationInfo(pkg, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Exception) {
            true
        }
        if (!isStillInstalled) {
            addToHistory(
                AppInfo(
                    name = name,
                    packageName = pkg,
                    version = "",
                    installedDate = 0L,
                    size = "0 B",
                    sizeBytes = 0L,
                    isSystem = false,
                    targetSdk = 0,
                    lastUsed = 0L,
                    lastUpdated = 0L,
                    installerStore = null
                )
            )
        }
    }

    private fun loadHistory() {
        synchronized(historyLock) {
            val json = prefs.getString("uninstalled_history", null)
            if (json != null) {
                try {
                    val list = mutableListOf<HistoryAppRecord>()
                    val arr = org.json.JSONArray(json)
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        list.add(HistoryAppRecord(o.getString("n"), o.getString("p"), o.getLong("t")))
                    }
                    _uninstalledHistory.value = list.sortedByDescending { it.timestamp }
                } catch (e: Exception) { _uninstalledHistory.value = emptyList() }
            }
        }
    }

    private fun saveHistory(list: List<HistoryAppRecord>) {
        val json = org.json.JSONArray().also { arr ->
            list.forEach { r ->
                arr.put(org.json.JSONObject().put("n", r.name).put("p", r.packageName).put("t", r.timestamp))
            }
        }.toString()
        prefs.edit().putString("uninstalled_history", json).apply()
    }

    fun addToHistory(app: AppInfo) {
        synchronized(historyLock) {
            val newList = _uninstalledHistory.value.toMutableList()
            // Avoid duplicates
            newList.removeAll { it.packageName == app.packageName }
            newList.add(0, HistoryAppRecord(app.name, app.packageName, System.currentTimeMillis()))
            _uninstalledHistory.value = newList
            saveHistory(newList)
        }
    }

    fun clearHistory() {
        val context = getApplication<Application>()
        val iconsDir = File(context.cacheDir, "icons_cache")
        val toClear: List<HistoryAppRecord>
        synchronized(historyLock) {
            toClear = _uninstalledHistory.value
            val dismissed = loadDismissedPackages().toMutableSet()
            toClear.forEach { dismissed.add(it.packageName) }
            saveDismissedPackages(dismissed)
            _uninstalledHistory.value = emptyList()
            prefs.edit().remove("uninstalled_history").apply()
        }

        // Delete icon cache files on IO thread (storage cleanup, non-critical)
        viewModelScope.launch(Dispatchers.IO) {
            toClear.forEach { record ->
                File(iconsDir, "${record.packageName}.png").apply { if (exists()) delete() }
            }
            val remaining = iconsDir.listFiles()
                ?.map { it.nameWithoutExtension }?.toSet() ?: emptySet()
            _cachedIcons.value = remaining
        }
    }

    // -----------------------------------------------------------------------
    // External Uninstall Detection
    // -----------------------------------------------------------------------

    /** Persists a packageName → appName map so we can name orphaned apps later. */
    private fun saveAppNameMapping(apps: List<AppInfo>) {
        val json = org.json.JSONArray().also { arr ->
            apps.forEach { app ->
                arr.put(org.json.JSONObject().put("p", app.packageName).put("n", app.name))
            }
        }.toString()
        prefs.edit().putString("app_name_map", json).apply()
    }

    /** Returns the saved packageName → appName map from the last scan. */
    private fun loadAppNameMapping(): Map<String, String> {
        val raw = prefs.getString("app_name_map", null) ?: return emptyMap()
        return try {
            val map = mutableMapOf<String, String>()
            val arr = org.json.JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                map[o.getString("p")] = o.getString("n")
            }
            map
        } catch (e: Exception) { emptyMap() }
    }

    /** Packages the user has explicitly cleared — never auto-add these again. */
    private fun loadDismissedPackages(): Set<String> {
        val raw = prefs.getString("dismissed_packages", null) ?: return emptySet()
        return raw.split("|||").filter { it.isNotBlank() }.toSet()
    }

    private fun saveDismissedPackages(set: Set<String>) {
        prefs.edit().putString("dismissed_packages", set.joinToString("|||")).apply()
    }

    /**
     * On app open / manual refresh: compare icon cache files (= apps seen before)
     * with currently installed packages. Any gap = externally uninstalled.
     * Skips packages already in history OR in the dismissed blocklist.
     */
    private fun detectExternallyUninstalled() {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val iconsDir = File(context.cacheDir, "icons_cache")
            if (!iconsDir.exists()) return@launch

            // Packages for whom we have saved icons (previously seen)
            val cachedPackages = iconsDir.listFiles()
                ?.filter { it.extension == "png" }
                ?.map { it.nameWithoutExtension }
                ?.toSet() ?: return@launch

            if (cachedPackages.isEmpty()) return@launch

            // Currently installed packages
            val pm = context.packageManager
            val installedPackages = pm.getInstalledApplications(0)
                .map { it.packageName }.toSet()

            // Gap = cached but no longer installed
            val orphaned = cachedPackages - installedPackages
            if (orphaned.isEmpty()) return@launch

            val nameMap = loadAppNameMapping()

            synchronized(historyLock) {
                val alreadyInHistory = _uninstalledHistory.value.map { it.packageName }.toSet()
                val dismissed = loadDismissedPackages()
                val toAdd = orphaned - alreadyInHistory - dismissed
                if (toAdd.isEmpty()) return@launch

                val newEntries = toAdd.map { pkg ->
                    HistoryAppRecord(
                        name = nameMap[pkg] ?: pkg,
                        packageName = pkg,
                        timestamp = System.currentTimeMillis()
                    )
                }

                val merged = (newEntries + _uninstalledHistory.value)
                    .sortedByDescending { it.timestamp }
                _uninstalledHistory.value = merged
                saveHistory(merged)
            }
        }
    }

    fun updateSortPreference(newSortBy: String, newIsAscending: Boolean) {
        _sortBy.value = newSortBy
        _isAscending.value = newIsAscending
        prefs.edit().putString("sort_by", newSortBy).putBoolean("is_ascending", newIsAscending).apply()
    }

    fun updateStorageThreshold(threshold: Float) {
        _storageThreshold.value = threshold
        prefs.edit().putFloat("storage_threshold", threshold).apply()
    }

    fun toggleScanOnLaunch(enabled: Boolean) {
        _scanOnLaunch.value = enabled
        prefs.edit().putBoolean("scan_on_launch", enabled).apply()
    }

    fun hasUsageAccess(): Boolean {
        val appOps = getApplication<Application>().getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), getApplication<Application>().packageName)
        } else {
            appOps.checkOpNoThrow(OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), getApplication<Application>().packageName)
        }
        return mode == MODE_ALLOWED
    }

    fun hasAllFilesAccess(): Boolean {
        val ctx = getApplication<Application>()
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Environment.isExternalStorageManager()
            Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> ContextCompat.checkSelfPermission(
                ctx,
                android.Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            else -> ContextCompat.checkSelfPermission(
                ctx,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun refreshList(onCompletion: ((Boolean) -> Unit)? = null) {
        loadApps(force = true, onCompletion = onCompletion)   // Force reload after uninstall
    }

    /** Called when Refresh is tapped on the History screen.
     *  Reloads installed apps (updates name map) then re-runs external uninstall detection. */
    fun refreshHistory() {
        loadApps(force = true, onCompletion = {
            detectExternallyUninstalled()
        })
    }

    private fun getMD5OfFirstMB(file: File): String? {
        return try {
            val digest = java.security.MessageDigest.getInstance("MD5")
            val buffer = ByteArray(1024 * 1024)
            FileInputStream(file).use { fis ->
                val bytesRead = fis.read(buffer)
                if (bytesRead > 0) {
                    digest.update(buffer, 0, bytesRead)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            null
        }
    }

    private fun getFullMD5(file: File): String? {
        return try {
            val digest = java.security.MessageDigest.getInstance("MD5")
            val buffer = ByteArray(8192)
            FileInputStream(file).use { fis ->
                var bytesRead: Int
                while (fis.read(buffer).also { bytesRead = it } != -1) {
                    if (bytesRead > 0) digest.update(buffer, 0, bytesRead)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            null
        }
    }

    private fun isTargetFileType(file: File): Boolean {
        val ext = file.extension.lowercase()
        return ext in setOf(
            "jpg", "jpeg", "png", "gif", "webp", "bmp",
            "mp4", "mkv", "avi", "3gp", "webm", "mov",
            "mp3", "wav", "ogg", "m4a", "flac",
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "rtf",
            "apk"
        )
    }

    fun startDeepClean() {
        if (scanJob?.isActive == true) return
        scanJob = viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()

            // ── Phase 1: Analyzing root shadow folders (0%→10%) ──────────────────
            _uiState.emit(AppUiState.Scanning(0.02f, app.getString(R.string.state_analyzing_buffers)))

            val junkItems = mutableListOf<Pair<File, Long>>()
            val pm = app.packageManager
            val installedPackageNames = pm.getInstalledApplications(0).map { it.packageName }.toSet()
            val externalRoot = Environment.getExternalStorageDirectory()

            val rootDirs = externalRoot.listFiles()?.filter { it.isDirectory } ?: emptyList()
            rootDirs.forEachIndexed { idx, file ->
                ensureActive()
                val dirName = file.name
                val lowerName = dirName.lowercase()
                if (lowerName.startsWith("com.") || lowerName.startsWith("org.") || lowerName.startsWith("net.")) {
                    if (!installedPackageNames.contains(dirName)) {
                        val size = calculateFolderSize(file)
                        if (size > 0) junkItems.add(file to size)
                    }
                }
                if (idx % 5 == 0) {
                    val p = 0.02f + (idx.toFloat() / rootDirs.size.coerceAtLeast(1)) * 0.08f
                    _uiState.emit(AppUiState.Scanning(p, app.getString(R.string.state_analyzing_buffers)))
                }
            }

            // ── Phase 2: High-yield junk paths (10%→15%) ─────────────────────────
            _uiState.emit(AppUiState.Scanning(0.10f, app.getString(R.string.state_analyzing_buffers)))
            val globalJunkPaths = listOf(
                "DCIM/.thumbnails", "Pictures/.thumbnails", ".thumbnails", "LOST.DIR",
                "Telegram/Telegram Images/cache", "Telegram/Telegram Video/cache",
                "MIUI/debug_log", "Download/.tmp"
            )
            globalJunkPaths.forEachIndexed { idx, path ->
                ensureActive()
                val target = File(externalRoot, path)
                if (target.exists()) {
                    val size = calculateFolderSize(target)
                    if (size > 0) junkItems.add(target to size)
                }
                val p = 0.10f + (idx.toFloat() / globalJunkPaths.size) * 0.05f
                _uiState.emit(AppUiState.Scanning(p, app.getString(R.string.state_analyzing_buffers)))
            }

            // ── Phase 3: Legacy Android/data and Android/obb scan (< API 30 only) ─
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                _uiState.emit(AppUiState.Scanning(0.15f, app.getString(R.string.state_surgical_scan)))
                val dataRoots = listOf("Android/data", "Android/obb")
                dataRoots.forEachIndexed { rootIdx, rootPath ->
                    val rootDir = File(externalRoot, rootPath)
                    if (rootDir.exists()) {
                        val apps = rootDir.listFiles()?.filter { it.isDirectory } ?: emptyList()
                        val totalApps = apps.size
                        apps.forEachIndexed { index, appDir ->
                            ensureActive()
                            if (index % 10 == 0) {
                                val rootOffset = rootIdx * 0.10f
                                val p = 0.15f + rootOffset + (index.toFloat() / totalApps.coerceAtLeast(1)) * 0.10f
                                _uiState.emit(AppUiState.Scanning(p, app.getString(R.string.state_surgical_scan)))
                            }
                            if (!installedPackageNames.contains(appDir.name)) {
                                val size = calculateFolderSize(appDir)
                                if (size > 0) junkItems.add(appDir to size)
                            } else {
                                listOf("cache", ".cache", "code_cache").forEach { cName ->
                                    val target = File(appDir, cName)
                                    if (target.exists()) {
                                        val size = calculateFolderSize(target)
                                        if (size > 0) junkItems.add(target to size)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ── Phase 4: Walk external storage for target file types (35%→60%) ───
            _uiState.emit(AppUiState.Scanning(0.35f, app.getString(R.string.state_scanning_shredder)))

            val allFiles = mutableListOf<File>()
            var scannedCount = 0
            val promptDeferred = kotlinx.coroutines.CompletableDeferred<Boolean>().also { scanDeferred = it }
            var continueWalk = true

            val walkSequence = externalRoot.walkTopDown()
                .onEnter { dir ->
                    val name = dir.name
                    !name.startsWith(".") && !name.equals("Android", ignoreCase = true)
                }

            for (file in walkSequence) {
                ensureActive()
                if (!continueWalk) break
                if (file.isFile) {
                    scannedCount++
                    if (scannedCount % 200 == 0) {
                        val walkProgress = (scannedCount.toFloat() / 10000f).coerceAtMost(1f)
                        val p = 0.35f + walkProgress * 0.23f
                        _uiState.emit(AppUiState.Scanning(p, app.getString(R.string.state_scanning_shredder)))
                    }
                    if (scannedCount == 10000) {
                        _showLargeScanPrompt.value = true
                        val continueAll = promptDeferred.await()
                        if (!continueAll) {
                            continueWalk = false
                            break
                        }
                    }
                    if (isTargetFileType(file)) allFiles.add(file)
                }
            }

            // ── Phase 5: Build large files list (60%→65%) ────────────────────────
            ensureActive()
            _uiState.emit(AppUiState.Scanning(0.60f, "Indexing large files…"))
            val largeFilesList = allFiles
                .mapNotNull { f ->
                    val len = f.length()
                    if (len >= 10 * 1024 * 1024) {
                        LargeFileItem(file = f, size = len, lastModified = f.lastModified(), isSelected = false)
                    } else null
                }

            // ── Phase 6: Duplicate hashing (65%→90%) ─────────────────────────────
            ensureActive()
            _uiState.emit(AppUiState.Scanning(0.65f, "Finding duplicates…"))
            val duplicateGroupsList = mutableListOf<DuplicateGroup>()
            val sizeGroups = allFiles.groupBy { it.length() }.filter { it.key > 0 && it.value.size > 1 }
            val sizeGroupList = sizeGroups.entries.toList()
            sizeGroupList.forEachIndexed { groupIdx, (fileSize, filesWithSize) ->
                ensureActive()
                val partialGroups = filesWithSize
                    .mapNotNull { f -> getMD5OfFirstMB(f)?.let { hash -> hash to f } }
                    .groupBy({ it.first }, { it.second })
                partialGroups.values.filter { it.size > 1 }.forEach { candidates ->
                    val fullGroups = candidates
                        .mapNotNull { f -> getFullMD5(f)?.let { hash -> hash to f } }
                        .groupBy({ it.first }, { it.second })
                    fullGroups.values.filter { it.size > 1 }.forEach { duplicatesList ->
                        val sorted = duplicatesList.map { it to it.lastModified() }.sortedBy { it.second }
                        val dupFiles = sorted.mapIndexed { index, (file, modTime) ->
                            DuplicateFile(file = file, size = fileSize, lastModified = modTime, isSelected = (index > 0))
                        }
                        duplicateGroupsList.add(DuplicateGroup(files = dupFiles, fileSize = fileSize))
                    }
                }
                if (groupIdx % 20 == 0) {
                    val p = 0.65f + (groupIdx.toFloat() / sizeGroupList.size.coerceAtLeast(1)) * 0.25f
                    _uiState.emit(AppUiState.Scanning(p, "Finding duplicates…"))
                }
            }

            // ── Phase 7: Assemble pre-computed cache items (90%→99%) ──────────────
            ensureActive()
            _uiState.emit(AppUiState.Scanning(0.90f, "Finalizing results…"))
            val cacheItemsList = junkItems.map { (file, size) ->
                CacheItem(file = file, size = size, isSelected = true)
            }

            // ── Phase 8: Done — emit 100% briefly then show results ───────────────
            _uiState.emit(AppUiState.Scanning(1.0f, "Scan complete!"))
            delay(400)
            _uiState.emit(
                AppUiState.ShredderReady(
                    ShredderResult(
                        cacheItems = cacheItemsList,
                        duplicateGroups = duplicateGroupsList,
                        largeFiles = largeFilesList
                    )
                )
            )
        }
    }

    fun performCleanup(haptics: androidx.compose.ui.hapticfeedback.HapticFeedback? = null) {
        val currentState = _uiState.value
        if (currentState !is AppUiState.ShredderReady) return

        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                haptics?.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
            }

            val isPremium = BillingManager.isPremium.value
            val allowDups = isPremium || FeatureFlags.shredderDuplicatesFree.value
            val allowLarge = isPremium || FeatureFlags.shredderLargeFilesFree.value

            val result = currentState.result
            ThumbnailCache.clear()

            val filesToDelete = mutableListOf<File>()
            result.cacheItems.filter { it.isSelected }.forEach { filesToDelete.add(it.file) }
            if (allowDups) {
                result.duplicateGroups.forEach { group ->
                    group.files.forEach { if (it.isSelected) filesToDelete.add(it.file) }
                }
            }
            if (allowLarge) {
                result.largeFiles.filter { it.isSelected }.forEach { filesToDelete.add(it.file) }
            }

            var deletedCount = 0
            var failedCount = 0
            var freedBytes = 0L
            val deletedPaths = mutableListOf<String>()

            filesToDelete.forEach { file ->
                try {
                    val itemSize = if (file.isDirectory) calculateFolderSize(file) else file.length()
                    val deleted = if (file.isDirectory) file.deleteRecursively() else file.delete()
                    if (deleted) {
                        deletedCount++
                        freedBytes += itemSize
                        deletedPaths.add(file.absolutePath)
                    } else {
                        failedCount++
                    }
                } catch (_: Exception) {
                    failedCount++
                }
            }

            val ctx = getApplication<Application>()
            if (deletedPaths.isNotEmpty()) {
                android.media.MediaScannerConnection.scanFile(ctx, deletedPaths.toTypedArray(), null, null)
            }
            if (failedCount > 0) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        ctx,
                        "Cleaned $deletedCount items (${formatSize(freedBytes)}); $failedCount could not be deleted.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            _uiState.emit(AppUiState.CleanFinished)
        }
    }

    private fun calculateFolderSize(directory: File): Long {
        var size: Long = 0
        try {
            directory.walkTopDown().maxDepth(10).forEach { file ->
                if (file.isFile) size += file.length()
            }
        } catch (_: Exception) {}
        return size
    }

    fun backToHome() {
        scanDeferred?.complete(false)
        scanDeferred = null
        _showLargeScanPrompt.value = false
        scanJob?.cancel()
        scanJob = null
        ThumbnailCache.clear()
        // Always force a fresh reload so storage stats reflect any cleanup that ran.
        loadApps(force = true)
    }

    override fun onCleared() {
        super.onCleared()
        scanDeferred?.complete(false)
        scanDeferred = null
        scanJob?.cancel()
        loadAppsJob?.cancel()
    }

    private fun loadApps(force: Boolean = false, onCompletion: ((Boolean) -> Unit)? = null) {
        if (!force && cachedSuccessState != null) {
            viewModelScope.launch {
                _uiState.emit(cachedSuccessState!!)
                onCompletion?.invoke(false)
                _isRefreshing.value = false
            }
            return
        }

        loadAppsJob = viewModelScope.launch(Dispatchers.IO) {
            loadAppsMutex.withLock {
                _isRefreshing.value = true
                try {
                    val packagesBefore: Set<String> = if (onCompletion != null) {
                        cachedSuccessState?.apps?.map { it.packageName }?.toSet() ?: emptySet()
                    } else emptySet()

                    if (cachedSuccessState == null) {
                        _uiState.emit(AppUiState.Loading)
                    }
                    val context = getApplication<Application>()
                    val pm = context.packageManager

                    val apps = try {
                        pm.getInstalledApplications(0)
                    } catch (e: Exception) {
                        emptyList()
                    }

                    val usageMap: Map<String, android.app.usage.UsageStats> = try {
                        if (hasUsageAccess()) {
                            val mgr = context.getSystemService(Application.USAGE_STATS_SERVICE) as UsageStatsManager
                            val end = System.currentTimeMillis()
                            mgr.queryAndAggregateUsageStats(end - 30L * 24 * 60 * 60 * 1000, end)
                        } else emptyMap()
                    } catch (e: Exception) { emptyMap() }

                    val userPackages = mutableListOf<android.content.pm.PackageInfo>()
                    val systemPackages = mutableListOf<android.content.pm.PackageInfo>()

                    apps.forEach { appInfo ->
                        try {
                            val pkg = pm.getPackageInfo(appInfo.packageName, 0)
                            if ((appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0) {
                                systemPackages.add(pkg)
                            } else {
                                userPackages.add(pkg)
                            }
                        } catch (_: Exception) {
                        }
                    }

                    fun mapToAppInfo(pkgInfo: android.content.pm.PackageInfo): AppInfo? {
                        val appInfo = pkgInfo.applicationInfo ?: return null
                        val pkgName = appInfo.packageName
                        val file = File(appInfo.sourceDir)
                        val sizeBytes = if (file.exists()) file.length() else 0L

                        val installerStore: String? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            try {
                                val src = pm.getInstallSourceInfo(pkgName)
                                src.initiatingPackageName ?: src.installingPackageName
                            } catch (e: Exception) { null }
                        } else {
                            @Suppress("DEPRECATION") pm.getInstallerPackageName(pkgName)
                        }

                        return AppInfo(
                            name = pm.getApplicationLabel(appInfo).toString(),
                            packageName = pkgName,
                            version = pkgInfo.versionName ?: "1.0",
                            installedDate = pkgInfo.firstInstallTime,
                            size = formatSize(sizeBytes),
                            sizeBytes = sizeBytes,
                            isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                            targetSdk = appInfo.targetSdkVersion,
                            lastUsed = usageMap[pkgName]?.lastTimeUsed ?: 0L,
                            lastUpdated = pkgInfo.lastUpdateTime,
                            installerStore = installerStore,
                            isSplitApk = !appInfo.splitSourceDirs.isNullOrEmpty()
                        )
                    }

                    val statPath = if (Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED)
                        Environment.getExternalStorageDirectory().path
                    else
                        Environment.getDataDirectory().path
                    val stat = StatFs(statPath)
                    val bs = stat.blockSizeLong
                    val totalBytes = stat.blockCountLong * bs
                    val availBytes = stat.availableBlocksLong * bs
                    val storage = StorageInfo(
                        free = formatSize(availBytes),
                        total = formatSize(totalBytes),
                        percentUsed = if (totalBytes > 0L) {
                            (1f - (availBytes.toFloat() / totalBytes.toFloat())).coerceIn(0f, 1f)
                        } else 0f
                    )

                    val userAppList = userPackages.mapNotNull { mapToAppInfo(it) }.sortedBy { it.name.lowercase() }
                    if (userAppList.isNotEmpty() && cachedSuccessState == null) {
                        _uiState.emit(AppUiState.Success(userAppList, storage))
                    }

                    val systemAppList = systemPackages.mapNotNull { mapToAppInfo(it) }.sortedBy { it.name.lowercase() }
                    val fullAppList = (userAppList + systemAppList).sortedBy { it.name.lowercase() }

                    val finalSuccessState = if (fullAppList.isEmpty()) null else AppUiState.Success(fullAppList, storage)
                    cachedSuccessState = finalSuccessState
                    _uiState.emit(finalSuccessState ?: AppUiState.Empty)

                    val installedSet = fullAppList.filter { !it.isSystem }.map { it.packageName }.toSet()
                    _selectedPackages.value = _selectedPackages.value.intersect(installedSet)

                    if (onCompletion != null) {
                        val packagesAfter = fullAppList.map { it.packageName }.toSet()
                        val somethingWasRemoved = (packagesBefore - packagesAfter).isNotEmpty()
                        withContext(Dispatchers.Main) {
                            onCompletion.invoke(somethingWasRemoved)
                        }
                    }

                    saveAppNameMapping(fullAppList)

                    val iconsDir = File(context.cacheDir, "icons_cache")
                    if (!iconsDir.exists()) iconsDir.mkdirs()

                    val existingFiles = iconsDir.listFiles()?.map { it.nameWithoutExtension }?.toSet() ?: emptySet()
                    _cachedIcons.value = existingFiles

                    viewModelScope.launch(Dispatchers.IO) {
                        val newCachedPackages = _cachedIcons.value.toMutableSet()
                        val allPkgs = (userPackages + systemPackages)

                        allPkgs.chunked(30).forEach { chunk ->
                            var changed = false
                            chunk.forEach { pkgInfo ->
                                val appInfo = pkgInfo.applicationInfo ?: return@forEach
                                val pkgName = appInfo.packageName
                                val iconFile = File(iconsDir, "$pkgName.png")

                                if (!iconFile.exists() || iconFile.lastModified() < pkgInfo.lastUpdateTime) {
                                    try {
                                        val bitmap = pm.getApplicationIcon(appInfo).toBitmap()
                                        FileOutputStream(iconFile).use { out ->
                                            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                                        }
                                        newCachedPackages.add(pkgName)
                                        changed = true
                                    } catch (_: Exception) { }
                                } else if (!newCachedPackages.contains(pkgName)) {
                                    newCachedPackages.add(pkgName)
                                    changed = true
                                }
                            }
                            if (changed) {
                                _cachedIcons.value = newCachedPackages.toSet()
                            }
                        }
                    }
                } finally {
                    _isRefreshing.value = false
                }
            }
        }
    }

    fun extractApk(
        app: AppInfo,
        haptics: androidx.compose.ui.hapticfeedback.HapticFeedback? = null,
        onSuccess: (() -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                withContext(Dispatchers.Main) {
                    haptics?.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                }
                val context = getApplication<Application>()
                val pm = context.packageManager
                val packageInfo = pm.getApplicationInfo(app.packageName, 0)
                val isSplit = !packageInfo.splitSourceDirs.isNullOrEmpty()

                val safeName = app.name.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { app.packageName }
                val safeVersion = app.version.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "1.0" }
                val extension = if (isSplit) "apks" else "apk"
                val fileName = "${safeName}_v${safeVersion}.$extension"
                var displayPath = ""

                val useMediaStore = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q || !hasAllFilesAccess())

                if (useMediaStore) {
                    val mimeType = if (isSplit) "application/zip" else "application/vnd.android.package-archive"
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, mimeType)
                        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Uninstaller_Backups")
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw Exception("Unable to create file in Downloads")
                    try {
                        resolver.openOutputStream(uri)?.use { out ->
                            if (isSplit) {
                                java.util.zip.ZipOutputStream(out).use { zos ->
                                    File(packageInfo.sourceDir).inputStream().use { input ->
                                        zos.putNextEntry(java.util.zip.ZipEntry("base.apk"))
                                        input.copyTo(zos)
                                        zos.closeEntry()
                                    }
                                    packageInfo.splitSourceDirs?.forEach { splitPath ->
                                        val splitFile = File(splitPath)
                                        splitFile.inputStream().use { input ->
                                            zos.putNextEntry(java.util.zip.ZipEntry(splitFile.name))
                                            input.copyTo(zos)
                                            zos.closeEntry()
                                        }
                                    }
                                }
                            } else {
                                FileInputStream(File(packageInfo.sourceDir)).use { input ->
                                    input.copyTo(out)
                                    out.flush()
                                }
                            }
                        } ?: throw Exception("Failed to open output stream")
                        values.clear()
                        values.put(MediaStore.Downloads.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                        displayPath = "Downloads/Uninstaller_Backups/$fileName"
                    } catch (e: Exception) {
                        resolver.delete(uri, null, null)
                        throw e
                    }
                } else {
                    val destDir = File(_extractionPath.value)
                    if (!destDir.exists()) destDir.mkdirs()
                    val destFile = File(destDir, fileName)

                    if (isSplit) {
                        java.util.zip.ZipOutputStream(FileOutputStream(destFile)).use { zos ->
                            val baseFile = File(packageInfo.sourceDir)
                            baseFile.inputStream().use { input ->
                                zos.putNextEntry(java.util.zip.ZipEntry("base.apk"))
                                input.copyTo(zos)
                                zos.closeEntry()
                            }
                            packageInfo.splitSourceDirs?.forEach { splitPath ->
                                val splitFile = File(splitPath)
                                splitFile.inputStream().use { input ->
                                    zos.putNextEntry(java.util.zip.ZipEntry(splitFile.name))
                                    input.copyTo(zos)
                                    zos.closeEntry()
                                }
                            }
                        }
                        if (!destFile.exists() || destFile.length() == 0L) {
                            destFile.delete()
                            throw Exception("Split APK extraction failed or resulted in an empty file.")
                        }
                    } else {
                        val srcFile = File(packageInfo.sourceDir)
                        FileInputStream(srcFile).use { input ->
                            FileOutputStream(destFile).use { output ->
                                input.copyTo(output)
                                output.flush()
                            }
                        }
                        if (destFile.length() != srcFile.length()) {
                            destFile.delete()
                            throw Exception("File size mismatch: Extraction incomplete or corrupt.")
                        }
                    }

                    android.media.MediaScannerConnection.scanFile(
                        context,
                        arrayOf(destFile.absolutePath),
                        null,
                        null
                    )
                    displayPath = destFile.absolutePath
                }

                withContext(Dispatchers.Main) {
                    val channelId = "apk_extraction"
                    val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        val channel = android.app.NotificationChannel(
                            channelId,
                            "APK Extraction",
                            android.app.NotificationManager.IMPORTANCE_DEFAULT
                        ).apply { description = "Notifies when an APK backup is complete" }
                        notificationManager.createNotificationChannel(channel)
                    }

                    val canPostNotification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                            PackageManager.PERMISSION_GRANTED
                    } else true

                    if (canPostNotification) {
                        val notifBuilder = androidx.core.app.NotificationCompat.Builder(context, channelId)
                            .setSmallIcon(android.R.drawable.stat_sys_download_done)
                            .setContentTitle(if (isSplit) context.getString(R.string.notif_bundle_complete) else context.getString(R.string.notif_apk_complete))
                            .setContentText(
                                if (isSplit) context.getString(R.string.notif_bundle_summary, app.name)
                                else context.getString(R.string.notif_apk_summary, app.name)
                            )
                            .setStyle(
                                androidx.core.app.NotificationCompat.BigTextStyle()
                                    .bigText(
                                        if (isSplit)
                                            context.getString(R.string.notif_bundle_big, app.name, displayPath)
                                        else
                                            context.getString(R.string.notif_apk_big, app.name, displayPath)
                                    )
                            )
                            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_DEFAULT)
                            .setAutoCancel(true)

                        notificationManager.notify(app.packageName.hashCode(), notifBuilder.build())
                    } else {
                        Toast.makeText(context, context.getString(R.string.toast_extracted, displayPath), Toast.LENGTH_LONG).show()
                    }
                    onSuccess?.invoke()
                }
            } catch (e: Exception) {
                val appCtx = getApplication<Application>()
                withContext(Dispatchers.Main) {
                    Toast.makeText(appCtx, appCtx.getString(R.string.toast_extract_fail, (e.message ?: "Unknown Error")), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

private fun formatSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    if (bytes < 1024L) return "$bytes B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB", "PB", "EB")
    var value = bytes.toDouble()
    var unitIndex = 0
    while (value >= 1024.0 && unitIndex < units.lastIndex) {
        value /= 1024.0
        unitIndex++
    }
    return String.format(java.util.Locale.US, "%.1f %s", value, units[unitIndex])
}

sealed class AppUiState {
    object Loading : AppUiState()
    object Empty : AppUiState()
    data class Success(val apps: List<AppInfo>, val storage: StorageInfo) : AppUiState()
    data class Scanning(val progress: Float, val currentTask: String) : AppUiState()
    data class ShredderReady(val result: ShredderResult) : AppUiState()
    object CleanFinished : AppUiState()
}

data class CacheItem(val file: java.io.File, val size: Long, val isSelected: Boolean = true)
data class DuplicateFile(val file: java.io.File, val size: Long = 0L, val lastModified: Long = 0L, val isSelected: Boolean = false)
data class DuplicateGroup(val files: List<DuplicateFile>, val fileSize: Long = 0L)
data class LargeFileItem(val file: java.io.File, val size: Long = 0L, val lastModified: Long = 0L, val isSelected: Boolean = false)

data class ShredderResult(
    val cacheItems: List<CacheItem>,
    val duplicateGroups: List<DuplicateGroup>,
    val largeFiles: List<LargeFileItem>
)

data class StorageInfo(
    val free: String,
    val total: String,
    val percentUsed: Float
)

data class AppInfo(
    val name: String,
    val packageName: String,
    val version: String,
    val installedDate: Long,
    val size: String,
    val sizeBytes: Long,
    val isSystem: Boolean,
    val targetSdk: Int,
    val lastUsed: Long,
    val lastUpdated: Long,
    val installerStore: String?,
    val isSplitApk: Boolean = false  // True when Play Store installed as App Bundle (multiple APK splits)
)

data class HistoryAppRecord(
    val name: String,
    val packageName: String,
    val timestamp: Long
)

@Composable
fun SparklesIcon(tint: Color, modifier: Modifier = Modifier) {
    val vector = remember {
        ImageVector.Builder(
            name = "Sparkles",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(10f, 3f)
                lineTo(11.8f, 8.2f)
                lineTo(17f, 10f)
                lineTo(11.8f, 11.8f)
                lineTo(10f, 17f)
                lineTo(8.2f, 11.8f)
                lineTo(3f, 10f)
                lineTo(8.2f, 8.2f)
                close()
                moveTo(18f, 13f)
                lineTo(19f, 16f)
                lineTo(22f, 17f)
                lineTo(19f, 18f)
                lineTo(18f, 21f)
                lineTo(17f, 18f)
                lineTo(14f, 17f)
                lineTo(17f, 16f)
                close()
            }
        }.build()
    }
    Icon(imageVector = vector, contentDescription = null, tint = tint, modifier = modifier)
}

@Composable
fun PaywallScreen(
    isDarkTheme: Boolean,
    onDismiss: () -> Unit,
    onPurchaseSuccess: () -> Unit
) {
    val context = LocalContext.current
    val activity = context.findActivity()
    var selectedPlanId by rememberSaveable { mutableStateOf(BillingManager.PRODUCT_YEARLY) }
    val isPremium by BillingManager.isPremium.collectAsState()
    val prices by BillingManager.productPrices.collectAsState()
    val planOffers by BillingManager.planOffers.collectAsState()
    val isRestoring by BillingManager.isRestoring.collectAsState()
    val restoreResult by BillingManager.restoreResult.collectAsState()
    val pricesLoaded by BillingManager.pricesLoaded.collectAsState()
    val priceLoadError by BillingManager.priceLoadError.collectAsState()
    val isPurchasePending by BillingManager.isPurchasePending.collectAsState()
    val purchaseStatusMessage by BillingManager.purchaseStatusMessage.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(isPremium) {
        if (isPremium) onPurchaseSuccess()
    }

    // Collect isBillingReadyFlow so we fetch fresh prices & trial offers the moment billing connects.
    LaunchedEffect(Unit) {
        BillingManager.isBillingReadyFlow.collect { isReady ->
            if (isReady) {
                BillingManager.fetchProductDetails(silent = BillingManager.pricesLoaded.value)
            }
        }
    }

    // Silently refresh prices whenever the screen resumes
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && BillingManager.isBillingReady) {
                BillingManager.fetchProductDetails(silent = true)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Show snackbar feedback for restore result & purchase status
    LaunchedEffect(restoreResult) {
        restoreResult?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            BillingManager.clearRestoreResult()
        }
    }
    LaunchedEffect(purchaseStatusMessage) {
        purchaseStatusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            BillingManager.clearPurchaseStatusMessage()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        UninstallerTheme(darkTheme = isDarkTheme) {
            val bgColor = MaterialTheme.colorScheme.background
            val onSurfaceColor = MaterialTheme.colorScheme.onSurface
            val onSurfaceVariantColor = MaterialTheme.colorScheme.onSurfaceVariant

            Surface(
                modifier = Modifier.fillMaxSize(),
                color = bgColor
            ) {
                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    containerColor = Color.Transparent
                ) { scaffoldPadding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(scaffoldPadding)
                            .statusBarsPadding()
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // Top bar: Circular close button on top-right
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            Surface(
                                modifier = Modifier.size(44.dp),
                                shape = CircleShape,
                                color = onSurfaceColor.copy(alpha = 0.08f)
                            ) {
                                IconButton(onClick = onDismiss) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Close",
                                        tint = onSurfaceColor.copy(alpha = 0.8f),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }

                        // Scrollable middle content
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Spacer(modifier = Modifier.height(10.dp))

                            Text(
                                text = stringResource(R.string.paywall_title),
                                fontSize = 26.sp,
                                fontWeight = FontWeight.Bold,
                                color = onSurfaceColor,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.paywall_subtitle),
                                fontSize = 14.sp,
                                color = onSurfaceVariantColor,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )

                            Spacer(modifier = Modifier.height(24.dp))

                            // 4 feature rows with dedicated icons
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                PaywallFeatureRow(
                                    text = stringResource(R.string.paywall_feature_advanced),
                                    icon = { SparklesIcon(tint = EmeraldGreen, modifier = Modifier.size(20.dp)) }
                                )
                                PaywallFeatureRow(
                                    text = stringResource(R.string.paywall_feature_storage),
                                    icon = {
                                        Icon(
                                            painter = painterResource(id = R.drawable.ic_system_update),
                                            contentDescription = null,
                                            tint = EmeraldGreen,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                )
                                PaywallFeatureRow(
                                    text = stringResource(R.string.paywall_feature_history),
                                    icon = {
                                        Icon(
                                            painter = painterResource(id = R.drawable.ic_history),
                                            contentDescription = null,
                                            tint = EmeraldGreen,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                )
                                PaywallFeatureRow(
                                    text = stringResource(R.string.paywall_feature_no_ads),
                                    icon = {
                                        Icon(
                                            painter = painterResource(id = R.drawable.ic_privacy_tip),
                                            contentDescription = null,
                                            tint = EmeraldGreen,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                )
                            }

                            Spacer(modifier = Modifier.height(28.dp))

                            val monthlyOffer = planOffers[BillingManager.PRODUCT_MONTHLY]
                            val yearlyOffer = planOffers[BillingManager.PRODUCT_YEARLY]

                            val monthlyPriceStr = monthlyOffer?.formattedPrice ?: prices[BillingManager.PRODUCT_MONTHLY]
                            val yearlyPriceStr = yearlyOffer?.formattedPrice ?: prices[BillingManager.PRODUCT_YEARLY]

                            val isLoading = !pricesLoaded

                            val savingsPercent = remember(monthlyOffer, yearlyOffer) {
                                val mMicros = monthlyOffer?.priceAmountMicros ?: 0L
                                val yMicros = yearlyOffer?.priceAmountMicros ?: 0L
                                if (
                                    mMicros > 0L && yMicros > 0L &&
                                    monthlyOffer?.priceCurrencyCode == yearlyOffer?.priceCurrencyCode
                                ) {
                                    val monthlyEquivalent = yMicros.toDouble() / 12.0
                                    Math.round((1.0 - monthlyEquivalent / mMicros.toDouble()) * 100.0).toInt().coerceIn(0, 99)
                                } else {
                                    0
                                }
                            }

                            val yearlyTitle = if (savingsPercent > 0) {
                                stringResource(R.string.paywall_yearly_discount, savingsPercent)
                            } else {
                                stringResource(R.string.paywall_plan_yearly)
                            }

                            val monthlySubtitle = if (monthlyOffer?.hasFreeTrial == true && monthlyPriceStr != null) {
                                if (monthlyOffer.freeTrialDays > 0) {
                                    stringResource(R.string.paywall_monthly_trial_subtitle, monthlyOffer.freeTrialDays, monthlyPriceStr)
                                } else {
                                    stringResource(R.string.paywall_trial_then_monthly, monthlyPriceStr)
                                }
                            } else {
                                stringResource(R.string.paywall_monthly_subtitle)
                            }

                            val yearlySubtitle = if (yearlyOffer?.hasFreeTrial == true && yearlyPriceStr != null) {
                                if (yearlyOffer.freeTrialDays > 0) {
                                    stringResource(R.string.paywall_yearly_trial_subtitle, yearlyOffer.freeTrialDays, yearlyPriceStr)
                                } else {
                                    stringResource(R.string.paywall_trial_then_yearly, yearlyPriceStr)
                                }
                            } else {
                                stringResource(R.string.paywall_yearly_subtitle)
                            }

                            val yearlyDisplayPrice = yearlyPriceStr?.let { stringResource(R.string.paywall_price_per_year, it) } ?: "—"
                            val monthlyDisplayPrice = monthlyPriceStr?.let { stringResource(R.string.paywall_price_per_month, it) } ?: "—"

                            if (priceLoadError && yearlyPriceStr == null && monthlyPriceStr == null) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = stringResource(R.string.paywall_price_unavailable),
                                            fontSize = 12.sp,
                                            color = onSurfaceColor,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(onClick = { BillingManager.retryFetchProductDetails() }) {
                                            Text(
                                                text = stringResource(R.string.paywall_retry_prices),
                                                fontWeight = FontWeight.Bold,
                                                color = EmeraldGreen
                                            )
                                        }
                                    }
                                }
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                PaywallPlanCard(
                                    name = yearlyTitle,
                                    subtitle = yearlySubtitle,
                                    price = yearlyDisplayPrice,
                                    popularBadge = stringResource(R.string.paywall_badge_popular),
                                    selected = selectedPlanId == BillingManager.PRODUCT_YEARLY,
                                    isLoading = isLoading,
                                    onClick = { selectedPlanId = BillingManager.PRODUCT_YEARLY }
                                )
                                PaywallPlanCard(
                                    name = stringResource(R.string.paywall_plan_monthly),
                                    subtitle = monthlySubtitle,
                                    price = monthlyDisplayPrice,
                                    selected = selectedPlanId == BillingManager.PRODUCT_MONTHLY,
                                    isLoading = isLoading,
                                    onClick = { selectedPlanId = BillingManager.PRODUCT_MONTHLY }
                                )
                            }

                            Spacer(modifier = Modifier.height(16.dp))
                        }

                        // Bottom pinned CTA & links
                        val monthlyOfferBottom = planOffers[BillingManager.PRODUCT_MONTHLY]
                        val yearlyOfferBottom = planOffers[BillingManager.PRODUCT_YEARLY]
                        val monthlyPriceBottom = monthlyOfferBottom?.formattedPrice ?: prices[BillingManager.PRODUCT_MONTHLY]
                        val yearlyPriceBottom = yearlyOfferBottom?.formattedPrice ?: prices[BillingManager.PRODUCT_YEARLY]
                        val selectedOffer = planOffers[selectedPlanId]
                        val selectedPriceStr = if (selectedPlanId == BillingManager.PRODUCT_MONTHLY) monthlyPriceBottom else yearlyPriceBottom
                        val isSubscribeEnabled = pricesLoaded && selectedPriceStr != null && !isPurchasePending

                        val ctaLabel = when {
                            selectedOffer?.hasFreeTrial == true && selectedOffer.freeTrialDays > 0 ->
                                stringResource(R.string.paywall_start_free_trial, selectedOffer.freeTrialDays)
                            selectedPriceStr != null ->
                                stringResource(R.string.paywall_unlock_price, selectedPriceStr)
                            else ->
                                stringResource(R.string.paywall_action_subscribe)
                        }

                        Button(
                            onClick = {
                                activity?.let { BillingManager.launchPurchase(it, selectedPlanId) }
                            },
                            enabled = isSubscribeEnabled,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                disabledContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                                disabledContentColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.7f)
                            ),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            if (isPurchasePending) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.billing_purchase_pending),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Star,
                                    contentDescription = null,
                                    tint = PremiumGold,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = ctaLabel,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 17.sp
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Text(
                            text = stringResource(R.string.paywall_auto_renew_disclosure),
                            fontSize = 11.sp,
                            color = onSurfaceVariantColor.copy(alpha = 0.8f),
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        val privacyPolicyUrl = stringResource(R.string.privacy_policy_url)
                        val termsOfServiceUrl = stringResource(R.string.terms_of_service_url)

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isRestoring) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp),
                                    color = EmeraldGreen,
                                    strokeWidth = 2.dp
                                )
                                Text(
                                    text = stringResource(R.string.paywall_action_restore),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = EmeraldGreen
                                )
                            } else {
                                Text(
                                    text = stringResource(R.string.paywall_action_restore),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = EmeraldGreen,
                                    modifier = Modifier.clickable { BillingManager.restorePurchases() }
                                )
                            }
                            Text("•", fontSize = 11.sp, color = onSurfaceVariantColor.copy(alpha = 0.4f))
                            Text(
                                text = stringResource(R.string.paywall_privacy),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = onSurfaceVariantColor.copy(alpha = 0.8f),
                                modifier = Modifier.clickable {
                                    try {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(privacyPolicyUrl)))
                                    } catch (_: ActivityNotFoundException) {
                                        Toast.makeText(context, "No browser available", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            )
                            Text("•", fontSize = 11.sp, color = onSurfaceVariantColor.copy(alpha = 0.4f))
                            Text(
                                text = stringResource(R.string.paywall_terms),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = onSurfaceVariantColor.copy(alpha = 0.8f),
                                modifier = Modifier.clickable {
                                    try {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(termsOfServiceUrl)))
                                    } catch (_: ActivityNotFoundException) {
                                        Toast.makeText(context, "No browser available", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PaywallFeatureRow(
    text: String,
    icon: @Composable () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        icon()
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = text,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
fun PaywallPlanCard(
    name: String,
    subtitle: String,
    price: String,
    popularBadge: String? = null,
    selected: Boolean,
    isLoading: Boolean = false,
    onClick: () -> Unit
) {
    val cardShape = RoundedCornerShape(16.dp)
    val contentModifier = if (isLoading) {
        val transition = rememberInfiniteTransition(label = "shimmer")
        val alpha by transition.animateFloat(
            initialValue = 0.3f,
            targetValue = 0.7f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 800, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "shimmer_alpha"
        )
        Modifier.graphicsLayer { this.alpha = alpha }
    } else {
        Modifier
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .clickable(enabled = !isLoading) { onClick() },
        shape = cardShape,
        color = if (selected && !isLoading) EmeraldGreen.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        border = BorderStroke(
            width = if (selected && !isLoading) 2.dp else 1.dp,
            color = if (selected && !isLoading) EmeraldGreen else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
        )
    ) {
        Box(modifier = contentModifier.fillMaxWidth()) {
            // Flush top-right corner MOST POPULAR badge
            if (popularBadge != null && !isLoading) {
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    shape = RoundedCornerShape(bottomStart = 10.dp),
                    modifier = Modifier.align(Alignment.TopEnd)
                ) {
                    Text(
                        text = popularBadge,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Black,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = 18.dp,
                        end = 18.dp,
                        top = if (popularBadge != null) 28.dp else 20.dp,
                        bottom = 20.dp
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = name,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (isLoading) "Loading..." else subtitle,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isLoading) {
                        Box(
                            modifier = Modifier
                                .width(72.dp)
                                .height(20.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f))
                        )
                    } else {
                        AnimatedContent(
                            targetState = price,
                            transitionSpec = {
                                fadeIn(animationSpec = tween(300)) togetherWith
                                    fadeOut(animationSpec = tween(150))
                            },
                            label = "price_anim"
                        ) { displayPrice ->
                            Text(
                                text = displayPrice,
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        if (selected) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "Selected",
                                tint = EmeraldGreen,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun UnlockHistoryDialog(
    onDismiss: () -> Unit,
    onWatchAd: () -> Unit,
    onGoPro: () -> Unit
) {
    LaunchedEffect(Unit) {
        AdManager.loadRewarded()
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    modifier = Modifier.size(60.dp),
                    shape = CircleShape,
                    color = EmeraldGreen.copy(alpha = 0.15f)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_history),
                            contentDescription = null,
                            tint = EmeraldGreen,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = stringResource(R.string.dialog_unlock_history_title),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = stringResource(R.string.dialog_unlock_history_desc),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(22.dp))

                Button(
                    onClick = onWatchAd,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.action_watch_ad_24h),
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedButton(
                    onClick = onGoPro,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    border = BorderStroke(1.5.dp, PremiumGold),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    SparklesIcon(tint = PremiumGold, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.action_go_pro_unlimited),
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = PremiumGold
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(
                            text = stringResource(R.string.action_not_now),
                            fontWeight = FontWeight.Bold,
                            color = EmeraldGreen
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UninstallerApp(
    viewModel: AppViewModel,
    ratingManager: RatingManager,
    isDarkTheme: Boolean,
    onThemeToggle: () -> Unit,
    onUninstallRequest: (AppInfo, Boolean) -> Unit,
    onBulkUninstallQueue: (List<AppInfo>) -> Unit,
    onRequestStoragePermission: () -> Unit
) {
    var currentScreen by rememberSaveable { mutableStateOf("home") }
    var showPaywall by rememberSaveable { mutableStateOf(false) }
    var paywallSource by rememberSaveable { mutableStateOf("") } // "launch", "history", "settings", "shredder"
    var showHistoryUnlockDialog by remember { mutableStateOf(false) }
    val isPremium by BillingManager.isPremium.collectAsState()
    val currentUiState by viewModel.uiState.collectAsState()
    val showLargeScanPrompt by viewModel.showLargeScanPrompt.collectAsState()
    val isUpdateReady by viewModel.flexibleUpdateReady.collectAsState()
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() as? MainActivity }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current

    fun isHistoryUnlocked(): Boolean {
        if (isPremium) return true
        val prefs = context.getSharedPreferences("surgical_uninstaller_prefs", Context.MODE_PRIVATE)
        val unlockUntil = prefs.getLong("history_ad_unlock_until", 0L)
        return System.currentTimeMillis() < unlockUntil
    }

    // ── Launch Paywall Logic ─────────────────────────────────────────────────
    val triggerSignal by viewModel.triggerPaywallSignal.collectAsState()

    LaunchedEffect(triggerSignal, isPremium) {
        if (triggerSignal) {
            if (!isPremium) {
                paywallSource = "launch"
                showPaywall = true
            }
            viewModel.consumePaywallTrigger()
        }
    }

    // ── Update System States ────────────────────────────────────────────────
    var showUpdateDialog by rememberSaveable { mutableStateOf(false) }
    var updateUrl by rememberSaveable { mutableStateOf("") }
    var isMandatoryUpdate by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!viewModel.hasCheckedUpdates) {
            viewModel.hasCheckedUpdates = true
            val act = context.findActivity() as? MainActivity ?: return@LaunchedEffect
            act.updateManager.checkForUpdates(
                updateLauncher = act.updateLauncher,
                onFlexibleUpdateDownloaded = { viewModel.setFlexibleUpdateReady(true) },
                onManualUpdateAvailable = { url, isMandatory ->
                    updateUrl = url
                    isMandatoryUpdate = isMandatory
                    showUpdateDialog = true
                }
            )
        }
    }

    val navigateHome = {
        currentScreen = "home"
    }

    BackHandler(enabled = currentScreen != "home") {
        navigateHome()
    }

    Scaffold(
        snackbarHost = {
            if (isUpdateReady) {
                Snackbar(
                    modifier = Modifier.padding(16.dp),
                    action = {
                        TextButton(onClick = { 
                            (context as? MainActivity)?.updateManager?.completeUpdate() 
                        }) {
                            Text("RESTART", color = EmeraldGreen, fontWeight = FontWeight.Black)
                        }
                    },
                    containerColor = Charcoal,
                    contentColor = Color.White,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Update downloaded and ready to install!")
                }
            }
        },
        topBar = {
            if (currentUiState !is AppUiState.Scanning && currentUiState !is AppUiState.ShredderReady) {
                UninstallerTopBar(
                    title = when (currentScreen) {
                        "home" -> "UNINSTALLER"
                        "history" -> "HISTORY"
                        else -> "SETTINGS"
                    },
                    isDarkTheme = isDarkTheme,
                    onThemeToggle = onThemeToggle,
                    onSettingsClick = {
                        if (currentScreen == "settings") navigateHome()
                        else currentScreen = "settings"
                    },
                    onHomeClick = { navigateHome() },
                    showSettings = currentScreen == "home",
                    isPremium = isHistoryUnlocked(),
                    // Home: Refresh + History | Settings: Share + History | History: Refresh + Settings
                    onRefresh = when (currentScreen) {
                        "home" -> {
                            {
                                viewModel.refreshList()
                            }
                        }
                        "history" -> {
                            { 
                                viewModel.refreshHistory()
                            }
                        }
                        else -> null
                    },
                    onShareApp = if (currentScreen == "settings") {
                        {
                            AdManager.suppressNextAppOpenOnResume()
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                val contextPackage = context.packageName
                                putExtra(Intent.EXTRA_TEXT, context.getString(R.string.share_app_text, contextPackage))
                            }
                            try {
                                context.startActivity(Intent.createChooser(shareIntent, context.getString(R.string.item_share)))
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, "No app available to share", Toast.LENGTH_SHORT).show()
                            }
                        }
                    } else null,
                    onSettingsNav = if (currentScreen == "history") { { currentScreen = "settings" } } else null,
                    onHistory = if (currentScreen != "history") {
                        {
                            if (isHistoryUnlocked()) {
                                currentScreen = "history"
                            } else {
                                showHistoryUnlockDialog = true
                            }
                        }
                    } else null
                )
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            when (val state = currentUiState) {
                is AppUiState.Loading -> LoadingScreen()
                is AppUiState.Empty -> EmptyStateScreen { viewModel.refreshList() }
                is AppUiState.Scanning -> DeepCleanProgressScreen(state.progress, state.currentTask)
                is AppUiState.ShredderReady -> ShredderScreen(
                    result = state.result,
                    viewModel = viewModel,
                    isPremium = isPremium,
                    onClean = { viewModel.performCleanup(haptics) },
                    onCancel = { viewModel.backToHome() },
                    onShowPaywall = {
                        paywallSource = "shredder"
                        showPaywall = true
                    }
                )
                is AppUiState.CleanFinished -> {
                    val act = context.findActivity() as? MainActivity
                    // Navigate home immediately, then show the ad after the DONE tap.
                    CleanFinishedScreen {
                        viewModel.backToHome()
                        AdManager.onCleanCompleted(onDismiss = {
                            act?.showActionRatingPrompt()
                        })
                    }
                }
                is AppUiState.Success -> {
                    val sortBy by viewModel.sortBy.collectAsState()
                    val isAscending by viewModel.isAscending.collectAsState()
                    val storageThreshold by viewModel.storageThreshold.collectAsState()
                    val cachedIcons by viewModel.cachedIcons.collectAsState()
                    val isRefreshing by viewModel.isRefreshing.collectAsState()
                    val selectedPackages by viewModel.selectedPackages.collectAsState()

                    if (currentScreen == "home") {
                        HomeScreen(
                            apps = state.apps,
                            storage = state.storage,
                            cachedIcons = cachedIcons,
                            isRefreshing = isRefreshing,
                            sortBy = sortBy,
                            isAscending = isAscending,
                            storageThreshold = storageThreshold,
                            selectedPackages = selectedPackages,
                            onTogglePackage = { viewModel.togglePackageSelection(it) },
                            onSelectAllPackages = { viewModel.selectAllPackages(it) },
                            onClearSelection = { viewModel.clearPackageSelection() },
                            onSortChange = { s, a -> viewModel.updateSortPreference(s, a) },
                            onUninstallRequest = onUninstallRequest,
                            onDeepCleanStart = {
                                if (viewModel.hasAllFilesAccess()) {
                                    viewModel.startDeepClean()
                                } else {
                                    onRequestStoragePermission()
                                }
                            },
                            onExtract = { appInfo ->
                                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && !viewModel.hasAllFilesAccess()) {
                                    onRequestStoragePermission()
                                } else {
                                    viewModel.extractApk(appInfo, haptics) {
                                        AdManager.onExtractApkCompleted(onDismiss = {
                                            activity?.showActionRatingPrompt()
                                        })
                                    }
                                }
                            },
                            onRefreshButton = {
                                viewModel.refreshList()
                            },
                            onSwipeRefresh = {
                                viewModel.refreshList()
                            },
                            onBulkUninstall = { apps ->
                                onBulkUninstallQueue(apps)
                            },
                            isBulkAdUnlocked = AdManager.rewardedUnlockActive,
                            isPremium = isPremium
                        )
                    } else if (currentScreen == "history") {
                        val history by viewModel.uninstalledHistory.collectAsState()
                        val cachedIcons by viewModel.cachedIcons.collectAsState()
                        HistoryScreen(
                            history = history,
                            cachedIcons = cachedIcons,
                            onClearHistory = { viewModel.clearHistory() },
                            onBack = { currentScreen = "home" }
                        )
                    } else {
                        SettingsScreen(
                            viewModel = viewModel,
                            ratingManager = ratingManager,
                            onShowPaywall = {
                                paywallSource = "settings"
                                showPaywall = true
                            }
                        )
                    }
                }
            }
        }

        // ── Overlay Dialogs ───────────────────────────────────────────────────
        if (showUpdateDialog) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { if (!isMandatoryUpdate) showUpdateDialog = false },
                containerColor = MaterialTheme.colorScheme.surface,
                icon = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        AsyncImage(
                            model = R.mipmap.ic_launcher_foreground,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp).clip(RoundedCornerShape(12.dp))
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Icon(painter = painterResource(id = R.drawable.ic_system_update), null, tint = EmeraldGreen, modifier = Modifier.size(32.dp))
                    }
                },
                title = {
                    Text(
                        if (isMandatoryUpdate) "Critical Update Required!" else "New Update Available!",
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                text = {
                    Text(
                        if (isMandatoryUpdate)
                            "This version has critical improvements. You must update to the latest version to continue using the app."
                        else
                            "A new version of Fix Pro is ready. Update now to get the latest features and security improvements.",
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val act = context.findActivity() as? MainActivity
                            act?.updateManager?.launchUpdateUrl(act, updateUrl)
                            if (!isMandatoryUpdate) showUpdateDialog = false
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                    ) {
                        Text("UPDATE NOW", fontWeight = FontWeight.Black)
                    }
                },
                dismissButton = if (!isMandatoryUpdate) {
                    {
                        TextButton(
                            onClick = { showUpdateDialog = false },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("LATER", color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold)
                        }
                    }
                } else null,
                shape = RoundedCornerShape(28.dp),
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    dismissOnBackPress = !isMandatoryUpdate,
                    dismissOnClickOutside = !isMandatoryUpdate
                ),
                modifier = Modifier.padding(24.dp)
            )
        }

        if (showHistoryUnlockDialog) {
            UnlockHistoryDialog(
                onDismiss = { showHistoryUnlockDialog = false },
                onWatchAd = {
                    showHistoryUnlockDialog = false
                    val act = context.findActivity()
                    if (act != null) {
                        AdManager.showRewarded(
                            activity = act,
                            onRewardEarned = {
                                val prefs = context.getSharedPreferences("surgical_uninstaller_prefs", Context.MODE_PRIVATE)
                                val unlockUntil = System.currentTimeMillis() + 24L * 60L * 60L * 1000L
                                prefs.edit().putLong("history_ad_unlock_until", unlockUntil).apply()
                                currentScreen = "history"
                            },
                            onAdClosedWithoutReward = {
                                Toast.makeText(context, "Watch the full ad to unlock History.", Toast.LENGTH_SHORT).show()
                            },
                            onAdUnavailable = {
                                Toast.makeText(context, "Ad not ready yet. Please try again in a moment.", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                },
                onGoPro = {
                    showHistoryUnlockDialog = false
                    paywallSource = "history"
                    showPaywall = true
                }
            )
        }

        if (showPaywall) {
            PaywallScreen(
                isDarkTheme = isDarkTheme,
                onDismiss = { showPaywall = false },
                onPurchaseSuccess = {
                    showPaywall = false
                    if (paywallSource == "history") currentScreen = "history"
                }
            )
        }
        if (showLargeScanPrompt) {
            AlertDialog(
                onDismissRequest = { viewModel.resumeScan(false) },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Info, contentDescription = "Scan Warning", tint = EmeraldGreen)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Large Library Scan", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
                    }
                },
                text = {
                    Text(
                        "You have a large storage library (>10,000 files). Scanning all files for duplicates and large sizes may take some time. Would you like to continue scanning all files or process the files scanned so far?",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                confirmButton = {
                    Button(
                        onClick = { viewModel.resumeScan(true) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Text("Continue Full Scan", fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.resumeScan(false) }) {
                        Text("Stop Here", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                containerColor = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp)
            )
        }
    }
}


@Composable
fun LoadingScreen() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(
                color = EmeraldGreen, 
                strokeWidth = 6.dp, 
                modifier = Modifier.size(64.dp),
                trackColor = LogoPurple.copy(alpha = 0.1f)
            )
            Spacer(modifier = Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.state_analyzing), fontWeight = FontWeight.Black, color = LogoPurple)
                Text(stringResource(R.string.state_system), fontWeight = FontWeight.Black, color = EmeraldGreen)
            }
        }
    }
}

@Composable
fun EmptyStateScreen(onRetry: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(painter = painterResource(id = R.drawable.ic_search_off), null, Modifier.size(80.dp), tint = EmeraldGreen.copy(alpha = 0.3f))
            Spacer(modifier = Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.state_no_apps), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, color = LogoPurple)
                Text(stringResource(R.string.state_found), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, color = EmeraldGreen)
            }
            Text(stringResource(R.string.state_scan_retry), textAlign = TextAlign.Center, color = Color.Gray)
            Spacer(modifier = Modifier.height(32.dp))
            Button(
                onClick = onRetry, 
                colors = ButtonDefaults.buttonColors(containerColor = LogoPurple),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text(stringResource(R.string.action_scan_again), color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UninstallerTopBar(
    title: String,
    isDarkTheme: Boolean,
    onThemeToggle: () -> Unit,
    onSettingsClick: () -> Unit,
    showSettings: Boolean,
    onRefresh: (() -> Unit)? = null,
    onShareApp: (() -> Unit)? = null,
    onSettingsNav: (() -> Unit)? = null,
    onHistory: (() -> Unit)? = null,
    isPremium: Boolean = false,
    onHomeClick: (() -> Unit)? = null
) {
    @OptIn(ExperimentalMaterial3Api::class)
    CenterAlignedTopAppBar(
        navigationIcon = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 4.dp)
            ) {
                    if (title == "HISTORY") {
                        if (onHomeClick != null) {
                            IconButton(onClick = onHomeClick) {
                                Icon(
                                    imageVector = Icons.Default.Home,
                                    contentDescription = "Home",
                                    tint = EmeraldGreen,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        if (onRefresh != null) {
                            IconButton(onClick = onRefresh) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = stringResource(R.string.content_refresh),
                                    tint = EmeraldGreen,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    } else {
                        if (onRefresh != null) {
                            IconButton(onClick = onRefresh) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = stringResource(R.string.content_refresh),
                                    tint = EmeraldGreen,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        if (onHistory != null) {
                            IconButton(onClick = onHistory) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_history),
                                        contentDescription = "History",
                                        tint = if (isPremium) EmeraldGreen else Color.Red,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    if (!isPremium) {
                                        Icon(
                                            imageVector = Icons.Default.Lock,
                                            contentDescription = "Locked",
                                            tint = Color.Red,
                                            modifier = Modifier.size(10.dp).align(Alignment.BottomEnd).offset(x = 2.dp, y = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                        if (onShareApp != null) {
                            IconButton(onClick = onShareApp) {
                                Icon(
                                    imageVector = Icons.Default.Share,
                                    contentDescription = stringResource(R.string.item_share),
                                    tint = EmeraldGreen,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        if (onSettingsNav != null) {
                            IconButton(onClick = onSettingsNav) {
                                Icon(
                                    imageVector = Icons.Default.Settings,
                                    contentDescription = "Settings",
                                    tint = EmeraldGreen,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }
        },
        title = {
            when (title) {
                "UNINSTALLER" -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("FIX ", fontSize = 17.sp, fontWeight = FontWeight.Black, color = LogoPurple, letterSpacing = 0.2.sp)
                        Text("PRO", fontSize = 17.sp, fontWeight = FontWeight.Black, color = EmeraldGreen, letterSpacing = 0.2.sp)
                    }
                }
                "SETTINGS" -> {
                    Text("SETTINGS", fontSize = 17.sp, fontWeight = FontWeight.Black, color = EmeraldGreen, letterSpacing = 0.2.sp)
                }
                "HISTORY" -> {
                    Text("HISTORY", fontSize = 17.sp, fontWeight = FontWeight.Black, color = EmeraldGreen, letterSpacing = 0.2.sp)
                }
                else -> {
                    Text(text = title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = LogoPurple, letterSpacing = 1.sp)
                }
            }
        },
        actions = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(end = 4.dp)
            ) {
                    if (title == "HISTORY") {
                        IconButton(onClick = onThemeToggle) {
                            Icon(
                                painter = painterResource(id = if (isDarkTheme) R.drawable.ic_light_mode else R.drawable.ic_dark_mode),
                                contentDescription = stringResource(R.string.content_toggle_theme),
                                tint = if (isDarkTheme) EmeraldGreen else LogoPurple,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        IconButton(onClick = onSettingsClick) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = "Settings",
                                tint = LogoPurple,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    } else {
                        IconButton(onClick = onThemeToggle) {
                            Icon(
                                painter = painterResource(id = if (isDarkTheme) R.drawable.ic_light_mode else R.drawable.ic_dark_mode),
                                contentDescription = stringResource(R.string.content_toggle_theme),
                                tint = if (isDarkTheme) EmeraldGreen else LogoPurple,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        IconButton(onClick = onSettingsClick) {
                            Icon(
                                imageVector = if (!showSettings) Icons.Default.Home else Icons.Default.Settings,
                                contentDescription = stringResource(R.string.content_navigate),
                                tint = LogoPurple,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
        },
        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = Color.Transparent)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
fun Context.findActivity(): Activity? {
    var context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    apps: List<AppInfo>,
    storage: StorageInfo,
    cachedIcons: Set<String>,
    isRefreshing: Boolean,
    sortBy: String,
    isAscending: Boolean,
    storageThreshold: Float,
    selectedPackages: Set<String>,
    onTogglePackage: (String) -> Unit,
    onSelectAllPackages: (Collection<String>) -> Unit,
    onClearSelection: () -> Unit,
    onSortChange: (String, Boolean) -> Unit,
    onUninstallRequest: (AppInfo, Boolean) -> Unit,
    onDeepCleanStart: () -> Unit,
    onExtract: (AppInfo) -> Unit,
    onRefreshButton: () -> Unit,
    onSwipeRefresh: () -> Unit,
    onBulkUninstall: (List<AppInfo>) -> Unit,
    isBulkAdUnlocked: Boolean,
    isPremium: Boolean = false
) {
    var searchQuery by remember { mutableStateOf("") }
    val pagerState = rememberPagerState(pageCount = { 2 })
    val coroutineScope = rememberCoroutineScope()
    val isRewardedReady by AdManager.isRewardedReadyFlow.collectAsState()
    val nativeAdsAllowed by AdManager.nativeAdsAllowed.collectAsState()
    val showNativeAds = !isPremium && nativeAdsAllowed
    var showUsageDisclosure by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(isPremium) {
        if (isPremium) AdManager.clearNativeAds()
    }

    var showSortMenu by remember { mutableStateOf(false) }

    val filteredApps = remember(searchQuery, apps, sortBy, isAscending) {
        val filtered = apps.filter { it.name.contains(searchQuery, ignoreCase = true) }
        val sorted = when (sortBy) {
            "Size" -> filtered.sortedBy { it.sizeBytes }
            "Date" -> filtered.sortedBy { it.installedDate }
            "Date (Used)" -> filtered.sortedBy { it.lastUsed }
            else -> filtered.sortedBy { it.name.lowercase() }
        }
        if (isAscending) sorted else sorted.reversed()
    }

    val userApps = remember(filteredApps) { filteredApps.filter { !it.isSystem } }
    val systemApps = remember(filteredApps) { filteredApps.filter { it.isSystem } }
    val selectedApps = remember(apps, selectedPackages) {
        apps.filter { !it.isSystem && selectedPackages.contains(it.packageName) }
    }

    var appActionToShow by remember { mutableStateOf<AppInfo?>(null) }
    val context = LocalContext.current

    val userListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val systemListState = androidx.compose.foundation.lazy.rememberLazyListState()

    LaunchedEffect(sortBy, isAscending, searchQuery) {
        userListState.scrollToItem(0)
        systemListState.scrollToItem(0)
    }

    var hasUsageAccess by remember { mutableStateOf(false) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        suspend fun checkUsage(): Boolean = withContext(Dispatchers.IO) {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName)
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName)
            }
            mode == MODE_ALLOWED
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                coroutineScope.launch { hasUsageAccess = checkUsage() }
            }
        }
        coroutineScope.launch { hasUsageAccess = checkUsage() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var bannerHeightPx by remember { mutableIntStateOf(0) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val bannerHeightDp = with(density) { bannerHeightPx.toDp() }

    Box(modifier = Modifier.fillMaxSize()) {
        // Reduce horizontal inset so app list rows span closer to screen edges
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
            // 1. Unified Search & Sort Row
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 36.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                androidx.compose.foundation.text.BasicTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 36.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f), RoundedCornerShape(8.dp)),
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Start
                    ),
                    decorationBox = { innerTextField ->
                        Row(
                            Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Search, null, tint = EmeraldGreen, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(5.dp))
                            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                if (searchQuery.isEmpty()) Text(stringResource(R.string.search_hint), fontSize = 14.sp, color = Color.Gray)
                                innerTextField()
                            }
                        }
                    }
                )

                Box(modifier = Modifier.size(36.dp)) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .background(EmeraldGreen.copy(alpha = 0.1f), RoundedCornerShape(8.dp))
                            .clickable { showSortMenu = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(painter = painterResource(id = R.drawable.ic_sort), null, tint = EmeraldGreen, modifier = Modifier.size(16.dp))
                    }

                    DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                        Text(stringResource(R.string.sort_by), modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        val sortOptions = listOf(
                            "Name" to stringResource(R.string.sort_name),
                            "Size" to stringResource(R.string.sort_size),
                            "Date" to stringResource(R.string.sort_date),
                            "Date (Used)" to stringResource(R.string.sort_date_used)
                        )
                        sortOptions.forEach { (key, label) ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                trailingIcon = { if (sortBy == key) Icon(Icons.Default.Check, null, Modifier.size(16.dp)) },
                                onClick = {
                                    if (key == "Date (Used)" && !hasUsageAccess) {
                                        showUsageDisclosure = true
                                    } else {
                                        onSortChange(key, isAscending)
                                    }
                                    showSortMenu = false
                                }
                            )
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
                        DropdownMenuItem(
                            text = { Text(if (isAscending) stringResource(R.string.sort_asc) else stringResource(R.string.sort_desc)) },
                            leadingIcon = { Icon(painter = painterResource(id = if (isAscending) R.drawable.ic_vertical_align_top else R.drawable.ic_vertical_align_bottom), null) },
                            onClick = { onSortChange(sortBy, !isAscending); showSortMenu = false }
                        )
                    }
                }
            }

            // 2. Storage Alert & Info Row Merged
            val isCritical = storage.percentUsed >= storageThreshold

            Spacer(modifier = Modifier.height(8.dp))

            val usedPercent = (storage.percentUsed * 100).toInt()
            val freePercent = 100 - usedPercent

            Surface(
                modifier = Modifier.fillMaxWidth().heightIn(min = 36.dp),
                color = if (isCritical) Color.Red.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f),
                shape = RoundedCornerShape(8.dp),
                border = if (isCritical) BorderStroke(1.dp, Color.Red.copy(alpha = 0.4f)) else null
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isCritical) {
                            Icon(Icons.Default.Warning, null, tint = Color.Red, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            text = if (isCritical) stringResource(R.string.storage_critical, storage.free, storage.total) else stringResource(R.string.storage_free, storage.free, storage.total),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isCritical) Color.Red else MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.width(5.dp))
                        Surface(
                            color = if (isCritical) Color.Red.copy(alpha = 0.15f) else EmeraldGreen.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                stringResource(R.string.storage_free_percent, freePercent),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Black,
                                color = if (isCritical) Color.Red else EmeraldGreen
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.apps_count, apps.size),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isCritical) Color.Red else EmeraldGreen
                    )
                }
            }

            // 3. Compact Tabs & Select All
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 36.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val userAppPackages = remember(userApps) { userApps.map { it.packageName } }
                val isAllSelected = selectedPackages.isNotEmpty() && userAppPackages.isNotEmpty() &&
                    userAppPackages.all { selectedPackages.contains(it) }

                if (pagerState.currentPage == 0) {
                    Checkbox(
                        checked = isAllSelected,
                        onCheckedChange = {
                            if (isAllSelected) {
                                onClearSelection()
                            } else {
                                onSelectAllPackages(userAppPackages)
                            }
                        },
                        colors = CheckboxDefaults.colors(checkedColor = EmeraldGreen, uncheckedColor = Color.Gray.copy(alpha = 0.5f)),
                        modifier = Modifier.size(32.dp).padding(end = 4.dp)
                    )
                } else {
                    Spacer(Modifier.width(32.dp))
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 36.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                        .padding(2.dp)
                ) {
                    val userCount = if (searchQuery.isEmpty()) apps.count { !it.isSystem } else userApps.size
                    val systemCount = if (searchQuery.isEmpty()) apps.count { it.isSystem } else systemApps.size

                    val userTabStr = stringResource(R.string.tab_user, userCount)
                    val systemTabStr = stringResource(R.string.tab_system, systemCount)

                    listOf(userTabStr, systemTabStr).forEachIndexed { index, title ->
                        val isSelected = pagerState.currentPage == index
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 32.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent)
                                .clickable {
                                    coroutineScope.launch { pagerState.animateScrollToPage(index) }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = title,
                                fontSize = 13.sp,
                                color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 4. Content Pager with Pull-to-Refresh
            val listBottomPadding = when {
                selectedApps.isNotEmpty() -> 112.dp
                isPremium -> 88.dp
                else -> (bannerHeightDp + 88.dp).coerceAtLeast(140.dp)
            }

            PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = { onSwipeRefresh() },
                modifier = Modifier.weight(1f)
            ) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                    key = { it }
                ) { page ->
                    val pageApps = if (page == 0) userApps else systemApps
                    LazyColumn(
                        state = if (page == 0) userListState else systemListState,
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        contentPadding = PaddingValues(bottom = listBottomPadding)
                    ) {
                        val chunks = pageApps.chunked(5)
                        chunks.forEachIndexed { chunkIndex, chunk ->
                            items(chunk, key = { it.packageName }) { app ->
                                val isSelected = !app.isSystem && selectedPackages.contains(app.packageName)
                                AppRow(
                                    app = app,
                                    isIconCached = cachedIcons.contains(app.packageName),
                                    isSelected = isSelected,
                                    onToggle = {
                                        if (!app.isSystem) onTogglePackage(app.packageName)
                                    },
                                    onMenuClick = { appActionToShow = app }
                                )
                            }
                            if (showNativeAds && chunk.size == 5) {
                                item(key = "native_ad_${page}_$chunkIndex") {
                                    NativeAdListRow(
                                        slotKey = "${page}_$chunkIndex",
                                        nextSlotKey = "${page}_${chunkIndex + 1}"
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. Storage Sweep Floating Button
        if (selectedApps.isEmpty()) {
            val fabBottomPadding = if (isPremium) 16.dp else (bannerHeightDp + 16.dp)

            SmallFloatingActionButton(
                onClick = onDeepCleanStart,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(bottom = fabBottomPadding, end = 16.dp),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = RoundedCornerShape(16.dp)
            ) {
                Row(modifier = Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painter = painterResource(id = R.drawable.ic_delete_forever), null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.action_surgical_clean), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }

            // 6. Banner Ad — always visible at absolute bottom when no bulk bar
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .onSizeChanged { size ->
                        bannerHeightPx = size.height
                    }
            ) {
                BannerAdView()
            }
        }

        // 7. Bulk Action Bar (At the absolute bottom)
        if (selectedApps.isNotEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                val userAppPackages = remember(userApps) { userApps.map { it.packageName } }
                val isAllSelected = userAppPackages.isNotEmpty() && userAppPackages.all { selectedPackages.contains(it) }
                val isAdUnlockedForSelection = isPremium || !isRewardedReady || isBulkAdUnlocked
                BulkActionBar(
                    count = selectedApps.size,
                    reclaimedSpace = formatSize(selectedApps.sumOf { it.sizeBytes }),
                    isAdUnlocked = isAdUnlockedForSelection,
                    showSelectAll = pagerState.currentPage == 0,
                    onUninstall = {
                        val appsToUninstall = selectedApps.toList()
                        val executeUninstall = {
                            if (appsToUninstall.size == 1) {
                                onUninstallRequest(appsToUninstall.first(), false)
                            } else {
                                onBulkUninstall(appsToUninstall)
                            }
                        }
                        if (!isPremium && AdManager.isRewardedReady() && !isBulkAdUnlocked) {
                            val act = context.findActivity()
                            if (act != null) {
                                AdManager.showRewarded(
                                    activity = act,
                                    onRewardEarned = { executeUninstall() },
                                    onAdClosedWithoutReward = {
                                        Toast.makeText(context, "Watch the full ad to unlock bulk uninstall.", Toast.LENGTH_SHORT).show()
                                    },
                                    onAdUnavailable = { executeUninstall() }
                                )
                            } else {
                                executeUninstall()
                            }
                        } else {
                            executeUninstall()
                        }
                    },
                    onSelectAll = {
                        if (isAllSelected) {
                            onClearSelection()
                        } else {
                            onSelectAllPackages(userAppPackages)
                        }
                    },
                    isAllSelected = isAllSelected
                )
            }
        }
    }

    if (showUsageDisclosure) {
        AlertDialog(
            onDismissRequest = { showUsageDisclosure = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = {
                Text(
                    text = stringResource(R.string.disclosure_usage_title),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.disclosure_usage_message),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showUsageDisclosure = false
                        AdManager.suppressNextAppOpenOnResume()
                        try {
                            context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                        } catch (_: ActivityNotFoundException) {
                            try {
                                context.startActivity(Intent(Settings.ACTION_SETTINGS))
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, "Unable to open settings", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Text(stringResource(R.string.disclosure_action_continue), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showUsageDisclosure = false }) {
                    Text(stringResource(R.string.action_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        )
    }

    // App Action Dialog
    appActionToShow?.let { app ->
        AppActionDialog(
            app = app,
            isIconCached = cachedIcons.contains(app.packageName),
            onDismiss = { appActionToShow = null },
            onUninstall = {
                onUninstallRequest(app, true)
                appActionToShow = null
            },
            onLaunch = {
                AdManager.suppressNextAppOpenOnResume()
                try {
                    val intent = context.packageManager.getLaunchIntentForPackage(app.packageName)
                    if (intent != null) {
                        context.startActivity(intent)
                    } else {
                        Toast.makeText(context, "App cannot be launched", Toast.LENGTH_SHORT).show()
                    }
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, "App cannot be launched", Toast.LENGTH_SHORT).show()
                }
                appActionToShow = null
            },
            onDetails = {
                AdManager.suppressNextAppOpenOnResume()
                try {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:${app.packageName}")
                    }
                    context.startActivity(intent)
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, "Unable to open app details", Toast.LENGTH_SHORT).show()
                }
                appActionToShow = null
            },
            onExtract = {
                onExtract(app)
                appActionToShow = null
            },
            onShare = {
                AdManager.suppressNextAppOpenOnResume()
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    val contextPackage = context.packageName
                    putExtra(Intent.EXTRA_TEXT, context.getString(R.string.share_specific_app, app.name, app.packageName, contextPackage))
                }
                try {
                    context.startActivity(Intent.createChooser(shareIntent, context.getString(R.string.action_share)))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, "No app available to share", Toast.LENGTH_SHORT).show()
                }
                appActionToShow = null
            }
        )
    }
}

@Composable
fun AppRow(app: AppInfo, isIconCached: Boolean, isSelected: Boolean, onToggle: () -> Unit, onMenuClick: () -> Unit) {
    val canUninstall = !app.isSystem
    val context = LocalContext.current
    
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(
                onClick = { if (canUninstall) onToggle() },
                onLongClick = onMenuClick
            ),
        color = if (isSelected) LogoPurple.copy(alpha = 0.12f) else Color.Transparent,
        shape = RoundedCornerShape(12.dp),
        border = if (isSelected) androidx.compose.foundation.BorderStroke(1.dp, EmeraldGreen.copy(alpha = 0.3f)) else null
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp).graphicsLayer(alpha = if (canUninstall) 1.0f else 0.5f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left Side: Checkbox
            if (canUninstall) {
                Checkbox(
                    checked = isSelected, 
                    onCheckedChange = { onToggle() }, 
                    colors = CheckboxDefaults.colors(checkedColor = EmeraldGreen),
                    modifier = Modifier.padding(end = 8.dp)
                )
            } else {
                Icon(
                    Icons.Default.Lock, 
                    "Protected", 
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f), 
                    modifier = Modifier.padding(end = 8.dp).size(20.dp)
                )
            }

            // App icon — shows placeholder until lazy icon loads
            val iconFile = remember(app.packageName) { File(context.cacheDir, "icons_cache/${app.packageName}.png") }

            if (isIconCached) {
                AsyncImage(
                    model = coil.request.ImageRequest.Builder(context)
                        .data(iconFile)
                        .crossfade(true)
                        .build(),
                    contentDescription = null,
                    modifier = Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop
                )
            } else {
                Box(
                    modifier = Modifier.size(44.dp).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(painter = painterResource(id = R.drawable.ic_android), null,
                        tint = EmeraldGreen.copy(alpha = 0.4f),
                        modifier = Modifier.size(26.dp))
                }
            }
            
            Spacer(modifier = Modifier.width(16.dp))
            
            Column(modifier = Modifier.weight(1f)) {
                Text(app.name, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        app.version, 
                        style = MaterialTheme.typography.bodySmall, 
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(" • ${app.size}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium)
                }
            }

            // Right Side: 3 Dots Menu (preserve >=48dp touch target)
            IconButton(onClick = onMenuClick) {
                Icon(Icons.Default.MoreVert, contentDescription = "App actions", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun AppActionDialog(
    app: AppInfo,
    isIconCached: Boolean,
    onDismiss: () -> Unit, 
    onUninstall: () -> Unit, 
    onLaunch: () -> Unit, 
    onDetails: () -> Unit,
    onExtract: () -> Unit,
    onShare: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close), color = Color.Gray, fontWeight = FontWeight.Black) }
        },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                val context = LocalContext.current
                val iconFile = remember(app.packageName) { File(context.cacheDir, "icons_cache/${app.packageName}.png") }

                Surface(
                    shape = CircleShape,
                    border = BorderStroke(2.dp, EmeraldGreen.copy(alpha = 0.5f)),
                    shadowElevation = 4.dp
                ) {
                    if (isIconCached) {
                        AsyncImage(
                            model = coil.request.ImageRequest.Builder(context)
                                .data(iconFile)
                                .crossfade(true)
                                .build(),
                            contentDescription = null,
                            modifier = Modifier.size(56.dp).padding(6.dp).clip(CircleShape),
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop
                        )
                    } else {
                        Box(
                            modifier = Modifier.size(56.dp).padding(6.dp).clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(painter = painterResource(id = R.drawable.ic_android), null,
                                tint = EmeraldGreen.copy(alpha = 0.4f),
                                modifier = Modifier.size(32.dp))
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(app.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(app.packageName, style = MaterialTheme.typography.labelSmall, color = LogoPurple.copy(alpha = 0.6f), textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                // 1. Surgical Action Buttons Row 1: UNINSTALL
                if (!app.isSystem) {
                    Button(
                        onClick = onUninstall,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Red.copy(alpha = 0.1f), contentColor = Color.Red),
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color.Red.copy(alpha = 0.2f))
                    ) {
                        Icon(Icons.Default.Delete, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.action_uninstall), fontSize = 12.sp, fontWeight = FontWeight.Black)
                    }
                    Spacer(Modifier.height(8.dp))
                }
                
                // 2. Split APK warning banner
                if (app.isSplitApk) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xFFFF8C00).copy(alpha = 0.1f),
                        shape = RoundedCornerShape(10.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFF8C00).copy(alpha = 0.4f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Info, null, tint = Color(0xFFFF8C00), modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(R.string.bundle_warning),
                                fontSize = 10.sp,
                                color = Color(0xFFFF8C00),
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                // 3. Surgical Action Buttons Row 2: LAUNCH & EXTRACT/BACKUP
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onLaunch,
                        modifier = Modifier.weight(1f).height(48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldGreen),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(painter = painterResource(id = R.drawable.ic_launch), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.action_launch), fontSize = 11.sp, fontWeight = FontWeight.Black)
                    }
                    Button(
                        onClick = onExtract,
                        modifier = Modifier.weight(1.2f).height(48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (app.isSplitApk) Color(0xFFFF8C00).copy(alpha = 0.1f) else LogoPurple.copy(alpha = 0.1f),
                            contentColor = if (app.isSplitApk) Color(0xFFFF8C00) else LogoPurple
                        ),
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (app.isSplitApk) Color(0xFFFF8C00).copy(alpha = 0.3f) else LogoPurple.copy(alpha = 0.2f)
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(painter = painterResource(id = if (app.isSplitApk) R.drawable.ic_folder_zip else R.drawable.ic_system_update), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (app.isSplitApk) stringResource(R.string.action_extract_apks) else stringResource(R.string.action_extract_apk),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Black,
                            maxLines = 1
                        )
                    }
                }
                
                Spacer(Modifier.height(8.dp))
                
                // 4. Row 3: SHARE & SETTINGS
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onShare,
                        modifier = Modifier.weight(1f).height(48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurface),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.action_share), fontSize = 11.sp, fontWeight = FontWeight.Black)
                    }
                    Button(
                        onClick = onDetails,
                        modifier = Modifier.weight(1f).height(48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurface),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Settings, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("SETTINGS", fontSize = 11.sp, fontWeight = FontWeight.Black)
                    }
                }

                Spacer(Modifier.height(16.dp))
                HorizontalDivider(modifier = Modifier.padding(horizontal = 8.dp), thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Spacer(Modifier.height(16.dp))

                // 5. Info Grid
                val sdf = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.getDefault())
                val installDate = sdf.format(java.util.Date(app.installedDate))
                val updateDate = sdf.format(java.util.Date(app.lastUpdated))
                val neverStr = stringResource(R.string.info_never)
                val lastUsedDate = if (app.lastUsed == 0L) neverStr else sdf.format(java.util.Date(app.lastUsed))
                val source = when {
                    app.installerStore == null -> stringResource(R.string.source_unknown)
                    app.installerStore.contains("vending") || app.installerStore.contains("play") -> stringResource(R.string.source_play)
                    app.installerStore.contains("amazon") -> stringResource(R.string.source_amazon)
                    else -> app.installerStore
                }
                
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    InfoBox(Modifier.weight(1f), stringResource(R.string.info_version), app.version, Icons.Default.Info)
                    InfoBox(Modifier.weight(1f), stringResource(R.string.info_size), app.size, painterResource(id = R.drawable.ic_sd_storage))
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    InfoBox(Modifier.weight(1f), stringResource(R.string.info_target), "API ${app.targetSdk}", Icons.Default.Info)
                    InfoBox(Modifier.weight(1f), stringResource(R.string.info_last_used), lastUsedDate, painterResource(id = R.drawable.ic_history))
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    InfoBox(Modifier.weight(1f), stringResource(R.string.info_installed), installDate, Icons.Default.Info)
                    InfoBox(Modifier.weight(1f), stringResource(R.string.info_updated), updateDate, Icons.Default.Refresh)
                }
                Spacer(Modifier.height(6.dp))
                InfoBox(Modifier.fillMaxWidth(), stringResource(R.string.info_source), source, Icons.AutoMirrored.Filled.List)
            }
        },
        shape = RoundedCornerShape(32.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(0.9f),
        properties = DialogProperties(usePlatformDefaultWidth = false)
    )
}

@Composable
fun InfoBox(modifier: Modifier, label: String, value: String, icon: ImageVector) {
    InfoBoxInternal(modifier = modifier, label = label, value = value, iconContent = {
        Icon(icon, null, Modifier.size(12.dp), tint = LogoPurple)
    })
}

@Composable
fun InfoBox(modifier: Modifier, label: String, value: String, painter: androidx.compose.ui.graphics.painter.Painter) {
    InfoBoxInternal(modifier = modifier, label = label, value = value, iconContent = {
        Icon(painter, null, Modifier.size(12.dp), tint = LogoPurple)
    })
}

@Composable
private fun InfoBoxInternal(modifier: Modifier, label: String, value: String, iconContent: @Composable () -> Unit) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                iconContent()
                Spacer(Modifier.width(4.dp))
                Text(label, fontSize = 9.sp, fontWeight = FontWeight.Black, color = Color.Gray)
            }
            Spacer(Modifier.height(2.dp))
            Text(value, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun ActionMenuItem(icon: ImageVector, label: String, color: Color, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 12.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Text(label, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun BulkActionBar(
    count: Int,
    reclaimedSpace: String,
    isAdUnlocked: Boolean,
    showSelectAll: Boolean = true,
    onUninstall: () -> Unit,
    onSelectAll: () -> Unit,
    isAllSelected: Boolean
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(24.dp),
        shadowElevation = 16.dp,
        border = BorderStroke(1.dp, if (isAdUnlocked) LogoPurple.copy(alpha = 0.2f) else EmeraldGreen.copy(alpha = 0.4f))
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (showSelectAll) {
                        Checkbox(checked = isAllSelected, onCheckedChange = { onSelectAll() }, colors = CheckboxDefaults.colors(checkedColor = EmeraldGreen))
                    }
                    Text(
                        text = stringResource(R.string.items_selected_count, count),
                        fontWeight = FontWeight.ExtraBold,
                        color = LogoPurple,
                        modifier = if (!showSelectAll) Modifier.padding(start = 12.dp) else Modifier
                    )
                }
                Text(
                    text = stringResource(R.string.reclaiming_space, reclaimedSpace),
                    style = MaterialTheme.typography.labelSmall,
                    color = EmeraldGreen,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 12.dp)
                )
            }

            val containerColor = if (isAdUnlocked) LogoPurple else MaterialTheme.colorScheme.primary
            val contentColor = if (isAdUnlocked) Color.White else MaterialTheme.colorScheme.onPrimary
            Button(
                onClick = onUninstall,
                colors = ButtonDefaults.buttonColors(containerColor = containerColor, contentColor = contentColor),
                shape = RoundedCornerShape(16.dp),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 4.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
            ) {
                if (!isAdUnlocked) {
                    Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Watch Ad\n& Uninstall", fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, lineHeight = 14.sp)
                } else {
                    Text(stringResource(R.string.action_uninstall), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun DeepCleanProgressScreen(progress: Float, currentTask: String) {
    // Animate progress smoothly between emitted values so the circle never jumps
    val animatedProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = androidx.compose.animation.core.tween(durationMillis = 350),
        label = "scanProgress"
    )
    val displayPercent = (animatedProgress * 100).toInt()

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row {
                Text("STORAGE ", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black, color = LogoPurple)
                Text("SWEEP", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black, color = EmeraldGreen)
            }
            Text(currentTask, color = Color.Gray, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 32.dp))

            Spacer(modifier = Modifier.height(64.dp))

            Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier.size(200.dp),
                    color = EmeraldGreen,
                    strokeWidth = 12.dp,
                    trackColor = LogoPurple.copy(alpha = 0.1f)
                )
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "$displayPercent%",
                        fontSize = 48.sp,
                        fontWeight = FontWeight.Black,
                        color = LogoPurple
                    )
                    Text("COMPLETE", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = EmeraldGreen, letterSpacing = 2.sp)
                }
            }

            Spacer(modifier = Modifier.height(48.dp))
            LinearProgressIndicator(
                progress = { animatedProgress },
                modifier = Modifier.fillMaxWidth(0.7f).height(6.dp).clip(RoundedCornerShape(3.dp)),
                color = EmeraldGreen,
                trackColor = LogoPurple.copy(alpha = 0.1f)
            )
            Spacer(modifier = Modifier.height(32.dp))
        }

        // Banner ad anchored to absolute bottom (Matching Home layout)
        Box(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            BannerAdView()
        }
    }
}

object ThumbnailCache {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Any>()
    fun get(key: String): Any? = cache[key]
    fun put(key: String, value: Any) {
        if (cache.size < 500) cache[key] = value
    }
    fun clear() = cache.clear()
}

val eyeIcon: ImageVector
    get() = ImageVector.Builder(
        name = "eye",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).path(
        fill = SolidColor(Color.White),
        strokeLineWidth = 0f
    ) {
        moveTo(12f, 4.5f)
        curveTo(7f, 4.5f, 2.73f, 7.61f, 1f, 12f)
        curveTo(2.73f, 16.39f, 7f, 19.5f, 12f, 19.5f)
        curveTo(17f, 19.5f, 21.27f, 16.39f, 23f, 12f)
        curveTo(21.27f, 7.61f, 17f, 4.5f, 12f, 4.5f)
        close()
        moveTo(12f, 17f)
        curveTo(9.24f, 17f, 7f, 14.76f, 7f, 12f)
        curveTo(7f, 9.24f, 9.24f, 7f, 12f, 7f)
        curveTo(14.76f, 7f, 17f, 9.24f, 17f, 12f)
        curveTo(17f, 14.76f, 14.76f, 17f, 12f, 17f)
        close()
        moveTo(12f, 9f)
        curveTo(10.34f, 9f, 9f, 10.34f, 9f, 12f)
        curveTo(9f, 13.66f, 10.34f, 15f, 12f, 15f)
        curveTo(13.66f, 15f, 15f, 13.66f, 15f, 12f)
        curveTo(15f, 10.34f, 13.66f, 9f, 12f, 9f)
        close()
    }.build()

private fun getMimeType(file: java.io.File): String {
    val extension = file.extension.lowercase()
    return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "*/*"
}

fun openFile(context: android.content.Context, file: java.io.File) {
    val uri = try {
        val authority = "${context.packageName}.provider"
        androidx.core.content.FileProvider.getUriForFile(context, authority, file)
    } catch (_: IllegalArgumentException) {
        Toast.makeText(context, "Unable to share this file path", Toast.LENGTH_SHORT).show()
        return
    }
    try {
        val mimeType = context.contentResolver.getType(uri) ?: getMimeType(file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Open file with"))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No application found to open this file", Toast.LENGTH_SHORT).show()
    }
}

@Composable
fun VideoThumbnail(file: java.io.File, modifier: Modifier = Modifier) {
    val cached = remember(file) { ThumbnailCache.get(file.absolutePath) as? android.graphics.Bitmap }
    var thumbnail by remember(file) { mutableStateOf(cached) }

    if (thumbnail == null) {
        LaunchedEffect(file) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        android.media.ThumbnailUtils.createVideoThumbnail(file, android.util.Size(128, 128), null)
                    } else {
                        @Suppress("DEPRECATION")
                        android.media.ThumbnailUtils.createVideoThumbnail(file.absolutePath, android.provider.MediaStore.Video.Thumbnails.MINI_KIND)
                    }
                } catch (e: java.lang.Exception) {
                    null
                }
            }?.let { bitmap ->
                ThumbnailCache.put(file.absolutePath, bitmap)
                thumbnail = bitmap
            }
        }
    }

    if (thumbnail != null) {
        androidx.compose.foundation.Image(
            bitmap = thumbnail!!.asImageBitmap(),
            contentDescription = null,
            modifier = modifier.fillMaxSize(),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop
        )
    } else {
        Icon(Icons.Default.PlayArrow, null, tint = EmeraldGreen)
    }
}

@Composable
fun ApkThumbnail(file: java.io.File, modifier: Modifier = Modifier) {
    val cached = remember(file) { ThumbnailCache.get(file.absolutePath) as? android.graphics.drawable.Drawable }
    var iconDrawable by remember(file) { mutableStateOf(cached) }
    val context = LocalContext.current

    if (iconDrawable == null) {
        LaunchedEffect(file) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    val pm = context.packageManager
                    val info = pm.getPackageArchiveInfo(file.absolutePath, 0)
                    val appInfo = info?.applicationInfo
                    if (appInfo != null) {
                        appInfo.sourceDir = file.absolutePath
                        appInfo.publicSourceDir = file.absolutePath
                        appInfo.loadIcon(pm)
                    } else null
                } catch (e: java.lang.Exception) {
                    null
                }
            }?.let { drawable ->
                ThumbnailCache.put(file.absolutePath, drawable)
                iconDrawable = drawable
            }
        }
    }

    if (iconDrawable != null) {
        AndroidView(
            factory = { ctx ->
                ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageDrawable(iconDrawable)
                }
            },
            update = { imageView ->
                imageView.setImageDrawable(iconDrawable)
            },
            modifier = modifier.fillMaxSize()
        )
    } else {
        Icon(Icons.Default.Settings, null, tint = EmeraldGreen)
    }
}

@Composable
fun AudioThumbnail(file: java.io.File, modifier: Modifier = Modifier) {
    val cached = remember(file) { ThumbnailCache.get(file.absolutePath) as? android.graphics.Bitmap }
    var artwork by remember(file) { mutableStateOf(cached) }

    if (artwork == null) {
        LaunchedEffect(file) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val retriever = android.media.MediaMetadataRetriever()
                try {
                    retriever.setDataSource(file.absolutePath)
                    val art = retriever.embeddedPicture
                    if (art != null) {
                        android.graphics.BitmapFactory.decodeByteArray(art, 0, art.size)
                    } else null
                } catch (_: Exception) {
                    null
                } finally {
                    try {
                        retriever.release()
                    } catch (_: Exception) {}
                }
            }?.let { bitmap ->
                ThumbnailCache.put(file.absolutePath, bitmap)
                artwork = bitmap
            }
        }
    }

    if (artwork != null) {
        androidx.compose.foundation.Image(
            bitmap = artwork!!.asImageBitmap(),
            contentDescription = null,
            modifier = modifier.fillMaxSize(),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop
        )
    } else {
        Icon(Icons.Default.PlayArrow, null, tint = EmeraldGreen)
    }
}

@Composable
fun FileThumbnail(file: java.io.File, modifier: Modifier = Modifier) {
    val extension = file.extension.lowercase()
    when {
        extension in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp") -> {
            AsyncImage(
                model = file,
                contentDescription = null,
                modifier = modifier.fillMaxSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop
            )
        }
        extension in setOf("mp4", "mkv", "avi", "3gp", "webm", "mov") -> {
            VideoThumbnail(file = file, modifier = modifier)
        }
        extension == "apk" -> {
            ApkThumbnail(file = file, modifier = modifier)
        }
        extension in setOf("mp3", "m4a", "wav", "ogg", "flac") -> {
            AudioThumbnail(file = file, modifier = modifier)
        }
        else -> {
            Icon(Icons.Default.Info, null, tint = EmeraldGreen)
        }
    }
}

@Composable
fun ShimmerBadge(text: String) {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val translateAnim by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1000f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer"
    )

    val brush = androidx.compose.ui.graphics.Brush.linearGradient(
        colors = listOf(
            Color(0xFFFFD700),
            Color(0xFFFFF8DC),
            Color(0xFFFFD700)
        ),
        start = androidx.compose.ui.geometry.Offset(translateAnim - 200f, 0f),
        end = androidx.compose.ui.geometry.Offset(translateAnim, 200f)
    )

    Box(
        modifier = Modifier
            .background(brush, shape = RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            color = Color.Black,
            fontSize = 9.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 0.5.sp,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
fun LockedFeatureOverlay(onUnlockClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.85f))
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = "Locked",
                tint = PremiumGold,
                modifier = Modifier.size(64.dp)
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Premium Feature",
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Unlock the File Shredder to scan and permanently delete duplicate or large files.",
                color = Color.LightGray,
                textAlign = TextAlign.Center,
                fontSize = 14.sp
            )
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = onUnlockClick,
                colors = ButtonDefaults.buttonColors(containerColor = PremiumGold),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.settings_premium_title),
                    color = Color.Black,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            }
        }
    }
}

@Composable
fun CacheTabContent(
    items: List<CacheItem>,
    onToggle: (java.io.File) -> Unit,
    onSelectAll: (Boolean) -> Unit
) {
    // Wrap in remember to avoid recomputing on every recomposition unrelated to items
    val allSelected by remember(items) { derivedStateOf { items.isNotEmpty() && items.all { it.isSelected } } }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Select Cache Folders", color = Color.Gray, fontSize = 14.sp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable { onSelectAll(!allSelected) }
            ) {
                Text(
                    text = if (allSelected) "Deselect All" else "Select All",
                    color = EmeraldGreen,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.width(8.dp))
                Checkbox(
                    checked = allSelected,
                    onCheckedChange = { onSelectAll(it) },
                    colors = CheckboxDefaults.colors(checkedColor = EmeraldGreen)
                )
            }
        }

        if (items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No cache files found", color = Color.Gray)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Key prevents full list rebuild on selection change
                items(items, key = { it.file.absolutePath }) { item ->
                    val size = item.size
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggle(item.file) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.file.name,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = item.file.absolutePath,
                                    color = Color.Gray,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = formatSize(size),
                                    color = EmeraldGreen,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Checkbox(
                                checked = item.isSelected,
                                onCheckedChange = { onToggle(item.file) },
                                colors = CheckboxDefaults.colors(checkedColor = EmeraldGreen)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DuplicatesTabContent(
    groups: List<DuplicateGroup>,
    onToggle: (java.io.File) -> Unit,
    onPreviewImage: (java.io.File) -> Unit,
    onSelectAll: (Boolean) -> Unit
) {
    // Wrap in remember+derivedStateOf to avoid recomputing on every recomposition
    val allSelected by remember(groups) {
        derivedStateOf {
            groups.isNotEmpty() && groups.all { group ->
                var groupAllSelected = true
                for (i in 1 until group.files.size) {
                    if (!group.files[i].isSelected) {
                        groupAllSelected = false
                        break
                    }
                }
                groupAllSelected
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Select Duplicates (Oldest Kept)", color = Color.Gray, fontSize = 14.sp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable { onSelectAll(!allSelected) }
            ) {
                Text(
                    text = if (allSelected) "Deselect All" else "Select All",
                    color = EmeraldGreen,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.width(8.dp))
                Checkbox(
                    checked = allSelected,
                    onCheckedChange = { onSelectAll(it) },
                    colors = CheckboxDefaults.colors(checkedColor = EmeraldGreen)
                )
            }
        }

        if (groups.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No duplicate files found", color = Color.Gray)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                groups.forEachIndexed { groupIndex, group ->
                    item(key = "header_$groupIndex") {
                        Text(
                            text = "Group ${groupIndex + 1} (Size: ${formatSize(group.fileSize)})",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }

                    items(group.files, key = { it.file.absolutePath }) { item ->
                        val isImage = item.file.extension.lowercase() in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")

                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onToggle(item.file) }
                                    .padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val context = LocalContext.current
                                Box(
                                    modifier = Modifier
                                        .size(50.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.Black.copy(alpha = 0.3f))
                                        .clickable {
                                            if (isImage) {
                                                onPreviewImage(item.file)
                                            } else {
                                                openFile(context, item.file)
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(modifier = Modifier.fillMaxSize()) {
                                        FileThumbnail(file = item.file)
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(2.dp)
                                                .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                                                .padding(3.dp)
                                        ) {
                                            Icon(
                                                imageVector = eyeIcon,
                                                contentDescription = "Preview Available",
                                                tint = Color.White,
                                                modifier = Modifier.size(10.dp)
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.file.name,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = item.file.parentFile?.name ?: "",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontSize = 11.sp,
                                        maxLines = 1
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    val isOldest = group.files.firstOrNull()?.file == item.file
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(item.lastModified)),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontSize = 10.sp
                                        )
                                        if (isOldest) {
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Box(
                                                modifier = Modifier
                                                    .background(EmeraldGreen.copy(alpha = 0.2f), RoundedCornerShape(4.dp))
                                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                                            ) {
                                                Text("KEEP", color = EmeraldGreen, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }

                                Checkbox(
                                    checked = item.isSelected,
                                    onCheckedChange = { onToggle(item.file) },
                                    colors = CheckboxDefaults.colors(checkedColor = EmeraldGreen)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun LargeFilesTabContent(
    items: List<LargeFileItem>,
    currentThreshold: Long,
    onThresholdChange: (Long) -> Unit,
    onToggle: (java.io.File) -> Unit,
    onSelectAll: (Boolean) -> Unit,
    onPreviewImage: (java.io.File) -> Unit
) {
    var sortBy by remember { mutableStateOf("Size") }
    var isAscending by remember { mutableStateOf(false) }

    // Use pre-cached .size instead of file.length() to avoid disk I/O on the main thread
    val visibleItems = remember(items, currentThreshold, sortBy, isAscending) {
        val filtered = items.filter { it.size >= currentThreshold }
        when (sortBy) {
            "Size" -> if (isAscending) filtered.sortedBy { it.size } else filtered.sortedByDescending { it.size }
            "Date" -> if (isAscending) filtered.sortedBy { it.lastModified } else filtered.sortedByDescending { it.lastModified }
            else -> if (isAscending) filtered.sortedBy { it.file.name.lowercase() } else filtered.sortedByDescending { it.file.name.lowercase() }
        }
    }
    // Wrap in remember+derivedStateOf to avoid recomputing on every recomposition
    val allSelected by remember(visibleItems) { derivedStateOf { visibleItems.isNotEmpty() && visibleItems.all { it.isSelected } } }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            var expanded by remember { mutableStateOf(false) }
            val thresholds = listOf(
                10L to ">= 10MB",
                20L to ">= 20MB",
                30L to ">= 30MB",
                40L to ">= 40MB",
                50L to ">= 50MB",
                100L to ">= 100MB"
            )
            val currentLabel = thresholds.firstOrNull { it.first * 1024 * 1024 == currentThreshold }?.second ?: ">= 50MB"

            Box {
                Row(
                    modifier = Modifier
                        .clickable { expanded = true }
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(currentLabel, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurface)
                }
                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    modifier = Modifier.background(MaterialTheme.colorScheme.surface)
                ) {
                    thresholds.forEach { (mb, label) ->
                        DropdownMenuItem(
                            text = { Text(label, color = MaterialTheme.colorScheme.onSurface) },
                            onClick = {
                                onThresholdChange(mb * 1024 * 1024)
                                expanded = false
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            var sortMenuExpanded by remember { mutableStateOf(false) }
            val sortOptions = listOf("Size", "Date", "Name")
            val sortLabel = when (sortBy) {
                "Size" -> if (isAscending) "Size ↑" else "Size ↓"
                "Date" -> if (isAscending) "Oldest" else "Newest"
                else -> if (isAscending) "Name A-Z" else "Name Z-A"
            }

            Box {
                Row(
                    modifier = Modifier
                        .clickable { sortMenuExpanded = true }
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(sortLabel, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurface)
                }
                DropdownMenu(
                    expanded = sortMenuExpanded,
                    onDismissRequest = { sortMenuExpanded = false },
                    modifier = Modifier.background(MaterialTheme.colorScheme.surface)
                ) {
                    sortOptions.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option, color = MaterialTheme.colorScheme.onSurface) },
                            onClick = {
                                if (sortBy == option) {
                                    isAscending = !isAscending
                                } else {
                                    sortBy = option
                                    isAscending = if (option == "Name") true else false
                                }
                                sortMenuExpanded = false
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable { onSelectAll(!allSelected) }
            ) {
                Text(
                    text = if (allSelected) "Deselect All" else "Select All",
                    color = EmeraldGreen,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.width(8.dp))
                Checkbox(
                    checked = allSelected,
                    onCheckedChange = { onSelectAll(it) },
                    colors = CheckboxDefaults.colors(checkedColor = EmeraldGreen)
                )
            }
        }

        if (visibleItems.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No large files found", color = Color.Gray)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(visibleItems, key = { it.file.absolutePath }) { item ->
                    val isImage = item.file.extension.lowercase() in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")

                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggle(item.file) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val context = LocalContext.current
                            Box(
                                modifier = Modifier
                                    .size(50.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.Black.copy(alpha = 0.3f))
                                    .clickable {
                                        if (isImage) {
                                            onPreviewImage(item.file)
                                        } else {
                                            openFile(context, item.file)
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(modifier = Modifier.fillMaxSize()) {
                                    FileThumbnail(file = item.file)
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(2.dp)
                                            .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                                            .padding(3.dp)
                                    ) {
                                        Icon(
                                            imageVector = eyeIcon,
                                            contentDescription = "Preview Available",
                                            tint = Color.White,
                                            modifier = Modifier.size(10.dp)
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.file.name,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = item.file.absolutePath,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    // Use pre-cached size instead of file.length() disk I/O
                                    text = formatSize(item.size),
                                    color = EmeraldGreen,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Checkbox(
                                checked = item.isSelected,
                                onCheckedChange = { onToggle(item.file) },
                                colors = CheckboxDefaults.colors(checkedColor = EmeraldGreen)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ImagePreviewDialog(file: java.io.File, onDismiss: () -> Unit) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            var scale by remember { mutableStateOf(1f) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            var containerWidth by remember { mutableIntStateOf(0) }
            var containerHeight by remember { mutableIntStateOf(0) }
            val state = rememberTransformableState { zoomChange, offsetChange, _ ->
                scale = (scale * zoomChange).coerceIn(1f, 5f)
                val maxX = ((scale - 1f) * containerWidth) / 2f
                val maxY = ((scale - 1f) * containerHeight) / 2f
                offset = Offset(
                    x = (offset.x + offsetChange.x).coerceIn(-maxX, maxX),
                    y = (offset.y + offsetChange.y).coerceIn(-maxY, maxY)
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged {
                        containerWidth = it.width
                        containerHeight = it.height
                    }
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y
                    )
                    .transformable(state = state),
                contentAlignment = Alignment.Center
            ) {
                AsyncImage(
                    model = file,
                    contentDescription = null,
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit
                )
            }

            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
                    .background(Color.Black.copy(alpha = 0.5f), CircleShape)
            ) {
                Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
            }
        }
    }
}

@Composable
fun ShredConfirmDialog(
    cacheBytes: Long,
    dupsBytes: Long,
    largeBytes: Long,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Warning, contentDescription = "Warning", tint = Color.Red)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Confirm Permanent Shred", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "You are about to permanently shred the selected files. This action CANNOT be undone. The files will be completely deleted.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text("Breakdown:", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                if (cacheBytes > 0) {
                    Text("• Cache Folders: ${formatSize(cacheBytes)}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                }
                if (dupsBytes > 0) {
                    Text("• Duplicate Files: ${formatSize(dupsBytes)}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                }
                if (largeBytes > 0) {
                    Text("• Large Files: ${formatSize(largeBytes)}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = Color.Red, contentColor = Color.White)
            ) {
                Text("SHRED FOREVER", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("CANCEL", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp)
    )
}

@Composable
fun ShredderScreen(
    result: ShredderResult,
    viewModel: AppViewModel,
    isPremium: Boolean,
    onClean: () -> Unit,
    onCancel: () -> Unit,
    onShowPaywall: () -> Unit
) {
    LaunchedEffect(Unit) {
        if (!isPremium && !AdManager.isRewardedReady()) {
            AdManager.loadRewarded()
        }
    }

    val dupsFree by FeatureFlags.shredderDuplicatesFree.collectAsState()
    val largeFree by FeatureFlags.shredderLargeFilesFree.collectAsState()
    val isShredRewardedAdEnabled by FeatureFlags.shredRewardedAdEnabled.collectAsState()
    val isRewardedReady by AdManager.isRewardedReadyFlow.collectAsState()
    val largeFileThreshold by viewModel.largeFileThreshold.collectAsState()

    val isDupsLocked = !isPremium && !dupsFree
    val isLargeLocked = !isPremium && !largeFree
    val requireRewardedAd = !isPremium && isShredRewardedAdEnabled && isRewardedReady
    val context = LocalContext.current

    var selectedTab by remember { mutableStateOf(0) }
    var showConfirmDialog by remember { mutableStateOf(false) }
    var previewFile by remember { mutableStateOf<File?>(null) }

    // Use remember + derivedStateOf to avoid recomputing sizes on every recomposition.
    // Exclude Pro-locked categories (APP-5).
    val selectedCacheSize by remember(result.cacheItems) {
        derivedStateOf { result.cacheItems.filter { it.isSelected }.sumOf { it.size } }
    }
    val selectedDupsSize by remember(result.duplicateGroups, isDupsLocked) {
        derivedStateOf {
            if (isDupsLocked) 0L
            else result.duplicateGroups.sumOf { group -> group.files.filter { it.isSelected }.sumOf { it.size } }
        }
    }
    val selectedLargeSize by remember(result.largeFiles, largeFileThreshold, isLargeLocked) {
        derivedStateOf {
            if (isLargeLocked) 0L
            else result.largeFiles.filter { it.size >= largeFileThreshold && it.isSelected }.sumOf { it.size }
        }
    }
    val totalSelectedSize by remember(selectedCacheSize, selectedDupsSize, selectedLargeSize) {
        derivedStateOf { selectedCacheSize + selectedDupsSize + selectedLargeSize }
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Start
            ) {
                IconButton(onClick = onCancel) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = MaterialTheme.colorScheme.onBackground)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "File Shredder",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                val showFreeBadge = !isPremium && (dupsFree || largeFree)
                if (showFreeBadge) {
                    Spacer(modifier = Modifier.width(8.dp))
                    ShimmerBadge("LIMITED TIME FREE")
                }
            }

            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                indicator = { tabPositions ->
                    with(TabRowDefaults) {
                        TabRowDefaults.SecondaryIndicator(
                            Modifier.tabIndicatorOffset(tabPositions[selectedTab]),
                            color = EmeraldGreen
                        )
                    }
                }
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = {
                        // Pre-compute tab label sizes once per result change using remember
                        val cacheTotal = remember(result.cacheItems) { result.cacheItems.sumOf { it.size } }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Cache", fontWeight = FontWeight.Bold)
                            Text(formatSize(cacheTotal), fontSize = 10.sp, color = Color.Gray)
                        }
                    }
                )

                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = {
                        // Use pre-cached fileSize from DuplicateGroup to avoid disk I/O
                        val dupsTotal = remember(result.duplicateGroups) {
                            result.duplicateGroups.sumOf { group -> group.fileSize * group.files.size }
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Duplicates", fontWeight = FontWeight.Bold)
                                if (isDupsLocked) {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Icon(Icons.Default.Lock, contentDescription = "Locked", tint = PremiumGold, modifier = Modifier.size(12.dp))
                                }
                            }
                            Text(formatSize(dupsTotal), fontSize = 10.sp, color = Color.Gray)
                        }
                    }
                )

                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = {
                        // Use pre-cached size to avoid disk I/O
                        val largeTotal = remember(result.largeFiles, largeFileThreshold) {
                            result.largeFiles.filter { it.size >= largeFileThreshold }.sumOf { it.size }
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Large Files", fontWeight = FontWeight.Bold)
                                if (isLargeLocked) {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Icon(Icons.Default.Lock, contentDescription = "Locked", tint = PremiumGold, modifier = Modifier.size(12.dp))
                                }
                            }
                            Text(formatSize(largeTotal), fontSize = 10.sp, color = Color.Gray)
                        }
                    }
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                when (selectedTab) {
                    0 -> {
                        CacheTabContent(
                            items = result.cacheItems,
                            onToggle = { viewModel.toggleCacheItem(it) },
                            onSelectAll = { select -> viewModel.selectAllCache(select) }
                        )
                    }
                    1 -> {
                        if (isDupsLocked) {
                            LockedFeatureOverlay(onUnlockClick = onShowPaywall)
                        } else {
                            DuplicatesTabContent(
                                groups = result.duplicateGroups,
                                onToggle = { viewModel.toggleDuplicateFile(it) },
                                onPreviewImage = { previewFile = it },
                                  onSelectAll = { select -> viewModel.selectAllDuplicates(select) }
                            )
                        }
                    }
                    2 -> {
                        if (isLargeLocked) {
                            LockedFeatureOverlay(onUnlockClick = onShowPaywall)
                        } else {
                            LargeFilesTabContent(
                                items = result.largeFiles,
                                currentThreshold = largeFileThreshold,
                                onThresholdChange = { viewModel.setLargeFileThreshold(it) },
                                onToggle = { viewModel.toggleLargeFile(it) },
                                onSelectAll = { select -> viewModel.selectAllLargeFiles(select) },
                                onPreviewImage = { previewFile = it }
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Button(
                    onClick = {
                        if (totalSelectedSize > 0) {
                            if (requireRewardedAd) {
                                val act = context.findActivity()
                                if (act != null && AdManager.isRewardedReady()) {
                                    AdManager.showRewarded(
                                        activity = act,
                                        onRewardEarned = {
                                            showConfirmDialog = true
                                        },
                                        onAdClosedWithoutReward = {
                                            Toast.makeText(context, "Watch the full ad to shred files.", Toast.LENGTH_SHORT).show()
                                        },
                                        onAdUnavailable = {
                                            AdManager.loadRewarded()
                                            showConfirmDialog = true
                                        }
                                    )
                                } else {
                                    AdManager.loadRewarded()
                                    showConfirmDialog = true
                                }
                            } else {
                                if (!isPremium) {
                                    AdManager.loadRewarded()
                                }
                                showConfirmDialog = true
                            }
                        }
                    },
                    enabled = totalSelectedSize > 0,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        disabledContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.3f),
                        disabledContentColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.6f)
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (requireRewardedAd) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Watch Ad to SHRED ${formatSize(totalSelectedSize)}",
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp
                        )
                    } else {
                        Text(
                            text = "SHRED ${formatSize(totalSelectedSize)}",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Text("DISCARD", color = Color.Gray, fontWeight = FontWeight.Bold)
                }
                Spacer(modifier = Modifier.height(8.dp))
                BannerAdView()
            }
        }

        previewFile?.let { file ->
            ImagePreviewDialog(file = file, onDismiss = { previewFile = null })
        }

        if (showConfirmDialog) {
            ShredConfirmDialog(
                cacheBytes = selectedCacheSize,
                dupsBytes = selectedDupsSize,
                largeBytes = selectedLargeSize,
                onConfirm = {
                    showConfirmDialog = false
                    onClean()
                },
                onDismiss = { showConfirmDialog = false }
            )
        }
    }
}

// ─── Reusable Banner Ad Composable ──────────────────────────────────────────
@Composable
fun BannerAdView() {
    val isPremium by BillingManager.isPremium.collectAsState()
    val canRequestAds by AdManager.canRequestAds.collectAsState()
    val bannerAdsAllowed by AdManager.bannerAdsAllowed.collectAsState()
    if (isPremium || !canRequestAds || !bannerAdsAllowed) return

    var isAdLoaded by remember { mutableStateOf(false) }
    val context = LocalContext.current

    val adView = remember {
        AdManager.createAdaptiveBanner(
            context,
            onLoaded = { isAdLoaded = true },
            onFailed = { isAdLoaded = false }
        )
    } ?: return

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(adView, lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> adView.pause()
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> adView.resume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            AdManager.destroyBanner(adView)
        }
    }

    if (!isAdLoaded) {
        // Reserve standard anchored banner slot height to prevent layout shift when loaded
        Box(modifier = Modifier.height(50.dp).fillMaxWidth())
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentHeight(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight(),
            factory = { _ -> adView }
        )
    }
}

// ─── Policy-Compliant Native Advanced Ad Row (matches AppRow list size) ─────
@Composable
fun NativeAdListRow(
    slotKey: String,
    nextSlotKey: String? = null
) {
    val isPremium by BillingManager.isPremium.collectAsState()
    val isMobileAdsReady by AdManager.isMobileAdsReady.collectAsState()
    val nativeAdsAllowed by AdManager.nativeAdsAllowed.collectAsState()
    val canRequestAds by AdManager.canRequestAds.collectAsState()

    if (isPremium || !nativeAdsAllowed || !canRequestAds) return

    var nativeAd by remember(slotKey) { mutableStateOf<NativeAd?>(null) }
    var boundAdView by remember(slotKey) { mutableStateOf<NativeAdView?>(null) }

    DisposableEffect(slotKey) {
        onDispose {
            AdManager.releaseNativeAd(slotKey)
            boundAdView?.destroy()
            boundAdView = null
        }
    }

    LaunchedEffect(slotKey, isMobileAdsReady, nativeAdsAllowed, canRequestAds, isPremium) {
        if (!isPremium && nativeAdsAllowed && canRequestAds && isMobileAdsReady) {
            AdManager.acquireNativeAd(slotKey) { loaded ->
                nativeAd = loaded
                if (loaded != null && nextSlotKey != null) {
                    AdManager.preloadNativeAd(nextSlotKey)
                }
            }
        } else {
            nativeAd = null
        }
    }

    val ad = nativeAd ?: return

    val surfaceArgb = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f).toArgb()
    val strokeArgb = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f).toArgb()
    val headlineArgb = MaterialTheme.colorScheme.onSurface.toArgb()
    val bodyArgb = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val primaryArgb = MaterialTheme.colorScheme.primary.toArgb()
    val onPrimaryArgb = MaterialTheme.colorScheme.onPrimary.toArgb()
    val attributionBgArgb = Color(0xFFF59E0B).toArgb()

    AndroidView(
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentHeight(),
        factory = { ctx ->
            val adView = LayoutInflater.from(ctx).inflate(
                R.layout.native_ad_list_row,
                android.widget.FrameLayout(ctx),
                false
            ) as NativeAdView
            adView.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            val iconView = adView.findViewById<ImageView>(R.id.ad_app_icon)
            iconView.clipToOutline = true
            iconView.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    if (view.width > 0 && view.height > 0) {
                        val radius = 10f * view.resources.displayMetrics.density
                        outline.setRoundRect(0, 0, view.width, view.height, radius)
                    }
                }
            }
            boundAdView = adView
            adView
        },
        update = { adView ->
            val density = adView.resources.displayMetrics.density

            val cardContainer = adView.findViewById<LinearLayout>(R.id.ad_card_container)
            cardContainer.background = GradientDrawable().apply {
                cornerRadius = 12f * density
                setColor(surfaceArgb)
                setStroke((1f * density).toInt().coerceAtLeast(1), strokeArgb)
            }

            val attributionView = adView.findViewById<TextView>(R.id.ad_attribution)
            attributionView.background = GradientDrawable().apply {
                cornerRadius = 4f * density
                setColor(attributionBgArgb)
            }
            attributionView.setTextColor(android.graphics.Color.BLACK)

            val headlineView = adView.findViewById<TextView>(R.id.ad_headline)
            headlineView.setTextColor(headlineArgb)

            val bodyView = adView.findViewById<TextView>(R.id.ad_body)
            bodyView.setTextColor(bodyArgb)

            val ctaView = adView.findViewById<TextView>(R.id.ad_call_to_action)
            ctaView.background = GradientDrawable().apply {
                cornerRadius = 8f * density
                setColor(primaryArgb)
            }
            ctaView.setTextColor(onPrimaryArgb)

            if (adView.tag !== ad) {
                val iconView = adView.findViewById<ImageView>(R.id.ad_app_icon)
                val adChoicesView = adView.findViewById<AdChoicesView>(R.id.ad_choices)

                headlineView.text = ad.headline ?: ""
                adView.headlineView = headlineView

                val bodyText = ad.body
                if (!bodyText.isNullOrBlank()) {
                    bodyView.text = bodyText
                    bodyView.visibility = View.VISIBLE
                    adView.bodyView = bodyView
                } else {
                    bodyView.visibility = View.GONE
                    adView.bodyView = null
                }

                val iconDrawable = ad.icon?.drawable
                if (iconDrawable != null) {
                    iconView.setImageDrawable(iconDrawable)
                    iconView.visibility = View.VISIBLE
                    adView.iconView = iconView
                } else {
                    iconView.visibility = View.GONE
                    adView.iconView = null
                }

                if (!ad.callToAction.isNullOrBlank()) {
                    ctaView.text = ad.callToAction
                    ctaView.visibility = View.VISIBLE
                    adView.callToActionView = ctaView
                } else {
                    ctaView.visibility = View.GONE
                    adView.callToActionView = null
                }

                adView.adChoicesView = adChoicesView
                adView.setNativeAd(ad)
                adView.tag = ad
                adView.requestLayout()
                adView.invalidate()
            }
        }
    )
}

@Composable
fun CleanFinishedScreen(onDone: () -> Unit) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    Box(modifier = Modifier.fillMaxSize()) {
        if (isLandscape) {
            // ── LANDSCAPE COMPACT LAYOUT ──────────────────────────────────────────
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                Column(
                    modifier = Modifier.weight(0.35f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Surface(shape = CircleShape, color = EmeraldGreen.copy(alpha = 0.1f), modifier = Modifier.size(80.dp)) {
                        Icon(Icons.Default.CheckCircle, null, Modifier.padding(16.dp), tint = LogoPurple)
                    }
                }
                Column(
                    modifier = Modifier.weight(0.65f),
                    verticalArrangement = Arrangement.Center
                ) {
                    Row {
                        Text(stringResource(R.string.title_surgery), fontSize = 24.sp, fontWeight = FontWeight.Black, color = LogoPurple)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.status_complete), fontSize = 24.sp, fontWeight = FontWeight.Black, color = EmeraldGreen)
                    }
                    Text(stringResource(R.string.device_optimized), color = Color.Gray, style = MaterialTheme.typography.bodySmall)

                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = onDone,
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = LogoPurple, contentColor = Color.White),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Text(stringResource(R.string.action_done), fontWeight = FontWeight.Black, fontSize = 16.sp)
                    }
                }
            }
        } else {
            // ── PORTRAIT LAYOUT (Scrollable so small screens never clip) ──────────
            Column(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier.padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Surface(shape = CircleShape, color = EmeraldGreen.copy(alpha = 0.1f), modifier = Modifier.size(140.dp)) {
                            Icon(Icons.Default.CheckCircle, null, Modifier.padding(28.dp), tint = LogoPurple)
                        }
                        Spacer(modifier = Modifier.height(32.dp))
                        Row {
                            Text(stringResource(R.string.title_surgery), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black, color = LogoPurple)
                            Text(stringResource(R.string.status_complete), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black, color = EmeraldGreen)
                        }
                        Text(stringResource(R.string.device_optimized), textAlign = TextAlign.Center, color = Color.Gray, fontWeight = FontWeight.Medium)

                        Spacer(modifier = Modifier.height(48.dp))
                        Button(
                            onClick = onDone,
                            modifier = Modifier.fillMaxWidth().height(60.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = LogoPurple, contentColor = Color.White),
                            shape = RoundedCornerShape(20.dp),
                            elevation = ButtonDefaults.buttonElevation(defaultElevation = 6.dp)
                        ) {
                            Text(stringResource(R.string.action_done), fontWeight = FontWeight.Black, fontSize = 18.sp, letterSpacing = 2.sp)
                        }
                    }
                }

                BannerAdView()
            }
        }
    }
}

@Composable
fun SettingsScreen(
    viewModel: AppViewModel,
    ratingManager: RatingManager,
    onShowPaywall: () -> Unit
) {
    val isPremium by BillingManager.isPremium.collectAsState()
    val activeSubSku by BillingManager.activeSubscriptionProductId.collectAsState()
    val isRestoring by BillingManager.isRestoring.collectAsState()
    val restoreResult by BillingManager.restoreResult.collectAsState()
    val privacyOptionsRequired by AdManager.privacyOptionsRequired.collectAsState()
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val scanOnLaunch by viewModel.scanOnLaunch.collectAsState()
    val storageThreshold by viewModel.storageThreshold.collectAsState()
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)

    var showUsageDisclosure by rememberSaveable { mutableStateOf(false) }
    var showStorageDisclosure by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(restoreResult) {
        restoreResult?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            BillingManager.clearRestoreResult()
        }
    }

    fun checkNotifAccess() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    } else true

    var hasUsageAccess by remember { mutableStateOf(false) }
    var hasFileAccess by remember { mutableStateOf(viewModel.hasAllFilesAccess()) }
    var hasNotificationAccess by remember { mutableStateOf(checkNotifAccess()) }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        fun refreshPermissions() {
            coroutineScope.launch {
                hasUsageAccess = withContext(Dispatchers.IO) { viewModel.hasUsageAccess() }
                hasFileAccess = viewModel.hasAllFilesAccess()
                hasNotificationAccess = checkNotifAccess()
            }
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                refreshPermissions()
            }
        }
        refreshPermissions()
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var bannerHeightPx by remember { mutableIntStateOf(0) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val bannerHeightDp = with(density) { bannerHeightPx.toDp() }
    val bottomPadding = if (isPremium) 32.dp else (bannerHeightDp + 32.dp).coerceAtLeast(96.dp)

    fun openExternalUrl(url: String) {
        AdManager.suppressNextAppOpenOnResume()
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "No browser available", Toast.LENGTH_SHORT).show()
        }
    }

    fun openAppNotificationSettings() {
        AdManager.suppressNextAppOpenOnResume()
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "Unable to open notification settings", Toast.LENGTH_SHORT).show()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 16.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                shape = RoundedCornerShape(24.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, EmeraldGreen.copy(alpha = 0.2f))
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)
                    ) {
                        // Dummy Spacer to keep circle centered
                        Spacer(modifier = Modifier.width(60.dp)) 

                        // The Circle
                        Surface(
                            shape = CircleShape, 
                            color = Color.White.copy(alpha = 0.05f), 
                            modifier = Modifier.size(96.dp)
                        ) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                coil.compose.AsyncImage(
                                    model = R.mipmap.ic_launcher_foreground,
                                    contentDescription = null,
                                    modifier = Modifier.align(Alignment.Center).requiredSize(116.dp)
                                )
                            }
                        }
                        
                        // Floating Badge on Right
                        Surface(
                            modifier = Modifier.offset(x = (-8).dp), // Slight overlap for appeal
                            color = if (isPremium) PremiumGold else EmeraldGreen.copy(alpha = 0.1f),
                            shape = CircleShape,
                            border = BorderStroke(2.dp, MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isPremium) {
                                    Icon(Icons.Default.Star, null, tint = Color.Black, modifier = Modifier.size(10.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                }
                                Text(
                                    text = if (isPremium) stringResource(R.string.status_pro) else stringResource(R.string.status_free),
                                    color = if (isPremium) Color.Black else EmeraldGreen,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Black
                                )
                            }
                        }
                    }
                    Row {
                        Text("FIX ", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = LogoPurple)
                        Text("PRO", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = EmeraldGreen)
                    }
                    
                    Spacer(modifier = Modifier.height(4.dp))
                    

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(stringResource(R.string.subtitle_precision), fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("${stringResource(R.string.info_version)} ${viewModel.appVersionName} • Zee Tech", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                }
            }
        }

        item {
            if (!isPremium) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onShowPaywall() },
                    color = PremiumCardBg,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, PremiumGold.copy(alpha = 0.25f))
                ) {
                    Row(
                        modifier = Modifier.padding(18.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            modifier = Modifier.size(40.dp),
                            shape = CircleShape,
                            color = PremiumGold.copy(alpha = 0.15f)
                        ) {
                            Icon(
                                Icons.Default.Star,
                                null,
                                tint = PremiumGold,
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_premium_title), fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color.White)
                            Text(stringResource(R.string.settings_premium_desc), fontSize = 12.sp, color = Color.Gray)
                        }
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            null,
                            tint = Color.Gray,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            } else {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = EmeraldGreen.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, EmeraldGreen.copy(alpha = 0.35f))
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                modifier = Modifier.size(40.dp),
                                shape = CircleShape,
                                color = EmeraldGreen.copy(alpha = 0.18f)
                            ) {
                                Icon(
                                    Icons.Default.Star,
                                    null,
                                    tint = PremiumGold,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.premium_active), fontWeight = FontWeight.Black, fontSize = 16.sp, color = EmeraldGreen)
                                Text(stringResource(R.string.premium_active_desc), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = {
                                val baseUrl = "https://play.google.com/store/account/subscriptions?package=${context.packageName}"
                                val url = if (!activeSubSku.isNullOrBlank()) "$baseUrl&sku=$activeSubSku" else baseUrl
                                openExternalUrl(url)
                            },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, EmeraldGreen.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.action_manage_subscription), color = EmeraldGreen, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        item {
            SettingsGroup(stringResource(R.string.group_permission_hub)) {
                PermissionHubItem(
                    label = stringResource(R.string.item_usage_intelligence),
                    desc = stringResource(R.string.desc_usage_intelligence),
                    isGranted = hasUsageAccess,
                    onClick = { showUsageDisclosure = true }
                )
                HorizontalDivider(color = dividerColor)
                val legacyStoragePermLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    hasFileAccess = viewModel.hasAllFilesAccess()
                }
                PermissionHubItem(
                    label = stringResource(R.string.item_surgical_storage),
                    desc = stringResource(R.string.desc_surgical_storage),
                    isGranted = hasFileAccess,
                    onClick = { showStorageDisclosure = true }
                )
                if (showStorageDisclosure) {
                    AlertDialog(
                        onDismissRequest = { showStorageDisclosure = false },
                        containerColor = MaterialTheme.colorScheme.surface,
                        title = {
                            Text(
                                text = stringResource(R.string.disclosure_storage_title),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        },
                        text = {
                            Text(
                                text = stringResource(R.string.disclosure_storage_message),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    showStorageDisclosure = false
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                        AdManager.suppressNextAppOpenOnResume()
                                        try {
                                            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                                                data = Uri.parse("package:${context.packageName}")
                                            }
                                            context.startActivity(intent)
                                        } catch (_: Exception) {
                                            try {
                                                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                                            } catch (_: ActivityNotFoundException) {
                                                Toast.makeText(context, "Unable to open storage settings", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    } else {
                                        val perms = if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                                            arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                                        } else {
                                            arrayOf(
                                                android.Manifest.permission.READ_EXTERNAL_STORAGE,
                                                android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                                            )
                                        }
                                        legacyStoragePermLauncher.launch(perms)
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                )
                            ) {
                                Text(stringResource(R.string.disclosure_action_continue), fontWeight = FontWeight.Bold)
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showStorageDisclosure = false }) {
                                Text(stringResource(R.string.action_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    )
                }
                HorizontalDivider(color = dividerColor)
                val notifHubLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { _ ->
                    context.getSharedPreferences("surgical_uninstaller_prefs", Context.MODE_PRIVATE)
                        .edit().putBoolean("notif_perm_asked", true).apply()
                    hasNotificationAccess = checkNotifAccess()
                }
                PermissionHubItem(
                    label = stringResource(R.string.item_push_notif),
                    desc = stringResource(R.string.desc_push_notif),
                    isGranted = hasNotificationAccess,
                    onClick = {
                        if (!hasNotificationAccess && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            val hasAsked = context.getSharedPreferences("surgical_uninstaller_prefs", Context.MODE_PRIVATE)
                                .getBoolean("notif_perm_asked", false)
                            val canShowRationale = context.findActivity()
                                ?.shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS)
                                ?: false

                            when {
                                !hasAsked -> notifHubLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                canShowRationale -> notifHubLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                else -> openAppNotificationSettings()
                            }
                        } else {
                            openAppNotificationSettings()
                        }
                    }
                )
            }
        }

        item {
            SettingsGroup(stringResource(R.string.group_automation)) {
                SettingsToggle(
                    label = stringResource(R.string.item_deep_scan),
                    checked = scanOnLaunch,
                    onCheckedChange = { viewModel.toggleScanOnLaunch(it) }
                )
                HorizontalDivider(color = dividerColor)
                val extractionPath by viewModel.extractionPath.collectAsState()

                Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(painter = painterResource(id = R.drawable.ic_folder), null, tint = EmeraldGreen, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.item_apk_path), fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = extractionPath,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            fontSize = 11.sp,
                            color = EmeraldGreen.copy(alpha = 0.85f),
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        item {
            SettingsGroup(stringResource(R.string.group_storage_intel)) {
                Column(Modifier.padding(18.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.item_alert_threshold), fontWeight = FontWeight.Medium)
                        Text("${(storageThreshold * 100).toInt()}%", color = EmeraldGreen, fontWeight = FontWeight.Black)
                    }
                    Slider(
                        value = storageThreshold,
                        onValueChange = { viewModel.updateStorageThreshold(it) },
                        valueRange = 0.5f..0.99f,
                        colors = SliderDefaults.colors(
                            thumbColor = EmeraldGreen,
                            activeTrackColor = EmeraldGreen,
                            inactiveTrackColor = EmeraldGreen.copy(alpha = 0.2f)
                        )
                    )
                    Text(
                        stringResource(R.string.desc_alert_threshold),
                        fontSize = 10.sp,
                        color = Color.Gray,
                        fontStyle = FontStyle.Italic
                    )
                }
                HorizontalDivider(color = dividerColor)
                val storageAlertsEnabled by viewModel.storageAlertsEnabled.collectAsState()
                val notifToggleLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    context.getSharedPreferences("surgical_uninstaller_prefs", Context.MODE_PRIVATE)
                        .edit().putBoolean("notif_perm_asked", true).apply()
                    if (granted) {
                        viewModel.toggleStorageAlerts(true)
                    } else {
                        openAppNotificationSettings()
                    }
                }
                SettingsToggle(
                    label = stringResource(R.string.item_storage_alerts),
                    checked = storageAlertsEnabled,
                    onCheckedChange = { enabled ->
                        if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            val isGranted = context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                                PackageManager.PERMISSION_GRANTED
                            if (!isGranted) {
                                val hasAsked = context.getSharedPreferences("surgical_uninstaller_prefs", Context.MODE_PRIVATE)
                                    .getBoolean("notif_perm_asked", false)
                                val canShowRationale = context.findActivity()
                                    ?.shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS)
                                    ?: false
                                when {
                                    !hasAsked || canShowRationale ->
                                        notifToggleLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                    else -> openAppNotificationSettings()
                                }
                                return@SettingsToggle
                            }
                        }
                        viewModel.toggleStorageAlerts(enabled)
                    }
                )
            }
        }

        item {
            SettingsGroup(stringResource(R.string.group_support)) {
                SettingsItem(
                    icon = Icons.AutoMirrored.Filled.List,
                    label = stringResource(R.string.item_more_apps),
                    onClick = {
                        openExternalUrl("https://play.google.com/store/apps/developer?id=ZeeTech+Solutions+Pvt.+Ltd.&hl=en")
                    }
                )
                HorizontalDivider(color = dividerColor)
                SettingsItem(
                    icon = Icons.Default.Star,
                    label = stringResource(R.string.item_rate),
                    onClick = {
                        val activity = context.findActivity() ?: return@SettingsItem
                        ratingManager.launchStore(activity, forceStore = true)
                    }
                )
                HorizontalDivider(color = dividerColor)
                SettingsItem(
                    icon = Icons.Default.Email,
                    label = stringResource(R.string.item_feedback),
                    onClick = {
                        AdManager.suppressNextAppOpenOnResume()
                        val intent = Intent(Intent.ACTION_SENDTO).apply {
                            data = Uri.parse("mailto:muzeeali8@gmail.com")
                            putExtra(Intent.EXTRA_SUBJECT, "Fix Pro App Feedback")
                        }
                        try {
                            context.startActivity(intent)
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, "No email app found", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
                HorizontalDivider(color = dividerColor)
                SettingsItem(
                    icon = Icons.Default.Share,
                    label = stringResource(R.string.item_share),
                    onClick = {
                        AdManager.suppressNextAppOpenOnResume()
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            val contextPackage = context.packageName
                            putExtra(Intent.EXTRA_TEXT, context.getString(R.string.share_app_text, contextPackage))
                        }
                        try {
                            context.startActivity(Intent.createChooser(shareIntent, context.getString(R.string.item_share)))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, "No app available to share", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }
        }

        item {
            val privacyPolicyUrl = stringResource(R.string.privacy_policy_url)
            val termsOfServiceUrl = stringResource(R.string.terms_of_service_url)
            SettingsGroup(stringResource(R.string.group_legal)) {
                SettingsItem(
                    icon = Icons.Default.Refresh,
                    label = if (isRestoring) "${stringResource(R.string.paywall_action_restore)}..." else stringResource(R.string.paywall_action_restore),
                    onClick = { if (!isRestoring) BillingManager.restorePurchases() }
                )
                if (privacyOptionsRequired) {
                    HorizontalDivider(color = dividerColor)
                    PermissionHubItem(
                        label = stringResource(R.string.item_privacy_options),
                        desc = stringResource(R.string.desc_privacy_options),
                        isGranted = true,
                        onClick = {
                            context.findActivity()?.let { act ->
                                AdManager.showPrivacyOptionsForm(act)
                            }
                        }
                    )
                }
                HorizontalDivider(color = dividerColor)
                SettingsItem(
                    painter = painterResource(id = R.drawable.ic_privacy_tip),
                    label = stringResource(R.string.item_privacy),
                    onClick = { openExternalUrl(privacyPolicyUrl) }
                )
                HorizontalDivider(color = dividerColor)
                SettingsItem(
                    icon = Icons.Default.Info,
                    label = stringResource(R.string.item_terms),
                    onClick = { openExternalUrl(termsOfServiceUrl) }
                )
            }
        }
        item {
            Spacer(modifier = Modifier.height(32.dp))
        }
    }

    if (showUsageDisclosure) {
        AlertDialog(
            onDismissRequest = { showUsageDisclosure = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = {
                Text(
                    text = stringResource(R.string.disclosure_usage_title),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.disclosure_usage_message),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showUsageDisclosure = false
                        AdManager.suppressNextAppOpenOnResume()
                        try {
                            context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                        } catch (_: ActivityNotFoundException) {
                            try {
                                context.startActivity(Intent(Settings.ACTION_SETTINGS))
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, "Unable to open settings", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Text(stringResource(R.string.disclosure_action_continue), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showUsageDisclosure = false }) {
                    Text(stringResource(R.string.action_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        )
    }

    // Banner Ad at absolute bottom
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .onSizeChanged { bannerHeightPx = it.height }
    ) {
        BannerAdView()
    }
    }
}

@Composable
fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(text = title, fontWeight = FontWeight.Bold, color = EmeraldGreen, modifier = Modifier.padding(bottom = 8.dp, start = 4.dp), fontSize = 14.sp)
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        ) {
            Column(content = content)
        }
    }
}

@Composable
fun SettingsItem(icon: ImageVector, label: String, onClick: () -> Unit) {
    SettingsItemInternal(label = label, onClick = onClick, iconContent = {
        Icon(icon, null, tint = EmeraldGreen, modifier = Modifier.size(22.dp))
    })
}

@Composable
fun SettingsItem(painter: androidx.compose.ui.graphics.painter.Painter, label: String, onClick: () -> Unit) {
    SettingsItemInternal(label = label, onClick = onClick, iconContent = {
        Icon(painter, null, tint = EmeraldGreen, modifier = Modifier.size(22.dp))
    })
}

@Composable
private fun SettingsItemInternal(label: String, onClick: () -> Unit, iconContent: @Composable () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        iconContent()
        Spacer(Modifier.width(16.dp))
        Text(text = label, fontWeight = FontWeight.Medium, fontSize = 15.sp)
        Spacer(Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Color.Gray.copy(alpha = 0.5f), modifier = Modifier.size(14.dp))
    }
}

@Composable
fun SettingsToggle(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onCheckedChange(!checked) }.padding(18.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, fontWeight = FontWeight.Medium)
        Switch(
            checked = checked, 
            onCheckedChange = onCheckedChange, 
            colors = SwitchDefaults.colors(
                checkedThumbColor = EmeraldGreen,
                checkedTrackColor = EmeraldGreen.copy(alpha = 0.3f),
                uncheckedThumbColor = Color.Gray,
                uncheckedTrackColor = Color.Transparent,
                uncheckedBorderColor = Color.Gray
            )
        )
    }
}

@Composable
fun PermissionHubItem(label: String, desc: String, isGranted: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(desc, fontSize = 11.sp, color = Color.Gray)
        }
        Surface(
            color = if (isGranted) EmeraldGreen.copy(alpha = 0.1f) else Color.Red.copy(alpha = 0.1f),
            shape = CircleShape
        ) {
            Text(
                text = if (isGranted) stringResource(R.string.permission_allowed) else stringResource(R.string.permission_allow),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                fontSize = 9.sp,
                fontWeight = FontWeight.Black,
                color = if (isGranted) EmeraldGreen else Color.Red
            )
        }
    }
}
@Composable
fun HistoryScreen(
    history: List<HistoryAppRecord>,
    cachedIcons: Set<String>,
    onClearHistory: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val isPremium by BillingManager.isPremium.collectAsState()
    var showConfirmDialog by remember { mutableStateOf(false) }
    var bannerHeightPx by remember { mutableIntStateOf(0) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val bannerHeightDp = with(density) { bannerHeightPx.toDp() }
    val bottomPadding = if (isPremium) 24.dp else (bannerHeightDp + 24.dp).coerceAtLeast(80.dp)

    // Confirmation dialog
    if (showConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showConfirmDialog = false },
            icon = {
                Icon(painter = painterResource(id = R.drawable.ic_delete_forever), null, tint = Color.Red, modifier = Modifier.size(32.dp))
            },
            title = {
                Text(stringResource(R.string.dialog_clear_history_title), fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
            },
            text = {
                Text(
                    stringResource(R.string.dialog_clear_history_msg),
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onClearHistory()
                        showConfirmDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Red),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(stringResource(R.string.action_clear_all), fontWeight = FontWeight.Black)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmDialog = false }) {
                    Text(stringResource(R.string.action_cancel), color = Color.Gray, fontWeight = FontWeight.Black)
                }
            },
            shape = RoundedCornerShape(24.dp)
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (history.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(painter = painterResource(id = R.drawable.ic_history), null, modifier = Modifier.size(64.dp), tint = EmeraldGreen.copy(alpha = 0.2f))
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(R.string.history_empty), color = Color.Gray)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottomPadding),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = { showConfirmDialog = true }) {
                            Text(stringResource(R.string.action_clear_history), color = Color.Red, fontSize = 12.sp)
                        }
                    }
                }
                items(history) { record ->
                    HistoryItem(
                        record = record,
                        isIconCached = cachedIcons.contains(record.packageName)
                    ) {
                        AdManager.suppressNextAppOpenOnResume()
                        try {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${record.packageName}"))
                            context.startActivity(intent)
                        } catch (_: ActivityNotFoundException) {
                            try {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${record.packageName}"))
                                context.startActivity(intent)
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, "Unable to open Play Store", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
        }

        // Banner Ad at absolute bottom
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { bannerHeightPx = it.height }
        ) {
            BannerAdView()
        }
    }
}

@Composable
fun HistoryItem(record: HistoryAppRecord, isIconCached: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    Surface(
        modifier = Modifier.fillMaxWidth().clickable { onClick() },
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isIconCached) {
                val iconFile = File(context.cacheDir, "icons_cache/${record.packageName}.png")
                AsyncImage(
                    model = iconFile,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp).clip(CircleShape)
                )
            } else {
                Box(
                    modifier = Modifier.size(40.dp).background(EmeraldGreen.copy(alpha = 0.1f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(painter = painterResource(id = R.drawable.ic_shop), null, tint = EmeraldGreen, modifier = Modifier.size(20.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(record.name, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                Text(record.packageName, fontSize = 11.sp, color = Color.Gray)
            }
            Icon(Icons.Default.Share, null, modifier = Modifier.size(16.dp), tint = EmeraldGreen)
        }
    }
}

@Composable
fun RatingAvailableDialog(
    onDismiss: () -> Unit,
    onRateNow: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(28.dp),
        icon = {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .background(EmeraldGreen.copy(alpha = 0.1f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Star,
                    contentDescription = null,
                    modifier = Modifier.size(32.dp),
                    tint = EmeraldGreen
                )
            }
        },
        title = {
            Text(
                text = stringResource(R.string.rating_title),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AsyncImage(
                    model = R.mipmap.ic_launcher_foreground,
                    contentDescription = null,
                    modifier = Modifier
                        .size(80.dp)
                        .clip(RoundedCornerShape(16.dp))
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.rating_message),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    lineHeight = 20.sp
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center
                ) {
                    repeat(5) {
                        Icon(
                            imageVector = Icons.Default.Star,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = EmeraldGreen
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onRateNow,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(stringResource(R.string.item_rate).uppercase(), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.action_later), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.padding(24.dp).widthIn(max = 320.dp)
    )
}
