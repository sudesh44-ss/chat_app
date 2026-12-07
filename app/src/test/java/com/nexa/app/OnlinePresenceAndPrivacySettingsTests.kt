package com.nexa.app

import android.content.SharedPreferences
import com.nexa.app.core.presence.OfflineStatusMode
import com.nexa.app.core.presence.PresencePolicyEvaluator
import com.nexa.app.data.local.preferences.ChatPrivacyPrefs
import com.nexa.app.data.local.preferences.LastSeenPrivacyMode
import com.nexa.app.data.local.preferences.OnlinePrivacyMode
import com.nexa.app.data.local.preferences.OnlineVisibilityMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class OnlinePresenceAndPrivacySettingsTests {

    @Test
    fun acceptedOnlinePeerShowsGreenDotAndOnlineStatus() {
        val state = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = true,
            isTyping = false,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.EVERYONE,
            viewerNxId = "NX-VIEWER1",
            isViewerInContacts = true,
            selectedAllowedNxIds = emptySet(),
            offlineMode = OfflineStatusMode.OFFLINE,
            peerDisplayName = "Vikram",
            lastSeenTimestamp = System.currentTimeMillis(),
            viewerReciprocityAllows = true
        )

        assertTrue(state.isOnline)
        assertTrue(state.isGreenDotVisible)
        assertEquals("Online", state.statusText)
    }

    @Test
    fun offlinePeerFormatsTodayAndYesterdayLastSeenStrings() {
        val nowCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 14)
            set(Calendar.MINUTE, 30)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val todayEarlierCal = (nowCal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 10)
            set(Calendar.MINUTE, 15)
        }
        val yesterdayCal = (nowCal.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, -1)
            set(Calendar.HOUR_OF_DAY, 21)
            set(Calendar.MINUTE, 5)
        }

        val todayText = PresencePolicyEvaluator.formatLastSeen(
            lastSeenEpochMs = todayEarlierCal.timeInMillis,
            nowMs = nowCal.timeInMillis
        )
        assertTrue("Expected 'Last seen today at ...', got: $todayText", todayText.startsWith("Last seen today at "))

        val yesterdayText = PresencePolicyEvaluator.formatLastSeen(
            lastSeenEpochMs = yesterdayCal.timeInMillis,
            nowMs = nowCal.timeInMillis
        )
        assertTrue("Expected 'Last seen yesterday at ...', got: $yesterdayText", yesterdayText.startsWith("Last seen yesterday at "))

        val offlineUi = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = false,
            isTyping = false,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.EVERYONE,
            viewerNxId = "NX-VIEWER1",
            isViewerInContacts = true,
            selectedAllowedNxIds = emptySet(),
            offlineMode = OfflineStatusMode.OFFLINE,
            peerDisplayName = "Vikram",
            lastSeenTimestamp = System.currentTimeMillis() - 60_000L,
            viewerReciprocityAllows = true
        )
        assertFalse(offlineUi.isGreenDotVisible)
        assertTrue(offlineUi.statusText.startsWith("Last seen "))
    }

    @Test
    fun reciprocityDisablesPeerOnlineAndLastSeenWhenUserHidesOwnStatus() {
        val prefs = ChatPrivacyPrefs(InMemorySharedPreferences())
        assertTrue(prefs.isReciprocityAllowedForOnlineAndLastSeen)

        prefs.lastSeenPrivacyMode = LastSeenPrivacyMode.NOBODY
        prefs.onlineVisibilityMode = OnlineVisibilityMode.SAME_AS_LAST_SEEN

        assertEquals(OnlinePrivacyMode.NOBODY, prefs.onlinePresenceMode)
        assertFalse(prefs.isReciprocityAllowedForOnlineAndLastSeen)

        val blockedByReciprocity = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = true,
            isTyping = false,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.EVERYONE,
            viewerNxId = "NX-VIEWER1",
            isViewerInContacts = true,
            selectedAllowedNxIds = emptySet(),
            offlineMode = OfflineStatusMode.OFFLINE,
            peerDisplayName = "Vikram",
            lastSeenTimestamp = System.currentTimeMillis(),
            viewerReciprocityAllows = prefs.isReciprocityAllowedForOnlineAndLastSeen
        )

        assertFalse(blockedByReciprocity.isOnline)
        assertFalse(blockedByReciprocity.isGreenDotVisible)
        assertEquals("Offline", blockedByReciprocity.statusText)
    }

    @Test
    fun typingOverrideRemainsVisibleEvenWhenReciprocityHidesGreenDot() {
        val state = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = true,
            isTyping = true,
            showOnlineStatus = false,
            onlinePrivacyMode = OnlinePrivacyMode.NOBODY,
            viewerNxId = "NX-VIEWER1",
            isViewerInContacts = true,
            selectedAllowedNxIds = emptySet(),
            offlineMode = OfflineStatusMode.OFFLINE,
            peerDisplayName = "Sam",
            viewerReciprocityAllows = false
        )

        assertTrue(state.isTyping)
        assertFalse(state.isGreenDotVisible)
        assertEquals("typing...", state.statusText)
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(data)
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = values?.toSet()
            }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = null
            }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                pending.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }
    }
}
