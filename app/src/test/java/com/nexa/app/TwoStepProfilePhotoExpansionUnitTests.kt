package com.nexa.app

import com.nexa.app.presentation.common.avatar.ResolvedAvatar
import com.nexa.app.presentation.common.avatar.resolveAvatar
import com.nexa.app.presentation.common.viewer.QuickContactPopoverState
import com.nexa.app.presentation.common.viewer.QuickPopoverActionType
import com.nexa.app.presentation.common.viewer.TwoStepAvatarExpansionState
import com.nexa.app.presentation.common.viewer.TwoStepAvatarStage
import com.nexa.app.presentation.common.viewer.resolveQuickPopoverActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying the 2-Step Avatar Expansion lifecycle (`98200_2.jpg` -> `98203.jpg`)
 * across both registered NEXA contacts and non-NEXA invite contacts.
 */
class TwoStepProfilePhotoExpansionUnitTests {

    @Test
    fun nexaContact_firstTapOpensQuickPopover_secondTapOpensFullscreenViewer_andDismissCloses() {
        var controller = TwoStepAvatarExpansionState()
        assertEquals(TwoStepAvatarStage.NONE, controller.stage)

        val vikram = QuickContactPopoverState(
            contactName = "Vikram",
            avatarUrl = "https://cdn.nexa.example/avatars/vikram.jpg",
            deviceContactPhotoUri = null,
            isGroup = false,
            isNexaUser = true,
            nxId = "NX-VIKRAM01",
            isPeerOnline = true
        )

        // Step 1: First tap on circular avatar -> QuickContactAvatarPopover
        controller = controller.onFirstTapAvatar(vikram)
        assertEquals(TwoStepAvatarStage.QUICK_POPOVER, controller.stage)
        assertEquals("Vikram", controller.activeContact?.contactName)
        assertTrue(controller.activeContact?.hasPhoto == true)
        assertEquals(
            listOf(
                QuickPopoverActionType.OPEN_CHAT,
                QuickPopoverActionType.VOICE_CALL,
                QuickPopoverActionType.VIEW_PROFILE
            ),
            resolveQuickPopoverActions(
                isFromChatHeader = false,
                isGroup = false,
                isNexaUser = true
            )
        )

        // Step 2: Second tap inside centered 220dp card -> FullScreenProfilePhotoViewer (`98203.jpg`)
        controller = controller.onSecondTapPopoverCard()
        assertEquals(TwoStepAvatarStage.FULL_SCREEN_VIEWER, controller.stage)
        assertEquals(
            "https://cdn.nexa.example/avatars/vikram.jpg",
            controller.activeContact?.avatarUrl
        )

        // Step 3: Tap top-right `✕` / swipe-to-dismiss -> cleanly closed
        controller = controller.dismiss()
        assertEquals(TwoStepAvatarStage.NONE, controller.stage)
        assertNull(controller.activeContact)
    }

    @Test
    fun inviteContactWithoutPhoto_firstTapOpensInvitePopover_secondTapOpensInitialArtworkViewer_andDismissCloses() {
        var controller = TwoStepAvatarExpansionState()

        val rohanInvite = QuickContactPopoverState(
            contactName = "Rohan Verma",
            avatarUrl = null,
            deviceContactPhotoUri = null,
            isGroup = false,
            isNexaUser = false,
            nxId = null,
            phoneNumber = "+91 91234 56789"
        )

        // Step 1: First tap opens QuickContactAvatarPopover tailored for non-NEXA invite
        controller = controller.onFirstTapAvatar(rohanInvite)
        assertEquals(TwoStepAvatarStage.QUICK_POPOVER, controller.stage)
        assertEquals("Not on NEXA yet", controller.activeContact?.subtitleTag)
        assertEquals(
            listOf(
                QuickPopoverActionType.INVITE_PROMPT_DIALOG,
                QuickPopoverActionType.SYSTEM_DIALER,
                QuickPopoverActionType.DEVICE_CONTACT_PROFILE
            ),
            resolveQuickPopoverActions(
                isFromChatHeader = false,
                isGroup = false,
                isNexaUser = false
            )
        )

        // Step 2: Second tap on center card opens FullScreenProfilePhotoViewer even for gradient initial tile
        controller = controller.onSecondTapPopoverCard()
        assertEquals(TwoStepAvatarStage.FULL_SCREEN_VIEWER, controller.stage)
        assertFalse(controller.activeContact?.hasPhoto ?: true)

        val resolved = resolveAvatar(
            nexaAvatarPathOrUrl = controller.activeContact?.avatarUrl,
            deviceContactPhotoUri = controller.activeContact?.deviceContactPhotoUri,
            effectiveName = controller.activeContact?.contactName ?: ""
        )
        assertTrue(resolved is ResolvedAvatar.InitialAvatar)
        assertEquals('R', (resolved as ResolvedAvatar.InitialAvatar).char)

        // Tap top-right `✕` dismisses cleanly
        controller = controller.dismiss()
        assertEquals(TwoStepAvatarStage.NONE, controller.stage)
        assertNull(controller.activeContact)
    }

    @Test
    fun inviteContactWithLocalPhoto_secondTapPassesDevicePhotoUriToFullscreenViewer() {
        var controller = TwoStepAvatarExpansionState()
        val meeraInvite = QuickContactPopoverState(
            contactName = "Meera Nair",
            avatarUrl = null,
            deviceContactPhotoUri = "content://com.android.contacts/contacts/42/photo",
            isGroup = false,
            isNexaUser = false,
            phoneNumber = "+91 98111 22334"
        )

        controller = controller.onFirstTapAvatar(meeraInvite).onSecondTapPopoverCard()
        assertEquals(TwoStepAvatarStage.FULL_SCREEN_VIEWER, controller.stage)
        assertEquals(
            "content://com.android.contacts/contacts/42/photo",
            controller.activeContact?.deviceContactPhotoUri
        )
        val resolved = resolveAvatar(
            nexaAvatarPathOrUrl = controller.activeContact?.avatarUrl,
            deviceContactPhotoUri = controller.activeContact?.deviceContactPhotoUri,
            effectiveName = controller.activeContact?.contactName ?: ""
        )
        assertTrue(resolved is ResolvedAvatar.NetworkOrLocalUri)
    }
}
