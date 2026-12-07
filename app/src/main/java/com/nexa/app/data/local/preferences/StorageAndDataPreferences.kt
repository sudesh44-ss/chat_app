package com.nexa.app.data.local.preferences

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class CacheRetentionPeriod(
    val days: Int,
    val label: String,
    val durationMs: Long
) {
    ONE_DAY(1, "1 day", 86_400_000L),
    ONE_WEEK(7, "1 week", 7 * 86_400_000L),
    ONE_MONTH(30, "1 month", 30 * 86_400_000L),
    NEVER(-1, "Never", -1L);

    companion object {
        fun fromKey(value: String?): CacheRetentionPeriod =
            entries.firstOrNull { it.name == value } ?: ONE_MONTH
    }
}

enum class CacheRetentionScope(val label: String, val prefKey: String) {
    PRIVATE_CHATS("Private Chats", "retention_private_chats"),
    GROUP_CHATS("Group Chats", "retention_group_chats"),
    CHANNELS_BROADCASTS("Channels / Broadcasts", "retention_channels_broadcasts"),
    STORIES("Stories", "retention_stories")
}

enum class MaxCacheSizeOption(val label: String, val maxBytes: Long) {
    GB_5("5 GB", 5L * 1024L * 1024L * 1024L),
    GB_16("16 GB", 16L * 1024L * 1024L * 1024L),
    GB_32("32 GB", 32L * 1024L * 1024L * 1024L),
    NO_LIMIT("No Limit", Long.MAX_VALUE);

    companion object {
        fun fromKey(value: String?): MaxCacheSizeOption =
            entries.firstOrNull { it.name == value } ?: GB_16
    }
}

enum class CallsLowDataMode(val label: String) {
    NEVER("Never"),
    ONLY_WHILE_ROAMING("Only while roaming"),
    ONLY_ON_MOBILE_DATA("Only on mobile data"),
    ALWAYS("Always");

    companion object {
        fun fromKey(value: String?): CallsLowDataMode =
            entries.firstOrNull { it.name == value } ?: NEVER
    }
}

enum class ProxyProtocol(val label: String) {
    SOCKS5("SOCKS5"),
    HTTP("HTTP");

    companion object {
        fun fromKey(value: String?): ProxyProtocol =
            entries.firstOrNull { it.name == value } ?: SOCKS5
    }
}

data class ProxySettingsConfig(
    val enabled: Boolean = false,
    val protocol: ProxyProtocol = ProxyProtocol.SOCKS5,
    val host: String = "",
    val port: Int = 1080,
    val username: String = "",
    val password: String = ""
) {
    val isValid: Boolean
        get() = !enabled || (host.isNotBlank() && port in 1..65535)

    fun summaryText(): String {
        if (!enabled) return "Disabled"
        val cleanHost = host.trim()
        return if (cleanHost.isNotEmpty()) "${protocol.label} ($cleanHost:$port)" else "${protocol.label} enabled"
    }
}

enum class DataUsageNetworkTab(val label: String, val prefPrefix: String) {
    ALL("All", "all"),
    MOBILE("Mobile", "mobile"),
    WIFI("Wi-Fi", "wifi"),
    ROAMING("Roaming", "roaming")
}

enum class DataUsageCategory(val label: String, val key: String, val colorHex: Long) {
    DOCUMENTS("Documents", "documents", 0xFF10B981L),
    MESSAGES("Messages", "messages", 0xFF38BDF8L),
    VIDEOS("Videos", "videos", 0xFFA855F7L),
    PHOTOS("Photos", "photos", 0xFF3B82F6L),
    MUSIC("Music", "music", 0xFFF97316L),
    VOICE_MESSAGES("Voice messages", "voice", 0xFF06B6D4L),
    CALLS("Calls", "calls", 0xFFEC4899L)
}

data class DataUsageCounter(
    val sentBytes: Long = 0L,
    val receivedBytes: Long = 0L
) {
    val totalBytes: Long
        get() = sentBytes + receivedBytes
}

enum class StorageUsageBottomTab(val label: String) {
    CHATS("Chats"),
    MEDIA("Media"),
    FILES("Files"),
    MUSIC("Music")
}

