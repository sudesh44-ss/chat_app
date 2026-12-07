package com.nexa.app.presentation.qr

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexa.app.core.qr.QrPayloadCodec
import com.nexa.app.core.qr.QrPeerPayload
import com.nexa.app.core.qr.QrValidationResult
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.data.local.entity.FollowEdgeStatus
import com.nexa.app.data.remote.api.AuthApiService
import com.nexa.app.data.remote.scanner.GoogleCodeScannerEngine
import com.nexa.app.core.contacts.ContactMatchingRepository
import com.nexa.app.domain.manager.RequestEntrySource
import com.nexa.app.domain.manager.UnifiedConnectionRequestManager
import com.nexa.app.domain.repository.ContactRepository
import com.nexa.app.domain.repository.FollowRelationshipState
import com.nexa.app.domain.repository.FollowRepository
import com.nexa.app.domain.repository.QrHandshakeRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * ViewModel managing personal QR generation (permanent vs ephemeral), screen brightness,
 * Google Code Scanner / CameraX integration, scanned peer validation, and the
 * privacy-aware QR Profile Preview popup (`+ Follow` -> `Request Sent`, persistent `Done`/`Cancel`).
 */
class QrViewModel(
    private val qrRepository: QrHandshakeRepository,
    private val scannerEngine: GoogleCodeScannerEngine,
    private val authApiService: AuthApiService? = null,
    private val followRepository: FollowRepository? = null,
    private val contactRepository: ContactRepository? = null,
    private val secureStorage: SecureStorage? = null,
    private val contactMatchingRepository: ContactMatchingRepository? = null,
    private val sessionTokenProvider: () -> String? = { runCatching { secureStorage?.getSessionToken() }.getOrNull() },
    private val unifiedRequestManager: UnifiedConnectionRequestManager? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        QrUiState(
            nxId = qrRepository.getMyNxId(),
            displayName = qrRepository.getMyDisplayName()
        )
    )
    val uiState: StateFlow<QrUiState> = _uiState.asStateFlow()

    init {
        loadQrCode(isEphemeral = false)
    }

    fun loadQrCode(isEphemeral: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, isEphemeral = isEphemeral) }
            try {
                val bitmap = qrRepository.generateMyQrBitmap(isEphemeral)
                _uiState.update {
                    it.copy(
                        qrBitmap = bitmap,
                        isLoading = false,
                        error = null
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = "Failed to generate QR code: ${e.localizedMessage}"
                    )
                }
            }
        }
    }

    fun toggleEphemeral(isEphemeral: Boolean) {
        if (_uiState.value.isEphemeral != isEphemeral) {
            loadQrCode(isEphemeral)
        }
    }

    fun startScan(onFallbackToCameraX: () -> Unit) {
        if (!scannerEngine.isGooglePlayServicesAvailable()) {
            onFallbackToCameraX()
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isScanning = true, error = null) }
            val result = scannerEngine.scanQrRawText()
            _uiState.update { it.copy(isScanning = false) }

            result.onSuccess { rawText ->
                handleScannedRawText(rawText)
            }.onFailure { error ->
                if (error !is java.util.concurrent.CancellationException) {
                    _uiState.update { it.copy(error = error.localizedMessage ?: "Failed to scan QR code") }
                }
            }
        }
    }

    fun handleScannedRawText(rawText: String) {
        val signedPayload = QrPayloadCodec.decode(rawText)
        if (signedPayload != null) {
            handleScannedPayload(signedPayload)
            return
        }

        val extractedNxId = QrPayloadCodec.extractNxIdFromQrText(rawText)
        if (extractedNxId == null) {
            _uiState.update { it.copy(error = "Scanned QR is not a valid NEXA identity code.") }
            return
        }

        val myNxId = qrRepository.getMyNxId()
        if (extractedNxId.equals(myNxId, ignoreCase = true)) {
            _uiState.update { it.copy(error = "This is your own NEXA Identity QR code") }
            return
        }

        viewModelScope.launch {
            loadScannedProfilePreview(nxId = extractedNxId, fallbackName = extractedNxId, rawPayload = null)
        }
    }

    fun handleScannedPayload(payload: QrPeerPayload) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            val outcome = qrRepository.processScannedQr(payload)
            _uiState.update { it.copy(isLoading = false) }

            outcome.onSuccess { validationResult ->
                when (validationResult) {
                    QrValidationResult.Valid -> {
                        loadScannedProfilePreview(
                            nxId = payload.nxId,
                            fallbackName = payload.displayName,
                            rawPayload = payload
                        )
                    }
                    QrValidationResult.SelfScan -> {
                        _uiState.update {
                            it.copy(error = "This is your own NEXA Identity QR code")
                        }
                    }
                    QrValidationResult.Expired -> {
                        _uiState.update {
                            it.copy(error = "This QR code has expired (15-minute anti-stalking limit). Please ask your peer to refresh.")
                        }
                    }
                    QrValidationResult.SignatureMismatch -> {
                        _uiState.update {
                            it.copy(error = "Tampered QR code detected! Cryptographic Ed25519 signature mismatch.")
                        }
                    }
                    QrValidationResult.MalformedData -> {
                        _uiState.update {
                            it.copy(error = "Invalid or corrupted NEXA QR code format.")
                        }
                    }
                }
            }.onFailure { err ->
                _uiState.update { it.copy(error = err.localizedMessage ?: "Failed to process QR code") }
            }
        }
    }

    private suspend fun loadScannedProfilePreview(
        nxId: String,
        fallbackName: String,
        rawPayload: QrPeerPayload?
    ) {
        val localContact = runCatching { contactRepository?.getContact(nxId) }.getOrNull()
        val initialFollowSummary = runCatching { followRepository?.observeFollowSummary(nxId)?.firstOrNull() }.getOrNull()
        val initialPreview = QrProfilePrivacyEvaluator.resolve(
            nxId = nxId,
            lookup = null,
            fallbackName = fallbackName,
            localContact = localContact,
            isPhoneInLocalAddressBook = localContact?.isPhoneInLocalAddressBook == true,
            followStatus = initialFollowSummary?.followStatus ?: FollowEdgeStatus.NONE,
            isMutualFollow = initialFollowSummary?.isMutual == true,
            rawPeerPayload = rawPayload
        )

        _uiState.update {
            it.copy(
                scannedPeer = rawPayload,
                scannedProfilePreview = initialPreview,
                isLoadingScannedProfile = true,
                followActionError = null,
                error = null
            )
        }

        val token = sessionTokenProvider()?.trim().orEmpty()
        val lookupResult = if (authApiService != null && token.isNotBlank()) {
            authApiService.lookupUser(nxId = nxId, phone = null, sessionToken = token)
        } else {
            null
        }
        val remoteLookup = lookupResult?.getOrNull()

        if (lookupResult?.isFailure == true && rawPayload == null && localContact == null) {
            _uiState.update {
                it.copy(
                    isLoadingScannedProfile = false,
                    scannedProfilePreview = null,
                    error = "NEXA user $nxId was not found."
                )
            }
            return
        }

        val refreshedStats = runCatching { followRepository?.refreshFollowStats(nxId)?.getOrNull() }.getOrNull()
        val matchedPhoneInContacts = runCatching {
            val candidatePhone = remoteLookup?.phoneNumber ?: localContact?.phoneNumber
            (localContact?.isPhoneInLocalAddressBook == true) ||
                (contactMatchingRepository?.isPhoneInLocalAddressBook(candidatePhone) == true)
        }.getOrDefault(false)

        val resolvedPreview = QrProfilePrivacyEvaluator.resolve(
            nxId = nxId,
            lookup = remoteLookup,
            fallbackName = fallbackName,
            localContact = localContact,
            isPhoneInLocalAddressBook = matchedPhoneInContacts,
            followStatus = refreshedStats?.followStatus ?: initialFollowSummary?.followStatus ?: FollowEdgeStatus.NONE,
            isMutualFollow = refreshedStats?.isMutual ?: initialFollowSummary?.isMutual ?: false,
            rawPeerPayload = rawPayload
        )

        _uiState.update {
            it.copy(
                scannedProfilePreview = resolvedPreview,
                isLoadingScannedProfile = false
            )
        }
    }

    /**
     * Dispatches follow/connection request when user taps `+ Follow` on the popup.
     * Critically NEVER closes or auto-dismisses the popup; instead transitions button
     * in place to `✓ Request Sent` (or `✓ Following` / `⇄ Mutual`).
     */
    fun followScannedPeer() {
        val current = _uiState.value.scannedProfilePreview ?: return
        if (_uiState.value.isFollowMutating || current.followActionState != QrFollowActionState.FOLLOW) return

        _uiState.update { it.copy(isFollowMutating = true, followActionError = null) }
        viewModelScope.launch {
            val res = QrProfilePrivacyEvaluator.performPopupFollow(
                preview = current,
                followRepository = followRepository,
                contactRepository = contactRepository,
                requestManager = unifiedRequestManager,
                source = RequestEntrySource.QR_SCAN
            )
            res.onSuccess { updated ->
                _uiState.update {
                    it.copy(
                        isFollowMutating = false,
                        scannedProfilePreview = updated,
                        followActionError = null
                    )
                }
            }.onFailure { err ->
                val errMsg = err.localizedMessage ?: "Failed to send follow request"
                _uiState.update { it.copy(isFollowMutating = false, followActionError = errMsg) }
            }
        }
    }

    fun dismissScannedProfile() {
        _uiState.update {
            it.copy(
                scannedPeer = null,
                scannedProfilePreview = null,
                isLoadingScannedProfile = false,
                isFollowMutating = false,
                followActionError = null
            )
        }
    }

    fun clearScannedPeer() {
        dismissScannedProfile()
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }
}
