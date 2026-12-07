package com.nexa.app.data.local.preferences

import android.content.Context
import android.content.SharedPreferences

enum class ContactInfoVisibility(val label: String) {
    CONTACTS("My Contacts"),
    EVERYONE("Everyone"),
    NOBODY("Nobody")
}

enum class TypingPrivacyMode(val label: String) {
    EVERYONE("Everyone"),
    NOBODY("Nobody")
}

enum class OnlinePrivacyMode(val label: String) {
    EVERYONE("Everyone"),
    MY_CONTACTS("My Contacts"),
    NOBODY("Nobody"),
    SELECTED_PEOPLE("Only selected people");
}

enum class OfflinePresenceMode(val label: String) {
    OFFLINE("Show Offline"),
    SHOW_OFFLINE("Show Offline"),
    LAST_SEEN_RECENTLY("Show Last Seen Recently"),
    TAKING_A_BREAK("Taking a Break");

    fun statusText(contactName: String): String = when (this) {
        OFFLINE, SHOW_OFFLINE -> "Offline"
        LAST_SEEN_RECENTLY -> "Last seen recently"
        TAKING_A_BREAK -> "$contactName is taking a break — back soon"
    }

    fun toOfflineStatusMode(): com.nexa.app.core.presence.OfflineStatusMode = when (this) {
        OFFLINE, SHOW_OFFLINE -> com.nexa.app.core.presence.OfflineStatusMode.OFFLINE
        LAST_SEEN_RECENTLY -> com.nexa.app.core.presence.OfflineStatusMode.LAST_SEEN_RECENTLY
        TAKING_A_BREAK -> com.nexa.app.core.presence.OfflineStatusMode.TAKING_A_BREAK
    }
}

enum class TransportRouteMode(val label: String, val iconEmoji: String) {
    AUTO("Auto (Recommended)", "⚡"),
    INTERNET("Internet Only", "🌐"),
    MESH("Local Mesh Only", "📡"),
    SMS("Binary Data SMS", "✉️")
}

enum class FollowDiscoveryPolicy(val label: String, val apiValue: String) {
    EVERYONE("Everyone", "EVERYONE"),
    CONTACTS_ONLY("Contacts Only", "CONTACTS_ONLY"),
    REQUIRE_APPROVAL("Require Approval (Private)", "REQUIRE_APPROVAL");

    companion object {
        fun fromApi(raw: String?): FollowDiscoveryPolicy = when (raw?.uppercase()) {
            "CONTACTS_ONLY" -> CONTACTS_ONLY
            "REQUIRE_APPROVAL" -> REQUIRE_APPROVAL
            else -> EVERYONE
        }
    }
}

enum class MessagePrivacyPolicy(val label: String) {
    EVERYONE("Everyone"),
    MUTUAL_AND_CONTACTS("Contacts & Mutual Follows"),
    CONTACTS_ONLY("Contacts Only")
}

enum class LastSeenPrivacyMode(val label: String, val apiValue: String) {
    ALL_CONNECTIONS("All Connections", "ALL_CONNECTIONS"),
    SAVED_CONTACTS("Saved Contacts", "SAVED_CONTACTS"),
    NOBODY("Nobody", "NOBODY");

    companion object {
        fun fromApi(raw: String?): LastSeenPrivacyMode = when (raw?.uppercase()) {
            "SAVED_CONTACTS" -> SAVED_CONTACTS
            "NOBODY" -> NOBODY
            else -> ALL_CONNECTIONS
        }
    }
}

enum class OnlineVisibilityMode(val label: String, val apiValue: String) {
    ALL_CONNECTIONS("All Connections", "ALL_CONNECTIONS"),
    SAME_AS_LAST_SEEN("Same as Last Seen", "SAME_AS_LAST_SEEN");

    companion object {
        fun fromApi(raw: String?): OnlineVisibilityMode = when (raw?.uppercase()) {
            "SAME_AS_LAST_SEEN" -> SAME_AS_LAST_SEEN
            else -> ALL_CONNECTIONS
        }
    }
}

/**
 * Persists chat privacy gatekeeper configurations and multi-transport preferences.
 * Enforces Zero Server Knowledge: suppression of read receipts, typing pulses, and
 * presence happens 100% on the client before packets are formed.
 */
