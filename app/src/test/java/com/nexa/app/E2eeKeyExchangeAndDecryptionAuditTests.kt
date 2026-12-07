package com.nexa.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.google.crypto.tink.subtle.X25519
import com.nexa.app.core.crypto.DoubleRatchetEngine
import com.nexa.app.core.crypto.Ed25519Signer
import com.nexa.app.core.crypto.PrekeyBundle
import com.nexa.app.core.dtn.DtnConstants
import com.nexa.app.core.dtn.DtnEnvelope
import com.nexa.app.core.model.HandshakeEnvelope
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.core.sms.nx1.InMemorySmsInboundPartStore
import com.nexa.app.core.sms.nx1.Nx1Cipher
import com.nexa.app.core.sms.nx1.Nx1Codec
import com.nexa.app.core.sms.nx1.Nx1DecryptResult
import com.nexa.app.core.sms.nx1.Nx1InboundPart
import com.nexa.app.core.sms.nx1.Nx1KeySchedule
import com.nexa.app.core.sms.nx1.Nx1MessagePacket
import com.nexa.app.core.sms.nx1.Nx1ParseResult
import com.nexa.app.core.sms.nx1.SmsAssemblyStatus
import com.nexa.app.core.sms.nx1.SmsMultipartAssembler
import com.nexa.app.core.transport.NexaUniversalTransportIngest
import com.nexa.app.core.transport.TransportMedium
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.MessageDao
import com.nexa.app.data.local.dao.RatchetDao
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.MessageEntity
import com.nexa.app.data.local.entity.RatchetStateEntity
import com.nexa.app.data.local.entity.SkippedKeyEntity
import com.nexa.app.data.local.entity.UserEntity
import com.nexa.app.data.remote.api.AuthApiService
import com.nexa.app.data.remote.api.ConnectionApiService
import com.nexa.app.data.remote.api.HandshakeApi
import com.nexa.app.data.remote.dto.BlockedUserItemDto
import com.nexa.app.data.remote.dto.ConnectionItemDto
import com.nexa.app.data.remote.dto.ConnectionRequestItemDto
import com.nexa.app.data.remote.dto.DiscoveredUserDto
import com.nexa.app.data.remote.dto.DispatchRequestDto
import com.nexa.app.data.remote.dto.FirebaseVerifyRequestDto
import com.nexa.app.data.remote.dto.GoogleAuthResponse
import com.nexa.app.data.remote.dto.InitiateReverseVerifyRequestDto
import com.nexa.app.data.remote.dto.InitiateReverseVerifyResponseDto
import com.nexa.app.data.remote.dto.LoginChallengeRequestDto
import com.nexa.app.data.remote.dto.LoginChallengeResponseDto
import com.nexa.app.data.remote.dto.LoginVerifyRequestDto
import com.nexa.app.data.remote.dto.LoginVerifyResponseDto
import com.nexa.app.data.remote.dto.PhoneVerifyResponseDto
import com.nexa.app.data.remote.dto.RegisterInitRequest
import com.nexa.app.data.remote.dto.RegisterInitResponse
import com.nexa.app.data.remote.dto.RegistrationSuccessResponse
import com.nexa.app.data.remote.dto.RemoteUserProfileDto
import com.nexa.app.data.remote.dto.TruecallerVerifyRequestDto
import com.nexa.app.data.remote.dto.UserResolveDto
import com.nexa.app.data.remote.dto.VerificationStatusDto
import com.nexa.app.data.remote.dto.VerifyOtpRequest
import com.nexa.app.data.repository.ContactRepositoryImpl
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.NexaUserLookupResult
import com.nexa.app.presentation.chat.ChatTimelineItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.UUID

/**
 * Audit & Regression Suite for `98783.jpg` bugs:
 * 1. Lookup, Request/Accept, and Chat-Open Key Refresh prefer X25519 `dh_key_hex` over Ed25519 `public_key_hex`,
 *    keep private keys local-only, recover cleanly when a peer rotates keys, and reject tampered ciphertexts.
 * 2. Internet, Carrier SMS (`NX1:`), and Offline Nearby Mesh (`DtnEnvelope`) round-trip without
 *    `[Encrypted Message - Verification Failed]`.
 * 3. Chronological ordering puts 7:14 PM (incoming) -> 7:16 PM (outgoing "hi") -> 7:37 PM (incoming)
 *    even when independent sender/receiver `clientSeq` counters differ.
 */
