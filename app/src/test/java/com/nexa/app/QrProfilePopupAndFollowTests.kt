package com.nexa.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Bitmap
import com.nexa.app.core.qr.QrPayloadCodec
import com.nexa.app.core.qr.QrPeerPayload
import com.nexa.app.core.qr.QrValidationResult
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.FollowEdgeStatus
import com.nexa.app.data.remote.api.AuthApiService
import com.nexa.app.data.remote.dto.FollowStatsDto
import com.nexa.app.data.remote.dto.FollowUserProfileDto
import com.nexa.app.data.remote.dto.UserResolveDto
import com.nexa.app.data.remote.scanner.GoogleCodeScannerEngine
import com.nexa.app.domain.repository.FollowRepository
import com.nexa.app.domain.repository.PeerFollowSummary
import com.nexa.app.domain.repository.QrHandshakeRepository
import com.nexa.app.presentation.qr.QrFollowActionState
import com.nexa.app.presentation.qr.QrProfilePrivacyEvaluator
import com.nexa.app.presentation.qr.QrViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
class QrProfilePopupAndFollowTests {

    private val dispatcher = StandardTestDispatcher()
    private val testVmStore = androidx.lifecycle.ViewModelStore()

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any?>("auth_token" to "tok_alice", "active_nx_id" to "NX-ALICE01")
        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?) = apply { if (key != null) data[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {}
            override fun putInt(key: String?, value: Int) = apply { if (key != null) data[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) data[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) data[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) data[key] = value }
            override fun remove(key: String?) = apply { data.remove(key) }
            override fun clear() = apply { data.clear() }
            override fun commit(): Boolean = true
            override fun apply() {}
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private class FakeAndroidContext : ContextWrapper(null) {
        private val prefs = InMemorySharedPreferences()
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
    }

    private class FakeQrRepo : QrHandshakeRepository {
        override suspend fun generateMyQrPayload(isEphemeral: Boolean): String = "nexa://user?id=NX-ALICE01"
        override suspend fun generateMyQrBitmap(isEphemeral: Boolean, sizePx: Int): Bitmap =
            throw UnsupportedOperationException("No Android Bitmap in JVM unit test")
        override suspend fun processScannedQr(payload: QrPeerPayload): Result<QrValidationResult> =
            Result.success(QrValidationResult.Valid)
        override fun getMyNxId(): String = "NX-ALICE01"
        override fun getMyDisplayName(): String = "Alice"
    }

    private fun fakeAuthApi(resolvedDto: UserResolveDto): AuthApiService {
        return object : AuthApiService by (Proxy.newProxyInstance(
            AuthApiService::class.java.classLoader,
            arrayOf(AuthApiService::class.java)
        ) { _, _, _ -> null } as AuthApiService) {
            override suspend fun lookupUser(nxId: String?, phone: String?, sessionToken: String?): Result<UserResolveDto> =
                Result.success(resolvedDto)
        }
    }

    private class FakeFollowRepo(
        private val followResultStatus: String = FollowEdgeStatus.PENDING_APPROVAL
    ) : FollowRepository {
        var followCalls = 0
        private val summaryFlow = MutableStateFlow(PeerFollowSummary(targetNxId = "NX-29AB731Q"))

        override fun observeFollowSummary(targetNxId: String): Flow<PeerFollowSummary> = summaryFlow
        override fun observeActiveFollowingIds(): Flow<List<String>> = flowOf(emptyList())
        override suspend fun isMutualFollow(peerNxId: String): Boolean = false
        override suspend fun refreshFollowStats(targetNxId: String): Result<FollowStatsDto> =
            Result.success(FollowStatsDto(nxId = targetNxId, followStatus = FollowEdgeStatus.NONE))
        override suspend fun followUser(targetNxId: String, displayName: String?, avatarUrl: String?): Result<FollowStatsDto> {
            followCalls++
            val stats = FollowStatsDto(
                nxId = targetNxId,
                followersCount = if (followResultStatus == FollowEdgeStatus.ACTIVE) 1 else 0,
                isFollowing = followResultStatus == FollowEdgeStatus.ACTIVE,
                followStatus = followResultStatus
            )
            summaryFlow.value = summaryFlow.value.copy(followStatus = followResultStatus)
            return Result.success(stats)
        }
        override suspend fun unfollowUser(targetNxId: String): Result<FollowStatsDto> =
            Result.success(FollowStatsDto(nxId = targetNxId))
        override suspend fun fetchFollowers(targetNxId: String): Result<List<FollowUserProfileDto>> = Result.success(emptyList())
        override suspend fun fetchFollowing(targetNxId: String): Result<List<FollowUserProfileDto>> = Result.success(emptyList())
        override suspend fun syncIncomingFollowRequests(): Result<List<FollowUserProfileDto>> = Result.success(emptyList())
        override suspend fun acceptFollowRequest(followerNxId: String): Result<FollowStatsDto> =
            Result.success(FollowStatsDto(nxId = followerNxId, followStatus = FollowEdgeStatus.ACTIVE))
        override suspend fun rejectFollowRequest(followerNxId: String): Result<Unit> = Result.success(Unit)
        override suspend fun syncMyFollowGraph(): Result<Unit> = Result.success(Unit)
        override suspend fun updateMyFollowPolicy(policy: com.nexa.app.data.local.preferences.FollowDiscoveryPolicy) = Result.success(policy)
        override suspend fun syncMyFollowPolicy() = Result.success(com.nexa.app.data.local.preferences.FollowDiscoveryPolicy.EVERYONE)
        override suspend fun handleRealtimeFollowEvent(eventType: String, payloadJson: String): Boolean = true
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        testVmStore.clear()
        dispatcher.scheduler.advanceUntilIdle()
        Dispatchers.resetMain()
    }

    @Test
    fun qrCodec_extractsNxIdFromUserUriAndRawId() {
        assertEquals("NX-29AB731Q", QrPayloadCodec.extractNxIdFromQrText("nexa://user/NX-29AB731Q"))
        assertEquals("NX-29AB731Q", QrPayloadCodec.extractNxIdFromQrText("nexa://user?id=nx-29ab731q"))
        assertEquals("NX-29AB731Q", QrPayloadCodec.extractNxIdFromQrText("nx-29ab731q"))
        assertNull(QrPayloadCodec.extractNxIdFromQrText("https://example.com/random"))
    }

    @Test
    fun privacyEvaluator_hidesPhoneUnlessInLocalContactsOrExplicitlyShared() {
        val lookup = UserResolveDto(
            nxId = "NX-29AB731Q",
            name = "Ravi",
            avatarUrl = "https://cdn.example/ravi.jpg",
            bio = "Privacy first engineer",
            phoneNumber = "+919876543210",
            isPhoneSharedByPeer = false,
            photoVisibility = "EVERYONE",
            aboutVisibility = "EVERYONE"
        )

        val unshared = QrProfilePrivacyEvaluator.resolve(
            nxId = "NX-29AB731Q",
            lookup = lookup,
            fallbackName = "Ravi",
            localContact = null,
            isPhoneInLocalAddressBook = false
        )
        assertEquals("https://cdn.example/ravi.jpg", unshared.visibleAvatarUrl)
        assertEquals("Ravi", unshared.displayName)
        assertEquals("NX-29AB731Q", unshared.nxId)
        assertNull("Phone must stay hidden when not saved locally and not shared", unshared.visiblePhoneNumber)
        assertEquals("Privacy first engineer", unshared.visibleAboutText)

        // When matched in local device contacts -> phone appears and 3-tier contact name overrides
        val savedLocally = QrProfilePrivacyEvaluator.resolve(
            nxId = "NX-29AB731Q",
            lookup = lookup,
            fallbackName = "Ravi",
            localContact = ContactEntity(
                nxId = "NX-29AB731Q",
                displayName = "Ravi",
                deviceContactName = "Ravi Office",
                publicKeyHex = "aa",
                phoneNumber = "+919876543210",
                isPhoneInLocalAddressBook = true
            ),
            isPhoneInLocalAddressBook = true
        )
        assertEquals("Ravi Office", savedLocally.displayName)
        assertEquals("+919876543210", savedLocally.visiblePhoneNumber)

        // When peer explicitly shared phone + NOBODY photo/about restriction
        val sharedRestricted = QrProfilePrivacyEvaluator.resolve(
            nxId = "NX-29AB731Q",
            lookup = lookup.copy(isPhoneSharedByPeer = true, photoVisibility = "NOBODY", aboutVisibility = "CONTACTS_ONLY"),
            fallbackName = "Ravi",
            localContact = null,
            isPhoneInLocalAddressBook = false
        )
        assertEquals("+919876543210", sharedRestricted.visiblePhoneNumber)
        assertNull("Photo hidden when NOBODY", sharedRestricted.visibleAvatarUrl)
        assertNull("About hidden to non-contacts under CONTACTS_ONLY", sharedRestricted.visibleAboutText)
    }

    @Test
    fun qrViewModel_followTransitionsToRequestSentWithoutClosingPopup_andRequiresDoneOrCancelToDismiss() = runTest {
        val lookup = UserResolveDto(
            nxId = "NX-29AB731Q",
            name = "Ravi",
            avatarUrl = "https://cdn.example/ravi.jpg",
            bio = "Hello NEXA",
            phoneNumber = "+919876543210",
            isPhoneSharedByPeer = false
        )
        val followRepo = FakeFollowRepo(followResultStatus = FollowEdgeStatus.PENDING_APPROVAL)
        val vm = QrViewModel(
            qrRepository = FakeQrRepo(),
            scannerEngine = GoogleCodeScannerEngine(FakeAndroidContext()),
            authApiService = fakeAuthApi(lookup),
            followRepository = followRepo,
            sessionTokenProvider = { "tok_alice" }
        ).also { testVmStore.put("qr", it) }

        vm.handleScannedRawText("nexa://user/NX-29AB731Q")
        advanceUntilIdle()

        val previewBeforeFollow = vm.uiState.value.scannedProfilePreview
        assertNotNull("Popup preview should open on scan", previewBeforeFollow)
        assertEquals("Ravi", previewBeforeFollow?.displayName)
        assertEquals("NX-29AB731Q", previewBeforeFollow?.nxId)
        assertEquals("Hello NEXA", previewBeforeFollow?.visibleAboutText)
        assertNull("Phone hidden for unshared QR peer", previewBeforeFollow?.visiblePhoneNumber)
        assertEquals(QrFollowActionState.FOLLOW, previewBeforeFollow?.followActionState)
        assertEquals("+ Follow", previewBeforeFollow?.followActionState?.buttonLabel)

        // Tap + Follow -> transitions in place to Request Sent and MUST NOT close popup
        vm.followScannedPeer()
        advanceUntilIdle()

        val previewAfterFollow = vm.uiState.value.scannedProfilePreview
        assertNotNull("Popup MUST stay open after tapping Follow", previewAfterFollow)
        assertEquals(QrFollowActionState.REQUEST_SENT, previewAfterFollow?.followActionState)
        assertEquals("✓ Request Sent", previewAfterFollow?.followActionState?.buttonLabel)
        assertEquals(1, followRepo.followCalls)

        // Duplicate tap while Request Sent does not fire another request
        vm.followScannedPeer()
        advanceUntilIdle()
        assertEquals(1, followRepo.followCalls)
        assertNotNull(vm.uiState.value.scannedProfilePreview)

        // Only explicit Done or Cancel closes popup
        vm.dismissScannedProfile()
        assertNull("Popup closes cleanly when Done or Cancel is tapped", vm.uiState.value.scannedProfilePreview)
        assertTrue(vm.uiState.value.error == null)
    }
}
