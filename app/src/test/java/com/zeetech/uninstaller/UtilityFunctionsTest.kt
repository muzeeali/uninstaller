package com.zeetech.uninstaller

import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.AppInfo
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.AppUiState
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.CacheItem
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.DuplicateFile
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.DuplicateGroup
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.HistoryAppRecord
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.LargeFileItem
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.ShredderResult
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.StorageAlertWorker
import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.StorageInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UtilityFunctionsTest {

    private fun invokeFormatSize(bytes: Long): String {
        val mainActivityKt = Class.forName(
            "com.zeetech.uninstaller.bulk.apk.extractor.cleaner.MainActivityKt"
        )
        val method = mainActivityKt.getDeclaredMethod("formatSize", Long::class.javaPrimitiveType)
        method.isAccessible = true
        return method.invoke(null, bytes) as String
    }

    @Test
    fun formatSize_formatsBytesThroughTerabytes() {
        assertEquals("0 B", invokeFormatSize(-100L))
        assertEquals("0 B", invokeFormatSize(0L))
        assertEquals("512 B", invokeFormatSize(512L))
        assertEquals("1023 B", invokeFormatSize(1023L))
        assertEquals("1.0 KB", invokeFormatSize(1024L))
        assertEquals("1.5 KB", invokeFormatSize(1536L))
        assertEquals("1.0 MB", invokeFormatSize(1024L * 1024L))
        assertEquals("1.0 GB", invokeFormatSize(1024L * 1024L * 1024L))
        assertEquals("1.0 TB", invokeFormatSize(1024L * 1024L * 1024L * 1024L))
    }

    @Test
    fun storageAlertWorker_constantsMatchExpectedValues() {
        assertEquals("storage_alert_worker", StorageAlertWorker.WORK_NAME)
        assertEquals(1001, StorageAlertWorker.NOTIFICATION_ID)
    }

    @Test
    fun shredderDataModels_haveExpectedDefaults() {
        val dummyFile = File("sample.tmp")
        val cacheItem = CacheItem(file = dummyFile, size = 1024L)
        assertTrue(cacheItem.isSelected)

        val dupFile = DuplicateFile(file = dummyFile, size = 2048L, lastModified = 100L)
        assertFalse(dupFile.isSelected)

        val group = DuplicateGroup(files = listOf(dupFile), fileSize = 2048L)
        assertEquals(1, group.files.size)

        val largeFile = LargeFileItem(file = dummyFile, size = 5_000_000L, lastModified = 200L)
        assertFalse(largeFile.isSelected)

        val result = ShredderResult(
            cacheItems = listOf(cacheItem),
            duplicateGroups = listOf(group),
            largeFiles = listOf(largeFile)
        )
        val state: AppUiState = AppUiState.ShredderReady(result)
        assertTrue(state is AppUiState.ShredderReady)
    }

    @Test
    fun appAndStorageModels_preserveFields() {
        val storage = StorageInfo(free = "10.0 GB", total = "64.0 GB", percentUsed = 0.84f)
        val app = AppInfo(
            name = "Demo App",
            packageName = "com.example.demo",
            version = "1.2.3",
            installedDate = 1_700_000_000L,
            size = "25.0 MB",
            sizeBytes = 25L * 1024L * 1024L,
            isSystem = false,
            targetSdk = 36,
            lastUsed = 1_700_000_500L,
            lastUpdated = 1_700_000_100L,
            installerStore = "Google Play"
        )
        assertFalse(app.isSplitApk)

        val success = AppUiState.Success(apps = listOf(app), storage = storage)
        assertEquals(1, success.apps.size)
        assertEquals("Demo App", success.apps[0].name)

        val history = HistoryAppRecord(
            name = "Removed App",
            packageName = "com.example.removed",
            timestamp = 1_700_001_000L
        )
        assertEquals("com.example.removed", history.packageName)
    }
}
