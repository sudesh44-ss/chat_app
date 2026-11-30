package com.nexa.app

import com.nexa.app.core.contacts.ContactVisibilityResolver
import com.nexa.app.core.identity.PeerIdentityResolver
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.preferences.ContactInfoVisibility
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit test suite verifying the 3-Level Contact Information Visibility Rules
 * (Contacts [Default] / Everyone / Nobody) and zero-knowledge privacy constraints:
 * - NOBODY: Strictly hides phone number and email regardless of connection source or address book.
 * - EVERYONE: Allows visible phone number and email to all connected peers.
 * - CONTACTS: Shows phone and email if saved in local address book or explicitly shared by peer;
 *   strictly hides phone and email if connected via QR/NX-ID without explicit sharing.
 * - Anti-leakage: Hidden states return null for visible strings, ensuring zero UI leakage.
 */
class ContactVisibilityUnitTests {

    @Test
    fun visibility_nobody_strictlyHidesPhoneAndEmailEvenIfInAddressBook() {
        val result = ContactVisibilityResolver.resolveVisibility(
            visibilityMode = ContactInfoVisibility.NOBODY,
            phoneNumber = "+919876543210",
            email = "rahul@example.com",
            isPhoneInLocalAddressBook = true,
            isPhoneSharedByPeer = true,
            connectionSource = "ADDRESS_BOOK"
        )

        assertFalse(result.showPhoneNumber)
        assertFalse(result.showEmail)
        assertNull(result.visiblePhoneNumber)
        assertNull(result.visibleEmail)
        assertFalse(result.hasVisibleContactInfo)
        assertTrue(result.visibilityReason.contains("Nobody"))
    }

    @Test
    fun visibility_everyone_showsPhoneAndEmailWhenPresent() {
        val result = ContactVisibilityResolver.resolveVisibility(
            visibilityMode = ContactInfoVisibility.EVERYONE,
            phoneNumber = "+919876543210",
            email = "rahul@example.com",
            isPhoneInLocalAddressBook = false,
            isPhoneSharedByPeer = false,
            connectionSource = "QR"
        )

        assertTrue(result.showPhoneNumber)
        assertTrue(result.showEmail)
        assertEquals("+919876543210", result.visiblePhoneNumber)
        assertEquals("rahul@example.com", result.visibleEmail)
        assertTrue(result.hasVisibleContactInfo)
    }

    @Test
    fun visibility_everyone_withNullFields_returnsNullWithoutCrashing() {
        val result = ContactVisibilityResolver.resolveVisibility(
            visibilityMode = ContactInfoVisibility.EVERYONE,
            phoneNumber = null,
            email = null,
            isPhoneInLocalAddressBook = false,
            isPhoneSharedByPeer = false
        )

        assertFalse(result.showPhoneNumber)
        assertFalse(result.showEmail)
        assertNull(result.visiblePhoneNumber)
        assertNull(result.visibleEmail)
        assertFalse(result.hasVisibleContactInfo)
    }

    @Test
    fun visibility_contactsDefault_whenInLocalAddressBook_showsPhoneAndEmail() {
        val result = ContactVisibilityResolver.resolveVisibility(
            visibilityMode = ContactInfoVisibility.CONTACTS,
            phoneNumber = "+919876543210",
            email = "rahul@example.com",
            isPhoneInLocalAddressBook = true,
            isPhoneSharedByPeer = false,
            connectionSource = "ADDRESS_BOOK"
        )

        assertTrue(result.showPhoneNumber)
        assertTrue(result.showEmail)
        assertEquals("+919876543210", result.visiblePhoneNumber)
        assertEquals("rahul@example.com", result.visibleEmail)
        assertTrue(result.hasVisibleContactInfo)
        assertTrue(result.visibilityReason.contains("address book"))
    }

