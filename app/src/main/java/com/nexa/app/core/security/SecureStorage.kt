package com.nexa.app.core.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.SecureRandom

/**
 * Thrown when the hardware-backed preference store cannot be initialised.
 * Secure storage never falls back to plaintext: callers must surface this as
 * an authentication failure instead of silently downgrading.
 */
class SecureStorageUnavailableException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

class SecureStorage internal constructor(
    context: Context?,
    private val testPrefs: SharedPreferences? = null
) {
    constructor(context: Context) : this(context, null)

    private val prefs: SharedPreferences? by lazy {
        if (testPrefs != null) return@lazy testPrefs
        if (context == null) return@lazy null
        try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()

            EncryptedSharedPreferences.create(
                context,
                SECURE_PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            // Never fall back to plaintext. Returning null makes every access throw
            // SecureStorageUnavailableException, so auth fails closed.
            Log.e("SecureStorage", "Encrypted storage unavailable; refusing plaintext fallback", e)
            null
        }
    }

    /** True when the encrypted store initialised successfully. Does not throw. */
    fun isAvailable(): Boolean = prefs != null

    private fun requirePrefs(): SharedPreferences =
        prefs ?: throw SecureStorageUnavailableException(
            "Encrypted secure storage is unavailable on this device. Refusing to store credentials."
        )

    fun saveAuthToken(token: String) {
        requirePrefs().edit().putString(KEY_AUTH_TOKEN, token).apply()
    }

    fun getAuthToken(): String? {
        return requirePrefs().getString(KEY_AUTH_TOKEN, null)
    }

    fun getSessionToken(): String? {
        return getAuthToken()
    }

    fun saveActiveNxId(nxId: String) {
        requirePrefs().edit().putString(KEY_ACTIVE_NX_ID, nxId).apply()
    }

    fun getActiveNxId(): String? {
        return requirePrefs().getString(KEY_ACTIVE_NX_ID, null)
    }

    fun savePendingOnboardingDob(dobIso: String?) {
        val editor = requirePrefs().edit()
        if (dobIso.isNullOrBlank()) editor.remove(KEY_PENDING_ONBOARDING_DOB)
        else editor.putString(KEY_PENDING_ONBOARDING_DOB, dobIso.trim())
        editor.apply()
    }

    fun getPendingOnboardingDob(): String? {
        return requirePrefs().getString(KEY_PENDING_ONBOARDING_DOB, null)?.takeIf { it.isNotBlank() }
    }

    fun savePendingAgeSyncJson(json: String?) {
        val editor = requirePrefs().edit()
        if (json.isNullOrBlank()) editor.remove(KEY_PENDING_AGE_SYNC)
        else editor.putString(KEY_PENDING_AGE_SYNC, json)
        editor.apply()
    }

    fun getPendingAgeSyncJson(): String? {
        return requirePrefs().getString(KEY_PENDING_AGE_SYNC, null)?.takeIf { it.isNotBlank() }
    }

    fun getOrCreateDatabasePassphrase(): ByteArray {
        val existingHex = requirePrefs().getString(KEY_DB_PASSPHRASE, null)
        if (!existingHex.isNullOrBlank()) {
            return existingHex.hexToByteArray()
        }

        val newPassphrase = ByteArray(32)
        SecureRandom().nextBytes(newPassphrase)
        val hex = newPassphrase.toHex()
        requirePrefs().edit().putString(KEY_DB_PASSPHRASE, hex).apply()
        return newPassphrase
    }

    /**
     * Imports an existing database passphrase (e.g. during cross-device restoration).
     * Protected under the local hardware Android KeyStore MasterKey.
     */
    fun saveDatabasePassphrase(passphrase: ByteArray) {
        requirePrefs().edit().putString(KEY_DB_PASSPHRASE, passphrase.toHex()).apply()
    }

    fun saveRecoveryPassphrase(passphrase: String) {
        requirePrefs().edit().putString(KEY_RECOVERY_PASSPHRASE, passphrase.trim()).apply()
    }

    fun getRecoveryPassphrase(): String? {
        return requirePrefs().getString(KEY_RECOVERY_PASSPHRASE, null)
    }

    // ==========================================
    // Custom Backup Password & Credentials
    // ==========================================

    fun hasCustomBackupPassword(): Boolean =
        requirePrefs().getBoolean(KEY_HAS_CUSTOM_BACKUP_PASSWORD, false) &&
                !requirePrefs().getString(KEY_CUSTOM_BACKUP_PASSWORD, null).isNullOrBlank()

    fun saveCustomBackupPassword(password: String) {
        val salt = BackupPasswordHasher.newSalt()
        val hash = BackupPasswordHasher.hash(password, salt)
        requirePrefs().edit()
            .putBoolean(KEY_HAS_CUSTOM_BACKUP_PASSWORD, true)
            .putString(KEY_CUSTOM_BACKUP_PASSWORD, password)
            .putString(KEY_BACKUP_PASSWORD_SALT, salt.toHex())
            .putString(KEY_BACKUP_PASSWORD_HASH, hash.toHex())
            .apply()
    }

    fun verifyBackupPassword(password: String): Boolean {
        if (!hasCustomBackupPassword()) return false
        val saltHex = requirePrefs().getString(KEY_BACKUP_PASSWORD_SALT, null) ?: return false
        val hashHex = requirePrefs().getString(KEY_BACKUP_PASSWORD_HASH, null) ?: return false
        return try {
            BackupPasswordHasher.verify(password, saltHex.hexToByteArray(), hashHex.hexToByteArray())
        } catch (e: Exception) {
            false
        }
    }

    fun getCustomBackupPassword(): String? {
        return requirePrefs().getString(KEY_CUSTOM_BACKUP_PASSWORD, null)
    }

    fun clearCustomBackupPassword() {
        requirePrefs().edit()
            .remove(KEY_HAS_CUSTOM_BACKUP_PASSWORD)
            .remove(KEY_CUSTOM_BACKUP_PASSWORD)
            .remove(KEY_BACKUP_PASSWORD_SALT)
            .remove(KEY_BACKUP_PASSWORD_HASH)
            .apply()
    }

    fun getActiveBackupCredential(): String? {
        return getCustomBackupPassword() ?: getRecoveryPassphrase()
    }

    fun getOrCreateDeviceId(): String {
        val existing = requirePrefs().getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val newId = "dev_" + java.util.UUID.randomUUID().toString().replace("-", "").take(12)
        requirePrefs().edit().putString(KEY_DEVICE_ID, newId).apply()
        return newId
    }

    fun getDeviceId(): String? {
        return requirePrefs().getString(KEY_DEVICE_ID, null) ?: getOrCreateDeviceId()
    }

    /**
     * Persists the verified hardware security level of the device identity key
     * (STRONGBOX, TEE, SOFTWARE, UNKNOWN). The UI must only claim hardware
     * backing from this value, never from device model or feature flags alone.
     */
    fun saveHardwareSecurityLevel(level: String) {
        if (level.isBlank()) return
        requirePrefs().edit().putString(KEY_HARDWARE_SECURITY_LEVEL, level).apply()
    }

    /** Returns the last verified hardware security level, or null if never probed. */
    fun getHardwareSecurityLevel(): String? =
        requirePrefs().getString(KEY_HARDWARE_SECURITY_LEVEL, null)

    /**
     * Persists the server-issued device identifier. The server is authoritative for
     * device identity; a locally generated id must never override it.
     */
    fun saveDeviceId(deviceId: String) {
        if (deviceId.isBlank()) return
        requirePrefs().edit().putString(KEY_DEVICE_ID, deviceId).apply()
    }

    fun saveAvatarUrl(url: String?) {
        if (url == null) {
            requirePrefs().edit().remove(KEY_AVATAR_URL).apply()
        } else {
            requirePrefs().edit().putString(KEY_AVATAR_URL, url).apply()
        }
    }

    fun getAvatarUrl(): String? = requirePrefs().getString(KEY_AVATAR_URL, null)

    fun saveIdentityKeyPair(publicKeyHex: String, encryptedPrivKeyHex: String, ivHex: String) {
        requirePrefs().edit()
            .putString(KEY_IDENTITY_PUBLIC_KEY, publicKeyHex)
            .putString(KEY_IDENTITY_ENCRYPTED_PRIVKEY, encryptedPrivKeyHex)
            .putString(KEY_IDENTITY_IV, ivHex)
            .apply()
    }

    fun getIdentityPublicKey(): String? = requirePrefs().getString(KEY_IDENTITY_PUBLIC_KEY, null)
    fun getIdentityEncryptedPrivKey(): String? = requirePrefs().getString(KEY_IDENTITY_ENCRYPTED_PRIVKEY, null)
    fun getIdentityIv(): String? = requirePrefs().getString(KEY_IDENTITY_IV, null)

    fun saveDhIdentityKeyPair(publicKeyHex: String, encryptedPrivKeyHex: String, ivHex: String) {
        requirePrefs().edit()
            .putString(KEY_DH_IDENTITY_PUBLIC_KEY, publicKeyHex)
            .putString(KEY_DH_IDENTITY_ENCRYPTED_PRIVKEY, encryptedPrivKeyHex)
            .putString(KEY_DH_IDENTITY_IV, ivHex)
            .apply()
    }

    fun getDhIdentityPublicKey(): String? = requirePrefs().getString(KEY_DH_IDENTITY_PUBLIC_KEY, null)
    fun getDhIdentityEncryptedPrivKey(): String? = requirePrefs().getString(KEY_DH_IDENTITY_ENCRYPTED_PRIVKEY, null)
    fun getDhIdentityIv(): String? = requirePrefs().getString(KEY_DH_IDENTITY_IV, null)

    fun saveAccountStatus(status: String) {
        requirePrefs().edit().putString(KEY_ACCOUNT_STATUS, status).apply()
    }

    fun getAccountStatus(): String {
        return requirePrefs().getString(KEY_ACCOUNT_STATUS, "ACTIVE") ?: "ACTIVE"
    }

    fun saveActiveUploadSession(
        sessionUri: String,
        versionEpoch: Long,
        vaultFilePath: String,
        expectedFileSize: Long,
        lastConfirmedOffset: Long,
        existingFileId: String? = null,
        backupId: String? = null
    ) {
        val editor = requirePrefs().edit()
            .putString(KEY_UPLOAD_SESSION_URI, sessionUri)
            .putLong(KEY_UPLOAD_VERSION_EPOCH, versionEpoch)
            .putString(KEY_UPLOAD_VAULT_PATH, vaultFilePath)
            .putLong(KEY_UPLOAD_EXPECTED_SIZE, expectedFileSize)
            .putLong(KEY_UPLOAD_CONFIRMED_OFFSET, lastConfirmedOffset)
            .putLong(KEY_UPLOAD_UPDATED_AT, System.currentTimeMillis())
            .putString(KEY_UPLOAD_EXISTING_FILE_ID, existingFileId)

        if (!backupId.isNullOrBlank()) {
            editor.putString(KEY_UPLOAD_BACKUP_ID, backupId)
        } else {
            editor.remove(KEY_UPLOAD_BACKUP_ID)
        }
        editor.apply()
    }

    fun getActiveUploadSession(): com.nexa.app.data.drive.UploadSessionState? {
        val uri = requirePrefs().getString(KEY_UPLOAD_SESSION_URI, null) ?: return null
        val epoch = requirePrefs().getLong(KEY_UPLOAD_VERSION_EPOCH, 0L)
        val path = requirePrefs().getString(KEY_UPLOAD_VAULT_PATH, null) ?: return null
        val size = requirePrefs().getLong(KEY_UPLOAD_EXPECTED_SIZE, 0L)
        val offset = requirePrefs().getLong(KEY_UPLOAD_CONFIRMED_OFFSET, 0L)
        val updated = requirePrefs().getLong(KEY_UPLOAD_UPDATED_AT, 0L)
        val fileId = requirePrefs().getString(KEY_UPLOAD_EXISTING_FILE_ID, null)
        val backupId = requirePrefs().getString(KEY_UPLOAD_BACKUP_ID, null)

        val session = com.nexa.app.data.drive.UploadSessionState(
            sessionUri = uri,
            versionEpoch = epoch,
            vaultFilePath = path,
            expectedFileSize = size,
            lastConfirmedOffset = offset,
            updatedAt = updated,
            existingFileId = fileId,
            backupId = backupId
        )
        return if (session.isValid()) session else null
    }

    fun updateUploadSessionOffset(confirmedOffset: Long) {
        requirePrefs().edit()
            .putLong(KEY_UPLOAD_CONFIRMED_OFFSET, confirmedOffset)
            .putLong(KEY_UPLOAD_UPDATED_AT, System.currentTimeMillis())
            .apply()
    }

    fun clearActiveUploadSession() {
        requirePrefs().edit()
            .remove(KEY_UPLOAD_SESSION_URI)
            .remove(KEY_UPLOAD_VERSION_EPOCH)
            .remove(KEY_UPLOAD_VAULT_PATH)
            .remove(KEY_UPLOAD_EXPECTED_SIZE)
            .remove(KEY_UPLOAD_CONFIRMED_OFFSET)
            .remove(KEY_UPLOAD_UPDATED_AT)
            .remove(KEY_UPLOAD_EXISTING_FILE_ID)
            .remove(KEY_UPLOAD_BACKUP_ID)
            .apply()
    }

    // ==========================================
    // Local App Lock (PIN hash + biometric opt-in)
    // ==========================================

    fun isAppLockEnabled(): Boolean = requirePrefs().getBoolean(KEY_APP_LOCK_ENABLED, false)

    fun hasAppLockPin(): Boolean =
        !requirePrefs().getString(KEY_APP_LOCK_HASH, null).isNullOrBlank()

    fun setAppLockPin(pin: String) {
        val salt = AppLockPinHasher.newSalt()
        val hash = AppLockPinHasher.hash(pin, salt)
        requirePrefs().edit()
            .putBoolean(KEY_APP_LOCK_ENABLED, true)
            .putString(KEY_APP_LOCK_SALT, salt.toHex())
            .putString(KEY_APP_LOCK_HASH, hash.toHex())
            .apply()
        resetAppLockFailedAttempts()
    }

    fun verifyAppLockPin(pin: String): Boolean {
        if (!isAppLockEnabled() && !hasAppLockPin()) return false
        val saltHex = requirePrefs().getString(KEY_APP_LOCK_SALT, null) ?: return false
        val hashHex = requirePrefs().getString(KEY_APP_LOCK_HASH, null) ?: return false
        return try {
            AppLockPinHasher.verify(pin, saltHex.hexToByteArray(), hashHex.hexToByteArray())
        } catch (e: Exception) {
            false
        }
    }

    fun changeAppLockPin(currentPin: String, newPin: String): Boolean {
        if (!verifyAppLockPin(currentPin)) return false
        val salt = AppLockPinHasher.newSalt()
        val hash = AppLockPinHasher.hash(newPin, salt)
        requirePrefs().edit()
            .putString(KEY_APP_LOCK_SALT, salt.toHex())
            .putString(KEY_APP_LOCK_HASH, hash.toHex())
            .apply()
        resetAppLockFailedAttempts()
        return true
    }

    fun isBiometricUnlockEnabled(): Boolean =
        isAppLockEnabled() && requirePrefs().getBoolean(KEY_APP_LOCK_BIOMETRIC, false)

    fun setBiometricUnlockEnabled(enabled: Boolean) {
        requirePrefs().edit().putBoolean(KEY_APP_LOCK_BIOMETRIC, enabled).apply()
    }

    fun getAutoLockTimeout(): AutoLockTimeout {
        val seconds = requirePrefs().getLong(KEY_APP_LOCK_AUTO_LOCK_SECONDS, 0L)
        return AutoLockTimeout.fromSeconds(seconds)
    }

    fun setAutoLockTimeout(timeout: AutoLockTimeout) {
        requirePrefs().edit().putLong(KEY_APP_LOCK_AUTO_LOCK_SECONDS, timeout.seconds).apply()
    }

    fun isLockOnLeaveEnabled(): Boolean =
        requirePrefs().getBoolean(KEY_APP_LOCK_ON_LEAVE, true)

    fun setLockOnLeaveEnabled(enabled: Boolean) {
        requirePrefs().edit().putBoolean(KEY_APP_LOCK_ON_LEAVE, enabled).apply()
    }

    fun isHideAppPreviewEnabled(): Boolean =
        requirePrefs().getBoolean(KEY_APP_LOCK_HIDE_PREVIEW, false)

    fun setHideAppPreviewEnabled(enabled: Boolean) {
        requirePrefs().edit().putBoolean(KEY_APP_LOCK_HIDE_PREVIEW, enabled).apply()
    }

    fun isBlockScreenshotsEnabled(): Boolean =
        requirePrefs().getBoolean(KEY_APP_LOCK_BLOCK_SCREENSHOTS, false)

    fun setBlockScreenshotsEnabled(enabled: Boolean) {
        requirePrefs().edit().putBoolean(KEY_APP_LOCK_BLOCK_SCREENSHOTS, enabled).apply()
    }

    fun getAppLockFailedAttempts(): Int =
        requirePrefs().getInt(KEY_APP_LOCK_FAILED_ATTEMPTS, 0)

    fun incrementAppLockFailedAttempts(): Int {
        val current = getAppLockFailedAttempts() + 1
        val editor = requirePrefs().edit().putInt(KEY_APP_LOCK_FAILED_ATTEMPTS, current)
        if (current >= AppLockSecurityPolicy.MAX_FAILED_ATTEMPTS) {
            val lockoutUntil = System.currentTimeMillis() + AppLockSecurityPolicy.LOCKOUT_DURATION_MS
            editor.putLong(KEY_APP_LOCK_LOCKOUT_UNTIL, lockoutUntil)
        }
        editor.apply()
        return current
    }

    fun resetAppLockFailedAttempts() {
        requirePrefs().edit()
            .remove(KEY_APP_LOCK_FAILED_ATTEMPTS)
            .remove(KEY_APP_LOCK_LOCKOUT_UNTIL)
            .apply()
    }

    fun getAppLockLockoutRemainingSeconds(): Long {
        val lockoutUntil = requirePrefs().getLong(KEY_APP_LOCK_LOCKOUT_UNTIL, 0L)
        if (lockoutUntil <= 0L) return 0L
        val remainingMs = lockoutUntil - System.currentTimeMillis()
        return if (remainingMs > 0) (remainingMs + 999) / 1000 else 0L
    }

    fun clearAppLock() {
        requirePrefs().edit()
            .remove(KEY_APP_LOCK_ENABLED)
            .remove(KEY_APP_LOCK_SALT)
            .remove(KEY_APP_LOCK_HASH)
            .remove(KEY_APP_LOCK_BIOMETRIC)
            .remove(KEY_APP_LOCK_AUTO_LOCK_SECONDS)
            .remove(KEY_APP_LOCK_ON_LEAVE)
            .remove(KEY_APP_LOCK_HIDE_PREVIEW)
            .remove(KEY_APP_LOCK_BLOCK_SCREENSHOTS)
            .remove(KEY_APP_LOCK_FAILED_ATTEMPTS)
            .remove(KEY_APP_LOCK_LOCKOUT_UNTIL)
            .apply()
    }

    /**
     * Clears only per-session credentials. The database passphrase, device id and
     * identity keys are deliberately preserved so local encrypted history stays
     * readable after logout and on the next sign-in.
     */
    fun clearSessionCredentials() {
        val editor = requirePrefs().edit()
        SESSION_SCOPED_KEYS.forEach { key -> editor.remove(key) }
        editor.apply()
    }

    /**
     * Full identity wipe. Only for explicit permanent account deletion / device wipe,
     * never for a normal logout.
     */
    fun clearAll() {
        requirePrefs().edit().clear().apply()
    }

    companion object {
        private const val SECURE_PREFS_NAME = "nexa_secure_preferences"
        private const val KEY_AUTH_TOKEN = "key_auth_token"
        private const val KEY_ACTIVE_NX_ID = "key_active_nx_id"
        private const val KEY_DB_PASSPHRASE = "key_db_passphrase"
        private const val KEY_RECOVERY_PASSPHRASE = "key_recovery_passphrase"
        private const val KEY_DEVICE_ID = "key_device_id"
        private const val KEY_HARDWARE_SECURITY_LEVEL = "key_hardware_security_level"
        private const val KEY_AVATAR_URL = "key_avatar_url"
        private const val KEY_IDENTITY_PUBLIC_KEY = "key_identity_public_key"
        private const val KEY_IDENTITY_ENCRYPTED_PRIVKEY = "key_identity_encrypted_privkey"
        private const val KEY_IDENTITY_IV = "key_identity_iv"
        private const val KEY_DH_IDENTITY_PUBLIC_KEY = "key_dh_identity_public_key"
        private const val KEY_DH_IDENTITY_ENCRYPTED_PRIVKEY = "key_dh_identity_encrypted_privkey"
        private const val KEY_DH_IDENTITY_IV = "key_dh_identity_iv"
        private const val KEY_ACCOUNT_STATUS = "key_account_status"
        private const val KEY_UPLOAD_SESSION_URI = "key_upload_session_uri"
        private const val KEY_UPLOAD_VERSION_EPOCH = "key_upload_version_epoch"
        private const val KEY_UPLOAD_VAULT_PATH = "key_upload_vault_path"
        private const val KEY_UPLOAD_EXPECTED_SIZE = "key_upload_expected_size"
        private const val KEY_UPLOAD_CONFIRMED_OFFSET = "key_upload_confirmed_offset"
        private const val KEY_UPLOAD_UPDATED_AT = "key_upload_updated_at"
        private const val KEY_UPLOAD_EXISTING_FILE_ID = "key_upload_existing_file_id"
        private const val KEY_UPLOAD_BACKUP_ID = "key_upload_backup_id"
        private const val KEY_APP_LOCK_ENABLED = "key_app_lock_enabled"
        private const val KEY_APP_LOCK_SALT = "key_app_lock_salt"
        private const val KEY_APP_LOCK_HASH = "key_app_lock_hash"
        private const val KEY_APP_LOCK_BIOMETRIC = "key_app_lock_biometric"
        private const val KEY_APP_LOCK_AUTO_LOCK_SECONDS = "key_app_lock_auto_lock_seconds"
        private const val KEY_APP_LOCK_ON_LEAVE = "key_app_lock_on_leave"
        private const val KEY_APP_LOCK_HIDE_PREVIEW = "key_app_lock_hide_preview"
        private const val KEY_APP_LOCK_BLOCK_SCREENSHOTS = "key_app_lock_block_screenshots"
        private const val KEY_APP_LOCK_FAILED_ATTEMPTS = "key_app_lock_failed_attempts"
        private const val KEY_APP_LOCK_LOCKOUT_UNTIL = "key_app_lock_lockout_until"
        private const val KEY_HAS_CUSTOM_BACKUP_PASSWORD = "key_has_custom_backup_password"
        private const val KEY_CUSTOM_BACKUP_PASSWORD = "key_custom_backup_password"
        private const val KEY_BACKUP_PASSWORD_SALT = "key_backup_password_salt"
        private const val KEY_BACKUP_PASSWORD_HASH = "key_backup_password_hash"
        private const val KEY_PENDING_ONBOARDING_DOB = "key_pending_onboarding_dob"
        private const val KEY_PENDING_AGE_SYNC = "key_pending_age_sync"

        /**
         * Keys that belong to a single authenticated session and are safe to drop
         * on logout. Must never contain the DB passphrase, device id, or any
         * identity/keystore material.
         */
        internal val SESSION_SCOPED_KEYS: Set<String> = setOf(
            KEY_AUTH_TOKEN,
            KEY_ACTIVE_NX_ID,
            KEY_AVATAR_URL,
            KEY_ACCOUNT_STATUS,
            KEY_UPLOAD_SESSION_URI,
            KEY_UPLOAD_VERSION_EPOCH,
            KEY_UPLOAD_VAULT_PATH,
            KEY_UPLOAD_EXPECTED_SIZE,
            KEY_UPLOAD_CONFIRMED_OFFSET,
            KEY_UPLOAD_UPDATED_AT,
            KEY_UPLOAD_EXISTING_FILE_ID,
            KEY_UPLOAD_BACKUP_ID
        )

        /**
         * Non-recoverable local identity material. Surviving logout is what keeps
         * the encrypted database readable; only an explicit account deletion may
         * remove it.
         */
        internal val LOCAL_IDENTITY_KEYS: Set<String> = setOf(
            KEY_DB_PASSPHRASE,
            KEY_RECOVERY_PASSPHRASE,
            KEY_HAS_CUSTOM_BACKUP_PASSWORD,
            KEY_CUSTOM_BACKUP_PASSWORD,
            KEY_BACKUP_PASSWORD_SALT,
            KEY_BACKUP_PASSWORD_HASH,
            KEY_DEVICE_ID,
            KEY_IDENTITY_PUBLIC_KEY,
            KEY_IDENTITY_ENCRYPTED_PRIVKEY,
            KEY_IDENTITY_IV,
            KEY_DH_IDENTITY_PUBLIC_KEY,
            KEY_DH_IDENTITY_ENCRYPTED_PRIVKEY,
            KEY_DH_IDENTITY_IV
        )
    }
}
