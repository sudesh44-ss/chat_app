package com.nexa.app.data.repository

import android.content.Context
import android.util.Log
import com.google.crypto.tink.subtle.X25519
import com.nexa.app.core.crypto.DoubleRatchetEngine
import com.nexa.app.core.crypto.Ed25519Signer
import com.nexa.app.core.crypto.PrekeyBundle
import com.nexa.app.core.crypto.ProofOfWorkEngine
import com.nexa.app.core.crypto.X3dhHandshakeEngine
import com.nexa.app.core.security.CryptoKeystoreManager
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.remote.api.HandshakeApi
import com.nexa.app.data.remote.dto.DispatchRequestDto
import com.nexa.app.domain.repository.ContactRepository
import com.nexa.app.domain.repository.NexaUserLookupResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.security.SecureRandom

/**
 * Production implementation of the Zero-Knowledge Contact Discovery and Anti-Spam Handshake Engine.
 */
class ContactRepositoryImpl(
    private val context: Context,
    private val contactDao: ContactDao,
    private val handshakeApi: HandshakeApi,
    private val secureStorage: SecureStorage,
    private val keystoreManager: CryptoKeystoreManager? = null,
    private val doubleRatchetEngine: DoubleRatchetEngine,
    private val authApiService: com.nexa.app.data.remote.api.AuthApiService = com.nexa.app.data.remote.api.AuthApiServiceImpl(),
    private val connectionApiService: com.nexa.app.data.remote.api.ConnectionApiService = com.nexa.app.data.remote.api.ConnectionApiServiceImpl(),
    private val chatDao: com.nexa.app.data.local.dao.ChatDao? = null,
    private val dhKeyPairProvider: (() -> Pair<ByteArray, String>)? = null,
    private val signingKeyPairProvider: (() -> Pair<ByteArray, String>)? = null,
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
    private val userDao: com.nexa.app.data.local.dao.UserDao? = null,
    private val notificationDispatcher: com.nexa.app.core.notification.NexaNotificationDispatcher? = null,
    private val activityNotificationRepository: com.nexa.app.domain.repository.ActivityNotificationRepository? = null
) : ContactRepository {

    companion object {
        private const val TAG = "ContactRepoImpl"
    }

    private val secureRandom = SecureRandom()
    private val notifiedIncomingNxIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val notifiedAcceptedKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val seenRestIncomingNxIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    var onConnectionAcceptedEvent: (suspend (peerNxId: String, peerName: String, isSelfAccepting: Boolean) -> Unit)? = null
    var onIncomingRequestNotified: ((senderNxId: String, senderName: String) -> Unit)? = null
    var onPeerAcceptedDrainOutbox: (suspend () -> Unit)? = null

    private fun notifyIncomingRequestIfFresh(senderNxId: String, senderName: String) {
        val cleanNxId = senderNxId.trim()
        if (cleanNxId.isBlank()) return
        if (!notifiedIncomingNxIds.add(cleanNxId.uppercase())) return
        val display = senderName.trim().ifBlank { cleanNxId }
        onIncomingRequestNotified?.invoke(cleanNxId, display)
        runCatching {
            notificationDispatcher?.postConnectionRequest(cleanNxId, display)
        }
    }

    private suspend fun notifyAcceptedIfFresh(
        peerNxId: String,
        peerName: String,
        isSelfAccepting: Boolean
    ) {
        val cleanNxId = peerNxId.trim()
        if (cleanNxId.isBlank()) return
        if (!notifiedAcceptedKeys.add("${cleanNxId.uppercase()}:$isSelfAccepting")) return
        val display = peerName.trim().ifBlank { cleanNxId }
        val hook = onConnectionAcceptedEvent
        if (hook != null) {
            runCatching { hook.invoke(cleanNxId, display, isSelfAccepting) }
        } else {
            activityNotificationRepository?.let { repo ->
                val id = "conn_acc_${cleanNxId.uppercase()}_${if (isSelfAccepting) "self" else "peer"}"
                val title = if (isSelfAccepting) {
                    "✓ Request Accepted"
                } else {
                    "🎉 $display accepted your request!"
                }
                val body = if (isSelfAccepting) {
                    "✓ Request Accepted · You are now connected with $display"
                } else {
                    "Tap Message to start chatting with $display ($cleanNxId)"
                }
                runCatching {
                    repo.postNotification(
                        com.nexa.app.data.local.entity.ActivityNotificationEntity(
                            id = id,
                            category = com.nexa.app.data.local.entity.ActivityCategory.REQUESTS,
                            subType = com.nexa.app.data.local.entity.ActivitySubType.CONNECTION_ACCEPTED,
                            peerNxId = cleanNxId,
                            title = title,
                            body = body,
                            isRead = isSelfAccepting,
                            actionState = com.nexa.app.data.local.entity.ActivityActionState.ACCEPTED,
                            createdAt = System.currentTimeMillis()
                        )
                    )
                }
            }
        }
    }

    override suspend fun sendFriendRequest(targetNxId: String, introMessage: String?): Result<Unit> = withContext(ioDispatcher) {
        try {
            val localNxId = secureStorage.getActiveNxId()
                ?: return@withContext Result.failure(IllegalStateException("No active NX-ID registered on device"))

            if (targetNxId.equals(localNxId, ignoreCase = true)) {
                return@withContext Result.failure(IllegalArgumentException("Cannot send connection request to self"))
            }

            // 1. Prevent duplicate requests if already mutual or pending
            val existing = contactDao.getContact(targetNxId)
            if (existing != null) {
                if (existing.status == ContactStatus.MUTUAL_FRIEND || existing.status == ContactStatus.CONTACT_VERIFIED) {
                    return@withContext Result.success(Unit)
                }
                if (existing.status == ContactStatus.REQUEST_SENT) {
                    val trimmedIntro = introMessage?.trim()?.take(256)?.takeIf { it.isNotBlank() }
                    if (trimmedIntro != null && existing.introMessage.isNullOrBlank()) {
                        contactDao.upsertContact(existing.copy(introMessage = trimmedIntro))
                    }
                    return@withContext Result.success(Unit)
                }
            }

            // 2. Fetch Recipient Prekey Bundle & attempt X3DH sealed mailbox dispatch
            var remotePubHex = existing?.publicKeyHex.orEmpty()
            var dispatchSuccess = false
            val mailboxResult = runCatching {
                val prekeyBundle = handshakeApi.getUserPrekey(targetNxId)
                remotePubHex = prekeyBundle.identityKeyHex.ifBlank { remotePubHex }

                // 3. Solve Client-Side Micro-PoW (~300ms compute)
                val timestamp = System.currentTimeMillis()
                val powDispatcher = if (ioDispatcher === Dispatchers.IO) Dispatchers.Default else ioDispatcher
                val nonce = withContext(powDispatcher) {
                    ProofOfWorkEngine.solve(targetNxId, timestamp)
                }

                // 4. Retrieve or Generate Local Keys
                val (dhPrivKey, dhPubKeyHex) = getOrCreateIdentityDhKeyPair()
                val (signPrivKey, _) = getOrCreateIdentitySigningKeyPair()
                val localDisplayName = userDao?.getLocalProfile()?.fullName?.takeIf { it.isNotBlank() } ?: localNxId

                // 5. Assemble X3DH Envelope with Ed25519 Signature
                val envelope = X3dhHandshakeEngine.buildInitialEnvelope(
                    senderNxId = localNxId,
                    senderDisplayName = localDisplayName,
                    introMessage = introMessage ?: "Hey! Let's connect on NEXA.",
                    senderIdentityPrivateKey = dhPrivKey,
                    senderIdentityPublicKeyHex = dhPubKeyHex,
                    senderSigningPrivateKey = signPrivKey,
                    recipientPrekey = prekeyBundle,
                    powNonce = nonce,
                    powTimestamp = timestamp,
                    isAccept = false
                )

                handshakeApi.dispatchHandshake(
                    DispatchRequestDto(
                        recipientNxId = targetNxId,
                        encryptedEnvelope = envelope.toJson(),
                        powTimestamp = timestamp,
                        powNonce = nonce
                    )
                )
            }
            dispatchSuccess = mailboxResult.getOrDefault(false)

            // 6. Record State in Local SQLCipher Room DB as REQUEST_SENT (resolving 3-tier human name)
            val existingChat = chatDao?.getChatByParticipant(targetNxId)
            val needsLookupName = isPlaceholderDisplayName(existing?.displayName, targetNxId) &&
                isPlaceholderDisplayName(existingChat?.participantName, targetNxId)
            val remoteProfile = if (needsLookupName) {
                lookupUserOnNexa(targetNxId, null) as? NexaUserLookupResult.Found
            } else {
                null
            }
            val matchedLocalDevice = if (existing?.deviceContactName.isNullOrBlank()) {
                findMatchedDeviceContact(targetNxId, remoteProfile?.phoneNumber ?: existing?.phoneNumber)
            } else {
                null
            }
            val preservedDisplayName = remoteProfile?.displayName?.takeUnless { isPlaceholderDisplayName(it, targetNxId) }
                ?: existing?.displayName?.takeUnless { isPlaceholderDisplayName(it, targetNxId) }
                ?: existingChat?.participantName?.takeUnless { isPlaceholderDisplayName(it, targetNxId) }
                ?: targetNxId
            val resolvedAvatar = existing?.nexaAvatarUrl ?: remoteProfile?.avatarUrl ?: existingChat?.avatarUrl
            val newContact = ContactEntity(
                nxId = targetNxId,
                displayName = preservedDisplayName,
                publicKeyHex = remotePubHex.ifBlank { remoteProfile?.publicKeyHex.orEmpty() },
                introMessage = introMessage,
                status = ContactStatus.REQUEST_SENT,
                customNickname = existing?.customNickname,
                deviceContactName = existing?.deviceContactName ?: matchedLocalDevice?.displayName,
                phoneNumber = existing?.phoneNumber ?: matchedLocalDevice?.normalizedNumber ?: remoteProfile?.phoneNumber,
                isPhoneInLocalAddressBook = existing?.isPhoneInLocalAddressBook == true || matchedLocalDevice != null,
                isPhoneSharedByPeer = existing?.isPhoneSharedByPeer == true || remoteProfile?.isPhoneSharedByPeer == true,
                connectionSource = existing?.connectionSource ?: "NX_ID",
                avatarLocalPath = existing?.avatarLocalPath,
                deviceContactPhotoUri = existing?.deviceContactPhotoUri ?: matchedLocalDevice?.avatarUri,
                nexaAvatarUrl = resolvedAvatar
            )

            // 8. Register connection request in backend graph if session is active
            var restSuccess = false
            val sessionToken = secureStorage.getAuthToken() ?: secureStorage.getSessionToken()
            if (!sessionToken.isNullOrBlank()) {
                val restResult = runCatching {
                    connectionApiService.sendRequest(sessionToken, targetNxId, introMessage)
                }.getOrNull()
                if (restResult?.isSuccess == true) {
                    restSuccess = true
                } else {
                    val msg = restResult?.exceptionOrNull()?.message.orEmpty()
                    if (msg.contains("already", ignoreCase = true) || msg.contains("409")) {
                        restSuccess = true
                    }
                }
            }

            if (!dispatchSuccess && !restSuccess) {
                val cause = mailboxResult.exceptionOrNull()
                return@withContext Result.failure(cause ?: IllegalStateException("Server failed to route handshake envelope"))
            }

            contactDao.upsertContact(newContact)
            syncChatParticipantDisplayName(newContact)
            ensureOutgoingPendingChatRow(newContact)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun acceptFriendRequest(contact: ContactEntity): Result<Unit> = withContext(ioDispatcher) {
        try {
            val localNxId = secureStorage.getActiveNxId()
                ?: return@withContext Result.failure(IllegalStateException("No active NX-ID registered"))

            // 1. Update Local DB Status to MUTUAL_FRIEND (resolving registered/device name if needed)
            val prekeyBundle = runCatching { handshakeApi.getUserPrekey(contact.nxId) }.getOrNull()
            val resolvedRemotePubHex = contact.publicKeyHex
                .takeIf { it.length == 64 }
                ?: prekeyBundle?.identityKeyHex?.takeIf { it.length == 64 }
                ?: contact.publicKeyHex
            val updatedAcceptContact = enrichContactMetadataIfPlaceholder(
                contact.copy(
                    status = ContactStatus.MUTUAL_FRIEND,
                    publicKeyHex = resolvedRemotePubHex
                )
            )
            contactDao.upsertContact(updatedAcceptContact)
            syncChatParticipantDisplayName(updatedAcceptContact)

            // 2. Accept request in backend connection graph
            val sessionToken = getSessionToken()
            if (sessionToken.isNotEmpty()) {
                runCatching {
                    val incomingRes = connectionApiService.getIncomingRequests(sessionToken)
                    val matchingReq = incomingRes.getOrNull()?.find { it.senderNxId.equals(contact.nxId, ignoreCase = true) }
                    if (matchingReq != null) {
                        connectionApiService.acceptRequest(sessionToken, matchingReq.id)
                    }
                }
            }

            // 3. Unlock Initial Double Ratchet Session & dispatch encrypted ACCEPT mailbox packet (best effort)
            if (prekeyBundle != null && resolvedRemotePubHex.length == 64) {
                runCatching {
                    val (dhPrivKey, dhPubKeyHex) = getOrCreateIdentityDhKeyPair()
                    val (signPrivKey, _) = getOrCreateIdentitySigningKeyPair()
                    val localPub = fromHex(dhPubKeyHex)
                    val remotePub = fromHex(resolvedRemotePubHex)
                    doubleRatchetEngine.initBilateralSession(contact.nxId, dhPrivKey, localPub, remotePub)

                    val timestamp = System.currentTimeMillis()
                    val powDispatcher = if (ioDispatcher === Dispatchers.IO) Dispatchers.Default else ioDispatcher
                    val nonce = withContext(powDispatcher) {
                        ProofOfWorkEngine.solve(contact.nxId, timestamp)
                    }
                    val localDisplayName = userDao?.getLocalProfile()?.fullName?.takeIf { it.isNotBlank() } ?: localNxId
                    val acceptEnvelope = X3dhHandshakeEngine.buildInitialEnvelope(
                        senderNxId = localNxId,
                        senderDisplayName = localDisplayName,
                        introMessage = "Connection accepted",
                        senderIdentityPrivateKey = dhPrivKey,
                        senderIdentityPublicKeyHex = dhPubKeyHex,
                        senderSigningPrivateKey = signPrivKey,
                        recipientPrekey = prekeyBundle,
                        powNonce = nonce,
                        powTimestamp = timestamp,
                        isAccept = true
                    )
                    handshakeApi.dispatchHandshake(
                        DispatchRequestDto(
                            recipientNxId = contact.nxId,
                            encryptedEnvelope = acceptEnvelope.toJson(),
                            powTimestamp = timestamp,
                            powNonce = nonce
                        )
                    )
                }
            }

            notifyAcceptedIfFresh(
                peerNxId = updatedAcceptContact.nxId,
                peerName = updatedAcceptContact.effectiveDisplayName,
                isSelfAccepting = true
            )

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun rejectOrBlockContact(nxId: String, block: Boolean): Result<Unit> = withContext(ioDispatcher) {
        try {
            val existingContact = contactDao.getContact(nxId)
            val restoreStatus = existingContact?.status ?: ContactStatus.MUTUAL_FRIEND

            if (block) {
                contactDao.updateStatus(nxId, ContactStatus.BLOCKED)
            } else {
                val fallbackStatus = when (restoreStatus) {
                    ContactStatus.BLOCKED -> ContactStatus.MUTUAL_FRIEND
                    else -> restoreStatus
                }
                if (existingContact != null) {
                    contactDao.updateStatus(nxId, fallbackStatus)
                }
            }

            // Synchronize with backend connection graph if authenticated
            val sessionToken = secureStorage.getAuthToken()
            if (!sessionToken.isNullOrBlank()) {
                if (block) {
                    connectionApiService.blockUser(sessionToken, nxId)
                } else {
                    val incomingRes = connectionApiService.getIncomingRequests(sessionToken)
                    val match = incomingRes.getOrNull()?.find { it.senderNxId == nxId }
                    if (match != null) {
                        connectionApiService.rejectRequest(sessionToken, match.id)
                    } else {
                        val outgoingRes = connectionApiService.getOutgoingRequests(sessionToken)
                        val outMatch = outgoingRes.getOrNull()?.find { it.recipientNxId == nxId }
                        if (outMatch != null) {
                            connectionApiService.cancelRequest(sessionToken, outMatch.id)
                        } else {
                            connectionApiService.removeConnection(sessionToken, nxId)
                        }
                    }
                }
            }

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun syncPendingRequests(): Int = withContext(ioDispatcher) {
        val localNxId = secureStorage.getActiveNxId() ?: return@withContext 0

        try {
            var processed = 0

            // 1. Process X3DH envelopes from mailbox
            try {
                val envelopes = handshakeApi.getPendingRequests(localNxId)
                val (dhPrivKey, _) = getOrCreateIdentityDhKeyPair()
                val (signPrivKey, _) = getOrCreateIdentitySigningKeyPair()

                for (envelope in envelopes) {
                    // Check Local Blocklist: Silent Drop
                    val existing = contactDao.getContact(envelope.senderNxId)
                    if (existing != null && existing.status == ContactStatus.BLOCKED) {
                        continue
                    }

                    // Process Inbound Envelope (Anti-impersonation signature checked inside)
                    val senderSigningPub = fromHex(envelope.identityPublicKeyHex)
                    val payload = X3dhHandshakeEngine.processInboundEnvelope(
                        envelope = envelope,
                        recipientIdentityPrivateKey = dhPrivKey,
                        recipientSignedPrivateKey = dhPrivKey,
                        senderSigningPublicKey = senderSigningPub
                    ) ?: continue

                    if (envelope.isAccept) {
                        // Recipient accepted our request!
                        val resolvedAcceptName = payload.displayName.takeUnless { isPlaceholderDisplayName(it, envelope.senderNxId) }
                            ?: existing?.displayName?.takeUnless { isPlaceholderDisplayName(it, envelope.senderNxId) }
                        val wasPending = existing?.status != ContactStatus.MUTUAL_FRIEND &&
                            existing?.status != ContactStatus.CONTACT_VERIFIED
                        val finalPeerName = if (existing != null) {
                            val updatedContact = enrichContactMetadataIfPlaceholder(
                                existing.copy(
                                    status = ContactStatus.MUTUAL_FRIEND,
                                    displayName = resolvedAcceptName ?: existing.displayName
                                )
                            )
                            contactDao.upsertContact(updatedContact)
                            syncChatParticipantDisplayName(updatedContact)
                            promoteChatRowOnAccepted(updatedContact)
                            updatedContact.effectiveDisplayName
                        } else {
                            contactDao.updateStatus(envelope.senderNxId, ContactStatus.MUTUAL_FRIEND)
                            resolvedAcceptName ?: envelope.senderNxId
                        }
                        val remoteEphemeralPub = fromHex(envelope.ephemeralPublicKeyHex)
                        val (_, dhPubKeyHex) = getOrCreateIdentityDhKeyPair()
                        val localPub = fromHex(dhPubKeyHex)
                        doubleRatchetEngine.initBilateralSession(envelope.senderNxId, dhPrivKey, localPub, remoteEphemeralPub)
                        if (wasPending) {
                            notifyAcceptedIfFresh(envelope.senderNxId, finalPeerName, isSelfAccepting = false)
                            runCatching { onPeerAcceptedDrainOutbox?.invoke() }
                        }
                        processed++
                    } else {
                        // New Inbound Request
                        val initialDisplayName = payload.displayName.takeUnless { isPlaceholderDisplayName(it, payload.senderNxId) }
                            ?: payload.senderNxId
                        val newContact = enrichContactMetadataIfPlaceholder(
                            ContactEntity(
                                nxId = payload.senderNxId,
                                displayName = initialDisplayName,
                                publicKeyHex = envelope.identityPublicKeyHex,
                                introMessage = payload.introMessage,
                                status = ContactStatus.REQUEST_RECEIVED
                            )
                        )
                        contactDao.upsertContact(newContact)
                        if (existing == null || existing.status != ContactStatus.REQUEST_RECEIVED) {
                            notifyIncomingRequestIfFresh(newContact.nxId, newContact.effectiveDisplayName)
                        }
                        processed++
                    }
                }
            } catch (e: Exception) {
                // Mailbox sync error does not block REST sync
            }

            // 2. Synchronize REST Connection Graph
            val sessionToken = getSessionToken()
            if (sessionToken.isNotBlank()) {
                try {
                    val incomingResult = connectionApiService.getIncomingRequests(sessionToken)
                    val incomingItems = incomingResult.getOrNull()
                    if (incomingItems != null) {
                        val currentIds = incomingItems.map { it.senderNxId.uppercase() }.toSet()
                        val revokedIds = seenRestIncomingNxIds.filter { it !in currentIds }
                        for (revokedUpper in revokedIds) {
                            val stale = contactDao.getContact(revokedUpper)
                            if (stale != null && stale.status == ContactStatus.REQUEST_RECEIVED) {
                                contactDao.deleteContact(stale.nxId)
                            }
                            notifiedIncomingNxIds.remove(revokedUpper)
                            notificationDispatcher?.cancelConnectionRequestNotification(revokedUpper)
                            runCatching { activityNotificationRepository?.deleteNotification("req_in_local_$revokedUpper") }
                        }
                        seenRestIncomingNxIds.clear()
                        seenRestIncomingNxIds.addAll(currentIds)
                    }
                    incomingItems?.forEach { req ->
                        val existing = contactDao.getContact(req.senderNxId)
                        val incomingKey = req.profile?.effectiveDhKeyHex.orEmpty()
                        val serverName = req.profile?.displayName?.trim().orEmpty()
                        if (existing == null) {
                            val resolvedIncomingName = serverName.takeUnless { isPlaceholderDisplayName(it, req.senderNxId) } ?: req.senderNxId
                            contactDao.upsertContact(
                                ContactEntity(
                                    nxId = req.senderNxId,
                                    displayName = resolvedIncomingName,
                                    publicKeyHex = incomingKey,
                                    introMessage = req.introMessage,
                                    status = ContactStatus.REQUEST_RECEIVED,
                                    nexaAvatarUrl = req.profile?.avatarUrl
                                )
                            )
                            notifyIncomingRequestIfFresh(req.senderNxId, resolvedIncomingName)
                            processed++
                        } else {
                            val needsBetterName = isPlaceholderDisplayName(existing.displayName, existing.nxId) &&
                                !isPlaceholderDisplayName(serverName, existing.nxId)
                            val needsKey = existing.publicKeyHex.isBlank() && incomingKey.length == 64
                            val needsAvatar = existing.nexaAvatarUrl.isNullOrBlank() && !req.profile?.avatarUrl.isNullOrBlank()
                            if (needsBetterName || needsKey || needsAvatar) {
                                contactDao.upsertContact(
                                    existing.copy(
                                        displayName = if (needsBetterName) serverName else existing.displayName,
                                        publicKeyHex = if (needsKey) incomingKey else existing.publicKeyHex,
                                        nexaAvatarUrl = existing.nexaAvatarUrl ?: req.profile?.avatarUrl
                                    )
                                )
                            }
                        }
                    }

                    val connsResult = connectionApiService.getConnections(sessionToken)
                    connsResult.getOrNull()?.forEach { conn ->
                        val existing = contactDao.getContact(conn.nxId)
                        val peerDhKey = conn.effectiveDhKeyHex
                        val serverName = conn.displayName.trim()
                        if (existing == null) {
                            val created = ContactEntity(
                                nxId = conn.nxId,
                                displayName = serverName.takeUnless { isPlaceholderDisplayName(it, conn.nxId) } ?: conn.nxId,
                                publicKeyHex = peerDhKey,
                                status = ContactStatus.MUTUAL_FRIEND,
                                nexaAvatarUrl = conn.avatarUrl
                            )
                            contactDao.upsertContact(created)
                            syncChatParticipantDisplayName(created)
                            processed++
                        } else if (existing.status != ContactStatus.BLOCKED) {
                            val needsStatusUpdate = existing.status != ContactStatus.MUTUAL_FRIEND &&
                                existing.status != ContactStatus.CONTACT_VERIFIED
                            val hasNewerDhKey = !conn.dhKeyHex.isNullOrBlank() &&
                                conn.dhKeyHex.length == 64 &&
                                !existing.publicKeyHex.equals(conn.dhKeyHex, ignoreCase = true)
                            val needsBetterName = isPlaceholderDisplayName(existing.displayName, existing.nxId) &&
                                !isPlaceholderDisplayName(serverName, existing.nxId)
                            val needsKeyOrAvatar = (existing.publicKeyHex.isBlank() && peerDhKey.isNotBlank()) ||
                                hasNewerDhKey ||
                                (existing.nexaAvatarUrl.isNullOrBlank() && !conn.avatarUrl.isNullOrBlank())
                            if (needsStatusUpdate || needsKeyOrAvatar || needsBetterName) {
                                val updated = existing.copy(
                                    status = if (existing.status == ContactStatus.CONTACT_VERIFIED) {
                                        ContactStatus.CONTACT_VERIFIED
                                    } else {
                                        ContactStatus.MUTUAL_FRIEND
                                    },
                                    displayName = existing.displayName.takeUnless { isPlaceholderDisplayName(it, existing.nxId) }
                                        ?: serverName.takeUnless { isPlaceholderDisplayName(it, existing.nxId) }
                                        ?: existing.nxId,
                                    publicKeyHex = if (hasNewerDhKey) conn.dhKeyHex!! else existing.publicKeyHex.ifBlank { peerDhKey },
                                    nexaAvatarUrl = existing.nexaAvatarUrl ?: conn.avatarUrl
                                )
                                contactDao.upsertContact(updated)
                                syncChatParticipantDisplayName(updated)
                                if (existing.status == ContactStatus.REQUEST_SENT) {
                                    promoteChatRowOnAccepted(updated)
                                    notifyAcceptedIfFresh(
                                        peerNxId = updated.nxId,
                                        peerName = updated.effectiveDisplayName,
                                        isSelfAccepting = false
                                    )
                                    runCatching { onPeerAcceptedDrainOutbox?.invoke() }
                                }
                                if (needsStatusUpdate) processed++
                            }
                        }
                    }
                } catch (e: Exception) {
                    // Graceful degradation when network unavailable
                }
            }

            repairPlaceholderDisplayNames()
            processed
        } catch (e: Exception) {
            0
        }
    }

    override fun getContactsByStatus(status: ContactStatus): Flow<List<ContactEntity>> {
        return contactDao.getContactsByStatus(status)
            .catch { emit(emptyList()) }
            .flowOn(ioDispatcher)
    }

    override fun getPendingCount(): Flow<Int> {
        return contactDao.getPendingReceivedCount()
            .catch { emit(0) }
            .flowOn(ioDispatcher)
    }

    override fun getAllContacts(): Flow<List<ContactEntity>> {
        return contactDao.getAllContacts()
            .catch { emit(emptyList()) }
            .flowOn(ioDispatcher)
    }

    override suspend fun getContact(nxId: String): ContactEntity? {
        return contactDao.getContact(nxId)
    }

    override suspend fun setContactNickname(nxId: String, customNickname: String?): Result<Unit> = withContext(ioDispatcher) {
        try {
            val sanitized = customNickname?.trim()?.takeIf { it.isNotBlank() }
            contactDao.updateNickname(nxId, sanitized)
            val contact = contactDao.getContact(nxId)
            val effective = contact?.effectiveDisplayName ?: sanitized ?: nxId
            chatDao?.updateParticipantName(nxId, effective)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun updateAvatarUrl(nxId: String, avatarUrl: String?): Result<Unit> = withContext(ioDispatcher) {
        try {
            contactDao.updateAvatarUrl(nxId, avatarUrl)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override fun searchContacts(query: String): Flow<List<ContactEntity>> {
        return contactDao.searchContacts(query.trim())
            .catch { emit(emptyList()) }
            .flowOn(ioDispatcher)
    }

    // --- Keystore-Protected Key Pair Management ---

    private fun getOrCreateIdentityDhKeyPair(): Pair<ByteArray, String> {
        dhKeyPairProvider?.let { return it.invoke() }
        val ks = keystoreManager ?: throw IllegalStateException("CryptoKeystoreManager unavailable")
        val dhKeyPair = ks.getOrCreateDhIdentityKeyPair(secureStorage)
        val decryptedPriv = ks.decryptWithMasterKey(dhKeyPair.iv, dhKeyPair.encryptedPrivateKey)
        return Pair(decryptedPriv, dhKeyPair.publicKeyHex)
    }

    private fun getOrCreateIdentitySigningKeyPair(): Pair<ByteArray, String> {
        signingKeyPairProvider?.let { return it.invoke() }
        val ks = keystoreManager ?: throw IllegalStateException("CryptoKeystoreManager unavailable")
        val signKeyPair = ks.getOrCreateIdentityKeyPair(secureStorage)
        val decryptedPriv = ks.decryptWithMasterKey(signKeyPair.iv, signKeyPair.encryptedPrivateKey)
        return Pair(decryptedPriv, signKeyPair.publicKeyHex)
    }

    override suspend fun loadDeviceContacts(): Result<List<com.nexa.app.domain.model.DeviceContact>> = withContext(ioDispatcher) {
        try {
            // Read device contacts purely locally via ContentResolver (Zero server upload / complete privacy)
            val localContacts = com.nexa.app.core.contacts.ContactsProviderHelper.readDeviceContacts(context)
            if (localContacts.isEmpty()) {
                return@withContext Result.success(emptyList())
            }

            val sessionToken = secureStorage.getSessionToken()
            if (sessionToken.isNullOrBlank()) {
                return@withContext Result.success(localContacts)
            }

            // Extract unique phone numbers and batch query up to 100 per request
            val phoneList = localContacts.mapNotNull { contact ->
                val num = contact.normalizedNumber.ifBlank { contact.phoneNumber }.trim()
                if (num.isNotBlank()) num else null
            }.distinct()

            val matchesByNumber = mutableMapOf<String, com.nexa.app.data.remote.dto.ContactMatchDto>()
            for (batch in phoneList.chunked(100)) {
                val lookupResult = authApiService.lookupContacts(sessionToken, batch)
                lookupResult.getOrNull()?.forEach { match ->
                    matchesByNumber[match.phoneNumber] = match
                }
            }

            if (matchesByNumber.isEmpty()) {
                return@withContext Result.success(localContacts)
            }

            val augmented = localContacts.map { contact ->
                val norm = contact.normalizedNumber.ifBlank { contact.phoneNumber }.trim()
                val match = matchesByNumber[norm]
                if (match != null) {
                    contact.copy(
                        isNexaUser = true,
                        nexaNxId = match.nxId
                    )
                } else {
                    contact
                }
            }

            Result.success(augmented)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun lookupSinglePhone(phoneNumber: String): Result<com.nexa.app.domain.model.DeviceContact?> = withContext(ioDispatcher) {
        try {
            val normalized = com.nexa.app.core.contacts.ContactsProviderHelper.normalizePhoneNumber(phoneNumber)
                ?: return@withContext Result.failure(IllegalArgumentException("Invalid phone number format"))

            val sessionToken = secureStorage.getSessionToken() ?: ""
            val matchResult = authApiService.lookupContacts(sessionToken, listOf(normalized))
            val match = matchResult.getOrNull()?.firstOrNull()

            if (match != null) {
                Result.success(
                    com.nexa.app.domain.model.DeviceContact(
                        id = match.nxId,
                        displayName = match.displayName.ifBlank { match.nxId },
                        phoneNumber = match.phoneNumber,
                        normalizedNumber = match.phoneNumber,
                        isNexaUser = true,
                        nexaNxId = match.nxId,
                        nexaPublicKeyHex = match.publicKeyHex
                    )
                )
            } else {
                Result.success(
                    com.nexa.app.domain.model.DeviceContact(
                        id = normalized,
                        displayName = normalized,
                        phoneNumber = normalized,
                        normalizedNumber = normalized,
                        isNexaUser = false
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun getSessionToken(): String {
        return secureStorage?.getAuthToken()?.takeIf { it.isNotBlank() }
            ?: secureStorage?.getSessionToken()
            ?: ""
    }

    override suspend fun lookupUserOnNexa(nxId: String?, phone: String?): NexaUserLookupResult = withContext(ioDispatcher) {
        val cleanNxId = nxId?.trim()?.uppercase().orEmpty()
        val cleanPhone = phone?.trim().orEmpty()
        if (cleanNxId.isBlank() && cleanPhone.isBlank()) {
            return@withContext NexaUserLookupResult.Error("Enter an NX-ID or phone number.")
        }

        val myNxId = secureStorage.getActiveNxId()?.trim()?.uppercase().orEmpty()
        if (cleanNxId.isNotBlank() && myNxId.isNotBlank() && cleanNxId == myNxId) {
            return@withContext NexaUserLookupResult.SelfAccount
        }

        val token = secureStorage.getAuthToken() ?: secureStorage.getSessionToken()
        var sawTransportError = false
        if (!token.isNullOrBlank()) {
            val lookupRes = authApiService.lookupUser(
                nxId = cleanNxId.ifBlank { null },
                phone = cleanPhone.ifBlank { null },
                sessionToken = token
            )
            if (lookupRes.isSuccess) {
                val dto = lookupRes.getOrThrow()
                if (dto.isSelf || (myNxId.isNotBlank() && dto.nxId.equals(myNxId, ignoreCase = true))) {
                    return@withContext NexaUserLookupResult.SelfAccount
                }
                return@withContext NexaUserLookupResult.Found(
                    nxId = dto.nxId,
                    displayName = dto.name.ifBlank { dto.nxId },
                    publicKeyHex = dto.dhKeyHex?.takeIf { it.length == 64 } ?: dto.publicKeyHex.orEmpty(),
                    avatarUrl = dto.avatarUrl,
                    bio = dto.bio,
                    phoneNumber = dto.phoneNumber,
                    isPhoneSharedByPeer = dto.isPhoneSharedByPeer,
                    photoVisibility = dto.photoVisibility,
                    aboutVisibility = dto.aboutVisibility,
                    isFriend = dto.isFriend
                )
            }

            val lookupErr = lookupRes.exceptionOrNull()?.message.orEmpty()
            if (lookupErr.contains("USER_NOT_FOUND_CONFIRMED")) {
                return@withContext NexaUserLookupResult.NotFound
            }

            // Compatibility fallback when running against an older backend without /api/v1/users/lookup
            val target = cleanNxId.ifBlank { cleanPhone }
            val resolveRes = authApiService.resolveUser(target, token)
            if (resolveRes.isSuccess) {
                val dto = resolveRes.getOrThrow()
                if (dto.isSelf || (myNxId.isNotBlank() && dto.nxId.equals(myNxId, ignoreCase = true))) {
                    return@withContext NexaUserLookupResult.SelfAccount
                }
                return@withContext NexaUserLookupResult.Found(
                    nxId = dto.nxId,
                    displayName = dto.name.ifBlank { dto.nxId },
                    publicKeyHex = dto.dhKeyHex?.takeIf { it.length == 64 } ?: dto.publicKeyHex.orEmpty(),
                    avatarUrl = dto.avatarUrl,
                    bio = dto.bio,
                    phoneNumber = dto.phoneNumber,
                    isPhoneSharedByPeer = dto.isPhoneSharedByPeer,
                    photoVisibility = dto.photoVisibility,
                    aboutVisibility = dto.aboutVisibility,
                    isFriend = dto.isFriend
                )
            }

            if (cleanNxId.isNotBlank()) {
                val discoverRes = connectionApiService.discoverUser(token, cleanNxId)
                if (discoverRes.isSuccess) {
                    val discovered = discoverRes.getOrThrow()
                    if (myNxId.isNotBlank() && discovered.nxId.equals(myNxId, ignoreCase = true)) {
                        return@withContext NexaUserLookupResult.SelfAccount
                    }
                    return@withContext NexaUserLookupResult.Found(
                        nxId = discovered.nxId,
                        displayName = discovered.displayName.ifBlank { discovered.nxId },
                        publicKeyHex = discovered.effectiveDhKeyHex,
                        avatarUrl = discovered.avatarUrl,
                        bio = discovered.bio
                    )
                }
                val discoverErr = discoverRes.exceptionOrNull()?.message.orEmpty()
                if (discoverErr.contains("404") || discoverErr.contains("not found", ignoreCase = true)) {
                    return@withContext NexaUserLookupResult.NotFound
                }
            }

            val resolveErr = resolveRes.exceptionOrNull()?.message.orEmpty()
            if (resolveErr.contains("404") || resolveErr.contains("not found", ignoreCase = true)) {
                return@withContext NexaUserLookupResult.NotFound
            }
            if (lookupRes.exceptionOrNull() is java.io.IOException && !lookupErr.contains("HTTP ")) {
                sawTransportError = true
            }
        }

        // Offline/local DB fallback for already known contacts
        if (cleanNxId.isNotBlank()) {
            val localContact = contactDao.getContact(cleanNxId)
            if (localContact != null) {
                return@withContext NexaUserLookupResult.Found(
                    nxId = localContact.nxId,
                    displayName = localContact.effectiveDisplayName,
                    publicKeyHex = localContact.publicKeyHex,
                    avatarUrl = localContact.effectiveAvatarUrl
                )
            }
        }

        return@withContext when {
            token.isNullOrBlank() -> NexaUserLookupResult.Error("Sign in to verify whether this user exists on NEXA.")
            sawTransportError -> NexaUserLookupResult.Error("Unable to reach NEXA server. Check your connection and try again.")
            else -> NexaUserLookupResult.NotFound
        }
    }

    override suspend fun refreshPeerPublicKey(nxId: String): String? = withContext(ioDispatcher) {
        val cleanId = nxId.trim()
        if (cleanId.isBlank() ||
            cleanId.startsWith("GRP-", ignoreCase = true) ||
            cleanId.startsWith("grp_", ignoreCase = true) ||
            cleanId.startsWith("NX-DEMO", ignoreCase = true)
        ) {
            return@withContext null
        }

        val token = getSessionToken()
        val existing = contactDao.getContact(cleanId)
        val verifiedDhHex = runCatching { handshakeApi.getUserPrekey(cleanId).identityKeyHex }
            .getOrNull()
            ?.takeIf { it.length == 64 }
            ?: token.takeIf { it.isNotBlank() }?.let { tok ->
                runCatching { connectionApiService.discoverUser(tok, cleanId).getOrNull()?.effectiveDhKeyHex }
                    .getOrNull()
                    ?.takeIf { it.length == 64 }
            }
            ?: token.takeIf { it.isNotBlank() }?.let { tok ->
                runCatching {
                    val dto = authApiService.lookupUser(cleanId, null, tok).getOrNull()
                    dto?.dhKeyHex?.takeIf { it.length == 64 } ?: dto?.publicKeyHex
                }.getOrNull()?.takeIf { it.length == 64 }
            }

        if (verifiedDhHex != null) {
            val keyChanged = existing != null && !existing.publicKeyHex.equals(verifiedDhHex, ignoreCase = true)
            if (existing != null && keyChanged) {
                contactDao.upsertContact(existing.copy(publicKeyHex = verifiedDhHex))
            }
            if (keyChanged || existing?.publicKeyHex.isNullOrBlank()) {
                runCatching {
                    val (dhPrivKey, dhPubKeyHex) = getOrCreateIdentityDhKeyPair()
                    doubleRatchetEngine.initBilateralSession(
                        contactNxId = cleanId,
                        localPriv = dhPrivKey,
                        localPub = fromHex(dhPubKeyHex),
                        remotePub = fromHex(verifiedDhHex)
                    )
                    java.util.Arrays.fill(dhPrivKey, 0.toByte())
                }
            }
            return@withContext verifiedDhHex
        }
        existing?.publicKeyHex?.takeIf { it.length == 64 }
    }

    override suspend fun discoverUser(nxId: String): Result<com.nexa.app.data.remote.dto.DiscoveredUserDto> = withContext(ioDispatcher) {
        val token = getSessionToken()
        if (token.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session found"))
        }
        connectionApiService.discoverUser(token, nxId)
    }

    override suspend fun getIncomingConnectionRequests(): Result<List<com.nexa.app.data.remote.dto.ConnectionRequestItemDto>> = withContext(ioDispatcher) {
        val token = getSessionToken()
        if (token.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session found"))
        }
        val result = connectionApiService.getIncomingRequests(token)
        result.onSuccess { requests ->
            for (req in requests) {
                val profile = req.profile
                val contact = ContactEntity(
                    nxId = req.senderNxId,
                    displayName = profile?.displayName ?: req.senderNxId,
                    publicKeyHex = profile?.publicKeyHex ?: "",
                    introMessage = req.introMessage,
                    status = ContactStatus.REQUEST_RECEIVED,
                    nexaAvatarUrl = profile?.avatarUrl
                )
                contactDao.upsertContact(contact)
            }
        }
        result
    }

    override suspend fun getOutgoingConnectionRequests(): Result<List<com.nexa.app.data.remote.dto.ConnectionRequestItemDto>> = withContext(ioDispatcher) {
        val token = getSessionToken()
        if (token.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session found"))
        }
        val result = connectionApiService.getOutgoingRequests(token)
        result.onSuccess { requests ->
            for (req in requests) {
                val profile = req.profile
                val contact = ContactEntity(
                    nxId = req.recipientNxId,
                    displayName = profile?.displayName ?: req.recipientNxId,
                    publicKeyHex = profile?.publicKeyHex ?: "",
                    introMessage = req.introMessage,
                    status = ContactStatus.REQUEST_SENT,
                    nexaAvatarUrl = profile?.avatarUrl
                )
                contactDao.upsertContact(contact)
            }
        }
        result
    }

    override suspend fun acceptConnectionRequestById(requestId: String, contact: ContactEntity): Result<Unit> = withContext(ioDispatcher) {
        val token = getSessionToken()
        if (token.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session found"))
        }
        val res = connectionApiService.acceptRequest(token, requestId)
        if (res.isSuccess) {
            var peerPubHex = runCatching { handshakeApi.getUserPrekey(contact.nxId).identityKeyHex }
                .getOrNull()
                ?.takeIf { it.length == 64 }
                ?: contact.publicKeyHex
            if (peerPubHex.length != 64) {
                peerPubHex = runCatching { connectionApiService.discoverUser(token, contact.nxId).getOrNull()?.effectiveDhKeyHex }
                    .getOrNull()
                    .orEmpty()
            }
            val updatedContact = enrichContactMetadataIfPlaceholder(
                contact.copy(
                    publicKeyHex = peerPubHex.ifBlank { contact.publicKeyHex },
                    status = ContactStatus.MUTUAL_FRIEND
                )
            )
            contactDao.upsertContact(updatedContact)
            syncChatParticipantDisplayName(updatedContact)
            if (updatedContact.publicKeyHex.length == 64) {
                runCatching {
                    val (dhPrivKey, dhPubKeyHex) = getOrCreateIdentityDhKeyPair()
                    val localPub = fromHex(dhPubKeyHex)
                    val remotePub = fromHex(updatedContact.publicKeyHex)
                    doubleRatchetEngine.initBilateralSession(updatedContact.nxId, dhPrivKey, localPub, remotePub)
                    java.util.Arrays.fill(dhPrivKey, 0.toByte())
                }
            }
            notifyAcceptedIfFresh(
                peerNxId = updatedContact.nxId,
                peerName = updatedContact.effectiveDisplayName,
                isSelfAccepting = true
            )
            Result.success(Unit)
        } else {
            Result.failure(res.exceptionOrNull() ?: Exception("Failed to accept connection request"))
        }
    }

    suspend fun handleRealtimeConnectionEvent(eventType: String, payloadJson: String): Boolean = withContext(ioDispatcher) {
        if (eventType != "CONNECTION_REQUEST_RECEIVED" &&
            eventType != "PACKET_CONNECTION_REQUEST" &&
            eventType != "CONNECTION_REQUEST_ACCEPTED" &&
            eventType != "PACKET_CONNECTION_ACCEPTED" &&
            eventType != "CONNECTION_REQUEST_REJECTED" &&
            eventType != "CONNECTION_REQUEST_CANCELLED" &&
            eventType != "PACKET_CONNECTION_CANCELLED" &&
            eventType != "CONNECTION_ESTABLISHED"
        ) {
            return@withContext false
        }
        val json = runCatching { org.json.JSONObject(payloadJson) }.getOrNull()
        val myNxId = secureStorage.getActiveNxId().orEmpty()
        val sender = json?.optString("sender_nx_id").orEmpty()
        val recipient = json?.optString("recipient_nx_id").orEmpty()
        val userA = json?.optString("user_a_nx_id").orEmpty()
        val userB = json?.optString("user_b_nx_id").orEmpty()
        val peerNxId = listOf(sender, recipient, userA, userB)
            .firstOrNull { it.isNotBlank() && !it.equals(myNxId, ignoreCase = true) }
            .orEmpty()

        val payloadPeerName = listOf(
            json?.optString("sender_display_name"),
            json?.optString("sender_name"),
            json?.optString("recipient_display_name"),
            json?.optString("user_a_display_name"),
            json?.optString("user_b_display_name")
        ).firstOrNull { !it.isNullOrBlank() && !it.equals(myNxId, ignoreCase = true) && !it.equals(peerNxId, ignoreCase = true) }

        if (eventType == "CONNECTION_REQUEST_REJECTED") {
            if (peerNxId.isNotBlank()) {
                val existing = contactDao.getContact(peerNxId)
                if (existing != null && existing.status == ContactStatus.REQUEST_SENT) {
                    contactDao.deleteContact(peerNxId)
                }
            }
            return@withContext true
        }

        if (eventType == "CONNECTION_REQUEST_CANCELLED" || eventType == "PACKET_CONNECTION_CANCELLED") {
            if (peerNxId.isNotBlank()) {
                val existing = contactDao.getContact(peerNxId)
                if (existing != null && existing.status == ContactStatus.REQUEST_RECEIVED) {
                    contactDao.deleteContact(existing.nxId)
                }
                val upper = peerNxId.uppercase()
                notifiedIncomingNxIds.remove(upper)
                seenRestIncomingNxIds.remove(upper)
                notificationDispatcher?.cancelConnectionRequestNotification(peerNxId)
                runCatching { activityNotificationRepository?.deleteNotification("req_in_local_$peerNxId") }
                runCatching { activityNotificationRepository?.deleteNotification("req_in_local_$upper") }
            }
            return@withContext true
        }

        val existingBeforeSync = peerNxId.takeIf { it.isNotBlank() }?.let { contactDao.getContact(it) }
        syncPendingRequests()
        if (peerNxId.isNotBlank()) {
            var contact = contactDao.getContact(peerNxId)
            val isIncomingEvent = eventType == "CONNECTION_REQUEST_RECEIVED" || eventType == "PACKET_CONNECTION_REQUEST"
            val isAcceptedEvent = eventType == "CONNECTION_REQUEST_ACCEPTED" ||
                eventType == "PACKET_CONNECTION_ACCEPTED" ||
                eventType == "CONNECTION_ESTABLISHED"

            if (isIncomingEvent) {
                if (contact == null) {
                    val createdIncoming = enrichContactMetadataIfPlaceholder(
                        ContactEntity(
                            nxId = peerNxId,
                            displayName = payloadPeerName ?: peerNxId,
                            publicKeyHex = "",
                            introMessage = json?.optString("intro_message")?.takeIf { it.isNotBlank() },
                            status = ContactStatus.REQUEST_RECEIVED
                        )
                    )
                    contactDao.upsertContact(createdIncoming)
                    contact = createdIncoming
                }
                if (existingBeforeSync?.status != ContactStatus.REQUEST_RECEIVED) {
                    notifyIncomingRequestIfFresh(peerNxId, contact.effectiveDisplayName)
                }
            }

            if (isAcceptedEvent) {
                if (contact == null) {
                    val createdMutual = enrichContactMetadataIfPlaceholder(
                        ContactEntity(
                            nxId = peerNxId,
                            displayName = payloadPeerName ?: peerNxId,
                            publicKeyHex = "",
                            status = ContactStatus.MUTUAL_FRIEND
                        )
                    )
                    contactDao.upsertContact(createdMutual)
                    syncChatParticipantDisplayName(createdMutual)
                    contact = createdMutual
                } else if (contact.status != ContactStatus.MUTUAL_FRIEND &&
                    contact.status != ContactStatus.CONTACT_VERIFIED &&
                    contact.status != ContactStatus.BLOCKED
                ) {
                    val updatedMutual = enrichContactMetadataIfPlaceholder(
                        contact.copy(
                            status = ContactStatus.MUTUAL_FRIEND,
                            displayName = contact.displayName.takeUnless { isPlaceholderDisplayName(it, peerNxId) }
                                ?: payloadPeerName
                                ?: peerNxId
                        )
                    )
                    contactDao.upsertContact(updatedMutual)
                    syncChatParticipantDisplayName(updatedMutual)
                    contact = updatedMutual
                }
                if (contact.status != ContactStatus.BLOCKED) {
                    promoteChatRowOnAccepted(contact)
                    notifyAcceptedIfFresh(
                        peerNxId = peerNxId,
                        peerName = contact.effectiveDisplayName,
                        isSelfAccepting = false
                    )
                }
            }

            if (contact != null &&
                (contact.status == ContactStatus.MUTUAL_FRIEND || contact.status == ContactStatus.CONTACT_VERIFIED)
            ) {
                if (contact.publicKeyHex.length != 64) {
                    val token = getSessionToken()
                    val fetchedPubHex = runCatching { handshakeApi.getUserPrekey(peerNxId).identityKeyHex }
                        .getOrNull()
                        ?.takeIf { it.length == 64 }
                        ?: token.takeIf { it.isNotBlank() }?.let { tok ->
                            runCatching { connectionApiService.discoverUser(tok, peerNxId).getOrNull()?.publicKeyHex }
                                .getOrNull()
                        }
                        .orEmpty()
                    if (fetchedPubHex.length == 64) {
                        contact = contact.copy(publicKeyHex = fetchedPubHex)
                        contactDao.upsertContact(contact)
                    }
                }
                if (contact.publicKeyHex.length == 64) {
                    runCatching {
                        val (dhPrivKey, dhPubKeyHex) = getOrCreateIdentityDhKeyPair()
                        doubleRatchetEngine.initBilateralSession(peerNxId, dhPrivKey, fromHex(dhPubKeyHex), fromHex(contact.publicKeyHex))
                        java.util.Arrays.fill(dhPrivKey, 0.toByte())
                    }
                }
                if (isAcceptedEvent) {
                    runCatching { onPeerAcceptedDrainOutbox?.invoke() }
                }
            }
        }
        true
    }

    override suspend fun rejectConnectionRequestById(requestId: String, nxId: String): Result<Unit> = withContext(ioDispatcher) {
        val token = getSessionToken()
        if (token.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session found"))
        }
        val res = connectionApiService.rejectRequest(token, requestId)
        if (res.isSuccess) {
            contactDao.deleteContact(nxId)
            Result.success(Unit)
        } else {
            Result.failure(res.exceptionOrNull() ?: Exception("Failed to reject connection request"))
        }
    }

    override suspend fun cancelConnectionRequestById(requestId: String): Result<Unit> = withContext(ioDispatcher) {
        val token = getSessionToken()
        if (token.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session found"))
        }
        val res = connectionApiService.cancelRequest(token, requestId)
        if (res.isSuccess) {
            Result.success(Unit)
        } else {
            Result.failure(res.exceptionOrNull() ?: Exception("Failed to cancel connection request"))
        }
    }

    override suspend fun cancelOutgoingRequest(peerNxId: String, requestId: String?): Result<Unit> = withContext(ioDispatcher) {
        val cleanNxId = peerNxId.trim()
        if (cleanNxId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Target NX-ID cannot be blank"))
        }

        val token = getSessionToken()
        if (token.isNotEmpty()) {
            val resolvedReqId = requestId?.takeIf { it.isNotBlank() } ?: runCatching {
                connectionApiService.getOutgoingRequests(token).getOrNull()
                    ?.firstOrNull { it.recipientNxId.equals(cleanNxId, ignoreCase = true) }
                    ?.id
            }.getOrNull()

            val cancelRes = connectionApiService.cancelRequestForPeer(token, cleanNxId, resolvedReqId)
            if (cancelRes.isFailure) {
                val msg = cancelRes.exceptionOrNull()?.message.orEmpty()
                val isNotFound = msg.contains("404") || msg.contains("not found", ignoreCase = true)
                if (!isNotFound) {
                    return@withContext Result.failure(
                        cancelRes.exceptionOrNull() ?: Exception("Failed to cancel connection request")
                    )
                }
            }
        }

        val existing = contactDao.getContact(cleanNxId)
        if (existing != null && existing.status == ContactStatus.REQUEST_SENT) {
            contactDao.deleteContact(existing.nxId)
        }
        updateChatPreviewForCancelledRequest(cleanNxId)
        runCatching { activityNotificationRepository?.deleteNotification("follow_out_$cleanNxId") }
        runCatching { activityNotificationRepository?.deleteNotification("follow_out_${cleanNxId.uppercase()}") }
        Result.success(Unit)
    }

    private suspend fun updateChatPreviewForCancelledRequest(peerNxId: String) {
        val dao = chatDao ?: return
        val localNxId = secureStorage.getActiveNxId()
        val existing = runCatching {
            dao.getChatByParticipant(peerNxId)
                ?: localNxId?.let { dao.getChatById(deriveConversationId(it, peerNxId)) }
        }.getOrNull() ?: return
        val isPendingOrEmptyPreview = existing.lastMessageText.isBlank() ||
            existing.lastMessageText == "Conversation started" ||
            existing.lastMessageText == "Request sent · Waiting for acceptance" ||
            existing.lastMessageText == "⏳ Request Sent · Waiting for acceptance"
        if (isPendingOrEmptyPreview) {
            val now = System.currentTimeMillis()
            runCatching {
                dao.upsertChat(
                    existing.copy(
                        lastMessageText = "Cancelled · Not connected yet",
                        updatedAt = now
                    )
                )
            }
        }
    }

    override suspend fun syncConnectionsFromServer(): Result<List<ContactEntity>> = withContext(ioDispatcher) {
        val token = getSessionToken()
        if (token.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session found"))
        }
        val res = connectionApiService.getConnections(token)
        res.map { list ->
            val entities = list.map { item ->
                val existing = contactDao.getContact(item.nxId)
                val serverName = item.displayName.trim()
                val resolvedRegName = serverName.takeUnless { isPlaceholderDisplayName(it, item.nxId) }
                    ?: existing?.displayName?.takeUnless { isPlaceholderDisplayName(it, item.nxId) }
                    ?: item.nxId
                val entity = enrichContactMetadataIfPlaceholder(
                    ContactEntity(
                        nxId = item.nxId,
                        displayName = resolvedRegName,
                        publicKeyHex = item.effectiveDhKeyHex.ifBlank { existing?.publicKeyHex.orEmpty() },
                        status = if (existing?.status == ContactStatus.CONTACT_VERIFIED) {
                            ContactStatus.CONTACT_VERIFIED
                        } else {
                            ContactStatus.MUTUAL_FRIEND
                        },
                        customNickname = existing?.customNickname,
                        deviceContactName = existing?.deviceContactName,
                        phoneNumber = existing?.phoneNumber,
                        isPhoneInLocalAddressBook = existing?.isPhoneInLocalAddressBook ?: false,
                        isPhoneSharedByPeer = existing?.isPhoneSharedByPeer ?: false,
                        connectionSource = existing?.connectionSource ?: "NEXA_ID",
                        avatarLocalPath = existing?.avatarLocalPath,
                        deviceContactPhotoUri = existing?.deviceContactPhotoUri,
                        nexaAvatarUrl = existing?.nexaAvatarUrl ?: item.avatarUrl,
                        createdAtTimestamp = existing?.createdAtTimestamp
                            ?: item.createdAt.takeIf { it > 0 }
                            ?: System.currentTimeMillis(),
                        isStatusMuted = existing?.isStatusMuted ?: false
                    )
                )
                contactDao.upsertContact(entity)
                syncChatParticipantDisplayName(entity)
                entity
            }
            entities
        }
    }

    override suspend fun removeConnection(targetNxId: String): Result<Unit> = withContext(ioDispatcher) {
        val token = getSessionToken()
        if (token.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session found"))
        }
        val res = connectionApiService.removeConnection(token, targetNxId)
        if (res.isSuccess) {
            contactDao.deleteContact(targetNxId)
            Result.success(Unit)
        } else {
            Result.failure(res.exceptionOrNull() ?: Exception("Failed to remove connection"))
        }
    }

    override suspend fun blockUser(targetNxId: String): Result<Unit> = withContext(ioDispatcher) {
        val existing = contactDao.getContact(targetNxId)
        if (existing != null) {
            contactDao.updateStatus(targetNxId, ContactStatus.BLOCKED)
        } else {
            val chat = chatDao?.getChatByParticipant(targetNxId)
            contactDao.upsertContact(
                ContactEntity(
                    nxId = targetNxId,
                    displayName = chat?.participantName?.ifBlank { targetNxId } ?: targetNxId,
                    publicKeyHex = "",
                    status = ContactStatus.BLOCKED,
                    nexaAvatarUrl = chat?.avatarUrl
                )
            )
        }

        val token = getSessionToken()
        if (token.isNotEmpty()) {
            try {
                connectionApiService.blockUser(token, targetNxId)
            } catch (e: Exception) {
                Log.w(TAG, "Server block sync failed for $targetNxId (persisted locally)", e)
            }
        }
        Result.success(Unit)
    }

    override suspend fun unblockUser(targetNxId: String): Result<Unit> = withContext(ioDispatcher) {
        val existing = contactDao.getContact(targetNxId)
        if (existing != null) {
            contactDao.updateStatus(targetNxId, ContactStatus.MUTUAL_FRIEND)
        }

        val token = getSessionToken()
        if (token.isNotEmpty()) {
            try {
                connectionApiService.unblockUser(token, targetNxId)
            } catch (e: Exception) {
                Log.w(TAG, "Server unblock sync failed for $targetNxId (updated locally)", e)
            }
        }
        Result.success(Unit)
    }

    override suspend fun getBlockedUsers(): Result<List<com.nexa.app.data.remote.dto.BlockedUserItemDto>> = withContext(ioDispatcher) {
        val localBlocked = contactDao.getBlockedContactsList().map { entity ->
            com.nexa.app.data.remote.dto.BlockedUserItemDto(
                nxId = entity.nxId,
                displayName = entity.effectiveDisplayName,
                avatarUrl = entity.effectiveAvatarUrl,
                bio = entity.introMessage,
                publicKeyHex = entity.publicKeyHex,
                createdAt = entity.createdAtTimestamp
            )
        }

        val token = getSessionToken()
        if (token.isNotEmpty()) {
            val res = connectionApiService.getBlockedUsers(token)
            if (res.isSuccess) {
                val remoteList = res.getOrNull() ?: emptyList()
                for (remote in remoteList) {
                    val local = contactDao.getContact(remote.nxId)
                    if (local == null) {
                        contactDao.upsertContact(
                            ContactEntity(
                                nxId = remote.nxId,
                                displayName = remote.displayName.ifBlank { remote.nxId },
                                publicKeyHex = remote.publicKeyHex ?: "",
                                status = ContactStatus.BLOCKED,
                                nexaAvatarUrl = remote.avatarUrl,
                                createdAtTimestamp = if (remote.createdAt > 0) remote.createdAt else System.currentTimeMillis()
                            )
                        )
                    } else if (local.status != ContactStatus.BLOCKED) {
                        contactDao.updateStatus(remote.nxId, ContactStatus.BLOCKED)
                    }
                }
                val map = LinkedHashMap<String, com.nexa.app.data.remote.dto.BlockedUserItemDto>()
                for (item in localBlocked) map[item.nxId] = item
                for (item in remoteList) map[item.nxId] = item
                return@withContext Result.success(map.values.toList())
            }
        }
        Result.success(localBlocked)
    }

    override suspend fun isUserBlocked(targetNxId: String): Boolean = withContext(ioDispatcher) {
        contactDao.isUserBlocked(targetNxId)
    }

    override suspend fun repairPlaceholderDisplayNames(): Int = withContext(ioDispatcher) {
        var repaired = 0
        val allContacts = runCatching { contactDao.getAllContacts().firstOrNull().orEmpty() }.getOrDefault(emptyList())
        val contactsByNxId = allContacts.associateBy { it.nxId.trim().uppercase() }

        for (contact in allContacts) {
            if (contact.status == ContactStatus.BLOCKED) continue
            val needsContactRepair = isPlaceholderDisplayName(contact.displayName, contact.nxId)
            val updated = if (needsContactRepair) {
                enrichContactMetadataIfPlaceholder(contact)
            } else {
                contact
            }
            if (updated != contact) {
                contactDao.upsertContact(updated)
                repaired++
            }
            syncChatParticipantDisplayName(updated)
        }

        val allChats = runCatching {
            (chatDao?.getAllPersonalChatsFlow()?.firstOrNull().orEmpty() +
                chatDao?.getChatsFlow()?.firstOrNull().orEmpty())
                .distinctBy { it.conversationId }
        }.getOrDefault(emptyList())

        for (chat in allChats) {
            if (chat.chatType == "GROUP" || chat.participantNxId.isBlank()) continue
            if (!isPlaceholderDisplayName(chat.participantName, chat.participantNxId)) continue

            val knownContact = contactsByNxId[chat.participantNxId.trim().uppercase()]
                ?: contactDao.getContact(chat.participantNxId)
            if (knownContact != null && !isPlaceholderDisplayName(knownContact.effectiveDisplayName, chat.participantNxId)) {
                chatDao?.updateParticipantName(chat.participantNxId, knownContact.effectiveDisplayName)
                repaired++
                continue
            }

            val remote = lookupUserOnNexa(chat.participantNxId, null) as? NexaUserLookupResult.Found
            val matchedLocal = findMatchedDeviceContact(chat.participantNxId, remote?.phoneNumber ?: knownContact?.phoneNumber)
            val resolvedTitle = com.nexa.app.core.identity.PeerIdentityResolver.resolveIdentityDisplay(
                customNickname = knownContact?.customNickname,
                deviceContactName = knownContact?.deviceContactName ?: matchedLocal?.displayName,
                originalRegisteredName = (
                    remote?.displayName?.takeUnless { isPlaceholderDisplayName(it, chat.participantNxId) }
                        ?: knownContact?.displayName
                    ).orEmpty(),
                nxId = chat.participantNxId
            ).primaryDisplayName

            if (!isPlaceholderDisplayName(resolvedTitle, chat.participantNxId)) {
                chatDao?.updateParticipantName(chat.participantNxId, resolvedTitle)
                if (knownContact != null) {
                    contactDao.upsertContact(
                        knownContact.copy(
                            displayName = remote?.displayName?.takeUnless { isPlaceholderDisplayName(it, knownContact.nxId) }
                                ?: knownContact.displayName,
                            deviceContactName = knownContact.deviceContactName ?: matchedLocal?.displayName,
                            nexaAvatarUrl = knownContact.nexaAvatarUrl ?: remote?.avatarUrl
                        )
                    )
                }
                repaired++
            }
        }
        repaired
    }

    private fun isPlaceholderDisplayName(candidate: String?, nxId: String): Boolean {
        val trimmed = candidate?.trim().orEmpty()
        return trimmed.isBlank() || trimmed.equals(nxId.trim(), ignoreCase = true)
    }

    private suspend fun syncChatParticipantDisplayName(contact: ContactEntity) {
        val preferredTitle = contact.effectiveDisplayName.trim()
        if (!isPlaceholderDisplayName(preferredTitle, contact.nxId)) {
            runCatching { chatDao?.updateParticipantName(contact.nxId, preferredTitle) }
        }
    }

    private fun deriveConversationId(id1: String, id2: String): String {
        val left = id1.trim()
        val right = id2.trim()
        return when {
            left.isBlank() && right.isBlank() -> "invalid_conversation"
            left.isBlank() -> "invalid_$right"
            right.isBlank() -> "invalid_$left"
            left < right -> "${left}_$right"
            else -> "${right}_$left"
        }
    }

    private suspend fun ensureOutgoingPendingChatRow(contact: ContactEntity) {
        val dao = chatDao ?: return
        val localNxId = secureStorage.getActiveNxId() ?: return
        val convId = deriveConversationId(localNxId, contact.nxId)
        val existing = runCatching {
            dao.getChatById(convId) ?: dao.getChatByParticipant(contact.nxId)
        }.getOrNull()
        val preferredTitle = contact.effectiveDisplayName.trim().ifBlank { contact.nxId }
        val now = System.currentTimeMillis()
        if (existing == null) {
            runCatching {
                dao.upsertChat(
                    com.nexa.app.data.local.entity.ChatEntity(
                        conversationId = convId,
                        participantNxId = contact.nxId,
                        participantName = preferredTitle,
                        avatarUrl = contact.effectiveAvatarUrl,
                        lastMessageText = "Request sent · Waiting for acceptance",
                        lastMessageTimestamp = now,
                        unreadCount = 0,
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }
        } else {
            val shouldUpdateName = !isPlaceholderDisplayName(preferredTitle, contact.nxId) &&
                !preferredTitle.equals(existing.participantName, ignoreCase = false)
            val shouldUpdatePreview = existing.lastMessageText.isBlank() ||
                existing.lastMessageText == "Conversation started"
            val updated = existing.copy(
                participantName = if (shouldUpdateName) preferredTitle else existing.participantName,
                avatarUrl = existing.avatarUrl ?: contact.effectiveAvatarUrl,
                lastMessageText = if (shouldUpdatePreview) "Request sent · Waiting for acceptance" else existing.lastMessageText,
                lastMessageTimestamp = if (shouldUpdatePreview && existing.lastMessageTimestamp == 0L) now else existing.lastMessageTimestamp,
                updatedAt = now
            )
            if (updated != existing) {
                runCatching { dao.upsertChat(updated) }
            }
        }
    }

    private suspend fun promoteChatRowOnAccepted(contact: ContactEntity) {
        val dao = chatDao ?: return
        val localNxId = secureStorage.getActiveNxId()
        val existing = runCatching {
            dao.getChatByParticipant(contact.nxId)
                ?: localNxId?.let { dao.getChatById(deriveConversationId(it, contact.nxId)) }
        }.getOrNull() ?: return
        val preferredTitle = contact.effectiveDisplayName.trim()
        val nextName = if (!isPlaceholderDisplayName(preferredTitle, contact.nxId)) {
            preferredTitle
        } else {
            existing.participantName
        }
        val isPendingOrEmptyPreview = existing.lastMessageText.isBlank() ||
            existing.lastMessageText == "Conversation started" ||
            existing.lastMessageText == "Request sent · Waiting for acceptance" ||
            existing.lastMessageText == "⏳ Request Sent · Waiting for acceptance"
        val now = System.currentTimeMillis()
        val updated = existing.copy(
            participantName = nextName,
            avatarUrl = existing.avatarUrl ?: contact.effectiveAvatarUrl,
            lastMessageText = if (isPendingOrEmptyPreview) "Request accepted · Say hi!" else existing.lastMessageText,
            lastMessageTimestamp = if (isPendingOrEmptyPreview) maxOf(existing.lastMessageTimestamp, now) else existing.lastMessageTimestamp,
            updatedAt = now
        )
        if (updated != existing) {
            runCatching { dao.upsertChat(updated) }
        }
    }

    private suspend fun enrichContactMetadataIfPlaceholder(contact: ContactEntity): ContactEntity {
        val hasPlaceholderRegisteredName = isPlaceholderDisplayName(contact.displayName, contact.nxId)
        val remote = if (hasPlaceholderRegisteredName || contact.nexaAvatarUrl.isNullOrBlank()) {
            lookupUserOnNexa(contact.nxId, null) as? NexaUserLookupResult.Found
        } else {
            null
        }
        val matchedLocal = if (contact.deviceContactName.isNullOrBlank()) {
            findMatchedDeviceContact(contact.nxId, remote?.phoneNumber ?: contact.phoneNumber)
        } else {
            null
        }
        val nextRegisteredName = contact.displayName.takeUnless { isPlaceholderDisplayName(it, contact.nxId) }
            ?: remote?.displayName?.takeUnless { isPlaceholderDisplayName(it, contact.nxId) }
            ?: contact.displayName.ifBlank { contact.nxId }
        val nextKey = contact.publicKeyHex.ifBlank { remote?.publicKeyHex.orEmpty() }
        val nextAvatar = contact.nexaAvatarUrl ?: remote?.avatarUrl
        val nextDeviceName = contact.deviceContactName ?: matchedLocal?.displayName
        val nextDevicePhoto = contact.deviceContactPhotoUri ?: matchedLocal?.avatarUri
        val nextPhone = contact.phoneNumber ?: matchedLocal?.normalizedNumber ?: remote?.phoneNumber
        val nextInBook = contact.isPhoneInLocalAddressBook || matchedLocal != null
        return contact.copy(
            displayName = nextRegisteredName,
            publicKeyHex = nextKey,
            nexaAvatarUrl = nextAvatar,
            deviceContactName = nextDeviceName,
            deviceContactPhotoUri = nextDevicePhoto,
            phoneNumber = nextPhone,
            isPhoneInLocalAddressBook = nextInBook,
            isPhoneSharedByPeer = contact.isPhoneSharedByPeer || remote?.isPhoneSharedByPeer == true
        )
    }

    private suspend fun findMatchedDeviceContact(
        targetNxId: String,
        knownPhoneNumber: String?
    ): com.nexa.app.domain.model.DeviceContact? {
        return runCatching {
            if (context.contentResolver == null) return@runCatching null
            val localList = com.nexa.app.core.contacts.ContactsProviderHelper.readDeviceContacts(context)
            if (localList.isEmpty()) return@runCatching null
            val normalizedPhone = knownPhoneNumber?.let {
                com.nexa.app.core.contacts.ContactsProviderHelper.normalizePhoneNumber(it)
            }
            localList.firstOrNull { entry ->
                entry.nexaNxId.equals(targetNxId, ignoreCase = true) ||
                    (normalizedPhone != null && entry.normalizedNumber == normalizedPhone)
            }
        }.getOrNull()
    }

    private fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    private fun fromHex(hex: String): ByteArray {
        val len = hex.length
        val data = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            data[i / 2] = ((Character.digit(hex[i], 16) shl 4) + Character.digit(hex[i + 1], 16)).toByte()
            i += 2
        }
        return data
    }
}
