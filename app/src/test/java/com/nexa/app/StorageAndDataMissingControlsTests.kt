package com.nexa.app

import android.content.SharedPreferences
import com.nexa.app.core.storage.NexaStorageCategory
import com.nexa.app.core.storage.NexaStorageManager
import com.nexa.app.core.storage.SelectiveCacheCategory
import com.nexa.app.data.local.preferences.CacheRetentionPeriod
import com.nexa.app.data.local.preferences.CacheRetentionScope
import com.nexa.app.data.local.preferences.CallsLowDataMode
import com.nexa.app.data.local.preferences.DataUsageCategory
import com.nexa.app.data.local.preferences.DataUsageNetworkTab
import com.nexa.app.data.local.preferences.MaxCacheSizeOption
import com.nexa.app.data.local.preferences.ProxyProtocol
import com.nexa.app.data.local.preferences.ProxySettingsConfig
import com.nexa.app.data.local.preferences.StorageAndDataPreferences
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class StorageAndDataMissingControlsTests {

    private lateinit var tempRoot: File
    private lateinit var tempNexaDir: File
    private lateinit var tempCacheDir: File
    private lateinit var tempInternalDataDir: File
    private lateinit var storageManager: NexaStorageManager
    private lateinit var storageDataPrefs: StorageAndDataPreferences

    @Before
    fun setUp() {
        val baseTemp = File(System.getProperty("java.io.tmpdir"), "nexa_sd_ctrl_${System.nanoTime()}")
        baseTemp.mkdirs()
        tempRoot = baseTemp
        tempNexaDir = File(tempRoot, "media/NEXA").apply { mkdirs() }
        tempCacheDir = File(tempRoot, "cache").apply { mkdirs() }
        tempInternalDataDir = File(tempRoot, "internal_data").apply { mkdirs() }

        storageManager = NexaStorageManager(
            context = null,
            customRootDir = tempNexaDir,
            customCacheDir = tempCacheDir,
            customDataDir = tempInternalDataDir
        )
        storageDataPrefs = StorageAndDataPreferences(InMemoryPrefs())
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun selectiveCacheBreakdown_andSelectiveClearing_onlyDeletesCheckedCategories() = runTest {
        storageManager.initStorageTree()
        val preservedPhoto = File(storageManager.getDirectory(NexaStorageCategory.IMAGES), "family.jpg").apply {
            writeBytes(ByteArray(300))
        }
        val dbDir = File(tempInternalDataDir, "databases").apply { mkdirs() }
        val sqlCipherDb = File(dbDir, "nexa.db").apply { writeBytes(ByteArray(1024)) }

        val cachedDoc = File(File(tempCacheDir, "documents").apply { mkdirs() }, "spec.pdf").apply {
            writeBytes(ByteArray(500))
        }
        val cachedSticker = File(File(tempCacheDir, "stickers").apply { mkdirs() }, "pack1.webp").apply {
            writeBytes(ByteArray(700))
        }
        val cachedVideo = File(File(tempCacheDir, "videos").apply { mkdirs() }, "clip.mp4").apply {
            writeBytes(ByteArray(1200))
        }
        val cachedMisc = File(File(tempCacheDir, "thumbs").apply { mkdirs() }, "thumb.jpg").apply {
            writeBytes(ByteArray(400))
        }

        val breakdown = storageManager.calculateSelectiveCacheBreakdown()
        assertEquals(500L, breakdown.bytesFor(SelectiveCacheCategory.DOCUMENTS))
        assertEquals(700L, breakdown.bytesFor(SelectiveCacheCategory.STICKERS_EMOJI))
        assertEquals(1200L, breakdown.bytesFor(SelectiveCacheCategory.VIDEOS))
        assertEquals(400L, breakdown.bytesFor(SelectiveCacheCategory.MISCELLANEOUS))
        assertEquals(2800L, breakdown.totalCacheBytes)

        val selected = setOf(SelectiveCacheCategory.DOCUMENTS, SelectiveCacheCategory.STICKERS_EMOJI)
        assertEquals(1200L, breakdown.selectedTotalBytes(selected))

        val clearRes = storageManager.clearSelectedCacheCategories(selected)
        assertTrue(clearRes.success)
        assertEquals(2, clearRes.filesDeletedCount)
        assertEquals(1200L, clearRes.bytesCleared)

        assertFalse(cachedDoc.exists())
        assertFalse(cachedSticker.exists())
        assertTrue("Unchecked video cache must remain", cachedVideo.exists())
        assertTrue("Unchecked misc cache must remain", cachedMisc.exists())
        assertTrue("User photo must never be touched", preservedPhoto.exists())
        assertTrue("SQLCipher DB must never be touched", sqlCipherDb.exists())
    }

    @Test
    fun trimCacheToMaxSize_andClearLocalDatabaseCache_preserveIdentityAndMessages() = runTest {
        val dbDir = File(tempInternalDataDir, "databases").apply { mkdirs() }
        val dbFile = File(dbDir, "nexa_encrypted.db").apply { writeBytes(ByteArray(2048)) }
        val indexCacheDir = File(tempCacheDir, "db_search_index").apply { mkdirs() }
        File(indexCacheDir, "fts.tmp").writeBytes(ByteArray(256))

        val oldFile = File(tempCacheDir, "old_item.tmp").apply {
            writeBytes(ByteArray(1000))
            setLastModified(1_000L)
        }
        val newFile = File(tempCacheDir, "new_item.tmp").apply {
            writeBytes(ByteArray(1000))
            setLastModified(9_000L)
        }

        val trimRes = storageManager.trimCacheToMaxSize(1500L)
        assertTrue(trimRes.success)
        assertFalse("Oldest cache file should be evicted first", oldFile.exists())
        assertTrue("Newer cache file within cap should stay", newFile.exists())

        var vacuumInvoked = false
        val dbRes = storageManager.clearLocalDatabaseCache { vacuumInvoked = true }
        assertTrue(vacuumInvoked)
        assertTrue(dbRes.success)
        assertFalse("Search index temp cache must be removed", indexCacheDir.exists())
        assertTrue("Encrypted database must remain intact", dbFile.exists())
    }

    @Test
    fun retentionPolicies_maxCacheSize_callsLowData_andProxySettings_persistAndResolveCorrectly() {
        storageDataPrefs.setRetentionPeriod(CacheRetentionScope.STORIES, CacheRetentionPeriod.ONE_DAY)
        storageDataPrefs.setRetentionPeriod(CacheRetentionScope.PRIVATE_CHATS, CacheRetentionPeriod.NEVER)
        storageDataPrefs.setMaxCacheSize(MaxCacheSizeOption.GB_32)
        storageDataPrefs.setCallsLowDataMode(CallsLowDataMode.ONLY_WHILE_ROAMING)
        storageDataPrefs.updateProxySettings(
            ProxySettingsConfig(
                enabled = true,
                protocol = ProxyProtocol.HTTP,
                host = "127.0.0.1",
                port = 8080,
                username = "alice",
                password = "secret"
            )
        )

        val st = storageDataPrefs.state.value
        assertEquals(CacheRetentionPeriod.ONE_DAY, st.retentionByScope[CacheRetentionScope.STORIES])
        assertEquals(CacheRetentionPeriod.NEVER, st.retentionByScope[CacheRetentionScope.PRIVATE_CHATS])
        assertEquals(MaxCacheSizeOption.GB_32, st.maxCacheSize)
        assertEquals(CallsLowDataMode.ONLY_WHILE_ROAMING, st.callsLowDataMode)
        assertTrue(st.proxySettings.enabled)
        assertEquals(ProxyProtocol.HTTP, st.proxySettings.protocol)
        assertEquals("127.0.0.1", st.proxySettings.host)
        assertEquals(8080, st.proxySettings.port)

        // Verify low data call bitrate calculation across network conditions
        assertEquals(
            StorageAndDataPreferences.OPUS_DEFAULT_BITRATE_BPS,
            storageDataPrefs.resolveCurrentOpusBitrate(isCellular = true, isRoaming = false)
        )
        assertEquals(
            StorageAndDataPreferences.OPUS_LOW_DATA_BITRATE_BPS,
            storageDataPrefs.resolveCurrentOpusBitrate(isCellular = true, isRoaming = true)
        )
        assertEquals(
            StorageAndDataPreferences.OPUS_ALWAYS_LOW_DATA_BITRATE_BPS,
            StorageAndDataPreferences.resolveOpusBitrateBps(CallsLowDataMode.ALWAYS, isCellular = false, isRoaming = false)
        )
    }

    @Test
    fun dataUsageCounters_aggregateAllNetworks_andResetCleanly() {
        storageDataPrefs.recordDataUsage(
            network = DataUsageNetworkTab.MOBILE,
            category = DataUsageCategory.PHOTOS,
            sentDeltaBytes = 1024L,
            receivedDeltaBytes = 4096L
        )
        storageDataPrefs.recordDataUsage(
            network = DataUsageNetworkTab.WIFI,
            category = DataUsageCategory.PHOTOS,
            sentDeltaBytes = 2048L,
            receivedDeltaBytes = 8192L
        )
        storageDataPrefs.recordDataUsage(
            network = DataUsageNetworkTab.ROAMING,
            category = DataUsageCategory.CALLS,
            sentDeltaBytes = 512L,
            receivedDeltaBytes = 512L
        )

        val st = storageDataPrefs.state.value
        val allPhotos = st.usageByNetworkAndCategory[DataUsageNetworkTab.ALL]?.get(DataUsageCategory.PHOTOS)
        assertEquals(3072L, allPhotos?.sentBytes)
        assertEquals(12288L, allPhotos?.receivedBytes)
        assertEquals(16384L, st.totalBytesForTab(DataUsageNetworkTab.ALL))

        storageDataPrefs.resetDataStatistics()
        assertEquals(0L, storageDataPrefs.state.value.totalBytesForTab(DataUsageNetworkTab.ALL))
    }

    private class InMemoryPrefs : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                pending.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
            }
        }
    }
}