data class StorageAndDataState(
    val retentionByScope: Map<CacheRetentionScope, CacheRetentionPeriod> = defaultRetentionMap(),
    val maxCacheSize: MaxCacheSizeOption = MaxCacheSizeOption.GB_16,
    val callsLowDataMode: CallsLowDataMode = CallsLowDataMode.NEVER,
    val proxySettings: ProxySettingsConfig = ProxySettingsConfig(),
    val usageByNetworkAndCategory: Map<DataUsageNetworkTab, Map<DataUsageCategory, DataUsageCounter>> = emptyUsageMap()
) {
    fun totalBytesForTab(tab: DataUsageNetworkTab): Long =
        usageByNetworkAndCategory[tab]?.values?.sumOf { it.totalBytes } ?: 0L

    companion object {
        fun defaultRetentionMap(): Map<CacheRetentionScope, CacheRetentionPeriod> = mapOf(
            CacheRetentionScope.PRIVATE_CHATS to CacheRetentionPeriod.ONE_MONTH,
            CacheRetentionScope.GROUP_CHATS to CacheRetentionPeriod.ONE_MONTH,
            CacheRetentionScope.CHANNELS_BROADCASTS to CacheRetentionPeriod.ONE_MONTH,
            CacheRetentionScope.STORIES to CacheRetentionPeriod.ONE_WEEK
        )

        fun emptyUsageMap(): Map<DataUsageNetworkTab, Map<DataUsageCategory, DataUsageCounter>> {
            val base = DataUsageCategory.entries.associateWith { DataUsageCounter() }
            return DataUsageNetworkTab.entries.associateWith { base }
        }
    }
}

/**
 * Granular Telegram-style Data & Storage settings, Proxy config, Low-Data Calls policy,
 * Cache Retention rules, and per-network Data Usage counters.
 */
