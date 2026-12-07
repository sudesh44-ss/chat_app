package com.nexa.app.core.demo

import android.util.Log
import com.nexa.app.core.config.AppLaunchConfig
import com.nexa.app.data.local.NexaDatabase
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.MessageEntity
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.TransportType

/**
 * Isolated, idempotent local development-only data seeder for NEXA.
 *
 * Populates:
 * 1. Personal demo conversation ("Demo Contact", subtitle "Personal conversation • Testing", snippet "Hey! Welcome to NEXA.").
 * 2. Group demo conversation ("Demo Group", subtitle "Group conversation • Testing", snippet "Welcome everyone!").
 *
 * STRICT INVARIANTS:
 * - Active during development / testing or when [AppLaunchConfig.isBypassAuthToHomeScreenEnabled] is true.
 * - Entirely offline: zero cloud upload, zero network calls, zero sync to Supabase.
 * - Idempotent: checks for existing records before insertion.
 */
object DemoDataSeeder {

    private const val TAG = "DemoDataSeeder"

    const val DEMO_PERSONAL_CONVERSATION_ID = "demo_personal_contact"
    const val DEMO_PERSONAL_PARTICIPANT_NX_ID = "NX-DEMO-CONTACT"
    const val DEMO_PERSONAL_PARTICIPANT_NAME = "Demo Contact"

    const val DEMO_GROUP_CONVERSATION_ID = "demo_group_testing"
    const val DEMO_GROUP_PARTICIPANT_NX_ID = "NX-DEMO-GROUP"
    const val DEMO_GROUP_PARTICIPANT_NAME = "Demo Group"

    const val DEMO_GROUP_NEXA_CORE_ID = "demo_group_nexa_core"
    const val DEMO_GROUP_NEXA_CORE_NAME = "NEXA Core Team"

    const val DEMO_GROUP_COLLEGE_ID = "demo_group_college_friends"
    const val DEMO_GROUP_COLLEGE_NAME = "College Friends"

    const val DEMO_MEMBER_RAHUL_NX_ID = "NX-DEMO-RAHUL"
    const val DEMO_MEMBER_PRIYA_NX_ID = "NX-DEMO-PRIYA"
    const val DEMO_MEMBER_AMIT_NX_ID = "NX-DEMO-AMIT"
    const val DEMO_MEMBER_NEHA_NX_ID = "NX-DEMO-NEHA"
    const val DEMO_MEMBER_VIKRAM_NX_ID = "NX-DEMO-VIKRAM"
    const val DEMO_MEMBER_SAM_NX_ID = "NX-DEMO-SAM"

    fun getInMemoryDemoConversations(): List<com.nexa.app.domain.model.ChatConversation> {
        val now = System.currentTimeMillis()
        return listOf(
            com.nexa.app.domain.model.ChatConversation(
                conversationId = DEMO_PERSONAL_CONVERSATION_ID,
                participantNxId = DEMO_PERSONAL_PARTICIPANT_NX_ID,
                participantName = DEMO_PERSONAL_PARTICIPANT_NAME,
                lastMessageText = "Hey! Welcome to NEXA.",
                lastMessageTimestamp = now - 60_000,
                unreadCount = 0
            ),
            com.nexa.app.domain.model.ChatConversation(
                conversationId = DEMO_GROUP_NEXA_CORE_ID,
                participantNxId = DEMO_GROUP_NEXA_CORE_ID,
                participantName = DEMO_GROUP_NEXA_CORE_NAME,
                lastMessageText = "Next release v2.4 looks great! 🚀",
                lastMessageTimestamp = now - 20_000,
                unreadCount = 0
            ),
            com.nexa.app.domain.model.ChatConversation(
                conversationId = DEMO_GROUP_COLLEGE_ID,
                participantNxId = DEMO_GROUP_COLLEGE_ID,
                participantName = DEMO_GROUP_COLLEGE_NAME,
                lastMessageText = "Who is free this weekend?",
                lastMessageTimestamp = now - 40_000,
                unreadCount = 0
            )
        )
    }

    suspend fun seedDemoConversations(database: NexaDatabase) {
        seedDemoConversations(
            chatDao = database.chatDao(),
            messageDao = database.messageDao(),
            contactDao = database.contactDao(),
            fileTransferDao = database.fileTransferDao(),
            userDao = database.userDao(),
            chatMemberDao = database.chatMemberDao()
        )
    }