    @Test
    fun visibility_contactsDefault_whenExplicitlySharedByPeer_showsPhoneAndEmail() {
        // Connected via QR, not in local address book, but peer explicitly shared contact info
        val result = ContactVisibilityResolver.resolveVisibility(
            visibilityMode = ContactInfoVisibility.CONTACTS,
            phoneNumber = "+919876543210",
            email = "rahul@example.com",
            isPhoneInLocalAddressBook = false,
            isPhoneSharedByPeer = true,
            connectionSource = "QR"
        )

        assertTrue(result.showPhoneNumber)
        assertTrue(result.showEmail)
        assertEquals("+919876543210", result.visiblePhoneNumber)
        assertEquals("rahul@example.com", result.visibleEmail)
        assertTrue(result.hasVisibleContactInfo)
        assertTrue(result.visibilityReason.contains("Explicitly shared"))
    }

    @Test
    fun visibility_contactsDefault_whenNotInAddressBookAndNotShared_strictlyHides() {
        // Connected via QR or NX-ID, not in local contacts, peer has not explicitly shared
        val result = ContactVisibilityResolver.resolveVisibility(
            visibilityMode = ContactInfoVisibility.CONTACTS,
            phoneNumber = "+919876543210",
            email = "rahul@example.com",
            isPhoneInLocalAddressBook = false,
            isPhoneSharedByPeer = false,
            connectionSource = "QR"
        )

        assertFalse(result.showPhoneNumber)
        assertFalse(result.showEmail)
        assertNull(result.visiblePhoneNumber)
        assertNull(result.visibleEmail)
        assertFalse(result.hasVisibleContactInfo)
        assertTrue(result.visibilityReason.contains("Hidden"))
    }

    @Test
    fun visibility_contactsDefault_withContactEntity_enforcesZeroLeakage() {
        val entity = ContactEntity(
            nxId = "NX-TEST-1234",
            displayName = "Rahul Sharma",
            publicKeyHex = "abcd1234",
            phoneNumber = "+919876543210",
            isPhoneInLocalAddressBook = false,
            isPhoneSharedByPeer = false,
            connectionSource = "QR"
        )

        val result = ContactVisibilityResolver.resolveVisibility(
            visibilityMode = ContactInfoVisibility.CONTACTS,
            contact = entity,
            email = "rahul@example.com"
        )

        assertFalse(result.showPhoneNumber)
        assertFalse(result.showEmail)
        assertNull(result.visiblePhoneNumber)
        assertNull(result.visibleEmail)
    }

    @Test
    fun profileDisplayHierarchy_verifiesAllLayersTogether() {
        // Test complete identity resolution layer stack:
        // Layer #1: Primary Display Name
        // Layer #2: Secondary Alias (when both Nickname & Device Contact exist)
        // Layer #3: Original Registered Name
        // Layer #6: NEXA ID
        val identity = PeerIdentityResolver.resolveIdentityDisplay(
            customNickname = "Rahul Bhai",
            deviceContactName = "Rahul Office",
            originalRegisteredName = "Rahul Sharma",
            nxId = "NX-9988-7766"
        )

        assertEquals("Rahul Bhai", identity.primaryDisplayName)
        assertEquals("Rahul Office", identity.secondarySubLabel)
        assertEquals("Rahul Sharma", identity.originalRegisteredName)
        assertEquals("NX-9988-7766", identity.nxId)
        assertTrue(identity.hasCustomAlias)

        // And verify visibility of Layer #4 & #5 under CONTACTS mode for address book contact
        val visibility = ContactVisibilityResolver.resolveVisibility(
            visibilityMode = ContactInfoVisibility.CONTACTS,
            phoneNumber = "+919876543210",
            email = "rahul.office@example.com",
            isPhoneInLocalAddressBook = true,
            isPhoneSharedByPeer = false,
            connectionSource = "ADDRESS_BOOK"
        )

        assertTrue(visibility.showPhoneNumber)
        assertTrue(visibility.showEmail)
        assertEquals("+919876543210", visibility.visiblePhoneNumber)
        assertEquals("rahul.office@example.com", visibility.visibleEmail)
    }
}