class StorageAndDataPreferences(
    private val prefs: SharedPreferences
) {
    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    private val _state = MutableStateFlow(loadState())
    val state: StateFlow<StorageAndDataState> = _state.asStateFlow()

    private fun loadState(): StorageAndDataState {
        val retentions = CacheRetentionScope.entries.associateWith { scope ->
            val defaultPeriod = if (scope == CacheRetentionScope.STORIES) {
                CacheRetentionPeriod.ONE_WEEK
            } else {
                CacheRetentionPeriod.ONE_MONTH
            }
            val saved = prefs.getString(scope.prefKey, defaultPeriod.name)
            CacheRetentionPeriod.fromKey(saved)
        }

        val maxCache = MaxCacheSizeOption.fromKey(
            prefs.getString(KEY_MAX_CACHE_SIZE, MaxCacheSizeOption.GB_16.name)
        )
        val lowData = CallsLowDataMode.fromKey(
            prefs.getString(KEY_CALLS_LOW_DATA, CallsLowDataMode.NEVER.name)
        )
        val proxy = ProxySettingsConfig(
            enabled = prefs.getBoolean(KEY_PROXY_ENABLED, false),
            protocol = ProxyProtocol.fromKey(prefs.getString(KEY_PROXY_PROTOCOL, ProxyProtocol.SOCKS5.name)),
            host = prefs.getString(KEY_PROXY_HOST, "") ?: "",
            port = prefs.getInt(KEY_PROXY_PORT, 1080),
            username = prefs.getString(KEY_PROXY_USERNAME, "") ?: "",
            password = prefs.getString(KEY_PROXY_PASSWORD, "") ?: ""
        )

        val mobile = loadCategoryUsage(DataUsageNetworkTab.MOBILE)
        val wifi = loadCategoryUsage(DataUsageNetworkTab.WIFI)
        val roaming = loadCategoryUsage(DataUsageNetworkTab.ROAMING)
        val all = DataUsageCategory.entries.associateWith { category ->
            val m = mobile[category] ?: DataUsageCounter()
            val w = wifi[category] ?: DataUsageCounter()
            val r = roaming[category] ?: DataUsageCounter()
            DataUsageCounter(
                sentBytes = m.sentBytes + w.sentBytes + r.sentBytes,
                receivedBytes = m.receivedBytes + w.receivedBytes + r.receivedBytes
            )
        }

        return StorageAndDataState(
            retentionByScope = retentions,
            maxCacheSize = maxCache,
            callsLowDataMode = lowData,
            proxySettings = proxy,
            usageByNetworkAndCategory = mapOf(
                DataUsageNetworkTab.ALL to all,
                DataUsageNetworkTab.MOBILE to mobile,
                DataUsageNetworkTab.WIFI to wifi,
                DataUsageNetworkTab.ROAMING to roaming
            )
        )
    }

    private fun loadCategoryUsage(tab: DataUsageNetworkTab): Map<DataUsageCategory, DataUsageCounter> {
        return DataUsageCategory.entries.associateWith { category ->
            val sent = prefs.getLong(usageKey(tab, category, "sent"), 0L).coerceAtLeast(0L)
            val recv = prefs.getLong(usageKey(tab, category, "recv"), 0L).coerceAtLeast(0L)
            DataUsageCounter(sentBytes = sent, receivedBytes = recv)
        }
    }

    fun setRetentionPeriod(scope: CacheRetentionScope, period: CacheRetentionPeriod) {
        prefs.edit().putString(scope.prefKey, period.name).apply()
        _state.update { current ->
            current.copy(retentionByScope = current.retentionByScope + (scope to period))
        }
    }

    fun setMaxCacheSize(option: MaxCacheSizeOption) {
        prefs.edit().putString(KEY_MAX_CACHE_SIZE, option.name).apply()
        _state.update { it.copy(maxCacheSize = option) }
    }

    fun setCallsLowDataMode(mode: CallsLowDataMode) {
        prefs.edit().putString(KEY_CALLS_LOW_DATA, mode.name).apply()
        _state.update { it.copy(callsLowDataMode = mode) }
    }

    fun updateProxySettings(config: ProxySettingsConfig) {
        val sanitizedPort = config.port.coerceIn(1, 65535)
        val clean = config.copy(
            host = config.host.trim(),
            port = sanitizedPort,
            username = config.username.trim()
        )
        prefs.edit()
            .putBoolean(KEY_PROXY_ENABLED, clean.enabled)
            .putString(KEY_PROXY_PROTOCOL, clean.protocol.name)
            .putString(KEY_PROXY_HOST, clean.host)
            .putInt(KEY_PROXY_PORT, clean.port)
            .putString(KEY_PROXY_USERNAME, clean.username)
            .putString(KEY_PROXY_PASSWORD, clean.password)
            .apply()
        _state.update { it.copy(proxySettings = clean) }
    }

    fun recordDataUsage(
        network: DataUsageNetworkTab,
        category: DataUsageCategory,
        sentDeltaBytes: Long = 0L,
        receivedDeltaBytes: Long = 0L
    ) {
        if (network == DataUsageNetworkTab.ALL) return
        val safeSent = sentDeltaBytes.coerceAtLeast(0L)
        val safeRecv = receivedDeltaBytes.coerceAtLeast(0L)
        if (safeSent == 0L && safeRecv == 0L) return

        val prevSent = prefs.getLong(usageKey(network, category, "sent"), 0L).coerceAtLeast(0L)
        val prevRecv = prefs.getLong(usageKey(network, category, "recv"), 0L).coerceAtLeast(0L)
        prefs.edit()
            .putLong(usageKey(network, category, "sent"), prevSent + safeSent)
            .putLong(usageKey(network, category, "recv"), prevRecv + safeRecv)
            .apply()

        _state.value = loadState()
    }

    fun resetDataStatistics() {
        val editor = prefs.edit()
        for (tab in listOf(DataUsageNetworkTab.MOBILE, DataUsageNetworkTab.WIFI, DataUsageNetworkTab.ROAMING)) {
            for (category in DataUsageCategory.entries) {
                editor.remove(usageKey(tab, category, "sent"))
                editor.remove(usageKey(tab, category, "recv"))
            }
        }
        editor.apply()
        _state.update { it.copy(usageByNetworkAndCategory = StorageAndDataState.emptyUsageMap()) }
    }

    fun resetAutoDownloadSettings(mediaPrefs: MediaAutoReceivePreferences?) {
        mediaPrefs?.setMode(MediaAutoReceiveMode.WIFI_ONLY)
    }

    fun resolveCurrentOpusBitrate(isCellular: Boolean, isRoaming: Boolean): Int =
        resolveOpusBitrateBps(_state.value.callsLowDataMode, isCellular, isRoaming)

    private fun usageKey(tab: DataUsageNetworkTab, category: DataUsageCategory, dir: String): String =
        "usage_${tab.prefPrefix}_${category.key}_$dir"

    companion object {
        private const val PREFS_NAME = "nexa_storage_data_controls_prefs"
        private const val KEY_MAX_CACHE_SIZE = "max_cache_size_option"
        private const val KEY_CALLS_LOW_DATA = "calls_low_data_mode"
        private const val KEY_PROXY_ENABLED = "proxy_enabled"
        private const val KEY_PROXY_PROTOCOL = "proxy_protocol"
        private const val KEY_PROXY_HOST = "proxy_host"
        private const val KEY_PROXY_PORT = "proxy_port"
        private const val KEY_PROXY_USERNAME = "proxy_username"
        private const val KEY_PROXY_PASSWORD = "proxy_password"

        const val OPUS_DEFAULT_BITRATE_BPS = 32000
        const val OPUS_LOW_DATA_BITRATE_BPS = 16000
        const val OPUS_ALWAYS_LOW_DATA_BITRATE_BPS = 14000

        fun resolveOpusBitrateBps(
            mode: CallsLowDataMode,
            isCellular: Boolean,
            isRoaming: Boolean
        ): Int = when (mode) {
            CallsLowDataMode.NEVER -> OPUS_DEFAULT_BITRATE_BPS
            CallsLowDataMode.ONLY_WHILE_ROAMING -> if (isRoaming) OPUS_LOW_DATA_BITRATE_BPS else OPUS_DEFAULT_BITRATE_BPS
            CallsLowDataMode.ONLY_ON_MOBILE_DATA -> if (isCellular || isRoaming) OPUS_LOW_DATA_BITRATE_BPS else OPUS_DEFAULT_BITRATE_BPS
            CallsLowDataMode.ALWAYS -> OPUS_ALWAYS_LOW_DATA_BITRATE_BPS
        }
    }
}