class ChatPrivacyPrefs(
    private val prefs: SharedPreferences
) {
    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    var readReceiptsEnabled: Boolean
        get() = prefs.getBoolean(KEY_READ_RECEIPTS, true)
        set(value) = prefs.edit().putBoolean(KEY_READ_RECEIPTS, value).apply()

    var typingIndicatorMode: TypingPrivacyMode
        get() {
            val name = prefs.getString(KEY_TYPING_MODE, TypingPrivacyMode.EVERYONE.name)
            return try {
                TypingPrivacyMode.valueOf(name ?: TypingPrivacyMode.EVERYONE.name)
            } catch (e: Exception) {
                TypingPrivacyMode.EVERYONE
            }
        }
        set(value) = prefs.edit().putString(KEY_TYPING_MODE, value.name).apply()

    /** Default = true (ON). Controls sending and receiving typing & voice-recording indicators (Reciprocity Rule). */
    var typingIndicatorsEnabled: Boolean
        get() = typingIndicatorMode != TypingPrivacyMode.NOBODY
        set(value) {
            typingIndicatorMode = if (value) TypingPrivacyMode.EVERYONE else TypingPrivacyMode.NOBODY
        }

    var showOnlineStatus: Boolean
        get() = prefs.getBoolean(KEY_SHOW_ONLINE_STATUS, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_ONLINE_STATUS, value).apply()

    var onlinePresenceMode: OnlinePrivacyMode
        get() {
            val name = prefs.getString(KEY_ONLINE_MODE, OnlinePrivacyMode.EVERYONE.name)
            return try {
                OnlinePrivacyMode.valueOf(name ?: OnlinePrivacyMode.EVERYONE.name)
            } catch (e: Exception) {
                OnlinePrivacyMode.EVERYONE
            }
        }
        set(value) = prefs.edit().putString(KEY_ONLINE_MODE, value.name).apply()

    var offlinePresenceMode: OfflinePresenceMode
        get() {
            val name = prefs.getString(KEY_OFFLINE_STATUS_MODE, OfflinePresenceMode.TAKING_A_BREAK.name)
            return try {
                OfflinePresenceMode.valueOf(name ?: OfflinePresenceMode.TAKING_A_BREAK.name)
            } catch (e: Exception) {
                OfflinePresenceMode.TAKING_A_BREAK
            }
        }
        set(value) = prefs.edit().putString(KEY_OFFLINE_STATUS_MODE, value.name).apply()

    var offlineStatusMode: com.nexa.app.core.presence.OfflineStatusMode
        get() = offlinePresenceMode.toOfflineStatusMode()
        set(value) {
            offlinePresenceMode = when (value) {
                com.nexa.app.core.presence.OfflineStatusMode.OFFLINE -> OfflinePresenceMode.OFFLINE
                com.nexa.app.core.presence.OfflineStatusMode.LAST_SEEN_RECENTLY -> OfflinePresenceMode.LAST_SEEN_RECENTLY
                com.nexa.app.core.presence.OfflineStatusMode.TAKING_A_BREAK -> OfflinePresenceMode.TAKING_A_BREAK
            }
        }

    fun isPeerAllowedForOnlineStatus(peerNxId: String, isContact: Boolean): Boolean {
        if (!showOnlineStatus) return false
        return when (onlinePresenceMode) {
            OnlinePrivacyMode.EVERYONE -> true
            OnlinePrivacyMode.MY_CONTACTS -> isContact
            OnlinePrivacyMode.NOBODY -> false
            OnlinePrivacyMode.SELECTED_PEOPLE -> selectedOnlineStatusContacts.contains(peerNxId)
        }
    }

    var selectedOnlineStatusContacts: Set<String>
        get() = prefs.getStringSet(KEY_SELECTED_ONLINE_STATUS_CONTACTS, emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_SELECTED_ONLINE_STATUS_CONTACTS, value).apply()

    fun addSelectedOnlineStatusContact(contactId: String) {
        if (contactId.isBlank()) return
        val updated = LinkedHashSet(selectedOnlineStatusContacts)
        updated.add(contactId)
        selectedOnlineStatusContacts = updated
    }

    fun removeSelectedOnlineStatusContact(contactId: String) {
        val updated = LinkedHashSet(selectedOnlineStatusContacts)
        updated.remove(contactId)
        selectedOnlineStatusContacts = updated
    }

    var showTransportBadges: Boolean
        get() = prefs.getBoolean(KEY_SHOW_TRANSPORT_BADGES, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_TRANSPORT_BADGES, value).apply()

    var preferredTransportRoute: TransportRouteMode
        get() {
            val name = prefs.getString(KEY_PREFERRED_ROUTE, TransportRouteMode.AUTO.name)
            return try {
                TransportRouteMode.valueOf(name ?: TransportRouteMode.AUTO.name)
            } catch (e: Exception) {
                TransportRouteMode.AUTO
            }
        }
        set(value) = prefs.edit().putString(KEY_PREFERRED_ROUTE, value.name).apply()

    var contactInfoVisibility: ContactInfoVisibility
        get() {
            val name = prefs.getString(KEY_CONTACT_INFO_VISIBILITY, ContactInfoVisibility.CONTACTS.name)
            return try {
                ContactInfoVisibility.valueOf(name ?: ContactInfoVisibility.CONTACTS.name)
            } catch (e: Exception) {
                ContactInfoVisibility.CONTACTS
            }
        }
        set(value) = prefs.edit().putString(KEY_CONTACT_INFO_VISIBILITY, value.name).apply()

    var screenshotNotificationEnabled: Boolean
        get() = prefs.getBoolean(KEY_SCREENSHOT_NOTIFICATION, true)
        set(value) = prefs.edit().putBoolean(KEY_SCREENSHOT_NOTIFICATION, value).apply()

    var followDiscoveryPolicy: FollowDiscoveryPolicy
        get() {
            val name = prefs.getString(KEY_FOLLOW_DISCOVERY_POLICY, FollowDiscoveryPolicy.EVERYONE.name)
            return try {
                FollowDiscoveryPolicy.valueOf(name ?: FollowDiscoveryPolicy.EVERYONE.name)
            } catch (_: Exception) {
                FollowDiscoveryPolicy.EVERYONE
            }
        }
        set(value) = prefs.edit().putString(KEY_FOLLOW_DISCOVERY_POLICY, value.name).apply()

    var messagePrivacyPolicy: MessagePrivacyPolicy
        get() {
            val name = prefs.getString(KEY_MESSAGE_PRIVACY_POLICY, MessagePrivacyPolicy.MUTUAL_AND_CONTACTS.name)
            return try {
                MessagePrivacyPolicy.valueOf(name ?: MessagePrivacyPolicy.MUTUAL_AND_CONTACTS.name)
            } catch (_: Exception) {
                MessagePrivacyPolicy.MUTUAL_AND_CONTACTS
            }
        }
        set(value) = prefs.edit().putString(KEY_MESSAGE_PRIVACY_POLICY, value.name).apply()

    /** Signal-style Incognito Keyboard (`IME_FLAG_NO_PERSONALIZED_LEARNING` on composer). */
    var incognitoKeyboardEnabled: Boolean
        get() = prefs.getBoolean(KEY_INCOGNITO_KEYBOARD, true)
        set(value) = prefs.edit().putBoolean(KEY_INCOGNITO_KEYBOARD, value).apply()

    /** Signal-style Screen Security (`FLAG_SECURE` hides Recent Apps switcher preview). */
    var screenSecurityEnabled: Boolean
        get() = prefs.getBoolean(KEY_SCREEN_SECURITY, false)
        set(value) = prefs.edit().putBoolean(KEY_SCREEN_SECURITY, value).apply()

    var lastSeenPrivacyMode: LastSeenPrivacyMode
        get() = LastSeenPrivacyMode.fromApi(prefs.getString(KEY_LAST_SEEN_PRIVACY, LastSeenPrivacyMode.ALL_CONNECTIONS.name))
        set(value) {
            prefs.edit().putString(KEY_LAST_SEEN_PRIVACY, value.name).apply()
            if (value == LastSeenPrivacyMode.NOBODY && onlineVisibilityMode == OnlineVisibilityMode.SAME_AS_LAST_SEEN) {
                onlinePresenceMode = OnlinePrivacyMode.NOBODY
            }
        }

    var onlineVisibilityMode: OnlineVisibilityMode
        get() = OnlineVisibilityMode.fromApi(prefs.getString(KEY_ONLINE_VISIBILITY, OnlineVisibilityMode.ALL_CONNECTIONS.name))
        set(value) {
            prefs.edit().putString(KEY_ONLINE_VISIBILITY, value.name).apply()
            if (value == OnlineVisibilityMode.SAME_AS_LAST_SEEN) {
                onlinePresenceMode = when (lastSeenPrivacyMode) {
                    LastSeenPrivacyMode.ALL_CONNECTIONS -> OnlinePrivacyMode.EVERYONE
                    LastSeenPrivacyMode.SAVED_CONTACTS -> OnlinePrivacyMode.MY_CONTACTS
                    LastSeenPrivacyMode.NOBODY -> OnlinePrivacyMode.NOBODY
                }
            }
        }

    val isReciprocityAllowedForOnlineAndLastSeen: Boolean
        get() = showOnlineStatus &&
            onlinePresenceMode != OnlinePrivacyMode.NOBODY &&
            !(lastSeenPrivacyMode == LastSeenPrivacyMode.NOBODY && onlineVisibilityMode == OnlineVisibilityMode.SAME_AS_LAST_SEEN)

    fun reset() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val PREFS_NAME = "nexa_chat_privacy_prefs"
        private const val KEY_READ_RECEIPTS = "read_receipts_enabled"
        private const val KEY_TYPING_MODE = "typing_indicator_mode"
        private const val KEY_ONLINE_MODE = "online_presence_mode"
        private const val KEY_SHOW_ONLINE_STATUS = "show_online_status"
        private const val KEY_OFFLINE_STATUS_MODE = "offline_status_mode"
        private const val KEY_SELECTED_ONLINE_STATUS_CONTACTS = "selected_online_status_contacts"
        private const val KEY_SHOW_TRANSPORT_BADGES = "show_transport_badges"
        private const val KEY_PREFERRED_ROUTE = "preferred_transport_route"
        private const val KEY_CONTACT_INFO_VISIBILITY = "contact_info_visibility"
        private const val KEY_SCREENSHOT_NOTIFICATION = "screenshot_notification_enabled"
        private const val KEY_FOLLOW_DISCOVERY_POLICY = "follow_discovery_policy"
        private const val KEY_MESSAGE_PRIVACY_POLICY = "message_privacy_policy"
        private const val KEY_INCOGNITO_KEYBOARD = "incognito_keyboard_enabled"
        private const val KEY_SCREEN_SECURITY = "screen_security_enabled"
        private const val KEY_LAST_SEEN_PRIVACY = "last_seen_privacy_mode"
        private const val KEY_ONLINE_VISIBILITY = "online_visibility_mode"
    }
}
