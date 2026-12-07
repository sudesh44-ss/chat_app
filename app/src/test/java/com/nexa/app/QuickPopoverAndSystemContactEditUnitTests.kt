package com.nexa.app

import android.provider.ContactsContract
import com.nexa.app.core.contacts.ExistingContactDataIds
import com.nexa.app.core.contacts.SystemContactEditor
import com.nexa.app.core.contacts.SystemContactOpKind
import com.nexa.app.core.contacts.SystemContactUpdateRequest
import com.nexa.app.presentation.common.viewer.NOT_ON_NEXA_INVITE_BODY
import com.nexa.app.presentation.common.viewer.QuickContactPopoverState
import com.nexa.app.presentation.common.viewer.QuickPopoverActionType
import com.nexa.app.presentation.common.viewer.callServiceDialogBody
import com.nexa.app.presentation.common.viewer.callServiceDialogTitle
import com.nexa.app.presentation.common.viewer.createHomeQuickPopoverHandlers
import com.nexa.app.presentation.common.viewer.resolveQuickPopoverActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying:
 * 1. NEXA 1-to-1 popover routes `💬` -> Chat, `📞` -> Call Service Dialog, `ⓘ` -> PeerProfileScreen,
 *    while Group popovers omit `📞` completely.
 * 2. Non-NEXA Invite Contact popover routes `💬` -> Invite Prompt Dialog, `📞` -> ACTION_DIAL URI,
 *    and `ⓘ` -> DeviceContactProfileScreen.
 * 3. `SystemContactEditor.buildUpdateOperations` builds valid `ContactsContract` batch operations
 *    for Name, Phone, Email, Company, and Notes.
 */
class QuickPopoverAndSystemContactEditUnitTests {

    @Test
    fun nexaOneToOneAndGroupPopover_actionsMatchContractAndGroupOmitsCall() {
        val oneToOneActions = resolveQuickPopoverActions(
            isFromChatHeader = false,
            isGroup = false,
            isNexaUser = true
        )
        assertEquals(
            listOf(
                QuickPopoverActionType.OPEN_CHAT,
                QuickPopoverActionType.VOICE_CALL,
                QuickPopoverActionType.VIEW_PROFILE
            ),
            oneToOneActions
        )

        val groupActions = resolveQuickPopoverActions(
            isFromChatHeader = false,
            isGroup = true,
            isNexaUser = true
        )
        assertEquals(
            listOf(
                QuickPopoverActionType.OPEN_CHAT,
                QuickPopoverActionType.VIEW_PROFILE
            ),
            groupActions
        )
        assertFalse(
            "Group popover must never display a Voice/Video Call button",
            groupActions.contains(QuickPopoverActionType.VOICE_CALL) ||
                groupActions.contains(QuickPopoverActionType.VIDEO_CALL)
        )

        assertEquals("Call Vikram", callServiceDialogTitle("Vikram"))
        assertEquals(
            "Are you calling \"Vikram\"? Choose how you'd like to connect:",
            callServiceDialogBody("Vikram")
        )
    }

    @Test
    fun homeChatListQuickPopover_retainsCapturedTargetAfterOnDismiss_forAvatarViewerChatCallAndProfile() {
        var popoverOpen: String? = "conv_demo"
        var fullScreenOpenedFor: String? = null
        var openedChat: Triple<String, String, String>? = null
        var callServiceDialogFor: String? = null
        var openedProfile: Pair<String, String>? = null

        val handlers = createHomeQuickPopoverHandlers(
            conversationId = "conv_demo",
            participantNxId = "NX-DEMO-01",
            participantName = "Demo Contact",
            isGroup = false,
            onDismissPopover = { popoverOpen = null },
            onOpenFullScreenViewer = { fullScreenOpenedFor = "Demo Contact" },
            onOpenChat = { cId, nxId, name -> openedChat = Triple(cId, nxId, name) },
            onOpenCallServiceDialog = { callServiceDialogFor = "Demo Contact" },
            onOpenProfile = { nxId, cId -> openedProfile = nxId to cId }
        )

        // Simulate QuickContactAvatarPopover dismissing first before invoking each callback
        popoverOpen = "conv_demo"
        handlers.onAvatarCardClick()
        assertNull(popoverOpen)
        assertEquals("Demo Contact", fullScreenOpenedFor)

        popoverOpen = "conv_demo"
        handlers.onMessageClick()
        assertNull(popoverOpen)
        assertEquals(Triple("conv_demo", "NX-DEMO-01", "Demo Contact"), openedChat)

        popoverOpen = "conv_demo"
        handlers.onCallClick!!.invoke()
        assertNull(popoverOpen)
        assertEquals("Demo Contact", callServiceDialogFor)

        popoverOpen = "conv_demo"
        handlers.onInfoClick()
        assertNull(popoverOpen)
        assertEquals("NX-DEMO-01" to "conv_demo", openedProfile)

        // Groups omit call handler completely while preserving card, chat, and group info handlers
        val groupHandlers = createHomeQuickPopoverHandlers(
            conversationId = "GRP-ALPHA",
            participantNxId = "GRP-ALPHA",
            participantName = "Core Team",
            isGroup = true,
            onDismissPopover = { popoverOpen = null },
            onOpenFullScreenViewer = { fullScreenOpenedFor = "Core Team" },
            onOpenChat = { cId, nxId, name -> openedChat = Triple(cId, nxId, name) },
            onOpenCallServiceDialog = { callServiceDialogFor = "SHOULD_NOT_FIRE" },
            onOpenProfile = { nxId, cId -> openedProfile = nxId to cId }
        )
        assertNull(groupHandlers.onCallClick)
        groupHandlers.onInfoClick()
        assertEquals("GRP-ALPHA" to "GRP-ALPHA", openedProfile)
    }