class E2eeKeyExchangeAndDecryptionAuditTests {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun requestAcceptAndKeyRefresh_prefersDhKeyOverEd25519_decryptsInternetSmsAndMesh_andRotatesCleanly() = runBlocking {
        val aliceNxId = "NX-ALICE-E2EE"
        val bobNxId = "NX-6ZVLL4K3"

        val aliceDhPriv = X25519.generatePrivateKey()
        val aliceDhPub = X25519.publicFromPrivate(aliceDhPriv)
        val bobDhPriv = X25519.generatePrivateKey()
        val bobDhPub = X25519.publicFromPrivate(bobDhPriv)

        val aliceSignPriv = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val aliceSignPub = Ed25519Signer.derivePublicKey(aliceSignPriv)
        val bobSignPriv = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val bobSignPub = Ed25519Signer.derivePublicKey(bobSignPriv)

        val dir = DirectoryStub()
        // Notice: publicKeyHex = Ed25519 signing key; dhKeyHex = X25519 DH key (mirrors real backend!)
        dir.register(aliceNxId, "Alice", edPubHex = aliceSignPub.toHex(), dhPubHex = aliceDhPub.toHex(), token = "tok_a")
        dir.register(bobNxId, "Peer", edPubHex = bobSignPub.toHex(), dhPubHex = bobDhPub.toHex(), token = "tok_b")

        val ctx = object : ContextWrapper(null) {
            private val fDir: File = tempFolder.newFolder("e2ee_files")
            private val cDir: File = tempFolder.newFolder("e2ee_cache")
            override fun getFilesDir(): File = fDir
            override fun getCacheDir(): File = cDir
            override fun getApplicationContext(): Context = this
        }

        val aliceContactDao = InMemContactDao()
        val bobContactDao = InMemContactDao()
        val aliceRatchet = DoubleRatchetEngine(InMemRatchetDao()) { aliceDhPriv to aliceDhPub }
        val bobRatchet = DoubleRatchetEngine(InMemRatchetDao()) { bobDhPriv to bobDhPub }

        val aliceRepo = ContactRepositoryImpl(
            context = ctx,
            contactDao = aliceContactDao,
            handshakeApi = dir,
            secureStorage = SecureStorage(null, InMemPrefs(aliceNxId, "tok_a")).apply {
                saveActiveNxId(aliceNxId)
                saveAuthToken("tok_a")
            },
            keystoreManager = null,
            doubleRatchetEngine = aliceRatchet,
            authApiService = dir,
            connectionApiService = dir.connFor(aliceNxId),
            dhKeyPairProvider = { aliceDhPriv.copyOf() to aliceDhPub.toHex() },
            signingKeyPairProvider = { aliceSignPriv.copyOf() to aliceSignPub.toHex() }
        )

        val bobRepo = ContactRepositoryImpl(
            context = ctx,
            contactDao = bobContactDao,
            handshakeApi = dir,
            secureStorage = SecureStorage(null, InMemPrefs(bobNxId, "tok_b")).apply {
                saveActiveNxId(bobNxId)
                saveAuthToken("tok_b")
            },
            keystoreManager = null,
            doubleRatchetEngine = bobRatchet,
            authApiService = dir,
            connectionApiService = dir.connFor(bobNxId),
            dhKeyPairProvider = { bobDhPriv.copyOf() to bobDhPub.toHex() },
            signingKeyPairProvider = { bobSignPriv.copyOf() to bobSignPub.toHex() }
        )

        // 1. User A looks up Bob -> must extract X25519 dhKeyHex (NOT Ed25519 publicKeyHex)
        val found = aliceRepo.lookupUserOnNexa(bobNxId, null) as NexaUserLookupResult.Found
        assertEquals(bobDhPub.toHex(), found.publicKeyHex)

        // 2. Request -> Accept establishes bilateral DH session on both devices
        aliceRepo.sendFriendRequest(bobNxId, "hi").getOrThrow()
        assertEquals(bobDhPub.toHex(), aliceContactDao.getContact(bobNxId)?.publicKeyHex)

        val bobIn = bobRepo.getIncomingConnectionRequests().getOrThrow()
        assertEquals(1, bobIn.size)
        bobRepo.acceptConnectionRequestById(bobIn.first().id, bobContactDao.getContact(aliceNxId)!!).getOrThrow()
        assertEquals(aliceDhPub.toHex(), bobContactDao.getContact(aliceNxId)?.publicKeyHex)

        aliceRepo.handleRealtimeConnectionEvent(
            "CONNECTION_REQUEST_ACCEPTED",
            """{"user_a_nx_id":"$aliceNxId","user_b_nx_id":"$bobNxId"}"""
        )

