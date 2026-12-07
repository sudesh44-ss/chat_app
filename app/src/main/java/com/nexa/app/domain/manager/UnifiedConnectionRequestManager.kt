package com.nexa.app.domain.manager

import com.nexa.app.data.local.entity.ActivityActionState
import com.nexa.app.data.local.entity.ActivityCategory
import com.nexa.app.data.local.entity.ActivityNotificationEntity
import com.nexa.app.data.local.entity.ActivitySubType
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.domain.repository.ActivityNotificationRepository
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.domain.repository.ContactRepository
import com.nexa.app.domain.repository.FollowRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.EmptyCoroutineContext

enum class RequestEntrySource {
    QR_SCAN,
    FIND_AND_CONNECT,
    CONTACTS_LIST
}

sealed interface ConnectionLifecycleBanner {
    val peerNxId: String
    val peerDisplayName: String
    val timestamp: Long

    data class RequestSent(
        override val peerNxId: String,
        override val peerDisplayName: String,
        val source: RequestEntrySource,
        val queuedOffline: Boolean = false,
        override val timestamp: Long = System.currentTimeMillis()
    ) : ConnectionLifecycleBanner {
        val toastMessage: String
            get() = if (queuedOffline) {
                "⏳ Request queued for $peerDisplayName (will send online)"
            } else {
                "✓ Request sent to $peerDisplayName"
            }
    }

    data class RequestAccepted(
        override val peerNxId: String,
        override val peerDisplayName: String,
        val isSelfAccepting: Boolean,
        override val timestamp: Long = System.currentTimeMillis()
    ) : ConnectionLifecycleBanner {
        val bannerText: String
            get() = if (isSelfAccepting) {
                "✓ Request Accepted · You are now connected with $peerDisplayName"
            } else {
                "🎉 $peerDisplayName accepted your request!"
            }
    }
}

data class PendingQueuedRequest(
    val targetNxId: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val customNickname: String? = null,
    val introMessage: String? = null,
    val source: RequestEntrySource,
    val enqueuedAt: Long = System.currentTimeMillis()
)

data class UnifiedRequestOutcome(
    val peerNxId: String,
    val peerDisplayName: String,
    val resultingStatus: ContactStatus,
    val isMutual: Boolean,
    val queuedOffline: Boolean,
    val confirmationToast: String
)

/**
 * Single verified dispatch & lifecycle manager across all 3 NEXA entry points
 * (QR Scan, Find & Connect, and Contacts List).
 * Handles atomic backend request + follow sync, offline retry queueing, custom local nicknames,
 * and shared UI lifecycle banners for Request Sent / Request Accepted states.
 */