    suspend fun seedDemoConversations(
        chatDao: com.nexa.app.data.local.dao.ChatDao,
        messageDao: com.nexa.app.data.local.dao.MessageDao,
        contactDao: com.nexa.app.data.local.dao.ContactDao,
        fileTransferDao: com.nexa.app.data.local.dao.FileTransferDao? = null,
        userDao: com.nexa.app.data.local.dao.UserDao? = null,
        chatMemberDao: com.nexa.app.data.local.dao.ChatMemberDao? = null
    ) {
        if (!com.nexa.app.BuildConfig.DEBUG && !AppLaunchConfig.isBypassAuthToHomeScreenEnabled) {
            Log.d(TAG, "Neither debug nor bypass mode active; skipping demo data seeding")
            return
        }

        try {
            val now = System.currentTimeMillis()

            // 0a. Seed active local user profile ONLY if development auth bypass is active and no real user exists
            try {
                if (userDao != null) {
                    val hasRealUser = userDao.countVerifiedUsers() > 0
                    if (hasRealUser) {
                        userDao.deleteDemoProfile()
                    } else if (AppLaunchConfig.isBypassAuthToHomeScreenEnabled && userDao.getLocalProfile() == null) {
                        userDao.saveUserProfile(
                            com.nexa.app.data.local.entity.UserEntity(
                                nxId = "NX-DEV-USER",
                                fullName = "You",
                                phoneNumber = "+1234567890",
                                age = 25,
                                gender = "O",
                                bio = "NEXA Encrypted Vault",
                                publicKeyHex = "00".repeat(32),
                                isVerified = true
                            )
                        )
                        Log.d(TAG, "Successfully seeded Dev Local User Profile (NX-DEV-USER)")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Local user profile seeding ignored: ${e.message}")
            }

            // 0. Clean up legacy obsolete demo chat if present
            try {
                val legacyAlex = chatDao.getChatById("demo_personal_alex")
                if (legacyAlex != null) {
                    chatDao.deleteChat("demo_personal_alex")
                }
                val legacyGroup = chatDao.getChatById(DEMO_GROUP_CONVERSATION_ID)
                if (legacyGroup != null) {
                    chatDao.deleteChat(DEMO_GROUP_CONVERSATION_ID)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Legacy demo cleanup ignored: ${e.message}")
            }

            // 1. Seed Contacts (Demo Contact, Rahul, Priya, Amit, Neha, Vikram, Sam)
            // Note: Sam is intentionally kept without a phone number (QR/NX-ID peer) so SMS (No number) gate can be verified.
            val demoContacts = listOf(
                ContactEntity(
                    nxId = DEMO_PERSONAL_PARTICIPANT_NX_ID,
                    displayName = DEMO_PERSONAL_PARTICIPANT_NAME,
                    publicKeyHex = "00".repeat(32),
                    customNickname = "Demo",
                    phoneNumber = "+15550101001",
                    isPhoneInLocalAddressBook = true,
                    isPhoneSharedByPeer = true,
                    connectionSource = "ADDRESS_BOOK",
                    status = ContactStatus.MUTUAL_FRIEND,
                    createdAtTimestamp = now - 3600_000
                ),
                ContactEntity(
                    nxId = DEMO_MEMBER_RAHUL_NX_ID,
                    displayName = "Rahul Sharma",
                    publicKeyHex = "01".repeat(32),
                    customNickname = "Rahul",
                    phoneNumber = "+919876543210",
                    isPhoneInLocalAddressBook = true,
                    isPhoneSharedByPeer = true,
                    connectionSource = "ADDRESS_BOOK",
                    status = ContactStatus.MUTUAL_FRIEND,
                    createdAtTimestamp = now - 3600_000
                ),
                ContactEntity(
                    nxId = DEMO_MEMBER_PRIYA_NX_ID,
                    displayName = "Priya Patel",
                    publicKeyHex = "02".repeat(32),
                    customNickname = "Priya",
                    phoneNumber = "+919876543211",
                    isPhoneSharedByPeer = true,
                    connectionSource = "QR",
                    status = ContactStatus.MUTUAL_FRIEND,
                    createdAtTimestamp = now - 3600_000
                ),
                ContactEntity(
                    nxId = DEMO_MEMBER_AMIT_NX_ID,
                    displayName = "Amit Verma",
                    publicKeyHex = "03".repeat(32),
                    customNickname = "Amit",
                    phoneNumber = "+919876543212",
                    isPhoneInLocalAddressBook = true,
                    isPhoneSharedByPeer = true,
                    connectionSource = "ADDRESS_BOOK",
                    status = ContactStatus.MUTUAL_FRIEND,
                    createdAtTimestamp = now - 3600_000
                ),
                ContactEntity(
                    nxId = DEMO_MEMBER_NEHA_NX_ID,
                    displayName = "Neha Gupta",
                    publicKeyHex = "04".repeat(32),
                    customNickname = "Neha",
                    phoneNumber = "+919876543213",
                    isPhoneSharedByPeer = true,
                    connectionSource = "QR",
                    status = ContactStatus.MUTUAL_FRIEND,
                    createdAtTimestamp = now - 3600_000
                ),
                ContactEntity(
                    nxId = DEMO_MEMBER_VIKRAM_NX_ID,
                    displayName = "Vikram Singh",
                    publicKeyHex = "05".repeat(32),
                    customNickname = "Vikram",
                    phoneNumber = "+919876543214",
                    isPhoneInLocalAddressBook = true,
                    isPhoneSharedByPeer = true,
                    connectionSource = "ADDRESS_BOOK",
                    status = ContactStatus.MUTUAL_FRIEND,
                    createdAtTimestamp = now - 3600_000
                ),
                ContactEntity(
                    nxId = DEMO_MEMBER_SAM_NX_ID,
                    displayName = "Sam",
                    publicKeyHex = "06".repeat(32),
                    customNickname = "Sam",
                    phoneNumber = null,
                    isPhoneInLocalAddressBook = false,
                    isPhoneSharedByPeer = false,
                    connectionSource = "QR",
                    status = ContactStatus.MUTUAL_FRIEND,
                    createdAtTimestamp = now - 3600_000
                )
            )

            for (contact in demoContacts) {
                val existing = contactDao.getContact(contact.nxId)
                if (existing == null) {
                    contactDao.upsertContact(contact)
                } else if (existing.phoneNumber.isNullOrBlank() && !contact.phoneNumber.isNullOrBlank()) {
                    contactDao.upsertContact(
                        existing.copy(
                            phoneNumber = contact.phoneNumber,
                            isPhoneInLocalAddressBook = contact.isPhoneInLocalAddressBook,
                            isPhoneSharedByPeer = contact.isPhoneSharedByPeer,
                            connectionSource = contact.connectionSource
                        )
                    )
                }
            }

            // 2. Seed Personal Demo Conversation ("Demo Contact")
            val existingPersonalChat = chatDao.getChatById(DEMO_PERSONAL_CONVERSATION_ID)
            if (existingPersonalChat == null || existingPersonalChat.participantName != DEMO_PERSONAL_PARTICIPANT_NAME) {
                val personalChat = ChatEntity(
                    conversationId = DEMO_PERSONAL_CONVERSATION_ID,
                    participantNxId = DEMO_PERSONAL_PARTICIPANT_NX_ID,
                    participantName = DEMO_PERSONAL_PARTICIPANT_NAME,
                    lastMessageText = "Hey! Welcome to NEXA.",
                    lastMessageTimestamp = now - 60_000,
                    unreadCount = 0
                )
                chatDao.upsertChat(personalChat)

                val personalMessages = listOf(
                    MessageEntity(
                        packetId = "demo_contact_msg_1",
                        conversationId = DEMO_PERSONAL_CONVERSATION_ID,
                        senderNxId = DEMO_PERSONAL_PARTICIPANT_NX_ID,
                        recipientNxId = "NX-ANONYMOUS",
                        plainTextContent = "This is a local end-to-end encrypted demo chat.",
                        status = MessageStatus.READ.name,
                        timestamp = now - 180_000,
                        isOutgoing = false,
                        transportType = TransportType.INTERNET.name
                    ),
                    MessageEntity(
                        packetId = "demo_contact_msg_2",
                        conversationId = DEMO_PERSONAL_CONVERSATION_ID,
                        senderNxId = "NX-ANONYMOUS",
                        recipientNxId = DEMO_PERSONAL_PARTICIPANT_NX_ID,
                        plainTextContent = "Great! The local SQLite vault is working cleanly.",
                        status = MessageStatus.DELIVERED.name,
                        timestamp = now - 120_000,
                        isOutgoing = true,
                        transportType = TransportType.INTERNET.name
                    ),
                    MessageEntity(
                        packetId = "demo_contact_msg_3",
                        conversationId = DEMO_PERSONAL_CONVERSATION_ID,
                        senderNxId = DEMO_PERSONAL_PARTICIPANT_NX_ID,
                        recipientNxId = "NX-ANONYMOUS",
                        plainTextContent = "Hey! Welcome to NEXA.",
                        status = MessageStatus.DELIVERED.name,
                        timestamp = now - 60_000,
                        isOutgoing = false,
                        transportType = TransportType.INTERNET.name
                    )
                )

                for (msg in personalMessages) {
                    messageDao.insertMessageIfNotExists(msg)
                }

                // Seed Demo File Transfers for Media Explorer testing
                fileTransferDao?.let { ftDao ->
                    if (ftDao.getTransfersForConversation(DEMO_PERSONAL_CONVERSATION_ID).isEmpty()) {
                        val demoTransfers = listOf(
                            com.nexa.app.data.local.entity.TransferEntity(
                                transferId = 1001L,
                                conversationId = DEMO_PERSONAL_CONVERSATION_ID,
                                fileName = "nature_wallpaper.jpg",
                                fileSizeBytes = 2_450_000L,
                                localUri = "android.resource://com.nexa.app/drawable/ic_nexa_image",
                                fileHash = "hash_demo_img_1",
                                chunksCompleted = 10,
                                totalChunks = 10,
                                status = "COMPLETED",
                                isIncoming = false,
                                timestamp = now - 150_000,
                                caption = "4K Sunset in the valley 🏔️"
                            ),
                            com.nexa.app.data.local.entity.TransferEntity(
                                transferId = 1002L,
                                conversationId = DEMO_PERSONAL_CONVERSATION_ID,
                                fileName = "team_presentation.mp4",
                                fileSizeBytes = 18_200_000L,
                                localUri = "android.resource://com.nexa.app/drawable/ic_nexa_video",
                                fileHash = "hash_demo_vid_1",
                                chunksCompleted = 50,
                                totalChunks = 50,
                                status = "COMPLETED",
                                isIncoming = true,
                                timestamp = now - 130_000,
                                caption = "Weekly sync recording with architecture breakdown"
                            ),
                            com.nexa.app.data.local.entity.TransferEntity(
                                transferId = 1003L,
                                conversationId = DEMO_PERSONAL_CONVERSATION_ID,
                                fileName = "NEXA_Protocol_Architecture.pdf",
                                fileSizeBytes = 4_850_000L,
                                localUri = "android.resource://com.nexa.app/drawable/ic_nexa_file",
                                fileHash = "hash_demo_doc_1",
                                chunksCompleted = 20,
                                totalChunks = 20,
                                status = "COMPLETED",
                                isIncoming = false,
                                timestamp = now - 90_000,
                                caption = "Confidential protocol spec & security model"
                            ),
                            com.nexa.app.data.local.entity.TransferEntity(
                                transferId = 1004L,
                                conversationId = DEMO_PERSONAL_CONVERSATION_ID,
                                fileName = "release_vault_backup.zip",
                                fileSizeBytes = 32_100_000L,
                                localUri = "android.resource://com.nexa.app/drawable/ic_nexa_storage",
                                fileHash = "hash_demo_zip_1",
                                chunksCompleted = 80,
                                totalChunks = 80,
                                status = "COMPLETED",
                                isIncoming = true,
                                timestamp = now - 45_000,
                                caption = "Encrypted key store backup"
                            )
                        )
                        for (tr in demoTransfers) {
                            ftDao.insertTransfer(tr)
                        }
                    }
                }
                Log.i(TAG, "Successfully seeded Personal Demo Conversation ($DEMO_PERSONAL_CONVERSATION_ID)")
            }

            // 3. Seed Demo Group 1: "NEXA Core Team" (Admin Demo)
            val existingCoreGroup = chatDao.getChatById(DEMO_GROUP_NEXA_CORE_ID)
            if (existingCoreGroup == null || existingCoreGroup.participantName != DEMO_GROUP_NEXA_CORE_NAME) {
                val coreGroupChat = ChatEntity(
                    conversationId = DEMO_GROUP_NEXA_CORE_ID,
                    participantNxId = DEMO_GROUP_NEXA_CORE_ID,
                    participantName = DEMO_GROUP_NEXA_CORE_NAME,
                    lastMessageText = "Next release v2.4 looks great! 🚀",
                    lastMessageTimestamp = now - 20_000,
                    unreadCount = 0,
                    chatType = "GROUP",
                    about = "Official development & architecture team for NEXA protocol."
                )
                chatDao.upsertChat(coreGroupChat)

                val coreMessages = listOf(
                    MessageEntity(
                        packetId = "demo_core_msg_1",
                        conversationId = DEMO_GROUP_NEXA_CORE_ID,
                        senderNxId = DEMO_MEMBER_RAHUL_NX_ID,
                        recipientNxId = DEMO_GROUP_NEXA_CORE_ID,
                        plainTextContent = "Architecture review for v2.4 E2EE protocol is scheduled at 4 PM.",
                        status = MessageStatus.READ.name,
                        timestamp = now - 150_000,
                        isOutgoing = false,
                        transportType = TransportType.INTERNET.name
                    ),
                    MessageEntity(
                        packetId = "demo_core_msg_2",
                        conversationId = DEMO_GROUP_NEXA_CORE_ID,
                        senderNxId = DEMO_MEMBER_AMIT_NX_ID,
                        recipientNxId = DEMO_GROUP_NEXA_CORE_ID,
                        plainTextContent = "Benchmarking DTN mesh transfer rates on local nodes now.",
                        status = MessageStatus.READ.name,
                        timestamp = now - 90_000,
                        isOutgoing = false,
                        transportType = TransportType.DTN_MESH.name
                    ),
                    MessageEntity(
                        packetId = "demo_core_msg_3",
                        conversationId = DEMO_GROUP_NEXA_CORE_ID,
                        senderNxId = DEMO_MEMBER_NEHA_NX_ID,
                        recipientNxId = DEMO_GROUP_NEXA_CORE_ID,
                        plainTextContent = "Next release v2.4 looks great! 🚀",
                        status = MessageStatus.DELIVERED.name,
                        timestamp = now - 20_000,
                        isOutgoing = false,
                        transportType = TransportType.INTERNET.name
                    )
                )

                for (msg in coreMessages) {
                    messageDao.insertMessageIfNotExists(msg)
                }

                chatMemberDao?.let { cmDao ->
                    val myProfile = userDao?.getLocalProfile()
                    val myNxId = myProfile?.nxId ?: "NX-DEV-USER"
                    val members = listOf(
                        com.nexa.app.data.local.entity.ChatMemberEntity(
                            chatId = DEMO_GROUP_NEXA_CORE_ID,
                            userNxId = myNxId,
                            role = com.nexa.app.core.group.GroupConfig.ROLE_ADMIN,
                            joinedAt = now - 3600_000
                        ),
                        com.nexa.app.data.local.entity.ChatMemberEntity(
                            chatId = DEMO_GROUP_NEXA_CORE_ID,
                            userNxId = DEMO_MEMBER_RAHUL_NX_ID,
                            role = com.nexa.app.core.group.GroupConfig.ROLE_ADMIN,
                            joinedAt = now - 3600_000
                        ),
                        com.nexa.app.data.local.entity.ChatMemberEntity(
                            chatId = DEMO_GROUP_NEXA_CORE_ID,
                            userNxId = DEMO_MEMBER_AMIT_NX_ID,
                            role = com.nexa.app.core.group.GroupConfig.ROLE_MEMBER,
                            joinedAt = now - 3600_000
                        ),
                        com.nexa.app.data.local.entity.ChatMemberEntity(
                            chatId = DEMO_GROUP_NEXA_CORE_ID,
                            userNxId = DEMO_MEMBER_NEHA_NX_ID,
                            role = com.nexa.app.core.group.GroupConfig.ROLE_MEMBER,
                            joinedAt = now - 3600_000
                        )
                    )
                    for (m in members) {
                        cmDao.upsertMember(m)
                    }
                }
                Log.i(TAG, "Successfully seeded Demo Group 1: NEXA Core Team ($DEMO_GROUP_NEXA_CORE_ID)")
            }

            // 4. Seed Demo Group 2: "College Friends" (Member Demo)
            val existingCollegeGroup = chatDao.getChatById(DEMO_GROUP_COLLEGE_ID)
            if (existingCollegeGroup == null || existingCollegeGroup.participantName != DEMO_GROUP_COLLEGE_NAME) {
                val collegeGroupChat = ChatEntity(
                    conversationId = DEMO_GROUP_COLLEGE_ID,
                    participantNxId = DEMO_GROUP_COLLEGE_ID,
                    participantName = DEMO_GROUP_COLLEGE_NAME,
                    lastMessageText = "Who is free this weekend?",
                    lastMessageTimestamp = now - 40_000,
                    unreadCount = 0,
                    chatType = "GROUP",
                    about = "Weekend hangouts, study syncs, and coding meetups."
                )
                chatDao.upsertChat(collegeGroupChat)

                val collegeMessages = listOf(
                    MessageEntity(
                        packetId = "demo_college_msg_1",
                        conversationId = DEMO_GROUP_COLLEGE_ID,
                        senderNxId = DEMO_MEMBER_PRIYA_NX_ID,
                        recipientNxId = DEMO_GROUP_COLLEGE_ID,
                        plainTextContent = "Hey everyone! Welcome to the group chat.",
                        status = MessageStatus.READ.name,
                        timestamp = now - 180_000,
                        isOutgoing = false,
                        transportType = TransportType.INTERNET.name
                    ),
                    MessageEntity(
                        packetId = "demo_college_msg_2",
                        conversationId = DEMO_GROUP_COLLEGE_ID,
                        senderNxId = DEMO_MEMBER_VIKRAM_NX_ID,
                        recipientNxId = DEMO_GROUP_COLLEGE_ID,
                        plainTextContent = "Are we meeting up near the campus library tomorrow?",
                        status = MessageStatus.READ.name,
                        timestamp = now - 110_000,
                        isOutgoing = false,
                        transportType = TransportType.INTERNET.name
                    ),
                    MessageEntity(
                        packetId = "demo_college_msg_3",
                        conversationId = DEMO_GROUP_COLLEGE_ID,
                        senderNxId = DEMO_MEMBER_RAHUL_NX_ID,
                        recipientNxId = DEMO_GROUP_COLLEGE_ID,
                        plainTextContent = "Who is free this weekend?",
                        status = MessageStatus.DELIVERED.name,
                        timestamp = now - 40_000,
                        isOutgoing = false,
                        transportType = TransportType.INTERNET.name
                    )
                )

                for (msg in collegeMessages) {
                    messageDao.insertMessageIfNotExists(msg)
                }

                chatMemberDao?.let { cmDao ->
                    val myProfile = userDao?.getLocalProfile()
                    val myNxId = myProfile?.nxId ?: "NX-DEV-USER"
                    val members = listOf(
                        com.nexa.app.data.local.entity.ChatMemberEntity(
                            chatId = DEMO_GROUP_COLLEGE_ID,
                            userNxId = DEMO_MEMBER_RAHUL_NX_ID,
                            role = com.nexa.app.core.group.GroupConfig.ROLE_ADMIN,
                            joinedAt = now - 7200_000
                        ),
                        com.nexa.app.data.local.entity.ChatMemberEntity(
                            chatId = DEMO_GROUP_COLLEGE_ID,
                            userNxId = DEMO_MEMBER_PRIYA_NX_ID,
                            role = com.nexa.app.core.group.GroupConfig.ROLE_ADMIN,
                            joinedAt = now - 7200_000
                        ),
                        com.nexa.app.data.local.entity.ChatMemberEntity(
                            chatId = DEMO_GROUP_COLLEGE_ID,
                            userNxId = myNxId,
                            role = com.nexa.app.core.group.GroupConfig.ROLE_MEMBER,
                            joinedAt = now - 3600_000
                        ),
                        com.nexa.app.data.local.entity.ChatMemberEntity(
                            chatId = DEMO_GROUP_COLLEGE_ID,
                            userNxId = DEMO_MEMBER_VIKRAM_NX_ID,
                            role = com.nexa.app.core.group.GroupConfig.ROLE_MEMBER,
                            joinedAt = now - 3600_000
                        )
                    )
                    for (m in members) {
                        cmDao.upsertMember(m)
                    }
                }
                // Seed sample active Group Status Announcement (Section 9)
                com.nexa.app.core.group.GroupStatusManager.getInstance().postGroupStatus(
                    groupId = DEMO_GROUP_COLLEGE_ID,
                    groupName = DEMO_GROUP_COLLEGE_NAME,
                    senderNxId = DEMO_MEMBER_RAHUL_NX_ID,
                    senderName = "Rahul Sharma",
                    senderRole = com.nexa.app.core.group.GroupConfig.ROLE_ADMIN,
                    text = "Tomorrow meeting at 10 AM near campus library"
                )
                Log.i(TAG, "Successfully seeded Demo Group 2: College Friends ($DEMO_GROUP_COLLEGE_ID)")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error while seeding demo conversations", e)
        }
    }
}