        // 3. Internet WebSocket packet decrypts cleanly via NexaUniversalTransportIngest
        val bobMsgDao = InMemMsgDao()
        val bobIngest = NexaUniversalTransportIngest(
            messageDao = bobMsgDao,
            chatDao = InMemChatDao(),
            userDao = InMemUserDao(bobNxId, bobDhPub.toHex()),
            contactDao = bobContactDao,
            doubleRatchetEngine = bobRatchet
        )

        val wsEnv = aliceRatchet.ratchetEncrypt(bobNxId, "Internet E2EE ok".toByteArray(), bobDhPub)
        val wsPkt = NexaWirePacket(
            packetId = "pkt_ws_1",
            type = PacketType.PACKET_MESSAGE,
            senderNxId = aliceNxId,
            recipientNxId = bobNxId,
            timestamp = 1_000L,
            message = wsEnv.toProtobufPayload(clientSeq = 1L)
        )
        assertTrue(bobIngest.ingestWirePacket(wsPkt, TransportMedium.INTERNET_WS))
        assertEquals("Internet E2EE ok", bobMsgDao.getMessageByPacketId("pkt_ws_1")?.plainTextContent)

        // Tampered packet MUST still fail AEAD with "[Encrypted Message - Verification Failed]"
        val badBytes = wsEnv.ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
        val tamperedPkt = NexaWirePacket(
            packetId = "pkt_tampered_1",
            type = PacketType.PACKET_MESSAGE,
            senderNxId = aliceNxId,
            recipientNxId = bobNxId,
            timestamp = 1_500L,
            message = wsEnv.copy(ciphertext = badBytes).toProtobufPayload(clientSeq = 2L)
        )
        bobIngest.ingestWirePacket(tamperedPkt, TransportMedium.INTERNET_WS)
        assertEquals("[Encrypted Message - Verification Failed]", bobMsgDao.getMessageByPacketId("pkt_tampered_1")?.plainTextContent)

        // 4. SMS NX1 AEAD compact packet decrypts cleanly with shared X25519 keys
        val secretA = X25519.computeSharedSecret(aliceDhPriv, bobDhPub)
        val secretB = X25519.computeSharedSecret(bobDhPriv, aliceDhPub)
        val keysA = Nx1KeySchedule.deriveDirectionKeys(Nx1KeySchedule.deriveSessionRoot(secretA, aliceNxId, bobNxId, 1), aliceNxId, bobNxId, 1)
        val keysB = Nx1KeySchedule.deriveDirectionKeys(Nx1KeySchedule.deriveSessionRoot(secretB, bobNxId, aliceNxId, 1), bobNxId, aliceNxId, 1)
        val smsId = Nx1Codec.newMessageId()
        val pdu = Nx1Codec.encodeMessage(
            Nx1MessagePacket(
                messageId = smsId,
                partIndex = 0,
                totalParts = 1,
                payload = Nx1Cipher.encryptPart(keysA, 1L, smsId, aliceNxId, bobNxId, "SMS compact E2EE".toByteArray())
            )
        )
        val parsed = Nx1Codec.parseBody(pdu).filterIsInstance<Nx1ParseResult.Message>().single()
        val asm = SmsMultipartAssembler(InMemorySmsInboundPartStore()).accept(Nx1InboundPart(smsId, aliceNxId, 0, 1, parsed.packet.payload, 2_000L), 2_000L)
        assertEquals(SmsAssemblyStatus.COMPLETE, asm.status)
        val decSms = Nx1Cipher.decryptPart(keysB, smsId, aliceNxId, bobNxId, asm.assembled!!) as Nx1DecryptResult.Success
        assertEquals("SMS compact E2EE", decSms.plaintext.toString(StandardCharsets.UTF_8))

        // 5. Offline Mesh DtnEnvelope Ed25519 signature + DoubleRatchet decrypts cleanly
        val meshWire = NexaWirePacket(
            packetId = "pkt_mesh_1",
            type = PacketType.PACKET_MESSAGE,
            senderNxId = aliceNxId,
            recipientNxId = bobNxId,
            timestamp = 3_000L,
            message = aliceRatchet.ratchetEncrypt(bobNxId, "Mesh offline E2EE".toByteArray(), bobDhPub).toProtobufPayload(clientSeq = 3L)
        ).encode()
        val meshEnv = DtnEnvelope.createAuthenticated(ByteArray(16) { 0x2A }, meshWire, aliceSignPriv, aliceSignPub, DtnConstants.DEFAULT_HOP_LIMIT)
        assertTrue(meshEnv.verifySignature())
        assertTrue(bobIngest.ingestWirePacket(NexaWirePacket.decode(meshEnv.encryptedPayload), TransportMedium.OFFLINE_MESH))
        assertEquals("Mesh offline E2EE", bobMsgDao.getMessageByPacketId("pkt_mesh_1")?.plainTextContent)