class UnifiedConnectionRequestManager(
    private val contactRepository: ContactRepository?,
    private val followRepository: FollowRepository? = null,
    private val activityNotificationRepository: ActivityNotificationRepository? = null,
    private val ioDispatcher: CoroutineDispatcher? = null,
    private val chatRepository: ChatRepository? = null
) {
    private val _lifecycleBanners = MutableSharedFlow<ConnectionLifecycleBanner>(
        replay = 0,
        extraBufferCapacity = 32
    )
    val lifecycleBanners: SharedFlow<ConnectionLifecycleBanner> = _lifecycleBanners.asSharedFlow()

    private val pendingRetryQueue = ConcurrentHashMap<String, PendingQueuedRequest>()

    fun pendingQueuedNxIds(): Set<String> = pendingRetryQueue.keys.toSet()

    fun pendingQueueSize(): Int = pendingRetryQueue.size

    fun emitBanner(banner: ConnectionLifecycleBanner) {
        _lifecycleBanners.tryEmit(banner)
    }

    suspend fun dispatchRequest(
        targetNxId: String,
        displayName: String,
        avatarUrl: String? = null,
        customNickname: String? = null,
        introMessage: String? = null,
        source: RequestEntrySource = RequestEntrySource.CONTACTS_LIST,
        enqueueOnOffline: Boolean = false
    ): Result<UnifiedRequestOutcome> = withContext(ioDispatcher ?: EmptyCoroutineContext) {
        val cleanNxId = targetNxId.trim()
        if (cleanNxId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Target NX-ID cannot be blank"))
        }

        val cleanCustomNick = customNickname?.trim()?.takeIf { it.isNotBlank() }
        val resolvedName = cleanCustomNick
            ?: displayName.trim().takeIf { it.isNotBlank() && !it.equals(cleanNxId, ignoreCase = true) }
            ?: cleanNxId

        val existing = runCatching { contactRepository?.getContact(cleanNxId) }.getOrNull()
        if (existing?.status == ContactStatus.MUTUAL_FRIEND || existing?.status == ContactStatus.CONTACT_VERIFIED) {
            runCatching {
                followRepository?.followUser(cleanNxId, resolvedName, avatarUrl)
            }
            if (cleanCustomNick != null) {
                runCatching { contactRepository?.setContactNickname(cleanNxId, cleanCustomNick) }
            }
            return@withContext Result.success(
                UnifiedRequestOutcome(
                    peerNxId = cleanNxId,
                    peerDisplayName = resolvedName,
                    resultingStatus = existing.status,
                    isMutual = true,
                    queuedOffline = false,
                    confirmationToast = "Already connected with $resolvedName"
                )
            )
        }

        val followRes = runCatching {
            followRepository?.followUser(cleanNxId, resolvedName, avatarUrl)
        }.getOrNull()
        val followStats = followRes?.getOrNull()

        val alreadyMutualFromFollow = followStats?.isMutual == true
        val sendRes = if (!alreadyMutualFromFollow && contactRepository != null) {
            contactRepository.sendFriendRequest(cleanNxId, introMessage)
        } else {
            Result.success(Unit)
        }

        val sendFailure = sendRes.exceptionOrNull() ?: followRes?.exceptionOrNull()
        if (sendRes.isFailure || (contactRepository == null && followRes?.isFailure == true)) {
            if (isTransientNetworkFailure(sendFailure)) {
                val queued = PendingQueuedRequest(
                    targetNxId = cleanNxId,
                    displayName = resolvedName,
                    avatarUrl = avatarUrl,
                    customNickname = cleanCustomNick,
                    introMessage = introMessage,
                    source = source
                )
                pendingRetryQueue[cleanNxId.uppercase()] = queued
                if (cleanCustomNick != null) {
                    runCatching { contactRepository?.setContactNickname(cleanNxId, cleanCustomNick) }
                }
                val banner = ConnectionLifecycleBanner.RequestSent(
                    peerNxId = cleanNxId,
                    peerDisplayName = resolvedName,
                    source = source,
                    queuedOffline = true
                )
                emitBanner(banner)
                if (enqueueOnOffline) {
                    return@withContext Result.success(
                        UnifiedRequestOutcome(
                            peerNxId = cleanNxId,
                            peerDisplayName = resolvedName,
                            resultingStatus = ContactStatus.REQUEST_SENT,
                            isMutual = false,
                            queuedOffline = true,
                            confirmationToast = banner.toastMessage
                        )
                    )
                }
            }
            return@withContext Result.failure(
                sendFailure ?: IllegalStateException("Failed to send connection request")
            )
        }

        pendingRetryQueue.remove(cleanNxId.uppercase())

        if (cleanCustomNick != null) {
            runCatching { contactRepository?.setContactNickname(cleanNxId, cleanCustomNick) }
        }

        val updated = runCatching { contactRepository?.getContact(cleanNxId) }.getOrNull()
        val isMutual = alreadyMutualFromFollow ||
            updated?.status == ContactStatus.MUTUAL_FRIEND ||
            updated?.status == ContactStatus.CONTACT_VERIFIED
        val resultingStatus = if (isMutual) {
            updated?.status ?: ContactStatus.MUTUAL_FRIEND
        } else {
            ContactStatus.REQUEST_SENT
        }

        val toast = if (isMutual) {
            val banner = ConnectionLifecycleBanner.RequestAccepted(
                peerNxId = cleanNxId,
                peerDisplayName = resolvedName,
                isSelfAccepting = false
            )
            emitBanner(banner)
            "✓ Connected with $resolvedName"
        } else {
            val banner = ConnectionLifecycleBanner.RequestSent(
                peerNxId = cleanNxId,
                peerDisplayName = resolvedName,
                source = source,
                queuedOffline = false
            )
            emitBanner(banner)
            banner.toastMessage
        }

        // Immediately surface a deterministic conversation card on Sender's Home Screen (Chats tab)
        // with resolved display name & "Request sent · Waiting for acceptance" (unless already active).
        val postDispatchName = updated?.effectiveDisplayName
            ?.takeUnless { it.isBlank() || it.equals(cleanNxId, ignoreCase = true) }
            ?: resolvedName
        runCatching {
            chatRepository?.ensurePendingOutgoingConversation(
                participantNxId = cleanNxId,
                participantName = postDispatchName,
                avatarUrl = avatarUrl ?: updated?.effectiveAvatarUrl,
                previewText = if (isMutual) "Request accepted · Say hi!" else "Request sent · Waiting for acceptance"
            )
        }

        Result.success(
            UnifiedRequestOutcome(
                peerNxId = cleanNxId,
                peerDisplayName = resolvedName,
                resultingStatus = resultingStatus,
                isMutual = isMutual,
                queuedOffline = false,
                confirmationToast = toast
            )
        )
    }

    suspend fun recordAcceptedEvent(
        peerNxId: String,
        peerDisplayName: String,
        isSelfAccepting: Boolean
    ) = withContext(ioDispatcher ?: EmptyCoroutineContext) {
        val cleanNxId = peerNxId.trim()
        if (cleanNxId.isBlank()) return@withContext
        pendingRetryQueue.remove(cleanNxId.uppercase())

        val cleanName = peerDisplayName.trim().ifBlank { cleanNxId }
        val banner = ConnectionLifecycleBanner.RequestAccepted(
            peerNxId = cleanNxId,
            peerDisplayName = cleanName,
            isSelfAccepting = isSelfAccepting
        )
        emitBanner(banner)

        activityNotificationRepository?.let { repo ->
            val id = "conn_acc_${cleanNxId.uppercase()}_${if (isSelfAccepting) "self" else "peer"}"
            val title = if (isSelfAccepting) {
                "✓ Request Accepted"
            } else {
                "🎉 $cleanName accepted your request!"
            }
            val body = if (isSelfAccepting) {
                "✓ Request Accepted · You are now connected with $cleanName"
            } else {
                "Tap Message to start chatting with $cleanName ($cleanNxId)"
            }
            runCatching {
                repo.postNotification(
                    ActivityNotificationEntity(
                        id = id,
                        category = ActivityCategory.REQUESTS,
                        subType = ActivitySubType.CONNECTION_ACCEPTED,
                        peerNxId = cleanNxId,
                        title = title,
                        body = body,
                        isRead = isSelfAccepting,
                        actionState = ActivityActionState.ACCEPTED,
                        createdAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    suspend fun flushOfflineQueue(): Int = withContext(ioDispatcher ?: EmptyCoroutineContext) {
        if (pendingRetryQueue.isEmpty()) return@withContext 0
        var flushed = 0
        for ((key, item) in pendingRetryQueue.entries.toList()) {
            val sendRes = contactRepository?.sendFriendRequest(item.targetNxId, item.introMessage)
                ?: Result.success(Unit)
            val followRes = followRepository?.followUser(
                targetNxId = item.targetNxId,
                displayName = item.displayName,
                avatarUrl = item.avatarUrl
            )
            if (sendRes.isSuccess || followRes?.getOrNull()?.isMutual == true) {
                pendingRetryQueue.remove(key)
                if (!item.customNickname.isNullOrBlank()) {
                    runCatching {
                        contactRepository?.setContactNickname(item.targetNxId, item.customNickname)
                    }
                }
                runCatching {
                    chatRepository?.ensurePendingOutgoingConversation(
                        participantNxId = item.targetNxId,
                        participantName = item.customNickname ?: item.displayName,
                        avatarUrl = item.avatarUrl
                    )
                }
                emitBanner(
                    ConnectionLifecycleBanner.RequestSent(
                        peerNxId = item.targetNxId,
                        peerDisplayName = item.displayName,
                        source = item.source,
                        queuedOffline = false
                    )
                )
                flushed++
            }
        }
        flushed
    }

    suspend fun cancelOutgoingRequest(
        targetNxId: String,
        requestId: String? = null
    ): Result<Unit> = withContext(ioDispatcher ?: EmptyCoroutineContext) {
        val cleanNxId = targetNxId.trim()
        if (cleanNxId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Target NX-ID cannot be blank"))
        }
        pendingRetryQueue.remove(cleanNxId.uppercase())

        val cancelRes = contactRepository?.cancelOutgoingRequest(cleanNxId, requestId)
            ?: Result.success(Unit)
        if (cancelRes.isFailure) {
            return@withContext cancelRes
        }

        runCatching { followRepository?.unfollowUser(cleanNxId) }
        runCatching { activityNotificationRepository?.deleteNotification("follow_out_$cleanNxId") }
        runCatching { activityNotificationRepository?.deleteNotification("follow_out_${cleanNxId.uppercase()}") }
        Result.success(Unit)
    }

    private fun isTransientNetworkFailure(error: Throwable?): Boolean {
        if (error == null) return false
        if (error is IOException) return true
        val msg = error.message.orEmpty().lowercase()
        return msg.contains("timeout") ||
            msg.contains("timed out") ||
            msg.contains("unable to resolve") ||
            msg.contains("failed to connect") ||
            msg.contains("connection refused") ||
            msg.contains("network") ||
            msg.contains("offline") ||
            msg.contains("unreachable") ||
            msg.contains("service unavailable")
    }
}
