package com.nexa.app.core.contacts

import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.preferences.ContactInfoVisibility

/**
 * Result of evaluating contact information (Phone Number and Email) visibility rules.
 * Enforces Zero-Knowledge and anti-leakage: when hidden or restricted,
 * visiblePhoneNumber and visibleEmail are strictly null, preventing raw number leaks in UI.
 */
data class ContactVisibilityResult(
    val showPhoneNumber: Boolean,
    val showEmail: Boolean,
    val visiblePhoneNumber: String?,
    val visibleEmail: String?,
    val visibilityReason: String
) {
    val hasVisibleContactInfo: Boolean
        get() = showPhoneNumber || showEmail
}

/**
 * 3-Level Contact Information Visibility Resolver (Contacts [Default] / Everyone / Nobody).
 * Governs display of phone number and email on friend/peer profile screens.
 */
object ContactVisibilityResolver {

    fun resolveVisibility(
        visibilityMode: ContactInfoVisibility = ContactInfoVisibility.CONTACTS,
        phoneNumber: String?,
        email: String? = null,
        isPhoneInLocalAddressBook: Boolean = false,
        isPhoneSharedByPeer: Boolean = false,
        connectionSource: String? = null
    ): ContactVisibilityResult {
        val cleanPhone = phoneNumber?.trim()?.takeIf { it.isNotBlank() }
        val cleanEmail = email?.trim()?.takeIf { it.isNotBlank() }

        return when (visibilityMode) {
            ContactInfoVisibility.NOBODY -> {
                // Strictly hidden from all connected peers
                ContactVisibilityResult(
                    showPhoneNumber = false,
                    showEmail = false,
                    visiblePhoneNumber = null,
                    visibleEmail = null,
                    visibilityReason = "Restricted by privacy settings (Nobody)"
                )
            }
            ContactInfoVisibility.EVERYONE -> {
                // Visible to all connected peers if available
                ContactVisibilityResult(
                    showPhoneNumber = cleanPhone != null,
                    showEmail = cleanEmail != null,
                    visiblePhoneNumber = cleanPhone,
                    visibleEmail = cleanEmail,
                    visibilityReason = "Visible to everyone"
                )
            }
            ContactInfoVisibility.CONTACTS -> {
                // Default: visible only if peer is saved in local address book
                // or if explicitly granted/shared by peer
                val isLocalContact = isPhoneInLocalAddressBook || 
                    connectionSource.equals("ADDRESS_BOOK", ignoreCase = true)

                val isAllowed = isLocalContact || isPhoneSharedByPeer

                if (isAllowed) {
                    val reason = when {
                        isLocalContact -> "Contact in address book"
                        isPhoneSharedByPeer -> "Explicitly shared by contact"
                        else -> "Allowed"
                    }
                    ContactVisibilityResult(
                        showPhoneNumber = cleanPhone != null,
                        showEmail = cleanEmail != null,
                        visiblePhoneNumber = cleanPhone,
                        visibleEmail = cleanEmail,
                        visibilityReason = reason
                    )
                } else {
                    // Connected via QR / NX-ID / Mesh, not in address book and not shared
                    ContactVisibilityResult(
                        showPhoneNumber = false,
                        showEmail = false,
                        visiblePhoneNumber = null,
                        visibleEmail = null,
                        visibilityReason = "Hidden: Not in local contacts and not shared by peer"
                    )
                }
            }
        }
    }

    /**
     * Resolves visibility for a ContactEntity with an optional email address.
     */
    fun resolveVisibility(
        visibilityMode: ContactInfoVisibility = ContactInfoVisibility.CONTACTS,
        contact: ContactEntity,
        email: String? = null
    ): ContactVisibilityResult {
        return resolveVisibility(
            visibilityMode = visibilityMode,
            phoneNumber = contact.phoneNumber,
            email = email,
            isPhoneInLocalAddressBook = contact.isPhoneInLocalAddressBook,
            isPhoneSharedByPeer = contact.isPhoneSharedByPeer,
            connectionSource = contact.connectionSource
        )
    }
}