    @Test
    fun nonNexaInviteContactPopover_routesMessageToInvitePrompt_callToDialer_infoToDeviceProfile() {
        val inviteState = QuickContactPopoverState(
            contactName = "Aarav Mehta",
            deviceContactPhotoUri = null,
            isGroup = false,
            isNexaUser = false,
            nxId = null,
            phoneNumber = "+91 98200 12345",
            contactId = "42"
        )

        val actions = resolveQuickPopoverActions(
            isFromChatHeader = false,
            isGroup = inviteState.isGroup,
            isNexaUser = inviteState.isNexaUser
        )

        assertEquals(
            listOf(
                QuickPopoverActionType.INVITE_PROMPT_DIALOG,
                QuickPopoverActionType.SYSTEM_DIALER,
                QuickPopoverActionType.DEVICE_CONTACT_PROFILE
            ),
            actions
        )

        assertEquals("Not on NEXA yet", inviteState.subtitleTag)
        assertEquals("+91 98200 12345", inviteState.phoneNumber)
        assertEquals(
            "This person is not in NEXA. To continue with this person, invite first.",
            NOT_ON_NEXA_INVITE_BODY
        )
    }

    @Test
    fun systemContactEditor_buildsValidContactsContractBatchOperations_forInsertAndUpdate() {
        val updateAllOps = SystemContactEditor.buildUpdateOpSpecs(
            request = SystemContactUpdateRequest(
                rawContactId = 77L,
                displayName = "Rohan Sharma",
                primaryPhone = "+919988776655",
                email = "rohan@example.com",
                company = "NEXA Labs",
                notes = "Trusted friend"
            ),
            existingIds = ExistingContactDataIds(
                structuredNameDataId = 10L,
                primaryPhoneDataId = 11L,
                primaryEmailDataId = null,
                organizationDataId = 13L,
                noteDataId = null
            )
        )

        assertEquals(5, updateAllOps.size)
        assertEquals(SystemContactOpKind.UPDATE, updateAllOps[0].kind)
        assertEquals("Rohan Sharma", updateAllOps[0].values[ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME])
        assertEquals(SystemContactOpKind.UPDATE, updateAllOps[1].kind)
        assertEquals("+919988776655", updateAllOps[1].values[ContactsContract.CommonDataKinds.Phone.NUMBER])
        assertEquals(SystemContactOpKind.INSERT, updateAllOps[2].kind)
        assertEquals("rohan@example.com", updateAllOps[2].values[ContactsContract.CommonDataKinds.Email.ADDRESS])
        assertEquals(SystemContactOpKind.UPDATE, updateAllOps[3].kind)
        assertEquals("NEXA Labs", updateAllOps[3].values[ContactsContract.CommonDataKinds.Organization.COMPANY])
        assertEquals(SystemContactOpKind.INSERT, updateAllOps[4].kind)
        assertEquals("Trusted friend", updateAllOps[4].values[ContactsContract.CommonDataKinds.Note.NOTE])

        val deleteClearedOptionalOps = SystemContactEditor.buildUpdateOpSpecs(
            request = SystemContactUpdateRequest(
                rawContactId = 77L,
                displayName = "Rohan",
                primaryPhone = "+919988776655",
                email = "",
                company = "",
                notes = ""
            ),
            existingIds = ExistingContactDataIds(
                structuredNameDataId = 10L,
                primaryPhoneDataId = 11L,
                primaryEmailDataId = 12L,
                organizationDataId = 13L,
                noteDataId = 14L
            )
        )

        assertEquals(5, deleteClearedOptionalOps.size)
        assertEquals(SystemContactOpKind.UPDATE, deleteClearedOptionalOps[0].kind)
        assertEquals(SystemContactOpKind.UPDATE, deleteClearedOptionalOps[1].kind)
        assertEquals(SystemContactOpKind.DELETE, deleteClearedOptionalOps[2].kind)
        assertEquals(SystemContactOpKind.DELETE, deleteClearedOptionalOps[3].kind)
        assertEquals(SystemContactOpKind.DELETE, deleteClearedOptionalOps[4].kind)

        assertEquals(ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, updateAllOps[0].mimeType)
        assertEquals(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, updateAllOps[1].mimeType)
        assertEquals(ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE, updateAllOps[2].mimeType)
        assertEquals(ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE, updateAllOps[3].mimeType)
        assertEquals(ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE, updateAllOps[4].mimeType)
        assertEquals(77L, updateAllOps[2].rawContactId)
        assertEquals(10L, updateAllOps[0].existingDataId)
    }
}