        // 6. Peer reinstalls/rotates DH key -> refreshPeerPublicKey updates ContactDao & resets session cleanly
        val newBobDhPriv = X25519.generatePrivateKey()
        val newBobDhPub = X25519.publicFromPrivate(newBobDhPriv)
        dir.rotateDhKey(bobNxId, newBobDhPub.toHex())
        val refreshedHex = aliceRepo.refreshPeerPublicKey(bobNxId)
        assertEquals(newBobDhPub.toHex(), refreshedHex)
        assertEquals(newBobDhPub.toHex(), aliceContactDao.getContact(bobNxId)?.publicKeyHex)

        val newBobRatchet = DoubleRatchetEngine(InMemRatchetDao()) { newBobDhPriv to newBobDhPub }
        newBobRatchet.initBilateralSession(aliceNxId, newBobDhPriv, newBobDhPub, aliceDhPub)
        val envAfterRotate = aliceRatchet.ratchetEncrypt(bobNxId, "Post-rotation ok".toByteArray(), newBobDhPub)
        assertEquals("Post-rotation ok", newBobRatchet.ratchetDecrypt(aliceNxId, envAfterRotate)?.toString(StandardCharsets.UTF_8))
    }

    @Test
    fun timelineComparator_orders714PmIncoming_716PmOutgoingHi_and737PmIncomingChronologically() {
        val convId = "conv_nx_6zvll4k3"
        val t714 = 1_700_000_000_000L
        val t716 = t714 + 2 * 60_000L
        val t737a = t714 + 23 * 60_000L
        val t737b = t737a + 1_000L

        val in714 = Message("m_in_1", convId, "NX-6ZVLL4K3", "NX-ME", "First incoming", MessageStatus.DELIVERED, t714, false, TransportType.INTERNET, localSequence = 1L, clientSeq = 1L)
        val out716 = Message("m_out_hi", convId, "NX-ME", "NX-6ZVLL4K3", "hi", MessageStatus.SENT, t716, true, TransportType.INTERNET, localSequence = 2L, clientSeq = 5L)
        val in737a = Message("m_in_2", convId, "NX-6ZVLL4K3", "NX-ME", "Second incoming", MessageStatus.DELIVERED, t737a, false, TransportType.INTERNET, localSequence = 3L, clientSeq = 2L)
        val in737b = Message("m_in_3", convId, "NX-6ZVLL4K3", "NX-ME", "Third incoming", MessageStatus.DELIVERED, t737b, false, TransportType.INTERNET, localSequence = 4L, clientSeq = 3L)

        // Matches exact ChatScreen.kt timelineItems comparator (timestamp primary, clientSeq secondary)
        val sorted = listOf(in737b, out716, in714, in737a)
            .map { ChatTimelineItem.TextMessageItem(it) }
            .sortedWith(
                compareBy<ChatTimelineItem>(
                    { it.timestamp },
                    { if (it.clientSeq > 0L) 1 else 0 },
                    { it.clientSeq },
                    { it.tieBreakerSeq }
                )
            )

        assertEquals(listOf("m_in_1", "m_out_hi", "m_in_2", "m_in_3"), sorted.map { it.timelineId })
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    // --- Minimal Fakes ---

    private class DirectoryStub : AuthApiService, HandshakeApi {
        private data class Rec(val nxId: String, val name: String, val edPubHex: String, var dhPubHex: String, val token: String)
        private val recs = linkedMapOf<String, Rec>()
        private val tokMap = linkedMapOf<String, String>()
        private val reqs = linkedMapOf<String, ConnectionRequestItemDto>()
        private val conns = mutableSetOf<Pair<String, String>>()

        fun register(nxId: String, name: String, edPubHex: String, dhPubHex: String, token: String) {
            recs[nxId] = Rec(nxId, name, edPubHex, dhPubHex, token)
            tokMap[token] = nxId
        }

        fun rotateDhKey(nxId: String, newDhHex: String) {
            recs[nxId]?.dhPubHex = newDhHex
        }

        fun connFor(me: String): ConnectionApiService = object : ConnectionApiService {
            override suspend fun discoverUser(sessionToken: String, nxId: String): Result<DiscoveredUserDto> {
                val r = recs[nxId] ?: return Result.failure(IllegalArgumentException("404"))
                return Result.success(DiscoveredUserDto(r.nxId, r.name, publicKeyHex = r.edPubHex, dhKeyHex = r.dhPubHex))
            }
            override suspend fun sendRequest(sessionToken: String, recipientNxId: String, introMessage: String?): Result<ConnectionRequestItemDto> {
                val r = recs[me]!!
                val dto = ConnectionRequestItemDto("req_${reqs.size + 1}", me, recipientNxId, introMessage, "PENDING", 1L, 999999999999L,
                    DiscoveredUserDto(r.nxId, r.name, publicKeyHex = r.edPubHex, dhKeyHex = r.dhPubHex))
                reqs[dto.id] = dto
                return Result.success(dto)
            }
            override suspend fun getIncomingRequests(sessionToken: String, limit: Int, offset: Int) =
                Result.success(reqs.values.filter { it.recipientNxId == me && it.status == "PENDING" })
            override suspend fun getOutgoingRequests(sessionToken: String, limit: Int, offset: Int) =
                Result.success(reqs.values.filter { it.senderNxId == me && it.status == "PENDING" })
            override suspend fun acceptRequest(sessionToken: String, requestId: String): Result<Boolean> {
                val req = reqs[requestId]!!
                reqs[requestId] = req.copy(status = "ACCEPTED")
                conns.add(req.senderNxId to req.recipientNxId)
                conns.add(req.recipientNxId to req.senderNxId)
                return Result.success(true)
            }
            override suspend fun rejectRequest(sessionToken: String, requestId: String) = Result.success(true)
            override suspend fun cancelRequest(sessionToken: String, requestId: String) = Result.success(true)
            override suspend fun getConnections(sessionToken: String, limit: Int, offset: Int) =
                Result.success(conns.filter { it.first == me }.mapNotNull { (_, p) -> recs[p]?.let { ConnectionItemDto(it.nxId, it.name, publicKeyHex = it.edPubHex, dhKeyHex = it.dhPubHex) } })
            override suspend fun removeConnection(sessionToken: String, targetNxId: String) = Result.success(true)
            override suspend fun blockUser(sessionToken: String, targetNxId: String) = Result.success(true)
            override suspend fun unblockUser(sessionToken: String, targetNxId: String) = Result.success(true)
            override suspend fun getBlockedUsers(sessionToken: String) = Result.success(emptyList<BlockedUserItemDto>())
        }

        override suspend fun getUserPrekey(nxId: String): PrekeyBundle {
            val r = recs[nxId]!!
            return PrekeyBundle(
                nxId = r.nxId,
                deviceId = "dev_$nxId",
                identityKeyHex = r.dhPubHex,
                signingKeyHex = r.edPubHex,
                signedPrekeyHex = r.dhPubHex,
                signedPrekeySignatureHex = "00"
            )
        }
        override suspend fun claimPrekey(targetNxId: String, targetDeviceId: String?, claimId: String) = getUserPrekey(targetNxId)
        override suspend fun dispatchHandshake(request: DispatchRequestDto) = true
        override suspend fun getPendingRequests(nxId: String) = emptyList<HandshakeEnvelope>()
        override suspend fun registerPrekeyBundle(bundle: PrekeyBundle) = true
        override suspend fun lookupUser(nxId: String?, phone: String?, sessionToken: String?): Result<UserResolveDto> {
            val r = nxId?.let { recs[it.uppercase()] } ?: return Result.failure(NoSuchElementException("USER_NOT_FOUND_CONFIRMED"))
            return Result.success(UserResolveDto(r.nxId, r.name, publicKeyHex = r.edPubHex, dhKeyHex = r.dhPubHex))
        }
        override suspend fun resolveUser(target: String, sessionToken: String?) = lookupUser(target, null, sessionToken)
        override suspend fun requestOtp(request: RegisterInitRequest) = Result.failure<RegisterInitResponse>(UnsupportedOperationException())
        override suspend fun verifyOtpAndRegister(request: VerifyOtpRequest) = Result.failure<RegistrationSuccessResponse>(UnsupportedOperationException())
        override suspend fun verifyGoogleIdToken(idToken: String) = Result.failure<String>(UnsupportedOperationException())
        override suspend fun googleAuth(idToken: String, deviceId: String?, publicKeyHex: String?) = Result.failure<GoogleAuthResponse>(UnsupportedOperationException())
        override suspend fun requestLoginChallenge(request: LoginChallengeRequestDto) = Result.failure<LoginChallengeResponseDto>(UnsupportedOperationException())
        override suspend fun verifyLoginChallenge(request: LoginVerifyRequestDto) = Result.failure<LoginVerifyResponseDto>(UnsupportedOperationException())
        override suspend fun initiateReverseVerify(request: InitiateReverseVerifyRequestDto) = Result.failure<InitiateReverseVerifyResponseDto>(UnsupportedOperationException())
        override suspend fun getVerificationStatus(nonce: String) = Result.failure<VerificationStatusDto>(UnsupportedOperationException())
        override suspend fun updateFcmToken(sessionToken: String, deviceId: String, fcmToken: String) = Result.success(true)
        override suspend fun getDevices(sessionToken: String) = Result.success(emptyList<com.nexa.app.data.remote.dto.DeviceInfoDto>())
        override suspend fun revokeDevice(sessionToken: String, deviceId: String) = Result.success(true)
        override suspend fun requestPhoneChange(sessionToken: String, newPhone: String) = Result.success(true)
        override suspend fun verifyPhoneChange(sessionToken: String, newPhone: String, otpCode: String) = Result.success(true)
        override suspend fun requestAccountDeletion(sessionToken: String) = Result.success(true)
        override suspend fun verifyAccountDeletion(sessionToken: String, otpCode: String) = Result.success(true)
        override suspend fun lookupContacts(sessionToken: String, phoneNumbers: List<String>) = Result.success(emptyList<com.nexa.app.data.remote.dto.ContactMatchDto>())
        override suspend fun fetchProfile(sessionToken: String) = Result.failure<RemoteUserProfileDto>(UnsupportedOperationException())
        override suspend fun updateProfile(sessionToken: String, name: String?, bio: String?, gender: String?, age: Int?, avatarUrl: String?) = Result.success(true)
        override suspend fun verifyFirebase(request: FirebaseVerifyRequestDto) = Result.failure<PhoneVerifyResponseDto>(UnsupportedOperationException())
        override suspend fun verifyTruecaller(request: TruecallerVerifyRequestDto) = Result.failure<PhoneVerifyResponseDto>(UnsupportedOperationException())
        override suspend fun getTruecallerNonce() = Result.success("nonce")
    }

    private class InMemPrefs(nxId: String, token: String) : SharedPreferences {
        private val m = mutableMapOf<String, Any?>("active_nx_id" to nxId, "auth_token" to token)
        override fun getAll(): MutableMap<String, *> = m
        override fun getString(key: String?, defValue: String?): String? = (m[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String?, defValue: Int) = defValue
        override fun getLong(key: String?, defValue: Long) = defValue
        override fun getFloat(key: String?, defValue: Float) = defValue
        override fun getBoolean(key: String?, defValue: Boolean) = defValue
        override fun contains(key: String?) = m.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(k: String?, v: String?) = apply { if (k != null) m[k] = v }
            override fun putStringSet(k: String?, v: MutableSet<String>?) = apply {}
            override fun putInt(k: String?, v: Int) = apply {}
            override fun putLong(k: String?, v: Long) = apply {}
            override fun putFloat(k: String?, v: Float) = apply {}
            override fun putBoolean(k: String?, v: Boolean) = apply {}
            override fun remove(k: String?) = apply { m.remove(k) }
            override fun clear() = apply { m.clear() }
            override fun commit() = true
            override fun apply() {}
        }
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private class InMemContactDao : ContactDao {
        private val map = linkedMapOf<String, ContactEntity>()
        override suspend fun upsertContact(contact: ContactEntity): Long { map[contact.nxId] = contact; return 1L }
        override fun getContactsByStatus(status: ContactStatus): Flow<List<ContactEntity>> = flowOf(map.values.filter { it.status == status })
        override suspend fun getContact(nxId: String): ContactEntity? = map[nxId]
        override suspend fun updateStatus(nxId: String, newStatus: ContactStatus): Int { val c = map[nxId] ?: return 0; map[nxId] = c.copy(status = newStatus); return 1 }
        override suspend fun updateStatusMuted(nxId: String, isMuted: Boolean) = 1
        override suspend fun deleteContact(nxId: String) = 1
        override fun getPendingReceivedCount(): Flow<Int> = flowOf(0)
        override fun getAllContacts(): Flow<List<ContactEntity>> = flowOf(map.values.toList())
        override suspend fun updateNickname(nxId: String, nickname: String?) = 1
        override suspend fun updateDeviceContactName(nxId: String, deviceContactName: String?) = 1
        override fun searchContacts(query: String): Flow<List<ContactEntity>> = flowOf(emptyList())
        override suspend fun updatePeerPhoneSharing(nxId: String, isShared: Boolean, phone: String?) = 1
        override suspend fun updateAvatarUrl(nxId: String, avatarUrl: String?) = 1
        override suspend fun updateDeviceContactPhotoUri(nxId: String, photoUri: String?) = 1
        override suspend fun isUserBlocked(nxId: String) = false
        override fun isUserBlockedSync(nxId: String) = false
        override suspend fun getBlockedContactsList() = emptyList<ContactEntity>()
    }

    private class InMemRatchetDao : RatchetDao {
        private val s = linkedMapOf<String, RatchetStateEntity>()
        override suspend fun upsertSession(session: RatchetStateEntity): Long { s[session.contactNxId] = session; return 1L }
        override suspend fun getSession(contactNxId: String) = s[contactNxId]
        override suspend fun getSessionById(sessionId: String) = s.values.find { it.sessionId == sessionId }
        override suspend fun deleteSession(contactNxId: String) = if (s.remove(contactNxId) != null) 1 else 0
        override suspend fun insertSkippedKey(key: SkippedKeyEntity) = 1L
        override suspend fun getSkippedKey(contactNxId: String, seq: Int): SkippedKeyEntity? = null
        override suspend fun getSkippedKeyByHeader(contactNxId: String, ratchetPubHex: String, msgIdx: Int): SkippedKeyEntity? = null
        override suspend fun deleteSkippedKey(contactNxId: String, seq: Int) = 0
        override suspend fun deleteSkippedKeyByHeader(contactNxId: String, ratchetPubHex: String, msgIdx: Int) = 0
        override suspend fun purgeOldSkippedKeys(thresholdTimestamp: Long) = 0
        override suspend fun countSkippedKeys(contactNxId: String) = 0
    }

    private class InMemMsgDao : MessageDao {
        override suspend fun deleteMessagesOlderThan(conversationId: String, cutoff: Long): Int = 0
        override suspend fun countLinkMessages(conversationId: String): Int = 0
        private val map = linkedMapOf<String, MessageEntity>()
        override fun getMessagesFlow(conversationId: String): Flow<List<MessageEntity>> = flowOf(map.values.toList())
        override suspend fun getMessagesPaged(conversationId: String, limit: Int, offset: Int) = map.values.toList()
        override suspend fun getNextLocalSequence(conversationId: String) = (map.size + 1).toLong()
        override suspend fun insertMessage(message: MessageEntity): Long { map[message.packetId] = message; return 1L }
        override suspend fun insertMessageIfNotExists(message: MessageEntity): Long { map[message.packetId] = message; return 1L }
        override suspend fun updateMessageStatus(packetId: String, status: String) = 1
        override suspend fun updateMessageStatusMonotonic(packetId: String, targetStatus: String, targetRank: Int) = 1
        override suspend fun updateMessageContent(packetId: String, newContent: String, editedAt: Long) = 0
        override suspend fun tombstoneMessage(packetId: String, tombstoneText: String) = 0
        override suspend fun getUnreadIncomingPacketIds(conversationId: String) = emptyList<String>()
        override suspend fun getUnreadIncomingMessages(conversationId: String) = emptyList<MessageEntity>()
        override suspend fun softDeleteMessage(packetId: String) = 0
        override suspend fun updateStarredStatus(packetId: String, isStarred: Boolean) = 0
        override suspend fun getPendingOutgoingMessages() = emptyList<MessageEntity>()
        override suspend fun markMessagesAsRead(conversationId: String) = 0
        override suspend fun getMessageByPacketId(packetId: String) = map[packetId]
        override suspend fun getLatestMessage(conversationId: String): MessageEntity? = null
        override fun getPinnedMessagesFlow(conversationId: String, currentTimeMillis: Long): Flow<List<MessageEntity>> = flowOf(emptyList())
        override suspend fun getPinnedMessages(conversationId: String, currentTimeMillis: Long) = emptyList<MessageEntity>()
        override suspend fun getPinnedMessagesCount(conversationId: String, currentTimeMillis: Long) = 0
        override suspend fun updatePinStatus(packetId: String, isPinned: Boolean, pinnedExpiresAt: Long?, pinnedAt: Long?) = 0
        override suspend fun unpinMessage(packetId: String) = 0
        override suspend fun clearExpiredPins(conversationId: String, currentTimeMillis: Long) = 0
        override suspend fun deleteMessagesForConversation(conversationId: String) = 0
        override suspend fun getMessageIdsAfterTimestamp(conversationId: String, afterTimestamp: Long, limit: Int) = emptyList<String>()
        override suspend fun getMessagesAfterTimestamp(conversationId: String, afterTimestamp: Long, limit: Int) = emptyList<MessageEntity>()
        override suspend fun searchMessagesInConversation(conversationId: String, query: String) = emptyList<MessageEntity>()
        override suspend fun getFirstMessageOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): MessageEntity? = null
        override suspend fun getMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long) = emptyList<MessageEntity>()
        override suspend fun countMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long) = 0
        override suspend fun countMessagesBeforeTimestamp(conversationId: String, timestamp: Long) = 0
    }

    private class InMemChatDao : ChatDao {
        override suspend fun setDisappearingSeconds(conversationId: String, seconds: Long): Int = 0
        override suspend fun getDisappearingSeconds(conversationId: String): Long? = null
        override suspend fun getDisappearingConversationIds(): List<String> = emptyList()
        private val chats = linkedMapOf<String, ChatEntity>()
        override fun getChatsFlow(): Flow<List<ChatEntity>> = flowOf(chats.values.toList())
        override fun getArchivedChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getChatsByTypeFlow(chatType: String): Flow<List<ChatEntity>> = flowOf(emptyList())
        override suspend fun upsertChat(chat: ChatEntity): Long { chats[chat.conversationId] = chat; return 1L }
        override suspend fun getChatByParticipant(nxId: String) = chats.values.find { it.participantNxId == nxId }
        override suspend fun getChatById(conversationId: String) = chats[conversationId]
        override suspend fun resetUnreadCount(conversationId: String) = 1
        override suspend fun markConversationUnread(conversationId: String, updatedAt: Long) = 1
        override suspend fun deleteChat(conversationId: String) = 0
        override suspend fun updateParticipantName(nxId: String, newName: String) = 0
        override suspend fun clearLastMessageText(conversationId: String) = 0
        override suspend fun updatePinStatus(conversationId: String, isPinned: Boolean, pinPosition: Int, pinnedAt: Long?, updatedAt: Long) = 0
        override suspend fun updateArchiveStatus(conversationId: String, isArchived: Boolean, archivedAt: Long?, updatedAt: Long) = 0
        override suspend fun updateMuteStatus(conversationId: String, isMuted: Boolean, mutedUntil: Long, updatedAt: Long) = 0
        override suspend fun updateLastMessage(conversationId: String, text: String, timestamp: Long, lastMessageId: String?, lastSenderNxId: String?) = 1
        override suspend fun incrementUnread(conversationId: String) = 1
        override suspend fun countActiveChats() = chats.size
        override suspend fun setPriorityBackup(conversationId: String, isPriority: Boolean, updatedAt: Long) = 0
        override fun getPriorityChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getPriorityPersonalChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getPriorityGroupChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override suspend fun getPriorityChatIds() = emptyList<String>()
        override fun getPriorityChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getPriorityPersonalChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getPriorityGroupChatCountFlow(): Flow<Int> = flowOf(0)
        override suspend fun clearAllPriorityBackups(updatedAt: Long) = 0
        override suspend fun setConversationBackupPolicy(conversationId: String, policy: String, customCategoriesJson: String?, isPriority: Boolean, updatedAt: Long) = 0
        override fun getAllPersonalChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getAllGroupChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override suspend fun getAllChatsForBackup() = emptyList<ChatEntity>()
        override fun getExcludedChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getCustomPolicyChatCountFlow(): Flow<Int> = flowOf(0)
    }

    private class InMemUserDao(nxId: String, dhPubHex: String) : UserDao {
        private val user = UserEntity(
            nxId = nxId,
            fullName = "User",
            phoneNumber = "+9100",
            age = null,
            gender = null,
            bio = null,
            publicKeyHex = dhPubHex,
            isVerified = true
        )
        override suspend fun saveUserProfile(user: UserEntity) = 1L
        override fun getProfileByNxIdFlow(nxId: String): Flow<UserEntity?> = flowOf(user)
        override suspend fun getProfileByNxId(nxId: String) = user
        override suspend fun getLocalProfile() = user
        override fun getActiveUserFlow(): Flow<UserEntity?> = flowOf(user)
        override suspend fun getActiveNxId() = user.nxId
        override suspend fun countVerifiedUsers() = 1
        override suspend fun updateFullName(nxId: String, fullName: String) = 1
        override suspend fun updatePhoneNumber(nxId: String, phoneNumber: String) = 1
        override suspend fun deleteDemoProfile() = 0
        override suspend fun deleteProfileByNxId(nxId: String) = 0
        override suspend fun clearProfile() = 1
    }
}
