package com.nexa.app

import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.domain.model.DeviceContact
import com.nexa.app.presentation.common.avatar.ResolvedAvatar
import com.nexa.app.presentation.common.avatar.resolveAvatar
import com.nexa.app.presentation.common.viewer.QuickContactPopoverState
import com.nexa.app.presentation.common.viewer.QuickPopoverActionType
import com.nexa.app.presentation.common.viewer.resolveQuickPopoverActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying QuickContactAvatarPopover resolution across all Contacts List users:
 * 1. Registered NEXA Contacts (both mutual friends and discovered address-book users)
 * 2. Non-NEXA / Invite Contacts (`isNexaUser == false`)
 * 3. Context-aware glass pill actions & photo/monogram fallback metadata
 */
class ContactsQuickProfilePopoverUnitTests {

    @Test
    fun nexaContactAvatarTap_createsRegisteredPopoverWithChatCallInfoActions() {
        val mutualContact = ContactEntity(
            nxId = "NX-VIKRAM01",
            displayName = "Vikram",
            publicKeyHex = "a".repeat(64),
            status = ContactStatus.MUTUAL_FRIEND,
            nexaAvatarUrl = "https://cdn.nexa.example/vikram.jpg"
        )

        val popoverState = QuickContactPopoverState(
            contactName = mutualContact.effectiveDisplayName,
            avatarUrl = mutualContact.effectiveAvatarUrl,
            deviceContactPhotoUri = mutualContact.deviceContactPhotoUri,
            isGroup = false,
            isNexaUser = true,
            nxId = mutualContact.nxId
        )

        val actions = resolveQuickPopoverActions(
            isFromChatHeader = false,
            isGroup = popoverState.isGroup,
            isNexaUser = popoverState.isNexaUser
        )

        assertEquals("Vikram", popoverState.contactName)
        assertTrue(popoverState.hasPhoto)
        assertNull(popoverState.subtitleTag)
        assertEquals(
            listOf(
                QuickPopoverActionType.OPEN_CHAT,
                QuickPopoverActionType.VOICE_CALL,
                QuickPopoverActionType.VIEW_PROFILE
            ),
            actions
        )
    }

    @Test
    fun deviceAddressBookNexaUserAvatarTap_usesThreeTierPhotoAndShowsNexaActions() {
        val deviceNexaUser = DeviceContact(
            id = "dev_1",
            displayName = "Ananya Sharma",
            phoneNumber = "+91 98765 43210",
            normalizedNumber = "+919876543210",
            isNexaUser = true,
            nexaNxId = "NX-ANANYA",
            avatarUri = "content://contacts/photos/101"
        )

        val popoverState = QuickContactPopoverState(
            contactName = deviceNexaUser.displayName,
            avatarUrl = null,
            deviceContactPhotoUri = deviceNexaUser.avatarUri,
            isGroup = false,
            isNexaUser = deviceNexaUser.isNexaUser,
            nxId = deviceNexaUser.nexaNxId,
            phoneNumber = deviceNexaUser.phoneNumber
        )

        val resolvedAvatar = resolveAvatar(
            nexaAvatarPathOrUrl = popoverState.avatarUrl,
            deviceContactPhotoUri = popoverState.deviceContactPhotoUri,
            effectiveName = popoverState.contactName
        )

        assertTrue(resolvedAvatar is ResolvedAvatar.NetworkOrLocalUri)
        assertTrue(popoverState.isNexaUser)
        assertNull(popoverState.subtitleTag)
        assertEquals(
            listOf(
                QuickPopoverActionType.OPEN_CHAT,
                QuickPopoverActionType.VOICE_CALL,
                QuickPopoverActionType.VIEW_PROFILE
            ),
            resolveQuickPopoverActions(
                isFromChatHeader = false,
                isGroup = false,
                isNexaUser = popoverState.isNexaUser
            )
        )
    }

    @Test
    fun inviteContactAvatarTap_showsNotOnNexaTagAndInviteInfoActions() {
        val inviteContact = DeviceContact(
            id = "dev_2",
            displayName = "Rohan Verma",
            phoneNumber = "+91 91234 56789",
            normalizedNumber = "+919123456789",
            isNexaUser = false,
            nexaNxId = null,
            avatarUri = null
        )

        val popoverState = QuickContactPopoverState(
            contactName = inviteContact.displayName,
            avatarUrl = null,
            deviceContactPhotoUri = inviteContact.avatarUri,
            isGroup = false,
            isNexaUser = inviteContact.isNexaUser,
            nxId = inviteContact.nexaNxId,
            phoneNumber = inviteContact.phoneNumber
        )

        val resolvedAvatar = resolveAvatar(
            nexaAvatarPathOrUrl = popoverState.avatarUrl,
            deviceContactPhotoUri = popoverState.deviceContactPhotoUri,
            effectiveName = popoverState.contactName
        )

        assertFalse(popoverState.isNexaUser)
        assertFalse(popoverState.hasPhoto)
        assertEquals("Not on NEXA yet", popoverState.subtitleTag)
        assertTrue(resolvedAvatar is ResolvedAvatar.InitialAvatar)
        assertEquals('R', (resolvedAvatar as ResolvedAvatar.InitialAvatar).char)
        assertEquals(
            listOf(
                QuickPopoverActionType.INVITE_PROMPT_DIALOG,
                QuickPopoverActionType.SYSTEM_DIALER,
                QuickPopoverActionType.DEVICE_CONTACT_PROFILE
            ),
            resolveQuickPopoverActions(
                isFromChatHeader = false,
                isGroup = false,
                isNexaUser = popoverState.isNexaUser
            )
        )
    }

    @Test
    fun chatHeaderAndGroupModes_preserveExistingPopoverActionContracts() {
        assertEquals(
            listOf(
                QuickPopoverActionType.VOICE_CALL,
                QuickPopoverActionType.VIDEO_CALL,
                QuickPopoverActionType.VIEW_PROFILE
            ),
            resolveQuickPopoverActions(
                isFromChatHeader = true,
                isGroup = false,
                isNexaUser = true
            )
        )
        assertEquals(
            listOf(
                QuickPopoverActionType.OPEN_CHAT,
                QuickPopoverActionType.VIEW_PROFILE
            ),
            resolveQuickPopoverActions(
                isFromChatHeader = false,
                isGroup = true,
                isNexaUser = true
            )
        )
    }
}
